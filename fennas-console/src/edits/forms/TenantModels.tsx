import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Checks } from '../fields';

type TenantModelsProps = {
  config: ConfigView;
  tenant: string;
  onChanged: () => void;
  onClose: () => void;
};

export function TenantModels({ config, tenant, onChanged, onClose }: TenantModelsProps) {
  const current = config.tenants.find((item) => item.name === tenant)?.models ?? [];
  const [models, setModels] = useState(current);

  const added = models.filter((model) => !current.includes(model));
  let warning: string | undefined;
  if (models.length === 0) {
    warning = `With no models, every call from ${tenant} is answered as model not found.`;
  } else if (added.length > 0) {
    warning = `${tenant} will be able to call ${added.join(', ')}.`;
  }

  return (
    <ConfirmEdit
      title={`Models for ${tenant}`}
      send={(dryRun) =>
        put<ConfigChange>(`/tenants/${segment(tenant)}/models`, { models }, config.version, dryRun)
      }
      inputs={models.join('|')}
      config={config}
      warning={warning}
      confirmLabel="Set models"
      onChanged={onChanged}
      onClose={onClose}
    >
      <Checks
        legend="Models"
        options={config.models.map((model) => model.name)}
        selected={models}
        onChange={setModels}
      />
    </ConfirmEdit>
  );
}
