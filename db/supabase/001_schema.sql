-- Nexo · esquema do banco para o Supabase (PostgreSQL)
-- Espelha o que o backend guarda hoje no arquivo JSON (Db.State / Models.java).
-- Como usar: Supabase > SQL Editor > cole este arquivo inteiro > Run. Pode rodar de novo sem estragar nada.
--
-- Convenções
--  * Colunas terminadas em _at guardam milissegundos desde 1970 (bigint), igual ao backend Java.
--  * Todas as tabelas têm RLS LIGADO e NENHUMA política: o app/navegador (chave anon) não lê nada.
--    Só o backend, com a chave service_role (ou a conexão direta do Postgres), acessa os dados.
--    NUNCA coloque a service_role no app, no painel web ou em variável EXPO_PUBLIC_*.
--  * Apagar a conta (LGPD) = delete from users where document = '...': tudo da conta some em cascata.

-- ---------------------------------------------------------------- conta
create table if not exists public.users (
  document        text primary key,                       -- CPF, CNPJ ou, na conta só com e-mail, um identificador interno (U...)
  type            text not null check (type in ('cpf', 'cnpj', 'email')),
  name            text not null,
  email           text not null,
  company         text,
  birth_date      text,                                   -- AAAA-MM-DD
  hash            text not null,                          -- pbkdf2$iterações$sal$hash (nunca a senha)
  created_at      bigint not null,
  failed_logins   int  not null default 0,
  locked_until    bigint not null default 0,
  avatar          jsonb,                                  -- { kind, uri, id }
  onboarding      jsonb not null default '{"dismissed": false, "tested": {}}',
  notify          jsonb not null default '{"email": true, "push": true}',
  push_tokens     jsonb not null default '[]',
  ics_token       text,                                   -- segredo do link do calendário
  hook_url        text,                                   -- webhook de saída para CRM
  hook_secret     text,
  hook_last       text,
  hook_last_at    bigint not null default 0,
  usage           jsonb not null default '{}',            -- consumo de IA do mês
  plan            text,                                   -- null = plano padrão
  plan_since      bigint not null default 0,
  plan_history    jsonb not null default '[]',
  plan_alerts     jsonb not null default '{}'
);
create unique index if not exists users_email_key on public.users (lower(email));
create unique index if not exists users_ics_token_key on public.users (ics_token) where ics_token is not null;

create table if not exists public.sessions (
  id          text primary key,
  document    text not null references public.users (document) on delete cascade,
  device      text,
  created_at  bigint not null,
  last_seen   bigint not null,
  expires_at  bigint not null
);
create index if not exists sessions_document_idx on public.sessions (document);
create index if not exists sessions_expires_idx on public.sessions (expires_at);

create table if not exists public.resets (                -- recuperação de senha (um pedido por conta)
  document    text primary key references public.users (document) on delete cascade,
  salt        text,
  code_hash   text,
  token_hash  text,
  expires     bigint not null,
  tries       int not null default 0
);

-- ---------------------------------------------------------------- agentes
create table if not exists public.agents (
  id              text primary key,
  owner           text not null references public.users (document) on delete cascade,
  name            text not null,
  role            text,                                   -- função na empresa, definida na criação
  company         text,
  area            text not null,                          -- vendas, agendamento, suporte, leads, documentos, personalizado
  prompt          text not null,
  contact         text,
  status          text not null default 'draft' check (status in ('draft', 'active', 'paused')),
  connection      text not null default 'close' check (connection in ('close', 'connecting', 'open')),
  phone           text,
  instance        text,                                   -- nome da instância no provedor de WhatsApp
  webhook_secret  text,
  slots           jsonb,                                  -- { days, start, end, step }
  close_holidays  boolean not null default true,
  exceptions      jsonb not null default '[]',
  reminders       jsonb not null default '{"enabled": true, "hoursBefore": 24}',
  meetings        jsonb not null default '{"enabled": true}',   -- { enabled, link }
  ignore_numbers  jsonb not null default '[]',
  created_at      bigint not null,
  updated_at      bigint not null,
  connecting_at   bigint not null default 0
);
create index if not exists agents_owner_idx on public.agents (owner);

create table if not exists public.versions (              -- histórico das instruções do agente
  id        text primary key,
  agent_id  text not null references public.agents (id) on delete cascade,
  owner     text not null references public.users (document) on delete cascade,
  text      text not null,
  note      text,
  at        bigint not null
);
create index if not exists versions_agent_idx on public.versions (agent_id, at);

-- ---------------------------------------------------------------- conversas
create table if not exists public.conversations (
  id              text primary key,
  key             text not null,                          -- ex.: wa:5511999990000
  agent_id        text not null references public.agents (id) on delete cascade,
  owner           text not null references public.users (document) on delete cascade,
  contact         text,
  name            text,
  channel         text not null check (channel in ('whatsapp', 'teste')),
  outcome         text not null default 'andamento' check (outcome in ('andamento', 'agendou', 'registro', 'resolvida')),
  started_at      bigint not null,
  updated_at      bigint not null,
  handoff         boolean not null default false,         -- atendente humano assumiu
  awaiting_human  boolean not null default false,
  unique (agent_id, key)
);
create index if not exists conversations_owner_idx on public.conversations (owner, updated_at desc);

