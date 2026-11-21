# Nexo API (Java 21, sem dependências)

Back-end do Nexo (repositório `nexo-back`), usado pelo app e pela versão web (repositório `nexo-front`): conta e login, agentes, WhatsApp, conversas com IA, registros para a equipe e estatísticas. Só usa o JDK (21 ou mais): não precisa de Maven nem de internet para compilar.

## Rodar

```bash
cp .env.example .env     # edite; depois: export $(grep -v '^#' .env | xargs)
./run.sh                 # compila e sobe em http://localhost:3000
./run-tests.sh           # mais de 440 verificações ponta a ponta + teste de carga (sobe o servidor de verdade)
```

Produção (API + HTTPS automático + WhatsApp): veja `deploy/` (Docker Compose + Caddy), `render.yaml` (Render) e `docs/RUNBOOK.md`. Documentação das rotas: `GET /openapi.json` (conferida por teste contra as rotas reais).

Aponte o front para ele: `EXPO_PUBLIC_API_URL=https://SUA-API` no repositório `nexo-front`. Em produção, ponha HTTPS na frente (Caddy, Nginx ou o balanceador) e defina `CORS_ORIGINS`.

## Variáveis

| Variável | Padrão | Para quê |
|---|---|---|
| `JWT_SECRET` | aleatório a cada início | **Defina** (32+ caracteres). Sem ele as sessões caem ao reiniciar. |
| `PORT` | 3000 | porta |
| `DATA_FILE` | `data/nexo.json` | arquivo do banco |
| `CORS_ORIGINS` | qualquer | origens do painel web, separadas por vírgula |
| `PUBLIC_URL` | `http://localhost:PORT` | endereço público; vira a URL do webhook do WhatsApp |
| `TRUST_PROXY` | false | `true` atrás de proxy (usa `X-Forwarded-For` para limitar tentativas por IP) |
| `TOKEN_TTL_DAYS` | 7 | validade da sessão |
| `TZ_NAME` | America/Sao_Paulo | fuso dos horários de agendamento |
| `MAX_AGENTS` | 20 | agentes por conta |
| `DEFAULT_PLAN` · `PLAN_CHANGE_MODE` · `ADMIN_TOKEN` · `PLANS_FILE` | basico · admin · vazio · plans.json embutido | Planos. `PLAN_CHANGE_MODE=admin`: só a equipe sobe o plano (`POST /api/admin/plan` com `x-admin-token`); reduzir é sempre permitido se o uso couber. `self`: o cliente sobe sozinho (só use com cobrança ligada). Limites e preços do `plans.json` são de EXEMPLO. Passar do limite de conversas **avisa, não bloqueia**. **Não há cobrança**: Pix/cartão/assinatura ainda precisam ser integrados. |
| `AI_PROVIDER` · `GROQ_API_KEY` · `GROQ_MODEL` · `GROQ_VISION_MODEL` | vazio · vazio · llama-3.3-70b-versatile · llama-4-scout | IA gratuita para começar (Groq). `AI_PROVIDER` = groq, anthropic ou rules; vazio usa a primeira chave existente. **Os nomes de modelo vêm de memória: confirme no console do Groq.** Troca para o Claude pago = definir `ANTHROPIC_API_KEY` e `AI_PROVIDER=anthropic`. |
| `ANTHROPIC_API_KEY` · `ANTHROPIC_MODEL` | vazio · claude-sonnet-5-5 | IA de verdade. Sem a chave, um respondedor simples por regras |
| `RESEND_API_KEY` · `MAIL_FROM` | vazio | e-mails (código de recuperação, aviso de troca de senha). Sem a chave, saem no console |
| `DATA_KEY` | vazio | **Recomendado em produção.** Frase (16+) que criptografa o banco e os backups (AES-256-GCM) |
| `BACKUP_DIR` · `BACKUP_EVERY_MIN` · `BACKUP_KEEP` | `data/backups` · 360 · 28 | backup automático (só se algo mudou) |
| `METRICS_TOKEN` | vazio | liga `GET /metrics` (Prometheus), com este Bearer |
| `ALERT_WEBHOOK_URL` | vazio | Slack/Discord/Teams: erro 500 e falha de backup |
| `LOG_FORMAT` | texto | `json` para logs estruturados |
| `MONTHLY_AI_TOKEN_LIMIT` | 0 (sem limite) | tokens de IA por conta por mês; 80% avisa, 100% passa as conversas para a equipe |
| `AI_MAX_CONCURRENT` · `AI_MAX_PER_ACCOUNT` | 8 · 3 | respostas de IA ao mesmo tempo |
| `AI_PRICE_IN_PER_MTOK` · `AI_PRICE_OUT_PER_MTOK` | 0 | preços por milhão de tokens, para estimar o custo em `/api/usage` |
| `CONTACT_MAX_PER_10MIN` | 30 | mensagens por contato do WhatsApp; acima, ignora (com um aviso) |
| `TRANSCRIBE_URL` · `TRANSCRIBE_KEY` · `TRANSCRIBE_MODEL` | vazio · · whisper-1 | transcrição de áudio (API no formato da OpenAI) |
| `EXPO_PUSH_URL` | do Expo | push para o app |
| `ALLOW_PRIVATE_WEBHOOKS` | false | só para desenvolvimento: libera webhooks de saída para a rede interna |
| `WA_PROVIDER` | `simulated` | `simulated` ou `evolution` |
| `EVOLUTION_URL` · `EVOLUTION_KEY` | vazio | Evolution API (quando `WA_PROVIDER=evolution`) |

