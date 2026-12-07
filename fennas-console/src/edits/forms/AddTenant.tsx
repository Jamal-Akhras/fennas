import { useState } from 'preact/hooks';
import { post } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Checks, Field, Select } from '../fields';
import styles from './forms.module.css';

type AddTenantProps = {
  config: ConfigView;
  onChanged: () => void;
  onClose: () => void;
};

const validName = /^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/;

export function AddTenant({ config, onChanged, onClose }: AddTenantProps) {
  const [name, setName] = useState('');
  const [models, setModels] = useState<string[]>([]);
  const [dataClass, setDataClass] = useState('');
  const [policy, setPolicy] = useState('');
  const needsClass = config.dataClasses.length > 0;
  const nameValid = validName.test(name);

  return (
    <ConfirmEdit
      title="Add a tenant"
      send={(dryRun) =>
        post<ConfigChange>(
          '/tenants',
          {
            name,
            models,
            dataClass: dataClass === '' ? null : dataClass,
            policy: policy === '' ? null : policy,
          },
          config.version,
          dryRun,
        )
      }
      inputs={`${name}|${models.join(',')}|${dataClass}|${policy}`}
      config={config}
      note="It has no key yet; create one under Keys. It has no budget or rate limits until you set them."
      disabled={!nameValid || (needsClass && dataClass === '')}
      confirmLabel="Add tenant"
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <Field
          id="tenant-name"
          label="Name"
          value={name}
          problem={
            name === '' || nameValid
              ? undefined
              : 'Start with a letter or digit, then letters, digits, . _ : and -, at most 128'
          }
          onInput={setName}
        />
        <Checks
          legend="Models"
          options={config.models.map((model) => model.name)}
          selected={models}
          onChange={setModels}
        />
        {needsClass && (
          <Select
            id="tenant-data-class"
            label="Data class"
            value={dataClass}
            options={[
              { value: '', label: 'Choose a data class' },
              ...config.dataClasses.map((item) => ({ value: item, label: item })),
            ]}
            onChange={setDataClass}
          />
        )}
        <Select
          id="tenant-policy"
          label="Policy"
          value={policy}
          options={[
            { value: '', label: 'Not set' },
            ...config.policies.map((item) => ({ value: item.name, label: item.name })),
          ]}
          onChange={setPolicy}
        />
      </div>
    </ConfirmEdit>
  );
}
