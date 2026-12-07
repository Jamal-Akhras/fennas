import { useState } from 'preact/hooks';
import { post } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Field, Select } from '../fields';
import styles from './forms.module.css';

type AddPolicyProps = {
  config: ConfigView;
  onChanged: () => void;
  onClose: () => void;
};

const validName = /^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/;

export function AddPolicy({ config, onChanged, onClose }: AddPolicyProps) {
  const [name, setName] = useState('');
  const [from, setFrom] = useState('');
  const nameValid = validName.test(name);

  return (
    <ConfirmEdit
      title="Add a policy"
      send={(dryRun) =>
        post<ConfigChange>(
          '/policies',
          { name, from: from === '' ? null : from },
          config.version,
          dryRun,
        )
      }
      inputs={`${name}|${from}`}
      config={config}
      note="No tenant uses it until you choose it for one."
      disabled={!nameValid}
      confirmLabel="Add policy"
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <Field
          id="policy-name"
          label="Name"
          value={name}
          problem={
            name === '' || nameValid
              ? undefined
              : 'Start with a letter or digit, then letters, digits, . _ : and -, at most 128'
          }
          onInput={setName}
        />
        <Select
          id="policy-from"
          label="Start from"
          value={from}
          options={[
            { value: '', label: 'Nothing, an empty policy' },
            ...config.policies.map((item) => ({ value: item.name, label: item.name })),
          ]}
          onChange={setFrom}
        />
      </div>
    </ConfirmEdit>
  );
}
