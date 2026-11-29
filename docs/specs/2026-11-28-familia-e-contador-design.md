# Design — Agente familiar e Contador

Data: 2026-11-28
Revisão: 6 — correções da auditoria de estresse de 2026-11-29 (ver §13, §13.1 e §13.2)
Status: fechado para plano. Nenhum ponto em aberto neste documento; cada fase recebe seu próprio plano de implementação.
Escopo: uso pessoal de uma casa (três adultos). Não é produto distribuído.

## 1. Contexto

O app hoje é um agente pessoal, single-user, local-first: um banco Room (`agent.db`), nenhuma noção de conta, usuário, família ou compartilhamento. O único vínculo remoto existente é o "cérebro" num computador pareado, falado por WSS com certificado pinado por fingerprint.

O objetivo é acrescentar dois ambientes (pessoal e familiar) e um agente financeiro (Contador), sem transformar o app num sistema multi-tenant.

**Restrição de escopo, escrita para impedir over-engineering futuro:** uma casa, três adultos, um servidor próprio. Não há cadastro público, cobrança, multi-tenant, onboarding de estranhos, nem promessa de disponibilidade a terceiros. Toda decisão abaixo pode ser revista no dia em que isso mudar — e nesse dia ela será revista, não estendida.

## 2. Decisões

Cada linha é uma decisão fechada. Não há decisão pendente neste documento.

| # | Decisão | Motivo |
| --- | --- | --- |
| D1 | O estado compartilhado vive num servidor próprio (VPS ~US$5/mês) | Sempre ligado, roda o agente 24/7, funciona fora de casa |
| D2 | O servidor pode ler os dados da casa (sem E2EE) | Uso familiar; simplifica relatórios e rotinas; exige backup confiável |
| D3 | Arquitetura "dois cérebros": pessoal no aparelho, família na VPS | Preserva o offline e torna a fronteira pessoal/família física |
| D4 | Servidor em Bun + TypeScript; app continua Kotlin | `Bun.serve` + `bun:sqlite`, zero dependências, deploy de um arquivo |
| D5 | Ledger por eventos imutáveis, com os dois eixos separados e idempotência em toda entrada automática | Dupla contagem é impedida por três coisas juntas: separar caixa de competência, chave de idempotência por ocorrência e estorno em vez de edição |
| D6 | Divergência entre as duas implementações do ledger é contida por fixtures de conformidade compartilhadas | D4 implica duas implementações; as fixtures impedem divergência silenciosa |
| D7 | `adjustment` tem coluna `direction` (`credit`/`debit`); nenhum outro kind usa essa coluna | Mantém `amount_cents` sempre positivo e torna o sinal do ajuste explícito, sem exceção à regra |
| D8 | Estorno tem competência no mês do original quando o mês está aberto; no mês do estorno quando o mês está fechado. Grava `corrects_month` o evento cuja competência própria caia em mês já fechado **ou** cuja competência do original esteja em mês já fechado (o caso do estorno de original fechado com competência corrente) | Correção retroativa não reescreve mês fechado, mas continua visível na seção "ajustes posteriores" |
| D9 | Compra no cartão só pode ser estornada enquanto existir **ciclo sem nenhuma alocação de pagamento** e sem `snapshot`; ciclo tocado por pagamento não é estornado parcela a parcela — o valor já pago vira `income` na conta que pagou | O dinheiro já saiu; apagar a parcela mentiria sobre o extrato da fatura, e a alocação por ciclo (D23) não permite dizer qual parcela individual foi paga |
| D10 | `scheduled` pode ser quitado por `expense_cash` ou `card_purchase` | Pagar uma conta no cartão é fluxo normal e não pode virar achado de auditoria |
| D11 | Lembrete da casa é notificado por alarme local agendado no aparelho, sobre um cache de leitura | Sem push, essa é a única forma de o lembrete tocar com o app fechado |
| D12 | O sink remoto é escolhido por escopo: o **turno** pessoal nunca roda na casa e o turno familiar nunca roda no computador; o chat pessoal ainda alcança dados da casa pelas ferramentas `house_*` do §4 | Sem isso, o vínculo da casa sequestraria o turno pessoal e a fronteira do §3.2 deixaria de ser topológica |
| D13 | Não existe reemissão de `pass` no v1: reinstalar é nova identidade e novo convite | A chave privada não sobrevive ao uninstall; prometer reemissão seria prometer o impossível |
| D14 | Cada parcela tem competência no seu próprio `cycle_month`; `card_purchase` não tem efeito de competência no evento | O orçamento mensal precisa ver a parcela do mês, não a compra inteira no primeiro mês |
| D15 | `livre para gastar` subtrai a fatura em aberto **inteira** (inclusive o item privado), com vencimento até a data; o item privado sai dos relatórios e do orçamento, não do caixa | É o número que o app manda gastar; a casa deve a fatura inteira, então descontar só a parte não privada deixaria o número otimista |
| D16 | Caixinha é reserva virtual pura: não gera `ledger_event` e `reservado` vem só de `jar_entry` | Evita contar a mesma quantia em `saldo` e `reservado` sem invariante que amarre as duas |
| D17 | `fee` e `interest` são kinds próprios; em conta `credit` entram na fatura, nas demais movem o caixa | IOF, tarifa, anuidade e rotativo existem no extrato real e não cabiam em `adjustment` |
| D18 | Mês fechado é imutável: relatório = `snapshot` + linha separada de "ajustes posteriores" | O relatório passado não muda, e a correção continua visível em vez de sumir |
| D19 | Item privado entra no total da fatura, sai do orçamento e dos relatórios da casa, e o dono sempre o vê | O cartão é um só; privacidade de aplicação não pode falsificar o total |
| D20 | Membro novo vê o chat a partir da entrada; o piso é `member.joined_seq`, imposto pelo servidor, e cada aparelho tem seu próprio `chat_read.last_seq` | O histórico pode conter números de finanças ditas em texto, que `sees_finances` não protege; o cursor por membro faria um aparelho pular mensagens lidas em outro |
| D21 | Teto de gasto é em dinheiro (`monthly_budget_cents`), com tabela `model_price` e reserva por passo do turno | Token não é dinheiro; sem preço por modelo o teto não compara modelos diferentes |
| D22 | Backend confirmado: VPS + Bun, como D1/D3/D4. A decisão anterior de Cloudflare Workers + D1 + Durable Object (§2.1) está revertida | O agente precisa rodar 24/7 num processo só, com SQLite local e sem limite de execução por requisição |
| D23 | A alocação de `bill_payment` é derivada, nunca armazenada: pagamentos ordenados por `(occurred_on, created_at, id)` preenchem os ciclos em aberto do mais antigo para o mais novo. `account_id` é o cartão; `counter_account_id` é a conta que paga | Fecha a contradição entre "FIFO" e um `statement_id` escolhido pelo cliente, e permite pagamento que cobre dois ciclos |
| D24 | O `pass` é opaco e só o hash SHA-256 fica no servidor (`member_device.pass_hash`); não há como recuperá-lo | Sem o hash, o servidor não teria como autenticar; sem reemissão (D13), o convite é o único caminho |
| D25 | `member.joined_seq` é gravado no aceite e o servidor faz `since = max(since, member.joined_seq)` em toda leitura; `chat_read` guarda só o cursor por aparelho | D20 só vale se o piso for do servidor; o cliente pode mandar `0`, e `last_seq` por membro perderia mensagens no segundo aparelho |
| D26 | Qualquer GESTOR promove outro membro; o último GESTOR não pode ser rebaixado nem revogado, **nem pode ter o último `member_device` ativo revogado**. Se o único gestor perder o aparelho, o operador da VPS roda `bun admin.ts promote <member_id>` | Sem isso, um aparelho perdido tranca a casa para sempre |
| D27 | Dinheiro é sempre centavos inteiros; token é micros. A comparação do teto é feita em micros, com `budget_micros = monthly_budget_cents × 10.000` | 1 centavo = 10.000 micros; comparar as duas unidades direto erra por quatro ordens de grandeza |
| D28 | Chave do provedor não fica no SQLite: `household.api_key_ref` aponta para um arquivo `secrets/provider.key` (0600), fora do backup e nunca devolvido por API | D2 permite o servidor ler os dados; não obriga a chave a viver no mesmo arquivo do banco |
| D29 | `fam.sync` usa `since_ms` com sobreposição de 120 s e upsert idempotente; o cursor é o `server_time` da resposta | Relógio de parede não é cursor seguro; a sobreposição cobre transação que commitou com timestamp anterior ao snapshot |
| D30 | Ferramentas da casa têm prefixo `house_` (`house_task_add`, `house_reminder_set`, …); as ferramentas locais mantêm os nomes atuais | O runtime pessoal registra as duas famílias; sem prefixo, `task_add` seria ambíguo |
| D31 | O dedupe de importação é global por conta: a busca é por `(account_id, fingerprint, occurrence)` dentro da transação do lote; a unicidade de **linha** é `unique(batch_id, occurrence)` | `unique(batch_id, …)` sozinho nunca acha o lote anterior, e `unique(account_id, …)` impediria o segundo lote de registrar o `exists` |
| D32 | O aceite do convite é `POST /v1/house/accept`, sem `Bearer`, com `household_id`, `token`, `public_key`, `pass_hash` e `label`; devolve `member_id`, `member_device_id` e `joined_seq`. É a única rota sem `pass` e **não emite credencial** (D47) | Sem ela o QR é criado e nenhum aparelho entra; com o servidor emitindo o `pass`, uma resposta perdida queimava o convite e deixava o aparelho órfão |
| D33 | `invite` ganha `member_id` (nulo = membro novo) e `display_name`; convite de segundo aparelho reutiliza o membro, ignora `role`/`sees_finances` do convite e herda `joined_seq` | É a única forma de o servidor distinguir "novo membro" de "segundo aparelho", sem a qual a herança de `joined_seq` do §5.1 é falsa |
| D34 | `command_log` grava a resposta de `fam.member.invite` **redigida** (sem `token`); o replay devolve `invite_already_delivered`/`invite_expired` | O token é de uso único e TTL de 10 min (D24); persisti-lo em claro no banco e no backup anula a decisão |
| D35 | `links` é um documento JSON no `EncryptedSharedPreferences`, indexado por `type` (`brain\|house`), nunca uma tabela Room; o `pass` não entra no `agent.db` | O valor já vive no armazenamento cifrado (`RemoteSession.KEY = "remote_link"`); movê-lo para Room o colocaria em claro |
| D36 | O espelho `household.db` **não** copia `pass_hash` nem `public_key`: `member_device` é o subconjunto `(id, member_id, label, created_at, revoked_at, last_seen_at)` | Hash de credencial de todos os aparelhos em cada telefone é superfície de ataque offline sem uso legítimo |
| D37 | A resposta de toda escrita é projetada pelo chamador: `sees_finances = 0` recebe só o evento, nunca `statement`, total ou saldo | §5.2 já promete "só o evento criado"; devolver `statement` contradiz a permissão e vaza o total da fatura |
| D38 | `sees_finances = 0` lê os próprios itens privados por `fam.finance.report kind="meus_itens"`, sem totais e sem itens de outros | A exceção 2 do §5.2 e o critério 8 existem, mas não havia rota que os cumprisse |
| D39 | Recuar `account.opening_on` no import recalcula `opening_balance_cents` pela soma dos eventos de caixa na janela `[nova_data, data_antiga)`; sem o recálculo, o recuo é proibido | `saldo = opening_balance + eventos >= opening_on`; recuar a data sem ajustar o saldo conta os mesmos eventos duas vezes |
| D40 | Escritas do sistema usam `command_log.member_id = NULL` e `ledger_event.created_by_member_id = NULL`; `actor` é `system` ou `member` | `member_id = 0` viola a FK ligada (§7.4.2) e deixa o evento sem autor explícito |
| D41 | Chat sincroniza por `chat_message.updated_at`, incluindo tombstones; o espelho apaga `text`/`meta` em `deleted_at + 30 dias` | `fam.chat.since` por `seq` nunca entrega delete a aparelho offline, e o texto local sobreviveria ao prazo do §6.1 |
| D42 | `turn` é persistido com `status` (`queued\|running\|done\|failed`) e a chave de ferramenta é `cmd:<turn_id>:<step>`; no boot, `queued` é reenfileirado e `running` vira `failed` com o mesmo `turn_id` | Sem isso, reiniciar o processo perde a fila e o retry do turno duplica escritas com chaves novas |
| D43 | Configuração do ledger tem CRUD `fam.*` (`account`, `credit_card`, `category`, `budget`, `goal`, `jar`, `jar.entry`, `recurring`, `scheduled.list/upsert`), além das `house_finance_*` | A fase 5 não cria conta, cartão, categoria, orçamento, meta, caixinha nem regra sem essas rotas |
| D44 | Toda escrita de ledger e o job de fechamento compartilham uma transação `BEGIN IMMEDIATE` por casa; o `snapshot` é calculado e inserido nela, e `corrects_month` é decidido dentro dela | A fila do §6 só serializa turnos; escrita direta podia commitar entre o cálculo e o insert do `snapshot` |
| D45 | Rascunhos de chat e chaves de idempotência vivem em `outbox`/`chat_draft` no `household_outbox.db` (§3.3); full sync e `stale_cursor` preservam o `outbox` | "Nunca há reenvio automático" só vale se a chave sobreviver ao processo e ao sync destrutivo |
| D46 | OCR/PDF no servidor usa binários de sistema (`tesseract`/`pdftotext`) via `Bun.spawn`; o runtime Bun continua sem dependências; ausência do binário devolve `invalid_field` | D4 proíbe dependências de runtime, não um binário instalado no host; a fase 6 não fecha sem essa decisão |
| D47 | O `pass` é gerado no aparelho e o aceite envia `pass_hash`; o servidor grava o hash e nunca devolve o valor | O aceite vira repetível: resposta perdida depois do `used_at` não deixa o aparelho sem credencial, e o servidor continua sem conhecer o `pass` (D24) |
| D48 | `faturas em aberto até a data` = saldo devedor dos ciclos com `closing_on <= data` mais os vencidos; ciclo ainda aberto não entra, e o motivo vai em `assumptions` | Filtrar por `due_on` esconderia a fatura que fecha este mês e vence no próximo — o número que o app manda gastar ficaria otimista, que é o erro que D15 quer impedir |
| D49 | "Ajustes posteriores" é seção de exibição: não soma em `mes_fechado`, `anual`, `comparativo` nem `categorias`; o estorno de mês fechado conta uma vez, pela competência do mês corrente | Com D8, o estorno de original fechado já tem competência corrente; somá-lo também no mês fechado contaria duas vezes no ano |

### 2.1 Decisão revertida — backend

A memória do projeto (`Sistema casal: escopo e backend`) registra uma decisão anterior: Cloudflare Workers + D1 + Durable Object, agente rodando local em cada aparelho, FCM data-only como doorbell. Este documento **reverte** essa decisão em três pontos, e o faz de forma explícita para que ninguém leia as duas fontes e não saiba qual vale:

| Ponto | Antes | Agora | Por quê |
| --- | --- | --- | --- |
| Onde o agente da casa roda | Em cada aparelho, com estado no D1 | Na VPS, em um processo | O Durable Object cobra por duração e tem limite de execução; um turno com ferramentas pode passar dele. Um processo na VPS não tem esse teto |
| Backend | Workers + D1 + DO | VPS + Bun + `bun:sqlite` | Uma casa, três pessoas: um SQLite num arquivo é backup, restore e auditoria triviais. D1 exigiria export/import e não tem transação interativa |
| Aviso com app fechado | FCM data-only | Sem push para chat; alarme local para lembrete (D11) | FCM exige projeto Firebase, chave de servidor e um serviço a mais para três pessoas. O alarme local cobre lembrete; chat espera o app abrir |

O que **não** mudou da decisão anterior: convite por QR com token de uso único e TTL de 10 minutos, um identificador opaco por casa (o `spaceId` de antes; aqui, `household_id`), realtime com cursor e outbox, e trava de turno por casa (aqui, a fila única do §6).

## 3. Arquitetura

### 3.1 Dois cérebros

