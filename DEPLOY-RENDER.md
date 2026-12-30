# Subir o nexo-back para testes (Supabase + Render)

Ordem: **Supabase → Render → (front na Vercel, repositório `nexo-front`) → voltar ao Render para o CORS.**

## 1. Supabase (10 min)
1. SQL Editor → cole `db/supabase/001_schema.sql` → Run.
2. Settings → API Keys → copie a chave **secreta** (`service_role`). Ela só vai para o Render, nunca para o front ou o Git.
3. Anote a região do projeto e use a mesma (ou a mais perto) no Render.

## 2. Render (15 min)
1. Crie uma API key grátis na Groq (console.groq.com).
2. Render → **New → Blueprint** → este repositório. Ele lê o `render.yaml` e cria `nexo-api`.
3. Preencha: `SUPABASE_URL` = `https://vhsrsptpuqazetqknshh.supabase.co`, `SUPABASE_SERVICE_KEY`, `GROQ_API_KEY`. Deixe `CORS_ORIGINS` em branco por enquanto. `RESEND_API_KEY` e `MAIL_FROM` são opcionais (sem eles o código de recuperação de senha só aparece nos logs).
4. Depois do deploy: `https://SEU-SERVICO.onrender.com/health` → `{"ok":true}`; `/health/ready` → `"ia":"groq"` (se vier `"regras"`, a `GROQ_API_KEY` está vazia ou errada). Nos logs: `banco: Supabase https://vhsr...`.
5. Copie `DATA_KEY` e `ADMIN_TOKEN` (gerados pelo Render) para um cofre de senhas.

## 3. Depois de publicar o front
Render → nexo-api → Environment → `CORS_ORIGINS` = endereço da Vercel (https, **sem barra no fim**). Salve (reinicia). Domínio próprio: separe por vírgula. Previews da Vercel têm outro endereço e não funcionam até serem listados.

## Variáveis (resumo)
| Variável | Origem |
|---|---|
| `JWT_SECRET`, `DATA_KEY`, `ADMIN_TOKEN`, `METRICS_TOKEN` | geradas pelo Render |
| `SUPABASE_URL`, `SUPABASE_SERVICE_KEY` | Supabase (a chave é secreta) |
| `GROQ_API_KEY` | Groq (secreta) |
| `CORS_ORIGINS` | endereço da Vercel |
| `RESEND_API_KEY`, `MAIL_FROM` | opcionais |
| `MEET_FALLBACK_LINK` ou `GOOGLE_*` | opcionais (link de reunião) |
| `SIGNUP_PLAN`, `BILLING_ASAAS_KEY`, `BILLING_WEBHOOK_TOKEN`, `BILLING_EMAIL` | planos (veja o RUNBOOK) |
| `WA_PROVIDER` | `simulated` (padrão do teste); `evolution` + `EVOLUTION_URL` + `EVOLUTION_KEY` depois |

## Neste modo de teste não há
WhatsApp real (`simulated`), link novo do Meet (sem `GOOGLE_*`, a reunião fica "sem link" e você recebe o aviso), push no celular. Plano starter (US$ 7/mês): o gratuito dorme após 15 min. Trocar o plano de um tester: `POST /api/admin/plan` com o `ADMIN_TOKEN`.
