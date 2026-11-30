import { useState } from 'preact/hooks';
import type { KeyView } from '../../api/types';
import { CreateKey } from '../../edits/CreateKey';
import { RevokeKey } from '../../edits/RevokeKey';
import { editsOn } from '../../edits/edit';
import { forSection, removeKey } from '../../edits/snippets';
import { DataTable, type Column } from '../../ui/DataTable';
import { Hash } from '../../ui/Hash';
import styles from './Config.module.css';
import { Jump, Section, type SectionProps } from './Section';

export function Keys({ config, change, onChanged }: SectionProps & { onChanged: () => void }) {
  const [creating, setCreating] = useState(false);
  const [revoking, setRevoking] = useState<KeyView | null>(null);
  const columns: Column<KeyView>[] = [
    { key: 'id', header: 'Key ID', cell: (key) => <Hash value={key.id} /> },
    { key: 'tenant', header: 'Tenant', cell: (key) => <Jump kind="tenant" name={key.tenant} /> },
    {
      key: 'revoke',
      header: 'Revoke',
      cell: (key) => (
        <button
          type="button"
          class={styles.button}
          aria-label={`Revoke key ${key.id}`}
          onClick={() =>
            editsOn(config) ? setRevoking(key) : change(removeKey(key.id, key.tenant))
          }
        >
          Revoke
        </button>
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