- **Ambiente pessoal:** o app como é hoje. Provider e chave configurados no aparelho. O ambiente familiar não lê nem escreve o `agent.db`.
- **Ambiente familiar:** um serviço na VPS que guarda o estado da casa e roda o agente. O celular fala com ele por WSS com certificado pinado por fingerprint, como hoje.
- **O que se reaproveita é o transporte, não o contrato de dados.** O `/v1/rpc` atual expõe `data.*`, que opera no schema do AppDb (`goal`, `task`, `memory`, `trigger`). A casa tem entidades que não existem ali (`statement`, `installment`, `ledger_event`), então ela fala um namespace próprio, `fam.*`, **com o mesmo formato de transporte** (WSS, `Bearer`, envelope com `seq`), mas num **link próprio**: outro pin, outro `pass`, outra sessão. Não é o mesmo socket do computador pareado.

Cada dado tem **uma** autoridade. Não há replicação bidirecional de estado, logo não há resolução de conflito.

O Contador **pessoal** acrescenta tabelas ao `agent.db` (contas, eventos, parcelas) e portanto exige migração Room v8→v9, na fase 3. "Nada muda em `agent.db`" vale para o ambiente familiar, não para o app inteiro.

### 3.2 Consequência central

O agente do chat familiar roda na VPS e não possui caminho de rede para o `agent.db` do celular. A separação pessoal/família não depende de prompt, flag ou disciplina: é topológica.

### 3.3 O que é espelhado no celular

O espelho mora num arquivo Room próprio, `household.db`, separado de `agent.db` e de `linked.db`. `linked.db` continua sendo o espelho do computador pareado e não é reutilizado para a casa.

| Dado | No aparelho | Regra |
| --- | --- | --- |
| Chat familiar | Espelhado, append-only | Sincroniza por `seq` e por `updated_at` (tombstones); escrito offline vira rascunho local |
| Tarefas, listas, lembretes | Cache de leitura | Somente leitura, com `cached_at`; toda escrita é online e confirmada pelo servidor |
| Ledger, faturas, relatórios | Não existe no aparelho | Lido do servidor a cada consulta; nunca cacheado, porque um número velho de saldo é pior que um erro de rede |
| Membros e papéis | Cache de leitura | Somente leitura; serve para renderizar autor e permissão offline. Convites não são espelhados |

- **Schema do espelho.** `household.db` v1 tem `household_meta(id, name, timezone, schema_version, cached_at)` — `timezone` é obrigatório porque o lembrete `repeat` é recalculado localmente no fuso da casa (§6.2) e o aparelho pode estar em outro; `cached_at` é o horário do último sync, exibido na tela, `member(id, display_name, role, sees_finances, joined_seq, revoked_at)` — `role` e `sees_finances` são do **membro**, não da casa —, `member_device(id, member_id, label, created_at, revoked_at, last_seen_at)` (sem `pass_hash` nem `public_key`, D36), `chat_message(id, seq, author_member_id, role, origin, text, meta, created_at, updated_at, deleted_at)`, `chat_read(member_device_id, last_seq)`, `task`, `list`, `list_item`, `reminder`, `chat_draft(id, text, meta, idempotency_key, created_at)`, `outbox(id, idempotency_key, op, payload_json, created_at)` e `sync_state(key, value)`.
  - `chat_message.updated_at` é o cursor de tombstone (D41); `text`/`meta` são anuláveis e o app os apaga em `deleted_at + 30 dias`.
  - O `outbox` guarda a chave de idempotência **antes** do primeiro envio; full sync, `stale_cursor` e migração de versão não o apagam (D45). O `chat_draft` é o rascunho offline; enviar move o rascunho para o `outbox` com a mesma chave.
  - A versão do espelho e a do servidor viajam em `sync_state`; enquanto o espelho for descartável, a migração do espelho é destrutiva e o app refaz o sync completo (`since_ms = 0`) ao detectar versão menor. `chat_draft` e `outbox` **não podem** viver no arquivo que a migração destrutiva recria: ficam em `household_outbox.db`, um Room separado, com migração aditiva e sem `fallbackToDestructiveMigration`.
- **Por que cache de leitura e não proibição.** Sem cache, a lista de compras fica indisponível exatamente no mercado, e o lembrete não pode ser agendado. O cache não conflita porque não aceita escrita: a tela mostra o estado do servidor com o horário do último sync e um botão "atualizar".
- **Escrita na casa.** Tarefa, lista, lembrete e lançamento da casa exigem servidor. A tela mantém o formulário preenchido com "tentar de novo"; **nunca há reenvio automático** — o usuário toca de novo, e a chave de idempotência da §7.4.2 impede duplicata. No ambiente pessoal, nada disso muda: tarefa, lembrete e lançamento pessoais continuam funcionando offline, no `agent.db`.
- **Purga:** ao sair da casa ou ser revogado, o aparelho apaga `household.db` — imediatamente se estiver online, na primeira conexão se não estiver.
- **Dois vínculos simultâneos.** Hoje `RemoteHub` guarda um único `"remote_link"` em `EncryptedSharedPreferences`. O armazenamento passa a ser um **documento JSON no mesmo armazenamento cifrado**, com uma entrada por `type` (`brain|house`), cada uma com seu próprio pin, `pass`, cursor e `updated_at` (D35). Não é tabela Room: o `pass` não pode sair do `EncryptedSharedPreferences`.
  - `RemoteHub` expõe dois acessores, `brain()` e `house()`, e mantém **um mapa de sessões por tipo**. `open(type)`/`stopSession(type)` não tocam no outro link; o `WakeChannel` é do `brain` e não é criado para `house`.
  - `AgentRuntime` deixa de ter um `remote` único: passa a ter `personalSink` e `householdSink` (D12). `personalSink` é o `RemoteSession` do `brain` quando `on`, senão o motor local; `householdSink` é o link da casa.
  - A migração lê o `"remote_link"` existente e o converte na entrada `brain`, sem pedir novo pareamento; `house` nasce vazia. O `house` guarda `householdId`, `urls`, `fp` e `pass`.
  - `RemoteSession` é dividida em **transporte** (WSS, pin, `call`, eventos) e **protocolo** (o handler de `data.*` do cérebro, ou o de `fam.*` da casa). A casa não reutiliza `AppDb` nem os handlers de card/health/`DeviceCommands` do cérebro.
- **Fonte de dados por ambiente na UI.** Hoje `MainActivity.kt:230` escolhe `remote?.db ?: g.db` e todas as telas recebem um único `AppDb`. A Rev.5 introduz um `EnvironmentDataSource` que resolve, por tela, `agent.db`, `linked.db` (cérebro) ou `household.db` (casa); as telas da casa leem o espelho e as de finanças chamam `fam.*` sem cache. Nenhuma tela recebe dois bancos ao mesmo tempo.

### 3.4 Contrato `fam.*`

Transporte igual ao atual (`/v1/rpc`, WSS, `Bearer pass`, evento com `seq`); o que muda é o namespace e o formato.

O aceite do convite é a única rota fora de `fam.*` e a única sem `Bearer` (D32); sem ela o aparelho não tem `pass` para autenticar:

| Método | Entrada | Saída |
| --- | --- | --- |
| `POST /v1/house/accept` (fora de `fam.*`, sem `Bearer`) | `household_id`, `token`, `public_key`, `pass_hash`, `label` | `member_id`, `member_device_id`, `joined_seq` (o `pass` nunca volta, D47) |
| `fam.sync` | `since_ms` (`0` na primeira vez), `limit` | `server_time`, `household`, `member`, `schema_version`, `tasks`, `lists`, `list_items`, `reminders`, `members`, `deleted` (ids por tabela) |
| `fam.chat.since` | `seq`, `updated_since` | `messages` (novas por `seq` ou alteradas por `updated_at`), `has_more`, `server_time` |
| `fam.chat.send` | `idempotency_key`, `text`, `meta` | `server_time`, `seq`, `message`, `turn_id` |
| `fam.chat.delete` / `.undelete` | `idempotency_key`, `message_id` | `message` (tombstone) |
| `fam.task.upsert` / `fam.task.delete` | `idempotency_key` + campos / `id` | `task`, `server_time` |
| `fam.list.upsert` / `.delete`, `fam.list_item.upsert` / `.delete` | idem | linha, `server_time` |
| `fam.reminder.upsert` / `.delete` | idem | linha, `server_time` |
| `fam.member.invite` | `idempotency_key`, `role`, `sees_finances`, `member_id` (opcional; novo aparelho), `display_name` (obrigatório se `member_id` ausente) | `token`, `expires_at`, `household_id`, `server_time` |
| `fam.member.revoke` | `idempotency_key`, `member_id` ou `member_device_id` | `ok`, `server_time` |
| `fam.member.update` | `idempotency_key`, `member_id`, `sees_finances` | `member`, `server_time` |
| `fam.member.set_role` | `idempotency_key`, `member_id`, `role` | `member`, `server_time` |
| `fam.member.leave` | `idempotency_key` | `ok`, `server_time` |
| `fam.household.update` | `idempotency_key`, `provider`, `model`, `monthly_budget_cents`, `emergency_multiple`, `api_key` (opcional, só escrita) | `household` sem a chave, `server_time` |
| `fam.ledger.post` / `fam.ledger.reverse` | `idempotency_key`, evento | `event`; `statement` afetado só se `sees_finances = 1`; `server_time` |
| `fam.scheduled.approve` / `.confirm` / `.skip` | `idempotency_key`, `scheduled_id`, `account_id`/`counter_account_id`/`installments` (no `confirm`, quando a linha ainda não os traz) | `scheduled` ou `event`, `server_time` |
| `fam.finance.report` | `kind`, `params` | `payload` com números, linhas e `assumptions`, `server_time` |
| `fam.import.create` | `idempotency_key`, `source`, `account_id`, `filename`, `content_base64` | `batch_id`, `server_time` |
| `fam.import.preview` / `.commit` | `batch_id`, linhas; `commit` exige `idempotency_key` | `rows` com status, `server_time` |
| `fam.account.upsert` / `.delete` / `.list` | `idempotency_key` + campos / `id` | `account`(s), `server_time` |
| `fam.credit_card.upsert` | `idempotency_key` + `account_id`, `limit_cents`, `closing_day`, `due_day` | `credit_card`, `server_time` |
| `fam.category.upsert` / `.delete` / `.list` | `idempotency_key` + campos / `id` | `category`(ies), `server_time` |
| `fam.budget.upsert` / `.delete` / `.list` | `idempotency_key` + `month`, `category_id`, `limit_cents` | `budget`(s), `server_time` |
| `fam.goal.upsert` / `.delete` / `.list` | `idempotency_key` + campos / `id` | `goal`(s), `server_time` |
| `fam.jar.upsert` / `.delete` / `.list` | `idempotency_key` + campos / `id` | `jar`(s), `server_time` |
| `fam.jar.entry` | `idempotency_key`, `jar_id`, `amount_cents`, `direction`, `occurred_on`, `event_id` (opcional) | `jar_entry`, `server_time` |
| `fam.recurring.upsert` / `.delete` / `.list` | `idempotency_key` + campos / `id` | `recurring`(s), `server_time` |
| `fam.scheduled.list` / `.upsert` / `.delete` | `from`, `to`, `status` / campos / `id` | `scheduled`(s), `server_time` |
| `fam.chat.read` | `last_seq` | `ok`, `server_time` |
| `fam.household.usage` | `month` | consumo por membro e modelo, `server_time` |
| `fam.finance.alerts` | `as_of` | `limit_alert` pendentes, `server_time` |
| `fam.finance.alerts.ack` | `idempotency_key`, `ids` | `ok`, `server_time` |
| `fam.household.audit` | `since` | `audit_finding` abertos (só GESTOR) |

Regras do contrato:

- Toda resposta de escrita devolve `server_time`; o aparelho usa esse valor como próximo `since_ms`, nunca o relógio local. Relógio de celular não é confiável para cursor. O sync relê uma sobreposição de 120 s (`max(0, since_ms - 120000)`) e faz upsert por `id`; a sobreposição é o que cobre uma transação que commitou com `updated_at` anterior ao snapshot (D29).
- **Projeção por chamador (D37).** A resposta de `fam.ledger.post`/`.reverse` e de qualquer escrita financeira é montada conforme quem chamou: `sees_finances = 0` recebe só `event`, sem `statement`, `total_cents`, saldo ou lista de parcelas; `sees_finances = 1` recebe o `statement` afetado. A regra vale para o envelope HTTP e para o evento de fan-out.
- Toda escrita exige `idempotency_key`, inclusive `fam.member.invite`, `fam.import.create` e `fam.import.commit`; repetir devolve a mesma resposta gravada em `command_log`. Exceções declaradas: `POST /v1/house/accept` é idempotente pelo token (D32/D47) e `fam.chat.read` é estado (`last_seq`), não operação. A chave de replay é escopada por `(household_id, member_id, idempotency_key)` — o mesmo `cmd:<uuid>` de outro membro não devolve a resposta alheia. Exceção: `fam.member.invite` grava a resposta **redigida** (sem `token`, D34); o replay devolve `invite_already_delivered` ou `invite_expired`.
- Erros são `{"error":"<code>","detail":...}`, com `code` em `unauthorized | device_revoked | forbidden | finance_forbidden | budget_exceeded | purchase_already_settled | stale_cursor | invalid_field | not_found | conflict | stale_version | already_reversed | cycle_closed | invite_missing | invite_expired | invite_used | invite_already_delivered | fingerprint_mismatch | rate_limited | payload_too_large`. `conflict`/`stale_version` carregam a linha atual no `detail`.
- **Cursor do socket.** O `seq` de fan-out é uma linha em `event_seq(household_id, seq, created_at)`, independente do `seq` do chat; a reconexão envia `last_seq` e o servidor reemite o que ficou para trás. Se o cliente não tiver `last_seq` (instalação nova, cache apagado) ou se ele for anterior à retenção de `event_seq` (90 dias), o servidor responde `stale_cursor` e o cliente faz `fam.sync` completo. Sem essa tabela, o `seq` do evento não tem como ser retomado.
- **Tombstones e sync.** `task`, `list`, `list_item`, `reminder` e `chat_message` carregam `updated_at`; `fam.sync` devolve tombstones dessas tabelas e `fam.chat.since` devolve linhas com `seq > seq` ou `updated_at > updated_since`, inclusive `deleted_at` preenchido (D41). Tombstones de task/list/list_item/reminder ficam 90 dias; `fam.sync` com `since_ms` mais antigo que isso responde `409 stale_cursor`, e o aparelho faz sync completo (`since_ms = 0`) substituindo o cache **sem apagar `outbox`/`chat_draft`** (D45).
- **Cabeçalho do sync.** `fam.sync` devolve também `household` (nome, timezone, `provider`/`model` sem chave), o `member` do chamador (`role`, `sees_finances`, `joined_seq`), `schema_version` do servidor e `server_time`. Sem isso o app não renderiza nome/papel nem detecta a versão menor para a migração destrutiva do espelho.
- **Paginação.** `fam.sync` e `fam.chat.since` aceitam `limit` (máximo 500) e `before`/`after`; `has_more` indica se há mais. `fam.chat.since` sem `limit` usa 200. Nenhuma resposta de lista é ilimitada.
- **Concorrência otimista.** `fam.task.upsert`, `fam.list_item.upsert`, `fam.reminder.upsert` e as configurações do ledger aceitam `rev` (o `updated_at` que o cliente leu); se a linha mudou, respondem `409 stale_version` com a linha atual no `detail`. É o que impede dois aparelhos de sobrescreverem um ao outro em silêncio.
- **Escrita atrás da fila não segura o turno pessoal.** Uma chamada `house_*` feita de dentro do turno pessoal responde `202` com `op_id`/`turn_id` quando precisa esperar a fila da casa; o turno pessoal continua e o resultado chega por `fam.turn.finished`/notificação local. O `call` de 30 s (`remote/Net.kt:213`) não pode ser o tempo de espera de um turno familiar inteiro.
- **Retenção.** `command_log` e `event_seq` ficam 90 dias; tombstones de chat ficam 30 dias (o `text` é anulado, a linha e o `seq` ficam); `token_usage` fica 24 meses. A poda roda no job diário, na mesma janela do fechamento. Sem isso o SQLite cresce sem limite e o backup fica caro.
- **Rate limit.** Além do convite, `fam.chat.send` e `fam.import.create` têm limite por membro: `fam.chat.send` 20/min e `fam.import.create` 6/hora, com os números revisáveis no plano da fase; acima, `429 rate_limited`. Com três pessoas é proteção contra loop de cliente, não contra abuso externo.
- A fila do §6 emite `fam.turn.queued` com a posição; é isso que a tela usa para mostrar "Ana está perguntando — sua mensagem entra na sequência". `fam.chat.send` devolve `turn_id` para o app correlacionar os deltas.

