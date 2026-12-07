import { del, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';

type RemoveGuardProps = {
  config: ConfigView;
  policy: string;
  index: number;
  onChanged: () => void;
  onClose: () => void;
};

export function RemoveGuard({ config, policy, index, onChanged, onClose }: RemoveGuardProps) {
  const type = config.policies.find((item) => item.name === policy)?.guards[index]?.type;
  if (type === undefined) {
    return null;
  }
  const users = config.tenants
    .filter((tenant) => tenant.policy === policy)
    .map((tenant) => tenant.name);

  return (
    <ConfirmEdit
      title={`Remove ${type} from ${policy}?`}
      send={(dryRun) =>
        del<ConfigChange>(`/policies/${segment(policy)}/guards/${index}`, config.version, dryRun)
      }
      config={config}
      warning={`Policy ${policy} will no longer check ${type}. It is used by ${users.length > 0 ? users.join(', ') : 'no tenant'}.`}
      confirmLabel="Remove guard"
      onChanged={onChanged}
      onClose={onClose}
    >
      <p>
        Remove the {type} guard from policy {policy}.
      </p>
    </ConfirmEdit>
  );
}
