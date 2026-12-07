import { expect, test } from 'vitest';
import spec from '../../../docs/api/admin-openapi.json';
import { features } from '../edits/forms/features';

type Schema = {
  $ref?: string;
  type?: string;
  enum?: string[];
  required?: string[];
  properties?: Record<string, Schema>;
  additionalProperties?: Schema;
  items?: Schema;
};

type Operation = {
  parameters?: { name: string; in: string; schema?: Schema }[];
  requestBody?: { content: Record<string, { schema: Schema }> };
  responses: Record<string, { content?: Record<string, { schema: Schema }> }>;
};

const paths = spec.paths as unknown as Record<string, Record<string, Operation>>;
const schemas = spec.components.schemas as unknown as Record<string, Schema>;

const routes: Record<string, [string, string, string?]> = {
  'activity.busy.json': ['get', '/admin/v1/activity'],
  'activity.json': ['get', '/admin/v1/activity'],
  'audit.busy.json': ['get', '/admin/v1/audit'],
  'audit.json': ['get', '/admin/v1/audit'],
  'batch.json': ['get', '/admin/v1/audit/batches/{batch}'],
  'batches.busy.json': ['get', '/admin/v1/audit/batches'],
  'batches.json': ['get', '/admin/v1/audit/batches'],
  'budgets.busy.json': ['get', '/admin/v1/budgets'],
  'budgets.json': ['get', '/admin/v1/budgets'],
  'change.json': ['put', '/admin/v1/policies/{policy}/guards/{index}/mode', '200'],
  'config.busy.json': ['get', '/admin/v1/config'],
  'config.json': ['get', '/admin/v1/config'],
  'created-key.json': ['post', '/admin/v1/tenants/{tenant}/keys', '201'],
  'info.json': ['get', '/admin/v1/info'],
  'live.busy.json': ['get', '/admin/v1/live'],
  'live.json': ['get', '/admin/v1/live'],
  'record.json': ['get', '/admin/v1/audit/records/{id}'],
  'usage.busy.json': ['get', '/admin/v1/usage'],
  'usage.json': ['get', '/admin/v1/usage'],
  'verification.busy.json': ['get', '/admin/v1/audit/verification'],
  'verification.json': ['get', '/admin/v1/audit/verification'],
};

const files = import.meta.glob('./fixtures/*.json', { eager: true, import: 'default' });

function resolve(schema: Schema): Schema {
  if (schema.$ref === undefined) {
    return schema;
  }
  const name = schema.$ref.replace('#/components/schemas/', '');
  return name === 'JsonNode' ? {} : (schemas[name] ?? {});
}

function kind(value: unknown): string {
  if (Array.isArray(value)) {
    return 'array';
  }
  if (Number.isInteger(value)) {
    return 'integer';
  }
  return typeof value;
}

function check(value: unknown, schema: Schema, path: string): string[] {
  const shape = resolve(schema);
  if (value === null || shape.type === undefined) {
    return [];
  }
  const actual = kind(value);
  const fits = actual === shape.type || (actual === 'integer' && shape.type === 'number');
  if (!fits) {
    return [`${path}: ${actual}, not ${shape.type}`];
  }
  if (shape.enum !== undefined && !shape.enum.includes(value as string)) {
    return [`${path}: ${String(value)} is not one of ${shape.enum.join(', ')}`];
  }
  if (Array.isArray(value)) {
    const items = shape.items ?? {};
    return value.flatMap((item, index) => check(item, items, `${path}[${index}]`));
  }
  if (shape.type !== 'object') {
    return [];
  }
  const fields = value as Record<string, unknown>;
  const problems = (shape.required ?? [])
    .filter((name) => !(name in fields))
    .map((name) => `${path}.${name}: missing`);
  if (shape.properties !== undefined) {
    const known = shape.properties;
    for (const [name, field] of Object.entries(fields)) {
      const wanted = known[name];
      if (wanted === undefined) {
        problems.push(`${path}.${name}: not in the API`);
      } else {
        problems.push(...check(field, wanted, `${path}.${name}`));
      }
    }
  } else if (shape.additionalProperties !== undefined) {
    for (const [name, field] of Object.entries(fields)) {
      problems.push(...check(field, shape.additionalProperties, `${path}.${name}`));
    }
  }
  return problems;
}

function answer(method: string, route: string, status?: string): Schema {
  const responses = paths[route]?.[method]?.responses ?? {};
  const chosen = status === undefined ? (responses['200'] ?? responses['201']) : responses[status];
  return chosen?.content?.['application/json']?.schema ?? {};
}

function request(method: string, route: string): Schema {
  return paths[route]?.[method]?.requestBody?.content['application/json']?.schema ?? {};
}

test('everyFixtureHasARoute', () => {
  const found = Object.keys(files).map((file) => file.replace('./fixtures/', ''));
  expect(found.sort()).toEqual(Object.keys(routes).sort());
});

