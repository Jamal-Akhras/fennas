import { signal } from '@preact/signals';

const key = 'fennas.token';

function stored(): string | null {
  try {
    return sessionStorage.getItem(key);
  } catch {
    return null;
  }
}

export const token = signal<string | null>(stored());
let generation = 0;

export function sessionGeneration(): number {
  return generation;
}

export function signIn(value: string) {
  generation++;
  token.value = value;
  try {
    sessionStorage.setItem(key, value);
  } catch {
    return;
  }
}

export function signOut() {
  generation++;
  token.value = null;
  try {
    sessionStorage.removeItem(key);
  } catch {
    return;
  }
}
