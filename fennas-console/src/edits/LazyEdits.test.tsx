import { cleanup, configure, render, screen } from '@testing-library/preact';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { changeFixture, configManagedFixture } from '../api/fixtures';
import { answer } from '../testing';
import { Toasts } from '../ui/Toast';
import { LazyEdits } from './LazyEdits';

configure({ asyncUtilTimeout: 20000 });

const send = vi.fn();

beforeEach(() => {
  send.mockReset();
  send.mockImplementation(async () => answer(200, changeFixture));
  vi.stubGlobal('fetch', send);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.doUnmock('./Edits');
});

test('theDialogShowsOnceTheEditorHasLoaded', async () => {
  render(
    <LazyEdits
      edit={{ kind: 'limits', tenant: 'research' }}
      config={configManagedFixture}
      onChanged={() => undefined}
      onClose={() => undefined}
    />,
  );
  expect(await screen.findByRole('dialog', { name: 'Rate limits for research' })).toBeTruthy();
});

test('aFailedImportToastsAndClosesInsteadOfShowingAnything', async () => {
  vi.doMock('./Edits', () => {
    throw new Error('no chunk');
  });
  const onClose = vi.fn();
  render(
    <>
      <LazyEdits
        edit={{ kind: 'limits', tenant: 'research' }}
        config={configManagedFixture}
        onChanged={() => undefined}
        onClose={onClose}
      />
      <Toasts />
    </>,
  );
  expect(await screen.findByText("Couldn't load the editor")).toBeTruthy();
  expect(onClose).toHaveBeenCalledTimes(1);
  expect(screen.queryByRole('dialog')).toBeNull();
});
