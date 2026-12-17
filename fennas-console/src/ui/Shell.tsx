import type { ComponentChildren } from 'preact';
import { useEffect, useRef, useState } from 'preact/hooks';
import { get } from '../api/client';
import type { AdminInfo } from '../api/types';
import { route } from '../router';
import { SideNav } from './SideNav';
import styles from './Shell.module.css';
import { Toasts } from './Toast';
import { TopBar } from './TopBar';
import { useMedia } from './useMedia';
import { useModal } from './useModal';

const key = 'fennas.sidebar';

function storedSidebar(): boolean | null {
  try {
    const value = localStorage.getItem(key);
    return value === 'collapsed' ? true : value === 'open' ? false : null;
  } catch {
    return null;
  }
}

function section(name: string): string {
  return name === 'batch' || name === 'record' ? 'audit' : name;
}

function MobileMenu({ current, close }: { current: string; close: () => void }) {
  const panel = useRef<HTMLDivElement>(null);
  useModal(panel, close);
  useEffect(() => {
    panel.current?.querySelector<HTMLElement>('nav a')?.focus();
  }, []);
  return (
    <>
      <div ref={panel} role="dialog" aria-modal="true" aria-label="Navigation">
        <SideNav current={current} collapsed={false} drawer onNavigate={close} />
      </div>
      <button
        type="button"
        class={styles.backdrop}
        tabIndex={-1}
        aria-hidden="true"
        onClick={close}
      />
    </>
  );
}

export function Shell({ children }: { children: ComponentChildren }) {
  const narrow = useMedia('(max-width: 799px)');
  const medium = useMedia('(max-width: 1199px)');
  const [chosen, setChosen] = useState(storedSidebar);
  const [drawer, setDrawer] = useState(false);
  const [version, setVersion] = useState<string | null>(null);
  const toggle = useRef<HTMLButtonElement>(null);
  const main = useRef<HTMLElement>(null);

  const collapsed = !narrow && (chosen ?? medium);
  const current = section(route.value.name);
  const open = narrow && drawer;

  useEffect(() => {
    get<AdminInfo>('/info')
      .then((info) => setVersion(info.version))
      .catch(() => undefined);
  }, []);

  useEffect(() => {
    if (!narrow) {
      setDrawer(false);
    }
  }, [narrow]);

  function onToggle() {
    if (narrow) {
      toggle.current?.focus();
      setDrawer(!drawer);
      return;
    }
    const next = !collapsed;
    setChosen(next);
    try {
      localStorage.setItem(key, next ? 'collapsed' : 'open');
    } catch {}
  }

  const dotted = current === 'flow' || current === 'audit';

  return (
    <div class={styles.shell}>
      <a
        class={styles.skip}
        inert={open}
        href="#main"
        onClick={(event) => {
          event.preventDefault();
          main.current?.focus();
        }}
      >
        Skip to main content
      </a>
      <TopBar
        version={version}
        narrow={narrow}
        collapsed={collapsed}
        drawerOpen={open}
        onToggle={onToggle}
        toggleRef={toggle}
      />
      <div class={styles.body}>
        {!narrow && (
          <SideNav
            current={current}
            collapsed={collapsed}
            drawer={open}
            onNavigate={() => setDrawer(false)}
          />
        )}
        {open && <MobileMenu current={current} close={() => setDrawer(false)} />}
        <main
          id="main"
          inert={open}
          tabIndex={-1}
          ref={main}
          class={`${styles.main} ${dotted ? 'canvas' : ''}`}
        >
          {dotted ? children : <div class={styles.content}>{children}</div>}
        </main>
      </div>
      <div inert={open}>
        <Toasts />
      </div>
    </div>
  );
}
