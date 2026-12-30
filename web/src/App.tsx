import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import { X } from 'lucide-react';
import { useSettings } from './hooks/useSettings';
import { usePinVoice } from './hooks/usePinVoice';
import { AuroraBackground } from './components/AuroraBackground';
import { Header } from './components/Header';
import { PwaUpdateBanner } from './components/PwaUpdateBanner';
import { RecordDock } from './components/RecordDock';
import { OfflineQueueBar } from './components/OfflineQueueBar';
import { HistorySidebar } from './components/HistorySidebar';
import {
  EvolutionEditor,
  resolveLatestTextForCopy,
  type LatestEditorTextSnapshot,
} from './components/EvolutionEditor';
import { sanitizeForHospub } from './lib/renderer';

const TemplateManager = lazy(() =>
  import('./components/TemplateManager').then((m) => ({ default: m.TemplateManager })),
);
const SettingsModal = lazy(() =>
  import('./components/SettingsModal').then((m) => ({ default: m.SettingsModal })),
);
const AuthModal = lazy(() =>
  import('./components/AuthModal').then((m) => ({ default: m.AuthModal })),
);

function isEditableElement(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  const tag = target.tagName;
  return (
    tag === 'INPUT' ||
    tag === 'TEXTAREA' ||
    tag === 'SELECT' ||
    target.isContentEditable
  );
}

function hasActiveTextSelection(target: EventTarget | null): boolean {
  if (
    target instanceof HTMLInputElement ||
    target instanceof HTMLTextAreaElement
  ) {
    return (
      target.selectionStart !== null &&
      target.selectionEnd !== null &&
      target.selectionStart !== target.selectionEnd
    );
  }
  const sel = window.getSelection();
  return Boolean(sel && sel.toString().length > 0);
}

