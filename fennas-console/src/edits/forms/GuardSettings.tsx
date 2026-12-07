import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import {
  draftOf,
  GuardFields,
  guardTypes,
  isValid,
  settingsBody,
  type GuardDraft,
  type GuardType,
} from './guardFields';
import styles from './forms.module.css';

type GuardSettingsProps = {
  config: ConfigView;
  policy: string;
  index: number;
  onChanged: () => void;
  onClose: () => void;
};

function added(before: string[], after: string[]): string[] {
  return after.filter((item) => !before.includes(item));
}

function consequences(
  type: GuardType,
  config: ConfigView,
  before: GuardDraft,
  after: GuardDraft,
): { warning?: string; note?: string } {
  if (type === 'request-size') {
    const raised = Number(after.maxBytes) > Number(before.maxBytes);
    return raised ? { warning: `Requests up to ${after.maxBytes} bytes will be let through.` } : {};
  }
  if (type === 'data-class') {
    const widened = config.dataClasses.flatMap((name) => {
      const regions = added(before.regions[name] ?? [], after.regions[name] ?? []);
      return regions.length > 0
        ? [`${name} data will be allowed to go to ${regions.join(', ')}.`]
        : [];
    });
    const closed = config.dataClasses.flatMap((name) =>
      (before.regions[name] ?? []).length > 0 && (after.regions[name] ?? []).length === 0
        ? [`${name} data will be refused everywhere.`]
        : [],
    );
    return {
      warning: widened.length > 0 ? widened.join(' ') : undefined,
      note: closed.length > 0 ? closed.join(' ') : undefined,
    };
  }
  const freed = before.refuse.filter((tool) => !after.refuse.includes(tool));
  const parts = [
    ...(freed.length > 0 ? [`${freed.join(', ')} no longer refused`] : []),
    ...(before.allow.length > 0 && after.allow.length === 0
      ? ['every tool, as no list limits them']
      : []),
    ...(before.allow.length > 0 &&
    after.allow.length > 0 &&
    added(before.allow, after.allow).length > 0
      ? [`${added(before.allow, after.allow).join(', ')} added to the allowed tools`]
      : []),
  ];
  return parts.length > 0
    ? { warning: `More tools will be let through: ${parts.join('; ')}.` }
    : {};
}

export function GuardSettings({ config, policy, index, onChanged, onClose }: GuardSettingsProps) {
  const guard = config.policies.find((item) => item.name === policy)?.guards[index];
  const type = guardTypes.find((item) => item === guard?.type);
  const before = guard ? draftOf(guard) : null;
  const [draft, setDraft] = useState(before);
  if (!type || !before || !draft) {
    return null;
  }
  const { warning, note } = consequences(type, config, before, draft);
  const body = { ...settingsBody(type, config, draft), mode: null };

  return (
    <ConfirmEdit
      title={`Change ${type} in ${policy}`}
      send={(dryRun) =>
        put<ConfigChange>(
          `/policies/${segment(policy)}/guards/${index}`,
          body,
          config.version,
          dryRun,
        )
      }
      inputs={JSON.stringify(body)}
      config={config}
      warning={warning}
      note={note}
      disabled={!isValid(type, draft)}
      confirmLabel="Change guard"
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <GuardFields type={type} config={config} draft={draft} onChange={setDraft} />
      </div>
    </ConfirmEdit>
  );
}
