import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/preact';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { changeFixture, configManagedFixture } from '../../api/fixtures';
import type { ConfigView } from '../../api/types';
import { answer } from '../../testing';
import { AddTenant } from './AddTenant';
import { RemoveTenant } from './RemoveTenant';
import { TenantDataClass } from './TenantDataClass';
import { TenantModels } from './TenantModels';
import { TenantPolicy } from './TenantPolicy';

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

const none = { onChanged: vi.fn(), onClose: vi.fn() };

test('addingAModelWarnsAndSendsTheWholeList', async () => {
  render(<TenantModels config={config} tenant="research" {...none} />);
  expect((screen.getByLabelText('qwen3') as HTMLInputElement).checked).toBe(true);
  expect(screen.queryByText(/will be able to call/)).toBeNull();
  tick('gpt-fast');
  expect(screen.getByText('research will be able to call gpt-fast.')).toBeTruthy();
  tick('claude-sonnet');
  expect(screen.getByText('research will be able to call gpt-fast, claude-sonnet.')).toBeTruthy();
  click('Review');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Set models' })).toBeTruthy());
  click('Set models');
  await waitFor(() => expect(calls()).toHaveLength(2));
  expect(calls().map((call) => call.url)).toEqual([
    '/admin/v1/tenants/research/models?dryRun=true',
    '/admin/v1/tenants/research/models',
  ]);
  for (const call of calls()) {
    expect(call.method).toBe('PUT');
    expect(call.match).toBe(`"${config.version}"`);
    expect(call.body).toEqual({ models: ['qwen3', 'gpt-fast', 'claude-sonnet'] });
  }
});

test('tickingNothingWarnsThatEveryCallIsAnsweredAsModelNotFound', () => {
  render(<TenantModels config={config} tenant="research" {...none} />);
  tick('qwen3');
  expect(
    screen.getByText('With no models, every call from research is answered as model not found.'),
  ).toBeTruthy();
});

test('removingAModelIsNotWarnedAbout', () => {
  render(<TenantModels config={config} tenant="support-bot" {...none} />);
  tick('gpt-fast');
  expect(screen.queryByRole('alert')).toBeNull();
  expect(screen.queryByText(/will be able to call/)).toBeNull();
});

test('thePolicyMustDifferAndWarnsOfTheSwitch', async () => {
  render(<TenantPolicy config={config} tenant="research" {...none} />);
  expect((screen.getByLabelText('Policy') as HTMLSelectElement).value).toBe('strict');
  expect((screen.getByRole('button', { name: 'Review' }) as HTMLButtonElement).disabled).toBe(true);
  choose('Policy', 'default');
  expect(
    screen.getByText(
      "research's calls will be checked by policy default instead of strict as soon as this is written.",
    ),
  ).toBeTruthy();
  click('Review');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Use default' })).toBeTruthy());
  click('Use default');
  await waitFor(() => expect(calls()).toHaveLength(2));
  expect(calls().map((call) => call.body)).toEqual([{ policy: 'default' }, { policy: 'default' }]);
  expect(calls()[1]!.url).toBe('/admin/v1/tenants/research/policy');
});

test('aLessStrictDataClassWarnsAndAStricterOneNotes', async () => {
  render(<TenantDataClass config={config} tenant="research" {...none} />);
  expect((screen.getByLabelText('Data class') as HTMLSelectElement).value).toBe('restricted');
  choose('Data class', 'internal');
  expect(
    screen.getByText(
      "internal is less strict than restricted. research's calls may reach more regions, and fewer redaction rules may apply.",
    ),
  ).toBeTruthy();
  cleanup();
  render(<TenantDataClass config={config} tenant="my-app" {...none} />);
  choose('Data class', 'restricted');
  expect(
    screen.getByText('Calls are refused if no provider region is allowed for restricted.'),
  ).toBeTruthy();
  expect(screen.queryByText(/less strict/)).toBeNull();
  click('Review');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Set data class' })).toBeTruthy());
  click('Set data class');
  await waitFor(() => expect(calls()).toHaveLength(2));
  expect(calls().map((call) => call.body)).toEqual([
    { dataClass: 'restricted' },
    { dataClass: 'restricted' },
  ]);
  expect(calls()[1]!.url).toBe('/admin/v1/tenants/my-app/data-class');
});

