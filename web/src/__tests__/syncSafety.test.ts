import 'fake-indexeddb/auto';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { cloneDefaultTemplates } from '../data/defaultTemplates';
import {
  clearPendingDelete,
  db,
  ensureDefaultTemplates,
  markEvolutionSyncedIfUnchanged,
  queuePendingDelete,
} from '../lib/db';
import type { Evolution } from '../types/clinical';

function makeEvolution(overrides: Partial<Evolution> = {}): Evolution {
  const now = new Date().toISOString();
  return {
    id: 'ev-sync-1',
    templateId: 'ps',
    templateName: 'PS',
    selectionMode: 'auto',
    patientLabel: 'Paciente Teste',
    blocksContent: { qp: 'Cefaleia' },
    renderedText: 'QP:\nCefaleia',
    copilot: { pendencies: [], alerts: [], medications: [], exams: [] },
    sourceDevice: 'web',
    audioPurgedAt: now,
    expiresAt: new Date(Date.now() + 24 * 3600 * 1000).toISOString(),
    createdAt: now,
    updatedAt: '2026-12-29T20:00:00.000Z',
    syncedToCloud: false,
    ...overrides,
  };
}

describe('syncSafety — tombstones, corrida de edição e migração não-destrutiva', () => {
  const originalLocalStorage = globalThis.localStorage;
  let store: Record<string, string> = {};

  beforeEach(async () => {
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
    await db.evolutions.clear();
    await db.templates.clear();
    await db.pendingDeletes.clear();
  });

  afterEach(() => {
    Object.defineProperty(globalThis, 'localStorage', {
      configurable: true,
      value: originalLocalStorage,
    });
  });

  it('NÃO marca evolução como sincronizada se houve nova edição enquanto o upload estava em voo', async () => {
    await db.evolutions.put(makeEvolution({ updatedAt: '2026-12-29T20:00:05.000Z' }));
    const updated = await markEvolutionSyncedIfUnchanged(
      'ev-sync-1',
      '2026-12-29T20:00:00.000Z',
    );
    expect(updated).toBe(false);
    const saved = await db.evolutions.get('ev-sync-1');
    expect(saved?.syncedToCloud).toBe(false);
  });

  it('marca evolução como sincronizada quando updatedAt corresponde ao enviado', async () => {
    await db.evolutions.put(makeEvolution({ updatedAt: '2026-12-29T20:00:00.000Z' }));
    const updated = await markEvolutionSyncedIfUnchanged(
      'ev-sync-1',
      '2026-12-29T20:00:00.000Z',
    );
    expect(updated).toBe(true);
    const saved = await db.evolutions.get('ev-sync-1');
    expect(saved?.syncedToCloud).toBe(true);
  });

  it('persiste e limpa tombstones em pendingDeletes', async () => {
    await queuePendingDelete('evolution', 'ev-del-1');
    await queuePendingDelete('template', 'tpl-del-1');
    expect(await db.pendingDeletes.count()).toBe(2);

    await clearPendingDelete('ev-del-1');
    expect(await db.pendingDeletes.get('ev-del-1')).toBeUndefined();
    expect((await db.pendingDeletes.get('tpl-del-1'))?.kind).toBe('template');
  });

  it('preserva template customizado pelo usuário ao migrar DEFAULT_TEMPLATES_VERSION', async () => {
    const customPs = cloneDefaultTemplates().find((t) => t.id === 'ps')!;
    customPs.name = 'PS Meu Plantão';
    customPs.updatedAt = '2099-01-01T00:00:00.000Z';
    await db.templates.put(customPs);
    store['pinvoice_default_templates_version'] = '3';

    const result = await ensureDefaultTemplates();
    const ps = result.find((t) => t.id === 'ps');
    expect(ps?.name).toBe('PS Meu Plantão');
  });
});