## 4. Ambientes e escopo

Ambiente é propriedade do dado, não da tela. A interface tem um seletor (Pessoal / Família) por ergonomia, mas o alcance de uma ação é definido pelo escopo da conversa.

- O **chat familiar** só alcança dados da casa.
- O **chat pessoal** alcança dados pessoais (locais) **e** dados da casa (via `fam.*`). Isso é requisito: criar uma tarefa para a família pelo chat pessoal.
- Toda escrita na casa originada do chat pessoal entra no feed familiar com autor e origem ("pelo chat pessoal"). O agente pessoal não age na casa em silêncio.
- **Como a origem vira feed.** Concluída a escrita, o servidor grava uma `chat_message(role = system, origin = personal, author_member_id = <quem pediu>)` com texto curto ("Ana criou a tarefa 'comprar leite' pelo chat pessoal") e o `seq` normal. É essa mensagem que aparece no feed; não há evento separado.
- **Duas portas, um único ponto de serialização.** A escrita vinda do chat pessoal passa pela mesma fila de execução da §6. Sem isso, a fila protegeria metade das escritas e a corrida que ela existe para impedir continuaria possível.
- **Roteamento do turno (D12).** `AgentRuntime` deixa de ter um sink único e passa a resolver por escopo: `personalSink` (computador pareado, se `on`; senão o motor local) e `householdSink` (casa). Turno pessoal usa `personalSink` e só ele; turno familiar usa `householdSink` e só ele.
- **`house_*` no turno pessoal remoto.** Quando o turno pessoal roda no computador pareado, o computador **não** recebe o `pass` da casa. As ferramentas `house_*` são registradas no aparelho como ferramentas **phone-side** (o mesmo mecanismo de `remote/DeviceTools.kt`, lista `PHONE_ONLY`) e expostas ao cérebro no turno; o telefone executa a chamada no `householdSink`, carimbando `origin = personal` e `author_member_id`. O computador vê o resultado da ferramenta, nunca a credencial. O turno continua sendo gerado pelo cérebro pessoal.
- **Desambiguação.** As ferramentas locais mantêm `task_add`, `reminder_set`, etc.; as da casa são `house_task_add`, `house_reminder_set`, etc. (D30). Se o pedido não disser o escopo ("adicionar leite"), o agente pergunta "pessoal ou da casa?" e não escolhe sozinho; a resposta vira o escopo da chamada.
- **Precedência declarada (muda o comportamento atual).** Computador ligado ⇒ o turno pessoal roda nele. Computador desligado, sem rede ou sem nenhum agente respondendo ⇒ o turno pessoal roda **localmente**, sem erro visível. Hoje `AgentRuntime.kt:668` faz `remote?.let { it.send(...); return }` e `RemoteSession` mostra "Still trying; your message is safe"; a Rev.5 substitui isso: o `personalSink` só é escolhido se o `brain` estiver conectado e saudável; caso contrário, o motor local assume, e a fila de retry do cérebro deixa de segurar a mensagem. A casa nunca recebe turno pessoal, em nenhuma configuração.
- **Seletor.** O seletor Pessoal/Família é persistido em DataStore, com default Pessoal; ele só escolhe a tela, nunca o escopo do dado.
- Nomes no código e no schema: `household`, `member`. Nunca `profile` (já significa grupo de contas em `data/Profiles.kt`) nem `owner` (já significa `user|agent` em `tasks`). Também não existe coluna `scope`: cada banco tem um escopo implícito (§7.4.1).
- Nomes que colidem e ficam declarados: `tasks` (pessoal, `Db.kt:68`) ≠ `task` (casa); `household.monthly_budget_cents` é teto de tokens, `budget.limit_cents` é orçamento por categoria; `reminder_set` (pessoal, só ajusta) ≠ `house_reminder_set` (cria). A UI e o prompt usam o nome qualificado.

## 5. Vínculo e permissões

### 5.1 Identidade

Identidade é o aparelho: um par de chaves gerado no primeiro uso e guardado no Keystore; a chave privada nunca sai do aparelho e nunca é exportada.

**O que a chave faz e o que ela não faz.** A chave não assina cada requisição: o `Bearer pass` continua sendo a credencial de transporte, como no protocolo atual. A chave pública serve para uma coisa só: ligar um `member` a um aparelho no momento do convite — ela é guardada (e `unique`) como identidade estável do aparelho para o operador, e não autentica requisição nenhuma no v1. É por isso que o `Bearer pass` continua sendo a única credencial de transporte. Quem quiser assinatura por requisição está pedindo outro protocolo, e isso não está no v1.

**Sem reemissão de `pass` (D13).** Reinstalar o app, limpar os dados ou trocar de aparelho cria uma identidade nova. O caminho é um convite novo do gestor; não há recuperação de `pass` por posse de chave. A tela de remoção diz isso antes de confirmar.

**Onde o `pass` vive.** O servidor não guarda o `pass` em claro: grava `member_device.pass_hash` (SHA-256) e compara no handshake (D24). O aparelho guarda o valor na entrada `house` do documento `links`, dentro do `EncryptedSharedPreferences` (D35); nunca em Room, nunca no `agent.db`. Perder o valor é perder o vínculo; não há "esqueci o pass".

**Vários aparelhos por pessoa.** Um membro pode ter celular e tablet. Por isso a chave mora em `member_device`, não em `member`: cada aparelho é uma linha, revogável individualmente.

**Convite.** O gestor abre Família → *Adicionar integrante* e escolhe entre **membro novo** e **novo aparelho de membro existente**. No primeiro caso, o servidor grava `invite` com `member_id = NULL`, `display_name` obrigatório, `role` e `sees_finances`; no segundo, exige `member_id` de um membro ativo, ignora `role`/`sees_finances` do corpo e usa os do membro. Em ambos: `token_hash` (SHA-256), `expires_at = agora + 10 min`, `attempts = 0`, `used_at = NULL`, e o token em claro é devolvido **uma vez** (D33). `role` é `GESTOR` ou `MEMBRO`; quando `GESTOR`, `sees_finances` é gravado como 1 e o valor enviado é ignorado. O QR contém URL da VPS, fingerprint do certificado, token e `household_id`.

O formato é `agent://pair` com um parâmetro de tipo, porque casa e cérebro são coisas diferentes. `Pairing.parseQr` (`remote/Pairing.kt:80`) já aceita uma oferta sem `brains`; quem exige `brains` não vazio é `Link.from` (`Pairing.kt:66`), então é lá — não no parse do QR — que a entrada da casa precisa de caminho próprio:

```
agent://pair?v=1&t=house&hid=<household_id>&u=<url1,url2>&fp=<sha256>&c=<token>
agent://pair?v=1&t=brain&mesh=<id>&node=<id>&name=<nome>&u=<urls>&fp=<sha>&c=<pass>
```

`Pairing.parseQr` passa a devolver `HouseLink(householdId, urls, fp, token)` quando `t=house` e mantém o fluxo de `pendingOffer` só para `t=brain`; `Link.from` não interpreta `t` e só é usado para a entrada `brain` — um link da casa nunca passa por ele, porque `brains` vazio o descartaria. A distinção acontece no QR, não no armazenamento. Convite ausente, expirado, já usado ou com `fp` diferente é recusado com `invite_missing`, `invite_expired`, `invite_used` e `fingerprint_mismatch`, respectivamente. Cada token aceita no máximo 10 tentativas por IP e 5 por minuto por casa; acima disso, `rate_limited`, e o token é queimado depois de 10 falhas (`invite.burned_at`, devolvendo `invite_expired`, não `invite_used`).

Ao aceitar, o aparelho gera o `pass` (256 bits aleatórios, guardados no `EncryptedSharedPreferences` antes do pedido) e chama `POST /v1/house/accept` (sem `Bearer`, D32) com `household_id`, `token`, `public_key`, `pass_hash` e `label`; o servidor valida o token, cria ou reutiliza o `member` conforme `invite.member_id`, cria `member_device` com o `pass_hash` recebido, marca `invite.used_at` e grava `member.joined_seq = max(seq)` da casa naquele instante — só na primeira entrada; um segundo aparelho herda o `joined_seq` do membro — e `chat_read(member_device_id).last_seq = member.joined_seq` (D20/D25). Toda leitura de chat faz `since = max(since, member.joined_seq)` no servidor. O aceite é idempotente pelo token (D47): o `pass` nunca volta na resposta, então repetir depois de `used_at` devolve `invite_used` sem prejuízo, porque o aparelho já tem o valor.

### 5.2 Papéis

Dois. Uma matriz de capacidades não se justifica para três pessoas.

- `GESTOR`: configura modelo e agente da casa, adiciona e revoga membros, promove membros, vê tudo da casa. **GESTOR implica `sees_finances = 1`**; o valor 0 em um gestor é rejeitado com `invalid_field`, e promover um membro grava 1.
- `MEMBRO`: usa tudo da casa, com um interruptor por membro `sees_finances`.

**Promoção e recuperação (D26).** Qualquer `GESTOR` pode promover um `MEMBRO` a `GESTOR` (`fam.member.set_role`). O último `GESTOR` ativo não pode ser rebaixado, revogado, nem ter o último `member_device` ativo revogado. Se o único gestor perder o aparelho, o operador da VPS — que já tem acesso ao servidor por D2 — roda `bun admin.ts promote <member_id>` no host; o comando é documentado na fase 0 e não é uma API. A casa nasce por `bun admin.ts init`, que cria o `household`, o primeiro `GESTOR` e o primeiro convite; `promote` só funciona depois que existem membros.

**Matriz de autorização.** Default deny; toda rota `fam.*` consulta esta tabela antes de ler o corpo.

| Rota | GESTOR | MEMBRO `sees_finances = 1` | MEMBRO `sees_finances = 0` |
| --- | --- | --- | --- |
| `fam.household.update`, `fam.member.invite/revoke/update/set_role`, `fam.household.audit`, `fam.household.usage` | sim | não | não |
| `fam.account.*`, `fam.credit_card.*`, `fam.budget.*` | sim | não | não |
| `fam.category.*`, `fam.goal.*`, `fam.jar.*`, `fam.recurring.*`, `fam.scheduled.*` | sim | sim | sim |
| `fam.ledger.post`, `fam.scheduled.approve/confirm/skip` | sim | sim | sim (resposta só com o evento quando houver) |
| `fam.ledger.reverse` | sim | autor do evento | autor do evento (resposta só com o evento) |
| `fam.import.*` | sim | sim | **não** (`finance_forbidden`) |
| `fam.finance.report` (todos os kinds, exceto `meus_itens`) e `fam.finance.alerts`/`.ack` | sim | sim | **não** (`finance_forbidden`) |
| `fam.finance.report kind="meus_itens"` | sim (vê os próprios) | sim (vê os próprios) | sim (vê os próprios) |
| `fam.chat.read`, `fam.chat.*`, `fam.task.*`, `fam.list*`, `fam.reminder.*`, `fam.member.leave` | sim | sim | sim |

**Onde a permissão é aplicada:** no servidor, em toda rota **de leitura** `fam.*` que toque o ledger. `finance_report`, extrato, saldo, fatura e qualquer leitura de `ledger_event` de um membro com `sees_finances = 0` retornam `403 finance_forbidden`, não uma lista vazia. A tela não é o ponto de aplicação.

**Escrita com `sees_finances = 0`:** pode lançar despesa e receita na casa (o ato de pagar não revela o saldo), mas não pode ler totais, extratos ou relatórios; a resposta da escrita devolve só o evento criado, sem `statement` (D37). O lançamento entra normalmente nos relatórios de quem vê finanças.

Três regras, declaradas:

1. O gestor não pode desligar o próprio `sees_finances` — seria a casa se trancando por fora; e GESTOR sempre tem 1.
2. Um membro com `sees_finances = 0` continua vendo os próprios itens privados de cartão (`private_to_member_id = ele`), porque foi ele que os criou (D19), pela rota `fam.finance.report kind="meus_itens"` (D38). Ele não vê o total da fatura nem os itens dos outros.
3. Só o autor do item privado ou um GESTOR pode definir/alterar `private_to_member_id` e estorná-lo; um membro não marca item alheio como privado nem estorna o item privado de outro.

O gestor **não** tem acesso ao ambiente pessoal dos outros: o livro pessoal nunca chega ao servidor.

### 5.3 Revogação

Revogar grava `member_device.revoked_at` e derruba a sessão WSS daquele aparelho. Revogar um membro grava `member.revoked_at`, revoga todos os seus `member_device` e derruba todas as sessões; o nome continua no histórico, porque autoria não se apaga. A partir daí o servidor responde `403 device_revoked` a qualquer requisição com aquele `pass`, com o mesmo envelope dos outros erros: `{"error":"device_revoked","detail":{"household_id":"..."}}`.

- **Sair.** `fam.member.leave` é a autoviolação: grava `member.revoked_at`, revoga todos os `member_device` do chamador, derruba as sessões e é recusado para o último `GESTOR`. O nome e a autoria continuam no histórico; o aparelho apaga o `household.db` e o `pass` como em qualquer revogação. Um gestor que sai precisa deixar outro gestor ativo.
- **Último gestor.** Revogar o último `member_device` ativo do último `GESTOR` é recusado com `invalid_field`; sem isso a proteção de D26 seria contornada revogando o aparelho em vez do membro, e a casa ficaria trancada.
- O aparelho que recebe `device_revoked` apaga `household.db` e o `pass`, e guarda só um aviso local com o nome da casa e a data da revogação — em `SettingsStore`, nunca no banco apagado. Rascunhos (`chat_draft`) e `outbox` pendentes morrem com o espelho; a tela avisa disso antes de confirmar a saída.
- **Aparelho offline.** "Sem rede" e "revogado" são distinguíveis porque a revogação é a única resposta que traz esse código; falha de rede não traz resposta. Enquanto não houver resposta, o aparelho mantém o cache e mostra "sem conexão com a casa". Se nunca mais conectar, a cópia local permanece — e a tela de remoção diz isso com essas palavras: "os dados já baixados neste aparelho não podem ser apagados remotamente".
- O que já foi baixado não é recuperável pelo servidor.

## 6. Chat familiar

- Mensagens append-only, com `seq` monotônico por casa (`unique(household_id, seq)`) e `author_member_id`. O `seq` é atribuído pelo servidor como `max(seq)+1` dentro da transação da fila; nenhum cliente escolhe `seq`.
- Fan-out por WSS para as sessões conectadas; a resposta é transmitida enquanto é escrita, em eventos `fam.chat.delta` com `turn_id`.
- **Uma fila de execução por casa, persistida.** Duas execuções concorrentes poderiam aplicar duas mutações simultâneas no mesmo saldo. Quem envia enquanto outro turno roda recebe `fam.turn.queued` com a posição e vê "Ana está perguntando — sua mensagem entra na sequência". A fila é um processo único no servidor, mas o `turn` é uma linha (`id, household_id, message_id, status, started_at, finished_at, error`) — não uma fila em memória. No boot, `queued` é reenfileirado e `running` vira `failed` com o mesmo `turn_id` (D42); sem isso, um reinício perde a mensagem já aceita e a posição deixa de valer.
- Modelo de IA e chave de API ficam no servidor, escolhidos pelo gestor (`household.provider`, `household.model`). Um modelo por casa. A chave é gravada em `secrets/provider.key` (0600); o banco guarda só `household.api_key_ref` (D28). `fam.household.update` aceita a chave e nunca a devolve; o backup do §11 exclui `secrets/`.
- **Consumo e teto (D21/D27).** `token_usage` acumula por membro, mês e modelo: `input_tokens`, `output_tokens` e `cost_micros`, calculado com `model_price` do modelo usado e com os preços congelados na linha (`input_micros_per_mtok`, `output_micros_per_mtok`). O teto é `household.monthly_budget_cents`, em centavos de real; a comparação é feita em micros: `budget_micros = monthly_budget_cents × 10_000`.
  - Antes de cada **chamada de modelo (passo do turno)** o servidor **reserva** o custo estimado: tokens de entrada já contados × preço de entrada + `max_output_tokens` × preço de saída, arredondado para cima. A reserva é refeita a cada passo; a de um turno só cobriria o primeiro.
  - Se `cost_micros + reserved_micros + reserva > budget_micros` em **qualquer passo**, o turno é interrompido com `409 budget_exceeded` e a mensagem não é aceita; se já estava rodando, o passo é abortado e o evento `fam.turn.finished` carrega o erro. O gestor libera aumentando o teto; não existe "rodar mesmo assim".
  - A reserva grava `reservation_expires_at = agora + 10 min`; se o processo morrer no meio do turno, a inicialização do servidor devolve ao teto toda reserva expirada. Ao terminar, a reserva é convertida no custo real e o excedente volta.
  - A tela mostra o consumo do mês por membro e por modelo: o custo é do dono da chave, e ele precisa ver de quem.
