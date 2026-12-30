#!/usr/bin/env python3
"""Gera src/main/resources/openapi.json a partir da tabela abaixo. O teste (TestMain) confere que ela cobre exatamente as rotas do servidor.
Uso: python3 docs/gen_openapi.py"""
import json, re, pathlib

S, I, B, A, O = 'string', 'integer', 'boolean', 'array', 'object'
# (método, caminho, tag, resumo, auth, corpo {campo: (tipo, obrigatório, descrição)}, consulta {campo: descrição}, respostas {código: texto})
R = [
 ('get', '/health', 'Operação', 'Servidor no ar', False, {}, {}, {200: 'ok'}),
 ('get', '/openapi.json', 'Operação', 'Esta documentação (OpenAPI 3)', False, {}, {}, {200: 'JSON'}),
 ('get', '/health/ready', 'Operação', 'Pronto para receber tráfego (banco gravável)', False, {}, {}, {200: 'pronto', 503: 'não pronto'}),
 ('get', '/metrics', 'Operação', 'Métricas Prometheus (exige METRICS_TOKEN como Bearer; sem token configurado responde 404)', False, {}, {}, {200: 'texto Prometheus', 404: 'desligado ou token errado'}),
 ('get', '/api/areas', 'Agentes', 'Áreas de trabalho (rótulos, regras, ferramentas e modelo de instruções)', False, {}, {}, {200: 'mapa id → área'}),
 ('post', '/api/auth/register', 'Conta', 'Cria a conta', False, {'type': (S, True, 'cpf, cnpj ou email (conta rápida: name, email, password e adult=true)'), 'adult': (B, False, 'tipo email: confirma 18 anos ou mais'), 'document': (S, False, 'CPF ou CNPJ (tipos cpf e cnpj)'), 'name': (S, True, 'nome e sobrenome'), 'company': (S, False, 'obrigatório para CNPJ'), 'email': (S, True, ''), 'birthDate': (S, False, 'AAAA-MM-DD, 18+'), 'password': (S, True, '8+ caracteres com letras e números')}, {}, {201: '{ token, user }', 400: 'dados inválidos', 409: 'documento ou e-mail já cadastrado', 429: 'muitos cadastros'}),
 ('post', '/api/auth/login', 'Conta', 'Entra; 5 erros bloqueiam a conta por 15 minutos', False, {'document': (S, True, 'CPF, CNPJ ou e-mail'), 'password': (S, True, ''), 'device': (S, False, 'nome do aparelho')}, {}, {200: '{ token, user }', 401: 'credenciais erradas', 429: 'bloqueada ou muitas tentativas'}),
 ('get', '/api/signup', 'Conta', 'Diz se o servidor aceita contas novas (SIGNUP_OPEN)', False, {}, {}, {200: '{ open }'}),
 ('post', '/api/auth/logout', 'Conta', 'Sai: encerra a sessão atual no servidor', True, {}, {}, {204: 'encerrada'}),
 ('post', '/api/auth/refresh', 'Conta', 'Renova o token da sessão atual', True, {}, {}, {200: '{ token, user }', 401: 'sessão inválida'}),
 ('put', '/api/auth/password', 'Conta', 'Troca a senha (derruba as outras sessões e avisa por e-mail)', True, {'currentPassword': (S, True, ''), 'newPassword': (S, True, '')}, {}, {204: 'trocada', 400: 'senha fraca', 403: 'senha atual errada'}),
 ('post', '/api/auth/forgot', 'Conta', 'Envia o código de recuperação por e-mail (resposta igual exista a conta ou não)', False, {'email': (S, True, '')}, {}, {200: '{ ok: true }', 429: 'limite'}),
 ('post', '/api/auth/forgot/verify', 'Conta', 'Confere o código de 6 números (10 min, 5 tentativas)', False, {'email': (S, True, ''), 'code': (S, True, '')}, {}, {200: '{ resetToken }', 400: 'código inválido', 429: 'tentativas esgotadas'}),
 ('post', '/api/auth/reset', 'Conta', 'Define a nova senha com o token de uso único', False, {'resetToken': (S, True, ''), 'newPassword': (S, True, '')}, {}, {204: 'redefinida', 400: 'token inválido ou senha fraca'}),
 ('get', '/api/me', 'Conta', 'Dados da conta', True, {}, {}, {200: 'usuário'}),
 ('get', '/api/auth/sessions', 'Conta', 'Aparelhos conectados', True, {}, {}, {200: 'lista'}),
 ('delete', '/api/auth/sessions/:id', 'Conta', 'Encerra uma sessão', True, {}, {}, {204: 'encerrada', 404: 'não encontrada'}),
 ('post', '/api/auth/sessions/revoke-others', 'Conta', 'Encerra as outras sessões', True, {}, {}, {204: 'ok'}),
 ('post', '/api/auth/sessions/revoke-all', 'Conta', 'Encerra todas as sessões', True, {}, {}, {204: 'ok'}),
 ('delete', '/api/auth/account', 'Conta', 'Apaga a conta e todos os dados (LGPD)', True, {'password': (S, True, '')}, {}, {204: 'apagada', 403: 'senha errada'}),
 ('get', '/api/account/export', 'Conta', 'Exporta os dados da conta em JSON', True, {}, {}, {200: 'cópia dos dados, sem senha e sem segredos'}),
 ('put', '/api/auth/avatar', 'Conta', 'Define a foto (data URI até 320 px) ou um avatar pronto', True, {'kind': (S, True, 'photo ou preset'), 'uri': (S, False, 'data:image/(png|jpeg|webp);base64,…'), 'id': (S, False, 'id do avatar pronto')}, {}, {200: '{ avatar }', 400: 'inválido', 413: 'grande demais'}),
 ('delete', '/api/auth/avatar', 'Conta', 'Remove o avatar', True, {}, {}, {204: 'ok'}),
 ('get', '/api/me/onboarding', 'Conta', 'Progresso dos primeiros passos', True, {}, {}, {200: '{ dismissed, tested }'}),
 ('put', '/api/me/onboarding', 'Conta', 'Atualiza o progresso dos primeiros passos', True, {'dismissed': (B, False, ''), 'tested': (O, False, 'mapa agentId → true')}, {}, {200: 'atualizado'}),
 ('get', '/api/me/notifications', 'Avisos', 'Preferências de aviso', True, {}, {}, {200: '{ email, push }'}),
 ('put', '/api/me/notifications', 'Avisos', 'Liga ou desliga avisos por e-mail e push', True, {'email': (B, False, ''), 'push': (B, False, '')}, {}, {200: 'preferências'}),
 ('post', '/api/me/push-token', 'Avisos', 'Registra o aparelho para push (token do Expo)', True, {'token': (S, True, 'ExponentPushToken[…]')}, {}, {204: 'ok', 400: 'token inválido'}),
 ('delete', '/api/me/push-token', 'Avisos', 'Remove o aparelho do push', True, {'token': (S, True, '')}, {}, {204: 'ok'}),
 ('get', '/api/notifications', 'Avisos', 'Avisos recentes', True, {}, {'unread': '1 para só os não lidos'}, {200: '{ unread, items }'}),
 ('post', '/api/notifications/read', 'Avisos', 'Marca avisos como lidos (sem ids = todos)', True, {'ids': (A, False, 'ids dos avisos')}, {}, {204: 'ok'}),
 ('get', '/api/agents', 'Agentes', 'Seus agentes', True, {}, {}, {200: 'lista'}),
 ('post', '/api/agents', 'Agentes', 'Cria um agente', True, {'name': (S, True, ''), 'area': (S, True, 'id de /api/areas'), 'prompt': (S, True, 'instruções do negócio'), 'company': (S, False, ''), 'contact': (S, False, ''), 'slots': (O, False, '{ days, start, end, step } (obrigatório em áreas de agenda)'), 'closeHolidays': (B, False, ''), 'exceptions': (A, False, '[{ date, closed, start, end, note }]'), 'reminders': (O, False, '{ enabled, hoursBefore }'), 'meetings': (O, False, '{ enabled, link }: reuniões por vídeo; link = sala fixa (https) usada se o Google Agenda não estiver ligado')}, {}, {201: 'agente', 400: 'dados inválidos', 409: 'limite de agentes'}),
 ('put', '/api/agents/:id', 'Agentes', 'Edita o agente (só os campos enviados); mudar o prompt cria uma versão', True, {'name': (S, False, ''), 'prompt': (S, False, ''), 'note': (S, False, 'nota da versão'), 'company': (S, False, ''), 'contact': (S, False, ''), 'slots': (O, False, ''), 'closeHolidays': (B, False, ''), 'exceptions': (A, False, ''), 'reminders': (O, False, ''), 'meetings': (O, False, '{ enabled, link }'), 'ignoreNumbers': (A, False, 'telefones que o agente não atende')}, {}, {200: 'agente', 404: 'não encontrado'}),
 ('delete', '/api/agents/:id', 'Agentes', 'Apaga o agente e tudo que é dele', True, {}, {}, {204: 'apagado', 404: 'não encontrado'}),
 ('post', '/api/agents/:id/connect', 'WhatsApp', 'Gera o QR code', True, {}, {}, {200: '{ qr } (data URI)', 502: 'provedor fora do ar'}),
 ('get', '/api/agents/:id/connection', 'WhatsApp', 'Estado da conexão', True, {}, {}, {200: '{ state, phone }'}),
 ('post', '/api/agents/:id/disconnect', 'WhatsApp', 'Desconecta e pausa', True, {}, {}, {200: '{ ok }'}),
 ('post', '/api/agents/:id/status', 'Agentes', 'Inicia ou pausa o atendimento', True, {'status': (S, True, 'active ou paused')}, {}, {200: 'agente', 409: 'WhatsApp não conectado'}),
 ('get', '/api/agents/:id/versions', 'Agentes', 'Histórico das instruções', True, {}, {}, {200: 'lista'}),
 ('post', '/api/agents/:id/versions/:vid/restore', 'Agentes', 'Volta a uma versão (vira versão nova)', True, {}, {}, {200: 'agente', 404: 'não encontrada'}),
 ('post', '/api/agents/:id/simulate-incoming', 'Conversas', 'Simula um cliente escrevendo pelo WhatsApp', True, {'from': (S, True, 'telefone'), 'name': (S, False, ''), 'text': (S, False, ''), 'kind': (S, False, 'audio ou image'), 'mime': (S, False, ''), 'base64': (S, False, '')}, {}, {200: '{ parts }'}),
 ('post', '/api/chat', 'Conversas', 'Testa o agente no painel. Por padrão nada vai para a Agenda, Registros, Avisos ou integrações (sandbox)', True, {'tenantId': (S, True, 'id do agente'), 'conversationId': (S, False, ''), 'message': (S, True, ''), 'sandbox': (B, False, 'false grava de verdade (usado nos testes automáticos)')}, {}, {200: '{ parts, handoff }', 429: 'limite'}),
 ('get', '/api/agents/:id/test/:conv', 'Conversas', 'Histórico do teste no painel', True, {}, {}, {200: '{ msgs, handoff }'}),
 ('delete', '/api/agents/:id/test/:conv', 'Conversas', 'Apaga o teste no painel para recomeçar', True, {}, {}, {204: 'apagado'}),
 ('get', '/api/conversations', 'Conversas', 'Conversas de todos os agentes, com busca e filtros', True, {}, {'q': 'texto (sem acento)', 'outcome': 'andamento|agendou|registro|resolvida', 'handoff': '1', 'agentId': '', 'from': 'AAAA-MM-DD', 'to': 'AAAA-MM-DD', 'channel': 'all inclui testes', 'limit': '1–200', 'offset': ''}, {200: 'lista', 400: 'filtro inválido'}),
 ('get', '/api/agents/:id/conversations', 'Conversas', 'Conversas de um agente (mesmos filtros)', True, {}, {'q': '', 'outcome': '', 'handoff': '', 'from': '', 'to': '', 'channel': '', 'limit': '', 'offset': ''}, {200: 'lista', 404: 'agente não encontrado'}),
 ('get', '/api/conversations/:id', 'Conversas', 'Mensagens da conversa, com as ações da IA', True, {}, {}, {200: 'conversa', 404: 'não encontrada'}),
 ('post', '/api/conversations/:id/handoff', 'Conversas', 'Assume a conversa (o agente pausa nela) ou devolve ao agente', True, {'on': (B, True, '')}, {}, {200: '{ id, handoff }'}),
 ('post', '/api/conversations/:id/reply', 'Conversas', 'Responde como atendente humano (só com a conversa assumida)', True, {'text': (S, True, '')}, {}, {200: '{ ok }', 409: 'assuma antes', 502: 'WhatsApp fora do ar'}),
 ('get', '/api/requests', 'Painel', 'Registros para a equipe', True, {}, {'status': 'open ou done', 'agentId': ''}, {200: 'lista'}),
 ('patch', '/api/requests/:id', 'Painel', 'Resolve ou reabre um registro', True, {'status': (S, True, 'open ou done')}, {}, {200: 'registro', 404: 'não encontrado'}),
 ('get', '/api/stats/weekly', 'Painel', 'Agendamentos, conversas, serviços e horários mais procurados por semana', True, {}, {'weeks': '1–26 (padrão 8)', 'agentId': ''}, {200: '{ weeks, services, totals }'}),
 ('get', '/api/appointments', 'Agenda', 'Agenda da conta: atendimentos e reuniões marcados pelos agentes, com dia, horário e link da chamada (padrão: de hoje a 90 dias, só os marcados)', True, {}, {'from': 'AAAA-MM-DD', 'to': 'AAAA-MM-DD', 'status': 'booked (padrão), cancelled ou all', 'kind': 'reuniao ou atendimento', 'agentId': ''}, {200: '{ items, total, withoutLink }', 400: 'filtro inválido'}),
 ('get', '/api/meetings', 'Agenda', 'Reuniões marcadas pelo usuário ou pela Íris', True, {}, {'from': 'AAAA-MM-DD', 'to': 'AAAA-MM-DD'}, {200: 'lista'}),
 ('post', '/api/meetings', 'Agenda', 'Marca uma reunião', True, {'title': (S, True, ''), 'start': (I, True, 'milissegundos desde 1970'), 'durationMin': (I, False, 'padrão 60'), 'place': (S, False, ''), 'notes': (S, False, ''), 'companyId': (S, False, 'empresa do Radar')}, {}, {201: 'reunião'}),
 ('put', '/api/meetings/:id', 'Agenda', 'Edita ou cancela (status marcada|cancelada)', True, {'title': (S, False, ''), 'start': (I, False, ''), 'durationMin': (I, False, ''), 'place': (S, False, ''), 'notes': (S, False, ''), 'companyId': (S, False, ''), 'status': (S, False, '')}, {}, {200: 'reunião', 404: 'não encontrada'}),
 ('delete', '/api/meetings/:id', 'Agenda', 'Apaga a reunião', True, {}, {}, {204: 'apagada'}),
 ('get', '/api/iris/chats', 'Íris', 'Conversas com a Íris', True, {}, {}, {200: 'lista'}),
 ('get', '/api/iris/chat', 'Íris', 'Mensagens de uma conversa; working = a Íris está respondendo', True, {}, {'empresa': 'id da empresa do Radar; vazio = conversa geral'}, {200: 'conversa'}),
 ('post', '/api/iris/chat', 'Íris', 'Envia uma mensagem. A resposta sai em segundo plano: consulte GET /api/iris/chat', True, {'message': (S, True, ''), 'companyId': (S, False, ''), 'docs': (A, False, 'ids de documentos anexados')}, {}, {202: 'respondendo', 409: 'ainda respondendo', 429: 'limite do plano', 503: 'sem IA'}),
 ('delete', '/api/iris/chat', 'Íris', 'Apaga a conversa', True, {}, {'empresa': ''}, {204: 'apagada'}),
 ('get', '/api/iris/docs', 'Íris', 'Documentos', True, {}, {}, {200: 'lista'}),
 ('post', '/api/iris/docs', 'Íris', 'Envia um modelo: Word (.docx) ou texto', True, {'name': (S, True, 'nome do arquivo'), 'base64': (S, False, ''), 'text': (S, False, ''), 'companyId': (S, False, '')}, {}, {201: 'documento', 400: 'formato inválido', 413: 'grande demais'}),
 ('get', '/api/iris/docs/:id', 'Íris', 'Um documento, com o texto e as trocas feitas', True, {}, {}, {200: 'documento', 404: 'não encontrado'}),
 ('get', '/api/iris/docs/:id/docx', 'Íris', 'Baixa em Word', True, {}, {}, {200: 'arquivo .docx'}),
 ('delete', '/api/iris/docs/:id', 'Íris', 'Apaga o documento', True, {}, {}, {204: 'apagado'}),
 ('post', '/api/radar/prospects/:id/contacted', 'Radar', 'Marca o primeiro contato feito pelo WhatsApp do próprio usuário', True, {'message': (S, False, '')}, {}, {200: 'empresa', 409: 'já contatada ou pediu para sair', 429: 'limite do plano'}),
 ('delete', '/api/radar/prospects/:id/contacted', 'Radar', 'Desfaz o primeiro contato (não enviou)', True, {}, {}, {200: 'empresa'}),
 ('get', '/api/agenda', 'Agenda', 'Reuniões do Nexo e eventos do Google Agenda no período', True, {}, {'from': 'AAAA-MM-DD', 'to': 'AAAA-MM-DD'}, {200: '{ meetings, events, google }', 400: 'período inválido'}),
 ('post', '/api/google/connect', 'Agenda', 'Começa a ligação com o Google Agenda da conta', True, {}, {}, {200: '{ url } da permissão do Google', 503: 'Google não configurado no servidor'}),
 ('post', '/api/google/finish', 'Agenda', 'Termina a ligação com o código devolvido pelo Google', True, {'code': (S, True, ''), 'state': (S, True, '')}, {}, {200: 'situação da ligação', 400: 'código inválido ou vencido'}),
 ('delete', '/api/google', 'Agenda', 'Desliga o Google Agenda da conta', True, {}, {}, {204: 'desligado'}),
 ('get', '/api/plans', 'Planos', 'Catálogo de planos (preço em centavos e limites). O primeiro é o Free; 0 em contactsPerDay, irisPerMonth ou searchesPerMonth = sem limite', False, {}, {}, {200: 'lista de planos'}),
 ('get', '/api/plan', 'Planos', 'Plano da conta: uso de cada limite em porcentagem e quando volta (usage), assinatura (subscription), upgrade em aberto (pending) e como subir (changeMode: checkout | self | admin)', True, {}, {}, {200: 'plano e uso'}),
 ('post', '/api/plan', 'Planos', 'Muda para um plano menor (ou cancela, com plan=free). Com assinatura paga, vale no fim do período; escolher o próprio plano desfaz. Subir exige pagamento, ou PLAN_CHANGE_MODE=self sem cobrança ligada', True, {'plan': (S, True, 'id do plano')}, {}, {200: 'plano e uso', 400: 'plano desconhecido', 403: 'subir de plano exige pagamento ou a equipe', 409: 'mesmo plano, assinatura já cancelada ou agentes demais', 502: 'serviço de pagamento fora do ar'}),
 ('post', '/api/plan/checkout', 'Planos', 'Sobe de plano: cria a assinatura no Asaas e devolve a fatura em pending.url (Pix, boleto ou cartão). Sem BILLING_ASAAS_KEY, guarda o pedido e avisa a equipe', True, {'plan': (S, True, 'id do plano'), 'billing': (S, False, 'mensal ou anual'), 'document': (S, False, 'CPF ou CNPJ; obrigatório para conta criada só com e-mail')}, {}, {200: 'plano e uso, com pending', 400: 'plano sem preço ou documento inválido (code: document)', 409: 'mesmo plano, plano menor ou anual para mensal', 502: 'serviço de pagamento fora do ar'}),
 ('delete', '/api/plan/checkout', 'Planos', 'Desiste do upgrade que ainda não foi pago', True, {}, {}, {200: 'plano e uso'}),
 ('post', '/api/plan/sync', 'Planos', 'Confere os pagamentos no Asaas agora (no máximo uma vez a cada 10 s)', True, {}, {}, {200: 'plano e uso'}),
 ('post', '/api/webhooks/plan', 'Planos', 'Webhook do Asaas para os planos (cabeçalho asaas-access-token = BILLING_WEBHOOK_TOKEN)', False, {'event': (S, True, 'PAYMENT_* ou SUBSCRIPTION_*')}, {}, {200: 'recebido', 401: 'token errado', 502: 'Asaas fora do ar; ele tenta de novo'}),
 ('post', '/api/admin/plan', 'Planos', 'Define o plano de uma conta (cabeçalho x-admin-token = ADMIN_TOKEN; sem token configurado responde 404)', False, {'document': (S, False, 'CPF/CNPJ da conta'), 'email': (S, False, 'ou o e-mail da conta'), 'plan': (S, True, 'id do plano'), 'months': (I, False, 'meses pagos (1 a 36); vazio = sem prazo')}, {}, {200: 'plano e uso', 404: 'desligado, token errado ou conta inexistente', 409: 'mesmo plano, agentes demais ou assinatura ativa no Asaas'}),
 ('get', '/api/admin/plan-requests', 'Planos', 'Pedidos de upgrade esperando a equipe (mesmo cabeçalho)', False, {}, {}, {200: 'lista', 404: 'desligado ou token errado'}),
 ('get', '/api/usage', 'Painel', 'Consumo de IA do mês, limite e custo estimado', True, {}, {}, {200: 'consumo'}),
 ('get', '/api/export/:file', 'Painel', 'Baixa CSV: conversations.csv, appointments.csv, leads.csv ou requests.csv', True, {}, {'from': 'AAAA-MM-DD', 'to': 'AAAA-MM-DD'}, {200: 'CSV (UTF-8 com BOM, separador ;)', 404: 'exportação desconhecida'}),
 ('get', '/api/calendar/ics-link', 'Integrações', 'Link do calendário (assine no Google Agenda, Outlook ou Apple)', True, {}, {}, {200: '{ url }'}),
 ('post', '/api/calendar/ics-link/rotate', 'Integrações', 'Gera um link novo e invalida o antigo', True, {}, {}, {200: '{ url }'}),
 ('get', '/calendar/:file', 'Integrações', 'Feed ICS (o nome é TOKEN.ics)', False, {}, {}, {200: 'text/calendar', 404: 'token inválido'}),
 ('get', '/api/integrations/webhook', 'Integrações', 'Webhook de saída configurado', True, {}, {}, {200: '{ url, active, lastResult, lastAt, events }'}),
 ('put', '/api/integrations/webhook', 'Integrações', 'Define o endereço do webhook (vazio desliga). O segredo de assinatura aparece só aqui', True, {'url': (S, False, 'https://…')}, {}, {200: '{ …, secret }', 400: 'endereço inválido ou de rede interna'}),
 ('post', '/api/integrations/webhook/rotate-secret', 'Integrações', 'Gera um segredo novo', True, {}, {}, {200: '{ …, secret }'}),
 ('post', '/api/integrations/webhook/test', 'Integrações', 'Envia um evento "ping"', True, {}, {}, {200: '{ result, ok }'}),
 ('get', '/api/radar', 'Radar', 'Visão geral do Radar: configuração, agentes, limites, buscas, números e empresas', True, {}, {}, {200: 'visão geral', 403: 'Radar não liberado para a conta'}),
 ('put', '/api/radar/config', 'Radar', 'Configuração: agente de vendas, nossa empresa, tabela de preços, condições, limite diário e horário comercial', True, {'agentId': (S, False, ''), 'agency': (S, False, 'nome da nossa empresa'), 'sender': (S, False, 'quem assina'), 'prices': (A, False, '[{ name, description, price, todayPrice }] (todayPrice = preço para fechar hoje)'), 'paymentMethods': (A, False, 'formas de pagamento aceitas, ex.: ["Pix", "Boleto"]'), 'pixKey': (S, False, 'sua chave Pix (Pix copia e cola sem intermediário)'), 'pixName': (S, False, 'nome do recebedor, até 25'), 'pixCity': (S, False, 'cidade do recebedor, até 15'), 'onlyRadar': (B, False, 'o agente de vendas só responde empresas contatadas pelo Radar (padrão: true)'), 'pitch': (S, False, 'condições: prazo, pagamento, portfólio'), 'priceInFirstMessage': (B, False, ''), 'dailyLimit': (I, False, '1–60'), 'startHour': (I, False, ''), 'endHour': (I, False, ''), 'days': (A, False, '0=dom … 6=sáb'), 'maxDiscountPct': (I, False, 'desconto máximo 0–50 (a IA nunca revela)'), 'discountCashOnly': (B, False, 'desconto só à vista'), 'installments': (I, False, 'parcelas sem juros 1–12'), 'deliveryDays': (I, False, 'prazo em dias úteis, 0 = não informar'), 'offerValidDays': (I, False, 'validade das ofertas 1–30'), 'bonuses': (A, False, 'até 6 bônus que a IA pode oferecer')}, {}, {200: 'visão geral', 400: 'inválido'}),
 ('post', '/api/radar/search', 'Radar', 'Busca empresas por um pedido em texto livre ou por nicho (roda em segundo plano)', True, {'cidade': (S, True, ''), 'bairro': (S, False, ''), 'pedido': (S, False, 'ex.: academias com Instagram parado; empresas que comprariam produção de podcast'), 'oferta': (S, False, 'o que você vende'), 'nicho': (S, False, 'ex.: barbearia; obrigatório sem pedido')}, {}, {202: 'busca iniciada', 409: 'já existe uma busca em andamento', 429: 'limite'}),
 ('get', '/api/radar/prospects/:id', 'Radar', 'Empresa: análise do site, pesquisa, fotos, protótipo, mensagem e conversa', True, {}, {}, {200: 'empresa', 404: 'não encontrada'}),
 ('put', '/api/radar/prospects/:id', 'Radar', 'Edita mensagem, serviços, textos do protótipo, WhatsApp, anotações ou situação', True, {'message': (S, False, ''), 'services': (A, False, '[{ name, price }]'), 'headline': (S, False, ''), 'subheadline': (S, False, ''), 'about': (S, False, ''), 'whatsapp': (S, False, ''), 'notes': (S, False, ''), 'status': (S, False, 'novo|negociando|fechou|perdido|descartado')}, {}, {200: 'empresa', 409: 'não permitido'}),
 ('post', '/api/radar/prospects/:id/prepare', 'Radar', 'Manda para a IA de vendas: pesquisa e rascunho da mensagem; protótipo só quando a oferta é site (segundo plano)', True, {'oferta': (S, False, 'o que oferecer a esta empresa')}, {}, {202: 'pesquisando', 409: 'já pesquisando ou já enviada'}),
 ('post', '/api/radar/prospects/:id/send', 'Radar', 'Envia a primeira mensagem aprovada pelo WhatsApp do agente de vendas', True, {'message': (S, False, 'texto final (opcional)')}, {}, {200: 'empresa', 409: 'falta algo (agente, número, horário…)', 429: 'limite diário', 502: 'WhatsApp fora do ar'}),
 ('post', '/api/radar/prospects/:id/optout', 'Radar', 'Marca como "não contatar" (o número nunca mais é contatado)', True, {}, {}, {200: 'empresa'}),
 ('post', '/api/radar/prospects/:id/practice', 'Radar', 'Treino da negociação: você escreve como a empresa e a IA de vendas responde com a sua tabela e política (nada vai para o WhatsApp). {"reset": true} recomeça; {"receipt": true} simula o comprovante', True, {'text': (S, False, 'mensagem da empresa'), 'reset': (B, False, 'true recomeça o treino'), 'receipt': (B, False, 'true simula o envio do comprovante')}, {}, {200: 'resposta, anotações e oferta do treino', 429: 'limite de treinos ou da IA'}),
 ('get', '/api/radar/sales', 'Radar', 'Vendas do mês: negócios fechados, valores (fechado, recebido, comprovante a conferir, aguardando), últimos 6 meses e funil. format=csv baixa a planilha', True, {}, {'month': 'AAAA-MM (padrão: mês atual)', 'format': 'csv para planilha'}, {200: 'vendas', 400: 'mês inválido'}),
 ('delete', '/api/radar/prospects/:id', 'Radar', 'Remove a empresa da lista', True, {}, {}, {204: 'removida'}),
 ('get', '/p/:slug', 'Radar', 'Protótipo público do site (endereço secreto, não indexado)', False, {}, {}, {200: 'HTML', 404: 'não encontrado'}),
 ('get', '/pagar/:token', 'Radar', 'Página pública do Pix copia e cola gerado pela IA de vendas (valor fechado, QR Code)', False, {}, {}, {200: 'HTML', 404: 'não encontrada'}),
 ('post', '/api/webhooks/asaas', 'Radar', 'Webhook do Asaas: PAYMENT_RECEIVED/CONFIRMED marca a venda como paga e avisa a empresa. Header asaas-access-token = ASAAS_WEBHOOK_TOKEN', False, {'event': (S, True, ''), 'payment': (O, True, '{ id, externalReference }')}, {}, {200: 'recebido', 401: 'token inválido'}),
 ('get', '/p/:slug/foto/:i', 'Radar', 'Foto do protótipo (redireciona para a imagem)', False, {}, {}, {302: 'imagem', 404: 'não encontrada'}),
 ('get', '/p/sim-foto/:file', 'Radar', 'Ilustração do modo simulado', False, {}, {}, {200: 'SVG'}),
 ('post', '/webhook/whatsapp/:id', 'WhatsApp', 'Entrada de mensagens da Evolution API (cabeçalho x-webhook-secret do agente)', False, {}, {}, {200: 'ok', 404: 'segredo errado'}),
]

