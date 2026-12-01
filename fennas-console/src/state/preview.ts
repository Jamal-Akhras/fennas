import { signal } from '@preact/signals';
import { useLayoutEffect } from 'preact/hooks';

export const fennasOn = signal(true);

export function usePreview() {
  useLayoutEffect(
    () => () => {
      fennasOn.value = true;
    },
    [],
  );
  return fennasOn.value;
}
