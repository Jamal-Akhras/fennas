import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/preact';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { put } from '../api/client';
import { changeFixture, configManagedFixture, configRewrittenFixture } from '../api/fixtures';
import type { ConfigChange, ConfigView } from '../api/types';
import { answer } from '../testing';
import { Toasts } from '../ui/Toast';
import { ConfirmEdit } from './ConfirmEdit';

const fetcher = vi.fn();

type Options = { inputs?: string; warning?: string };

function open(config: ConfigView, options: Options = {}) {
  const onClose = vi.fn();
  const onChanged = vi.fn();
  const ui = (inputs?: string) => (
    <>
      <ConfirmEdit
        title="Budget for my-app"
        send={(dryRun) =>
          put<ConfigChange>(
            '/tenants/my-app/budget',
            { limit: '30', period: 'daily' },
            config.version,
            dryRun,
          )
        }
        inputs={inputs}
        config={config}
        warning={options.warning}
        confirmLabel="Set budget"
        onChanged={onChanged}
        onClose={onClose}
      >
        Change the budget.
      </ConfirmEdit>
      <Toasts />
    </>
  );
  const view = render(ui(options.inputs));
  return { ui, rerender: view.rerender, onClose, onChanged };
}

function paths(): string[] {
  return fetcher.mock.calls.map((call) => `${call[1].method} ${call[0]}`);
}

function button(name: string): HTMLButtonElement {
  return screen.getByRole('button', { name }) as HTMLButtonElement;
}

