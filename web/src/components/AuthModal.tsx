import { useEffect, useState, type FormEvent } from 'react';
import { KeyRound, Loader2, LogIn, Mail, X } from 'lucide-react';

export type AuthModalMode = 'login' | 'forgot' | 'recovery';

interface AuthModalProps {
  open: boolean;
  initialMode?: AuthModalMode;
  busy: boolean;
  error: string | null;
  onClearError: () => void;
  onSignIn: (email: string, password: string) => Promise<boolean>;
  onRequestReset: (email: string) => Promise<boolean>;
  onCompleteReset: (newPassword: string) => Promise<boolean>;
  onClose: () => void;
}

export function AuthModal({
  open,
  initialMode = 'login',
  busy,
  error,
  onClearError,
  onSignIn,
  onRequestReset,
  onCompleteReset,
  onClose,
}: AuthModalProps) {
  const [mode, setMode] = useState<AuthModalMode>(initialMode);
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [infoMessage, setInfoMessage] = useState<string | null>(null);
  const [localError, setLocalError] = useState<string | null>(null);

  useEffect(() => {
    if (open) {
      setMode(initialMode);
      setLocalError(null);
      setInfoMessage(null);
      setPassword('');
      setConfirmPassword('');
      onClearError();
    }
  }, [open, initialMode, onClearError]);

  useEffect(() => {
    if (!open) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !busy) {
        e.preventDefault();
        onClose();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [open, busy, onClose]);

  if (!open) return null;

  const displayedError = localError || error;

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    setLocalError(null);
    setInfoMessage(null);
    onClearError();

    if (mode === 'login') {
      if (!email.trim() || !password) {
        setLocalError('Informe e-mail e senha.');
        return;
      }
      const ok = await onSignIn(email, password);
      if (ok) {
        setPassword('');
        onClose();
      }
      return;
    }

    if (mode === 'forgot') {
      if (!email.trim()) {
        setLocalError('Informe seu e-mail para receber o link de recuperação.');
        return;
      }
      const ok = await onRequestReset(email);
      if (ok) {
        setInfoMessage('Link de recuperação enviado. Confira seu e-mail.');
      }
      return;
    }

    if (password.length < 8) {
      setLocalError('Use uma senha com pelo menos 8 caracteres.');
      return;
    }
    if (password !== confirmPassword) {
      setLocalError('As senhas não coincidem.');
      return;
    }
    const ok = await onCompleteReset(password);
    if (ok) {
      setPassword('');
      setConfirmPassword('');
      onClose();
    }
  };

  const title =
    mode === 'login'
      ? 'Entrar no PinVoice Nuvem'
      : mode === 'forgot'
        ? 'Recuperar senha'
        : 'Definir nova senha';

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/75 p-3 backdrop-blur-md"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget && !busy) onClose();
      }}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby="pv-auth-title"
        className="pv-glass-strong flex w-full max-w-md flex-col overflow-hidden rounded-2xl shadow-2xl"
      >
        <div
          className="flex items-center justify-between border-b px-5 py-4"
          style={{ borderColor: 'var(--pv-border)' }}
        >
          <div className="flex items-center gap-2">
            {mode === 'recovery' ? (
              <KeyRound className="h-4 w-4 text-[#0D9488]" />
            ) : mode === 'forgot' ? (
              <Mail className="h-4 w-4 text-[#2B7BBB]" />
            ) : (
              <LogIn className="h-4 w-4 text-[#0D9488]" />
            )}
            <h2
              id="pv-auth-title"
              className="text-base font-bold"
              style={{ color: 'var(--pv-text)' }}
            >
              {title}
            </h2>
          </div>
          <button
            type="button"
            onClick={onClose}
            disabled={busy}
            aria-label="Fechar login"
            className="rounded-lg p-1.5 text-[var(--pv-text-muted)] transition hover:bg-slate-500/15 hover:text-[var(--pv-text)] cursor-pointer disabled:opacity-50"
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        <form onSubmit={(e) => void handleSubmit(e)} className="space-y-4 p-5">
          <p className="text-xs" style={{ color: 'var(--pv-text-muted)' }}>
            {mode === 'login'
              ? 'Entre com sua conta Supabase para sincronizar evoluções com segurança (RLS).'
              : mode === 'forgot'
                ? 'Enviaremos um link de redefinição para o e-mail cadastrado.'
                : 'Escolha uma nova senha forte para concluir a recuperação.'}
          </p>

          {mode !== 'recovery' && (
            <div>
              <label
                htmlFor="pv-auth-email"
                className="mb-1 block text-xs font-medium"
                style={{ color: 'var(--pv-text-secondary)' }}
              >
                E-mail
              </label>
              <input
                id="pv-auth-email"
                type="email"
                autoComplete="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="seu-email@exemplo.com"
                className="pv-input w-full rounded-lg px-3 py-2 text-xs outline-none"
              />
            </div>
          )}

          {mode !== 'forgot' && (
            <div>
              <label
                htmlFor="pv-auth-password"
                className="mb-1 block text-xs font-medium"
                style={{ color: 'var(--pv-text-secondary)' }}
              >
                {mode === 'recovery' ? 'Nova senha (mín. 8 caracteres)' : 'Senha'}
              </label>
              <input
                id="pv-auth-password"
                type="password"
                autoComplete={
                  mode === 'recovery' ? 'new-password' : 'current-password'
                }
                required
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••"
                className="pv-input w-full rounded-lg px-3 py-2 text-xs outline-none"
              />
            </div>
          )}

          {mode === 'recovery' && (
            <div>
              <label
                htmlFor="pv-auth-confirm"
                className="mb-1 block text-xs font-medium"
                style={{ color: 'var(--pv-text-secondary)' }}
              >
                Confirmar nova senha
              </label>
              <input
                id="pv-auth-confirm"
                type="password"
                autoComplete="new-password"
                required
                value={confirmPassword}
                onChange={(e) => setConfirmPassword(e.target.value)}
                placeholder="••••••••"
                className="pv-input w-full rounded-lg px-3 py-2 text-xs outline-none"
              />
            </div>
          )}

          {displayedError && (
            <div
              role="alert"
              className="rounded-lg border border-[#EF4444]/40 bg-[#EF4444]/10 px-3 py-2 text-xs text-[#EF4444]"
            >
              {displayedError}
            </div>
          )}

          {infoMessage && (
            <div
              role="status"
              className="rounded-lg border border-[#10B981]/40 bg-[#10B981]/10 px-3 py-2 text-xs text-[#10B981]"
            >
              {infoMessage}
            </div>
          )}

          <button
            type="submit"
            disabled={busy}
            className="flex w-full items-center justify-center gap-2 rounded-xl bg-gradient-to-r from-[#4F67B8] via-[#2B7BBB] to-[#0D9488] px-4 py-2.5 text-xs font-bold text-white transition hover:brightness-110 cursor-pointer disabled:opacity-60"
          >
            {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>
              {mode === 'login'
                ? 'Entrar'
                : mode === 'forgot'
                  ? 'Enviar link de recuperação'
                  : 'Salvar nova senha'}
            </span>
          </button>

          <div className="flex items-center justify-between pt-1 text-[11px]">
            {mode === 'login' ? (
              <button
                type="button"
                onClick={() => {
                  setLocalError(null);
                  setInfoMessage(null);
                  onClearError();
                  setMode('forgot');
                }}
                className="font-medium text-[#2B7BBB] hover:underline cursor-pointer"
              >
                Esqueci minha senha
              </button>
            ) : (
              <button
                type="button"
                onClick={() => {
                  setLocalError(null);
                  setInfoMessage(null);
                  onClearError();
                  setMode('login');
                }}
                className="font-medium text-[#2B7BBB] hover:underline cursor-pointer"
              >
                Voltar para login
              </button>
            )}
            <span style={{ color: 'var(--pv-text-muted)' }}>
              Uso offline continua liberado
            </span>
          </div>
        </form>
      </div>
    </div>
  );
}
