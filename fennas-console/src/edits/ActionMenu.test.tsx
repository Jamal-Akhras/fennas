import { cleanup, fireEvent, render, screen } from '@testing-library/preact';
import { afterEach, expect, test, vi } from 'vitest';
import { ActionMenu } from './ActionMenu';

afterEach(cleanup);

const options = [
  { id: 'limits', label: 'Rate limits' },
  { id: 'costs', label: 'Show costs' },
  { id: 'remove', label: 'Remove tenant' },
];

function setup(onPick: (id: string) => void = () => undefined) {
  render(<ActionMenu name="research" options={options} onPick={onPick} />);
  return screen.getByRole('button', { name: 'Change research' });
}

function items(): HTMLElement[] {
  return screen.getAllByRole('menuitem');
}

test('theButtonIsClosedAndHasNoMenuUntilItIsOpened', () => {
  const button = setup();
  expect(button.textContent).toBe('Change');
  expect(button.getAttribute('aria-haspopup')).toBe('menu');
  expect(button.getAttribute('aria-expanded')).toBe('false');
  expect(screen.queryByRole('menu')).toBeNull();
});

test('aClickOpensTheMenuWithTheOptionsAndFocusOnTheFirst', () => {
  const button = setup();
  fireEvent.click(button);
  expect(button.getAttribute('aria-expanded')).toBe('true');
  expect(screen.getByRole('menu', { name: 'Change research' })).toBeTruthy();
  expect(items().map((item) => item.textContent)).toEqual([
    'Rate limits',
    'Show costs',
    'Remove tenant',
  ]);
  expect(items().every((item) => item.getAttribute('tabindex') === '-1')).toBe(true);
  expect(document.activeElement).toBe(items()[0]);
});

test('aSecondClickOnTheButtonClosesTheMenu', () => {
  const button = setup();
  fireEvent.click(button);
  fireEvent.click(button);
  expect(screen.queryByRole('menu')).toBeNull();
  expect(button.getAttribute('aria-expanded')).toBe('false');
});

test('arrowDownOpensTheMenuOnTheFirstItem', () => {
  const button = setup();
  fireEvent.keyDown(button, { key: 'ArrowDown' });
  expect(document.activeElement).toBe(items()[0]);
});

test('arrowUpOpensTheMenuOnTheLastItem', () => {
  const button = setup();
  fireEvent.keyDown(button, { key: 'ArrowUp' });
  expect(document.activeElement).toBe(items()[2]);
});

test('theArrowsMoveFocusAndWrapAround', () => {
  const button = setup();
  fireEvent.click(button);
  const menu = screen.getByRole('menu');
  fireEvent.keyDown(menu, { key: 'ArrowDown' });
  expect(document.activeElement).toBe(items()[1]);
  fireEvent.keyDown(menu, { key: 'ArrowDown' });
  fireEvent.keyDown(menu, { key: 'ArrowDown' });
  expect(document.activeElement).toBe(items()[0]);
  fireEvent.keyDown(menu, { key: 'ArrowUp' });
  expect(document.activeElement).toBe(items()[2]);
  fireEvent.keyDown(menu, { key: 'ArrowUp' });
  expect(document.activeElement).toBe(items()[1]);
});

test('homeAndEndGoToTheFirstAndLastItem', () => {
  const button = setup();
  fireEvent.click(button);
  const menu = screen.getByRole('menu');
  fireEvent.keyDown(menu, { key: 'End' });
  expect(document.activeElement).toBe(items()[2]);
  fireEvent.keyDown(menu, { key: 'Home' });
  expect(document.activeElement).toBe(items()[0]);
});

test('escapeClosesTheMenuAndFocusesTheButton', () => {
  const button = setup();
  fireEvent.click(button);
  fireEvent.keyDown(screen.getByRole('menu'), { key: 'Escape' });
  expect(screen.queryByRole('menu')).toBeNull();
  expect(document.activeElement).toBe(button);
});

test('tabClosesTheMenu', () => {
  const button = setup();
  fireEvent.click(button);
  fireEvent.keyDown(screen.getByRole('menu'), { key: 'Tab' });
  expect(screen.queryByRole('menu')).toBeNull();
  expect(document.activeElement).toBe(button);
});

test('aPressOutsideClosesTheMenuButAPressInsideDoesNot', () => {
  const button = setup();
  fireEvent.click(button);
  fireEvent.pointerDown(screen.getByRole('menu'));
  expect(screen.getByRole('menu')).toBeTruthy();
  fireEvent.pointerDown(document.body);
  expect(screen.queryByRole('menu')).toBeNull();
  expect(button.getAttribute('aria-expanded')).toBe('false');
});

test('aScrollThatLeavesTheButtonWhereItWasKeepsTheMenuOpen', () => {
  const button = setup();
  fireEvent.click(button);
  fireEvent.scroll(window);
  expect(screen.getByRole('menu')).toBeTruthy();
  expect(button.getAttribute('aria-expanded')).toBe('true');
});

test('aScrollThatMovesTheButtonClosesTheMenu', () => {
  const button = setup();
  fireEvent.click(button);
  const rect = button.getBoundingClientRect();
  vi.spyOn(button, 'getBoundingClientRect').mockReturnValue(
    new DOMRect(rect.x, rect.y + 40, rect.width, rect.height),
  );
  fireEvent.scroll(window);
  expect(screen.queryByRole('menu')).toBeNull();
  expect(button.getAttribute('aria-expanded')).toBe('false');
});

test('openingOneMenuClosesAnother', () => {
  render(
    <>
      <ActionMenu name="research" options={options} onPick={() => undefined} />
      <ActionMenu name="support-bot" options={options} onPick={() => undefined} />
    </>,
  );
  const first = screen.getByRole('button', { name: 'Change research' });
  const second = screen.getByRole('button', { name: 'Change support-bot' });
  fireEvent.click(first);
  fireEvent.pointerDown(second);
  fireEvent.click(second);
  expect(screen.getAllByRole('menu')).toHaveLength(1);
  expect(first.getAttribute('aria-expanded')).toBe('false');
  expect(second.getAttribute('aria-expanded')).toBe('true');
});

test('pickingAnItemClosesTheMenuFocusesTheButtonAndCallsOnPickOnce', () => {
  let focused: Element | null = null;
  const onPick = vi.fn(() => {
    focused = document.activeElement;
  });
  const button = setup(onPick);
  fireEvent.click(button);
  fireEvent.click(screen.getByRole('menuitem', { name: 'Show costs' }));
  expect(onPick).toHaveBeenCalledTimes(1);
  expect(onPick).toHaveBeenCalledWith('costs');
  expect(focused).toBe(button);
  expect(screen.queryByRole('menu')).toBeNull();
  expect(document.activeElement).toBe(button);
  expect(button.getAttribute('aria-expanded')).toBe('false');
});

test('theMenuLeavesTheTableSoItIsNotClipped', () => {
  const button = setup();
  fireEvent.click(button);
  expect(screen.getByRole('menu').parentElement?.parentElement).toBe(document.body);
  expect(button.parentElement?.contains(screen.getByRole('menu'))).toBe(false);
});
