import type { ConfigView, Flow, LiveSnapshot, TenantView } from '../api/types';

export function plural(n: number, word: string): string {
  return `${n} ${word}${n === 1 ? '' : 's'}`;
}

export function sumDecimals(values: string[]): string {
  const scale = Math.max(0, ...values.map((value) => value.split('.')[1]?.length ?? 0));
  const total = values.reduce((sum, value) => {
    const [whole = '0', fraction = ''] = value.split('.');
    return sum + BigInt(whole + fraction.padEnd(scale, '0'));
  }, 0n);
  const digits = total.toString().padStart(scale + 1, '0');
  const whole = digits.slice(0, digits.length - scale);
  const fraction = digits.slice(digits.length - scale).replace(/0+$/, '');
  return fraction ? `${whole}.${fraction}` : whole;
}

export function flowsOf(live: LiveSnapshot | null, tenant: string): Flow[] {
  return live ? live.flows.filter((flow) => flow.tenant === tenant) : [];
}

export function refusals(flow: Flow): number {
  return Object.values(flow.refused).reduce((sum, count) => sum + count, 0);
}

export function callsOf(flows: Flow[]): number {
  return flows.reduce((sum, flow) => sum + flow.sent + flow.failed + refusals(flow), 0);
}

export function tenantCalls(live: LiveSnapshot | null, tenant: string): number {
  return callsOf(flowsOf(live, tenant));
}

export function tenantCaption(config: ConfigView, tenant: TenantView): string {
  const keys = config.keys.filter((key) => key.tenant === tenant.name).length;
  return `${plural(keys, 'key')}, ${tenant.dataClass ?? 'no data class'}`;
}
