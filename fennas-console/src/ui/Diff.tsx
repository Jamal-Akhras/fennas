import styles from './Diff.module.css';

type DiffProps = { text: string };

function kindOf(line: string): 'hunk' | 'added' | 'removed' | 'context' {
  if (line.startsWith('@@')) {
    return 'hunk';
  }
  if (line.startsWith('+')) {
    return 'added';
  }
  if (line.startsWith('-')) {
    return 'removed';
  }
  return 'context';
}

export function Diff({ text }: DiffProps) {
  if (text === '') {
    return null;
  }
  const lines = text.endsWith('\n')
    ? text.slice(0, -1).split('\n')
    : text.split('\n');
  return (
    <div class={styles.diff} role="group" aria-label="Changes to fennas.yaml">
      {lines.map((line, index) => {
        const kind = kindOf(line);
        return (
          <div key={index} class={styles[kind]}>
            {(kind === 'added' || kind === 'removed') && (
              <span class={styles.word}>{kind} </span>
            )}
            {line}
          </div>
        );
      })}
    </div>
  );
}
