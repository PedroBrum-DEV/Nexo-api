# Guia de operação do Nexo

Para quem mantém o servidor no ar. Tudo aqui vale para o back-end Java (este repositório).

## 1. Subir e atualizar

```bash
cd deploy && cp .env.example .env     # preencha (veja os comentários do arquivo)
docker compose up -d                  # API + HTTPS automático + Evolution (WhatsApp)
docker compose logs -f api            # acompanhar
```

Atualizar: `git pull && docker compose build api && docker compose up -d api`. O servidor grava o banco ao parar (SIGTERM), então reiniciar não perde dados. Sem Docker: `./run.sh` (JDK 21).

Antes do primeiro cliente, o DNS (registro A) precisa apontar para o servidor, e as portas 80 e 443 estar abertas: o Caddy emite o certificado sozinho.

## 2. Saúde e monitoramento

| O quê | Como |
|---|---|
| Está no ar | `GET /health` (200) |
| Está pronto | `GET /health/ready` (503 se o disco de dados não for gravável) |
| Métricas | `GET /metrics` com `Authorization: Bearer $METRICS_TOKEN` (formato Prometheus). Desligado sem `METRICS_TOKEN`. O Caddyfile já bloqueia `/metrics` pela internet: raspe pela rede interna |
| Logs | `LOG_FORMAT=json` imprime uma linha JSON por requisição, com `req` (o mesmo id vai no cabeçalho `X-Request-Id`) |
| Alertas | `ALERT_WEBHOOK_URL` (Slack/Discord) recebe erro 500 e falha de backup, no máximo 1 por minuto |

Alertas úteis no Prometheus (ajuste os limites):
- `rate(nexo_http_requests_total{status=~"5.."}[5m]) > 0`: erros no servidor.
- `rate(nexo_ai_errors_total[10m]) > 0.05` ou `nexo_ai_busy_total` subindo: IA falhando ou fila cheia.
- `nexo_whatsapp_disconnects_total` subindo: clientes com WhatsApp caído (o dono também recebe aviso).
- `nexo_whatsapp_send_errors_total` subindo: o provedor não está enviando.
- `nexo_webhook_deliveries_total{result="fail"}` subindo: o CRM de algum cliente está fora.
- `histogram_quantile(0.95, sum(rate(nexo_http_request_duration_seconds_bucket[5m])) by (le)) > 1`.
- `up == 0` ou `/health/ready` ≠ 200 (use um monitor externo de uptime também).

## 3. Backup e restauração

- Backup automático a cada `BACKUP_EVERY_MIN` (padrão 360) minutos **se algo mudou**, em `BACKUP_DIR` (padrão `data/backups`), compactado e **criptografado com `DATA_KEY`**. Ficam os `BACKUP_KEEP` mais recentes (padrão 28).
- Copie `data/backups` para fora do servidor (outro provedor, bucket) todos os dias. Backup só no mesmo disco não é backup.
- **Guarde a `DATA_KEY` em um cofre separado**: sem ela nem o banco nem os backups abrem.

Restaurar (pare o servidor antes):

```bash
docker compose stop api
docker compose run --rm -e DATA_KEY=… api java -cp out br.com.nexo.Restore /app/data/backups/ARQUIVO /app/data/nexo.json
docker compose up -d api
```

O comando confere que o backup é um banco válido antes de gravar, e guarda o arquivo antigo como `nexo.json.antes-da-restauracao`. **Teste a restauração a cada trimestre** em uma máquina à parte; o teste automático (`run-tests.sh`) cobre o mecanismo, não o seu servidor.

## 4. Segredos e rotação