- Sem rede ou servidor fora: o chat pessoal segue inteiro; o familiar mostra offline e a mensagem fica em `chat_draft` com "tentar de novo". **Nunca há reenvio automático**, para não gerar duplicata fora de ordem. A `idempotency_key` é gerada **na criação do rascunho** e persistida no `outbox` antes do primeiro envio (D45); repetir o toque, matar o processo ou fazer full sync reutiliza a mesma chave, e `command_log` garante que não nascem duas linhas.
- **Sem push para o chat no v1.** Ninguém é avisado de mensagem com o app fechado. Consequência aceita e declarada: a mensagem não se perde, mas é vista quando alguém abre o app. Lembrete é a exceção e tem alarme local (D11, §6.2).
- **Anexos ficam fora do v1.** O chat familiar não tem imagem, arquivo nem áudio; `chat_message.meta` é só metadado de sistema. Um clipe de anexo na interface é proibido no v1 — melhor não ter o botão do que ter um botão que não envia. A fase 7 pode acrescentar `fam.chat.attach` com o mesmo `outbox`.

### 6.1 Apagar é desfazer, não bloquear

Qualquer membro apaga com confirmação e o conteúdo fica recuperável por 30 dias.

- A remoção grava `deleted_at` e `deleted_by_member_id` (tombstone): a mensagem sai da interface de todos, mas o texto permanece no servidor até o prazo vencer.
- Antes de 30 dias, o autor ou um `GESTOR` pode desfazer com `fam.chat.undelete`: `deleted_at` e `deleted_by_member_id` voltam a `NULL`, e o evento `fam.chat.restored` reexibe a mensagem. Depois do prazo, não há recuperação.
- Depois de 30 dias, um job diário sobrescreve `text` e `meta` com `NULL` e mantém a linha: o tombstone é necessário para a sincronização por `seq`. `text` é anulável no schema por causa disso.
- **No espelho.** Delete e undelete atualizam `chat_message.updated_at`; `fam.chat.since` entrega a linha com `deleted_at` (D41), e o aparelho apaga `text`/`meta` localmente em `deleted_at + 30 dias`, mesmo offline. O `seq` permanece para o cursor. Um aparelho que ficou offline recebe o tombstone quando voltar; se o `since` já passou da retenção, faz sync completo.
- O feed mostra "Ana apagou uma mensagem" — o fato de ter havido uma ação não é apagado, só o conteúdo.
- Desfazer protege mais que permissão: não impede ninguém de trabalhar e mantém o rastro.

O mesmo princípio vale para o ledger: "apagar" um lançamento cria um `reversal`, nunca uma remoção.

### 6.2 Lembrete da casa (D11)

Chamado explicitamente porque é a única notificação com app fechado:

- O aparelho sincroniza lembretes em que é `assignee_member_id` e agenda um alarme local por lembrete. O agendamento reutiliza o pipeline pessoal de `triggers/Reminders.kt` — `AlarmManager`, `BroadcastReceiver`, intensidade, DND, snooze e tela cheia — com o lembrete da casa como mais uma fonte; não se cria um segundo motor de notificação mais fraco. Como todo membro tem ao menos um `member_device` (é o aceite do convite), não existe o caso "membro sem aparelho"; um membro com todos os aparelhos revogados não recebe alarme.
- O sync acontece ao abrir o app, ao reconectar o WSS e uma vez por dia via `WorkManager` (janela de 15 minutos).
- **Limitação declarada:** lembrete criado por outro membro só é agendado no aparelho depois do próximo sync. Não há entrega instantânea. Para três pessoas numa casa, isso foi aceito em troca de não manter um serviço de push.
- Dois aparelhos do mesmo membro notificam os dois. Não há coordenação entre aparelhos; é consequência aceita de não haver push.
- Lembrete `repeat` é recalculado localmente a partir da mesma gramática de `recurring.schedule` (§7.4.2): `weekly:<0-6>`, `biweekly:<0-6>`, `monthly:<1-31>`, `yearly:<MM-DD>`, ou vazio para uma vez. `reminder.at` é epoch millis no fuso da casa; o aparelho converte para o fuso local do sistema.
- **Hora e passado.** A hora da ocorrência repetida é a hora local de `at` no fuso da casa (o horário de `at` é a âncora); `monthly:31` em mês de 30 dias cai no último dia. `at` no passado com `repeat` vazio dispara **uma vez** no próximo sync, marcado como "atrasado"; `at` no passado com `repeat` salta para a primeira ocorrência futura. Sem essa regra, um lembrete criado offline podia nunca tocar.
- **Fuso.** Dois aparelhos em fusos diferentes disparam no mesmo instante absoluto (o `at` é absoluto); a hora local exibida difere. É consequência declarada de o fuso da casa ser fixo.

## 7. O Contador

### 7.1 Princípio

Eventos imutáveis, visões derivadas. Correção é um evento novo (`reversal`) apontando para o original. Nada é editado nem apagado no lugar. Isso fornece desfazer, auditoria e ordem segura.

### 7.2 Os dois eixos

Não são duas listas de eventos: são dois **efeitos** que todo evento carrega. Um evento pode ter os dois, um, ou nenhum.

| `kind` | Efeito no caixa | Efeito na competência |
| --- | --- | --- |
| `income` | + valor | + valor, no mês de `occurred_on` |
| `expense_cash` | − valor na conta `account_id`; 0 se `account_id` for `NULL` (pago fora) | − valor, no mês de `occurred_on` |
| `card_purchase` | 0 | 0 no evento; cada `installment` dá − valor no seu `cycle_month` |
| `installment_advance` | 0 | 0; move parcelas de ciclo (efeito sobre `installment`) |
| `bill_payment` | − valor na conta pagadora (`counter_account_id`); o cartão (`account_id`) não move caixa | 0 |
| `transfer` | − valor na origem, + valor no destino | 0 |
| `fee` | conta `credit`: 0; demais: − valor | conta `credit`: − no `cycle_month`; demais: − no mês de `occurred_on` |
| `interest` | igual a `fee` | igual a `fee` |
| `reversal` | oposto do evento estornado | oposto do estornado; mês do original se aberto, mês do estorno se fechado, com `corrects_month` (D8) |
| `adjustment` | ± valor, conforme `direction` | ± valor, no mês de `occurred_on`; entra em "ajustes posteriores" quando o mês está fechado, mas não em relatórios de categoria |

A fatura é a única ponte: `card_purchase` gera parcelas na fatura; `bill_payment` quita a fatura e move o caixa, uma vez. `fee` e `interest` em conta `credit` também entram na fatura, sem parcela.

**Invariante fundadora:** a mesma despesa toca o caixa exatamente uma vez.

### 7.3 Valores, sinal e arredondamento

- Centavos em inteiro (`Long` no app, `INTEGER` no SQLite). Moeda única (BRL), sem câmbio no v1.
- **`amount_cents` é sempre positivo.** A direção vem de `kind`; a única exceção é `adjustment`, que carrega `direction` (`credit`/`debit`) — e ainda assim o valor é positivo (D7).
- `reversal` aponta para o original via `reverses_event_id`. Para `income`, `expense_cash`, `fee`, `interest`, `adjustment`, `transfer` e `bill_payment`, `amount_cents` é igual ao do original.
- Para `card_purchase`, `amount_cents` é a soma das parcelas de **ciclos sem nenhuma alocação de pagamento e sem `snapshot`**. As parcelas de ciclos já tocados por pagamento (ou fechados) permanecem; o valor delas é devolvido por um `income` criado na **mesma transação** do estorno, com `idempotency_key = reversal:<reversal_id>:refund`, creditado no `counter_account_id` do último `bill_payment` que alocou naqueles ciclos (se não houver conta pagadora, o estorno é recusado com `invalid_field`). O `reversal` não muda `competence_month` (`NULL`) nem grava `corrects_month`; a resposta devolve `reversal` e `refund_event_id` quando houver. Um evento admite no máximo um `reversal`, e um `reversal` não pode ser estornado.
- **Parcela:** as N−1 primeiras recebem `floor(total / N)` e a última recebe o resto. R$ 100,00 em 3× vira 33,33 + 33,33 + 33,34. Sem essa regra o invariante 1 do §7.9 é falso para qualquer valor que não divida exato.

### 7.4 Entidades

```
household(id, name, provider, model, api_key_ref, monthly_budget_cents, emergency_multiple, timezone, created_at, updated_at)
member(id, household_id, display_name, role, sees_finances, joined_at, joined_seq, created_at, revoked_at)
member_device(id, member_id, public_key, pass_hash, label, created_at, revoked_at, last_seen_at)
    unique(public_key)
    unique(pass_hash)
invite(id, household_id, member_id, display_name, token_hash, role, sees_finances, attempts,
       expires_at, used_at, burned_at, created_by_member_id, created_at)
    unique(token_hash)
    member_id: nulo = membro novo; preenchido = novo aparelho de membro existente (D33)

command_log(id, household_id, member_id, actor, idempotency_key, response_json, created_at)
    unique(household_id, COALESCE(member_id, 0), idempotency_key)
    member_id: nullable; NULL/ator system para escrita do servidor (D40)
    response_json: redigido para fam.member.invite (sem token, D34)

chat_message(id, household_id, seq, author_member_id, role, origin, text, meta,
             created_at, updated_at, deleted_at, deleted_by_member_id)
    unique(household_id, seq)
    role: user | assistant | system
    origin: household | personal
    text: nullable (apagado após 30 dias)
    updated_at: cursor de sync e de tombstone (D41)
chat_read(member_device_id, last_seq)
    PK = member_device_id

task(id, household_id, title, notes, assignee_member_id, due_at, status, created_by_member_id,
     created_at, updated_at, deleted_at)
    status: open | done | cancelled
list(id, household_id, name, kind, created_at, updated_at, deleted_at)
    kind: shopping | todo | other
list_item(id, list_id, text, qty, checked, added_by_member_id, created_at, updated_at, deleted_at)
    qty: TEXT, porque "2 kg" e "1 pacote" são respostas válidas
reminder(id, household_id, text, at, repeat, assignee_member_id, created_by_member_id,
         created_at, updated_at, deleted_at)

account(id, household_id, name, kind, opening_balance_cents, opening_on, archived, created_at)
    kind: cash | checking | savings | credit
    archived: continua no saldo histórico; sai das listas de seleção e de novos lançamentos
credit_card(account_id, limit_cents, closing_day, due_day, updated_at)
    PK = account_id, FK -> account(id)

scheduled(id, household_id, kind, description, amount_cents, due_on, account_id, counter_account_id,
          category_id, recurring_id, installments, status, paid_event_id, created_at, updated_at)
    kind: payable | receivable
    status: forecast | confirmed | paid | skipped
    counter_account_id: conta pagadora, obrigatória quando o confirm gera bill_payment
    installments: 1 por padrão quando o confirm gera card_purchase
    unique(recurring_id, due_on) where recurring_id is not null

ledger_event(id, household_id, kind, occurred_on, competence_month, cycle_month,
             amount_cents, direction, account_id, counter_account_id, statement_id,
             category_id, payer_member_id, created_by_member_id, private_to_member_id,
             description, reverses_event_id, corrects_month, source_scheduled_id,
             idempotency_key, created_at)
    kind: income | expense_cash | card_purchase | installment_advance | bill_payment
        | transfer | fee | interest | reversal | adjustment
    direction: credit | debit   (somente em adjustment)
    corrects_month: YYYY-MM, preenchido quando a competência própria ou a do original cai em mês com snapshot (D8)
    account_id: nullable somente em expense_cash pago fora (com payer_member_id)
    created_by_member_id: nullable; NULL = escrita do sistema (recorrência, fechamento, import) (D40)
    unique(household_id, idempotency_key) where idempotency_key is not null
    unique(reverses_event_id) where reverses_event_id is not null

installment(id, event_id, account_id, cycle_month, original_cycle_month, number, of,
            amount_cents, anticipated_by_event_id, reversed_by_event_id, created_at)
    unique(event_id, number)

statement(id, account_id, cycle_month, closing_on, due_on, total_cents, credit_cents, created_at, updated_at)
    unique(account_id, cycle_month)
    credit_cents: pagamento acima do saldo devedor, aplicado ao ciclo seguinte (M26)

recurring(id, household_id, kind, description, amount_cents, account_id, counter_account_id,
          category_id, schedule, start_on, end_on, auto_post, created_at)
    kind: income | expense_cash | card_purchase | transfer | bill_payment
    bill_payment exige account_id (cartão) e counter_account_id (conta pagadora)

category(id, household_id, name, parent_id, archived)
    unique(household_id, COALESCE(parent_id, 0), name)  -- NULL não colide no SQLite
budget(id, household_id, month, category_id, limit_cents)
    month: YYYY-MM
    unique(household_id, month, category_id)
goal(id, household_id, name, target_cents, due_on, priority, status, created_at)
    status: active | done | cancelled
jar(id, household_id, name, goal_id, recurring_id, account_id, target_cents, created_at)
jar_entry(id, jar_id, event_id, amount_cents, direction, recurring_id, occurrence_date, created_at)
    direction: credit | debit
    unique(jar_id, recurring_id, occurrence_date) where recurring_id is not null

import_batch(id, household_id, account_id, source, status, error, created_at)
    source: csv | ofx | pdf | ocr
    status: reviewing | done | cancelled | failed
import_row(id, batch_id, account_id, line_no, occurrence, raw, parsed_json, fingerprint, status,
           ledger_event_id, created_at)
    unique(batch_id, line_no)               -- a linha é do lote; occurrence é o ordinal do fingerprint; o dedupe é consulta (§7.11)
    status: new | probable_dup | exists | ignored | imported | failed

snapshot(id, household_id, month, schema_version, payload_json, created_at)
    unique(household_id, month)
audit_finding(id, household_id, kind, detail_key, detail, found_at, resolved_at)
    unique(household_id, kind, detail_key)
limit_alert(id, account_id, cycle_month, threshold, member_id, notified_at, delivered_at)
    unique(account_id, cycle_month, threshold, member_id)
    threshold: 80 | 95 | 100
    member_id: uma linha por membro com sees_finances = 1; o ack de um não cala o alerta do outro
    delivered_at: NULL até o app confirmar a entrega em fam.finance.alerts
token_usage(id, household_id, member_id, month, model, input_tokens, output_tokens,
            cost_micros, reserved_micros, reservation_expires_at,
            input_micros_per_mtok, output_micros_per_mtok, updated_at)
    unique(member_id, month, model)
model_price(provider, model, input_micros_per_mtok, output_micros_per_mtok, updated_at)
    PK = (provider, model)

turn(id, household_id, message_id, status, position, created_at, started_at, finished_at, error)
    status: queued | running | done | failed
event_seq(household_id, seq, created_at)
    PK = (household_id, seq)
outbox(id, idempotency_key, op, payload_json, created_at)   -- só no household_outbox.db (§3.3)
chat_draft(id, text, meta, idempotency_key, created_at)     -- só no household_outbox.db (§3.3)
```

#### 7.4.1 Onde cada tabela existe

Correção de uma frase imprecisa da Rev.2 ("as mesmas tabelas existem no app"): não existem. A divisão é:

