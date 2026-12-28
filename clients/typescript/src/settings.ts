import { headers } from './index.js';

export interface FennasOptions {
  baseURL?: string;
  apiKey?: string;
  defaultHeaders?: Record<string, string>;
  dataClass?: string;
  user?: string;
}

export type Options<T> = Omit<T, keyof FennasOptions> & FennasOptions;

export function settings<T extends FennasOptions>(options: T, path: string) {
  const { baseURL, apiKey, defaultHeaders, dataClass, user, ...rest } = options;
  const key = apiKey || process.env.FENNAS_API_KEY;
  if (!key) {
    throw new Error('Set FENNAS_API_KEY or pass an API key');
  }
  const address = baseURL || process.env.FENNAS_BASE_URL || 'http://localhost:8080';
  let end = address.length;
  while (end > 0 && address[end - 1] === '/') {
    end--;
  }
  return {
    ...rest,
    baseURL: address.slice(0, end) + path,
    apiKey: key,
    defaultHeaders: { ...headers({ dataClass, user }), ...defaultHeaders },
  };
}
