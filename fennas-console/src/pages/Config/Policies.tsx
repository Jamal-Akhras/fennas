import { useState } from 'preact/hooks';
import type { ConfigView, GuardView, PolicyView } from '../../api/types';
import { ActionMenu } from '../../edits/ActionMenu';
import type { Edit } from '../../edits/Edits';
import { GuardSwitch } from '../../edits/GuardSwitch';
import { LazyEdits } from '../../edits/LazyEdits';
import { imageCovering } from '../../edits/forms/features';
import { Badge } from '../../ui/Badge';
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

function policyFeatures(features: PolicyView['features']) {
  if (!(imageCovering.name in features)) return describe(features);
  return (
    <div class={styles.featureList}>
      {Object.entries(features).map(([key, classes]) => key === imageCovering.name ? (
        <div key={key}>
          <div class={styles.featureName}><span>{imageCovering.label}</span><Badge kind="Beta" /></div>
          <div class={styles.featureScope}>Allowed for: {classes.join(', ') || 'none'}</div>
        </div>
      ) : <div key={key}>{key}: {classes.join(', ')}</div>)}
    </div>
  );
}

function Guards({
  policy,
  config,
  onChanged,
  onEdit,
}: {
  policy: PolicyView;
  config: ConfigView;
  onChanged: () => void;
  onEdit: (edit: Edit) => void;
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
          <span class={styles.guardButtons}>
            <button
              type="button"
              class={styles.button}
              aria-label={`Change ${guard.type} in ${policy.name}`}
              onClick={() => onEdit({ kind: 'guardSettings', policy: policy.name, index })}
            >
              Change
            </button>
            <button
              type="button"
              class={styles.button}
              aria-label={`Remove ${guard.type} from ${policy.name}`}
              onClick={() => onEdit({ kind: 'removeGuard', policy: policy.name, index })}
            >
              Remove
            </button>
          </span>
          {settings(guard) && <span class={styles.settings}>{settings(guard)}</span>}
        </li>
      ))}
    </ol>
  );
}

function asEdit(id: string, policy: string): Edit | null {
  switch (id) {
    case 'addGuard':
    case 'feature':
    case 'redact':
    case 'refuse':
    case 'removePolicy':
      return { kind: id, policy };
    default:
      return null;
  }
}

export function Policies({ config, change, onChanged }: SectionProps & { onChanged: () => void }) {
  const [editing, setEditing] = useState<Edit | null>(null);
  const columns: Column<PolicyView>[] = [
    { key: 'name', header: 'Policy', cell: (policy) => <Name kind="policy" name={policy.name} /> },
    {
      key: 'guards',
      header: 'Guards, in order',
      cell: (policy) => (
        <Guards policy={policy} config={config} onChanged={onChanged} onEdit={setEditing} />
      ),
    },
    {
      key: 'features',
      header: 'Features',
      cell: (policy) => policyFeatures(policy.features),
      priority: 2,
    },
    { key: 'redact', header: 'Redact', cell: (policy) => describe(policy.redact), priority: 2 },
    { key: 'refuse', header: 'Refuse', cell: (policy) => describe(policy.refuse), priority: 3 },
    {
      key: 'change',
      header: 'Change',
      cell: (policy) => (
        <ActionMenu
          name={policy.name}
          options={[
            { id: 'addGuard', label: 'Add a guard' },
            { id: 'feature', label: 'Features' },
            { id: 'redact', label: 'Redact' },
            { id: 'refuse', label: 'Refuse' },
            { id: 'removePolicy', label: 'Remove policy' },
          ]}
          onPick={(id) => setEditing(asEdit(id, policy.name))}
        />
      ),
    },
  ];
  return (
    <Section title="Policies" name="policies" config={config} change={change}>
      <div>
        <button type="button" class={styles.button} onClick={() => setEditing({ kind: 'addPolicy' })}>
          Add a policy
        </button>
      </div>
      <DataTable
        label="Policies"
        columns={columns}
        rows={config.policies}
        rowKey={(policy) => policy.name}
      />
      {editing && (
        <LazyEdits
          edit={editing}
          config={config}
          onChanged={onChanged}
          onClose={() => setEditing(null)}
        />
      )}
    </Section>
  );
}