| Conjunto | `agent.db` (pessoal) | Servidor (casa) |
| --- | --- | --- |
| `household`, `member`, `member_device`, `invite`, `command_log`, `chat_message`, `chat_read`, `token_usage`, `model_price`, `turn`, `event_seq` | não | sim |
| `outbox`, `chat_draft` | não | não (`household_outbox.db`, §3.3) |
| `task`, `list`, `list_item`, `reminder` | não | sim |
| `account`, `credit_card`, `scheduled`, `ledger_event`, `installment`, `statement`, `recurring`, `category`, `budget`, `goal`, `jar`, `jar_entry`, `import_batch`, `import_row`, `snapshot`, `audit_finding`, `limit_alert` | sim, sem `household_id` e sem colunas `*_member_id` | sim, com `household_id` |

- No espelho, `member_device` é o subconjunto `(id, member_id, label, created_at, revoked_at, last_seen_at)`; `pass_hash` e `public_key` **nunca** são copiados (D36). O `household.db` não tem `invite`, `command_log`, `token_usage` nem `model_price` — nada disso é do aparelho.

**As tabelas pessoais existentes não são substituídas nem renomeadas.** `tasks` (`Db.kt:68`), `reminder_state` (`Db.kt:114`), `triggers`, `goals` e as demais continuam no `agent.db` e continuam alimentando tarefa, lembrete e rotina pessoais offline; o Contador pessoal acrescenta as tabelas de ledger ao lado delas. O que não existe no `agent.db` são as tabelas **da casa** (`task` singular, `list`, `reminder` com `household_id` etc.), que vivem só no servidor e no espelho `household.db`.

`payer_member_id`, `created_by_member_id` e `private_to_member_id` **não existem** no `agent.db`: no livro pessoal o autor é sempre o dono do aparelho e não há item privado. O motor é o mesmo; o schema do aparelho é um subconjunto.

#### 7.4.2 Regras que o schema sozinho não expressa

- `occurred_on` é `YYYY-MM-DD` (data civil, não instante); `competence_month` e `cycle_month` são `YYYY-MM`; timestamps são epoch millis.
- **Competência (D14).** `card_purchase` tem `competence_month = NULL`; a competência vem de cada parcela, no seu `cycle_month`. `income`, `expense_cash` e `adjustment` têm competência no mês de `occurred_on`. `bill_payment` e `transfer` têm `competence_month = NULL`. `fee`/`interest` seguem a regra do §7.2. `reversal` tem competência derivada do original (D8): mês do original se aberto; mês do estorno se fechado.
  - **`corrects_month` (D8).** O servidor grava `corrects_month` quando a competência **própria** do evento cai em mês com `snapshot` **ou** quando a competência do **original** estornado está em mês com `snapshot` (o caso do estorno de original fechado com competência corrente). Vale para estorno, ajuste, lançamento retroativo e linha importada. É `NULL` para `card_purchase` (não tem competência) e para o estorno dele.
- **`cycle_month` é o mês de `due_on`**, nunca o mês da compra nem o do fechamento. Todo relatório declara se usa `occurred_on` ou `competence_month`.
- **Ciclo do cartão.** `household.timezone` existe e é sempre `America/Sao_Paulo` no v1; outro valor é rejeitado na escrita. A regra é do servidor, não do aparelho.
  - `fechamento(conta, mês)` = dia `min(closing_day, último dia do mês)`.
  - Uma compra com data `d` pertence ao ciclo cujo `closing_on` é o primeiro fechamento `>= d` (o dia do fechamento inclusive).
  - `due_on` = `min(due_day, último dia do mês de vencimento)`, no mês do fechamento se `due_day > closing_day`, senão no mês seguinte.
  - `closing_day = 31` em fevereiro fecha no dia 28 (ou 29). Não existe "dia 31" inválido: sempre o último dia do mês.
  - Compra feita depois do fechamento cai no ciclo seguinte; é a regra, não uma exceção.
- **Herança do estorno (D8).** `reversal` não carrega `account_id`, `counter_account_id`, `statement_id`, `cycle_month`, `category_id` nem `payer_member_id`: a projeção lê esses campos do evento original. Assim o estorno de uma `transfer` reverte os dois lados, e o de um `bill_payment` devolve o valor à fatura certa e move o caixa de volta pela conta pagadora. `reversal` criado com esses campos preenchidos é rejeitado na escrita; `corrects_month` é a única coluna própria, obrigatória quando a competência própria **ou** a do original cai em mês com `snapshot` (nunca para `card_purchase`, que não tem competência).
- **Estorno por kind (D9).**
  - `expense_cash`, `income`, `adjustment`: `reversal` direto, efeito oposto nos dois eixos.
  - `fee`/`interest`: `reversal` direto **somente** se o `cycle_month` do original não tem `snapshot`; em ciclo fechado é recusado com `cycle_closed`, porque o total do ciclo não pode ser reescrito (D18). A correção vira `adjustment`/`income` no mês corrente, com `corrects_month` do mês fechado.
  - `transfer`: reverte origem e destino.
  - `bill_payment`: reverte o pagamento; a fatura volta a ficar em aberto pelo valor estornado, e a alocação derivada se recalcula. Se o pagamento quitou um `scheduled` (`paid_event_id`), o `scheduled` volta a `confirmed` e `paid_event_id` é limpo (M25).
  - `card_purchase`: permitido **somente** enquanto existir **ciclo sem nenhuma alocação de pagamento** e sem `snapshot`. As parcelas desses ciclos recebem `reversed_by_event_id`; as parcelas de ciclos já tocados por pagamento (ou fechados) permanecem, e o valor delas é devolvido por um `income` na mesma transação, com `idempotency_key = reversal:<reversal_id>:refund`, creditado no `counter_account_id` do último `bill_payment` que alocou naqueles ciclos (sem conta pagadora, o estorno é recusado com `invalid_field`). O `reversal` tem `amount_cents` = soma das parcelas estornadas, efeito de caixa 0 (a compra não moveu caixa) e `corrects_month = NULL`; a resposta devolve `refund_event_id` quando houver. Com todos os ciclos pagos ou fechados, o estorno é recusado com `409 purchase_already_settled`.
  - `installment_advance`: reverte movendo as parcelas de volta ao `original_cycle_month`, desde que o ciclo de origem ainda esteja aberto; se ele já fechou, a reversão é recusada com `cycle_closed`, porque moveria uma fatura fechada (D18).
- **Campos obrigatórios por kind.** `transfer` exige `counter_account_id` (conta da mesma casa) e proíbe `statement_id`; `bill_payment` exige `account_id` (cartão) e `counter_account_id` (conta pagadora), e proíbe `statement_id`/`cycle_month` — a alocação é derivada (D23); `card_purchase` exige `account_id` de conta `credit`; se o ciclo calculado já tem `snapshot`, a compra entra no ciclo aberto seguinte, com `occurred_on` preservado e aviso ao usuário; `installment_advance` exige `account_id` de conta `credit` e proíbe `counter_account_id`/`statement_id`; `fee` e `interest` exigem `account_id`; em conta `credit`, exigem `cycle_month` de ciclo aberto, e em conta não `credit` proíbem `cycle_month`; `adjustment` exige `direction` e é rejeitado em conta `credit`; `income` exige `account_id` e proíbe `counter_account_id`/`statement_id`; `expense_cash` exige `account_id` **ou**, quando pago de conta pessoal, `account_id = NULL` e `payer_member_id` preenchido; `income`, `expense_cash` e `transfer` não aceitam conta `credit` em nenhum dos lados (`invalid_field`); `private_to_member_id` só existe em `card_purchase`; `reversal` não carrega nenhum desses campos (herda do original).
- **Idempotência.** `idempotency_key` é obrigatória em toda escrita automática e em toda escrita vinda do app, com os formatos: `recurring:<recurring_id>:<occurrence_date>`, `scheduled-confirm:<scheduled_id>`, `scheduled-skip:<scheduled_id>`, `import:<batch_id>:<row_id>`, `import:<batch_id>:commit`, `reversal:<reversal_id>:refund`, `cmd:<uuid>` (app) e `cmd:<turn_id>:<step>` (ferramenta dentro de um turno). `occurrence_date` é sempre o `due_on` da linha gerada. Repetir a chave devolve a resposta gravada em `command_log`, sem criar linha nova; quando a escrita gera evento de ledger, a mesma chave também fica em `ledger_event.idempotency_key`, e as duas unicidades valem. Escritas do próprio servidor (recorrência, fechamento, import) usam `member_id = NULL` e `actor = system` no `command_log` (D40); o autor do `ledger_event` também é `NULL`. Confirmar e pular usam chaves distintas, então um `skip` depois de um `confirm` não devolve a resposta do confirm.
- **`scheduled` e recorrência.** `recurring` gera uma linha em `scheduled` por ocorrência; `due_on` é a data da ocorrência (não há deslocamento por dia útil no v1), e `unique(recurring_id, due_on)` é a defesa contra job repetido. `scheduled.account_id` pode ser `NULL` enquanto `status = forecast`, e é obrigatório em `confirmed` e `paid`. `fam.scheduled.approve` aceita `account_id` e `counter_account_id` para preencher uma linha gerada, e `fam.scheduled.confirm` decide o kind do evento pela conta: cartão ⇒ `card_purchase` com `installments` (padrão 1); conta não `credit` ⇒ `expense_cash`. `counter_account_id` é obrigatório quando o `scheduled` veio de `recurring` de `bill_payment`.
  - **Transições.** `forecast` = gerado, não aprovado; `confirmed` = aprovado, **sem evento** (a conta está comprometida, mas o dinheiro ainda não saiu); `paid` = evento criado, `paid_event_id` preenchido; `skipped` = cancelado. `fam.scheduled.approve` leva `forecast → confirmed`; `fam.scheduled.confirm` leva `forecast|confirmed → paid` e cria o evento na mesma transação; `fam.scheduled.skip` só aceita `forecast|confirmed`. `livre para gastar` subtrai `forecast` e `confirmed`, nunca `paid` — o evento de `paid` já moveu o caixa, e subtrair os dois contaria duas vezes.
- **Catch-up de recorrência.** O gerador roda ao subir o servidor e uma vez por dia. Se ficou tempo parado, gera no máximo as 12 ocorrências mais recentes vencidas (mais antigas que isso são registradas num `audit_finding` e não geradas) e marca `start_on` como não retroativo: nenhuma ocorrência anterior a `start_on` é gerada. A ausência de geração não move saldo; o `scheduled` perdido não é inventado.
- **`statement.total_cents` é cache derivado**, reconstruído a cada escrita que toque um ciclo **sem `snapshot`**: soma das parcelas ativas (`reversed_by_event_id IS NULL`) do ciclo mais soma de `fee`/`interest` com aquele `cycle_month` naquele cartão **que não tenham `reversal`** (`NOT EXISTS reversal` apontando para o fee/interest). Ciclo com `snapshot` não é reconstruído (D18); `statement` não guarda estado de pagamento, que é derivado dos eventos e da alocação. `credit_cents` é o excesso de pagamento e abate o próximo ciclo; o limite disponível nunca passa de `limit_cents`.
- **`recurring.schedule`** tem gramática fechada: `weekly:<0-6>`, `biweekly:<0-6>`, `monthly:<1-31>`, `yearly:<MM-DD>`. Texto livre é rejeitado. `monthly:31` em mês de 30 dias cai no último dia. `reminder.repeat` usa a mesma gramática.
- **`snapshot.schema_version`** permite que um snapshot da v1 seja lido pela v2.
- **Preço de modelo.** `model_price` é semeada por `bun admin.ts seed-prices` e atualizada pelo operador; `household.provider`/`household.model` só aceitam par presente na tabela, e o turno usa os preços congelados na linha de `token_usage`. Sem isso o teto em micros não tem preço para comparar.
- **Fechamento por job.** O `snapshot` é gravado por um job no dia 1 às 00:05 do fuso da casa, não na "primeira abertura" (o servidor não tem abertura). Se o job falhar, a próxima execução fecha **todos** os meses pendentes, do mês seguinte ao último `snapshot` até o mês anterior, um por transação `BEGIN IMMEDIATE` (D44); `unique(household_id, month)` impede duplicata. Acima de 24 meses pendentes, o job grava um `audit_finding` e exige fechamento manual — não tenta fechar anos de uma vez.
  - O cálculo do payload e o `INSERT` do `snapshot` acontecem na mesma transação; uma escrita de ledger espera o lock e, ao entrar, vê o snapshot e grava `corrects_month`. É isso que impede a escrita de cair entre o cálculo e o fechamento (B13).
- **Importação histórica e `opening_on`.** O invariante 8 do §7.9 vale, com uma exceção declarada: um `import` pode recuar `account.opening_on` para a data da linha mais antiga do lote, desde que não exista evento anterior à nova data. Ao recuar, o servidor recalcula `opening_balance_cents = opening_balance_cents − soma dos eventos de caixa com occurred_on em [nova_data, opening_on_antiga)`, na mesma transação (D39); sem o recálculo, o recuo é proibido com `invalid_field`, porque os eventos da janela passariam a contar duas vezes. A operação grava `audit_finding` com as duas datas e o delta.
- **Unicidade parcial e por expressão.** O que o schema acima escreve como `unique(...) where ...` ou com `COALESCE(...)` é `CREATE UNIQUE INDEX` (parcial e por expressão); o SQLite não aceita nenhum dos dois como constraint de tabela.
- **Chaves estrangeiras ligadas.** O servidor executa `PRAGMA foreign_keys = ON` e `PRAGMA journal_mode = WAL` em toda conexão; sem isso as FKs são decorativas.
- **Soft delete para sync.** `task`, `list`, `list_item`, `reminder` e `chat_message` têm `deleted_at`; o sync entrega os tombstones e o aparelho apaga a linha local. Para chat, o cursor é `updated_at` (D41), porque delete/undelete não criam `seq` novo.
- **Piso do chat.** `member.joined_seq` é gravado uma vez no aceite e nunca recua; `chat_read` guarda o cursor de cada `member_device` e é atualizado por `fam.chat.read {last_seq}`. O servidor aplica `max(since, joined_seq)` e não confia no `since` do cliente (D20/D25); não-lidas = mensagens com `seq > chat_read.last_seq` e `deleted_at IS NULL`.

### 7.5 Cartão e fatura

