import type { ConfigView, GuardView } from '../../api/types';
import { Field, Items } from '../fields';
import styles from './forms.module.css';

export type GuardType = 'request-size' | 'data-class' | 'tool-names';

export const guardTypes: GuardType[] = ['request-size', 'data-class', 'tool-names'];

export type GuardDraft = {
  maxBytes: string;
  regions: Record<string, string[]>;
  allow: string[];
  refuse: string[];
};

export const emptyDraft: GuardDraft = { maxBytes: '', regions: {}, allow: [], refuse: [] };

const wholeNumber = /^[1-9][0-9]{0,15}$/;

export function draftOf(guard: GuardView): GuardDraft {
  return {
    maxBytes: guard.maxBytes === null ? '' : String(guard.maxBytes),
    regions: guard.regions ?? {},
    allow: guard.allow ?? [],
    refuse: guard.refuse ?? [],
  };
}

export function isValid(type: GuardType, draft: GuardDraft): boolean {
  switch (type) {
    case 'request-size':
      return wholeNumber.test(draft.maxBytes);
    case 'data-class':
      return true;
    case 'tool-names':
      return draft.allow.length > 0 || draft.refuse.length > 0;
  }
}

export function settingsBody(type: GuardType, config: ConfigView, draft: GuardDraft) {
  return {
    type,
    maxBytes: type === 'request-size' ? Number(draft.maxBytes) : null,
    regions:
      type === 'data-class'
        ? Object.fromEntries(
            config.dataClasses.flatMap((name) => {
              const regions = draft.regions[name] ?? [];
              return regions.length > 0 ? [[name, regions]] : [];
            }),
          )
        : null,
    allow: type === 'tool-names' ? draft.allow : null,
    refuse: type === 'tool-names' ? draft.refuse : null,
  };
}

type GuardFieldsProps = {
  type: GuardType;
  config: ConfigView;
  draft: GuardDraft;
  onChange: (draft: GuardDraft) => void;
};

export function GuardFields({ type, config, draft, onChange }: GuardFieldsProps) {
  if (type === 'request-size') {
    return (
      <Field
        id="guard-max-bytes"
        label="Largest request, in bytes"
        inputMode="numeric"
        value={draft.maxBytes}
        problem={
          draft.maxBytes === '' || wholeNumber.test(draft.maxBytes)
            ? undefined
            : 'A whole number above 0'
        }
        onInput={(maxBytes) => onChange({ ...draft, maxBytes })}
      />
    );
  }
  if (type === 'data-class') {
    const regions = [...new Set(config.providers.flatMap((provider) => provider.region ?? []))];
    return (
      <>
        {config.dataClasses.map((name) => (
          <Items
            key={name}
            legend={`Regions for ${name}`}
            items={draft.regions[name] ?? []}
            onChange={(items) =>
              onChange({ ...draft, regions: { ...draft.regions, [name]: items } })
            }
          />
        ))}
        <p class={styles.hint}>
          {regions.length > 0
            ? `The providers are in these regions: ${regions.join(', ')}.`
            : 'No provider has a region.'}
        </p>
      </>
    );
  }
  return (
    <>
      <Items
        legend="Allow only these tools"
        items={draft.allow}
        onChange={(allow) => onChange({ ...draft, allow })}
      />
      <Items
        legend="Refuse these tools"
        items={draft.refuse}
        onChange={(refuse) => onChange({ ...draft, refuse })}
      />
      <p class={styles.hint}>* matches any run of characters.</p>
    </>
  );
}