paths = {}
for method, path, tag, summary, auth, body, query, resp in R:
    p = re.sub(r':(\w+)', r'{\1}', path)
    op = {'tags': [tag], 'summary': summary, 'responses': {str(k): {'description': v} for k, v in resp.items()}}
    params = [{'name': n, 'in': 'path', 'required': True, 'schema': {'type': S}} for n in re.findall(r':(\w+)', path)]
    params += [{'name': n, 'in': 'query', 'required': False, 'description': d, 'schema': {'type': S}} for n, d in query.items()]
    if params: op['parameters'] = params
    if body:
        props = {k: {'type': v[0], **({'description': v[2]} if v[2] else {})} for k, v in body.items()}
        req = [k for k, v in body.items() if v[1]]
        op['requestBody'] = {'content': {'application/json': {'schema': {'type': O, 'properties': props, **({'required': req} if req else {})}}}}
    if auth:
        op['security'] = [{'bearer': []}]
        op['responses'].setdefault('401', {'description': 'sessão expirada'})
    paths.setdefault(p, {})[method] = op

spec = {'openapi': '3.0.3', 'info': {'title': 'Nexo API', 'version': '1.0.0', 'description': 'Erros vêm como { "error": "mensagem" }. Rotas com cadeado exigem Authorization: Bearer <token>.'},
        'components': {'securitySchemes': {'bearer': {'type': 'http', 'scheme': 'bearer', 'bearerFormat': 'JWT'}}}, 'paths': paths}
out = pathlib.Path(__file__).resolve().parent.parent / 'src/main/resources/openapi.json'
out.write_text(json.dumps(spec, ensure_ascii=False, indent=1))
print(f'{len(R)} rotas → {out}')
