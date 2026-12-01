import { expect, test } from 'vitest';
import {
  budgetsBusyFixture,
  configBusyFixture,
  configFixture,
  liveBusyFixture,
  liveFixture,
} from '../api/fixtures';
import type { ConfigView } from '../api/types';
import { checksFor } from './checks';
import { providersFor } from './providers';

function summary(config: ConfigView, tenant: string, busy: boolean) {
  const checks = busy
    ? checksFor(config, tenant, budgetsBusyFixture, liveBusyFixture)
    : checksFor(config, tenant, [], liveFixture);
  return checks.map((check) => [check.label, check.detail, check.state]);
}

test('theBusyTenantWithABudgetListsEveryCheckInOrder', () => {
  expect(summary(configBusyFixture, 'support-bot', true)).toEqual([
    ['Request review', 'built in', 'ok'],
    ['data-class', 'internal → us, local', 'ok'],
    ['tool-names', 'monitor', 'monitor'],
    ['Personal data', '1 redacted', 'ok'],
    ['Budget', '$41.18 / $150', 'ok'],
    ['Rate limits', '600/min', 'ok'],
    ['Signed audit trail', 'batch 5', 'ok'],
  ]);
});

test('aTenantWithRedactionAndRefusalCountsBothDetectors', () => {
  expect(summary(configBusyFixture, 'research', true)).toEqual([
    ['Request review', 'built in', 'ok'],
    ['data-class', 'restricted → local', 'ok'],
    ['request-size', '64 KB', 'ok'],
    ['Personal data', '1 redacted, 1 refused', 'ok'],
    ['Rate limits', '30/min', 'ok'],
    ['Signed audit trail', 'batch 5', 'ok'],
  ]);
});

test('aMonitoredGuardIsMonitorAndCountsUnderItsType', () => {
  const checks = checksFor(configBusyFixture, 'support-bot', budgetsBusyFixture, liveBusyFixture);
  const monitored = checks.find((check) => check.label === 'tool-names');
  expect(monitored).toMatchObject({ state: 'monitor', detail: 'monitor', guard: 'tool-names' });
  expect(checks[0]?.guard).toBe('request-features');
  expect(checks.find((check) => check.id === 'personal-data')?.guard).toBe('personal-data');
});

test('aPolicyWithNoRedactionOrGuardsHasOnlyTheBuiltInChecks', () => {
  expect(summary(configFixture, 'my-app', false)).toEqual([
    ['Request review', 'built in', 'ok'],
    ['Signed audit trail', 'batch 1', 'ok'],
  ]);
});

test('aTenantWhosePolicyIsNotThereHasNoGuards', () => {
  const config = {
    ...configBusyFixture,
    tenants: configBusyFixture.tenants.map((tenant) => ({ ...tenant, policy: 'gone' })),
  };
  expect(summary(config, 'support-bot', true).map((row) => row[0])).toEqual([
    'Request review',
    'Budget',
    'Rate limits',
    'Signed audit trail',
  ]);
});

test('aBudgetBeforeTheFirstPollShowsItsLimit', () => {
  const checks = checksFor(configBusyFixture, 'support-bot', [], null);
  expect(checks.find((check) => check.id === 'budget')?.detail).toBe('$150 monthly');
});

test('theAuditTrailIsOffWhenTheConfigSaysSo', () => {
  const config = { ...configFixture, audit: { mode: 'off', publicKey: null } };
  const checks = checksFor(config, 'my-app', [], null);
  expect(checks.at(-1)).toMatchObject({ detail: 'off', state: 'off' });
});

test('anUnknownTenantHasNoChecksOrProviders', () => {
  expect(checksFor(configFixture, 'nobody', [], null)).toEqual([]);
  expect(providersFor(configFixture, 'nobody', null)).toEqual([]);
});
