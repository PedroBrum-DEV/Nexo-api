# Nexo API (Java 21, sem dependências)

Back-end do Nexo (repositório `nexo-back`), usado pelo app e pela versão web (repositório `nexo-front`): conta e login, agentes, WhatsApp, conversas com IA, registros para a equipe e estatísticas. Só usa o JDK (21 ou mais): não precisa de Maven nem de internet para compilar.

## Rodar

```bash
cp .env.example .env     # edite; depois: export $(grep -v '^#' .env | xargs)
./run.sh                 # compila e sobe em http://localhost:3000
./run-tests.sh           # mais de 540 verificações ponta a ponta + teste de carga (sobe o servidor de verdade)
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
| `SIGNUP_PLAN` · `DEFAULT_PLAN` · `PLAN_CHANGE_MODE` · `ADMIN_TOKEN` · `PLANS_FILE` | free · basico · admin · vazio · plans.json embutido | Planos. Conta nova começa no `SIGNUP_PLAN`; `DEFAULT_PLAN` vale para as contas antigas. Sem cobrança ligada, `admin` manda o upgrade para a equipe e `self` libera na hora. Veja o RUNBOOK. |
| `BILLING_ASAAS_KEY` · `BILLING_WEBHOOK_TOKEN` · `BILLING_EMAIL` | vazio | Cobrança dos planos do Nexo pelo Asaas (separada da `ASAAS_API_KEY`) e quem recebe os pedidos de upgrade. |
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
| `GOOGLE_PLACES_API_KEY` | vazio | **Radar**: busca de empresas no Google Places (Text Search, API nova). Ative a "Places API (New)" no Google Cloud. Sem a chave, o Radar roda **simulado** (empresas fictícias). |
| `GOOGLE_CLIENT_ID` · `GOOGLE_CLIENT_SECRET` | vazio | **Agenda**: cada pessoa conecta o próprio Google Agenda. Cliente OAuth do tipo "Aplicativo da Web", com `https://SEU-SITE/google` como URI de redirecionamento e a Google Calendar API ativada. Rode `db/supabase/006_google_agenda.sql`. |
| `GOOGLE_FREE_TEXT` · `GOOGLE_FREE_PHOTOS` · `GOOGLE_FREE_DETAILS` | 900 · 900 · 4500 | Teto mensal de chamadas ao Google, **abaixo da cota gratuita** (1.000 · 1.000 · 5.000). Chegou no teto, o Radar para de chamar o Google até o dia 1º. `0` = sem teto (pode gerar cobrança). Veja "Google Places sem custo" abaixo |
| `ASAAS_API_KEY` · `ASAAS_WEBHOOK_TOKEN` | vazio | Cobrança por boleto/Pix com baixa automática (Asaas). Chave `$aact_hmlg_…` = sandbox. `ASAAS_BASE_URL` só para testes |
| `SIGNUP_OPEN` | true | `false` = painel particular: só a primeira conta (e as de `RADAR_ACCOUNTS`) pode se cadastrar |
| `RADAR_PROVIDER` | vazio | `openstreetmap` (**grátis, sem chave e sem cartão**), `google` ou `simulated`; vazio = google se houver a chave, senão simulado |
| `OSM_OVERPASS_URL` · `OSM_NOMINATIM_URL` | servidores públicos | Servidores do OpenStreetMap (Overpass separados por vírgula: se um estiver ocupado, tenta o próximo) |
| `RADAR_ACCOUNTS` | vazio (todas) | CPF/CNPJ (só números, separados por vírgula) das contas que usam o Radar. **Defina em produção**: sem isso, todo cliente do Nexo vê o Radar |

## Rotas

Erros vêm como `{ "error": "mensagem em português" }`. Rotas com 🔒 pedem `Authorization: Bearer <token>`.

| Rota | O que faz |
|---|---|
| `GET /health` · `GET /api/areas` | saúde · áreas de trabalho (vendas, agendamento…) |
| `GET /api/signup` | diz se aceita contas novas |
| `POST /api/auth/register` · `login` | cria conta (CPF/CNPJ, nome, **e-mail**, nascimento 18+, senha; ou `type=email`: só nome, e-mail e senha, precisa da migração `003_conta_email.sql`) · entra com CPF, CNPJ ou e-mail; bloqueia a conta 15 min após 5 erros |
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