| Segredo | Para que serve | Como trocar |
|---|---|---|
| `JWT_SECRET` | assina os tokens de login | troque e reinicie: **todo mundo precisa entrar de novo**. Faça se houver suspeita de vazamento |
| `DATA_KEY` | criptografa banco e backups | pare o servidor e rode `OLD_DATA_KEY=… DATA_KEY=NOVA java -cp out br.com.nexo.Rekey /app/data/nexo.json`; depois suba com a nova. Backups antigos continuam abrindo só com a chave antiga: guarde-a enquanto eles existirem |
| `EVOLUTION_KEY` | API do WhatsApp | troque no `.env` e reinicie `evolution` e `api` |
| `ANTHROPIC_API_KEY`, `RESEND_API_KEY`, `TRANSCRIBE_KEY` | serviços externos | gere uma nova no painel do serviço, troque no `.env`, `docker compose up -d api`, revogue a antiga |
| Segredo do webhook de um cliente | assina eventos enviados a ele | o próprio cliente gira em *Integrações*; ou `POST /api/integrations/webhook/rotate-secret` |

## 5. Incidentes comuns

- **WhatsApp de um cliente caiu**: o agente fica pausado e o dono é avisado; ele precisa ler o QR de novo. Se muitos caírem juntos, olhe os logs da Evolution (`docker compose logs evolution`) e se o número foi banido.
- **IA respondendo erro ou lenta**: veja `nexo_ai_errors_total`, o status da Anthropic e a cota da chave. Com a IA fora, o cliente final recebe "tive um problema aqui agora" e nada se perde.
- **Conta estourou o limite de IA do mês**: as conversas dela passam para atendente humano (aviso ao dono). O limite vem de `MONTHLY_AI_TOKEN_LIMIT`; reiniciar o mês zera sozinho.
- **Disco cheio**: o banco não grava e `/health/ready` vira 503. Libere espaço (backups antigos em `data/backups`) e o servidor volta a gravar sozinho; o que ficou pendente em memória é gravado na próxima tentativa.
- **Alguém está tentando entrar em contas**: contas bloqueiam 15 min após 5 erros e há limite por IP. Atrás de proxy, `TRUST_PROXY=true` é obrigatório, senão todos parecem ter o mesmo IP.
- **Vazamento de dados**: (1) contenha: troque `JWT_SECRET` e os segredos afetados; (2) preserve os logs; (3) avalie o que foi exposto; (4) a LGPD e a regulamentação da ANPD exigem comunicar a ANPD e os titulares quando houver risco relevante, em prazo curto (a norma atual fala em 3 dias úteis; **confirme com seu advogado**); (5) registre o que aconteceu e o que mudou.

## 6. Capacidade (medida neste projeto, em uma máquina de teste pequena)

- `LoadTest`: 600 mensagens de 120 conversas em 30 contas, 64 ao mesmo tempo, com o respondedor por regras: ~800 mensagens/s, p95 ~120 ms. Com a IA real o gargalo passa a ser a Anthropic (segundos por resposta), controlado por `AI_MAX_CONCURRENT` (8) e `AI_MAX_PER_ACCOUNT` (3).
- Cada login faz 600 000 voltas de PBKDF2: ~250 ms de CPU. Com 4 núcleos, ~15 logins por segundo; o limite por IP e por conta protege.
- **Uma instância só.** O banco é um arquivo em memória com um trinco; duas instâncias na frente do mesmo arquivo corrompem os dados. Escalar para várias instâncias exige trocar `Db` por PostgreSQL, o que **não foi feito**.

## 7. Custos mensais a acompanhar

Anthropic (`GET /api/usage` mostra tokens e custo estimado por conta, com `AI_PRICE_IN_PER_MTOK`/`AI_PRICE_OUT_PER_MTOK`), serviço de transcrição, e-mail (Resend), servidor, domínio e, se usar, a WhatsApp Business Platform da Meta.

## Planos: como vender hoje (sem cobrança automática)
1. O cliente se cadastra e cai no `DEFAULT_PLAN`.
2. Você recebe o pagamento por fora (Pix, boleto) e define o plano: `curl -X POST $URL/api/admin/plan -H "x-admin-token: $ADMIN_TOKEN" -H 'content-type: application/json' -d '{"document":"CPF_OU_CNPJ","plan":"profissional"}'`.
3. Cliente que não pagou: volte para um plano menor da mesma forma (reduzir só funciona se o uso couber; senão a resposta diz quantos agentes excluir).
4. Acompanhe quem passou do limite (aviso aos 80% e ao ultrapassar chega ao dono por e-mail e push; o atendimento não é bloqueado).
