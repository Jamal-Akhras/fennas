import { cleanup, fireEvent, render, screen } from '@testing-library/preact';
import { afterEach, expect, test, vi } from 'vitest';
import { Field } from './fields';

afterEach(cleanup);

test('aFieldIsLabelledAndReportsWhatIsTyped', () => {
  const onInput = vi.fn();
  render(<Field id="name" label="Name" value="a" onInput={onInput} />);
  const input = screen.getByLabelText('Name') as HTMLInputElement;
  expect(input.value).toBe('a');
  fireEvent.input(input, { target: { value: 'ab' } });
  expect(onInput).toHaveBeenCalledWith('ab');
});

test('aProblemMarksTheInputInvalidAndIsDescribed', () => {
  render(<Field id="name" label="Name" value="!" onInput={() => undefined} problem="Not a name" />);
  const input = screen.getByLabelText('Name');
  expect(input.getAttribute('aria-invalid')).toBe('true');
  expect(input.getAttribute('aria-describedby')).toBe('name-problem');
  expect(screen.getByText('Not a name')).toBeTruthy();
});

test('aHintShowsWithoutAProblemAndADisabledFieldCannotBeEdited', () => {
  render(<Field id="name" label="Name" value="" onInput={() => undefined} hint="Needs this" disabled />);
  expect(screen.getByText('Needs this')).toBeTruthy();
  expect((screen.getByLabelText('Name') as HTMLInputElement).disabled).toBe(true);
  expect(screen.getByLabelText('Name').getAttribute('aria-invalid')).toBe('false');
});
