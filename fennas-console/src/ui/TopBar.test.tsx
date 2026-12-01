import { act, cleanup, fireEvent, render, screen } from '@testing-library/preact';
import { afterEach, expect, test } from 'vitest';
import { parse, route } from '../router';
import { fennasOn } from '../state/preview';
import { TopBar } from './TopBar';

afterEach(() => {
  cleanup();
  fennasOn.value = true;
});

function bar() {
  return render(
    <TopBar
      version="0.2.0"
      narrow={false}
      collapsed={false}
      drawerOpen={false}
      onToggle={() => undefined}
      toggleRef={{ current: null }}
    />,
  );
}

test('theFlowPageHasALabelledPreviewSwitchThatStartsOn', () => {
  route.value = parse('#/flow');
  bar();
  const toggle = screen.getByRole('switch', { name: 'Preview this page without Fennas' });
  expect(toggle.getAttribute('aria-checked')).toBe('true');
  expect(screen.getByText('With Fennas')).toBeTruthy();
  fireEvent.click(toggle);
  expect(fennasOn.value).toBe(false);
  expect(toggle.getAttribute('aria-checked')).toBe('false');
  expect(toggle.textContent).toContain('Off');
});

test('otherPagesHaveNoPreviewSwitch', () => {
  route.value = parse('#/usage');
  bar();
  expect(screen.queryByRole('switch')).toBeNull();
  act(() => {
    route.value = parse('#/flow');
  });
  expect(screen.getByRole('switch')).toBeTruthy();
});
