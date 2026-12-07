import { del, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { Dialog } from '../../ui/Dialog';
import { ConfirmEdit } from '../ConfirmEdit';
import confirm from '../ConfirmEdit.module.css';

type RemoveTenantProps = {
  config: ConfigView;
  tenant: string;
  onChanged: () => void;
  onClose: () => void;
};

export function RemoveTenant({ config, tenant, onChanged, onClose }: RemoveTenantProps) {
  const keys = config.keys.filter((item) => item.tenant === tenant).length;
  if (keys > 0) {
    return (
      <Dialog title={`Remove ${tenant}?`} onClose={onClose}>
        <p>
          {tenant} still has {keys === 1 ? '1 key' : `${keys} keys`}. Revoke them first.
        </p>
        <div class={confirm.buttons}>
          <button type="button" class={confirm.cancel} onClick={onClose}>
            Cancel
          </button>
        </div>
      </Dialog>
    );
  }
  return (
    <ConfirmEdit
      title={`Remove ${tenant}?`}
      send={(dryRun) => del<ConfigChange>(`/tenants/${segment(tenant)}`, config.version, dryRun)}
      config={config}
      warning={`${tenant} is removed from fennas.yaml with its budget and limits. Its past calls stay in the audit trail. The console can't undo this; the version before is kept in config-history.`}
      confirmLabel="Remove tenant"
      onChanged={onChanged}
      onClose={onClose}
    >
      <p>Remove {tenant} from the config.</p>
    </ConfirmEdit>
  );
}
