import Dexie, { type Table } from 'dexie';
import type {
  ClinicalTemplate,
  Evolution,
  PendingAudioJob,
} from '../types/clinical';
import {
  cloneDefaultTemplates,
  DEFAULT_TEMPLATES_VERSION,
} from '../data/defaultTemplates';

const TEMPLATES_VERSION_KEY = 'pinvoice_default_templates_version';

export interface PendingDeleteEntry {
  id: string;
  kind: 'evolution' | 'template';
  deletedAt: string;
}

export class PinVoiceDatabase extends Dexie {
  templates!: Table<ClinicalTemplate, string>;
  evolutions!: Table<Evolution, string>;
  pendingAudioQueue!: Table<PendingAudioJob, string>;
  pendingDeletes!: Table<PendingDeleteEntry, string>;

  constructor() {
    super('PinVoiceDB');
    this.version(1).stores({
      templates: 'id, name, isDefault, updatedAt',
      evolutions: 'id, createdAt, expiresAt, templateId, syncedToCloud',
      pendingAudioQueue: 'id, status, createdAt',
    });
    this.version(2).stores({
      templates: 'id, name, isDefault, updatedAt',
      evolutions: 'id, createdAt, expiresAt, templateId, syncedToCloud',
      pendingAudioQueue: 'id, status, createdAt',
      pendingDeletes: 'id, kind, deletedAt',
    });
  }
}

export const db = new PinVoiceDatabase();

export async function markEvolutionSyncedIfUnchanged(
  id: string,
  sentUpdatedAt: string,
): Promise<boolean> {
  return db.transaction('rw', db.evolutions, async () => {
    const current = await db.evolutions.get(id);
    if (!current || current.updatedAt !== sentUpdatedAt) {
      return false;
    }
    await db.evolutions.update(id, { syncedToCloud: true });
    return true;
  });
}

export async function queuePendingDelete(
  kind: 'evolution' | 'template',
  id: string,
): Promise<void> {
  await db.pendingDeletes.put({
    id,
    kind,
    deletedAt: new Date().toISOString(),
  });
}

export async function clearPendingDelete(id: string): Promise<void> {
  await db.pendingDeletes.delete(id);
}

export async function ensureDefaultTemplates(): Promise<ClinicalTemplate[]> {
  const existing = await db.templates.toArray();
  const storedVer =
    typeof localStorage !== 'undefined'
      ? Number(localStorage.getItem(TEMPLATES_VERSION_KEY) || '0')
      : DEFAULT_TEMPLATES_VERSION;

  if (existing.length === 0 || storedVer < DEFAULT_TEMPLATES_VERSION) {
    const existingById = new Map(existing.map((tpl) => [tpl.id, tpl]));
    const defaults = cloneDefaultTemplates();
    const toPut = defaults.filter((def) => {
      const current = existingById.get(def.id);
      if (!current) return true;
      // Preserva customizações locais feitas após a versão padrão anterior
      return !current.updatedAt || current.updatedAt <= def.updatedAt;
    });
    if (toPut.length > 0) {
      await db.templates.bulkPut(toPut);
    }
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(TEMPLATES_VERSION_KEY, String(DEFAULT_TEMPLATES_VERSION));
    }
    return db.templates.toArray();
  }
  return existing;
}

export async function purgeExpiredLocalEvolutions(): Promise<number> {
  const nowIso = new Date().toISOString();
  const expired = await db.evolutions
    .where('expiresAt')
    .belowOrEqual(nowIso)
    .toArray();

  if (expired.length === 0) return 0;
  await db.evolutions.bulkDelete(expired.map((e) => e.id));
  return expired.length;
}
