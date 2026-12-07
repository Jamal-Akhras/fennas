import { del, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { Dialog } from '../../ui/Dialog';
import { ConfirmEdit } from '../ConfirmEdit';
import confirm from '../ConfirmEdit.module.css';

type RemovePolicyProps = {
  config: ConfigView;
  policy: string;
  onChanged: () => void;
  onClose: () => void;
};

export function RemovePolicy({ config, policy, onChanged, onClose }: RemovePolicyProps) {
  const users = config.tenants
    .filter((tenant) => tenant.policy === policy)
    .map((tenant) => tenant.name);
  if (users.length > 0) {
    return (
      <Dialog title={`Remove ${policy}?`} onClose={onClose}>
        <p>
          Policy {policy} is used by {users.join(', ')}. Give them another policy first.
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
      title={`Remove ${policy}?`}
      send={(dryRun) => del<ConfigChange>(`/policies/${segment(policy)}`, config.version, dryRun)}
      config={config}
      warning={`Policy ${policy} is removed from fennas.yaml. The console can't undo this; the version before is kept in config-history.`}
      confirmLabel="Remove policy"
      onChanged={onChanged}
      onClose={onClose}
    >
      <p>Remove policy {policy} from the config.</p>
    </ConfirmEdit>
  );
}
