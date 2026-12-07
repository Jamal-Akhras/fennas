import { expect, test } from 'vitest';
import { configBusyFixture, configFixture } from '../api/fixtures';
import { addKey, editSection, forSection } from './snippets';

test('addKeyGivesTheCommandAndWhereItsLineGoes', () => {
  expect(addKey('support-bot').code).toBe(
    'fennas keys create --tenant support-bot\n\nkeys:\n  - { id: <printed id>, tenant: support-bot, sha256: <printed hash> }',
  );
});

test('sectionsWithoutAYamlExampleOnlyNameTheSection', () => {
  expect(editSection('models')).toEqual({
    note: 'Edit the models: section of fennas.yaml.',
    code: null,
  });
  expect(forSection('providers', configFixture).code).toBeNull();
});

test('forSectionPointsAtTheKeyCommandOnlyForKeys', () => {
  expect(forSection('keys', configBusyFixture).code).toContain('--tenant my-app');
  expect(forSection('tenants', configBusyFixture).code).toBeNull();
  expect(forSection('policies', configBusyFixture).code).toBeNull();
});
