import type { ComponentChildren } from 'preact';
import type { ConfigView } from '../../api/types';
import { forSection, type SectionName, type Snippet } from '../../edits/snippets';
import { href } from '../../router';
import styles from './Config.module.css';

export type Change = (snippet: Snippet) => void;
export type SectionProps = { config: ConfigView; change: Change };

export function anchor(kind: string, name: string): string {
  return `${kind}-${name}`;
}

export function Jump({ kind, name }: { kind: string; name: string }) {
  return (
    <a
      href={href('config')}
      onClick={(event) => {
        event.preventDefault();
        document.getElementById(anchor(kind, name))?.scrollIntoView?.();
      }}
    >
      {name}
    </a>
  );
}

export function Name({ kind, name }: { kind: string; name: string }) {
  return (
    <span id={anchor(kind, name)} class={styles.name}>
      {name}
    </span>
  );
}

export function List({ items }: { items: string[] }) {
  return <>{items.length === 0 ? <span class={styles.none}>none</span> : items.join(', ')}</>;
}

export function Section({
  title,
  name,
  config,
  change,
  children,
}: SectionProps & { title: string; name: SectionName; children: ComponentChildren }) {
  return (
    <section class={styles.section} aria-label={title}>
      <div class={styles.head}>
        <h2 class={styles.title}>{title}</h2>
        <button
          type="button"
          class={styles.button}
          aria-label={`How do I change ${title.toLowerCase()}?`}
          onClick={() => change(forSection(name, config))}
        >
          How do I change this?
        </button>
      </div>
      {children}
    </section>
  );
}
