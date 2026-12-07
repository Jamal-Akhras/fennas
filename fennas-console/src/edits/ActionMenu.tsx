import styles from './ActionMenu.module.css';

export type MenuOption = { id: string; label: string };

type ActionMenuProps = {
  name: string;
  options: MenuOption[];
  onPick: (id: string) => void;
};

export function ActionMenu({ name, options, onPick }: ActionMenuProps) {
  return (
    <select
      class={styles.menu}
      aria-label={`Change ${name}`}
      value=""
      onChange={(event) => {
        const id = event.currentTarget.value;
        event.currentTarget.value = '';
        if (id !== '') {
          onPick(id);
        }
      }}
    >
      <option value="">Change…</option>
      {options.map((option) => (
        <option key={option.id} value={option.id}>
          {option.label}
        </option>
      ))}
    </select>
  );
}