## Íris, documentos e agenda

A Íris é a IA fixa do app (`Iris.java`). Ela só mexe em dados da própria conta e não envia nada para fora: quem manda a mensagem é a pessoa, pelo WhatsApp dela.

| Rota | O que faz |
| --- | --- |
| `GET/POST/DELETE /api/iris/chat` | conversa geral ou de uma empresa (`?empresa=`, `companyId`). O POST responde 202 e a resposta chega no GET (`working`) |
| `GET/POST /api/iris/docs`, `GET/DELETE /api/iris/docs/:id`, `GET .../docx` | documentos: Word (.docx) ou texto, até 2 MB. PDF é recusado com a orientação de salvar como .docx |
| `GET/POST /api/meetings`, `PUT/DELETE /api/meetings/:id` | reuniões da pessoa; também saem no link `.ics` (`GET /api/calendar/ics-link`) com lembrete de 30 min |
| `POST/DELETE /api/radar/prospects/:id/contacted` | registra (ou desfaz) o primeiro contato feito pelo WhatsApp da pessoa; conta no limite do plano |

- **IA**: precisa de `ANTHROPIC_API_KEY` ou `GROQ_API_KEY`; sem nenhuma, o chat responde 503. A pesquisa na internet usa a busca do próprio provedor e pode ter custo à parte.
- **CNPJ**: consulta a BrasilAPI (`CNPJ_BASE_URL` troca o endereço). Não foi testada contra o serviço real.
- **Contrato igual para outra empresa**: a IA diz quais trechos trocar e a API troca só eles dentro do Word original (`Docx.java`). Trecho não encontrado é avisado.
- **Limite**: `irisPerMonth` em `plans.json` (100, 300 e 1.000 mensagens).
- **Supabase**: rode `db/supabase/005_iris_agenda.sql`. Sem ela, conversas, documentos e reuniões ficam só na memória e somem quando o servidor reinicia.

O app novo não mostra mais agentes, conversas, vendas, avisos e relatórios. As rotas continuam aqui, e **agentes ligados continuam atendendo**: pause-os antes se não quiser isso.

## Radar por pedido

`POST /api/radar/search` com `{ cidade, bairro?, pedido, oferta? }`. Exemplos de pedido: "academias com Instagram parado", "empresas que combinam com a venda de podcast".

1. **Entender** (`Finder`): a IA transforma o pedido em ramos, critérios e perfil. Sem IA, por palavras-chave.
2. **Conferir**: site, avaliações (só com o Google) e Instagram são verificados pelo servidor. O perfil é avaliado pela IA com o nome, o ramo e o texto do site.
3. **Resultado**: `fit.match` = `sim`, `conferir` ou `nao`, com os motivos. O que não dá para confirmar fica em `conferir`.
4. **Mensagem e venda** falam da `oferta`. O protótipo só existe quando a oferta é site ou automação, e a IA só cita os preços da tabela que são dessa oferta.

**Instagram**: `INSTAGRAM_USER_ID` e `INSTAGRAM_TOKEN` (API oficial da Meta, Business Discovery; exige uma conta profissional sua e um token de longa duração). Só informa contas profissionais. Sem as chaves, as empresas ficam em "Conferir" com o link do perfil. Testado só com um servidor falso.

**Supabase**: rode `db/supabase/004_radar_pedido.sql`. Sem ela, as empresas são gravadas, mas o resultado da conferência fica só na memória.

## Radar (empresas para vender sites)

1. **Busca** (`POST /api/radar/search`): cidade, bairro (opcional) e nicho. O OpenStreetMap devolve até 80 empresas (o Google Places, até 60); as fechadas, repetidas e as que pediram para sair ficam de fora.
2. **Análise do site**, para cada empresa: `sem_site`, `so_redes` (o Google leva para Instagram/Facebook), `fora_do_ar`, `ultrapassado` (sem HTTPS, sem versão para celular, © antigo, tabelas/Flash, jQuery 1.x, lento…) ou `ok`. A nota de 0 a 100 ordena a lista (piores primeiro).
3. **IA de vendas** (`POST /api/radar/prospects/:id/prepare`): lê o site atual (página inicial + até 2 internas), junta as fotos reais (do site e do Google, com a autoria das fotos de clientes), os serviços e preços **escritos no site**, e monta o protótipo em `/p/:slug` (endereço secreto, não indexado). Preço, serviço ou número que a IA escrever e não estiver na fonte é descartado.
4. **Você aprova** a mensagem e clica em enviar (`POST …/send`): sai pelo WhatsApp do agente de vendas escolhido, dentro do horário comercial e do limite diário, sempre com a opção de responder SAIR.
5. **Resposta**: a conversa cai no agente de vendas com a **sua tabela de preços** (o único valor que a IA cita). Sem IA configurada, a conversa passa direto para a equipe. "SAIR", "não tenho interesse" e parecidos marcam a empresa como "não contatar" para sempre.

