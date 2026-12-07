import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/preact';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { changeFixture, configManagedFixture } from '../../api/fixtures';
import { answer } from '../../testing';
import { AddGuard } from './AddGuard';
import { GuardSettings } from './GuardSettings';
import { RemoveGuard } from './RemoveGuard';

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

function type(label: string, value: string) {
  fireEvent.input(screen.getByLabelText(label), { target: { value } });
}

function addTo(legend: string, value: string) {
  type(`New entry for ${legend}`, value);
  click(`Add to ${legend}`);
}

function removeFrom(legend: string, value: string) {
  click(`Remove ${value} from ${legend}`);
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

test('raisingTheRequestSizeWarnsAndSendsOnlyItsOwnField', async () => {
  render(<GuardSettings config={config} policy="strict" index={1} {...none} />);
  expect((screen.getByLabelText('Largest request, in bytes') as HTMLInputElement).value).toBe(
    '65536',
  );
  expect(screen.queryByText(/will be let through/)).toBeNull();
  type('Largest request, in bytes', '131072');
  expect(screen.getByText('Requests up to 131072 bytes will be let through.')).toBeTruthy();
  await confirm('Change guard');
  expect(calls().map((call) => `${call.method} ${call.url}`)).toEqual([
    'PUT /admin/v1/policies/strict/guards/1?dryRun=true',
    'PUT /admin/v1/policies/strict/guards/1',
  ]);
  for (const call of calls()) {
    expect(call.body).toEqual({
      type: 'request-size',
      mode: null,
      maxBytes: 131072,
      regions: null,
      allow: null,
      refuse: null,
    });
  }
});

test('loweringTheRequestSizeDoesNotWarnAndAnInvalidSizeIsRefused', () => {
  render(<GuardSettings config={config} policy="strict" index={1} {...none} />);
  type('Largest request, in bytes', '1024');
  expect(screen.queryByText(/will be let through/)).toBeNull();
  expect(isDisabled('Review')).toBe(false);
  for (const bad of ['0', '-5', '1.5', 'ten', '']) {
    type('Largest request, in bytes', bad);
    expect(isDisabled('Review')).toBe(true);
  }
  type('Largest request, in bytes', 'ten');
  expect(screen.getByText('A whole number above 0')).toBeTruthy();
});

test('addingARegionForAClassWarnsAndSendsEveryClassWithRegions', async () => {
  render(<GuardSettings config={config} policy="default" index={0} {...none} />);
  expect(screen.getByText('The providers are in these regions: us, local.')).toBeTruthy();
  expect(screen.getByLabelText('Remove us from Regions for internal')).toBeTruthy();
  addTo('Regions for restricted', 'local');
  expect(screen.getByText('restricted data will be allowed to go to local.')).toBeTruthy();
  await confirm('Change guard');
  for (const call of calls()) {
    expect(call.url.startsWith('/admin/v1/policies/default/guards/0')).toBe(true);
    expect(call.body).toEqual({
      type: 'data-class',
      mode: null,
      maxBytes: null,
      regions: { internal: ['us', 'local'], restricted: ['local'] },
      allow: null,
      refuse: null,
    });
  }
});

test('leavingAClassWithNoRegionIsANoteNotAWarning', () => {
  render(<GuardSettings config={config} policy="default" index={0} {...none} />);
  removeFrom('Regions for internal', 'us');
  expect(screen.queryByText('internal data will be refused everywhere.')).toBeNull();
  removeFrom('Regions for internal', 'local');
  expect(screen.getByText('internal data will be refused everywhere.')).toBeTruthy();
  expect(screen.queryByText(/will be allowed to go to/)).toBeNull();
  expect(isDisabled('Review')).toBe(false);
});

test('takingAToolOffRefuseWarnsWhatWillBeLetThrough', async () => {
  render(<GuardSettings config={config} policy="default" index={1} {...none} />);
  removeFrom('Refuse these tools', 'shell');
  expect(screen.getByText('More tools will be let through: shell no longer refused.')).toBeTruthy();
  await confirm('Change guard');
  for (const call of calls()) {
    expect(call.body).toEqual({
      type: 'tool-names',
      mode: null,
      maxBytes: null,
      regions: null,
      allow: ['search', 'lookup_order'],
      refuse: [],
    });
  }
});

test('lengtheningOrEmptyingAllowOnlyWarnsAndNeedsAtLeastOneEntry', () => {
  render(<GuardSettings config={config} policy="default" index={1} {...none} />);
  addTo('Allow only these tools', 'browse*');
  expect(
    screen.getByText('More tools will be let through: browse* added to the allowed tools.'),
  ).toBeTruthy();
  removeFrom('Allow only these tools', 'browse*');
  expect(screen.queryByText(/More tools/)).toBeNull();
  removeFrom('Allow only these tools', 'search');
  removeFrom('Allow only these tools', 'lookup_order');
  expect(
    screen.getByText('More tools will be let through: every tool, as no list limits them.'),
  ).toBeTruthy();
  expect(isDisabled('Review')).toBe(false);
  removeFrom('Refuse these tools', 'shell');
  expect(isDisabled('Review')).toBe(true);
  expect(screen.getByText('* matches any run of characters.')).toBeTruthy();
});

test('aGuardThatIsNoLongerThereShowsNothing', () => {
  const { container } = render(
    <GuardSettings config={config} policy="strict" index={9} {...none} />,
  );
  expect(container.textContent).toBe('');
});

test('theServersSentenceForARefusedChangeIsShownInTheDialog', async () => {
  send.mockImplementation(async () =>
    answer(422, {
      code: 'invalid_config',
      message: 'policies.default has no data-class guard',
    }),
  );
  render(<GuardSettings config={config} policy="default" index={0} {...none} />);
  removeFrom('Regions for internal', 'us');
  click('Review');
  expect((await screen.findByRole('alert')).textContent).toBe(
    'policies.default has no data-class guard',
  );
  expect(none.onClose).not.toHaveBeenCalled();
});

test('aNewRequestSizeGuardStartsInMonitorAndNotesIt', async () => {
  render(<AddGuard config={config} policy="strict" {...none} />);
  const note =
    'It records what it would refuse and refuses nothing until you switch it to enforce.';
  expect(screen.getByText(note)).toBeTruthy();
  expect(screen.getByRole('tab', { name: 'Monitor first' }).getAttribute('aria-selected')).toBe(
    'true',
  );
  expect(isDisabled('Review')).toBe(true);
  type('Largest request, in bytes', '1000');
  await confirm('Add guard');
  expect(calls().map((call) => `${call.method} ${call.url}`)).toEqual([
    'POST /admin/v1/policies/strict/guards?dryRun=true',
    'POST /admin/v1/policies/strict/guards',
  ]);
  for (const call of calls()) {
    expect(call.body).toEqual({
      type: 'request-size',
      mode: 'monitor',
      maxBytes: 1000,
      regions: null,
      allow: null,
      refuse: null,
    });
  }
});

test('enforcingNowSendsEnforceAndDropsTheNote', async () => {
  render(<AddGuard config={config} policy="strict" {...none} />);
  fireEvent.click(screen.getByRole('tab', { name: 'Enforce now' }));
  expect(screen.queryByText(/records what it would refuse/)).toBeNull();
  type('Largest request, in bytes', '1000');
  await confirm('Add guard');
  expect((calls()[1]?.body as { mode: string }).mode).toBe('enforce');
});

test('aNewDataClassGuardSendsTheRegionsPerClassAndNeedsNoneToStart', async () => {
  render(<AddGuard config={config} policy="strict" {...none} />);
  fireEvent.change(screen.getByLabelText('Type'), {
    target: { value: 'data-class' },
  });
  expect(isDisabled('Review')).toBe(false);
  addTo('Regions for public', 'us');
  addTo('Regions for public', 'local');
  addTo('Regions for internal', 'us');
  await confirm('Add guard');
  expect(calls()[1]?.body).toEqual({
    type: 'data-class',
    mode: 'monitor',
    maxBytes: null,
    regions: { public: ['us', 'local'], internal: ['us'] },
    allow: null,
    refuse: null,
  });
});

test('aNewToolNamesGuardNeedsAnEntryAndSendsBothLists', async () => {
  render(<AddGuard config={config} policy="strict" {...none} />);
  fireEvent.change(screen.getByLabelText('Type'), {
    target: { value: 'tool-names' },
  });
  expect(isDisabled('Review')).toBe(true);
  addTo('Refuse these tools', 'shell*');
  expect(isDisabled('Review')).toBe(false);
  await confirm('Add guard');
  expect(calls()[1]?.body).toEqual({
    type: 'tool-names',
    mode: 'monitor',
    maxBytes: null,
    regions: null,
    allow: [],
    refuse: ['shell*'],
  });
});

test('changingTheTypeStartsTheFieldsAgain', () => {
  render(<AddGuard config={config} policy="strict" {...none} />);
  type('Largest request, in bytes', '1000');
  fireEvent.change(screen.getByLabelText('Type'), {
    target: { value: 'tool-names' },
  });
  fireEvent.change(screen.getByLabelText('Type'), {
    target: { value: 'request-size' },
  });
  expect((screen.getByLabelText('Largest request, in bytes') as HTMLInputElement).value).toBe('');
});

test('removingAGuardWarnsWhoUsesThePolicyAndSendsNoBody', async () => {
  render(<RemoveGuard config={config} policy="default" index={1} {...none} />);
  expect(
    screen.getByText(
      'Policy default will no longer check tool-names. It is used by my-app, support-bot.',
    ),
  ).toBeTruthy();
  await waitFor(() =>
    expect(
      (
        screen.getByRole('button', {
          name: 'Remove guard',
        }) as HTMLButtonElement
      ).disabled,
    ).toBe(false),
  );
  click('Remove guard');
  await waitFor(() => expect(calls()).toHaveLength(2));
  expect(calls().map((call) => `${call.method} ${call.url} ${call.body}`)).toEqual([
    'DELETE /admin/v1/policies/default/guards/1?dryRun=true undefined',
    'DELETE /admin/v1/policies/default/guards/1 undefined',
  ]);
});

test('aPolicyNoTenantUsesIsSaidToHaveNoUsers', () => {
  const alone = { ...config, tenants: [] };
  render(<RemoveGuard config={alone} policy="default" index={0} {...none} />);
  expect(
    screen.getByText('Policy default will no longer check data-class. It is used by no tenant.'),
  ).toBeTruthy();
});

test('removingTheLastDataClassGuardShowsTheReadersSentence', async () => {
  const sentence =
    "policies.strict has no data-class guard, so data class 'restricted' would not be enforced";
  send.mockImplementation(async () => answer(422, { code: 'invalid_config', message: sentence }));
  render(<RemoveGuard config={config} policy="strict" index={0} {...none} />);
  expect((await screen.findByRole('alert')).textContent).toBe(sentence);
});
