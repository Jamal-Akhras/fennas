import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Field } from '../fields';
import styles from './forms.module.css';

type UserHeaderProps = {
  config: ConfigView;
  tenant: string;
  onChanged: () => void;
  onClose: () => void;
};

const name = /^[A-Za-z0-9-]+$/;

export function UserHeader({ config, tenant, onChanged, onClose }: UserHeaderProps) {
  const [header, setHeader] = useState(
    config.tenants.find((item) => item.name === tenant)?.userHeader ?? '',
  );
  const auditOff = config.audit.mode === 'off';
  const valid = header === '' || name.test(header);

  return (
    <ConfirmEdit
      title={`User header for ${tenant}`}
      send={(dryRun) =>
        put<ConfigChange>(
          `/tenants/${segment(tenant)}/user-header`,
          { userHeader: header === '' ? null : header },
          config.version,
          dryRun,
        )
      }
      inputs={header}
      config={config}
      note="Fennas records a keyed hash of this header's value with each call, so usage can be grouped by user. The header is the application's word, not proof."
      disabled={auditOff || !valid}
      confirmLabel={header === '' ? 'Stop recording users' : 'Set header'}
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <Field
          id="user-header"
          label="Header name"
          value={header}
          disabled={auditOff}
          hint={auditOff ? 'Needs the audit trail, where the user is recorded.' : undefined}
          problem={valid ? undefined : 'Letters, digits and hyphens, such as X-User-Id'}
          onInput={setHeader}
        />
      </div>
    </ConfirmEdit>
  );
}
