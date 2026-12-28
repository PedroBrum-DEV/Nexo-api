-- Íris (assistente fixa): conversas e documentos. Agenda: reuniões marcadas pelo usuário ou pela Íris.
-- Rode no SQL Editor do Supabase. Pode rodar de novo sem problema.
create table if not exists public.iris_chats (
  id           text primary key,                            -- dono|empresa (ou dono|geral)
  owner        text not null references public.users (document) on delete cascade,
  prospect_id  text,
  msgs         jsonb not null default '[]',
  updated_at   bigint not null default 0
);
create index if not exists iris_chats_owner_idx on public.iris_chats (owner, updated_at desc);

create table if not exists public.iris_docs (
  id           text primary key,
  owner        text not null references public.users (document) on delete cascade,
  prospect_id  text,
  source_id    text,                                        -- documento que serviu de modelo
  title        text not null,
  kind         text not null check (kind in ('modelo', 'documento')),
  content      text not null,
  file         text,                                        -- Word original em base64
  changes      jsonb not null default '[]',
  at           bigint not null,
  updated_at   bigint not null default 0
);
create index if not exists iris_docs_owner_idx on public.iris_docs (owner, updated_at desc);

create table if not exists public.meetings (
  id           text primary key,
  owner        text not null references public.users (document) on delete cascade,
  prospect_id  text,
  title        text not null,
  place        text,
  notes        text,
  status       text not null default 'marcada' check (status in ('marcada', 'cancelada')),
  start_at     bigint not null,
  dur_min      integer not null default 60,
  created_at   bigint not null,
  updated_at   bigint not null default 0
);
create index if not exists meetings_owner_idx on public.meetings (owner, start_at);

alter table public.iris_chats enable row level security;
alter table public.iris_docs  enable row level security;
alter table public.meetings   enable row level security;
revoke all on public.iris_chats, public.iris_docs, public.meetings from anon, authenticated;
