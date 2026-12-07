import { useState } from 'preact/hooks';
import { post, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { Segmented } from '../../ui/Segmented';
import { ConfirmEdit } from '../ConfirmEdit';
import { Select } from '../fields';
import {
  emptyDraft,
  GuardFields,
  guardTypes,
  isValid,
  settingsBody,
  type GuardType,
} from './guardFields';
import styles from './forms.module.css';

type AddGuardProps = {
  config: ConfigView;
  policy: string;
  onChanged: () => void;
  onClose: () => void;
};

type Mode = 'monitor' | 'enforce';

export function AddGuard({ config, policy, onChanged, onClose }: AddGuardProps) {
  const [type, setType] = useState<GuardType>('request-size');
  const [draft, setDraft] = useState(emptyDraft);
  const [mode, setMode] = useState<Mode>('monitor');
  const body = { ...settingsBody(type, config, draft), mode };

  return (
    <ConfirmEdit
      title={`Add a guard to ${policy}`}
      send={(dryRun) =>
        post<ConfigChange>(`/policies/${segment(policy)}/guards`, body, config.version, dryRun)
      }
      inputs={JSON.stringify(body)}
      config={config}
      note={
        mode === 'monitor'
          ? 'It records what it would refuse and refuses nothing until you switch it to enforce.'
          : undefined
      }
      disabled={!isValid(type, draft)}
      confirmLabel="Add guard"
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <Select
          id="guard-type"
          label="Type"
          value={type}
          options={guardTypes.map((item) => ({ value: item, label: item }))}
          onChange={(value) => {
            const next = guardTypes.find((item) => item === value);
            if (next) {
              setType(next);
              setDraft(emptyDraft);
            }
          }}
        />
        <GuardFields type={type} config={config} draft={draft} onChange={setDraft} />
        <Segmented<Mode>
          label="Mode"
          value={mode}
          options={[
            { value: 'monitor', label: 'Monitor first' },
            { value: 'enforce', label: 'Enforce now' },
          ]}
          onChange={setMode}
        />
      </div>
    </ConfirmEdit>
  );
}
