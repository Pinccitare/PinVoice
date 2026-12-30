import { useCallback, useEffect, useRef, useState } from 'react';
import type {
  ClinicalTemplate,
  Evolution,
  PendingAudioJob,
  PinVoiceSettings,
} from '../types/clinical';
import {
  clearPendingDelete,
  db,
  ensureDefaultTemplates,
  markEvolutionSyncedIfUnchanged,
  purgeExpiredLocalEvolutions,
  queuePendingDelete,
} from '../lib/db';
import {
  blobToBase64,
  EphemeralAudioRecorder,
  isRecordingSilentOrEmpty,
  isRecordingTooShort,
  type RecordedAudio,
} from '../lib/audioRecorder';
import {
  complementEvolutionWithAudio,
  processClinicalAudioWithGemini,
  reformatEvolutionToTemplate,
} from '../lib/geminiClient';
import {
  buildEvolutionFromGemini,
  enqueueOfflineAudio,
  processQueuedJob,
  purgeAllQueuedAudios,
  purgeResidualAudios,
} from '../lib/offlineQueue';
import { filterNonEmptyBlocks, renderEvolutionBlocks } from '../lib/renderer';
import {
  clearAllCloudEvolutions,
  deleteEvolutionFromCloud,
  deleteTemplateFromCloud,
  fetchCloudEvolutions,
  fetchCloudTemplates,
  getSupabaseClient,
  isAuthRequiredError,
  sendPasswordRecoveryCloud,
  signInWithPasswordCloud,
  signOutCloud,
  subscribePinVoiceRealtime,
  updatePasswordCloud,
  upsertEvolutionToCloud,
  upsertTemplateToCloud,
} from '../lib/supabaseSync';

export type RecordingState = 'idle' | 'recording' | 'processing';

export interface ToastNotice {
  id: string;
  type: 'success' | 'warning' | 'error' | 'info';
  message: string;
}

