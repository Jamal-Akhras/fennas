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