for (const [file, [method, route, status]] of Object.entries(routes)) {
  test(`${file.replace('.json', '')}MatchesTheAnswerOf${method.toUpperCase()}${route}`, () => {
    const fixture = files[`./fixtures/${file}`];
    expect(check(fixture, answer(method, route, status), file)).toEqual([]);
  });
}

const modeRoute = '/admin/v1/policies/{policy}/guards/{index}/mode';
const budgetRoute = '/admin/v1/tenants/{tenant}/budget';

test('theGuardSwitchSendsWhatPUTModeAccepts', () => {
  for (const body of [{ mode: 'enforce' }, { mode: 'monitor' }]) {
    expect(check(body, request('put', modeRoute), 'body')).toEqual([]);
  }
});

test('theBudgetFormSendsWhatPUTBudgetAccepts', () => {
  for (const period of ['daily', 'monthly', 'total']) {
    expect(check({ limit: '200', period }, request('put', budgetRoute), 'body')).toEqual([]);
  }
});

test('aRequestBodyWithAnUnknownModeOrFieldFails', () => {
  expect(check({ mode: 'pause' }, request('put', modeRoute), 'body')).toEqual([
    'body.mode: pause is not one of enforce, monitor',
  ]);
  const budget = { limit: '5', period: 'daily', extra: 1 };
  expect(check(budget, request('put', budgetRoute), 'body')).toEqual([
    'body.extra: not in the API',
  ]);
});

test('aFixtureWithAFieldTheApiDoesNotHaveFails', () => {
  const wrong = { version: 'a', previous: 'b', changed: true, diff: '', extra: 1 };
  expect(check(wrong, answer('put', '/admin/v1/tenants/{tenant}/budget'), 'wrong')).toEqual([
    'wrong.extra: not in the API',
  ]);
});

test('aFixtureWithTheWrongTypeFails', () => {
  const wrong = { version: 'a', previous: 'b', changed: 'yes', diff: '' };
  expect(check(wrong, answer('put', '/admin/v1/tenants/{tenant}/budget'), 'wrong')).toEqual([
    'wrong.changed: string, not boolean',
  ]);
});

test('theRoutesTheConsoleTriesFirstTakeADryRunParameter', () => {
  const tried: [string, string][] = [
    ['put', modeRoute],
    ['put', budgetRoute],
    ['delete', '/admin/v1/keys/{id}'],
  ];
  for (const [method, route] of tried) {
    const parameters = paths[route]?.[method]?.parameters ?? [];
    expect(parameters.filter((p) => p.name === 'dryRun').map((p) => p.in)).toEqual(['query']);
  }
});

const tenantRoute = (name: string) => `/admin/v1/tenants/{tenant}/${name}`;

test('theLimitsFormSendsWhatPUTLimitsAccepts', () => {
  const bodies = [
    { requestsPerMinute: 60, tokensPerMinute: null, concurrent: 4 },
    { requestsPerMinute: null, tokensPerMinute: null, concurrent: null },
  ];
  for (const body of bodies) {
    expect(check(body, request('put', tenantRoute('limits')), 'body')).toEqual([]);
  }
  expect(check({ requestsPerMinute: '60' }, request('put', tenantRoute('limits')), 'body')).toEqual(
    ['body.requestsPerMinute: string, not integer'],
  );
});

test('theShowCostsSwitchSendsWhatPUTShowCostsAccepts', () => {
  for (const showCosts of [true, false]) {
    expect(check({ showCosts }, request('put', tenantRoute('show-costs')), 'body')).toEqual([]);
  }
});

test('theUserHeaderFormSendsWhatPUTUserHeaderAccepts', () => {
  for (const userHeader of ['X-User-Id', null]) {
    expect(check({ userHeader }, request('put', tenantRoute('user-header')), 'body')).toEqual([]);
  }
});

test('theTenantFormsSendWhatTheirRoutesAccept', () => {
  const models = request('put', tenantRoute('models'));
  for (const body of [{ models: ['qwen3', 'gpt-fast'] }, { models: [] }]) {
    expect(check(body, models, 'body')).toEqual([]);
  }
  expect(check({ models: 'qwen3' }, models, 'body')).toEqual(['body.models: string, not array']);
  expect(check({ policy: 'strict' }, request('put', tenantRoute('policy')), 'body')).toEqual([]);
  expect(check({ dataClass: 'internal' }, request('put', tenantRoute('data-class')), 'body')).toEqual(
    [],
  );
  const add = request('post', '/admin/v1/tenants');
  for (const body of [
    { name: 'second', models: ['qwen3'], dataClass: 'internal', policy: 'strict' },
    { name: 'second', models: [], dataClass: null, policy: null },
  ]) {
    expect(check(body, add, 'body')).toEqual([]);
  }
  expect(check({ name: 'second' }, add, 'body')).toEqual(['body.models: missing']);
});