test('theDataClassMustDiffer', () => {
  render(<TenantDataClass config={config} tenant="research" {...none} />);
  const review = screen.getByRole('button', { name: 'Review' }) as HTMLButtonElement;
  expect(review.disabled).toBe(true);
  choose('Data class', 'public');
  expect(review.disabled).toBe(false);
  choose('Data class', 'restricted');
  expect(review.disabled).toBe(true);
});

test('aTenantNameStartsWithALetterOrDigitAndHasAllowedCharacters', () => {
  render(<AddTenant config={config} {...none} />);
  const review = screen.getByRole('button', { name: 'Review' }) as HTMLButtonElement;
  choose('Data class', 'internal');
  for (const bad of ['-a', '.a', 'a b', 'a/b', 'é', 'a'.repeat(129)]) {
    type('Name', bad);
    expect(review.disabled).toBe(true);
    expect(screen.getByText(/Start with a letter or digit/)).toBeTruthy();
  }
  for (const good of ['a', '9', 'team.a_b:c-d', 'a'.repeat(128)]) {
    type('Name', good);
    expect(review.disabled).toBe(false);
  }
});

test('addingATenantSendsNullForAnUnsetPolicyAndTheNoteShows', async () => {
  render(<AddTenant config={config} {...none} />);
  expect(
    screen.getByText(
      'It has no key yet; create one under Keys. It has no budget or rate limits until you set them.',
    ),
  ).toBeTruthy();
  expect((screen.getByRole('button', { name: 'Review' }) as HTMLButtonElement).disabled).toBe(true);
  type('Name', 'second');
  expect((screen.getByRole('button', { name: 'Review' }) as HTMLButtonElement).disabled).toBe(true);
  choose('Data class', 'internal');
  tick('qwen3');
  click('Review');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Add tenant' })).toBeTruthy());
  click('Add tenant');
  await waitFor(() => expect(calls()).toHaveLength(2));
  expect(calls().map((call) => call.url)).toEqual([
    '/admin/v1/tenants?dryRun=true',
    '/admin/v1/tenants',
  ]);
  for (const call of calls()) {
    expect(call.method).toBe('POST');
    expect(call.match).toBe(`"${config.version}"`);
    expect(call.body).toEqual({
      name: 'second',
      models: ['qwen3'],
      dataClass: 'internal',
      policy: null,
    });
  }
});

test('withoutDataClassesTheFormHasNoDataClassSelectAndSendsNull', async () => {
  const plain: ConfigView = { ...config, dataClasses: [] };
  render(<AddTenant config={plain} {...none} />);
  expect(screen.queryByLabelText('Data class')).toBeNull();
  type('Name', 'second');
  choose('Policy', 'strict');
  click('Review');
  await waitFor(() => expect(calls()).toHaveLength(1));
  expect(calls()[0]!.body).toEqual({
    name: 'second',
    models: [],
    dataClass: null,
    policy: 'strict',
  });
});

test('aTenantWithKeysCannotBeRemovedAndNothingIsSent', () => {
  const onClose = vi.fn();
  render(<RemoveTenant config={config} tenant="support-bot" onChanged={vi.fn()} onClose={onClose} />);
  expect(screen.getByText('support-bot still has 2 keys. Revoke them first.')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Remove tenant' })).toBeNull();
  click('Cancel');
  expect(onClose).toHaveBeenCalledTimes(1);
  expect(send).not.toHaveBeenCalled();
});

test('oneKeyIsSaidInTheSingular', () => {
  render(<RemoveTenant config={config} tenant="research" {...none} />);
  expect(screen.getByText('research still has 1 key. Revoke them first.')).toBeTruthy();
});

test('aTenantWithoutKeysIsRemovedWithItsWarning', async () => {
  const bare: ConfigView = { ...config, keys: config.keys.filter((key) => key.tenant !== 'research') };
  const onChanged = vi.fn();
  render(<RemoveTenant config={bare} tenant="research" onChanged={onChanged} onClose={vi.fn()} />);
  expect(
    screen.getByText(
      "research is removed from fennas.yaml with its budget and limits. Its past calls stay in the audit trail. The console can't undo this; the version before is kept in config-history.",
    ),
  ).toBeTruthy();
  await screen.findByRole('group');
  click('Remove tenant');
  await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
  expect(calls().map((call) => `${call.method} ${call.url}`)).toEqual([
    'DELETE /admin/v1/tenants/research?dryRun=true',
    'DELETE /admin/v1/tenants/research',
  ]);
  expect(calls()[1]!.body).toBeUndefined();
});
