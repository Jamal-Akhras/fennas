import { render, type ComponentChildren } from 'preact';
import { useEffect, useLayoutEffect, useRef, useState } from 'preact/hooks';
import { ChevronDown } from '../ui/icons';
import styles from './ActionMenu.module.css';

export type MenuOption = { id: string; label: string };

type ActionMenuProps = {
  name: string;
  options: MenuOption[];
  onPick: (id: string) => void;
};

type Start = 'first' | 'last';

const gap = 4;

function Elsewhere({ children }: { children: ComponentChildren }) {
  const host = useRef<HTMLDivElement | null>(null);
  useLayoutEffect(() => {
    if (!host.current) {
      host.current = document.body.appendChild(document.createElement('div'));
    }
    render(children, host.current);
  });
  useLayoutEffect(() => {
    return () => {
      if (host.current) {
        render(null, host.current);
        host.current.remove();
        host.current = null;
      }
    };
  }, []);
  return null;
}

export function ActionMenu({ name, options, onPick }: ActionMenuProps) {
  const [start, setStart] = useState<Start | null>(null);
  const button = useRef<HTMLButtonElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const placed = useRef({ top: 0, right: 0 });
  const open = start !== null;
  const label = `Change ${name}`;

  const items = () =>
    Array.from(menu.current?.querySelectorAll<HTMLElement>('[role="menuitem"]') ?? []);

  useLayoutEffect(() => {
    const element = menu.current;
    const anchor = button.current;
    if (!start || !element || !anchor) {
      return;
    }
    const rect = anchor.getBoundingClientRect();
    placed.current = { top: rect.top, right: rect.right };
    const height = element.offsetHeight;
    const below = rect.bottom + gap;
    const fits = below + height <= window.innerHeight;
    const top = fits || rect.top - gap - height < 0 ? below : rect.top - gap - height;
    element.style.setProperty('--menu-top', `${top}px`);
    element.style.setProperty('--menu-right', `${document.documentElement.clientWidth - rect.right}px`);
    const all = items();
    (start === 'first' ? all[0] : all[all.length - 1])?.focus();
  }, [start]);

  useEffect(() => {
    if (!open) {
      return;
    }
    const close = () => setStart(null);
    const press = (event: Event) => {
      const target = event.target;
      if (
        target instanceof Node &&
        !menu.current?.contains(target) &&
        !button.current?.contains(target)
      ) {
        close();
      }
    };
    const scrolled = () => {
      const rect = button.current?.getBoundingClientRect();
      const at = placed.current;
      if (!rect || Math.abs(rect.top - at.top) > 1 || Math.abs(rect.right - at.right) > 1) {
        close();
      }
    };
    document.addEventListener('pointerdown', press);
    window.addEventListener('scroll', scrolled, true);
    window.addEventListener('resize', close);
    return () => {
      document.removeEventListener('pointerdown', press);
      window.removeEventListener('scroll', scrolled, true);
      window.removeEventListener('resize', close);
    };
  }, [open]);

  const pick = (id: string) => {
    setStart(null);
    button.current?.focus();
    onPick(id);
  };

  const move = (event: KeyboardEvent) => {
    const all = items();
    const at = all.indexOf(document.activeElement as HTMLElement);
    const go = (index: number) => {
      event.preventDefault();
      all[(index + all.length) % all.length]?.focus();
    };
    if (event.key === 'ArrowDown') {
      go(at + 1);
    } else if (event.key === 'ArrowUp') {
      go(at < 0 ? all.length - 1 : at - 1);
    } else if (event.key === 'Home') {
      go(0);
    } else if (event.key === 'End') {
      go(all.length - 1);
    } else if (event.key === 'Escape') {
      event.preventDefault();
      setStart(null);
      button.current?.focus();
    } else if (event.key === 'Tab') {
      setStart(null);
      button.current?.focus();
    }
  };

  return (
    <>
      <button
        ref={button}
        type="button"
        class={styles.button}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label={label}
        onClick={() => setStart(open ? null : 'first')}
        onKeyDown={(event) => {
          if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
            event.preventDefault();
            setStart(event.key === 'ArrowDown' ? 'first' : 'last');
          }
        }}
      >
        Change
        <ChevronDown size={14} />
      </button>
      {open && (
        <Elsewhere>
          <div ref={menu} class={styles.menu} role="menu" aria-label={label} onKeyDown={move}>
            {options.map((option) => (
              <button
                key={option.id}
                type="button"
                role="menuitem"
                tabIndex={-1}
                class={styles.item}
                onClick={() => pick(option.id)}
              >
                {option.label}
              </button>
            ))}
          </div>
        </Elsewhere>
      )}
    </>
  );
}
