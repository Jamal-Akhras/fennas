import { cleanup, fireEvent, render, screen } from '@testing-library/preact';
import { afterEach, expect, test, vi } from 'vitest';
import { ActionMenu } from './ActionMenu';

afterEach(cleanup);

const options = [
  { id: 'limits', label: 'Rate limits' },
  { id: 'costs', label: 'Show costs' },
];

test('theMenuIsOneSelectLabelledWithTheNameStartingOnChange', () => {
  render(<ActionMenu name="research" options={options} onPick={() => undefined} />);
  const menu = screen.getByRole('combobox', { name: 'Change research' }) as HTMLSelectElement;
  expect(menu.value).toBe('');
  expect(Array.from(menu.options).map((option) => option.textContent)).toEqual([
    'Change…',
    'Rate limits',
    'Show costs',
  ]);
});

test('pickingAnOptionCallsOnPickWithItsIdAndReturnsToChange', () => {
  const onPick = vi.fn();
  render(<ActionMenu name="research" options={options} onPick={onPick} />);
  const menu = screen.getByRole('combobox', { name: 'Change research' }) as HTMLSelectElement;
  fireEvent.change(menu, { target: { value: 'costs' } });
  expect(onPick).toHaveBeenCalledWith('costs');
  expect(menu.value).toBe('');
});
