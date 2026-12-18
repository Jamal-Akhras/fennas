import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/preact';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { changeFixture, configManagedFixture } from '../../api/fixtures';
import { answer } from '../../testing';
import { AddPolicy } from './AddPolicy';
import { PolicyDetector } from './PolicyDetector';
import { PolicyFeature } from './PolicyFeature';
import { RemovePolicy } from './RemovePolicy';

const send = vi.fn();
const config = configManagedFixture;
const none = { onChanged: vi.fn(), onClose: vi.fn() };

beforeEach(() => {
  send.mockReset();
  send.mockImplementation(async () => answer(200, changeFixture));
  vi.stubGlobal('fetch', send);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function calls(): { url: string; method: string; body: unknown }[] {
  return send.mock.calls.map(([url, init]) => ({
    url,
    method: init.method,
    body: init.body === undefined ? undefined : JSON.parse(init.body),
  }));
}

function click(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
}

function tick(name: string) {
  fireEvent.click(screen.getByLabelText(name));
}

function type(label: string, value: string) {
  fireEvent.input(screen.getByLabelText(label), { target: { value } });
}

function choose(label: string, value: string) {
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
}

function isChecked(name: string): boolean {
  return (screen.getByLabelText(name) as HTMLInputElement).checked;
}

function isDisabled(name: string): boolean {
  return (screen.getByRole('button', { name }) as HTMLButtonElement).disabled;
}

async function confirm(label: string) {
  click('Review');
  await waitFor(() => expect(screen.getByRole('button', { name: label })).toBeTruthy());
  click(label);
  await waitFor(() => expect(calls()).toHaveLength(2));
}

const ruleNote =
  'A rule listed for a class must also be listed for every stricter class a tenant can reach. Review says if it is not.';

test('allowingAFeatureForAClassWarnsAndSendsTheWholeList', async () => {
  render(<PolicyFeature config={config} policy="default" {...none} />);
  expect(screen.getByRole('option', { name: 'web-search (web search)' })).toBeTruthy();
  expect(
    screen.getByRole('option', {
      name: 'unreviewed-fields (fields and betas Fennas has not reviewed)',
    }),
  ).toBeTruthy();
  choose('Feature', 'web-search');
  expect(screen.queryByText(/will be allowed to use/)).toBeNull();
  tick('internal');
  expect(
    screen.getByText('internal requests under policy default will be allowed to use web search.'),
  ).toBeTruthy();
  tick('restricted');
  expect(
    screen.getByText(
      'internal requests under policy default will be allowed to use web search. restricted requests under policy default will be allowed to use web search.',
    ),
  ).toBeTruthy();
  await confirm('Set feature');
  expect(calls().map((call) => `${call.method} ${call.url}`)).toEqual([
    'PUT /admin/v1/policies/default/features/web-search?dryRun=true',
    'PUT /admin/v1/policies/default/features/web-search',
  ]);
  for (const call of calls()) {
    expect(call.body).toEqual({ dataClasses: ['internal', 'restricted'] });
  }
});

test('imageCoveringExplainsTheBetaBeforeOptInAndKeepsItsConfigKey', async () => {
  render(<PolicyFeature config={config} policy="default" {...none} />);
  const betaFeatures = within(screen.getByRole('group', { name: 'Beta features' }));
  expect(betaFeatures.getByRole('option', { name: 'Hide sensitive text in images' })).toBeTruthy();
  choose('Feature', 'cover-images');
  expect(isChecked('public')).toBe(false);
  expect(screen.getByRole('combobox', {
    description: /Beta.*Anything it misses stays visible to the AI model.*trusted sources/,
  })).toBeTruthy();
  const setup = screen.getByText('Administrator setup').closest('details');
  expect(setup?.open).toBe(false);
  expect(setup?.textContent).toContain('FENNAS_ATTACHMENTS_ENABLED=true');
  tick('public');
  await confirm('Set feature');
  expect(calls()[1]).toMatchObject({
    url: '/admin/v1/policies/default/features/cover-images',
    body: { dataClasses: ['public'] },
  });
  choose('Feature', 'web-search');
  expect(screen.queryByText('Administrator setup')).toBeNull();
  expect(screen.queryByText('Beta', { exact: true })).toBeNull();
});

test('theFeatureStartsFromWhatThePolicyAllowsAndRemovingAClassDoesNotWarn', async () => {
  const allowed = {
    ...config,
    policies: config.policies.map((policy) =>
      policy.name === 'default'
        ? { ...policy, features: { 'remote-images': ['public', 'internal'] } }
        : policy,
    ),
  };
  render(<PolicyFeature config={allowed} policy="default" {...none} />);
  expect(isChecked('public')).toBe(true);
  expect(isChecked('internal')).toBe(true);
  tick('internal');
  expect(screen.queryByText(/will be allowed to use/)).toBeNull();
  await confirm('Set feature');
  expect(calls()[1]?.body).toEqual({ dataClasses: ['public'] });
  choose('Feature', 'provider-files');
  expect(isChecked('public')).toBe(false);
});

test('redactingADetectorForAClassSendsItsClassesAndNotesTheStricterRule', async () => {
  render(<PolicyDetector config={config} policy="default" rule="redact" {...none} />);
  expect(screen.getByText(ruleNote)).toBeTruthy();
  expect(isDisabled('Review')).toBe(true);
  type('Detector', 'card');
  tick('public');
  tick('restricted');
  expect(screen.queryByText(/will no longer be/)).toBeNull();
  await confirm('Set rule');
  expect(calls().map((call) => `${call.method} ${call.url}`)).toEqual([
    'PUT /admin/v1/policies/default/redact/card?dryRun=true',
    'PUT /admin/v1/policies/default/redact/card',
  ]);
  for (const call of calls()) {
    expect(call.body).toEqual({ dataClasses: ['public', 'restricted'] });
  }
});

test('theDetectorListOffersTheConfigsDetectorsAndAnotherNameCanBeTyped', () => {
  const { container } = render(
    <PolicyDetector config={config} policy="default" rule="redact" {...none} />,
  );
  const input = screen.getByLabelText('Detector');
  const list = container.querySelector(`datalist#${input.getAttribute('list')}`);
  expect([...(list?.querySelectorAll('option') ?? [])].map((option) => option.value)).toEqual(
    config.detectors,
  );
  type('Detector', 'my-pattern');
  expect(isDisabled('Review')).toBe(false);
});

test('anExistingRuleIsPreselectedAndDroppingAClassWarns', async () => {
  render(<PolicyDetector config={config} policy="default" rule="redact" {...none} />);
  type('Detector', 'email');
  expect(isChecked('internal')).toBe(true);
  expect(isChecked('public')).toBe(false);
  tick('internal');
  expect(
    screen.getByText('email will no longer be redacted for internal under policy default.'),
  ).toBeTruthy();
  await confirm('Set rule');
  expect(calls()[1]?.body).toEqual({ dataClasses: [] });
});

test('refusingUsesTheRefuseRouteAndSaysRefused', async () => {
  render(<PolicyDetector config={config} policy="strict" rule="refuse" {...none} />);
  expect(screen.getByRole('dialog', { name: 'Refuse for strict' })).toBeTruthy();
  type('Detector', 'private-key');
  expect(isChecked('restricted')).toBe(true);
  tick('restricted');
  expect(
    screen.getByText('private-key will no longer be refused for restricted under policy strict.'),
  ).toBeTruthy();
  await confirm('Set rule');
  expect(calls()[1]?.url).toBe('/admin/v1/policies/strict/refuse/private-key');
});

test('aRuleThatLeavesAStricterClassUnprotectedShowsTheServersSentenceAtReview', async () => {
  const sentence =
    "policies.default.redact.card lists 'internal' but not the stricter class 'restricted'";
  send.mockImplementation(async () => answer(422, { code: 'invalid_config', message: sentence }));
  render(<PolicyDetector config={config} policy="default" rule="redact" {...none} />);
  type('Detector', 'card');
  tick('internal');
  click('Review');
  expect((await screen.findByRole('alert')).textContent).toBe(sentence);
  expect(none.onClose).not.toHaveBeenCalled();
});

test('aNewPolicyNeedsAValidNameAndCanStartEmptyOrFromAnother', async () => {
  render(<AddPolicy config={config} {...none} />);
  expect(screen.getByText('No tenant uses it until you choose it for one.')).toBeTruthy();
  expect(isDisabled('Review')).toBe(true);
  type('Name', '-bad');
  expect(isDisabled('Review')).toBe(true);
  expect(screen.getByText(/Start with a letter or digit/)).toBeTruthy();
  type('Name', 'loose');
  expect(isDisabled('Review')).toBe(false);
  expect(
    [...(screen.getByLabelText('Start from') as HTMLSelectElement).options].map(
      (option) => option.value,
    ),
  ).toEqual(['', 'default', 'strict']);
  await confirm('Add policy');
  expect(calls().map((call) => `${call.method} ${call.url}`)).toEqual([
    'POST /admin/v1/policies?dryRun=true',
    'POST /admin/v1/policies',
  ]);
  for (const call of calls()) {
    expect(call.body).toEqual({ name: 'loose', from: null });
  }
});

test('aCopiedPolicySendsTheNameOfTheOneItStartsFrom', async () => {
  render(<AddPolicy config={config} {...none} />);
  type('Name', 'copy');
  choose('Start from', 'strict');
  await confirm('Add policy');
  expect(calls()[1]?.body).toEqual({ name: 'copy', from: 'strict' });
});

test('aPolicyATenantUsesCannotBeRemovedAndTheDialogOnlyOffersCancel', () => {
  render(<RemovePolicy config={config} policy="default" {...none} />);
  expect(
    screen.getByText(
      'Policy default is used by my-app, support-bot. Give them another policy first.',
    ),
  ).toBeTruthy();
  expect(screen.getAllByRole('button').map((button) => button.textContent)).toEqual(['Cancel']);
  expect(send).not.toHaveBeenCalled();
});

test('anUnusedPolicyWarnsItCannotBeUndoneAndIsDeleted', async () => {
  const spare = {
    ...config,
    policies: [
      ...config.policies,
      { name: 'spare', guards: [], features: {}, redact: {}, refuse: {} },
    ],
  };
  render(<RemovePolicy config={spare} policy="spare" {...none} />);
  expect(
    screen.getByText(
      "Policy spare is removed from fennas.yaml. The console can't undo this; the version before is kept in config-history.",
    ),
  ).toBeTruthy();
  await waitFor(() =>
    expect(
      (screen.getByRole('button', { name: 'Remove policy' }) as HTMLButtonElement).disabled,
    ).toBe(false),
  );
  click('Remove policy');
  await waitFor(() => expect(calls()).toHaveLength(2));
  expect(calls().map((call) => `${call.method} ${call.url} ${call.body}`)).toEqual([
    'DELETE /admin/v1/policies/spare?dryRun=true undefined',
    'DELETE /admin/v1/policies/spare undefined',
  ]);
});
