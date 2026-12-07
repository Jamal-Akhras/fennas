import type { ComponentType } from 'preact';
import { useEffect, useState } from 'preact/hooks';
import { showToast } from '../ui/Toast';
import type { EditsProps } from './Edits';

export function LazyEdits(props: EditsProps) {
  const [Loaded, setLoaded] = useState<ComponentType<EditsProps> | null>(null);

  useEffect(() => {
    let stopped = false;
    import('./Edits')
      .then((module) => {
        if (!stopped) {
          setLoaded(() => module.default);
        }
      })
      .catch(() => {
        if (!stopped) {
          showToast("Couldn't load the editor", 'error');
          props.onClose();
        }
      });
    return () => {
      stopped = true;
    };
  }, []);

  return Loaded ? <Loaded {...props} /> : null;
}