## Rotas

Erros vêm como `{ "error": "mensagem em português" }`. Rotas com 🔒 pedem `Authorization: Bearer <token>`.

| Rota | O que faz |
|---|---|
| `GET /health` · `GET /api/areas` | saúde · áreas de trabalho (vendas, agendamento…) |
| `POST /api/auth/register` · `login` | cria conta (CPF/CNPJ, nome, **e-mail**, nascimento 18+, senha) · entra; bloqueia a conta 15 min após 5 erros |
| 🔒 `POST /api/auth/refresh` · `GET /api/me` | renova o token · dados da conta |
| 🔒 `PUT /api/auth/password` | troca a senha (atual errada = **403**); derruba as outras sessões e avisa por e-mail |
| `POST /api/auth/forgot` · `forgot/verify` · `reset` | recuperação **por e-mail**: código de 6 números (10 min, 5 tentativas) → token de uso único → nova senha |
| 🔒 `GET /api/auth/sessions` · `DELETE …/:id` · `POST …/revoke-others` · `…/revoke-all` | aparelhos conectados |
| 🔒 `DELETE /api/auth/account` · `GET /api/account/export` | apagar a conta e todos os dados · exportar (LGPD) |
| 🔒 `PUT/DELETE /api/auth/avatar` · `GET/PUT /api/me/onboarding` | foto/avatar · progresso dos primeiros passos |
| 🔒 `GET/POST /api/agents` · `PUT/DELETE /api/agents/:id` | agentes |
| 🔒 `POST /api/agents/:id/connect` · `GET …/connection` · `POST …/disconnect` · `POST …/status` | WhatsApp (QR, estado, pausar/iniciar) |
| 🔒 `GET /api/agents/:id/versions` · `POST …/versions/:vid/restore` | histórico das instruções |
| 🔒 `POST /api/chat` | testar o agente: `{ tenantId, conversationId, message }` → `{ parts }` |
| 🔒 `POST /api/agents/:id/simulate-incoming` | simula um cliente escrevendo pelo WhatsApp: `{ from, name, text }` |
| 🔒 `GET /api/agents/:id/conversations` · `GET /api/conversations/:id` | conversas (resultado, última mensagem) e mensagens com as ações da IA |
| 🔒 `GET /api/requests?status=` · `PATCH /api/requests/:id` | registros para a equipe (perguntas sem resposta, reclamações, pedidos) |
| 🔒 `GET /api/stats/weekly?weeks=8` | agendados/remarcados/cancelados por dia, conversas, serviços e procura por faixa |
| 🔒 `POST /api/conversations/:id/handoff` · `…/reply` | assumir a conversa (o agente pausa) e responder como atendente |
| 🔒 `GET /api/conversations?q=&outcome=&handoff=&from=&to=` | busca em todos os agentes (sem acento; nome, telefone e texto) |
| 🔒 `GET /api/export/{conversations,appointments,leads,requests}.csv` | CSV para Excel (`;`, UTF-8 com BOM, protegido contra fórmulas) |
| 🔒 `GET /api/notifications` · `POST …/read` · `GET/PUT /api/me/notifications` · `POST/DELETE /api/me/push-token` | avisos no app, por e-mail e push |
| 🔒 `GET /api/calendar/ics-link` · `POST …/rotate` · público `GET /calendar/TOKEN.ics` | agenda assinável no Google Agenda, Outlook e Apple |
| 🔒 `GET/PUT /api/integrations/webhook` · `POST …/rotate-secret` · `…/test` | webhook de saída para CRM, assinado com HMAC-SHA256 (`X-Nexo-Signature`); eventos: `appointment.booked/rescheduled/cancelled/confirmed`, `lead.saved`, `request.created`, `handoff.requested` |
| 🔒 `GET /api/usage` | consumo de IA do mês, limite e custo estimado |
| `GET /health/ready` · `GET /metrics` · `GET /openapi.json` | prontidão, métricas, documentação |
| `POST /webhook/whatsapp/:agentId` | entrada do WhatsApp (Evolution); exige o cabeçalho `x-webhook-secret` do agente |

## O que mais o agente faz

- **Feriados e exceções**: o agente não oferece horário em feriado nacional (Carnaval, Sexta-feira Santa e Corpus Christi incluídos; `closeHolidays`), nem em dias marcados como fechados, e aceita horário especial por dia (`exceptions`). Feriado estadual ou municipal: cadastre como exceção.
- **Lembretes**: `reminders.hoursBefore` horas antes (padrão 24), o cliente recebe o lembrete pelo WhatsApp e responde 1 (confirma) ou 2 (cancela), sem gastar IA.
- **Atendente humano**: a IA chama uma pessoa (`request_human`) quando o cliente pede ou o assunto foge; o dono é avisado (app, e-mail, push) e responde pelo painel; enquanto isso o agente não responde naquela conversa.
- **Áudio e foto**: o áudio vira texto (precisa de `TRANSCRIBE_URL`); a foto vai ao Claude. Sem transcrição, o agente pede que o cliente escreva.
- **Vigia**: se o WhatsApp de um agente cair, ele pausa e o dono é avisado (reler o QR é necessário).

