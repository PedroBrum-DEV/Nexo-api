# nexo-back · o que falta para o deploy

Legenda: ✅ pronto · ⬜ falta · ⚠️ pronto no código, nunca testado de verdade. Decisão tomada: **WhatsApp pelo canal não oficial (Evolution API/Baileys)**.

> Subir para testes agora: `DEPLOY-RENDER.md` (Supabase + Render). O front (Vercel) está no repositório `nexo-front`.

## Estado
✅ Conta e sessões (refresh, bloqueio após senhas erradas, recuperação por e-mail), agentes e versões, conversas, atendente humano, registros, estatísticas, avisos (app, e-mail, push), agenda e reuniões com link do Meet, calendário ICS, lembretes, webhooks de saída, planos e limites, exportar/apagar conta, backup, métricas, banco no Supabase. Mais de 440 testes ponta a ponta passam (`./run-tests.sh`).

⚠️ Só rodaram contra servidores falsos: Evolution API, Groq/Claude, transcrição de áudio, Expo push, Resend, Google Agenda/Meet, **Supabase real** e `docker-compose`.

## 1. Bloqueantes
- ⬜ **Supabase:** rodar `db/supabase/001_schema.sql`; chave secreta só no `.env`/painel do servidor; testar (conta → reiniciar → entrar). Plano pago ou `pg_dump` agendado (o gratuito pausa e não tem backup diário).
- ⬜ **Teste em staging** de ponta a ponta: cadastro → agente → cliente escreve → IA responde → agenda → aviso → reiniciar o servidor.
- ⬜ **Evolution API (WhatsApp real):** conectar por QR, receber/enviar, queda e reconexão; fixar a versão da imagem que funcionou (hoje `v2.2.3`). Até lá `WA_PROVIDER=simulated`.
- ⬜ **Configuração segura:** `CORS_ORIGINS` com o endereço do front (vazio libera qualquer origem); `ADMIN_TOKEN`, `JWT_SECRET`, `DATA_KEY` fortes (guarde a `DATA_KEY` em cofre).
- ⬜ **E-mail:** Resend com SPF, DKIM, DMARC e `MAIL_FROM` real. **Não existe confirmação de e-mail no cadastro**: lance por convite.
- ⬜ **IA:** `GROQ_API_KEY` (grátis, para testes) ou `ANTHROPIC_API_KEY` + `AI_PROVIDER=anthropic`.
- ⬜ **Google Meet (link novo por reunião):** projeto no Google Cloud, Calendar API, refresh token com escopo `calendar.events`, `GOOGLE_*` no servidor; testar reunião real (criar, remarcar, cancelar, convite por e-mail). Se o app Google ficar em "teste", o token expira em 7 dias. Plano B: `MEET_FALLBACK_LINK` ou sala fixa no agente. Limite: uma conta Google para todas as contas Nexo.
- ⬜ **Backup fora do servidor** e restauração testada uma vez (o backup local grava no mesmo disco).
- ⬜ **WhatsApp não oficial:** termos dizendo que o número pode ser bloqueado; orientar número dedicado e sem disparo em massa; alerta em `nexo_whatsapp_disconnects_total`.
- ⬜ **Jurídico (LGPD):** base legal, contratos (hospedagem, e-mail, IA), retenção, encarregado, canal do titular; busca de marca "Nexo" no INPI.

## 2. Limitações aceitas
- **Uma instância só:** o estado vive em memória e vai para o Supabase a cada ~0,4 s. Durante um deploy no Render, a instância antiga fica viva por segundos: evite publicar com clientes conversando.
- `DATA_KEY` criptografa só o arquivo local; no Supabase as mensagens ficam em texto (RLS + criptografia de disco).
- **Sem cobrança:** o plano muda à mão com `POST /api/admin/plan`.
- Um erro de gravação 400/409/422 descarta só a linha problemática e alerta (para um dado ruim não travar tudo).

## 3. Pequenos
- ⬜ O comentário do `deploy/Caddyfile` diz que o webhook do WhatsApp é interno, mas só `/metrics` é bloqueado (o webhook fica protegido por `x-webhook-secret`).
- ⬜ Monitor externo de uptime; `ALERT_WEBHOOK_URL`; coleta de `/metrics` com `METRICS_TOKEN`.

## 4. Depois do lançamento
Cobrança (Stripe/Asaas/Pagar.me), mais de uma instância (consultar o Postgres direto), vários usuários por empresa, OAuth do Google por conta, API oficial do WhatsApp.
