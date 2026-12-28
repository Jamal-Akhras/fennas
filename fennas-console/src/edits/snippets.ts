import type { ConfigView } from '../api/types';

export type Snippet = { note: string; code: string | null };

export function addKey(tenant: string, scope: 'inference' | 'receipts' = 'inference'): Snippet {
  const scopeField = scope === 'receipts' ? ', scope: receipts' : '';
  return {
    note: `Run this where fennas.yaml is. It prints the key once and the line to add under keys: for ${tenant}. Fennas keeps only the key's hash.`,
    code: [
      `fennas keys create --tenant ${tenant}`,
      '',
      'keys:',
      `  - { id: <printed id>, tenant: ${tenant}, sha256: <printed hash>${scopeField} }`,
    ].join('\n'),
  };
}

export function editSection(section: string): Snippet {
  return { note: `Edit the ${section}: section of fennas.yaml.`, code: null };
}

export type SectionName = 'tenants' | 'keys' | 'policies' | 'providers' | 'models' | 'dataClasses';

export function forSection(section: SectionName, config: ConfigView): Snippet {
  const tenant = config.tenants[0];
  if (section === 'keys' && tenant) {
    return addKey(tenant.name);
  }
  return editSection(section);
}