Supabase: rode `db/supabase/002_radar.sql` no SQL Editor. Sem essa migração a API sobe assim mesmo e avisa no log; o Radar fica só na memória.

### Negociação da IA de vendas

**Tabela inicial** (muda na configuração do Radar): Site profissional e Automação de atendimento no WhatsApp, R$ 450 cada; fechando no dia, R$ 400. Pagamento: Pix ou boleto.

**Persuasão**: a IA conduz a conversa para a empresa *perceber* que precisa do serviço, em vez de empurrar. Primeiro pergunta como os clientes chegam hoje e quem responde o WhatsApp. Depois ajuda a pessoa a enxergar o que escapa (quem procura no Google não a encontra, mensagens ficam sem resposta) e a dimensionar a perda com os números *dela*. Só então liga a dor à solução certa: a prévia do site como prova, e a própria conversa como prova da automação. O "fechando hoje" é o argumento de fechamento, usado quando a pessoa demonstra interesse e hesita ou pede desconto. Sem números inventados, sem escassez falsa; se a pessoa diz não com clareza, a IA respeita.

Na configuração do Radar, a seção **Negociação** define até onde a IA pode ir: parcelas sem juros, desconto máximo (só à vista, se quiser), prazo de entrega, até 6 bônus e a validade das ofertas.

- **Roteiro**: a IA descobre antes de oferecer, mostra valor com os problemas reais do site da empresa, responde às objeções comuns ("tá caro", "vou pensar", "já tenho Instagram", "um conhecido faz"…) e concede em degraus, sempre com contrapartida: parcelamento, depois um bônus, depois metade do desconto e, por último, o desconto máximo.
- **O servidor confere cada oferta**: a IA nunca escreve um valor com desconto. Ela chama `make_offer`, o servidor recusa o que estiver fora da política, faz a conta e devolve o texto exato. A oferta fica guardada na empresa (`deal`), então a IA não piora o que já ofereceu e cita a validade real. A empresa nunca fica sabendo qual é o limite.
- **Fechamento**: com `close_deal`, a empresa passa para "Fechou", você recebe o aviso "Venda fechada pelo Radar" e a conversa vem para você mandar contrato e pagamento. A IA pede o nome do responsável e o e-mail, e nunca pede cartão nem manda chave Pix.
- **Sem chave de IA**: o mesmo roteiro roda por regras (preço com parcelas, as concessões em degraus, "vou pensar", Instagram, prazo, pagamento e "fechado"). O que ela não entende vai para você.
- **Treino** (`POST /api/radar/prospects/:id/practice`): na página da empresa, você faz o papel do dono e vê como a IA negocia. Nada vai para o WhatsApp e as ofertas do treino não ficam na empresa.

### Painel particular, vendas e reuniões

O app é o seu painel: administrar a IA, acompanhar as reuniões e os negócios fechados com os valores.
- **Início**: vendas do mês (fechado, recebido, comprovantes a conferir) e as próximas reuniões.
- **Vendas** (`GET /api/radar/sales?month=AAAA-MM`): cada negócio fechado com o valor e a situação do dinheiro (pago, comprovante a conferir, aguardando comprovante), os últimos 6 meses, o funil do Radar e a planilha (`format=csv`).
- **Só a sua conta**: com `SIGNUP_OPEN=false` no Render, ninguém mais consegue criar conta no seu endereço público; só a primeira conta (a sua) e os documentos de `RADAR_ACCOUNTS`.

### Cobrança (Pix e boleto) e "só empresas do Radar"

