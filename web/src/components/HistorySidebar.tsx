import { useEffect, useState } from 'react';
import {
  AlertTriangle,
  Clock,
  Laptop,
  Search,
  Smartphone,
  Trash2,
  Watch,
  X,
} from 'lucide-react';
import type { Evolution } from '../types/clinical';

interface HistorySidebarProps {
  evolutions: Evolution[];
  activeId: string | null;
  pendingQueueCount: number;
  isCloudConnected?: boolean;
  className?: string;
  onSelect: (id: string) => void;
  onDelete: (id: string) => void;
  onClearShiftLocal: () => void | Promise<void>;
  onClearShiftEverywhere: () => void | Promise<void>;
}

function DeviceIcon({ device }: { device: Evolution['sourceDevice'] }) {
  if (device === 'wear') return <Watch className="h-3.5 w-3.5 text-[#0D9488]" />;
  if (device === 'android') return <Smartphone className="h-3.5 w-3.5 text-[#2B7BBB]" />;
  return <Laptop className="h-3.5 w-3.5 text-[#4F67B8]" />;
}

function badgeColor(templateId: string): string {
  switch (templateId) {
    case 'cirurgica':
      return 'bg-rose-500/15 text-rose-500 border-rose-500/30';
    case 'ps':
      return 'bg-amber-500/15 text-amber-500 border-amber-500/30';
    case 'uti':
      return 'bg-purple-500/15 text-purple-400 border-purple-500/30';
    case 'aps':
      return 'bg-emerald-500/15 text-emerald-500 border-emerald-500/30';
    default:
      return 'bg-[#2B7BBB]/15 text-[#2B7BBB] border-[#2B7BBB]/30';
  }
}