test('removingATenantTakesNoBodyAndADryRun', () => {
  const remove = paths['/admin/v1/tenants/{tenant}']?.delete;
  expect(remove?.requestBody).toBeUndefined();
  expect((remove?.parameters ?? []).filter((p) => p.name === 'dryRun').map((p) => p.in)).toEqual([
    'query',
  ]);
  const add = paths['/admin/v1/tenants']?.post;
  expect((add?.parameters ?? []).filter((p) => p.name === 'dryRun').map((p) => p.in)).toEqual([
    'query',
  ]);
  for (const name of ['models', 'policy', 'data-class']) {
    const parameters = paths[tenantRoute(name)]?.put?.parameters ?? [];
    expect(parameters.filter((p) => p.name === 'dryRun').map((p) => p.in)).toEqual(['query']);
  }
});

test('removingABudgetTakesNoBodyAndEveryTenantEditTakesADryRun', () => {
  expect(paths[tenantRoute('budget')]?.delete?.requestBody).toBeUndefined();
  const tried: [string, string][] = [
    ['put', tenantRoute('limits')],
    ['put', tenantRoute('show-costs')],
    ['put', tenantRoute('user-header')],
    ['delete', tenantRoute('budget')],
  ];
  for (const [method, route] of tried) {
    const parameters = paths[route]?.[method]?.parameters ?? [];
    expect(parameters.filter((p) => p.name === 'dryRun').map((p) => p.in)).toEqual(['query']);
  }
});

const guardsRoute = '/admin/v1/policies/{policy}/guards';
const guardRoute = '/admin/v1/policies/{policy}/guards/{index}';

const guardBodies = [
  { type: 'request-size', maxBytes: 1024, regions: null, allow: null, refuse: null },
  {
    type: 'data-class',
    maxBytes: null,
    regions: { internal: ['us', 'local'], restricted: [] },
    allow: null,
    refuse: null,
  },
  { type: 'tool-names', maxBytes: null, regions: null, allow: ['search'], refuse: ['shell*'] },
];

test('theGuardFormsSendWhatTheirRoutesAccept', () => {
  for (const body of guardBodies) {
    expect(check({ ...body, mode: 'monitor' }, request('post', guardsRoute), 'body')).toEqual([]);
    expect(check({ ...body, mode: null }, request('put', guardRoute), 'body')).toEqual([]);
  }
  expect(check({ ...guardBodies[0], mode: 'pause' }, request('post', guardsRoute), 'body')).toEqual(
    ['body.mode: pause is not one of enforce, monitor'],
  );
  expect(check({ type: 'rate', mode: null }, request('put', guardRoute), 'body')).toEqual([
    'body.type: rate is not one of request-size, data-class, tool-names',
  ]);
});

test('everyGuardEditTakesADryRunAndRemovingOneTakesNoBody', () => {
  expect(paths[guardRoute]?.delete?.requestBody).toBeUndefined();
  const tried: [string, string][] = [
    ['post', guardsRoute],
    ['put', guardRoute],
    ['delete', guardRoute],
  ];
  for (const [method, route] of tried) {
    const parameters = paths[route]?.[method]?.parameters ?? [];
    expect(parameters.filter((p) => p.name === 'dryRun').map((p) => p.in)).toEqual(['query']);
  }
});

const featureRoute = '/admin/v1/policies/{policy}/features/{feature}';
const redactRoute = '/admin/v1/policies/{policy}/redact/{detector}';
const refuseRoute = '/admin/v1/policies/{policy}/refuse/{detector}';

test('theConsolesFiveFeaturesAreTheOnesTheContractNames', () => {
  const parameter = paths[featureRoute]?.put?.parameters?.find((p) => p.name === 'feature');
  expect(features.map((feature) => feature.name)).toEqual(parameter?.schema?.enum);
});

test('thePolicyFormsSendWhatTheirRoutesAccept', () => {
  for (const route of [featureRoute, redactRoute, refuseRoute]) {
    for (const body of [{ dataClasses: ['internal', 'restricted'] }, { dataClasses: [] }]) {
      expect(check(body, request('put', route), 'body')).toEqual([]);
    }
    expect(check({ dataClasses: 'internal' }, request('put', route), 'body')).toEqual([
      'body.dataClasses: string, not array',
    ]);
  }
  const add = request('post', '/admin/v1/policies');
  for (const body of [
    { name: 'loose', from: null },
    { name: 'copy', from: 'strict' },
  ]) {
    expect(check(body, add, 'body')).toEqual([]);
  }
});

test('everyPolicyEditTakesADryRunAndRemovingAPolicyTakesNoBody', () => {
  expect(paths['/admin/v1/policies/{policy}']?.delete?.requestBody).toBeUndefined();
  const tried: [string, string][] = [
    ['put', featureRoute],
    ['put', redactRoute],
    ['put', refuseRoute],
    ['post', '/admin/v1/policies'],
    ['delete', '/admin/v1/policies/{policy}'],
  ];
  for (const [method, route] of tried) {
    const parameters = paths[route]?.[method]?.parameters ?? [];
    expect(parameters.filter((p) => p.name === 'dryRun').map((p) => p.in)).toEqual(['query']);
  }
});
