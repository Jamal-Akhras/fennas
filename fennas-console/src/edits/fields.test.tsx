import { cleanup, fireEvent, render, screen } from '@testing-library/preact';
import { afterEach, expect, test, vi } from 'vitest';
import { Checks, Field, Items, Select } from './fields';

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

test('checksListTheOptionsAndReportTheNewSelection', () => {
  const onChange = vi.fn();
  render(<Checks legend="Models" options={['a', 'b', 'c']} selected={['b']} onChange={onChange} />);
  expect(screen.getByRole('group', { name: 'Models' })).toBeTruthy();
  expect((screen.getByLabelText('b') as HTMLInputElement).checked).toBe(true);
  expect((screen.getByLabelText('a') as HTMLInputElement).checked).toBe(false);
  fireEvent.click(screen.getByLabelText('a'));
  expect(onChange).toHaveBeenLastCalledWith(['b', 'a']);
  fireEvent.click(screen.getByLabelText('b'));
  expect(onChange).toHaveBeenLastCalledWith([]);
});

test('itemsAddATrimmedEntryAndRemoveOne', () => {
  const onChange = vi.fn();
  render(<Items legend="Regions" items={['us', 'eu']} onChange={onChange} />);
  expect(screen.getByRole('group', { name: 'Regions' })).toBeTruthy();
  fireEvent.input(screen.getByLabelText('New entry for Regions'), { target: { value: ' local ' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add to Regions' }));
  expect(onChange).toHaveBeenLastCalledWith(['us', 'eu', 'local']);
  expect((screen.getByLabelText('New entry for Regions') as HTMLInputElement).value).toBe('');
  fireEvent.click(screen.getByRole('button', { name: 'Remove us from Regions' }));
  expect(onChange).toHaveBeenLastCalledWith(['eu']);
});

test('itemsCannotAddABlankOrRepeatedEntry', () => {
  render(<Items legend="Regions" items={['us']} onChange={() => undefined} />);
  const add = screen.getByRole('button', { name: 'Add to Regions' }) as HTMLButtonElement;
  expect(add.disabled).toBe(true);
  fireEvent.input(screen.getByLabelText('New entry for Regions'), { target: { value: 'us' } });
  expect(add.disabled).toBe(true);
  fireEvent.input(screen.getByLabelText('New entry for Regions'), { target: { value: 'eu' } });
  expect(add.disabled).toBe(false);
});

test('aSelectReportsTheChosenValue', () => {
  const onChange = vi.fn();
  render(
    <Select
      id="pick"
      label="Pick"
      value="x"
      options={[
        { value: 'x', label: 'Ex' },
        { value: 'y', label: 'Why' },
      ]}
      onChange={onChange}
    />,
  );
  fireEvent.change(screen.getByLabelText('Pick'), { target: { value: 'y' } });
  expect(onChange).toHaveBeenCalledWith('y');
});