export function HistorySidebar({
  evolutions,
  activeId,
  pendingQueueCount,
  isCloudConnected = false,
  className = '',
  onSelect,
  onDelete,
  onClearShiftLocal,
  onClearShiftEverywhere,
}: HistorySidebarProps) {
  const [query, setQuery] = useState('');
  const [clearModalOpen, setClearModalOpen] = useState(false);
  const [isClearing, setIsClearing] = useState(false);

  useEffect(() => {
    if (!clearModalOpen) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !isClearing) {
        e.preventDefault();
        setClearModalOpen(false);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [clearModalOpen, isClearing]);

  const filtered = query.trim()
    ? evolutions.filter((ev) => {
        const q = query.toLowerCase();
        return (
          ev.patientLabel.toLowerCase().includes(q) ||
          ev.templateName.toLowerCase().includes(q) ||
          ev.renderedText.toLowerCase().includes(q)
        );
      })
    : evolutions;

  const handleClearAction = async (action: () => void | Promise<void>) => {
    if (isClearing) return;
    setIsClearing(true);
    try {
      await Promise.resolve(action());
      setClearModalOpen(false);
    } finally {
      setIsClearing(false);
    }
  };

  return (
    <>
      <aside className={`pv-glass flex flex-col overflow-hidden rounded-2xl ${className}`}>
        <div
          className="flex items-center justify-between border-b px-4 py-3"
          style={{ borderColor: 'var(--pv-border)' }}
        >
          <div className="flex items-center gap-2">
            <Clock className="h-4 w-4 text-[#0D9488]" />
            <h2
              className="text-xs font-bold uppercase tracking-wider"
              style={{ color: 'var(--pv-text)' }}
            >
              Plantão ({evolutions.length})
            </h2>
          </div>

          {(evolutions.length > 0 || pendingQueueCount > 0) && (
            <button
              type="button"
              onClick={() => setClearModalOpen(true)}
              className="flex items-center gap-1 rounded-lg px-2 py-1 text-[11px] font-semibold text-[var(--pv-text-muted)] transition hover:bg-red-500/15 hover:text-red-400 cursor-pointer"
            >
              <Trash2 className="h-3 w-3" />
              <span>Limpar</span>
            </button>
          )}
        </div>

        {evolutions.length > 3 && (
          <div
            className="border-b px-3 py-2"
            style={{ borderColor: 'var(--pv-border)' }}
          >
            <div className="relative">
              <Search
                className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[var(--pv-text-muted)]"
              />
              <input
                type="text"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Buscar paciente ou texto..."
                aria-label="Buscar paciente ou texto"
                className="pv-input w-full rounded-lg py-1.5 pl-8 pr-2.5 text-xs outline-none transition"
              />
            </div>
          </div>
        )}

        <div className="max-h-[340px] flex-1 overflow-y-auto lg:max-h-[calc(100vh-260px)]">
          {filtered.length === 0 ? (
            <div
              className="p-6 text-center text-xs"
              style={{ color: 'var(--pv-text-muted)' }}
            >
              {evolutions.length === 0
                ? 'Nenhuma evolução gravada ainda.'
                : 'Nenhum resultado para a busca.'}
            </div>
          ) : (
            filtered.map((ev) => {
              const isSelected = ev.id === activeId;
              return (
                <div
                  key={ev.id}
                  className={`group flex items-start justify-between gap-2 border-b px-3.5 py-3 transition ${
                    isSelected
                      ? 'bg-gradient-to-r from-[#0D9488]/18 via-[#2B7BBB]/8 to-transparent border-l-2 border-l-[#0D9488]'
                      : 'hover:bg-[#2B7BBB]/8'
                  }`}
                  style={{ borderBottomColor: 'var(--pv-border)' }}
                >
                  <button
                    type="button"
                    onClick={() => onSelect(ev.id)}
                    aria-current={isSelected ? 'true' : undefined}
                    className="min-w-0 flex-1 rounded-lg text-left cursor-pointer focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#0D9488]/60"
                  >
                    <div className="flex items-center gap-1.5">
                      <DeviceIcon device={ev.sourceDevice} />
                      <span
                        className="truncate text-xs font-semibold"
                        style={{ color: 'var(--pv-text)' }}
                      >
                        {ev.patientLabel || 'Paciente sem identificação'}
                      </span>
                    </div>
                    <div
                      className="mt-1.5 flex items-center gap-2 text-[11px]"
                      style={{ color: 'var(--pv-text-muted)' }}
                    >
                      <span
                        className={`rounded-md border px-1.5 py-0.5 text-[10px] font-semibold ${badgeColor(ev.templateId)}`}
                      >
                        {ev.templateName}
                      </span>
                      <span>
                        {new Date(ev.createdAt).toLocaleTimeString('pt-BR', {
                          hour: '2-digit',
                          minute: '2-digit',
                        })}
                      </span>
                    </div>
                    <p
                      className="mt-1.5 line-clamp-2 text-[11px] leading-relaxed"
                      style={{ color: 'var(--pv-text-muted)' }}
                    >
                      {ev.renderedText}
                    </p>
                  </button>

                  <button
                    type="button"
                    onClick={() => onDelete(ev.id)}
                    title="Excluir evolução"
                    aria-label="Excluir evolução"
                    className="shrink-0 rounded p-1 text-[var(--pv-text-muted)] opacity-100 transition hover:bg-red-500/15 hover:text-red-400 md:opacity-0 md:group-hover:opacity-100 md:group-focus-within:opacity-100 focus:opacity-100 focus-visible:opacity-100 cursor-pointer"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                </div>
              );
            })
          )}
        </div>
      </aside>

      {clearModalOpen && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/70 p-3 backdrop-blur-md"
          onMouseDown={(e) => {
            if (e.target === e.currentTarget && !isClearing) setClearModalOpen(false);
          }}
        >
          <div
            role="dialog"
            aria-modal="true"
            aria-labelledby="pv-clear-shift-title"
            className="pv-glass-strong w-full max-w-md overflow-hidden rounded-2xl shadow-2xl"
          >
            <div
              className="flex items-center justify-between border-b px-5 py-4"
              style={{ borderColor: 'var(--pv-border)' }}
            >
              <div className="flex items-center gap-2">
                <AlertTriangle className="h-4 w-4 text-[#F59E0B]" />
                <h3
                  id="pv-clear-shift-title"
                  className="text-sm font-bold"
                  style={{ color: 'var(--pv-text)' }}
                >
                  Limpar histórico do plantão
                </h3>
              </div>
              <button
                type="button"
                disabled={isClearing}
                onClick={() => setClearModalOpen(false)}
                aria-label="Fechar confirmação"
                className="rounded-lg p-1 text-[var(--pv-text-muted)] transition hover:bg-slate-500/15 hover:text-[var(--pv-text)] disabled:opacity-40 cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            <div className="space-y-3 p-5 text-xs leading-relaxed">
              <p style={{ color: 'var(--pv-text-secondary)' }}>
                Escolha se deseja apagar os dados apenas neste navegador (recomendado ao sair de um computador compartilhado) ou remover também da nuvem em todos os aparelhos.
              </p>

              {pendingQueueCount > 0 && (
                <div className="flex items-start gap-2 rounded-xl border border-[#F59E0B]/40 bg-[#F59E0B]/10 p-3 text-[#F59E0B]">
                  <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
                  <p>
                    Atenção: há <strong>{pendingQueueCount}</strong>{' '}
                    {pendingQueueCount === 1
                      ? 'áudio pendente na fila offline que também será apagado permanentemente.'
                      : 'áudios pendentes na fila offline que também serão apagados permanentemente.'}
                  </p>
                </div>
              )}

              {!isCloudConnected && (
                <p className="text-[11px]" style={{ color: 'var(--pv-text-muted)' }}>
                  Nuvem desconectada no momento: a limpeza na nuvem só terá efeito se o Supabase estiver configurado e acessível.
                </p>
              )}
            </div>

            <div
              className="flex flex-col gap-2 border-t px-5 py-4"
              style={{ borderColor: 'var(--pv-border)' }}
            >
              <button
                type="button"
                disabled={isClearing}
                onClick={() => handleClearAction(onClearShiftLocal)}
                className="w-full rounded-xl bg-gradient-to-r from-[#4F67B8] via-[#2B7BBB] to-[#0D9488] px-4 py-2.5 text-xs font-bold text-white transition hover:brightness-110 disabled:opacity-50 cursor-pointer"
              >
                Limpar só neste aparelho
              </button>

              <button
                type="button"
                disabled={isClearing}
                onClick={() => handleClearAction(onClearShiftEverywhere)}
                className="w-full rounded-xl border border-[#EF4444]/50 bg-[#EF4444]/15 px-4 py-2.5 text-xs font-bold text-[#EF4444] transition hover:bg-[#EF4444] hover:text-white disabled:opacity-50 cursor-pointer"
              >
                Apagar da nuvem em todos
              </button>

              <button
                type="button"
                disabled={isClearing}
                onClick={() => setClearModalOpen(false)}
                className="w-full rounded-xl border px-4 py-2 text-xs font-semibold text-[var(--pv-text-secondary)] transition hover:bg-slate-500/15 disabled:opacity-50 cursor-pointer"
                style={{ borderColor: 'var(--pv-border)' }}
              >
                Cancelar
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
