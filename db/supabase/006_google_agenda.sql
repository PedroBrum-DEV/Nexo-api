-- Google Agenda: a ligação de cada conta. O acesso (token) é gravado criptografado pelo servidor.
-- Rode no SQL Editor do Supabase. Pode rodar de novo sem problema.
create table if not exists public.google_links (
  owner        text primary key references public.users (document) on delete cascade,
  email        text,
  token        text not null,                               -- criptografado (AES-GCM)
  broken       boolean not null default false,              -- o Google pediu para conectar de novo
  at           bigint not null
);
alter table public.google_links enable row level security;
revoke all on public.google_links from anon, authenticated;