export function usePinVoice(settings: PinVoiceSettings) {
  const [templates, setTemplates] = useState<ClinicalTemplate[]>([]);
  const [evolutions, setEvolutions] = useState<Evolution[]>([]);
  const [activeEvolutionId, setActiveEvolutionId] = useState<string | null>(null);
  const [lockedTemplateId, setLockedTemplateId] = useState<string | null>(null);
  const [pendingQueue, setPendingQueue] = useState<PendingAudioJob[]>([]);
  const [recordingState, setRecordingState] = useState<RecordingState>('idle');
  const [recordingSeconds, setRecordingSeconds] = useState(0);
  const [complementTargetId, setComplementTargetId] = useState<string | null>(null);
  const [isOnline, setIsOnline] = useState(() =>
    typeof navigator !== 'undefined' ? navigator.onLine : true,
  );
  const [isReformatting, setIsReformatting] = useState(false);
  const [isCloudConnected, setIsCloudConnected] = useState(false);
  const [authUserId, setAuthUserId] = useState<string | null>(null);
  const [authUserEmail, setAuthUserEmail] = useState<string | null>(null);
  const [authBusy, setAuthBusy] = useState(false);
  const [authError, setAuthError] = useState<string | null>(null);
  const [needsPasswordReset, setNeedsPasswordReset] = useState(false);
  const [streamingText, setStreamingText] = useState<string | null>(null);
  const [toast, setToast] = useState<ToastNotice | null>(null);

  const recorderRef = useRef<EphemeralAudioRecorder | null>(null);
  const timerRef = useRef<number | null>(null);
  const toastTimerRef = useRef<number | null>(null);
  const processingQueueRef = useRef(false);
  const isPullingRef = useRef(false);

  const dismissToast = useCallback(() => {
    if (toastTimerRef.current !== null) {
      window.clearTimeout(toastTimerRef.current);
      toastTimerRef.current = null;
    }
    setToast(null);
  }, []);

  const showToast = useCallback(
    (type: ToastNotice['type'], message: string) => {
      if (toastTimerRef.current !== null) {
        window.clearTimeout(toastTimerRef.current);
      }
      const id = crypto.randomUUID();
      setToast({ id, type, message });
      toastTimerRef.current = window.setTimeout(() => {
        setToast((curr) => (curr?.id === id ? null : curr));
        toastTimerRef.current = null;
      }, 3600);
    },
    [],
  );

  const refreshLocalState = useCallback(async () => {
    await Promise.all([
      purgeExpiredLocalEvolutions(),
      purgeResidualAudios(settings.ttlHours || 24),
    ]).catch(() => {});
    const [tpls, evs, jobs] = await Promise.all([
      ensureDefaultTemplates(),
      db.evolutions.orderBy('createdAt').reverse().toArray(),
      db.pendingAudioQueue.orderBy('createdAt').toArray(),
    ]);
    setTemplates(tpls);
    setEvolutions(evs);
    setPendingQueue(jobs);
    setActiveEvolutionId((curr) => {
      if (curr && evs.some((e) => e.id === curr)) return curr;
      return evs[0]?.id ?? null;
    });
  }, [settings.ttlHours]);

  useEffect(() => {
    void refreshLocalState();
    const purgeTimerId = window.setInterval(() => {
      void refreshLocalState();
    }, 15 * 60 * 1000);
    const handleOnline = () => setIsOnline(true);
    const handleOffline = () => setIsOnline(false);
    window.addEventListener('online', handleOnline);
    window.addEventListener('offline', handleOffline);
    return () => {
      window.clearInterval(purgeTimerId);
      window.removeEventListener('online', handleOnline);
      window.removeEventListener('offline', handleOffline);
      if (toastTimerRef.current !== null) {
        window.clearTimeout(toastTimerRef.current);
        toastTimerRef.current = null;
      }
      if (timerRef.current !== null) {
        window.clearInterval(timerRef.current);
        timerRef.current = null;
      }
      recorderRef.current?.purgeMemoryBuffers();
    };
  }, [refreshLocalState]);

  // Supabase Auth: acompanha sessão JWT (auto-refresh) e link de recuperação de senha
  useEffect(() => {
    const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
    if (!client) {
      setAuthUserId(null);
      setAuthUserEmail(null);
      return;
    }

    let cancelled = false;
    void client.auth.getSession().then(({ data }) => {
      if (cancelled) return;
      setAuthUserId(data.session?.user?.id ?? null);
      setAuthUserEmail(data.session?.user?.email ?? null);
    });

    const { data: sub } = client.auth.onAuthStateChange((event, session) => {
      if (cancelled) return;
      setAuthUserId(session?.user?.id ?? null);
      setAuthUserEmail(session?.user?.email ?? null);
      if (event === 'PASSWORD_RECOVERY') {
        setNeedsPasswordReset(true);
      }
      if (event === 'SIGNED_OUT') {
        setIsCloudConnected(false);
      }
    });

    return () => {
      cancelled = true;
      sub.subscription.unsubscribe();
    };
  }, [settings.supabaseUrl, settings.supabaseAnonKey]);

  // Supabase Cloud Sync (usa JWT quando logado; fallback p/ modo pessoal durante transição)
  useEffect(() => {
    const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
    if (!client) {
      setIsCloudConnected(false);
      return;
    }

    let cancelled = false;

    const drainPendingDeletesAndPushDirty = async () => {
      const pendingDeletes = await db.pendingDeletes.toArray();
      const stillDeletedIds = new Set<string>();
      for (const del of pendingDeletes) {
        try {
          if (del.kind === 'evolution') {
            await deleteEvolutionFromCloud(client, del.id);
          } else {
            await deleteTemplateFromCloud(client, del.id);
          }
          await clearPendingDelete(del.id);
        } catch {
          stillDeletedIds.add(del.id);
        }
      }

      const localEvolutions = await db.evolutions.toArray();
      const dirtyLocals = localEvolutions.filter(
        (e) => !e.syncedToCloud && !stillDeletedIds.has(e.id),
      );

      // Envia primeiro qualquer edição/criação local ainda não sincronizada
      const stillDirtyIds = new Set<string>();
      for (const dirty of dirtyLocals) {
        try {
          await upsertEvolutionToCloud(client, dirty);
          await markEvolutionSyncedIfUnchanged(dirty.id, dirty.updatedAt);
        } catch {
          stillDirtyIds.add(dirty.id);
        }
      }

      return { stillDeletedIds, stillDirtyIds };
    };

    const mergeCloudEvolutionsSafely = async (
      cloudEvolutions: Evolution[],
      stillDeletedIds: Set<string>,
      stillDirtyIds: Set<string>,
    ) => {
      const localEvolutions = await db.evolutions.toArray();
      const localById = new Map(localEvolutions.map((e) => [e.id, e]));
      const nowIso = new Date().toISOString();

      const toPut = cloudEvolutions.filter((ev) => {
        if (stillDeletedIds.has(ev.id) || stillDirtyIds.has(ev.id)) return false;
        if (ev.expiresAt && ev.expiresAt <= nowIso) return false;
        const local = localById.get(ev.id);
        if (local && !local.syncedToCloud) return false;
        if (local && local.updatedAt > ev.updatedAt) return false;
        return true;
      });
      if (toPut.length > 0) {
        await db.evolutions.bulkPut(toPut);
      }

      // Reconcilia exclusões feitas em outro aparelho quando a janela retornada é completa (< 150)
      if (cloudEvolutions.length < 150) {
        const cloudIds = new Set(cloudEvolutions.map((ev) => ev.id));
        const toDeleteIds = localEvolutions
          .filter(
            (local) =>
              local.syncedToCloud &&
              !stillDirtyIds.has(local.id) &&
              !cloudIds.has(local.id),
          )
          .map((local) => local.id);
        if (toDeleteIds.length > 0) {
          await db.evolutions.bulkDelete(toDeleteIds);
        }
      }
    };

    const pullFromCloud = async (showError = false) => {
      if (isPullingRef.current) return;
      isPullingRef.current = true;
      try {
        // Sempre envia exclusões e edições locais ANTES de baixar da nuvem
        const { stillDeletedIds, stillDirtyIds } = await drainPendingDeletesAndPushDirty();
        const [cloudTemplates, cloudEvolutions] = await Promise.all([
          fetchCloudTemplates(client),
          fetchCloudEvolutions(client),
        ]);
        if (cancelled) return;
        setIsCloudConnected(true);
        const safeTemplates = cloudTemplates.filter((t) => !stillDeletedIds.has(t.id));
        if (safeTemplates.length > 0) await db.templates.bulkPut(safeTemplates);
        await mergeCloudEvolutionsSafely(cloudEvolutions, stillDeletedIds, stillDirtyIds);
        await refreshLocalState();
      } catch (err) {
        if (cancelled) return;
        setIsCloudConnected(false);
        if (showError) {
          const msg = isAuthRequiredError(err)
            ? 'Entre com sua conta Supabase (botão Entrar) para sincronizar.'
            : `Supabase: ${err instanceof Error ? err.message : 'erro ao sincronizar'}`;
          showToast('warning', msg);
        }
      } finally {
        isPullingRef.current = false;
      }
    };

    pullFromCloud(true);

    const channel = subscribePinVoiceRealtime(client, {
      onEvolutionUpsert: async (ev) => {
        if (ev.expiresAt && ev.expiresAt <= new Date().toISOString()) {
          return;
        }
        const pendingDel = await db.pendingDeletes.get(ev.id);
        if (pendingDel) return;
        const local = await db.evolutions.get(ev.id);
        if (local && !local.syncedToCloud) {
          return;
        }
        if (local && local.updatedAt > ev.updatedAt) {
          return;
        }
        await db.evolutions.put(ev);
        await refreshLocalState();
      },
      onEvolutionDelete: async (id) => {
        const local = await db.evolutions.get(id);
        if (local && !local.syncedToCloud) {
          return;
        }
        await db.evolutions.delete(id);
        await refreshLocalState();
      },
      onTemplateUpsert: async (tpl) => {
        const pendingDel = await db.pendingDeletes.get(tpl.id);
        if (pendingDel) return;
        await db.templates.put(tpl);
        await refreshLocalState();
      },
      onTemplateDelete: async (id) => {
        await db.templates.delete(id);
        await refreshLocalState();
      },
    });

    const pollId = window.setInterval(() => {
      if (document.visibilityState === 'visible' && navigator.onLine) {
        pullFromCloud(false);
      }
    }, 10000);

    const onFocusSync = () => {
      if (document.visibilityState === 'visible' && navigator.onLine) {
        pullFromCloud(false);
      }
    };
    const onOnlineSync = () => {
      pullFromCloud(false);
    };
    document.addEventListener('visibilitychange', onFocusSync);
    window.addEventListener('online', onOnlineSync);

    return () => {
      cancelled = true;
      window.clearInterval(pollId);
      document.removeEventListener('visibilitychange', onFocusSync);
      window.removeEventListener('online', onOnlineSync);
      client.removeChannel(channel);
    };
  }, [
    settings.supabaseUrl,
    settings.supabaseAnonKey,
    authUserId,
    refreshLocalState,
    showToast,
  ]);

  const syncNowFromCloud = useCallback(async () => {
    const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
    if (!client) {
      showToast('warning', 'Configure URL e Key do Supabase nas Configurações.');
      return;
    }
    if (isPullingRef.current) return;
    isPullingRef.current = true;
    try {
      // Drena exclusões e edições locais pendentes antes de buscar da nuvem
      const pendingDeletes = await db.pendingDeletes.toArray();
      const stillDeletedIds = new Set<string>();
      for (const del of pendingDeletes) {
        try {
          if (del.kind === 'evolution') {
            await deleteEvolutionFromCloud(client, del.id);
          } else {
            await deleteTemplateFromCloud(client, del.id);
          }
          await clearPendingDelete(del.id);
        } catch {
          stillDeletedIds.add(del.id);
        }
      }

      const localBefore = await db.evolutions.toArray();
      const stillDirtyIds = new Set<string>();
      for (const dirty of localBefore.filter(
        (e) => !e.syncedToCloud && !stillDeletedIds.has(e.id),
      )) {
        try {
          await upsertEvolutionToCloud(client, dirty);
          await markEvolutionSyncedIfUnchanged(dirty.id, dirty.updatedAt);
        } catch {
          stillDirtyIds.add(dirty.id);
        }
      }

      const [cloudTemplates, cloudEvolutions] = await Promise.all([
        fetchCloudTemplates(client),
        fetchCloudEvolutions(client),
      ]);
      setIsCloudConnected(true);
      const safeTemplates = cloudTemplates.filter((t) => !stillDeletedIds.has(t.id));
      if (safeTemplates.length > 0) await db.templates.bulkPut(safeTemplates);

      const localAfter = await db.evolutions.toArray();
      const localById = new Map(localAfter.map((e) => [e.id, e]));
      const nowIso = new Date().toISOString();
      const toPut = cloudEvolutions.filter((ev) => {
        if (stillDeletedIds.has(ev.id) || stillDirtyIds.has(ev.id)) return false;
        if (ev.expiresAt && ev.expiresAt <= nowIso) return false;
        const local = localById.get(ev.id);
        if (local && !local.syncedToCloud) return false;
        if (local && local.updatedAt > ev.updatedAt) return false;
        return true;
      });
      if (toPut.length > 0) await db.evolutions.bulkPut(toPut);

      await refreshLocalState();
      showToast('success', `Sincronizado (${cloudEvolutions.length} evoluções na nuvem).`);
    } catch (err) {
      setIsCloudConnected(false);
      const msg = isAuthRequiredError(err)
        ? 'Faça login (botão Entrar) para sincronizar com a nuvem.'
        : `Erro ao sincronizar: ${err instanceof Error ? err.message : 'verifique sua conexão'}`;
      showToast('error', msg);
    } finally {
      isPullingRef.current = false;
    }
  }, [settings.supabaseUrl, settings.supabaseAnonKey, refreshLocalState, showToast]);

  const syncEvolutionIfConnected = useCallback(
    async (ev: Evolution) => {
      const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
      if (!client) return;
      try {
        await upsertEvolutionToCloud(client, ev);
        await markEvolutionSyncedIfUnchanged(ev.id, ev.updatedAt);
        setIsCloudConnected(true);
        await refreshLocalState();
      } catch {
        setIsCloudConnected(false);
        // Mantém salvo localmente para retry no próximo pullFromCloud
      }
    },
    [settings.supabaseUrl, settings.supabaseAnonKey, refreshLocalState],
  );

  const flushOfflineQueue = useCallback(async () => {
    if (processingQueueRef.current || !isOnline || !settings.geminiApiKey.trim()) {
      return;
    }
    const jobs = await db.pendingAudioQueue.orderBy('createdAt').toArray();
    if (jobs.length === 0) return;

    processingQueueRef.current = true;
    try {
      const currentTemplates = await ensureDefaultTemplates();
      for (const job of jobs) {
        try {
          const ev = await processQueuedJob(job.id, currentTemplates, settings);
          setActiveEvolutionId(ev.id);
          await refreshLocalState();
          void syncEvolutionIfConnected(ev);
          showToast('success', 'Áudio offline processado e sincronizado.');
        } catch (err) {
          await refreshLocalState();
          showToast(
            'warning',
            err instanceof Error
              ? `Fila offline mantida: ${err.message}`
              : 'Falha ao enviar áudio da fila offline.',
          );
          break;
        }
      }
    } finally {
      processingQueueRef.current = false;
    }
  }, [isOnline, settings, refreshLocalState, syncEvolutionIfConnected, showToast]);

  useEffect(() => {
    if (isOnline && pendingQueue.length > 0 && settings.geminiApiKey.trim()) {
      flushOfflineQueue();
    }
  }, [isOnline, pendingQueue.length, settings.geminiApiKey, flushOfflineQueue]);

  const startRecording = useCallback(async () => {
    if (recordingState !== 'idle') return;
    try {
      if (!recorderRef.current) {
        recorderRef.current = new EphemeralAudioRecorder();
      }
      await recorderRef.current.start();
      setComplementTargetId(null);
      setRecordingSeconds(0);
      setRecordingState('recording');
      timerRef.current = window.setInterval(() => {
        setRecordingSeconds((s) => s + 1);
      }, 1000);
    } catch (err) {
      showToast(
        'error',
        err instanceof Error
          ? `Microfone indisponível: ${err.message}`
          : 'Não foi possível acessar o microfone.',
      );
    }
  }, [recordingState, showToast]);

  const startComplementRecording = useCallback(
    async (evolutionId: string) => {
      if (recordingState !== 'idle') return;
      try {
        if (!recorderRef.current) {
          recorderRef.current = new EphemeralAudioRecorder();
        }
        await recorderRef.current.start();
        setComplementTargetId(evolutionId);
        setRecordingSeconds(0);
        setRecordingState('recording');
        timerRef.current = window.setInterval(() => {
          setRecordingSeconds((s) => s + 1);
        }, 1000);
      } catch (err) {
        setComplementTargetId(null);
        showToast(
          'error',
          err instanceof Error
            ? `Microfone indisponível: ${err.message}`
            : 'Não foi possível acessar o microfone.',
        );
      }
    },
    [recordingState, showToast],
  );

  const cancelRecording = useCallback(() => {
    if (timerRef.current) {
      window.clearInterval(timerRef.current);
      timerRef.current = null;
    }
    recorderRef.current?.cancel();
    setComplementTargetId(null);
    setRecordingSeconds(0);
    setRecordingState('idle');
    showToast('info', 'Gravação cancelada.');
  }, [showToast]);

  const stopAndProcessRecording = useCallback(async () => {
    if (recordingState !== 'recording' || !recorderRef.current) return;

    if (timerRef.current) {
      window.clearInterval(timerRef.current);
      timerRef.current = null;
    }

    const activeComplementId = complementTargetId;
    setRecordingState('processing');
    let audioRef: RecordedAudio | null = null;

    try {
      audioRef = await recorderRef.current.stop();
      if (isRecordingTooShort(audioRef.durationMs)) {
        audioRef = null;
        showToast(
          'warning',
          'Áudio menor que 3,5s descartado automaticamente.',
        );
        return;
      }
      if (isRecordingSilentOrEmpty(audioRef)) {
        audioRef = null;
        showToast(
          'warning',
          'Áudio vazio ou microfone mudo descartado automaticamente.',
        );
        return;
      }
      const currentTemplates = await ensureDefaultTemplates();

      if (activeComplementId) {
        if (!navigator.onLine || !settings.geminiApiKey.trim()) {
          audioRef = null;
          showToast(
            'warning',
            !settings.geminiApiKey.trim()
              ? 'Configure sua Gemini API Key para complementar por voz.'
              : 'Sem conexão para complementar por voz agora.',
          );
          return;
        }

        const targetEv = await db.evolutions.get(activeComplementId);
        if (!targetEv) {
          audioRef = null;
          showToast('error', 'Evolução original não encontrada.');
          return;
        }

        const tpl =
          currentTemplates.find((t) => t.id === targetEv.templateId) ??
          currentTemplates[0];
        const audioBase64 = await blobToBase64(audioRef.blob);
        const complemented = await complementEvolutionWithAudio({
          apiKey: settings.geminiApiKey,
          model: settings.geminiModel,
          audioBase64,
          mimeType: audioRef.mimeType,
          existingText: targetEv.renderedText,
          template: tpl,
        });
        audioRef = null;

        const renderedText = renderEvolutionBlocks(tpl, complemented.blocksContent);
        if (!renderedText.trim()) {
          showToast('warning', 'Nenhum dado clínico pertinente encontrado no complemento.');
          return;
        }
        const nowIso = new Date().toISOString();
        const updated: Evolution = {
          ...targetEv,
          patientLabel: complemented.patientLabel || targetEv.patientLabel,
          blocksContent: complemented.blocksContent,
          renderedText,
          audioPurgedAt: nowIso,
          updatedAt: nowIso,
          syncedToCloud: false,
        };
        await db.evolutions.put(updated);
        await refreshLocalState();
        // Sync assíncrono em background (texto aparece imediatamente na tela)
        void syncEvolutionIfConnected(updated);
        showToast('success', 'Evolução complementada por voz.');
        return;
      }

      if (!navigator.onLine || !settings.geminiApiKey.trim()) {
        await enqueueOfflineAudio({
          audioBlob: audioRef.blob,
          mimeType: audioRef.mimeType,
          durationSec: audioRef.durationSec,
          lockedTemplateId,
        });
        audioRef = null;
        await refreshLocalState();
        showToast(
          'warning',
          !settings.geminiApiKey.trim()
            ? 'Áudio salvo na fila. Configure sua Gemini API Key para processar.'
            : 'Sem conexão. Áudio retido na fila offline.',
        );
        return;
      }

      const audioBase64 = await blobToBase64(audioRef.blob);
      setStreamingText('');
      const result = await processClinicalAudioWithGemini({
        apiKey: settings.geminiApiKey,
        model: settings.geminiModel,
        audioBase64,
        mimeType: audioRef.mimeType,
        templates: currentTemplates,
        lockedTemplateId,
        onPartialText: (preview) => setStreamingText(preview),
      });

      audioRef = null;
      setStreamingText(null);

      const evolution = buildEvolutionFromGemini(
        result,
        currentTemplates,
        settings.ttlHours || 24,
      );
      if (!evolution.renderedText.trim()) {
        showToast('warning', 'Nenhum conteúdo clínico pertinente encontrado no áudio • áudio destruído.');
        return;
      }
      await db.evolutions.put(evolution);
      setActiveEvolutionId(evolution.id);
      await refreshLocalState();
      // Sync assíncrono em background (mostra o texto pronto imediatamente sem esperar o Supabase)
      void syncEvolutionIfConnected(evolution);
      showToast('success', 'Evolução pronta • áudio destruído.');
    } catch (err) {
      if (audioRef && !activeComplementId) {
        await enqueueOfflineAudio({
          audioBlob: audioRef.blob,
          mimeType: audioRef.mimeType,
          durationSec: audioRef.durationSec,
          lockedTemplateId,
        });
        audioRef = null;
        await refreshLocalState();
      }
      showToast(
        'error',
        err instanceof Error
          ? activeComplementId
            ? `Erro ao complementar: ${err.message}`
            : `Salvo na fila offline: ${err.message}`
          : 'Erro ao processar áudio.',
      );
    } finally {
      setStreamingText(null);
      setComplementTargetId(null);
      setRecordingSeconds(0);
      setRecordingState('idle');
    }
  }, [
    recordingState,
    complementTargetId,
    settings,
    lockedTemplateId,
    refreshLocalState,
    syncEvolutionIfConnected,
    showToast,
  ]);

  const updateEvolutionBlock = useCallback(
    async (evolutionId: string, blockId: string, content: string) => {
      const ev = await db.evolutions.get(evolutionId);
      if (!ev) return;
      const tpl = templates.find((t) => t.id === ev.templateId) ?? templates[0];
      const nextBlocks = filterNonEmptyBlocks({
        ...ev.blocksContent,
        [blockId]: content,
      });
      const renderedText = tpl
        ? renderEvolutionBlocks(tpl, nextBlocks)
        : Object.values(nextBlocks).join('\n\n');

      const updated: Evolution = {
        ...ev,
        blocksContent: nextBlocks,
        renderedText,
        updatedAt: new Date().toISOString(),
        syncedToCloud: false,
      };
      await db.evolutions.put(updated);
      await refreshLocalState();
      void syncEvolutionIfConnected(updated);
    },
    [templates, refreshLocalState, syncEvolutionIfConnected],
  );

  const updateEvolutionRawText = useCallback(
    async (evolutionId: string, renderedText: string) => {
      const ev = await db.evolutions.get(evolutionId);
      if (!ev) return;
      const updated: Evolution = {
        ...ev,
        renderedText,
        updatedAt: new Date().toISOString(),
        syncedToCloud: false,
      };
      await db.evolutions.put(updated);
      await refreshLocalState();
      void syncEvolutionIfConnected(updated);
    },
    [refreshLocalState, syncEvolutionIfConnected],
  );

  const switchEvolutionTemplate = useCallback(
    async (evolutionId: string, targetTemplateId: string) => {
      const ev = await db.evolutions.get(evolutionId);
      const target = templates.find((t) => t.id === targetTemplateId);
      if (!ev || !target) return;

      setIsReformatting(true);
      try {
        const reformatted = await reformatEvolutionToTemplate({
          apiKey: settings.geminiApiKey,
          model: settings.geminiModel,
          currentText: ev.renderedText,
          targetTemplate: target,
        });

        const renderedText = renderEvolutionBlocks(target, reformatted.blocksContent);
        const updated: Evolution = {
          ...ev,
          templateId: target.id,
          templateName: target.name,
          selectionMode: 'manual',
          blocksContent: reformatted.blocksContent,
          renderedText,
          updatedAt: new Date().toISOString(),
          syncedToCloud: false,
        };
        await db.evolutions.put(updated);
        await refreshLocalState();
        void syncEvolutionIfConnected(updated);
        showToast('success', `Reformatado para ${target.name}.`);
      } catch (err) {
        showToast(
          'error',
          err instanceof Error ? err.message : 'Falha ao trocar template.',
        );
      } finally {
        setIsReformatting(false);
      }
    },
    [templates, settings, refreshLocalState, syncEvolutionIfConnected, showToast],
  );

  const deleteEvolution = useCallback(
    async (evolutionId: string) => {
      await queuePendingDelete('evolution', evolutionId);
      await db.evolutions.delete(evolutionId);
      const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
      if (client) {
        try {
          await deleteEvolutionFromCloud(client, evolutionId);
          await clearPendingDelete(evolutionId);
        } catch {
          // Mantém tombstone em pendingDeletes para retry no próximo pull
        }
      }
      await refreshLocalState();
    },
    [settings.supabaseUrl, settings.supabaseAnonKey, refreshLocalState],
  );

  const clearShiftHistoryLocal = useCallback(async () => {
    await db.evolutions.clear();
    await purgeAllQueuedAudios();
    setActiveEvolutionId(null);
    await refreshLocalState();
    showToast('success', 'Histórico local e fila offline limpos neste aparelho.');
  }, [refreshLocalState, showToast]);

  const clearShiftHistoryEverywhere = useCallback(async () => {
    const existingIds = (await db.evolutions.toArray()).map((e) => e.id);
    await db.evolutions.clear();
    await purgeAllQueuedAudios();
    const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
    let cloudError: string | null = null;
    if (client) {
      try {
        await clearAllCloudEvolutions(client);
        for (const id of existingIds) {
          await clearPendingDelete(id);
        }
      } catch (err) {
        cloudError = err instanceof Error ? err.message : 'erro desconhecido';
        for (const id of existingIds) {
          await queuePendingDelete('evolution', id);
        }
      }
    }
    setActiveEvolutionId(null);
    await refreshLocalState();
    if (client && cloudError) {
      showToast(
        'warning',
        `Histórico local limpo, mas falhou ao apagar na nuvem: ${cloudError}`,
      );
    } else {
      showToast('success', 'Histórico limpo neste aparelho e na nuvem.');
    }
  }, [settings.supabaseUrl, settings.supabaseAnonKey, refreshLocalState, showToast]);

  const saveTemplate = useCallback(
    async (template: ClinicalTemplate) => {
      const updated: ClinicalTemplate = {
        ...template,
        updatedAt: new Date().toISOString(),
      };
      await clearPendingDelete(updated.id);
      await db.templates.put(updated);

      const affected = await db.evolutions
        .where('templateId')
        .equals(updated.id)
        .toArray();
      const nowIso = new Date().toISOString();
      for (const ev of affected) {
        const nextText = renderEvolutionBlocks(updated, ev.blocksContent);
        await db.evolutions.update(ev.id, {
          templateName: updated.name,
          renderedText: nextText,
          updatedAt: nowIso,
          syncedToCloud: false,
        });
      }

      const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
      if (client) {
        await upsertTemplateToCloud(client, updated).catch(() => {});
      }

      await refreshLocalState();
      showToast('success', `Template "${updated.name}" salvo.`);
    },
    [settings.supabaseUrl, settings.supabaseAnonKey, refreshLocalState, showToast],
  );

  const removeTemplate = useCallback(
    async (templateId: string) => {
      await queuePendingDelete('template', templateId);
      await db.templates.delete(templateId);
      const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
      if (client) {
        try {
          await deleteTemplateFromCloud(client, templateId);
          await clearPendingDelete(templateId);
        } catch {
          // Mantém tombstone em pendingDeletes para retry no próximo pull
        }
      }
      if (lockedTemplateId === templateId) {
        setLockedTemplateId(null);
      }
      await refreshLocalState();
      showToast('info', 'Template removido.');
    },
    [settings.supabaseUrl, settings.supabaseAnonKey, lockedTemplateId, refreshLocalState, showToast],
  );

  const deleteQueuedAudio = useCallback(
    async (jobId: string) => {
      await db.pendingAudioQueue.delete(jobId);
      await refreshLocalState();
      showToast('info', 'Áudio pendente descartado.');
    },
    [refreshLocalState, showToast],
  );

  const clearAuthError = useCallback(() => setAuthError(null), []);
  const dismissPasswordReset = useCallback(() => setNeedsPasswordReset(false), []);

  const signInCloud = useCallback(
    async (email: string, password: string): Promise<boolean> => {
      const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
      if (!client) {
        setAuthError('Configure a URL e a chave do Supabase primeiro.');
        return false;
      }
      setAuthBusy(true);
      setAuthError(null);
      try {
        const session = await signInWithPasswordCloud(client, email, password);
        setAuthUserId(session.user.id);
        setAuthUserEmail(session.user.email ?? email.trim());
        showToast('success', 'Login realizado. Sincronizando evoluções...');
        return true;
      } catch (err) {
        setAuthError(
          err instanceof Error ? err.message : 'E-mail ou senha inválidos.',
        );
        return false;
      } finally {
        setAuthBusy(false);
      }
    },
    [settings.supabaseUrl, settings.supabaseAnonKey, showToast],
  );

  const signOutFromCloud = useCallback(async () => {
    const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
    if (!client) return;
    setAuthBusy(true);
    try {
      await signOutCloud(client);
      setAuthUserId(null);
      setAuthUserEmail(null);
      setIsCloudConnected(false);
      showToast('info', 'Sessão encerrada.');
    } catch (err) {
      showToast(
        'error',
        `Erro ao sair: ${err instanceof Error ? err.message : 'tente novamente'}`,
      );
    } finally {
      setAuthBusy(false);
    }
  }, [settings.supabaseUrl, settings.supabaseAnonKey, showToast]);

  const requestPasswordReset = useCallback(
    async (email: string): Promise<boolean> => {
      const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
      if (!client) {
        setAuthError('Configure a URL e a chave do Supabase primeiro.');
        return false;
      }
      setAuthBusy(true);
      setAuthError(null);
      try {
        await sendPasswordRecoveryCloud(client, email);
        showToast('info', 'Link de recuperação enviado para seu e-mail.');
        return true;
      } catch (err) {
        setAuthError(
          err instanceof Error ? err.message : 'Erro ao enviar recuperação.',
        );
        return false;
      } finally {
        setAuthBusy(false);
      }
    },
    [settings.supabaseUrl, settings.supabaseAnonKey, showToast],
  );

  const completePasswordReset = useCallback(
    async (newPassword: string): Promise<boolean> => {
      const client = getSupabaseClient(settings.supabaseUrl, settings.supabaseAnonKey);
      if (!client) {
        setAuthError('Configure a URL e a chave do Supabase primeiro.');
        return false;
      }
      setAuthBusy(true);
      setAuthError(null);
      try {
        await updatePasswordCloud(client, newPassword);
        setNeedsPasswordReset(false);
        showToast('success', 'Senha atualizada com sucesso!');
        return true;
      } catch (err) {
        setAuthError(
          err instanceof Error ? err.message : 'Erro ao atualizar a senha.',
        );
        return false;
      } finally {
        setAuthBusy(false);
      }
    },
    [settings.supabaseUrl, settings.supabaseAnonKey, showToast],
  );

  const activeEvolution =
    evolutions.find((e) => e.id === activeEvolutionId) ?? null;

  return {
    templates,
    evolutions,
    activeEvolution,
    activeEvolutionId,
    setActiveEvolutionId,
    lockedTemplateId,
    setLockedTemplateId,
    pendingQueue,
    recordingState,
    recordingSeconds,
    complementTargetId,
    analyser: recorderRef.current?.getAnalyser() ?? null,
    isOnline,
    isReformatting,
    isCloudConnected,
    authUserId,
    authUserEmail,
    authBusy,
    authError,
    needsPasswordReset,
    clearAuthError,
    dismissPasswordReset,
    signInCloud,
    signOutFromCloud,
    requestPasswordReset,
    completePasswordReset,
    streamingText,
    toast,
    showToast,
    dismissToast,
    startRecording,
    startComplementRecording,
    cancelRecording,
    stopAndProcessRecording,
    flushOfflineQueue,
    deleteQueuedAudio,
    updateEvolutionBlock,
    updateEvolutionRawText,
    switchEvolutionTemplate,
    deleteEvolution,
    clearShiftHistory: clearShiftHistoryLocal,
    clearShiftHistoryLocal,
    clearShiftHistoryEverywhere,
    saveTemplate,
    removeTemplate,
    syncNowFromCloud,
  };
}
