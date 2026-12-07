import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/preact';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { changeFixture, configManagedFixture } from '../../api/fixtures';
import type { ConfigView } from '../../api/types';
import { answer } from '../../testing';
import { RemoveBudget } from './RemoveBudget';
import { ShowCosts } from './ShowCosts';
import { TenantLimits } from './TenantLimits';
import { UserHeader } from './UserHeader';

const send = vi.fn();
const config = configManagedFixture;

beforeEach(() => {
  send.mockReset();
  send.mockImplementation(async () => answer(200, changeFixture));
  vi.stubGlobal('fetch', send);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function calls(): { url: string; method: string; body: unknown; match: string }[] {
  return send.mock.calls.map(([url, init]) => ({
    url,
    method: init.method,
    body: init.body === undefined ? undefined : JSON.parse(init.body),
    match: init.headers['If-Match'],
  }));
}

function type(label: string, value: string) {
  fireEvent.input(screen.getByLabelText(label), { target: { value } });
}

function click(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
}

function limits(tenant: string, view: ConfigView = config) {
  const onChanged = vi.fn();
  render(<TenantLimits config={view} tenant={tenant} onChanged={onChanged} onClose={vi.fn()} />);
  return onChanged;
}

test('limitsStartFromTheTenantsAndAnEmptiedOneIsSentAsNull', async () => {
  const onChanged = limits('research');
  expect((screen.getByLabelText('Requests a minute') as HTMLInputElement).value).toBe('30');
  expect((screen.getByLabelText('Tokens a minute') as HTMLInputElement).value).toBe('');
  expect((screen.getByLabelText('Calls at once') as HTMLInputElement).value).toBe('2');
  type('Requests a minute', '45');
  type('Calls at once', '');
  type('Tokens a minute', '9000');
  click('Review');
  await screen.findByRole('group');
  click('Set limits');
  await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
  expect(calls().map((call) => call.url)).toEqual([
    '/admin/v1/tenants/research/limits?dryRun=true',
    '/admin/v1/tenants/research/limits',
  ]);
  for (const call of calls()) {
    expect(call.method).toBe('PUT');
    expect(call.match).toBe(`"${config.version}"`);
    expect(call.body).toEqual({ requestsPerMinute: 45, tokensPerMinute: 9000, concurrent: null });
  }
});

test('emptyingASetLimitWarnsAndNamesTheLimit', () => {
  limits('research');
  expect(screen.queryByText(/will have no limit/)).toBeNull();
  type('Requests a minute', '');
  expect(
    screen.getByText(
      'research will have no limit on requests a minute. Only its budget holds it back.',
    ),
  ).toBeTruthy();
  type('Calls at once', '');
  expect(screen.getByText(/no limit on requests a minute and calls at once\./)).toBeTruthy();
});

test('leavingAnUnsetLimitEmptyDoesNotWarn', () => {
  limits('my-app');
  fireEvent.input(screen.getByLabelText('Calls at once'), { target: { value: '3' } });
  fireEvent.input(screen.getByLabelText('Calls at once'), { target: { value: '' } });
  expect(screen.queryByText(/will have no limit/)).toBeNull();
});

test('aLimitMustBeEmptyOrAWholeNumberAboveZero', () => {
  limits('research');
  const review = screen.getByRole('button', { name: 'Review' }) as HTMLButtonElement;
  for (const bad of ['0', '-1', '1.5', 'ten', '1e3', '00']) {
    type('Requests a minute', bad);
    expect(review.disabled).toBe(true);
    expect(screen.getByText('A whole number above 0, or empty for no limit')).toBeTruthy();
  }
  for (const good of ['', '1', '600']) {
    type('Requests a minute', good);
    expect(review.disabled).toBe(false);
  }
});

test('removingABudgetDryRunsOnOpenAndThenDeletesWithTheVersion', async () => {
  const onChanged = vi.fn();
  render(
    <RemoveBudget config={config} tenant="support-bot" onChanged={onChanged} onClose={vi.fn()} />,
  );
  expect(
    screen.getByText(
      'Nothing will cap what support-bot spends. What it has spent stays in the audit trail and the usage report.',
    ),
  ).toBeTruthy();
  await screen.findByRole('group');
  click('Remove budget');
  await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
  expect(calls()).toEqual([
    {
      url: '/admin/v1/tenants/support-bot/budget?dryRun=true',
      method: 'DELETE',
      body: undefined,
      match: `"${config.version}"`,
    },
    {
      url: '/admin/v1/tenants/support-bot/budget',
      method: 'DELETE',
      body: undefined,
      match: `"${config.version}"`,
    },
  ]);
});

test('showingCostsSendsTrueWithTheNoteAndHidingSendsFalse', async () => {
  const { unmount } = render(
    <ShowCosts config={config} tenant="research" onChanged={vi.fn()} onClose={vi.fn()} />,
  );
  expect(
    screen.getByText(
      'Each answer to research will carry what the call cost in the X-Fennas-Cost header, and research may ask for dry runs.',
    ),
  ).toBeTruthy();
  await screen.findByRole('group');
  click('Show costs');
  await waitFor(() => expect(calls()).toHaveLength(2));
  expect(calls().map((call) => call.body)).toEqual([{ showCosts: true }, { showCosts: true }]);
  expect(calls()[1]!.url).toBe('/admin/v1/tenants/research/show-costs');
  unmount();
  cleanup();
  send.mockClear();
  render(<ShowCosts config={config} tenant="support-bot" onChanged={vi.fn()} onClose={vi.fn()} />);
  expect(screen.getByText('Answers to support-bot will no longer carry their cost.')).toBeTruthy();
  await screen.findByRole('group');
  click('Hide costs');
  await waitFor(() => expect(calls()).toHaveLength(2));
  expect(calls().map((call) => call.body)).toEqual([{ showCosts: false }, { showCosts: false }]);
});

test('theUserHeaderStartsFromTheTenantsAndAnEmptiedOneIsSentAsNull', async () => {
  render(<UserHeader config={config} tenant="research" onChanged={vi.fn()} onClose={vi.fn()} />);
  expect((screen.getByLabelText('Header name') as HTMLInputElement).value).toBe('X-User-Id');
  expect(screen.getByText(/keyed hash of this header's value/)).toBeTruthy();
  type('Header name', 'X-Tenant-User');
  click('Review');
  await screen.findByRole('group');
  expect(screen.getByRole('button', { name: 'Set header' })).toBeTruthy();
  type('Header name', '');
  expect(screen.getByRole('button', { name: 'Review' })).toBeTruthy();
  click('Review');
  await screen.findByRole('group');
  click('Stop recording users');
  await waitFor(() => expect(calls()).toHaveLength(3));
  expect(calls().map((call) => call.body)).toEqual([
    { userHeader: 'X-Tenant-User' },
    { userHeader: null },
    { userHeader: null },
  ]);
  expect(calls()[2]!.url).toBe('/admin/v1/tenants/research/user-header');
});

test('aHeaderNameIsLettersDigitsAndHyphens', () => {
  render(<UserHeader config={config} tenant="my-app" onChanged={vi.fn()} onClose={vi.fn()} />);
  const review = screen.getByRole('button', { name: 'Review' }) as HTMLButtonElement;
  for (const bad of ['X User', 'X_User', 'X:User', 'é']) {
    type('Header name', bad);
    expect(review.disabled).toBe(true);
    expect(screen.getByText('Letters, digits and hyphens, such as X-User-Id')).toBeTruthy();
  }
  for (const good of ['', 'X-User-Id', 'a1']) {
    type('Header name', good);
    expect(review.disabled).toBe(false);
  }
});

test('withTheAuditTrailOffTheHeaderCannotBeSet', () => {
  const off: ConfigView = { ...config, audit: { ...config.audit, mode: 'off' } };
  render(<UserHeader config={off} tenant="my-app" onChanged={vi.fn()} onClose={vi.fn()} />);
  expect((screen.getByLabelText('Header name') as HTMLInputElement).disabled).toBe(true);
  expect(screen.getByText('Needs the audit trail, where the user is recorded.')).toBeTruthy();
  expect((screen.getByRole('button', { name: 'Review' }) as HTMLButtonElement).disabled).toBe(true);
});
