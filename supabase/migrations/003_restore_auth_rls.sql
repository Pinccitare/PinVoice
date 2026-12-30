-- PinVoice — Migração 003: Restaurar Auth + RLS Estrito + Hardening de Funções
--
-- ⚠️ ATENÇÃO: NÃO EXECUTE ESTA MIGRAÇÃO AINDA se estiver usando o modo pessoal direto!
-- Pré-requisitos obrigatórios antes de rodar no Supabase SQL Editor:
--   1. Criar o(s) usuário(s) em Authentication -> Users (e-mail + senha forte).
--   2. Publicar o fluxo de login (JWT) em Web, Android e Wear OS.
--   3. Remapear ou apagar linhas antigas com user_id = '00000000-0000-0000-0000-000000000001'
--      (veja bloco comentado no passo 1 abaixo).
--
-- Sem esses passos, a sincronização dos clientes para imediatamente (HTTP 401/403).
-- Nota: após aplicar esta migração, atualize `.github/workflows/supabase-keepalive.yml`
-- porque `anon`/publishable key perderá SELECT em `public.evolutions` (use um RPC/Edge
-- Function de health-check sem dados ou um endpoint dedicado; `/rest/v1/` raiz retorna
-- 401 para chaves anon desde 2026).

-- ============================================================================
-- 1. Validação de segurança para registros legados do modo pessoal (002)
-- ============================================================================
-- Antes de rodar, se quiser preservar templates/evoluções do modo pessoal, substitua
-- <SEU_USER_UUID> pelo UUID real de `auth.users` e execute manualmente:
--
--   update public.templates
--   set user_id = '<SEU_USER_UUID>'::uuid
--   where user_id = '00000000-0000-0000-0000-000000000001'::uuid;
--
--   update public.evolutions
--   set user_id = '<SEU_USER_UUID>'::uuid
--   where user_id = '00000000-0000-0000-0000-000000000001'::uuid;
--
-- Ou apague evoluções efêmeras antigas:
--   delete from public.evolutions
--   where user_id = '00000000-0000-0000-0000-000000000001'::uuid;

do $$
declare
  orphan_templates integer;
  orphan_evolutions integer;
begin
  select count(*) into orphan_templates
  from public.templates t
  where not exists (select 1 from auth.users u where u.id = t.user_id);

  select count(*) into orphan_evolutions
  from public.evolutions e
  where not exists (select 1 from auth.users u where u.id = e.user_id);

  if orphan_templates > 0 or orphan_evolutions > 0 then
    raise exception
      'Abortado: existem registros sem usuário válido em auth.users (templates=%, evolutions=%). Remapeie ou apague-os antes de restaurar as FKs.',
      orphan_templates,
      orphan_evolutions;
  end if;
end $$;

-- ============================================================================
-- 2. Restaurar integridade referencial (auth.users) e remover UUID default fixo
-- ============================================================================
alter table public.templates
  alter column user_id drop default;

alter table public.evolutions
  alter column user_id drop default;

alter table public.templates
  drop constraint if exists templates_user_id_fkey;
alter table public.templates
  add constraint templates_user_id_fkey
  foreign key (user_id) references auth.users(id) on delete cascade;

alter table public.evolutions
  drop constraint if exists evolutions_user_id_fkey;
alter table public.evolutions
  add constraint evolutions_user_id_fkey
  foreign key (user_id) references auth.users(id) on delete cascade;

-- ============================================================================
-- 3. Hardening da trigger set_updated_at (search_path vazio)
-- ============================================================================
create or replace function public.set_updated_at()
returns trigger
language plpgsql
security invoker
set search_path = ''
as $$
begin
  new.updated_at = pg_catalog.now();
  return new;
end;
$$;

-- ============================================================================
-- 4. Privilégios mínimos + Row Level Security (RLS) estrito por usuário
-- ============================================================================
revoke all on table public.templates, public.evolutions from public, anon;
grant select, insert, update, delete on table public.templates, public.evolutions to authenticated;

alter table public.templates enable row level security;
alter table public.evolutions enable row level security;

-- Remove policies antigas (incluindo `for all` sem `TO authenticated`)
drop policy if exists "templates_owner_all" on public.templates;
drop policy if exists "templates_select_own" on public.templates;
drop policy if exists "templates_insert_own" on public.templates;
drop policy if exists "templates_update_own" on public.templates;
drop policy if exists "templates_delete_own" on public.templates;

create policy "templates_select_own"
  on public.templates
  for select
  to authenticated
  using ((select auth.uid()) = user_id);

create policy "templates_insert_own"
  on public.templates
  for insert
  to authenticated
  with check ((select auth.uid()) = user_id);

create policy "templates_update_own"
  on public.templates
  for update
  to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

create policy "templates_delete_own"
  on public.templates
  for delete
  to authenticated
  using ((select auth.uid()) = user_id);

drop policy if exists "evolutions_owner_all" on public.evolutions;
drop policy if exists "evolutions_select_own" on public.evolutions;
drop policy if exists "evolutions_insert_own" on public.evolutions;
drop policy if exists "evolutions_update_own" on public.evolutions;
drop policy if exists "evolutions_delete_own" on public.evolutions;

create policy "evolutions_select_own"
  on public.evolutions
  for select
  to authenticated
  using ((select auth.uid()) = user_id);

create policy "evolutions_insert_own"
  on public.evolutions
  for insert
  to authenticated
  with check ((select auth.uid()) = user_id);

create policy "evolutions_update_own"
  on public.evolutions
  for update
  to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

create policy "evolutions_delete_own"
  on public.evolutions
  for delete
  to authenticated
  using ((select auth.uid()) = user_id);

-- ============================================================================
-- 5. Hardening de purge_expired_evolutions()
--    Converte de SECURITY DEFINER para SECURITY INVOKER (respeita RLS) e revoga
--    EXECUTE de PUBLIC e anon. A limpeza global em 24h fica no pg_cron.
-- ============================================================================
create or replace function public.purge_expired_evolutions()
returns integer
language plpgsql
security invoker
set search_path = ''
as $$
declare
  deleted_count integer;
begin
  if auth.uid() is null then
    raise exception 'Unauthorized';
  end if;

  delete from public.evolutions
  where expires_at <= pg_catalog.now()
    and user_id = (select auth.uid());

  get diagnostics deleted_count = row_count;
  return deleted_count;
end;
$$;

revoke execute on function public.purge_expired_evolutions() from public, anon;
grant execute on function public.purge_expired_evolutions() to authenticated;

-- ============================================================================
-- 6. Consultas de verificação (rode após aplicar)
-- ============================================================================
-- select tablename, rowsecurity
-- from pg_tables
-- where schemaname = 'public' and tablename in ('templates', 'evolutions');
--
-- select tablename, policyname, cmd, roles
-- from pg_policies
-- where schemaname = 'public' and tablename in ('templates', 'evolutions')
-- order by tablename, cmd;
--
-- select proname, prosecdef, proconfig
-- from pg_proc p
-- join pg_namespace n on n.oid = p.pronamespace
-- where n.nspname = 'public' and p.proname in ('purge_expired_evolutions', 'set_updated_at');