- **Pix na sua chave** (padrão; configuração do Radar > Cobrança): quando a empresa fecha, a IA gera o *Pix copia e cola* (BR Code do Banco Central) com o **valor fechado** e manda o código e o link `/pagar/:token` (página com QR Code e botão de copiar), pedindo o **comprovante** na conversa. Sem intermediário e sem taxa.
- **Comprovante**: a foto ou o PDF que a empresa mandar depois do Pix é registrado como comprovante (a IA agradece e diz que vai conferir, sem confirmar sozinha), e você recebe o aviso "Comprovante recebido". Você confere na sua conta e toca em **Confirmar pagamento**: a venda fica paga e a empresa recebe "Pagamento confirmado" no WhatsApp. Se a empresa disser que pagou sem mandar o comprovante, a IA pede. Se pedir boleto ou cartão, a IA explica que é só Pix.
- **Boleto (e Pix com baixa automática) pelo Asaas**: `ASAAS_API_KEY` (chave `$aact_hmlg_…` usa o sandbox, sem cobrança de verdade). A IA pede nome e CPF/CNPJ de quem paga, cria o cliente e a cobrança no Asaas e manda o link do boleto e a linha digitável. No painel do Asaas, crie o webhook para `https://SUA-API/api/webhooks/asaas` com os eventos de pagamento recebido/confirmado e o mesmo token de `ASAAS_WEBHOOK_TOKEN` (32+ caracteres). Ao receber, a venda fica paga, você é avisado e a empresa recebe a confirmação no WhatsApp. O Asaas não tem mensalidade; cobra uma tarifa por cobrança **recebida** (veja a tabela atual no site deles).
- O valor da cobrança sai sempre da negociação registrada no servidor, nunca de um número escrito pela IA. Sem Pix nem Asaas configurados, ao fechar a conversa passa para você cobrar.
- **Só empresas do Radar** (`onlyRadar`, ligado por padrão): o agente de vendas só responde números que ele mesmo contatou pelo Radar. Qualquer outra pessoa que mandar mensagem para esse WhatsApp não recebe resposta nem vira conversa no app.

### OpenStreetMap: grátis, sem cadastro e sem cartão

Com `RADAR_PROVIDER=openstreetmap`, o Radar acha o bairro no **Nominatim** e lista as empresas do nicho na área com o **Overpass** (os dois são públicos e não pedem chave). O nicho vira as etiquetas do mapa (barbearia → `shop=hairdresser`, dentista → `amenity=dentist`…) e também é procurado no nome da empresa, com e sem acento.

O que muda em relação ao Google:
- **Cobertura**: o mapa é feito por voluntários. Capitais e bairros centrais têm bastante coisa; bairros pequenos e cidades do interior, menos.
- **Telefone**: muitas empresas estão no mapa sem telefone. Ao preparar, a IA procura o WhatsApp no site da empresa (links `wa.me`); se não achar, informe o número na página da empresa.
- **Sem nota e sem fotos**: o protótipo usa as fotos do site da empresa; sem nenhuma, a capa ganha uma arte animada com o ícone do nicho.
- **Regras de uso**: o servidor se identifica, faz no máximo 1 consulta por segundo ao Nominatim e guarda os bairros já achados. Use com moderação (dezenas de buscas por dia, não milhares).

### Google Places sem custo

Cada página de busca (até 20 empresas) conta como 1 chamada "Text Search Enterprise", porque o Radar precisa de site e telefone; cada foto do Google conta como 1 "Place Photo". As duas têm 1.000 chamadas grátis por mês. O servidor conta tudo (tabela `radar_usage`) e para em 900, com folga. As miniaturas da lista não usam fotos do Google, e cada protótipo usa no máximo 4.

Para garantir de vez, no Google Cloud:
1. Crie um projeto, ative a **Places API (New)** e crie a chave em "Credenciais". Restrinja a chave à Places API (New).
2. O Google exige uma conta de faturamento (cartão), mesmo dentro da cota gratuita.
3. Em **IAM e administrador > Cotas**, filtre por "Places API (New)" e baixe os limites diários de Text Search e de Place Photos para **30 por dia** cada (≈ 900 por mês). Assim o próprio Google recusa o que passar, mesmo se algo fugir do contador do servidor.
4. Em **Faturamento > Orçamentos e alertas**, crie um orçamento de R$ 1 com alerta por e-mail.
