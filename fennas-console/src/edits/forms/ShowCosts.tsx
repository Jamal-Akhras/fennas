import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';

type ShowCostsProps = {
  config: ConfigView;
  tenant: string;
  onChanged: () => void;
  onClose: () => void;
};

export function ShowCosts({ config, tenant, onChanged, onClose }: ShowCostsProps) {
  const showCosts = !(config.tenants.find((item) => item.name === tenant)?.showsCosts ?? false);
  const label = showCosts ? 'Show costs' : 'Hide costs';
  const note = showCosts
    ? `Each answer to ${tenant} will carry what the call cost in the X-Fennas-Cost header, and ${tenant} may ask for dry runs.`
    : `Answers to ${tenant} will no longer carry their cost.`;

  return (
    <ConfirmEdit
      title={`${label} for ${tenant}`}
      send={(dryRun) =>
        put<ConfigChange>(
          `/tenants/${segment(tenant)}/show-costs`,
          { showCosts },
          config.version,
          dryRun,
        )
      }
      config={config}
      note={note}
      confirmLabel={label}
      onChanged={onChanged}
      onClose={onClose}
    >
      <p>
        {showCosts ? 'Shows' : 'Hides'} what each call costs to {tenant}.
      </p>
    </ConfirmEdit>
  );
}
