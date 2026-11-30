import type { ConfigView, GuardView, PolicyView } from '../../api/types';
import { GuardSwitch } from '../../edits/GuardSwitch';
import { DataTable, type Column } from '../../ui/DataTable';
import { formatBytes } from '../../ui/format';
import styles from './Config.module.css';
import { Name, Section, type SectionProps } from './Section';

function settings(guard: GuardView): string {
  const parts = [
    guard.maxBytes !== null && `up to ${formatBytes(guard.maxBytes)}`,
    guard.regions && (Object.keys(guard.regions).length > 0 ? describe(guard.regions) : 'no regions'),
    guard.allow?.length && `allows ${guard.allow.join(', ')}`,
    guard.refuse?.length && `refuses ${guard.refuse.join(', ')}`,
  ].filter(Boolean);
  return parts.join('; ');
}

function describe(map: Record<string, string[]>): string {
  const entries = Object.entries(map);
  return entries.length === 0
    ? 'none'
    : entries.map(([key, values]) => `${key}: ${values.join(', ')}`).join('; ');
}

function Guards({
  policy,
  config,
  onChanged,
}: {
  policy: PolicyView;
  config: ConfigView;
  onChanged: () => void;
}) {
  if (policy.guards.length === 0) {
    return <span class={styles.none}>none</span>;
  }
  return (
    <ol class={styles.guards}>
      {policy.guards.map((guard, index) => (
        <li key={index} class={styles.guard}>
          <span class={styles.order}>{index + 1}.</span>
          <span class={styles.mono}>{guard.type}</span>
          <GuardSwitch
            config={config}
            policy={policy.name}
            index={index}
            onChanged={onChanged}
            small
          />
          {settings(guard) && <span class={styles.settings}>{settings(guard)}</span>}
        </li>
      ))}
    </ol>
  );
}

export function Policies({ config, change, onChanged }: SectionProps & { onChanged: () => void }) {
  const columns: Column<PolicyView>[] = [
    { key: 'name', header: 'Policy', cell: (policy) => <Name kind="policy" name={policy.name} /> },
    {
      key: 'guards',
      header: 'Guards, in order',
      cell: (policy) => <Guards policy={policy} config={config} onChanged={onChanged} />,
    },
    {
      key: 'features',
      header: 'Features',
      cell: (policy) => describe(policy.features),
      priority: 2,
    },
    { key: 'redact', header: 'Redact', cell: (policy) => describe(policy.redact), priority: 2 },
    { key: 'refuse', header: 'Refuse', cell: (policy) => describe(policy.refuse), priority: 3 },
  ];
  return (
    <Section title="Policies" name="policies" config={config} change={change}>
      <DataTable
        label="Policies"
        columns={columns}
        rows={config.policies}
        rowKey={(policy) => policy.name}
      />
    </Section>
  );
}
