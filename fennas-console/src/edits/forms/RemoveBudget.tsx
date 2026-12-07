import { del, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';

type RemoveBudgetProps = {
  config: ConfigView;
  tenant: string;
  onChanged: () => void;
  onClose: () => void;
};

export function RemoveBudget({ config, tenant, onChanged, onClose }: RemoveBudgetProps) {
  return (
    <ConfirmEdit
      title={`Remove the budget of ${tenant}`}
      send={(dryRun) =>
        del<ConfigChange>(`/tenants/${segment(tenant)}/budget`, config.version, dryRun)
      }
      config={config}
      warning={`Nothing will cap what ${tenant} spends. What it has spent stays in the audit trail and the usage report.`}
      confirmLabel="Remove budget"
      onChanged={onChanged}
      onClose={onClose}
    >
      <p>Removes the spending limit of {tenant}.</p>
    </ConfirmEdit>
  );
}