- Compra parcelada: um `card_purchase` e N `installment`, um por ciclo, com a regra de arredondamento do §7.3. Cada parcela tem `cycle_month` próprio (D14).
- **Parcela antecipada:** na criação, `original_cycle_month = cycle_month`; um `installment_advance` move parcelas futuras para o próximo ciclo aberto (o corrente, se ainda não fechou), gravando `anticipated_by_event_id` em cada parcela movida, `original_cycle_month` na primeira antecipação e o `cycle_month` de destino nelas. O `statement` de origem e o de destino são reconstruídos. `amount_cents` do `installment_advance` é a soma das parcelas movidas; o evento nomeia a compra (pelo `account_id` do cartão) e as parcelas (`installment_ids`) ou, quando a lista vem vazia, todas as parcelas daquela compra com `cycle_month` posterior ao ciclo de destino. A antecipação não muda o valor de parcela nenhuma. Uma segunda antecipação da mesma parcela é recusada (`invalid_field`), porque o destino já não é futuro; o estorno devolve cada parcela ao seu `original_cycle_month`.
- **Pagamento e alocação (D23).** `bill_payment` tem `account_id` = cartão e `counter_account_id` = conta que paga. A alocação é **derivada**, não armazenada: os pagamentos não estornados são ordenados por `(occurred_on, created_at, id)` e cada valor preenche os ciclos com saldo devedor do cartão, do `due_on` mais antigo para o mais novo; um pagamento pode atravessar dois ciclos. Pagar um ciclo já fechado não altera o `snapshot` dele — só o saldo devedor e o caixa. Um ciclo está pago quando as alocações que o cobrem somam `total_cents`. A fatura pode estar paga em parte, e não existe `statement_id` escolhido pelo cliente.
- **Limite disponível** = `limit_cents` − saldo devedor, onde saldo devedor = soma de `total_cents` dos ciclos com saldo em aberto − soma das alocações − `credit_cents`. Pagamento parcial libera limite na proporção paga. Pagamento acima do saldo devedor não é erro: o excedente vira `statement.credit_cents` **na linha do ciclo que recebeu o pagamento** e abate o ciclo seguinte na alocação, sem reduzir o `total_cents` de ninguém; a soma de `credit_cents` entra uma única vez na fórmula do saldo devedor, senão o crédito seria abatido duas vezes. `limite disponível` é limitado a `[0, limit_cents]`.
- **Alertas de uso do limite** em 80%, 95% e 100%: a linha em `limit_alert(account_id, cycle_month, threshold)` é gravada na primeira vez que a faixa é cruzada e impede repetição; a entrega é local, na próxima abertura do app ou no próximo sync (não há push). `fam.finance.alerts` devolve as faixas com `delivered_at IS NULL` e o app confirma por `fam.finance.alerts.ack`, que grava `delivered_at`; sem esse ack, a reconexão repetiria o alerta. A notificação diz o cartão, o ciclo e a faixa.
- **Item privado (D19).** `private_to_member_id` marca o dono.
  - Entra em `statement.total_cents` e no saldo devedor — o cartão é um só, e o total não pode mentir.
  - Sai dos relatórios e do cálculo de orçamento da casa: `finance_report` filtra `private_to_member_id IS NULL OR private_to_member_id = caller`, e `livre para gastar` subtrai a fatura em aberto **inteira**, inclusive o item privado (D15) — a casa deve esse dinheiro; o que sai é a linha dos relatórios e do orçamento por categoria, não o caixa.
  - O dono vê o próprio item em "meus itens"; os outros membros não o veem em lugar nenhum, nem no total discriminado (veem o total da fatura, não a linha).
  - **`snapshot` e item privado.** O `payload_json` guarda os totais por categoria **sem** os itens privados e, à parte, uma seção `private_by_member` (ids e valores do dono). `mes_fechado` monta a resposta por chamador: cada membro recebe o payload sem a seção dos outros e com a própria; o `snapshot` continua imutável porque nada dele é recalculado.
  - **Reembolso de item privado.** O `income` de reembolso (§7.3) herda o `private_to_member_id` do original, senão o valor apareceria em `categorias` e `resumo` de quem não deveria vê-lo.
  - Quem paga é a casa: o item usa o cartão da casa, e não há reembolso nem rateio no v1 (§10). O `payer_member_id` registra quem fez a compra, não quem deve.
  - A privacidade é de aplicação, não criptográfica: o servidor, por D2, pode ler. É a única exceção à regra de que o livro pessoal não chega ao servidor, e ela é deliberada.

### 7.6 Recorrência

Template + gerador. `recurring` cria uma linha em `scheduled` por ocorrência, com `due_on` calculado da gramática.

- **`auto_post` tem um caminho só.** Toda ocorrência nasce como `scheduled`; com `auto_post = 1`, a mesma transação grava o `scheduled` com `status = paid` e o `ledger_event` com `source_scheduled_id` e `idempotency_key = recurring:<recurring_id>:<occurrence_date>`. Não existe evento de recorrência sem a linha `scheduled` — é isso que mantém `unique(recurring_id, due_on)` como a defesa de duplicata. Receita pode ligar `auto_post` por padrão (salário é previsível); despesa nasce com 0, porque uma rotina errada move o saldo sem ninguém ter olhado.
- **Despesa** nasce como `scheduled` com `status = forecast` e só vira `ledger_event` quando confirmada (`fam.scheduled.confirm`) — ou automaticamente, se o gestor ligar `auto_post`.
- Lançamento vindo de `scheduled` carrega `source_scheduled_id` e pode ser estornado em bloco se a regra estava errada.
- `scheduled` com `recurring_id` não pode ser apagado: vira `skipped`, para o gerador não recriar a mesma ocorrência.
- A idempotência `(recurring_id, occurrence_date)` — implementada como `unique(recurring_id, due_on)` — é a defesa principal contra duplicata: o job pode rodar duas vezes, reiniciar ou repetir o período sem duplicar lançamento. O catch-up do §7.4.2 limita o que é gerado depois de uma parada.
- `recurring.kind` é o kind do ledger gerado (`income`, `expense_cash`, `card_purchase`, `transfer`, `bill_payment`). Recorrência de `card_purchase` gera compra de uma parcela por ocorrência; parcelamento não é recorrente, é compra única. Recorrência de `bill_payment` exige `account_id` (cartão) e `counter_account_id` (conta pagadora) e gera um `scheduled` `payable` por fatura; confirmar posta o pagamento e a alocação derivada se recalcula.

### 7.7 Caixinhas e os números

Caixinha é reserva virtual (D16), não conta: não gera `ledger_event`, não aparece no extrato do banco e não altera `saldo`. `jar_entry` é a única fonte de `reservado`; `event_id` é preenchido quando o aporte veio de um lançamento que o usuário quis ligar (ex.: sobra do mês), e é `NULL` no aporte manual.

- `jar.recurring_id` liga a caixinha a um aporte automático: cada ocorrência gera um `jar_entry` com `direction = credit`, idempotente por `(jar_id, recurring_id, occurrence_date)`. Só `recurring` de `income` e `transfer` pode alimentar caixinha — nos outros kinds o dinheiro já saiu do caixa e reservá-lo outra vez contaria duas vezes em `disponível`; quando a mesma ocorrência também gera `ledger_event`, o `jar_entry` grava `event_id` e fica ligado a ele. Aporte e retirada manuais usam `fam.jar.entry` (§3.4).
- A "caixinha da fatura" é a mesma mecânica, com `goal_id = NULL`, `account_id` = cartão e `target_cents` = fatura estimada. O alvo é recalculado quando o `statement` do ciclo muda; o valor guardado é o último conhecido.

Cinco números, cada um com um nome, porque "disponível" significando duas coisas é como um app de dinheiro perde a confiança:

- `saldo` = soma de `opening_balance_cents` + eventos de caixa de cada conta **não `credit`**, considerando apenas eventos com `occurred_on >= opening_on`. Conta `credit` não entra: a dívida dela é a fatura, não um saldo negativo.
- `reservado` = soma de `jar_entry` (`credit` − `debit`).
- `disponível` = `saldo` − `reservado`.
- `faturas em aberto` = soma dos saldos devedores dos cartões nos ciclos com `closing_on <= data` mais os ciclos vencidos, **incluindo** o item privado (D15/D48). O ciclo ainda aberto não entra, e `assumptions` diz que ele existe; o item privado é excluído dos relatórios e do orçamento, não do caixa.
- `livre para gastar até <data>` = `disponível` − `scheduled` (`payable`, `forecast` ou `confirmed`) com `due_on` até a data − `faturas em aberto` até a data (D15). `paid` não entra: o evento já moveu o caixa.

Reserva de emergência = `household.emergency_multiple` (padrão 6) × média dos gastos fixos dos últimos três meses, com a janela explicitada na resposta. "Gastos fixos" são as ocorrências de `recurring` com `auto_post` ou confirmadas no período; a definição vai no `assumptions`.

### 7.8 Cálculos e projeções

- Nenhum número é produzido pelo modelo. O agente chama `finance_report(kind, params)` e recebe números prontos, mais a lista de eventos e a janela que os originaram.
- **Os valores que o usuário lê vêm do payload da ferramenta, não da prosa.** O modelo pode repetir errado um número que recebeu; por isso o card renderiza os valores do payload e a prosa é texto ao redor. Repetir número é tão proibido quanto calculá-lo.
- Toda projeção retorna `assumptions`, exibido na interface. Estimativa é declarada e verificável.
- Gasto diário possível = `livre para gastar` ÷ dias até o próximo recebimento; sem recebimento previsto, o campo é `null` com a razão em `assumptions`. Resultado negativo é reportado como negativo; nunca arredondado para zero.
- **Kinds de `finance_report`** (o `params` sempre carrega `from`/`to` em `YYYY-MM-DD` quando aplicável):

| `kind` | `params` | Devolve |
| --- | --- | --- |
| `resumo` | `as_of` | saldo, disponível, reservado, faturas, livre para gastar |
| `extrato` | `account_id`, `from`, `to` | eventos de caixa da conta, com saldo corrente |
| `saldo` | `as_of` | saldo por conta (sem `credit`) e total |
| `reservado` | `as_of` | por caixinha, com alvo quando houver |
| `categorias` | `from`, `to`, `direction` | receitas/despesas por categoria, competência |
| `agendados` | `from`, `to`, `status` | `scheduled` com vencimento na janela |
| `metas` | `as_of` | progresso por `goal` |
| `cartoes` | `as_of` | limite, usado, disponível, fatura por ciclo |
| `orcamento` | `month` | limite, gasto e restante por categoria |
| `fluxo` | `from`, `to`, `bucket` (`day\|week\|month`) | entradas, saídas e saldo projetado |
| `anual` | `year` | totais mensais de receita, despesa e competência |
| `comparativo` | `months` (lista) | totais lado a lado |
| `maiores` | `from`, `to`, `limit` | maiores despesas, com categoria |
| `mes_fechado` | `month` | `snapshot` + "ajustes posteriores" |
| `meus_itens` | `as_of` | itens privados do chamador, sem totais (D38) |

- **Meses fechados são snapshot-bound.** `mes_fechado` sempre; `categorias`, `anual`, `comparativo` e `fluxo` quando a janela inclui mês com `snapshot` leem o total do mês **do `snapshot`**, nunca recalculam do ledger. A seção "ajustes posteriores" é exibição (D49): não entra em total nenhum, e o estorno de mês fechado conta uma vez, pela competência do mês corrente. `extrato` continua sendo eventos de caixa (o extrato não é competência) e não é reescrito. Sem essa regra, o `anual` de um ano fechado divergiria da soma dos `mes_fechado`.
- `extrato` inclui os `expense_cash` com `account_id = NULL`? Não: eles aparecem em `resumo`/`categorias` como "pago por <membro>, fora das contas da casa", com o nome do pagador; o extrato por conta só mostra eventos daquela conta.

**Payload do `snapshot`.** `payload_json` é o resultado congelado de `resumo`, `saldo`, `reservado`, `categorias`, `orcamento` e `cartoes` para o mês, com `schema_version`, `assumptions` e a seção `private_by_member` (§7.5); `scheduled` `forecast`/`confirmed` não entram, porque não são competência. O formato é o mesmo dos `kind` correspondentes, chaveado por `kind`, para o app não ter um segundo renderizador.

**Relatório de mês fechado** (D18) = `snapshot.payload_json` (imutável) mais uma seção "ajustes posteriores", com os eventos criados depois do fechamento cujo `corrects_month` é aquele mês (estornos, ajustes e lançamentos retroativos), exibida por chamador e **fora** de qualquer soma (D49). É por isso que `corrects_month` existe: sem ele, o estorno com competência no mês corrente não teria como apontar para o mês fechado. O total do mês fechado não é recalculado; os ajustes aparecem ao lado, com data.

### 7.9 Fechamento e auditoria

- O fechamento mensal grava um `snapshot` imutável, com `schema_version`, por job no dia 1 às 00:05 do fuso da casa (§7.4.2). `unique(household_id, month)` impede dois fechamentos do mesmo mês.
- Um verificador diário de invariantes grava `audit_finding` quando algo quebra. O `/v1/health` devolve **apenas** liveness e a contagem agregada `open_findings` (público, para o monitor); o detalhe fica em `fam.household.audit`, autenticado e só para GESTOR. O app mostra o aviso na tela de saúde na próxima abertura. Sem push, ninguém é avisado na hora.
  - Se um achado resolvido reaparece, a linha única é reaberta: `resolved_at = NULL`, `found_at = agora`, em vez de violar `unique(household_id, kind, detail_key)`.
  1. Para cada `card_purchase` sem `reversal`, soma das parcelas ativas = `amount_cents`.
  2. `statement.total_cents` = soma das parcelas ativas do ciclo + soma de `fee`/`interest` do ciclo **sem `reversal`**.
  3. `saldo` da conta (não `credit`) = `opening_balance_cents` + soma dos eventos de caixa com `occurred_on >= opening_on`.
  4. Todo `reversal` aponta para evento existente; nenhum evento tem dois estornos; nenhum `reversal` é estornado.
  5. Todo `installment` tem `event_id` existente e de kind `card_purchase`; todo `installment.reversed_by_event_id` aponta para `reversal` do evento pai.
  6. Todo `scheduled` com `status = paid` tem `paid_event_id` cujo kind é `expense_cash`/`card_purchase` quando `scheduled.kind = payable`, e `income` quando `scheduled.kind = receivable`; `confirmed`/`skipped` não têm `paid_event_id`.
  7. `competence_month` coerente com o §7.4.2, incluindo `card_purchase` com `NULL`, `reversal` com a regra de D8 e `corrects_month` preenchido quando a competência própria **ou** a do original cai em mês com `snapshot` (e `NULL` no estorno de `card_purchase`).
  8. Nenhum evento com `occurred_on < account.opening_on`, salvo o recuo de `opening_on` feito por import, com o recálculo de `opening_balance_cents` e `audit_finding` (§7.4.2).
  9. Todo `jar_entry` com `recurring_id` tem `(jar_id, recurring_id, occurrence_date)` único e `direction` válido.
 10. `command_log.member_id` é `NULL` se e somente se `actor = system`; todo `ledger_event` com `created_by_member_id = NULL` tem `idempotency_key` de origem do sistema (`recurring:`, `import:`, `reversal:...:refund`).

### 7.10 Pessoal × casa

- Um lançamento pertence a uma conta, e o banco em que a conta vive define o escopo. Não existe lançamento meio compartilhado.
- **Não há sincronização entre o pote da casa e a carteira pessoal.** Quem paga conta da casa pela conta pessoal registra no livro da casa como `expense_cash` com `account_id = NULL` e `payer_member_id` preenchido: o efeito de caixa é 0 (o dinheiro não saiu de conta da casa), a competência é − valor, e o relatório mostra "pago por Ana, fora das contas da casa". O livro pessoal é dela. Dois livros independentes, cada um com sua autoridade, e a pessoa decide o que espelha.
- O servidor nunca recebe o **livro pessoal**. A exceção é o item privado em cartão da casa (§7.5), que é da casa por estar na fatura dela.
- Uma transferência entre conta pessoal e conta da casa **não é** um `transfer` no ledger da casa: é um `expense_cash`/`income` comum em cada livro, sem vínculo. Vínculo entre os dois livros não existe no v1.

### 7.11 Ingestão

- **O arquivo entra por `fam.import.create`**: `source`, `account_id`, nome e conteúdo em base64 (limite de 4 MB por lote; acima disso, `payload_too_large`). O servidor grava o lote, extrai as linhas e devolve `batch_id`. A prévia e o commit seguem em `fam.import.preview`/`.commit`.
- Foto de cupom ou comprovante: no **aparelho**, OCR (ML Kit, já existente) propõe os campos e o usuário confirma; a gravação é local, no livro pessoal. Na **casa**, o OCR roda no servidor com binário de sistema (`tesseract`, D46) via `Bun.spawn`; se o binário não existir, `fam.import.create` devolve `invalid_field` com `detail: "ocr_unavailable"` e a tela oferece digitar. Sem extração automática silenciosa.
- **Quem importa.** `fam.import.*` exige `sees_finances = 1`; um membro com 0 não vê a prévia nem os totais (M29). O commit exige `idempotency_key` e é idempotente por lote (M20).
- CSV e OFX: entram na área de revisão (`import_batch`/`import_row`). **Sempre prévia com confirmação.**
- **Duas coisas diferentes, com regras diferentes:**
  - *Dedupe exato* — o mesmo arquivo importado duas vezes. `fingerprint` = hash de `account_id` + data + valor + descrição normalizada; a consulta por `(account_id, fingerprint, occurrence)` (D31) acha a linha anterior — em qualquer lote — e a nova linha nasce `exists`. A unicidade de linha é `(batch_id, occurrence)`, para o segundo lote conseguir registrar o `exists` sem violar constraint.
  - *Conciliação aproximada* — a linha do banco contra o lançamento que o app já tinha. Valor igual e data dentro de ±3 dias, com similaridade de descrição; candidatos apresentados para escolha, nunca unificados sozinhos.
