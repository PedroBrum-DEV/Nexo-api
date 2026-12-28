-- Libera contas criadas só com e-mail (type = 'email').
-- Rode no SQL Editor do Supabase ANTES de abrir o cadastro (SIGNUP_OPEN=true). Pode rodar de novo sem problema.
alter table public.users drop constraint if exists users_type_check;
alter table public.users add constraint users_type_check check (type in ('cpf', 'cnpj', 'email'));
