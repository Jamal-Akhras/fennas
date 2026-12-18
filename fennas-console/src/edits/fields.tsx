import { useState } from 'preact/hooks';
import styles from './fields.module.css';

type FieldProps = {
  id: string;
  label: string;
  value: string;
  onInput: (value: string) => void;
  problem?: string;
  hint?: string;
  disabled?: boolean;
  inputMode?: 'numeric' | 'text';
  options?: string[];
};

export function Field({
  id,
  label,
  value,
  onInput,
  problem,
  hint,
  disabled = false,
  inputMode = 'text',
  options,
}: FieldProps) {
  const described = problem ? `${id}-problem` : hint ? `${id}-hint` : undefined;
  return (
    <div class={styles.field}>
      <label for={id} class={styles.label}>
        {label}
      </label>
      <input
        id={id}
        class={styles.input}
        type="text"
        inputMode={inputMode}
        autoComplete="off"
        spellcheck={false}
        list={options ? `${id}-options` : undefined}
        value={value}
        disabled={disabled}
        aria-invalid={problem !== undefined}
        aria-describedby={described}
        onInput={(event) => onInput(event.currentTarget.value)}
      />
      {options && (
        <datalist id={`${id}-options`}>
          {options.map((option) => (
            <option key={option} value={option} />
          ))}
        </datalist>
      )}
      {problem ? (
        <p id={`${id}-problem`} class={styles.problem}>
          {problem}
        </p>
      ) : (
        hint && (
          <p id={`${id}-hint`} class={styles.hint}>
            {hint}
          </p>
        )
      )}
    </div>
  );
}

type Choice = { value: string; label: string };

function option(choice: Choice) {
  return <option key={choice.value} value={choice.value}>{choice.label}</option>;
}

type SelectProps = {
  id: string;
  label: string;
  value: string;
  options: (Choice | { label: string; options: Choice[] })[];
  describedBy?: string;
  onChange: (value: string) => void;
};

export function Select({ id, label, value, options, describedBy, onChange }: SelectProps) {
  return (
    <div class={styles.field}>
      <label for={id} class={styles.label}>
        {label}
      </label>
      <select
        id={id}
        class={styles.select}
        value={value}
        aria-describedby={describedBy}
        onChange={(event) => onChange(event.currentTarget.value)}
      >
        {options.map((item) => 'options' in item
          ? <optgroup key={item.label} label={item.label}>{item.options.map(option)}</optgroup>
          : option(item))}
      </select>
    </div>
  );
}

type ChecksProps = {
  legend: string;
  options: string[];
  selected: string[];
  onChange: (selected: string[]) => void;
};

export function Checks({ legend, options, selected, onChange }: ChecksProps) {
  return (
    <fieldset class={styles.checks}>
      <legend class={styles.label}>{legend}</legend>
      {options.map((option) => (
        <label key={option} class={styles.check}>
          <input
            type="checkbox"
            checked={selected.includes(option)}
            onChange={(event) =>
              onChange(
                event.currentTarget.checked
                  ? [...selected, option]
                  : selected.filter((item) => item !== option),
              )
            }
          />
          {option}
        </label>
      ))}
    </fieldset>
  );
}

type ItemsProps = {
  legend: string;
  items: string[];
  onChange: (items: string[]) => void;
};

export function Items({ legend, items, onChange }: ItemsProps) {
  const [draft, setDraft] = useState('');
  const entry = draft.trim();
  const addable = entry !== '' && !items.includes(entry);

  function add() {
    onChange([...items, entry]);
    setDraft('');
  }

  return (
    <fieldset class={styles.checks}>
      <legend class={styles.label}>{legend}</legend>
      {items.length > 0 && (
        <ul class={styles.items}>
          {items.map((item) => (
            <li key={item} class={styles.item}>
              <span class={styles.itemText}>{item}</span>
              <button
                type="button"
                class={styles.itemButton}
                aria-label={`Remove ${item} from ${legend}`}
                onClick={() => onChange(items.filter((other) => other !== item))}
              >
                Remove
              </button>
            </li>
          ))}
        </ul>
      )}
      <div class={styles.add}>
        <input
          class={styles.input}
          type="text"
          autoComplete="off"
          spellcheck={false}
          aria-label={`New entry for ${legend}`}
          value={draft}
          onInput={(event) => setDraft(event.currentTarget.value)}
        />
        <button
          type="button"
          class={styles.itemButton}
          aria-label={`Add to ${legend}`}
          disabled={!addable}
          onClick={add}
        >
          Add
        </button>
      </div>
    </fieldset>
  );
}
