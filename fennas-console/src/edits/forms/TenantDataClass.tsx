import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Select } from '../fields';

type TenantDataClassProps = {
  config: ConfigView;
  tenant: string;
  onChanged: () => void;
  onClose: () => void;
};

export function TenantDataClass({ config, tenant, onChanged, onClose }: TenantDataClassProps) {
  const current = config.tenants.find((item) => item.name === tenant)?.dataClass ?? null;
  const [dataClass, setDataClass] = useState(current ?? '');
  const differs = dataClass !== (current ?? '');
  const options = config.dataClasses.map((name) => ({ value: name, label: name }));

  let warning: string | undefined;
  let note: string | undefined;
  const looser =
    current !== null && config.dataClasses.indexOf(dataClass) < config.dataClasses.indexOf(current);
  if (differs && looser) {
    warning = `${dataClass} is less strict than ${current}. ${tenant}'s calls may reach more regions, and fewer redaction rules may apply.`;
  } else if (differs) {
    note = `Calls are refused if no provider region is allowed for ${dataClass}.`;
  }

  return (
    <ConfirmEdit
      title={`Data class for ${tenant}`}
      send={(dryRun) =>
        put<ConfigChange>(
          `/tenants/${segment(tenant)}/data-class`,
          { dataClass },
          config.version,
          dryRun,
        )
      }
      inputs={dataClass}
      config={config}
      warning={warning}
      note={note}
      disabled={!differs || dataClass === ''}
      confirmLabel="Set data class"
      onChanged={onChanged}
      onClose={onClose}
    >
      <Select
        id="tenant-data-class"
        label="Data class"
        value={dataClass}
        options={current === null ? [{ value: '', label: 'None' }, ...options] : options}
        onChange={setDataClass}
      />
    </ConfirmEdit>
  );
}