export function App() {
  const { settings, updateSettings } = useSettings();
  const pv = usePinVoice(settings);

  const [templatesOpen, setTemplatesOpen] = useState(false);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [authModalOpen, setAuthModalOpen] = useState(false);
  const [authModalMode, setAuthModalMode] = useState<'login' | 'forgot' | 'recovery'>('login');
  const [copyPulseTimestamp, setCopyPulseTimestamp] = useState(0);
  const latestEditorTextRef = useRef<LatestEditorTextSnapshot | null>(null);

  // Sincroniza tema Claro / Escuro no <html>
  useEffect(() => {
    document.documentElement.setAttribute('data-theme', settings.theme);
  }, [settings.theme]);

  // Abre automaticamente o modal de redefinição quando o usuário clica no link do e-mail
  useEffect(() => {
    if (pv.needsPasswordReset) {
      setAuthModalMode('recovery');
      setAuthModalOpen(true);
    }
  }, [pv.needsPasswordReset]);

  // Atalhos de teclado no PC:
  // Ctrl+M -> Iniciar / Concluir gravação (ignora foco em campos editáveis)
  // Ctrl+Shift+C -> Copiar evolução ativa para o hb-hospub (respeita seleção ativa)
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (templatesOpen || settingsOpen || authModalOpen) return;
      const mod = e.ctrlKey || e.metaKey;
      if (!mod) return;

      const key = e.key.toLowerCase();

      if (key === 'm' && !e.shiftKey && !e.altKey) {
        if (isEditableElement(e.target) || isEditableElement(document.activeElement)) {
          return;
        }
        e.preventDefault();
        if (pv.recordingState === 'idle') {
          void pv.startRecording();
        } else if (pv.recordingState === 'recording') {
          void pv.stopAndProcessRecording();
        }
        return;
      }

      if (key === 'c' && e.shiftKey && !e.altKey) {
        if (!pv.activeEvolution) return;
        const target = e.target ?? document.activeElement;
        if (isEditableElement(target) && hasActiveTextSelection(target)) {
          return;
        }
        if (hasActiveTextSelection(target)) return;

        e.preventDefault();
        const textToCopy = resolveLatestTextForCopy(
          pv.activeEvolution,
          latestEditorTextRef.current,
        );
        const clean = sanitizeForHospub(textToCopy, {
          asciiOnly: settings.hospubAsciiMode,
        });
        void navigator.clipboard
          .writeText(clean)
          .then(() => {
            setCopyPulseTimestamp(Date.now());
            pv.showToast('success', 'Evolução copiada no formato seguro para o hb-hospub.');
          })
          .catch(() => {
            pv.showToast('error', 'Não foi possível copiar para a área de transferência.');
          });
      }
    };

    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [
    templatesOpen,
    settingsOpen,
    authModalOpen,
    pv,
    settings.hospubAsciiMode,
  ]);

  const isComplementMode = Boolean(pv.complementTargetId);
  const isComplementForActive =
    Boolean(pv.activeEvolution) && pv.complementTargetId === pv.activeEvolution?.id;

  return (
    <div className="relative flex min-h-screen flex-col">
      <AuroraBackground
        theme={settings.theme}
        paused={pv.recordingState === 'processing'}
      />

      <div className="relative z-10 flex min-h-screen flex-col pv-enter">
        <Header
          isOnline={pv.isOnline}
          hasApiKey={Boolean(settings.geminiApiKey.trim())}
          isCloudConnected={pv.isCloudConnected}
          authUserEmail={pv.authUserEmail}
          theme={settings.theme}
          onToggleTheme={() =>
            updateSettings({ theme: settings.theme === 'dark' ? 'light' : 'dark' })
          }
          onSyncNow={pv.syncNowFromCloud}
          onOpenAuth={() => {
            setAuthModalMode('login');
            setAuthModalOpen(true);
          }}
          onOpenTemplates={() => setTemplatesOpen(true)}
          onOpenSettings={() => setSettingsOpen(true)}
        />

        <PwaUpdateBanner isBusy={pv.recordingState !== 'idle'} />

        <main className="mx-auto flex w-full max-w-[1440px] flex-1 flex-col gap-4 p-4">
          <RecordDock
            recordingState={pv.recordingState}
            recordingSeconds={pv.recordingSeconds}
            isComplementMode={isComplementMode}
            analyser={pv.analyser}
            templates={pv.templates}
            lockedTemplateId={pv.lockedTemplateId}
            onLockTemplate={pv.setLockedTemplateId}
            onStart={pv.startRecording}
            onStop={pv.stopAndProcessRecording}
            onCancel={pv.cancelRecording}
          />

          <OfflineQueueBar
            jobs={pv.pendingQueue}
            isOnline={pv.isOnline}
            onRetryAll={pv.flushOfflineQueue}
            onDeleteJob={pv.deleteQueuedAudio}
          />

          <div className="grid flex-1 grid-cols-1 gap-4 lg:grid-cols-[288px_1fr]">
            <HistorySidebar
              className="order-2 lg:order-1"
              evolutions={pv.evolutions}
              activeId={pv.activeEvolutionId}
              pendingQueueCount={pv.pendingQueue.length}
              isCloudConnected={pv.isCloudConnected}
              onSelect={pv.setActiveEvolutionId}
              onDelete={pv.deleteEvolution}
              onClearShiftLocal={pv.clearShiftHistoryLocal}
              onClearShiftEverywhere={pv.clearShiftHistoryEverywhere}
            />

            <EvolutionEditor
              className="order-1 lg:order-2"
              evolution={pv.activeEvolution}
              templates={pv.templates}
              hospubAsciiMode={settings.hospubAsciiMode}
              isReformatting={pv.isReformatting}
              streamingText={pv.streamingText}
              isRecordingBusy={pv.recordingState !== 'idle'}
              isComplementRecording={
                isComplementForActive && pv.recordingState === 'recording'
              }
              isComplementProcessing={
                isComplementForActive && pv.recordingState === 'processing'
              }
              recordingSeconds={pv.recordingSeconds}
              copyPulseTimestamp={copyPulseTimestamp}
              latestTextRef={latestEditorTextRef}
              onStartComplement={pv.startComplementRecording}
              onStopComplement={pv.stopAndProcessRecording}
              onCancelComplement={pv.cancelRecording}
              onUpdateBlock={pv.updateEvolutionBlock}
              onUpdateRawText={pv.updateEvolutionRawText}
              onSwitchTemplate={pv.switchEvolutionTemplate}
              onCopied={() =>
                pv.showToast('success', 'Evolução copiada no formato seguro para o hb-hospub.')
              }
              onCopyError={(msg) => pv.showToast('error', msg)}
            />
          </div>
        </main>
      </div>

      <Suspense fallback={null}>
        {templatesOpen && (
          <TemplateManager
            open={templatesOpen}
            templates={pv.templates}
            onClose={() => setTemplatesOpen(false)}
            onSaveTemplate={pv.saveTemplate}
            onDeleteTemplate={pv.removeTemplate}
          />
        )}

        {settingsOpen && (
          <SettingsModal
            open={settingsOpen}
            settings={settings}
            authUserEmail={pv.authUserEmail}
            onUpdate={updateSettings}
            onOpenAuth={() => {
              setAuthModalMode('login');
              setAuthModalOpen(true);
            }}
            onSignOut={() => void pv.signOutFromCloud()}
            onClose={() => setSettingsOpen(false)}
          />
        )}

        {authModalOpen && (
          <AuthModal
            open={authModalOpen}
            initialMode={authModalMode}
            busy={pv.authBusy}
            error={pv.authError}
            onClearError={pv.clearAuthError}
            onSignIn={pv.signInCloud}
            onRequestReset={pv.requestPasswordReset}
            onCompleteReset={pv.completePasswordReset}
            onClose={() => {
              setAuthModalOpen(false);
              pv.dismissPasswordReset();
            }}
          />
        )}
      </Suspense>

      {pv.toast && (
        <div
          role={pv.toast.type === 'error' ? 'alert' : 'status'}
          aria-live={pv.toast.type === 'error' ? 'assertive' : 'polite'}
          className="fixed bottom-5 right-5 z-50 max-w-sm"
        >
          <div
            className={`pv-glass-strong flex items-start justify-between gap-2.5 rounded-xl border px-4 py-3 text-xs font-semibold shadow-2xl ${
              pv.toast.type === 'success'
                ? 'border-[#10B981]/50 text-[#10B981]'
                : pv.toast.type === 'warning'
                  ? 'border-[#F59E0B]/50 text-[#F59E0B]'
                  : pv.toast.type === 'error'
                    ? 'border-[#EF4444]/50 text-[#EF4444]'
                    : 'border-[#0D9488]/50 text-[#0D9488]'
            }`}
          >
            <span>{pv.toast.message}</span>
            <button
              type="button"
              onClick={pv.dismissToast}
              aria-label="Fechar aviso"
              className="shrink-0 rounded p-0.5 text-current opacity-75 transition hover:bg-slate-500/15 hover:opacity-100 cursor-pointer"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

export default App;