create table if not exists public.messages (               -- uma linha por mensagem (no JSON era uma lista dentro da conversa)
  id       bigint generated always as identity primary key,
  conv_id  text not null references public.conversations (id) on delete cascade,
  at       bigint not null,
  who      text not null check (who in ('c', 's', 'h')),  -- c = cliente, s = agente, h = atendente humano
  text     text not null,
  note     jsonb                                          -- ação da IA: [rótulo, detalhe, quantidade?]
);
create index if not exists messages_conv_idx on public.messages (conv_id, at, id);

-- ---------------------------------------------------------------- o que a IA registra
create table if not exists public.requests (               -- registros para a equipe decidir
  id          text primary key,
  owner       text not null references public.users (document) on delete cascade,
  agent_id    text not null references public.agents (id) on delete cascade,
  conv        text,
  kind        text not null check (kind in ('pergunta', 'reclamacao', 'pedido')),
  title       text not null,
  text        text,
  status      text not null default 'open' check (status in ('open', 'done')),
  key         text,                                       -- agrupa pedidos iguais
  n           int not null default 1,
  created_at  bigint not null,
  updated_at  bigint not null
);
create index if not exists requests_owner_idx on public.requests (owner, status);

create table if not exists public.appts (                  -- agenda: atendimentos e reuniões
  id           text primary key,
  owner        text not null references public.users (document) on delete cascade,
  agent_id     text not null references public.agents (id) on delete cascade,
  conv         text,
  name         text,
  service      text,
  status       text not null default 'booked' check (status in ('booked', 'cancelled')),
  start_at     bigint not null,
  created_at   bigint not null,
  reminded_at  bigint not null default 0,
  confirm      text check (confirm in ('pending', 'yes')),
  kind         text check (kind in ('atendimento', 'reuniao')),   -- null = atendimento
  meet_url     text,                                      -- link da videochamada
  event_id     text,                                      -- evento no Google Agenda
  topic        text,
  email        text,
  phone        text,
  dur_min      int not null default 0                     -- 0 = usa a duração dos horários do agente
);
create index if not exists appts_owner_start_idx on public.appts (owner, start_at);
create index if not exists appts_agent_start_idx on public.appts (agent_id, start_at) where status = 'booked';

create table if not exists public.leads (
  id           text primary key,
  owner        text not null references public.users (document) on delete cascade,
  agent_id     text not null references public.agents (id) on delete cascade,
  conv         text,
  name         text,
  interest     text,
  temperature  text check (temperature in ('frio', 'morno', 'quente')),
  notes        text,
  at           bigint not null
);
create index if not exists leads_owner_idx on public.leads (owner, at desc);

create table if not exists public.docs (                   -- propostas, contratos e planilhas geradas
  id        text primary key,
  owner     text not null references public.users (document) on delete cascade,
  agent_id  text not null references public.agents (id) on delete cascade,
  conv      text,
  title     text not null,
  content   text not null,
  at        bigint not null
);
create index if not exists docs_owner_idx on public.docs (owner, at desc);

-- ---------------------------------------------------------------- estatísticas e avisos
create table if not exists public.events (                 -- base das estatísticas semanais
  id        bigint generated always as identity primary key,
  type      text not null,                                -- booked | rescheduled | cancelled | confirmed
  owner     text not null references public.users (document) on delete cascade,
  agent_id  text,
  service   text,
  at        bigint not null,                              -- quando aconteceu
  "when"    bigint                                        -- horário do atendimento marcado
);
create index if not exists events_owner_idx on public.events (owner, at);

create table if not exists public.notifications (
  id     text primary key,
  owner  text not null references public.users (document) on delete cascade,
  type   text not null,
  title  text not null,
  text   text,
  ref    text,
  at     bigint not null,
  read   boolean not null default false
);
create index if not exists notifications_owner_idx on public.notifications (owner, at desc);
create index if not exists notifications_unread_idx on public.notifications (owner) where read = false;

create table if not exists public.wa_seen (                -- ids de mensagens do WhatsApp já tratadas (evita responder duas vezes)
  id  text primary key,
  at  bigint not null
);
create index if not exists wa_seen_at_idx on public.wa_seen (at);

-- ---------------------------------------------------------------- segurança: RLS ligado, sem políticas
alter table public.users          enable row level security;
alter table public.sessions       enable row level security;
alter table public.resets         enable row level security;
alter table public.agents         enable row level security;
alter table public.versions       enable row level security;
alter table public.conversations  enable row level security;
alter table public.messages       enable row level security;
alter table public.requests       enable row level security;
alter table public.appts          enable row level security;
alter table public.leads          enable row level security;
alter table public.docs           enable row level security;
alter table public.events         enable row level security;
alter table public.notifications  enable row level security;
alter table public.wa_seen        enable row level security;

-- garante que os papéis públicos do Supabase não tenham acesso direto às tabelas
revoke all on all tables in schema public from anon, authenticated;
