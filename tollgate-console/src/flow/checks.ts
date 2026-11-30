import type {
  BudgetState,
  ConfigView,
  GuardView,
  LiveSnapshot,
  PolicyView,
  TenantView,
} from '../api/types';
import type { PillState } from '../ui/Pill';
import { formatBytes, formatCount } from '../ui/format';
import { moneyText } from '../ui/Money';

export type Check = {
  id: string;
  label: string;
  detail: string;
  state: PillState;
  guard: string | null;
};

function guardDetail(guard: GuardView, tenant: TenantView): string {
  if (guard.mode === 'monitor') {
    return 'monitor';
  }
  if (guard.maxBytes !== null) {
    return formatBytes(guard.maxBytes);
  }
  if (guard.regions !== null) {
    const regions = tenant.dataClass === null ? undefined : guard.regions[tenant.dataClass];
    return `${tenant.dataClass ?? 'no class'} → ${list(regions, 'none')}`;
  }
  if (guard.refuse && guard.refuse.length > 0) {
    return `${guard.refuse.length} refused`;
  }
  if (guard.allow && guard.allow.length > 0) {
    return `${guard.allow.length} allowed`;
  }
  return 'any tool';
}

export function list(items: string[] | null | undefined, none: string): string {
  return items && items.length > 0 ? items.join(', ') : none;
}

export function detectorsFor(map: Record<string, string[]>, dataClass: string | null): string[] {
  return Object.entries(map)
    .filter(([, classes]) => dataClass !== null && classes.includes(dataClass))
    .map(([detector]) => detector);
}

function personalData(policy: PolicyView | undefined, tenant: TenantView): string | null {
  if (!policy) {
    return null;
  }
  const redacted = detectorsFor(policy.redact, tenant.dataClass).length;
  const refused = detectorsFor(policy.refuse, tenant.dataClass).length;
  const parts = [
    ...(redacted > 0 ? [`${redacted} redacted`] : []),
    ...(refused > 0 ? [`${refused} refused`] : []),
  ];
  return parts.length > 0 ? parts.join(', ') : null;
}

function limitDetail(tenant: TenantView): string | null {
  const { requestsPerMinute, tokensPerMinute, concurrent } = tenant.limits;
  if (requestsPerMinute !== null) {
    return `${formatCount(requestsPerMinute)}/min`;
  }
  if (tokensPerMinute !== null) {
    return `${formatCount(tokensPerMinute)} tokens/min`;
  }
  return concurrent !== null ? `${concurrent} at once` : null;
}

function budgetDetail(tenant: TenantView, budgets: BudgetState[]): string | null {
  if (tenant.budget === null) {
    return null;
  }
  const { limit, currency, period } = tenant.budget;
  const state = budgets.find((budget) => budget.tenant === tenant.name);
  return state
    ? `${moneyText({ amount: state.spent, currency, short: true })} / ${moneyText({ amount: limit, currency })}`
    : `${moneyText({ amount: limit, currency })} ${period}`;
}

function check(
  id: string,
  label: string,
  detail: string,
  state: PillState = 'ok',
  guard: string | null = null,
): Check {
  return { id, label, detail, state, guard };
}

export function checksFor(
  config: ConfigView,
  tenantName: string,
  budgets: BudgetState[],
  live: LiveSnapshot | null,
): Check[] {
  const tenant = config.tenants.find((item) => item.name === tenantName);
  if (!tenant) {
    return [];
  }
  const policy = config.policies.find((item) => item.name === tenant.policy);
  const checks = [check('request-features', 'Request review', 'built in', 'ok', 'request-features')];
  (policy?.guards ?? []).forEach((guard, index) => {
    const state = guard.mode === 'monitor' ? 'monitor' : 'ok';
    checks.push(check(`guard-${index}`, guard.type, guardDetail(guard, tenant), state, guard.type));
  });
  const personal = personalData(policy, tenant);
  if (personal !== null) {
    checks.push(check('personal-data', 'Personal data', personal, 'ok', 'personal-data'));
  }
  const budget = budgetDetail(tenant, budgets);
  if (budget !== null) {
    checks.push(check('budget', 'Budget', budget));
  }
  const limits = limitDetail(tenant);
  if (limits !== null) {
    checks.push(check('rate-limits', 'Rate limits', limits));
  }
  const off = config.audit.mode === 'off';
  const sealed = live?.lastSeal ? `batch ${live.lastSeal.batch}` : config.audit.mode;
  checks.push(check('audit', 'Signed audit trail', off ? 'off' : sealed, off ? 'off' : 'ok'));
  return checks;
}
