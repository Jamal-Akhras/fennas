import type { ConfigView, LiveSnapshot, PolicyView, ProviderView, TenantView } from '../api/types';
import { moneyText } from '../ui/Money';
import { flowsOf, plural, sumDecimals } from './counts';

export type ProviderNode = {
  name: string;
  region: string | null;
  reachable: boolean;
  fallbackOnly: boolean;
  calls: number;
  spend: string | null;
  inFlight: number;
  caption: string;
};

function providersOf(config: ConfigView, models: Iterable<string>): Set<string> {
  return new Set(
    [...models].flatMap((name) => config.models.find((item) => item.name === name)?.provider ?? []),
  );
}

function reachedProviders(config: ConfigView, tenant: TenantView): Set<string> {
  const seen = new Set<string>();
  const queue = [...tenant.models];
  while (queue.length > 0) {
    const name = queue.shift();
    const model = config.models.find((item) => item.name === name);
    if (model && !seen.has(model.name)) {
      seen.add(model.name);
      queue.push(...model.fallback);
    }
  }
  return providersOf(config, seen);
}

function reachable(
  policy: PolicyView | undefined,
  dataClass: string | null,
  region: string | null,
): boolean {
  const guard = policy?.guards.find(
    (item) => item.type === 'data-class' && item.mode === 'enforce',
  );
  if (!guard) {
    return true;
  }
  const allowed = dataClass === null ? undefined : guard.regions?.[dataClass];
  return region !== null && (allowed?.includes(region) ?? false);
}

export function opensFor(
  config: ConfigView,
  policyName: string,
): { dataClass: string; regions: string[] }[] {
  const guard = config.policies
    .find((item) => item.name === policyName)
    ?.guards.find((item) => item.type === 'data-class');
  if (!guard) {
    return [];
  }
  const regions = [...new Set(config.providers.flatMap((provider) => provider.region ?? []))];
  const classes = [
    ...new Set(
      config.tenants
        .filter((tenant) => tenant.policy === policyName)
        .flatMap((tenant) => tenant.dataClass ?? []),
    ),
  ];
  return classes.flatMap((dataClass) => {
    const allowed = guard.regions?.[dataClass] ?? [];
    const open = regions.filter((region) => !allowed.includes(region));
    return open.length > 0 ? [{ dataClass, regions: open }] : [];
  });
}

export function providersFor(
  config: ConfigView,
  tenantName: string,
  live: LiveSnapshot | null,
): ProviderNode[] {
  const tenant = config.tenants.find((item) => item.name === tenantName);
  if (!tenant) {
    return [];
  }
  const policy = config.policies.find((item) => item.name === tenant.policy);
  const direct = providersOf(config, tenant.models);
  const reached = reachedProviders(config, tenant);
  const flows = flowsOf(live, tenantName);
  return config.providers
    .filter((provider) => reached.has(provider.name))
    .map((provider) => {
      const own = flows.filter((flow) => flow.provider === provider.name);
      const calls = own.reduce((sum, flow) => sum + flow.sent + flow.failed, 0);
      const currencies = [...new Set(own.flatMap((flow) => Object.keys(flow.cost)))];
      const amounts = currencies.map((currency) => ({
        currency,
        amount: sumDecimals(own.flatMap((flow) => flow.cost[currency] ?? [])),
      }));
      const paid = amounts.filter((money) => Number(money.amount) !== 0);
      const spend =
        calls === 0
          ? null
          : paid.length === 0
            ? 'free'
            : paid.map((money) => moneyText({ ...money, short: true })).join(' + ');
      const isReachable = reachable(policy, tenant.dataClass, provider.region);
      const fallbackOnly = !direct.has(provider.name);
      const inFlight = live?.inFlight[provider.name] ?? 0;
      const parts = [
        provider.region ?? 'no region',
        ...(isReachable
          ? [plural(calls, 'call'), ...(spend ? [spend] : [])]
          : [tenant.dataClass ? `not for ${tenant.dataClass}` : 'needs a data class']),
        ...(fallbackOnly ? ['fallback'] : []),
        ...(inFlight > 0 ? [`${inFlight} in flight`] : []),
      ];
      return {
        name: provider.name,
        region: provider.region,
        reachable: isReachable,
        fallbackOnly,
        calls,
        spend,
        inFlight,
        caption: parts.join(' · '),
      };
    });
}

export function blockedProviders(config: ConfigView, tenantName: string): ProviderView[] {
  const tenant = config.tenants.find((item) => item.name === tenantName);
  const policy = config.policies.find((item) => item.name === tenant?.policy);
  return tenant
    ? config.providers.filter((provider) => !reachable(policy, tenant.dataClass, provider.region))
    : [];
}

export function previewProviders(
  config: ConfigView,
  tenantName: string,
  live: LiveSnapshot | null,
): ProviderNode[] {
  const own = providersFor(config, tenantName, live);
  return config.providers.map((provider) => {
    const node = own.find((item) => item.name === provider.name);
    if (node?.reachable) {
      return node;
    }
    return {
      name: provider.name,
      region: provider.region,
      reachable: true,
      fallbackOnly: false,
      calls: 0,
      spend: null,
      inFlight: 0,
      caption: `${provider.region ?? 'no region'} · reachable directly`,
    };
  });
}