- **`line_no` é a posição da linha no arquivo; `occurrence` é o ordinal da linha dentro do lote com o mesmo `fingerprint`**, começando em 0. Dois cafés iguais no mesmo dia geram `occurrence` 0 e 1 e não colapsam. Em arquivos diferentes, duas transações idênticas legítimas colidem e a segunda vira `exists`; é o custo declarado do dedupe global por conta (D31).
- Linha importada que já existe no ledger vira `exists`; candidata a conciliação vira `probable_dup`, e o usuário escolhe entre "é o mesmo lançamento" (liga `ledger_event_id`, não cria evento) e "é outro" (cria evento e marca `imported`). A escolha viaja em `fam.import.commit` como `linhas: [{import_row_id, decision: import|link|ignore, ledger_event_id?}]`; linha sem decisão não é commitada e o lote continua `reviewing`.
- PDF de fatura: confronto com os lançamentos do ciclo; aponta compras ausentes e compras marcadas como privadas. Para não vazar o item privado, a linha do relatório mostra só "1 item privado — R$ X" e o total; a descrição e a categoria só aparecem para o dono.

## 8. Stack e divisão do código

| Parte | Linguagem | Observação |
| --- | --- | --- |
| App | Kotlin 2.2.10 / Compose | Já é o app; `agent.db` ganha a migração v8→v9 na fase 3 e v9→v10 na fase 4 |
| Servidor | Bun + TypeScript | `Bun.serve` (HTTP + WSS) + `bun:sqlite`, sem dependências de runtime |
| Motor pessoal | Kotlin puro | Mesmo padrão das engines do dia (`DayPlan`, `HabitPlan`, `InboxRules`) |
| Motor da casa | TypeScript | Espelha o motor Kotlin |

### 8.1 O que existe hoje na VPS: nada

O ponto de partida não é paridade: é zero. Tudo abaixo é Kotlin dentro de `app/` e precisa existir em TypeScript antes de o chat familiar ser útil:

- **Runtime do agente:** cliente dos provedores com streaming, parsing de tool call, loop de turno com orçamento de passos, registro de ferramentas, reparo de histórico.
- **Ferramentas da casa:** `house_task_*`, `house_list_*`, `house_reminder_*`, `house_finance_*`, `house_import_*`, `house_member_*` (D30). As ferramentas locais do app mantêm `task_*`/`reminder_*` e não são renomeadas.
- **Relógio:** agendador próprio (o `Routines.kt` do app não serve, e não existe `monthly` hoje).
- **Transporte:** servidor HTTP + WSS com pin por fingerprint, autenticação por `pass`, cursor `seq`, `command_log`.

Consequência para o plano: a fase 2 não é "ligar o link", é um segundo app do lado do servidor. Ela só entrega um chat que faz algo se as ferramentas da fase 1 existirem antes. Por isso a fase 2 é dividida em 2a e 2b no §9.

### 8.2 Fixtures de conformidade

`finance-conformance/` na raiz do repositório — não em `docs/specs/`, que é documentação. Casos de entrada e resultado esperado (saldo, fatura do ciclo, posição da parcela, disponível, competência por parcela, estorno), consumidos por `bun test` no servidor e por um teste JVM no app, os dois apontando para a mesma pasta. **As fixtures são escritas antes da segunda implementação existir.** Elas não impedem escrever duas vezes; impedem que as duas discordem em silêncio. Além dos casos de ledger, cobrem permissão (`sees_finances = 0` em leitura e escrita), estorno parcial por ciclo, fechamento com `corrects_month` e sync com tombstone de chat — os quatro pontos em que a auditoria encontrou ambiguidade.

Formato: um arquivo JSON por caso, com `entrada` (contas, eventos, parcelas, data de referência) e `esperado` (números e lista de linhas derivadas). O caso declara `schema_version`, e o runner recusa caso de versão que não entende. O teste JVM recebe o caminho por `-Dfinance.conformance.dir=<raiz>/finance-conformance` no `build.gradle.kts` (o working directory do Gradle é o módulo, não a raiz); sem a propriedade, o teste é ignorado com mensagem, não falha.

### 8.3 Reaproveitamento no repositório

- `remote/Pairing.kt`, `remote/Net.kt`, `remote/DataOps.kt`: pinning, RPC, escrita com confirmação, cursor `seq`, eventos. `Pairing.kt` ganha o `t=house` e o `HouseLink` (§5.1); `RemoteSession` passa a ser instanciada por link.
- `triggers/Routines.kt` + WorkManager: rotinas do lado pessoal e o sync diário de lembretes; no servidor, agendador próprio.
- `ui/openui/` (`OpenUiLang.kt`, `OpenUiView.kt`) e a tool `report`: painel e relatórios. `cards/` gera OpenUI a partir das ferramentas; os gráficos (`BarChart`, `LineChart`, `PieChart`) vivem em `ui/openui/`, não em `cards/`.
- `tools/VoiceTools.kt` (`voice_note`): resumo em áudio.
- `tools/Ocr.kt`: cupom e comprovante (lado pessoal).
- `share/`, `tools/FileTools.kt`: entrada por arquivo compartilhado.
- `scripts/check-translations.py` + `TranslationsCheckTest`: os textos novos das telas entram no gate. As mensagens geradas pelo servidor são dados, não strings de interface — o app as exibe como vieram.

## 9. Fases

Cada fase recebe seu próprio plano. A ordem recomendada é 0 → 1 → 3 → 2a → 2b → 4 → 5 → 6 → 7.

| # | Entrega | Inclui | Depende de |
| --- | --- | --- | --- |
| 0 | Servidor na VPS: WSS, SQLite com FK ligada, backup diário por `VACUUM INTO` + checkpoint WAL, restauração testada (com reprovisionamento de `secrets/provider.key`, que não está no backup), monitor de saúde externo, procedimento de repin após restore, `admin init` (cria casa/gestor/convite) e `bun admin.ts promote` | — | — |
| 1 | Casa no servidor e no app: membros, aparelhos, convites por QR, `POST /v1/house/accept`, papéis, `command_log` com resposta redigida, tarefas, lembretes com alarme local, listas, feed, `chat_read`, cache de leitura, `outbox`/`chat_draft`, telas e seletor de ambiente | `house_task_*`, `house_list_*`, `house_reminder_*`, `house_member_*` | 0 |
| 2a | Runtime do agente na VPS: provedores, streaming, tool call, loop, orçamento de passos por chamada, fila persistida (`turn`), `command_log` já existente da fase 1 | — | 1 |
| 2b | Chat familiar ligado: modelo e chave no servidor, fan-out, teto de gasto em dinheiro, consumo por membro | usa as ferramentas da fase 1 | 2a |
| 3 | Ledger pessoal no app: migração Room v8→v9, eventos, contas, categorias, recorrência idempotente, `finance_report` | `finance_*` no aparelho | — |
| 4 | Cartões, faturas, parcelas, caixinhas, metas, reserva, verificação de invariantes; migração v9→v10 | — | 3 |
| 5 | Finanças da casa no servidor: pote único, atribuição por membro, itens privados no cartão, CRUD de configuração (`fam.account/credit_card/category/budget/goal/jar/recurring/scheduled`) | `house_finance_*` | 0, 1, e do *desenho* de 3 e 4, não do código Kotlin |
| 6 | Ingestão: cupom com confirmação, CSV/OFX, conciliação, PDF de fatura; OCR/PDF via binário de sistema (`tesseract`/`pdftotext`, D46) | `house_import_*` | 3, 4, 5 |
| 7 | Rotinas automáticas (diária, semanal, mensal), painel, CSV, resumo em áudio, exportação por membro | agendador do servidor | 2b, 4, 5, 6 |

Três observações de sequência, para não serem descobertas no meio:

- A fase 5 **não espera** o código das fases 3 e 4. Ela reimplementa o motor em TypeScript; o que ela herda é o desenho e as fixtures. Tratar como dependência de código cria uma espera que não existe.
- Se o chat familiar for a prioridade, **0 → 1 → 2a → 2b** é uma ordem legítima: o ledger espera. O que não é legítimo é fazer a fase 2b antes da 1 e esperar um chat que age. A fase 0 entrega o servidor e o pareamento do cérebro por CLI; o QR da casa (`t=house`) é da fase 1, porque depende de `member`/`invite` existirem.
- A fase 2 está dividida porque 2a é o maior item do projeto (runtime de agente inteiro em TypeScript) e 2b é comparativamente pequena. Juntar as duas esconde o custo real.
- Na fase 1 o runtime do agente ainda não existe: `fam.chat.send` aceita e grava a mensagem, mas o turno é **no-op** (não há resposta de agente). O feed funciona para leitura e escrita manual; a resposta automática chega na 2b.

## 10. Fora de escopo no v1

Decidido, não esquecido:

- Câmbio e multi-moeda.
- Open Finance e qualquer integração bancária.
- Leitura ou automação de telas de banco e pagamento (bloqueado por design em `screen/ScreenBlocklist.kt`, `assist/ScreenContext.kt`; não será afrouxado).
- Rateio de "quem deve a quem", incluindo reembolso de item privado.
- Monitoramento de preços e scraping contínuo.
- Exportação xlsx (painel OpenUI e CSV cobrem o uso real); a exportação por membro da fase 7 é CSV/JSON.
- Push de chat (FCM ou equivalente) — a consequência está declarada no §6. Lembrete usa alarme local (§6.2).
- Assinatura criptográfica por requisição (§5.1).
- Reemissão de `pass` após reinstalação (§5.1, D13).
- Ambiente familiar no relógio.
**Adiado para a fase 7 (não é fora de escopo):**

- Exportação de dados por membro: o backup é do operador, e um membro que quiser os próprios dados depende dele. A fase 7 entrega um CSV/JSON por membro (mensagens, tarefas e lançamentos que ele criou).

## 11. Riscos e mitigações

| Risco | Mitigação |
| --- | --- |
| Servidor é a única cópia de anos de finanças | Backup diário automático + cópia fora da VPS cifrada com chave guardada fora dela + restauração testada mensalmente; a fase 0 não é concluída sem um restore real. `secrets/provider.key` fica fora do backup |
| Servidor cai e ninguém percebe | Monitor externo batendo em `/v1/health` (inclui `open_findings`) e avisando o gestor; faz parte da fase 0 |
| Divergência entre os dois motores do ledger | Fixtures de conformidade escritas antes da segunda implementação, com `schema_version` |
| Duplicata por reexecução de rotina | `unique(recurring_id, due_on)` + `idempotency_key` + catch-up limitado |
| Duplicata por import repetido | dedupe por `(account_id, fingerprint, occurrence)` na transação do lote, unicidade de linha `(batch_id, line_no)` e prévia obrigatória |
| Duplicata por toque repetido no app | `idempotency_key` do cliente + `command_log` escopado por membro |
| Rotina automática errada move o saldo | Despesa nasce `scheduled` e só vira evento com confirmação, salvo `auto_post` explícito; estorno em bloco |
| Corrida entre dois membros no mesmo saldo | Fila de execução única por casa, cobrindo também as escritas vindas do chat pessoal |
| Corrupção silenciosa do histórico | Eventos imutáveis + estornos + verificador diário de 10 invariantes |
| Modelo repete um número errado na prosa | Números exibidos vêm do payload do card; a prosa não é fonte (§7.8) |
| Custo de tokens fora de controle | Teto em centavos convertido para micros, `model_price`, reserva antes do turno com expiração e recusa em `409` (§6) |
| Restore troca o certificado e derruba todos os pins | Procedimento de repin documentado na fase 0; critério 5 inclui reparear |
| `linked.db` quebra na migração v9 | `linkedDb()` já usa `fallbackToDestructiveMigration(true)` e só `MIGRATION_5_6`; o fallback **fica** como está — `linked.db` é reconstruído do computador pareado na primeira conexão depois da migração e nenhuma migração 8→9/9→10 é escrita para ele, porque não é fonte de verdade |
| Perda de aparelho com chave ativa | Revogação por `member_device`; aviso explícito de que dados já baixados não retornam; recuperação de gestor por `bun admin.ts promote` |
| Vazamento do pessoal para a casa | Fronteira topológica; o servidor nunca recebe o livro pessoal. Exceção declarada: item privado em cartão da casa (§7.5) |
| Histórico do chat vaza finanças para membro novo | `member.joined_seq` imposto pelo servidor (D20/D25); o que foi dito antes não é entregue |
| Sync perde escrita recém-commitada | Cursor `server_time` com sobreposição de 120 s e upsert por `id` (§3.4, D29) |
| Backup copiado com WAL inconsistente | `VACUUM INTO` + `wal_checkpoint(TRUNCATE)`; o restore testado inclui o WAL (§7.4.2, §11) |
| Reinício perde turno já aceito | `turn` persistido; boot reenfileira `queued` e marca `running` como `failed` com o mesmo `turn_id` (D42) |
| Nenhum aparelho consegue entrar | `POST /v1/house/accept` sem `Bearer`, idempotente pelo token (D32) |
| `pass`/token em claro ou espelhado | `links` no `EncryptedSharedPreferences`, `command_log` redigido, espelho sem `pass_hash`/`public_key` (D34–D36) |
| Fechamento e escrita direta em corrida | `BEGIN IMMEDIATE` por casa; snapshot e `corrects_month` na mesma transação (D44) |
| OCR/PDF no servidor sem motor | binário de sistema via `Bun.spawn`, com `ocr_unavailable` explícito (D46) |

## 12. Critérios de sucesso

1. A esposa e a filha — ambas com `sees_finances = 1`, porque sem isso o saldo é 403 — completam, sem ajuda verbal, três ações: criar uma tarefa para outra pessoa, adicionar um item à lista de compras, perguntar o saldo da casa.
2. Um lançamento feito por voz no chat pessoal aparece no livro correto, com autor, e o feed da casa registra a origem em uma mensagem `role = system`.
3. Corrigir um lançamento de dois meses atrás não altera nenhum `snapshot` anterior: o relatório de antes continua idêntico, campo por campo, e a correção aparece na seção "ajustes posteriores" por `corrects_month`.
4. Em três meses seguidos, depois da conciliação, a diferença entre as despesas de caixa do mês **nas contas da casa** e o extrato importado dessas contas é zero, incluindo IOF, tarifa e anuidade. `expense_cash` com `account_id = NULL` (pago de conta pessoal) e `fee`/`interest` de cartão ficam fora dessa comparação, porque não passam pelo extrato da conta; o reembolso de compra estornada é conferido contra a fatura do cartão.
5. Restaurar o backup num servidor limpo devolve o estado anterior, verificado pelo checksum das tabelas e pelos dez invariantes do §7.9; todos os aparelhos repareiam pelo procedimento da fase 0.
6. Com o servidor desligado, criar tarefa e lembrete **pessoais** e conversar no ambiente pessoal continua funcionando — e o lembrete da casa já sincronizado toca no horário. Criar tarefa ou lembrete da casa falha com mensagem clara e o formulário preservado.
7. Estornar uma compra parcelada com ciclo ainda sem alocação e sem `snapshot` devolve o limite e o total da fatura, e o `reversal` vale a soma das parcelas desses ciclos; ciclos já tocados por pagamento permanecem e o valor pago vira `income` com `refund_event_id`. Estornar uma compra com todos os ciclos pagos ou fechados é recusado com `purchase_already_settled` e a orientação de registrar o reembolso como receita.
8. Um membro com `sees_finances = 0` recebe `403` ao pedir saldo, não vê item privado de outro, vê o próprio por `fam.finance.report kind="meus_itens"`, e ainda consegue lançar uma despesa na casa sem receber `statement` na resposta.
9. Pagar a fatura de R$ 150,00 com ciclos em aberto de R$ 100,00 e R$ 80,00 aloca R$ 100,00 no primeiro e R$ 50,00 no segundo, e o limite disponível reflete as duas alocações sem `statement_id` no pedido.

## 13. Revisão 4 — o que mudou neste documento

Esta revisão aplica as correções da auditoria de prontidão. A estrutura e as decisões da Rev.3 continuam; abaixo está o que mudou e onde.

**Bloqueios fechados:**

