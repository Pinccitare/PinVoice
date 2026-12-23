import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import {
  DEFAULT_SUPABASE_ANON_KEY,
  DEFAULT_SUPABASE_URL,
  loadInitialSettings,
} from '../hooks/useSettings';

describe('useSettings — fallback padrão do Supabase na Web/Netlify', () => {
  const originalLocalStorage = globalThis.localStorage;
  let store: Record<string, string> = {};

  beforeEach(() => {
    store = {};
    Object.defineProperty(globalThis, 'localStorage', {
      configurable: true,
      value: {
        getItem: (key: string) => (key in store ? store[key] : null),
        setItem: (key: string, value: string) => {
          store[key] = value;
        },
        removeItem: (key: string) => {
          delete store[key];
        },
        clear: () => {
          store = {};
        },
      },
    });
  });

  afterEach(() => {
    Object.defineProperty(globalThis, 'localStorage', {
      configurable: true,
      value: originalLocalStorage,
    });
  });

  it('preenche URL e Key padrão do Supabase quando não há env vars nem localStorage', () => {
    const settings = loadInitialSettings();
    expect(settings.supabaseUrl).toBe(DEFAULT_SUPABASE_URL);
    expect(settings.supabaseAnonKey).toBe(DEFAULT_SUPABASE_ANON_KEY);
  });

  it('recupera URL e Key padrão quando localStorage antigo salvou strings vazias', () => {
    store['pinvoice_settings_v1'] = JSON.stringify({
      supabaseUrl: '   ',
      supabaseAnonKey: '',
      geminiApiKey: 'key-123',
    });

    const settings = loadInitialSettings();
    expect(settings.geminiApiKey).toBe('key-123');
    expect(settings.supabaseUrl).toBe(DEFAULT_SUPABASE_URL);
    expect(settings.supabaseAnonKey).toBe(DEFAULT_SUPABASE_ANON_KEY);
  });

  it('preserva URL e Key customizadas salvas pelo usuário no localStorage', () => {
    store['pinvoice_settings_v1'] = JSON.stringify({
      supabaseUrl: 'https://custom.supabase.co',
      supabaseAnonKey: 'custom-key',
    });

    const settings = loadInitialSettings();
    expect(settings.supabaseUrl).toBe('https://custom.supabase.co');
    expect(settings.supabaseAnonKey).toBe('custom-key');
  });
});
