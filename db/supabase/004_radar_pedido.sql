-- Radar por pedido: guarda o quanto cada empresa combina com o que você pediu e o que será oferecido a ela.
-- Rode no SQL Editor do Supabase. Pode rodar de novo sem problema.
alter table public.prospects add column if not exists fit jsonb;
