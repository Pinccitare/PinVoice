import { describe, expect, it } from 'vitest';
import type { SupabaseClient } from '@supabase/supabase-js';
import {
  isAuthRequiredError,
  PERSONAL_USER_ID,
  resolveSyncUserId,
} from '../lib/supabaseSync';

describe('supabaseSync — Auth helpers (Option 2)', () => {
  it('usa session.user.id quando há usuário autenticado', async () => {
    const fakeClient = {
      auth: {
        getSession: async () => ({
          data: { session: { user: { id: 'user-uuid-123' } } },
        }),
      },
    } as unknown as SupabaseClient;

    await expect(resolveSyncUserId(fakeClient)).resolves.toBe('user-uuid-123');
  });

  it('mantém fallback para PERSONAL_USER_ID durante transição sem sessão', async () => {
    const fakeClient = {
      auth: {
        getSession: async () => ({
          data: { session: null },
        }),
      },
    } as unknown as SupabaseClient;

    await expect(resolveSyncUserId(fakeClient)).resolves.toBe(PERSONAL_USER_ID);
  });

  it('identifica erros de autenticação / RLS corretamente', () => {
    expect(isAuthRequiredError(new Error('new row violates row-level security policy'))).toBe(true);
    expect(isAuthRequiredError(new Error('JWT expired'))).toBe(true);
    expect(isAuthRequiredError(new Error('HTTP 401 Unauthorized'))).toBe(true);
    expect(isAuthRequiredError(new Error('Failed to fetch'))).toBe(false);
  });
});