beforeEach(() => {
  fetcher.mockReset();
  fetcher.mockImplementation(async () => answer(200, changeFixture));
  vi.stubGlobal('fetch', fetcher);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

test('withoutInputsItPreviewsOnOpeningAndEnablesTheButtonOnlyWithTheDiff', async () => {
  open(configRewrittenFixture);
  expect(button('Set budget').disabled).toBe(true);
  expect(screen.queryByRole('group')).toBeNull();
  expect(screen.getByRole('dialog').querySelector('[aria-busy="true"]')).toBeTruthy();
  await screen.findByRole('group');
  expect(screen.getByRole('heading', { name: 'What changes in fennas.yaml' })).toBeTruthy();
  expect(screen.getByText('mode: enforce', { exact: false })).toBeTruthy();
  expect(button('Set budget').disabled).toBe(false);
  expect(paths()).toEqual(['PUT /admin/v1/tenants/my-app/budget?dryRun=true']);
});

test('withInputsNothingIsSentUntilReviewIsPressed', async () => {
  open(configRewrittenFixture, { inputs: '30|daily' });
  expect(fetcher).not.toHaveBeenCalled();
  expect(screen.queryByRole('button', { name: 'Set budget' })).toBeNull();
  fireEvent.click(button('Review'));
  await screen.findByRole('group');
  expect(paths()).toEqual(['PUT /admin/v1/tenants/my-app/budget?dryRun=true']);
  expect(button('Set budget').disabled).toBe(false);
  expect(screen.queryByRole('button', { name: 'Review' })).toBeNull();
});

test('confirmingAfterTheReviewWritesWithoutDryRun', async () => {
  const { onChanged, onClose } = open(configRewrittenFixture);
  await screen.findByRole('group');
  fireEvent.click(button('Set budget'));
  await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  expect(paths()).toEqual([
    'PUT /admin/v1/tenants/my-app/budget?dryRun=true',
    'PUT /admin/v1/tenants/my-app/budget',
  ]);
  expect(fetcher.mock.calls[1]?.[1].headers['If-Match']).toBe(
    `"${configRewrittenFixture.version}"`,
  );
  expect(onChanged).toHaveBeenCalledTimes(1);
});

test('changingTheInputsAfterAReviewHidesTheDiffAndBringsReviewBack', async () => {
  const { ui, rerender } = open(configRewrittenFixture, { inputs: '30|daily' });
  fireEvent.click(button('Review'));
  await screen.findByRole('group');
  rerender(ui('31|daily'));
  await waitFor(() => expect(screen.queryByRole('group')).toBeNull());
  expect(button('Review').disabled).toBe(false);
  expect(screen.queryByRole('button', { name: 'Set budget' })).toBeNull();
});

test('aReviewThatChangesNothingShowsTheBannerAndKeepsTheButtonDisabled', async () => {
  fetcher.mockImplementation(async () =>
    answer(200, { ...changeFixture, changed: false, diff: '' }),
  );
  open(configRewrittenFixture);
  expect(await screen.findByText('Nothing to change. The config already says this.')).toBeTruthy();
  expect(screen.queryByRole('group')).toBeNull();
  expect(button('Set budget').disabled).toBe(true);
});

test('a422ShowsTheServersMessageAndTheButtonStaysReview', async () => {
  fetcher.mockImplementation(async () =>
    answer(422, { code: 'invalid_config', message: 'tenants.my-app: no such policy' }),
  );
  const { onClose } = open(configRewrittenFixture, { inputs: '30|daily' });
  fireEvent.click(button('Review'));
  expect((await screen.findByRole('alert')).textContent).toBe('tenants.my-app: no such policy');
  expect(button('Review').disabled).toBe(false);
  expect(onClose).not.toHaveBeenCalled();
});

test('a412ToastsReloadsTheViewAndCloses', async () => {
  fetcher.mockImplementation(async () =>
    answer(412, { code: 'config_changed', message: 'fennas.yaml was changed by hand' }),
  );
  const { onChanged, onClose } = open(configRewrittenFixture);
  await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  expect(await screen.findByText('fennas.yaml was changed by hand')).toBeTruthy();
  expect(onChanged).toHaveBeenCalledTimes(1);
});

test('withEditsOffThereIsNoWriteButtonButTheSentenceCopyAndReload', async () => {
  const config: ConfigView = { ...configManagedFixture, edits: 'read-only' };
  open(config);
  await screen.findByRole('group');
  expect(screen.getByRole('heading', { name: 'What to change in fennas.yaml' })).toBeTruthy();
  expect(
    screen.getByText(
      "Edits are off, so the console can't write this. Make the change in the file, then reload.",
    ),
  ).toBeTruthy();
  expect(screen.getByRole('button', { name: 'Copy' })).toBeTruthy();
  expect(screen.getByRole('button', { name: 'Reload' })).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Set budget' })).toBeNull();
  expect(screen.queryByText(/This is the first change made from the console/)).toBeNull();
  expect(paths()).toEqual(['PUT /admin/v1/tenants/my-app/budget?dryRun=true']);
});

test('withEditsOnAndNotRewrittenTheFirstWriteBannerShowsWithTheDiff', async () => {
  open(configManagedFixture);
  await screen.findByRole('group');
  expect(screen.getByText(/This is the first change made from the console/)).toBeTruthy();
  cleanup();
  open(configRewrittenFixture);
  await screen.findByRole('group');
  expect(screen.queryByText(/This is the first change made from the console/)).toBeNull();
});

test('focusStaysOnCancelWhenThereIsAWarning', async () => {
  open(configRewrittenFixture, { warning: 'Every call is refused.' });
  expect(document.activeElement).toBe(button('Cancel'));
  await screen.findByRole('group');
  expect(screen.getByText('Every call is refused.')).toBeTruthy();
  expect(document.activeElement).toBe(button('Cancel'));
});

test('focusMovesToTheWriteButtonOnceTheDiffIsThereWithoutAWarning', async () => {
  open(configRewrittenFixture);
  await screen.findByRole('group');
  await waitFor(() => expect(document.activeElement).toBe(button('Set budget')));
});

test('withExplainItSendsNoDryRunAndCallsOnConfirm', async () => {
  const onConfirm = vi.fn().mockResolvedValue(undefined);
  const onClose = vi.fn();
  render(
    <ConfirmEdit
      title="Create a key"
      explain="Adds one entry under keys."
      config={configRewrittenFixture}
      confirmLabel="Create key"
      onConfirm={onConfirm}
      onChanged={vi.fn()}
      onClose={onClose}
    >
      Make a key.
    </ConfirmEdit>,
  );
  expect(screen.getByText('Adds one entry under keys.')).toBeTruthy();
  fireEvent.click(button('Create key'));
  await waitFor(() => expect(onConfirm).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  expect(fetcher).not.toHaveBeenCalled();
});
