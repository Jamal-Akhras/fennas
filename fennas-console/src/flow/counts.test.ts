import { expect, test } from 'vitest';
import {
  configBusyFixture,
  configFixture,
  liveBusyFixture,
} from '../api/fixtures';
import { sumDecimals, tenantCalls, tenantCaption } from './counts';

test('moneyIsSummedWithoutRounding', () => {
  expect(sumDecimals(['0.1', '0.0001'])).toBe('0.1001');
  expect(sumDecimals(['0.1', '0.2'])).toBe('0.3');
  expect(sumDecimals(['1.50', '2.5'])).toBe('4');
});

test('tenantCallsCountSentFailedAndRefused', () => {
  expect(tenantCalls(liveBusyFixture, 'support-bot')).toBe(825);
  expect(tenantCalls(liveBusyFixture, 'research')).toBe(85);
  expect(tenantCalls(null, 'research')).toBe(0);
});

test('aTenantCaptionCountsKeysAndNamesTheClass', () => {
  const [mine, research, bot] = configBusyFixture.tenants;
  expect(tenantCaption(configBusyFixture, bot!)).toBe('2 keys, internal');
  expect(tenantCaption(configBusyFixture, research!)).toBe('1 key, restricted');
  expect(tenantCaption(configFixture, { ...mine!, dataClass: null })).toBe('1 key, no data class');
});
