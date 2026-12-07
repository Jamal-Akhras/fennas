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
        value={value}
        disabled={disabled}
        aria-invalid={problem !== undefined}
        aria-describedby={described}
        onInput={(event) => onInput(event.currentTarget.value)}
      />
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

type SelectProps = {
  id: string;
  label: string;
  value: string;
  options: { value: string; label: string }[];
  onChange: (value: string) => void;
};

export function Select({ id, label, value, options, onChange }: SelectProps) {
  return (
    <div class={styles.field}>
      <label for={id} class={styles.label}>
        {label}
      </label>
      <select
        id={id}
        class={styles.select}
        value={value}
        onChange={(event) => onChange(event.currentTarget.value)}
      >
        {options.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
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
