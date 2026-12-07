import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Checks, Field } from '../fields';
import styles from './forms.module.css';

type PolicyDetectorProps = {
  config: ConfigView;
  policy: string;
  rule: 'redact' | 'refuse';
  onChanged: () => void;
  onClose: () => void;
};

export function PolicyDetector({ config, policy, rule, onChanged, onClose }: PolicyDetectorProps) {
  const rules = config.policies.find((item) => item.name === policy)?.[rule] ?? {};
  const [detector, setDetector] = useState('');
  const [classes, setClasses] = useState<string[]>([]);
  const name = detector.trim();
  const current = rules[name] ?? [];
  const dropped = current.filter((item) => !classes.includes(item));
  const done = rule === 'redact' ? 'redacted' : 'refused';

  return (
    <ConfirmEdit
      title={`${rule === 'redact' ? 'Redact' : 'Refuse'} for ${policy}`}
      send={(dryRun) =>
        put<ConfigChange>(
          `/policies/${segment(policy)}/${rule}/${segment(name)}`,
          { dataClasses: classes },
          config.version,
          dryRun,
        )
      }
      inputs={`${name}|${classes.join(',')}`}
      config={config}
      warning={
        dropped.length > 0
          ? dropped
              .map(
                (item) => `${name} will no longer be ${done} for ${item} under policy ${policy}.`,
              )
              .join(' ')
          : undefined
      }
      note="A rule listed for a class must also be listed for every stricter class a tenant can reach. Review says if it is not."
      disabled={name === ''}
      confirmLabel="Set rule"
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <Field
          id="policy-detector"
          label="Detector"
          value={detector}
          options={config.detectors}
          onInput={(value) => {
            setDetector(value);
            setClasses(rules[value.trim()] ?? []);
          }}
        />
        <Checks
          legend="Data classes"
          options={config.dataClasses}
          selected={classes}
          onChange={setClasses}
        />
      </div>
    </ConfirmEdit>
  );
}