1. **§2 D23, §7.4, §7.4.2, §7.5, §12.9** — pagamento de fatura: `account_id` é o cartão, `counter_account_id` é a conta pagadora, a alocação é derivada por FIFO e nenhum `statement_id` é exigido do cliente. Um pagamento pode cobrir dois ciclos.
2. **§2 D24, §5.1, §7.4** — `member_device.pass_hash` com `unique`; o `pass` é opaco e nunca armazenado em claro.
3. **§2 D20/D25, §5.1, §7.4, §11** — `member.joined_seq` e o piso aplicado pelo servidor em `fam.chat.since`; `chat_read` passou a ser por `member_device`, para o segundo aparelho não pular o que o primeiro leu.
4. **§2 D26, §5.2, §9, §11** — promoção de gestor, proteção do último gestor e `bun admin.ts promote` como recuperação operacional.
5. **§2 D27, §6, §7.4** — teto comparado em micros com conversão explícita; `token_usage.model` e preços congelados por linha; reserva com expiração.
6. **§2 D28, §6, §7.4** — chave do provedor em `secrets/provider.key` (0600), `household.api_key_ref`, fora do backup.
7. **§2 D8, §7.4, §7.4.2, §7.8, §12.3** — `ledger_event.corrects_month`: qualquer evento com competência em mês já fechado aponta para esse mês, e a seção "ajustes posteriores" deixa de ser sempre vazia (vale para estorno, ajuste e import retroativo).
8. **§7.4.1, §8.1, §4, §9** — as tabelas pessoais existentes (`tasks`, `reminder_state`) permanecem; as tabelas da casa têm outro conjunto e as ferramentas da casa têm prefixo `house_` (D30).
9. **§2 D31, §7.4, §7.11, §11** — dedupe de importação por `(account_id, fingerprint, occurrence)`, que dispara entre lotes.
10. **§7.3, §7.4.2, §7.9, §12.7** — estorno de `card_purchase` com valor = soma das parcelas estornadas, efeito de caixa 0, só em ciclo aberto e sem `corrects_month`; invariante de competência avaliável e fatura fechada intacta.
11. **§2 D29, §3.4, §11** — sync com sobreposição de 120 s e upsert por `id`; o cursor deixa de perder escrita recém-commitada.

**Lacunas maiores fechadas:**

12. **§3.1** — "mesmo socket" virou "mesmo formato de transporte, link próprio"; cada link tem sessão, pin, pass e cursor próprios.
13. **§3.3** — schema do `household.db`, versão, migração destrutiva, `sync_state` e migração do `remote_link` existente para `links(type=brain)`.
14. **§3.4, §4** — contrato ganhou `fam.household.update`, `fam.member.update`, `fam.member.set_role`, `fam.member.leave`, `fam.chat.undelete`, `fam.import.create`; idempotência em toda escrita; `scheduled-confirm`/`scheduled-skip`; eventos de delta e de fila; `turn_id`.
15. **§3.4, §5.1, §5.3** — códigos de erro de convite, `rate_limited`, `payload_too_large`; envelope único com `detail`.
16. **§2 D15, §7.5, §7.7** — item privado: filtro do dono (`IS NULL OR = caller`), exclusão do orçamento e da fatura em aberto, e a casa como pagadora (sem reembolso no v1).
17. **§7.4, §7.4.2, §7.5** — `installment.original_cycle_month`, valor do `installment_advance`, recusa de segunda antecipação e estorno para o ciclo original.
18. **§7.4, §7.7** — `jar.account_id` e `jar.target_cents`; a caixinha da fatura tem alvo e cartão.
19. **§7.4.2, §7.6** — catch-up de recorrência limitado a 12 ocorrências e fechamento por job diário, não por "abertura".
20. **§6.1, §3.4** — `fam.chat.undelete` dentro de 30 dias, por autor ou gestor; `text` anulável declarado.
21. **§7.4.2, §7.10** — `expense_cash` com `account_id = NULL` e `payer_member_id` para despesa da casa paga de conta pessoal.
22. **§7.7, §7.9** — contas `credit` fora de `saldo`/`disponível`; a dívida é a fatura.
23. **§7.4, §7.5** — `limit_alert` com estado por faixa e entrega local.
24. **§7.8** — tabela de `kinds` e `params` de `finance_report`; `mes_fechado` filtra por `corrects_month`.
25. **§9** — fases: QR da casa na 1, `command_log` na 1, v10 na 4, fase 6 depende de 5, fase 7 inclui exportação e depende de 2b/4/5/6.
26. **§10** — exportação por membro explicitada como CSV/JSON na fase 7; reembolso de item privado declarado fora de escopo.
27. **§8.2** — caminho das fixtures por propriedade do Gradle, com teste ignorado (não falho) quando ausente.

**Miudezas:**

28. **§7.4** — `command_log.member_id` no escopo da idempotência; `category` unique por nome/pai; `budget.month` documentado como `YYYY-MM`; `model_price` com PK `(provider, model)`; `audit_finding` com `household_id`; `household.updated_at`; nomes `created_by_member_id`/`added_by_member_id`, com `due_at` (instante) para tarefa e `due_on` (data) para `scheduled`, cada um declarado no seu tipo.
29. **§5.3** — revogar membro revoga todos os `member_device` e mantém o nome no histórico.
30. **§7.4** — `chat_message.role` ganhou `system`, usado pela mensagem de origem do §4; `author_member_id` é o membro que pediu.

### 13.1 Revisão 5 — correções da auditoria de estresse

A Rev.5 fecha os 15 blockers e os 32 majors da auditoria de 2026-11-29. Nenhuma decisão da Rev.4 foi revertida; as mudanças são aditivas ou corretivas. Onde a Rev.4 dizia "nenhum ponto em aberto", a Rev.5 mantém a afirmação — o que estava em aberto era a **borda** (enrollment, contrato de configuração, permissões, sync offline, fechamento), agora fechada.

**Blockers fechados:**

1. **§3.4, §5.1, D32** — `POST /v1/house/accept`, sem `Bearer`, com `token` + `public_key` + `pass_hash`; devolve `member_id`, `member_device_id`, `joined_seq`. É a única rota sem credencial; o `pass` é gerado no aparelho (D47, Rev.6).
2. **§5.1, §7.4, D33** — `invite.member_id` (nulo = membro novo) e `display_name`; segundo aparelho reutiliza o membro e herda `joined_seq`.
3. **§3.4, §5.1, §7.4, D34** — `command_log` grava a resposta de `fam.member.invite` redigida (sem `token`); replay devolve `invite_already_delivered`/`invite_expired`.
4. **§3.3, §5.1, D35** — `links` é JSON no `EncryptedSharedPreferences`, nunca tabela Room; o `pass` não entra no `agent.db`.
5. **§3.3, §7.4.1, D36** — o espelho não copia `pass_hash` nem `public_key`; `member_device` é subconjunto explícito.
6. **§3.4, §5.2, D37** — resposta de escrita projetada por chamador; `sees_finances = 0` nunca recebe `statement`.
7. **§3.4, §5.2, §7.8, D38** — `fam.finance.report kind="meus_itens"` para o membro ver os próprios itens privados, sem totais.
8. **§7.4.2, D39** — recuo de `opening_on` recalcula `opening_balance_cents` pela janela `[nova_data, antiga)`; sem o recálculo, é proibido.
9. **§7.9, D10** — invariante 6 separa `payable` (`expense_cash|card_purchase`) de `receivable` (`income`).
10. **§3.4, §7.4, §7.4.2, D40** — `command_log.member_id` e `created_by_member_id` são `NULL` para o sistema; `actor` explícito; a chave única usa `COALESCE(member_id, 0)`.
11. **§3.4, §6.1, §7.4.2, D41** — chat sincroniza por `updated_at`, com tombstones; o espelho apaga `text`/`meta` em `deleted_at + 30 dias`.
12. **§3.4, §5.2, §9, D43** — CRUD `fam.*` de `account`, `credit_card`, `category`, `budget`, `goal`, `jar`, `recurring`, `scheduled.list/upsert`.
13. **§7.4.2, D44** — toda escrita de ledger e o fechamento compartilham `BEGIN IMMEDIATE` por casa; o `snapshot` e o `corrects_month` são decididos na mesma transação.
14. **§3.3, §6, §7.4, D45** — `outbox` e `chat_draft` persistem a chave de idempotência e o rascunho; full sync não os apaga.
15. **§7.11, §9, D46** — OCR/PDF no servidor via binário de sistema (`tesseract`/`pdftotext`), com `ocr_unavailable` explícito.

**Majors fechados, por área:**

- **Contabilidade.** `adjustment` ganhou competência no mês de `occurred_on` (§7.2); `corrects_month` tem duas cláusulas — competência própria ou do original (§7.4.2, D8); `mes_fechado`, `categorias`, `anual`, `comparativo` e `fluxo` são snapshot-bound (§7.8); `forecast/confirmed/paid` têm transição e `livre` subtrai só `forecast|confirmed` (§7.4.2, §7.7); estorno de `fee`/`interest` em ciclo fechado é recusado com `cycle_closed` e o invariante 2 filtra estornos (§7.4.2, §7.9); pagamento acima do saldo vira `statement.credit_cents` (§7.5); estorno de pagamento devolve o `scheduled` a `confirmed` (§7.4.2); `auto_post` tem um caminho só — `scheduled` pago + evento (§7.6); recorrência de `bill_payment` existe (§7.4, §7.6).
- **Permissões.** Matriz rota × papel × `sees_finances` (§5.2); GESTOR implica `sees_finances = 1`; último device do último gestor protegido (§5.2, §5.3); item privado só pelo autor ou gestor (§5.2); critério 1 declara `sees_finances = 1` (§12).
- **Sync, chat e offline.** `turn` persistido com recuperação no boot (§6, D42); ferramenta idempotente por `cmd:<turn_id>:<step>` (§7.4.2); `chat_read` tem rota; `fam.sync`/`fam.chat.since` paginam e devolvem `household`/`schema_version` (§3.4); anexos declarados fora do v1 (§6).
- **Arquitetura e runtime.** `RemoteSession` dividida em transporte + protocolo; `RemoteHub` com mapa por tipo; `AgentRuntime` com `personalSink`/`householdSink` (§3.3, §4); `house_*` são ferramentas phone-side via `DeviceTools` (§4); fallback local quando o cérebro não responde (§4); ack assíncrono para escrita atrás da fila (§4, §6); fonte de dados por ambiente na UI (§3.3).
- **Operação.** `admin init` cria a casa e o primeiro gestor (§9); fechamento de vários meses pendentes, com limite de 24 (§7.4.2); `import.commit` idempotente (§3.4, §7.11); backup por `VACUUM INTO` + checkpoint WAL (§9, §11); teto de tokens checado por passo (§6); `fam.household.usage`/`audit`/`finance.alerts` (§3.4); `/v1/health` só liveness + contagem, detalhe autenticado (§7.9); importação exige `sees_finances = 1` (§5.2, §7.11); `audit_finding` reabre em vez de colidir (§7.9).

**O que mudou de comportamento, para não ser lido como detalhe:**

- D15: `livre para gastar` subtrai a fatura **inteira**, inclusive o item privado. O item privado sai dos relatórios e do orçamento, não do caixa. A Rev.4 dizia "descontada a parcela privada"; a Rev.5 corrige.
- D9: o estorno de `card_purchase` é por **ciclo sem alocação**, não por "parcela não paga". A alocação por ciclo (D23) não permite identificar parcela individual paga.
- §4: o turno pessoal passa a cair no motor local quando o cérebro não responde; o comportamento atual ("Still trying") é substituído.
- §6.2: o lembrete da casa reutiliza o pipeline pessoal (`triggers/Reminders.kt`), em vez de um `AlarmManager` mais fraco.
- §7.4.2: `adjustment` deixou de ter `competence_month = NULL`; é o que permite que ele apareça em "ajustes posteriores".

### 13.2 Revisão 6 — auditoria de estresse de 2026-11-29

A Rev.6 aplica as correções da auditoria feita **contra o repositório**: cada claim de código foi conferida em `app/`, e cada contradição interna foi fechada com uma decisão ou uma regra. Novas decisões: D47 (o aparelho gera o `pass`), D48 (fatura em aberto por `closing_on`) e D49 (ajustes não somam).

**O que estava errado e foi corrigido:**

1. **D32, §3.4, §5.1, §11** — o aceite do convite não era idempotente: com o `pass` só em hash e emitido uma vez, perder a resposta queimava o convite e deixava o aparelho sem credencial. Agora o aparelho gera o `pass` e envia `pass_hash`; a resposta não traz segredo e o retry é seguro.
2. **§3.3, §7.4, §7.4.1** — `outbox`/`chat_draft` apareciam ao mesmo tempo como "só no `household.db`" e como tabelas do `agent.db`. Ficam em `household_outbox.db`, separado do espelho, porque a migração destrutiva do espelho não pode preservá-los.
3. **§7.5, §7.8** — o item privado vazava pelo `snapshot` imutável. O payload ganhou `private_by_member` e `mes_fechado` passou a ser projetado por chamador.
4. **§7.4, §7.11, D31** — `unique(account_id, fingerprint, occurrence)` impedia o segundo lote de registrar o `exists` que o §7.11 promete. A unicidade de linha virou `(batch_id, occurrence)` e o dedupe virou consulta.
5. **§7.4, §7.4.2, §3.4** — `scheduled` não tinha `counter_account_id` nem `installments`, e `approve` não tinha como preencher `account_id`: quitar uma conta no cartão (D10) era impossível pelo contrato. Campos e parâmetros acrescentados.
6. **§7.7, D48** — `livre para gastar` filtrava a fatura por `due_on`, então a fatura que fecha neste mês e vence no próximo não era subtraída. Passou a filtrar por `closing_on`.
7. **§7.8, D49** — o estorno de mês fechado entrava no mês corrente e também em "ajustes posteriores", e o `anual` somava os dois. A seção de ajustes passou a ser só exibição.
8. **§7.5** — `credit_cents` era abatido no ciclo seguinte e outra vez na fórmula do saldo devedor; agora é abatido uma vez, na alocação.
9. **§7.5** — `installment_advance` não dizia **quais** parcelas move; passou a nomear as parcelas ou a regra do destino.
10. **§7.4, §7.7, D43** — `jar_entry` não tinha rota de escrita (aporte/retirada manual) e `jar.recurring_id` não dizia que kinds podiam alimentá-la. Rota `fam.jar.entry` e regra de kinds acrescentadas.
11. **§3.3** — `household_meta` não tinha `timezone`, sem o qual o lembrete `repeat` não é recalculável em outro fuso, nem `cached_at`, que a tabela de cache promete.
12. **§5.1** — a claim "`Pairing.parseQr` exige `brains`" era falsa (`Pairing.kt:80` não exige); quem exige é `Link.from` (`Pairing.kt:66`). Corrigida a atribuição e o caminho do `t=house`.
13. **§7.11** — o contrato do `probable_dup` não existia: a decisão do usuário agora tem forma em `fam.import.commit`.
14. **§12.4** — o critério de conciliação misturava extrato de conta com fatura de cartão; separado.
15. **§3.4** — `accept` e `chat.read` foram declarados fora da regra "toda escrita tem `idempotency_key`", que os contradizia.
16. **§7.4.2** — a unicidade parcial/por expressão do schema foi declarada como `CREATE UNIQUE INDEX`; o SQLite não aceita nenhuma das duas como constraint.
17. **§7.3, §7.5** — o `income` de reembolso de item privado herdava nenhuma privacidade; passa a herdar `private_to_member_id`.
18. **§11** — a decisão sobre `linked.db` deixou de ser do plano da fase 3 (o documento dizia não ter ponto em aberto) e ficou fixada: fallback destrutivo, reconstrução pelo computador.
19. **Menores** — D12 (o chat pessoal alcança a casa por ferramenta, o **turno** não), D21 (reserva por passo), `bun admin.ts promote` (era `bun run admin promote`), atribuição de D40 ao invariante 6 (era D10), e o aviso de revogação, que não tinha onde viver depois da purga do `household.db`.

**O que continua aceito, e não é pendência:** `linked.db` é descartável; o lembrete da casa só é agendado no próximo sync; não há push de chat; o `pass` não é reemitido; `statement_id` existe na tabela mas nenhum kind o preenche (a alocação é derivada) e `public_key` não autentica nada no v1 — manter as duas colunas é dívida de schema declarada, não dúvida.

**Pendências declaradas:** nenhuma. O que não é do v1 está no §10, e o que é adiado (exportação por membro) está marcado como fase 7, não como fora de escopo.
