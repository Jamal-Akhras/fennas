import { expect, test } from 'vitest';
import {
  configBusyFixture,
  configFixture,
  liveBusyFixture,
} from '../api/fixtures';
import { blockedProviders, opensFor, previewProviders, providersFor } from './providers';

test('providersAreTheOnesTheTenantsModelsServeWithCountsAndSpend', () => {
  const providers = providersFor(configBusyFixture, 'support-bot', liveBusyFixture);
  expect(providers.map((provider) => provider.name)).toEqual(['anthropic', 'ollama', 'openai']);
  expect(providers.map((provider) => provider.calls)).toEqual([72, 150, 564]);
  expect(providers.every((provider) => provider.reachable && !provider.fallbackOnly)).toBe(true);
  expect(providers[0]?.caption).toBe('us · 72 calls · $0.14');
  expect(providers[1]?.caption).toBe('local · 150 calls · free · 1 in flight');
  expect(providers[2]?.caption).toBe('us · 564 calls · $0.094 · 3 in flight');
});

test('aTenantOnlyListsItsOwnProviders', () => {
  const providers = providersFor(configBusyFixture, 'research', liveBusyFixture);
  expect(providers.map((provider) => provider.name)).toEqual(['ollama']);
  expect(providers[0]?.calls).toBe(60);
});

test('aProviderOutsideTheClassesRegionsIsNotReachableAndSaysWhy', () => {
  const config = {
    ...configBusyFixture,
    tenants: configBusyFixture.tenants.map((tenant) =>
      tenant.name === 'research' ? { ...tenant, models: ['claude-sonnet'] } : tenant,
    ),
  };
  const providers = providersFor(config, 'research', liveBusyFixture);
  const anthropic = providers.find((provider) => provider.name === 'anthropic');
  expect(anthropic).toMatchObject({
    reachable: false,
    fallbackOnly: false,
    caption: 'us · not for restricted',
  });
  expect(providers.find((provider) => provider.name === 'ollama')?.reachable).toBe(true);
});

test('aProviderReachedOnlyThroughFallbackIsMarkedAndFollowsTheChain', () => {
  const config = {
    ...configBusyFixture,
    tenants: configBusyFixture.tenants.map((tenant) =>
      tenant.name === 'my-app' ? { ...tenant, models: ['claude-sonnet'] } : tenant,
    ),
  };
  const providers = providersFor(config, 'my-app', liveBusyFixture);
  expect(providers.map((provider) => [provider.name, provider.fallbackOnly])).toEqual([
    ['anthropic', false],
    ['ollama', true],
    ['openai', true],
  ]);
  expect(providers[1]?.caption).toBe('local · 16 calls · free · fallback · 1 in flight');
});

test('aMonitoredDataClassGuardReachesEveryProvider', () => {
  const config = {
    ...configBusyFixture,
    policies: configBusyFixture.policies.map((policy) => ({
      ...policy,
      guards: policy.guards.map((guard) => ({ ...guard, mode: 'monitor' })),
    })),
    tenants: configBusyFixture.tenants.map((tenant) =>
      tenant.name === 'research' ? { ...tenant, models: ['claude-sonnet'] } : tenant,
    ),
  };
  const providers = providersFor(config, 'research', null);
  expect(providers.every((provider) => provider.reachable)).toBe(true);
  expect(providers[0]?.caption).toBe('us · 0 calls');
});

test('aTenantWithNoDataClassCannotReachAnythingWhileTheGuardEnforces', () => {
  const config = {
    ...configBusyFixture,
    tenants: configBusyFixture.tenants.map((tenant) =>
      tenant.name === 'my-app' ? { ...tenant, dataClass: null } : tenant,
    ),
  };
  expect(providersFor(config, 'my-app', null)[0]?.caption).toBe('local · needs a data class');
});

test('aTenantsClassBlocksTheProvidersInRegionsItMayNotReach', () => {
  expect(blockedProviders(configBusyFixture, 'research').map((p) => p.name)).toEqual([
    'anthropic',
    'openai',
  ]);
  expect(blockedProviders(configBusyFixture, 'support-bot')).toEqual([]);
  expect(blockedProviders(configBusyFixture, 'nobody')).toEqual([]);
});

test('thePreviewListsEveryProviderInTheConfigAsReachableDirectly', () => {
  const nodes = previewProviders(configBusyFixture, 'research', liveBusyFixture);
  expect(nodes.map((node) => node.name)).toEqual(['anthropic', 'ollama', 'openai']);
  expect(nodes.every((node) => node.reachable)).toBe(true);
  expect(nodes[0]!.caption).toBe('us · reachable directly');
  expect(nodes[1]!.caption).toContain('local · ');
});

test('aClassWithAnOpenRegionNamesIt', () => {
  expect(opensFor(configBusyFixture, 'strict')).toEqual([
    { dataClass: 'restricted', regions: ['us'] },
  ]);
});

test('aClassWhoseProvidersAreAllInAllowedRegionsOpensNothing', () => {
  expect(opensFor(configBusyFixture, 'default')).toEqual([]);
});

test('aPolicyNoTenantUsesOrWithoutADataClassGuardOpensNothing', () => {
  const config = {
    ...configBusyFixture,
    policies: [...configBusyFixture.policies, { ...configBusyFixture.policies[0]!, name: 'spare' }],
  };
  expect(opensFor(config, 'spare')).toEqual([]);
  expect(opensFor(configFixture, 'default')).toEqual([]);
  expect(opensFor(config, 'gone')).toEqual([]);
});
