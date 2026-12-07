import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Select } from '../fields';

type TenantPolicyProps = {
  config: ConfigView;
  tenant: string;
  onChanged: () => void;
  onClose: () => void;
};

export function TenantPolicy({ config, tenant, onChanged, onClose }: TenantPolicyProps) {
  const current = config.tenants.find((item) => item.name === tenant)?.policy ?? '';
  const [policy, setPolicy] = useState(current);
  const differs = policy !== current;

  return (
    <ConfirmEdit
      title={`Policy for ${tenant}`}
      send={(dryRun) =>
        put<ConfigChange>(`/tenants/${segment(tenant)}/policy`, { policy }, config.version, dryRun)
      }
      inputs={policy}
      config={config}
      warning={
        differs
          ? `${tenant}'s calls will be checked by policy ${policy} instead of ${current} as soon as this is written.`
          : undefined
      }
      disabled={!differs}
      confirmLabel={`Use ${policy}`}
      onChanged={onChanged}
      onClose={onClose}
    >
      <Select
        id="tenant-policy"
        label="Policy"
        value={policy}
        options={config.policies.map((item) => ({ value: item.name, label: item.name }))}
        onChange={setPolicy}
      />
    </ConfirmEdit>
  );
}
