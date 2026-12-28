import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/preact';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { configFixture, configManagedFixture, createdKeyFixture } from '../api/fixtures';
import type { ConfigView, KeyView } from '../api/types';
import { Toasts } from '../ui/Toast';
import { CreateKey } from './CreateKey';
import { answer } from '../testing';

const send = vi.fn();
const write = vi.fn();

function open(config: ConfigView = configManagedFixture) {
  const onChanged = vi.fn();
  const onClose = vi.fn();
  render(
    <>
      <CreateKey config={config} onChanged={onChanged} onClose={onClose} />
      <Toasts />
    </>,
  );
  return { onChanged, onClose };
}

async function create(tenant = 'my-app') {
  fireEvent.change(screen.getByLabelText('Tenant'), { target: { value: tenant } });
  fireEvent.click(screen.getByRole('button', { name: 'Create key' }));
  await screen.findByRole('dialog', { name: 'Copy the key now' });
}

function clipboard(present: boolean) {
  Object.defineProperty(navigator, 'clipboard', {
    value: present ? { writeText: write } : undefined,
    configurable: true,
  });
}

beforeEach(() => {
  send.mockReset();
  write.mockReset();
  write.mockResolvedValue(undefined);
  clipboard(true);
  vi.stubGlobal('fetch', send);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

test('theFirstStepAsksForATenantAndDefaultsToInference', () => {
  open();
  expect(screen.getByRole('dialog', { name: 'Create a key' })).toBeTruthy();
  expect((screen.getByLabelText('Scope') as HTMLSelectElement).value).toBe('inference');
  expect(screen.getByText(/Fennas keeps the scope and key hash, not the credential/)).toBeTruthy();
  expect(screen.queryByRole('group')).toBeNull();
  expect((screen.getByRole('button', { name: 'Create key' }) as HTMLButtonElement).disabled).toBe(
    true,
  );
});

test('withOneTenantItIsAlreadyChosen', () => {
  open(configFixture);
  expect((screen.getByLabelText('Tenant') as HTMLSelectElement).value).toBe('my-app');
  expect((screen.getByRole('button', { name: 'Create key' }) as HTMLButtonElement).disabled).toBe(
    false,
  );
});

test('creatingShowsTheKeyOnceAndSendsThePathAndTheVersion', async () => {
  send.mockResolvedValue(answer(200, createdKeyFixture));
  const { onClose } = open();
  await create();
  const [path, init] = send.mock.calls[0]!;
  expect(path).toBe('/admin/v1/tenants/my-app/keys');
  expect(init.method).toBe('POST');
  expect(init.body).toBeUndefined();
  expect(init.headers['If-Match']).toBe(`"${configManagedFixture.version}"`);
  const input = screen.getByLabelText('API key for my-app') as HTMLInputElement;
  expect(input.value).toBe(createdKeyFixture.key);
  expect(input.readOnly).toBe(true);
  expect(screen.getByRole('group').textContent).toContain('mode: enforce');
  expect(input.getAttribute('autocomplete')).toBe('off');
  expect(screen.getByText(/This is the only time the key is shown/)).toBeTruthy();
  expect(onClose).not.toHaveBeenCalled();
  expect(document.body.textContent).not.toContain('Written. Config version fen_');
});

test('escapeAndTheBackdropDoNotCloseTheKeyStep', async () => {
  send.mockResolvedValue(answer(200, createdKeyFixture));
  const { onClose } = open();
  await create();
  fireEvent.keyDown(document, { key: 'Escape' });
  fireEvent.click(document.querySelector('[aria-hidden="true"][class*=backdrop]')!);
  expect(screen.getByRole('dialog', { name: 'Copy the key now' })).toBeTruthy();
  expect(onClose).not.toHaveBeenCalled();
});

test('doneClosesAndTheKeyIsNowhereInTheDocument', async () => {
  send.mockResolvedValue(answer(200, createdKeyFixture));
  const { onChanged, onClose } = open();
  await create();
  fireEvent.click(screen.getByRole('button', { name: 'Done' }));
  expect(onClose).toHaveBeenCalledTimes(1);
  expect(onChanged).toHaveBeenCalled();
  cleanup();
  expect(document.body.textContent).not.toContain(createdKeyFixture.key);
  expect(document.querySelector('input')).toBeNull();
});

test('theKeyIsInNoToastAndNoStorage', async () => {
  send.mockResolvedValue(answer(200, createdKeyFixture));
  open();
  await create();
  expect(
    screen
      .getAllByRole('status')
      .map((item) => item.textContent)
      .join(),
  ).not.toContain(createdKeyFixture.key);
  expect(JSON.stringify({ ...localStorage })).not.toContain(createdKeyFixture.key);
});

test('copyWritesTheKeyAndSaysCopied', async () => {
  send.mockResolvedValue(answer(200, createdKeyFixture));
  open();
  await create();
  fireEvent.click(screen.getByRole('button', { name: 'Copy' }));
  await screen.findByRole('button', { name: 'Copied' });
  expect(write).toHaveBeenCalledWith(createdKeyFixture.key);
});

test('withoutAClipboardThereIsNoCopyButton', async () => {
  clipboard(false);
  send.mockResolvedValue(answer(200, createdKeyFixture));
  open();
  await create();
  expect(screen.queryByRole('button', { name: 'Copy' })).toBeNull();
  expect(screen.getByRole('button', { name: 'Done' })).toBeTruthy();
});

const old = { id: 'a81d07b4Xp2R', tenant: 'support-bot' };

function rotate(replaces: KeyView = old) {
  const onChanged = vi.fn();
  const onClose = vi.fn();
  render(
    <>
      <CreateKey config={configManagedFixture} replaces={replaces} onChanged={onChanged} onClose={onClose} />
      <Toasts />
    </>,
  );
  return { onChanged, onClose };
}

async function rotated() {
  send.mockResolvedValueOnce(answer(200, { ...createdKeyFixture, tenant: 'support-bot' }));
  fireEvent.click(screen.getByRole('button', { name: 'Create key' }));
  await screen.findByRole('dialog', { name: 'Copy the key now' });
}

test('rotatingFixesTheTenantAndSaysTheOldKeyKeepsWorking', () => {
  rotate();
  expect(screen.getByRole('dialog', { name: 'Rotate key a81d07b4Xp2R' })).toBeTruthy();
  expect(
    screen.getByText(
      'Creates a new inference key for support-bot. Key a81d07b4Xp2R keeps working until you revoke it.',
    ),
  ).toBeTruthy();
  expect(screen.queryByLabelText('Tenant')).toBeNull();
});

test('rotating a receipt key preserves its read-only scope', async () => {
  rotate({ ...old, scope: 'receipts' });
  expect(screen.queryByLabelText('Scope')).toBeNull();
  await rotated();
  expect(send.mock.calls[0]![0]).toBe('/admin/v1/tenants/support-bot/keys?scope=receipts');
  expect(screen.getByLabelText('Receipt key for support-bot')).toBeTruthy();
});

test('rotatingCreatesForTheSameTenantThenRevokingSendsTheDeleteWithTheNewVersion', async () => {
  const { onChanged, onClose } = rotate();
  await rotated();
  expect(send.mock.calls[0]![0]).toBe('/admin/v1/tenants/support-bot/keys');
  expect(
    screen.getByText(
      'Move your application to the new key first. Calls with the old key get 401 as soon as it is revoked.',
    ),
  ).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Done' })).toBeNull();
  send.mockResolvedValueOnce(answer(200, { version: 'v2', previous: 'v1', changed: true, diff: '' }));
  fireEvent.click(screen.getByRole('button', { name: 'Revoke a81d07b4Xp2R now' }));
  await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  const [path, init] = send.mock.calls[1]!;
  expect(path).toBe('/admin/v1/keys/a81d07b4Xp2R');
  expect(init.method).toBe('DELETE');
  expect(init.headers['If-Match']).toBe(`"${createdKeyFixture.version}"`);
  expect(onChanged).toHaveBeenCalled();
  cleanup();
  expect(document.body.textContent).not.toContain(createdKeyFixture.key);
});

test('keepingTheOldKeySendsNothingMoreAndClosesWithoutTheKey', async () => {
  const { onClose } = rotate();
  await rotated();
  fireEvent.click(screen.getByRole('button', { name: 'Keep a81d07b4Xp2R for now' }));
  expect(onClose).toHaveBeenCalledTimes(1);
  expect(send).toHaveBeenCalledTimes(1);
  cleanup();
  expect(document.body.textContent).not.toContain(createdKeyFixture.key);
});

test('aFailedRevokeShowsTheMessageAndKeepsTheKeyOnScreen', async () => {
  const { onClose } = rotate();
  await rotated();
  send.mockResolvedValueOnce(answer(404, { code: 'not_found', message: 'No such key' }));
  fireEvent.click(screen.getByRole('button', { name: 'Revoke a81d07b4Xp2R now' }));
  await screen.findByText('No such key');
  expect(onClose).not.toHaveBeenCalled();
  expect(screen.getByLabelText('API key for support-bot')).toBeTruthy();
});

test('anUnknownTenantStaysInTheFirstStepWithTheMessage', async () => {
  send.mockResolvedValue(
    answer(404, { code: 'tenant_not_found', message: 'No tenant named my-app' }),
  );
  const { onClose } = open();
  fireEvent.change(screen.getByLabelText('Tenant'), { target: { value: 'my-app' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create key' }));
  await waitFor(() => expect(screen.getByText('No tenant named my-app')).toBeTruthy());
  expect(screen.getByRole('dialog', { name: 'Create a key' })).toBeTruthy();
  expect(onClose).not.toHaveBeenCalled();
});
