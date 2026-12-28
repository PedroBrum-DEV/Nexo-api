-- Radar: empresas sem site ou com site ultrapassado, pesquisa, protótipo e venda pelo WhatsApp.
-- Rode depois do 001_schema.sql, no SQL Editor do Supabase. Pode rodar de novo sem problema.

create table if not exists public.radar (                  -- configuração, buscas e descadastros de cada conta
  owner     text primary key references public.users (document) on delete cascade,
  config    jsonb not null,
  searches  jsonb,
  opt_outs  jsonb,                                         -- números que pediram para não receber mais mensagens
  sent_log  jsonb                                          -- horários dos primeiros contatos (limite diário)
);

create table if not exists public.prospects (              -- empresas achadas pelo Radar
  id            text primary key,
  owner         text not null references public.users (document) on delete cascade,
  search_id     text,
  place_id      text,
  name          text not null,
  nicho         text,
  cidade        text,
  bairro        text,
  address       text,
  phone         text,
  whatsapp      text,
  website       text,
  maps_url      text,
  primary_type  text,
  hours         text,
  rating        double precision,
  reviews       integer,
  in_bairro     boolean,
  site_status   text,
  site_score    integer,
  site_issues   jsonb,
  photos        jsonb,
  photos_at     bigint,
  summary       text,
  headline      text,
  subheadline   text,
  about         text,
  logo          text,
  color         text,
  instagram     text,
  facebook      text,
  email         text,
  services      jsonb,
  highlights    jsonb,
  researched_at bigint,
  slug          text,
  message       text,
  status        text not null,
  agent_id      text,
  conv_id       text,
  notes         text,
  error         text,
  created_at    bigint not null,
  updated_at    bigint,
  sent_at       bigint,
  replied_at    bigint,
  deal          jsonb,                                     -- negociação: melhor oferta feita pela IA de vendas e fechamento
  fit           jsonb                                      -- o quanto combina com o pedido da busca (bancos antigos: 004_radar_pedido.sql)
);
create index if not exists prospects_owner_idx on public.prospects (owner, created_at desc);
create unique index if not exists prospects_slug_idx on public.prospects (slug) where slug is not null;

alter table public.radar      enable row level security;
alter table public.prospects  enable row level security;
revoke all on public.radar, public.prospects from anon, authenticated;

create table if not exists public.radar_usage (            -- chamadas ao Google Places por mês, para ficar na cota gratuita
  key  text primary key,                                   -- ex.: 2026-12|text, 2026-12|photo, 2026-12|details
  n    integer not null
);
alter table public.radar_usage enable row level security;
revoke all on public.radar_usage from anon, authenticated;
