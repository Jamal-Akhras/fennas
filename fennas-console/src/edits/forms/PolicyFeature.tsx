import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { Badge } from '../../ui/Badge';
import { ConfirmEdit } from '../ConfirmEdit';
import { Checks, Select } from '../fields';
import { features, featureOptions, imageCovering } from './features';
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
  const coversImages = feature === imageCovering.name;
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
        added.length > 0 && !coversImages
          ? added
              .map(
                (name) =>
                  `${name} requests under policy ${policy} will be allowed to use ${description}.`,
              )
              .join(' ')
          : undefined
      }
      note={coversImages && added.length > 0
        ? `Fennas may hide text in images for these additional request classes: ${added.join(', ')}.`
        : undefined}
      confirmLabel="Set feature"
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <div class={styles.featurePicker}>
          <Select
            id="policy-feature"
            label="Feature"
            value={feature}
            describedBy={coversImages ? 'image-covering-stage image-covering-help' : undefined}
            options={featureOptions}
            onChange={(name) => {
              setFeature(name);
              setClasses(rules[name] ?? []);
            }}
          />
          {coversImages && <span id="image-covering-stage"><Badge kind="Beta" /></span>}
        </div>
        {coversImages && (
          <div class={styles.featureHelp}>
            <div id="image-covering-help">
              <p>
                Fennas covers text your policy detects, such as card numbers.{' '}
                <strong>Anything it misses stays visible to the AI model.</strong>
              </p>
              <p>Use only with images from trusted sources. An administrator must turn on image reading first.</p>
            </div>
            <details class={styles.setup}>
              <summary>Administrator setup</summary>
              <p>
                Image reading is off by default. Set <code>FENNAS_ATTACHMENTS_ENABLED=true</code> in
                the server environment and restart Fennas to turn it on for the whole gateway.
              </p>
            </details>
          </div>
        )}
        <Checks
          legend={coversImages ? 'Allow for requests marked:' : 'Data classes'}
          options={config.dataClasses}
          selected={classes}
          onChange={setClasses}
        />
      </div>
    </ConfirmEdit>
  );
}
