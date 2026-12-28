import { useRef, useState } from 'preact/hooks';
import { ApiError, del, post, segment } from '../api/client';
import type { ConfigChange, ConfigView, CreatedKey, KeyScope, KeyView } from '../api/types';
import { Banner } from '../ui/Banner';
import { Dialog } from '../ui/Dialog';
import { Diff } from '../ui/Diff';
import { ConfirmEdit } from './ConfirmEdit';
import { runEdit } from './edit';
import styles from './CreateKey.module.css';

type CreateKeyProps = {
  config: ConfigView;
  replaces?: KeyView;
  onChanged: () => void;
  onClose: () => void;
};

export function CreateKey({ config, replaces, onChanged, onClose }: CreateKeyProps) {
  const only = config.tenants.length === 1 ? config.tenants[0]?.name : undefined;
  const [tenant, setTenant] = useState(replaces?.tenant ?? only ?? '');
  const [scope, setScope] = useState<KeyScope>(replaces?.scope ?? 'inference');
  const [created, setCreated] = useState<CreatedKey | null>(null);
  const [copied, setCopied] = useState(false);
  const [revoking, setRevoking] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const shown = useRef(false);

  async function revoke() {
    if (!replaces || !created) {
      return;
    }
    setRevoking(true);
    setProblem(null);
    try {
      await runEdit(
        () => del<ConfigChange>(`/keys/${segment(replaces.id)}`, created.version),
        onChanged,
      );
      onClose();
    } catch (failure) {
      setProblem(failure instanceof ApiError ? failure.message : "Couldn't revoke the key");
      setRevoking(false);
    }
  }

  async function create() {
    const query = scope === 'receipts' ? '?scope=receipts' : '';
    const result = await runEdit(
      () => post<CreatedKey>(`/tenants/${segment(tenant)}/keys${query}`, undefined, config.version),
      onChanged,
    );
    if (result) {
      shown.current = true;
      setCreated(result);
    }
  }

  async function copy(text: string) {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  }

  if (created) {
    return (
      <Dialog title="Copy the key now" locked onClose={onClose}>
        <div class={styles.field}>
          <label for="new-key" class={styles.label}>
            {scope === 'receipts' ? 'Receipt key' : 'API key'} for {created.tenant}
          </label>
          <div class={styles.keyRow}>
            <input
              id="new-key"
              class={styles.key}
              type="text"
              readOnly
              autoComplete="off"
              spellcheck={false}
              value={created.key}
              onFocus={(event) => event.currentTarget.select()}
            />
            {navigator.clipboard && (
              <button type="button" class={styles.button} onClick={() => copy(created.key)}>
                {copied ? 'Copied' : 'Copy'}
              </button>
            )}
          </div>
        </div>
        <p class={styles.text}>
          This is the only time the key is shown. Fennas keeps its hash, not the key. If you lose
          it, revoke it and create another.
        </p>
        <div>
          <h3 class={styles.heading}>What changed in fennas.yaml</h3>
          <Diff text={created.diff} />
        </div>
        {problem && <Banner kind="error">{problem}</Banner>}
        {replaces ? (
          <>
            <div class={styles.choices}>
              <button
                type="button"
                class={styles.button}
                disabled={revoking}
                onClick={onClose}
              >
                Keep {replaces.id} for now
              </button>
              <button
                type="button"
                class={styles.button}
                disabled={revoking}
                onClick={revoke}
              >
                Revoke {replaces.id} now
              </button>
            </div>
            <p class={styles.text}>
              Move your application to the new key first. Calls with the old key get 401 as soon as
              it is revoked.
            </p>
          </>
        ) : (
          <button type="button" class={`${styles.button} ${styles.done}`} onClick={onClose}>
            Done
          </button>
        )}
      </Dialog>
    );
  }

  return (
    <ConfirmEdit
      title={replaces ? `Rotate key ${replaces.id}` : 'Create a key'}
      explain="Adds one entry under keys. Fennas keeps the scope and key hash, not the credential."
      config={config}
      disabled={tenant === ''}
      confirmLabel="Create key"
      onConfirm={create}
      onChanged={onChanged}
      onClose={() => {
        if (!shown.current) {
          onClose();
        }
      }}
    >
      {replaces ? (
        <p class={styles.text}>
          Creates a new {scope === 'receipts' ? 'receipt-only' : 'inference'} key for{' '}
          {replaces.tenant}. Key {replaces.id} keeps working until you revoke it.
        </p>
      ) : (
        <>
          <div class={styles.field}>
            <label for="key-tenant" class={styles.label}>
              Tenant
            </label>
            <select
              id="key-tenant"
              class={styles.select}
              value={tenant}
              onChange={(event) => setTenant(event.currentTarget.value)}
            >
              {only === undefined && <option value="">Choose a tenant</option>}
              {config.tenants.map((item) => (
                <option key={item.name} value={item.name}>
                  {item.name}
                </option>
              ))}
            </select>
          </div>
          <div class={styles.field}>
            <label for="key-scope" class={styles.label}>
              Scope
            </label>
            <select
              id="key-scope"
              class={styles.select}
              value={scope}
              onChange={(event) =>
                setScope(event.currentTarget.value === 'receipts' ? 'receipts' : 'inference')
              }
            >
              <option value="inference">Inference</option>
              <option value="receipts">Receipts (read only)</option>
            </select>
          </div>
        </>
      )}
    </ConfirmEdit>
  );
}
