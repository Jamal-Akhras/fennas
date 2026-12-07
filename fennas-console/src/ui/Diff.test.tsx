import { cleanup, render, screen } from '@testing-library/preact';
import { afterEach, expect, test } from 'vitest';
import { changeFixture } from '../api/fixtures';
import { Diff } from './Diff';
import styles from './Diff.module.css';

afterEach(cleanup);

function rows(): HTMLElement[] {
  return Array.from(screen.getByRole('group').children) as HTMLElement[];
}

test('drawsOneRowPerLineWithAClassForEachKind', () => {
  render(<Diff text={changeFixture.diff} />);
  expect(rows().map((row) => row.className)).toEqual([
    styles.hunk,
    styles.context,
    styles.context,
    styles.removed,
    styles.added,
  ]);
  expect(rows()[3]?.textContent).toBe('removed -        mode: monitor');
  expect(rows()[4]?.textContent).toBe('added +        mode: enforce');
});

test('addedAndRemovedRowsCarryAHiddenWordAndOthersDoNot', () => {
  render(<Diff text={changeFixture.diff} />);
  expect(screen.getAllByText(/^(added|removed)\s*$/)).toHaveLength(2);
  expect(rows()[0]?.textContent).toBe('@@ -41,3 +41,3 @@');
  expect(rows()[1]?.textContent).toBe('       features:');
});

test('rendersNothingForAnEmptyDiff', () => {
  const { container } = render(<Diff text="" />);
  expect(container.childElementCount).toBe(0);
});

test('rendersMarkupInALineAsText', () => {
  render(<Diff text={'@@ -1,1 +1,1 @@\n-<b>old</b>\n+<b>new</b>'} />);
  expect(screen.getByRole('group').querySelector('b')).toBeNull();
  expect(rows()[2]?.textContent).toBe('added +<b>new</b>');
});
