import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Checks, Select } from '../fields';
import { features } from './features';
import styles from './forms.module.css';

type PolicyFeatureProps = {
  config: ConfigView;
  policy: string;
  onChanged: () => void;
  onClose: () => void;
};

export function PolicyFeature({ config, policy, onChanged, onClose }: PolicyFeatureProps) {
  const rules = config.policies.find((item) => item.name === policy)?.features ?? {};
  const [feature, setFeature] = useState(features[0]?.name ?? '');
  const [classes, setClasses] = useState(rules[feature] ?? []);
  const current = rules[feature] ?? [];
  const description = features.find((item) => item.name === feature)?.description ?? feature;
  const added = classes.filter((name) => !current.includes(name));

  return (
    <ConfirmEdit
      title={`Features of ${policy}`}
      send={(dryRun) =>
        put<ConfigChange>(
          `/policies/${segment(policy)}/features/${segment(feature)}`,
          { dataClasses: classes },
          config.version,
          dryRun,
        )
      }
      inputs={`${feature}|${classes.join(',')}`}
      config={config}
      warning={
        added.length > 0
          ? added
              .map(
                (name) =>
                  `${name} requests under policy ${policy} will be allowed to use ${description}.`,
              )
              .join(' ')
          : undefined
      }
      confirmLabel="Set feature"
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <Select
          id="policy-feature"
          label="Feature"
          value={feature}
          options={features.map((item) => ({
            value: item.name,
            label: `${item.name} (${item.description})`,
          }))}
          onChange={(name) => {
            setFeature(name);
            setClasses(rules[name] ?? []);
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
