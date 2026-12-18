import { useState } from 'preact/hooks';
import type { KeyView } from '../../api/types';
import { CreateKey } from '../../edits/CreateKey';
import { RevokeKey } from '../../edits/RevokeKey';
import { editsOn } from '../../edits/edit';
import { addKey, forSection } from '../../edits/snippets';
import { DataTable, type Column } from '../../ui/DataTable';
import { Hash } from '../../ui/Hash';
import styles from './Config.module.css';
import { Jump, Section, type SectionProps } from './Section';

export function Keys({ config, change, onChanged }: SectionProps & { onChanged: () => void }) {
  const [creating, setCreating] = useState(false);
  const [revoking, setRevoking] = useState<KeyView | null>(null);
  const [rotating, setRotating] = useState<KeyView | null>(null);
  const columns: Column<KeyView>[] = [
    { key: 'id', header: 'Key ID', cell: (key) => <Hash value={key.id} /> },
    { key: 'tenant', header: 'Tenant', cell: (key) => <Jump kind="tenant" name={key.tenant} /> },
    {
      key: 'scope',
      header: 'Scope',
      cell: (key) => (key.scope === 'receipts' ? 'Receipts' : 'Inference'),
    },
    {
      key: 'revoke',
      header: 'Change',
      cell: (key) => (
        <span class={styles.budget}>
          <button
            type="button"
            class={styles.button}
            aria-label={`Rotate key ${key.id}`}
            onClick={() =>
              editsOn(config) ? setRotating(key) : change(addKey(key.tenant, key.scope))
            }
          >
            Rotate
          </button>
          <button
            type="button"
            class={styles.button}
            aria-label={`Revoke key ${key.id}`}
            onClick={() => setRevoking(key)}
          >
            Revoke
          </button>
        </span>
      ),
    },
  ];
  return (
    <Section title="Keys" name="keys" config={config} change={change}>
      <div>
        <button
          type="button"
          class={styles.button}
          onClick={() => (editsOn(config) ? setCreating(true) : change(forSection('keys', config)))}
        >
          Create a key
        </button>
      </div>
      <DataTable
        label="Keys"
        columns={columns}
        rows={config.keys}
        rowKey={(key) => key.id}
        empty={<p class={styles.empty}>No keys yet.</p>}
      />
      {creating && (
        <CreateKey config={config} onChanged={onChanged} onClose={() => setCreating(false)} />
      )}
      {rotating && (
        <CreateKey
          config={config}
          replaces={rotating}
          onChanged={onChanged}
          onClose={() => setRotating(null)}
        />
      )}
      {revoking && (
        <RevokeKey
          config={config}
          keyView={revoking}
          onChanged={onChanged}
          onClose={() => setRevoking(null)}
        />
      )}
    </Section>
  );
}
