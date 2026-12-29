import { useEffect, useRef, useState } from 'react';
import { RefreshCw } from 'lucide-react';
import { registerSW } from 'virtual:pwa-register';

export function PwaUpdateBanner({ isBusy }: { isBusy: boolean }) {
  const [needRefresh, setNeedRefresh] = useState(false);
  const [updating, setUpdating] = useState(false);
  const updateSWRef = useRef<((reloadPage?: boolean) => Promise<void>) | null>(null);

  useEffect(() => {
    const updateSW = registerSW({
      immediate: true,
      onNeedRefresh() {
        setNeedRefresh(true);
      },
      onRegisterError() {
        // Silencioso em ambientes sem suporte a Service Worker ou modo dev
      },
    });
    updateSWRef.current = updateSW;
  }, []);

  if (!needRefresh) return null;

  const handleUpdate = () => {
    if (isBusy || updating || !updateSWRef.current) return;
    setUpdating(true);
    void updateSWRef.current(true).catch(() => {
      setUpdating(false);
    });
  };

  return (
    <div
      className="fixed bottom-5 left-5 z-50 max-w-sm"
      role="status"
      aria-live="polite"
    >
      <div className="pv-glass-strong flex items-center gap-3 rounded-xl border border-[#2B7BBB]/40 px-4 py-3 shadow-2xl">
        <RefreshCw
          className={`h-4 w-4 shrink-0 text-[#0D9488] ${updating ? 'animate-spin' : ''}`}
          aria-hidden="true"
        />
        <div className="flex min-w-0 flex-1 flex-col gap-0.5">
          <p className="text-xs font-semibold text-[var(--pv-text)]">
            Nova versão disponível
          </p>
          {isBusy && (
            <p className="text-[11px] text-[#F59E0B]">
              Aguardando fim da gravação...
            </p>
          )}
        </div>
        <div className="flex shrink-0 items-center gap-1.5">
          <button
            type="button"
            onClick={handleUpdate}
            disabled={isBusy || updating}
            className="rounded-lg bg-[#0D9488] px-2.5 py-1.5 text-[11px] font-semibold text-white transition-colors hover:bg-[#0f766e] disabled:cursor-not-allowed disabled:opacity-50"
          >
            {updating ? 'Atualizando...' : 'Atualizar'}
          </button>
          <button
            type="button"
            onClick={() => setNeedRefresh(false)}
            disabled={updating}
            className="rounded-lg border border-[var(--pv-border)] px-2 py-1.5 text-[11px] font-medium text-[var(--pv-text-secondary)] transition-colors hover:bg-[var(--pv-bg-hover)] disabled:cursor-not-allowed disabled:opacity-50"
          >
            Depois
          </button>
        </div>
      </div>
    </div>
  );
}