## Como funciona

- **Isolamento**: todo dado carrega o dono (`owner` = documento da conta). Agente, conversa ou registro de outra conta responde **404**, igual a "não existe". Há testes para isso.
- **Senhas**: PBKDF2-HMAC-SHA256 (600 000 voltas). Token HS256 ligado a uma sessão no servidor; revogar a sessão invalida o token na hora.
- **IA**: com `ANTHROPIC_API_KEY`, o Claude recebe as instruções do negócio, as regras da área e **só as ferramentas da área** (`check_availability`, `book_appointment`, `reschedule_appointment`, `cancel_appointment`, `save_lead`, `log_request`, `generate_document`…). As ferramentas rodam no servidor, sempre dentro da conta e do agente; horário ocupado nunca é duplicado.
- **WhatsApp**: `simulated` (padrão) gera um QR ilustrativo e "abre" a conexão após `WA_SIM_OPEN_SECONDS`; serve para desenvolver e testar tudo. `evolution` usa a Evolution API; o webhook ignora grupos, mensagens próprias, números da lista de ignorados, agente pausado e mensagens repetidas.
- **Banco**: um arquivo JSON com gravação atômica, criptografado com `DATA_KEY`, com backup automático e restauração (`Restore`, `Rekey`). **Só serve para uma instância.** Várias instâncias ou muito volume exigem PostgreSQL, que **não foi implementado**: aqui não há servidor nem driver para testar, e trocar o armazenamento sem testar seria arriscar os dados.
- **Carga**: `LoadTest` (parte do `run-tests.sh`) simula 30 contas, rajadas na mesma conversa e disputa pelo mesmo horário. Ele achou um travamento real com threads virtuais (`synchronized` esperando um lock), já corrigido.

## O que NÃO foi testado de verdade

- **Evolution API**, a chamada ao **Claude real**, a **transcrição**, o **push do Expo** e o `docker-compose` foram escritos pela documentação; os testes usam servidores falsos no lugar deles. Teste cada um com uma conta sua antes de publicar.
- **Integração direta com Google Agenda** (login OAuth) não existe; use o link ICS (`/api/calendar/ics-link`). **CRM**: via webhook de saída.
- **Várias instâncias / PostgreSQL**: não implementado.
- **E-mail** (Resend): só o modo console foi exercitado.
- Não há confirmação de e-mail no cadastro.
- Áudio e imagem no WhatsApp: o agente pede que o cliente escreva.


## Reuniões por vídeo e agenda

- A IA ganha a ferramenta `schedule_meeting` (em agentes com horários e `meetings.enabled`, que é o padrão). Ela reserva o horário, cria o link e devolve ao cliente dia, horário e link; o servidor garante que o link seja enviado mesmo se o modelo esquecer, e troca/remove links de Meet que não vieram da ferramenta.
- Link: Google Agenda (`GOOGLE_*`, um Meet novo por reunião, convite por e-mail se o cliente informar) → sala fixa do agente (`meetings.link`) → `MEET_FALLBACK_LINK` → sem link (a IA avisa que chega depois e o dono recebe o aviso "Reunião sem link").
- `GET /api/appointments` alimenta a tela Agenda; lembretes pelo WhatsApp e o feed ICS levam o link.
- O tom é natural, mas a IA nunca nega ser uma assistente virtual se o cliente perguntar com sinceridade.
- Limite atual: uma única conta Google (a do servidor) para todas as contas Nexo. Para cada cliente usar o próprio Google, falta o fluxo OAuth por conta.


## Banco no Supabase

- `db/supabase/001_schema.sql` cria as 14 tabelas (RLS ligado, sem políticas: só o backend, com a chave secreta, acessa).
- Com `SUPABASE_URL` e `SUPABASE_SERVICE_KEY`, `SupabaseStore` carrega tudo na partida e, a cada ~0,4 s, envia só o que mudou (upsert), as mensagens novas e as apagadas, pela API REST (sem biblioteca). O estado segue em memória: **uma instância só**.
- Supabase vazio + `DATA_FILE` existente = importa o arquivo na primeira partida.
- Se o Supabase cair, o servidor tenta de novo com espera crescente e alerta; `/health/ready` fica falso após 5 falhas seguidas. Uma queda do servidor perde no máximo o que ainda não foi enviado (menos de 1 s); o desligamento normal envia tudo.
- `DATA_KEY` criptografa só o arquivo local. No Supabase, mensagens e dados ficam em texto (senhas continuam só como hash), protegidos pelo RLS e pela criptografia de disco do Supabase.
- Testes: `SupabaseTest` usa um PostgREST falso que lê o SQL e recusa coluna inexistente, NOT NULL, chave estrangeira e `check`.
