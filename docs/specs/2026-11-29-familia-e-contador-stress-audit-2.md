# Auditoria de estresse — Agente familiar e Contador (Rev.6)

Data: 2026-11-29
Alvo: `docs/specs/2026-11-28-familia-e-contador-design.md`, Revisão 6 (status declarado: "fechado para plano")
Repositório: branch `feat/smart-insistent-reminders`, commit `50c2186`
Método: leitura integral da Rev.6, conferência de cada claim de código contra `app/`, e busca de contradição entre decisão, schema, contrato, regra de negócio e critério de sucesso.

## 0. Veredito

O documento está muito acima da média em cobertura, mas **não está fechado**. A Rev.6 fechou as bordas que a Rev.5 atacou e ainda deixou buracos de segunda ordem: relatórios que não veem o cartão, uma fatura contada duas vezes, um `confirm` que cria o kind errado, idempotência de importação com o índice invertido, itens privados em rota de reembolso que o próprio schema proíbe, e uma permissão que promete escrita a quem não consegue descobrir a conta.

Contagem desta passada: **10 bloqueadores, 22 maiores, 19 menores**. Nenhum é cosmético; os bloqueadores impedem a fase correspondente de ser implementada sem uma decisão nova.

O status deveria voltar para **"aberto para revisão"** até B1–B10 serem fechados. O restante pode virar plano com os majors tratados como tarefas explícitas.

## 1. Claims de código conferidas

Todas as afirmações abaixo foram verificadas no commit acima.

| Claim da spec | Resultado | Evidência |
| --- | --- | --- |
| `parseQr` aceita oferta sem `brains`; quem exige é `Link.from` | **correta** | `remote/Pairing.kt:66` (`.takeIf { pass.isNotBlank() && brains.isNotEmpty() }`); `parseQr` em `:80` não olha `brains` |
| `MainActivity.kt:230` escolhe `remote?.db ?: g.db` | **correta** | `MainActivity.kt:229-230` |
| `AgentRuntime.kt:668` faz `remote?.let { send; return }` | **correta** | `AgentRuntime.kt:667-668` |
| `remote/Net.kt:213` tem `call` de 30 s | **correta** | `Net.kt:213` (`timeoutMs: Long = 30_000`) |
| Room está na v8 e `linkedDb()` usa só `MIGRATION_5_6` | **correta** | `Db.kt:502` (`version = 8`); `RemoteSession.kt:1646` |
| `PHONE_ONLY` existe em `remote/DeviceTools.kt` | **correta** | `DeviceTools.kt:57` |
| O pipeline pessoal de lembrete tem alarme, receiver e snooze | **correta** | `triggers/Reminders.kt:572`, `:801` |
| Gráficos vivem em `ui/openui/` | **correta** | `OpenUiLang.kt:148-150`, `OpenUiView.kt:133-135` |
| `tools/Ocr.kt`, `screen/ScreenBlocklist.kt`, `assist/ScreenContext.kt`, `data/Profiles.kt` existem | **correta** | arquivos presentes |
| `AppDb.open` preserva dados em qualquer salto de schema | **FALSA — ver B1** | `Db.kt:563-569` usa `fallbackToDestructiveMigration(true)` também no `agent.db` |

## 2. Bloqueadores

### B1. O `agent.db` continua destrutivo — o livro pessoal pode ser apagado por uma migração esquecida

`AppDb.open` (`Db.kt:563-569`) tem `fallbackToDestructiveMigration(true)` no `agent.db`, com o comentário "pré-release, sem usuários instalados". A spec inteira assume o contrário para o Contador: "anos de finanças", migração v8→v9 e v9→v10, invariantes e backup. Se a fase 3 esquecer uma migração, o Room apaga tarefas, memória, rotinas **e o ledger pessoal** em silêncio, e nenhum invariante do servidor cobre isso.

**Fechar:** exigir, como pré-requisito da fase 3, a remoção de `fallbackToDestructiveMigration` do `agent.db` (mantendo no `linked.db`), com uma migração explícita para cada versão e teste de upgrade a partir da v8. Sem isso, o pilar "livro pessoal" não tem a mesma garantia do livro da casa.

### B2. O gasto no cartão não aparece em nenhum relatório de competência

`ledger_event` de `card_purchase` tem `competence_month = NULL`; `installment` tem `cycle_month`, `amount_cents` e o `event_id`, mas **não tem `category_id` nem `competence_month`**. `categorias` é "por categoria, competência"; `anual` é "competência"; `orcamento` é "limite, gasto e restante por categoria"; `maiores` é "maiores despesas, com categoria". Nenhuma regra diz que esses quatro relatórios somam as parcelas do mês pelo `cycle_month` juntando com a categoria do evento pai. D14 exige exatamente isso ("o orçamento mensal precisa ver a parcela do mês"), mas a regra não existe no texto.

**Consequência:** como está escrito, uma casa que paga tudo no cartão tem `categorias` e `anual` vazios de despesa e `orcamento` sempre zerado. O contrário do critério 4.

**Fechar:** uma regra única — "relatórios de competência incluem `installment` ativo por `cycle_month`; a categoria é a do evento pai; `fee`/`interest` de cartão entram por `cycle_month`" — e o mesmo nos `kind` `orcamento`, `maiores`, `categorias`, `anual`, `comparativo` e `fluxo`.

### B3. `livre para gastar` conta a fatura duas vezes quando existe recorrência de pagamento da fatura

`livre` subtrai `scheduled` (`payable`, `forecast|confirmed`) com `due_on` até a data **e** `faturas em aberto` até a data (§7.7). A §7.6 define recorrência de `bill_payment` que "gera um `scheduled` `payable` por fatura". Numa casa que paga a fatura por recorrência — o caso normal — a mesma fatura entra duas vezes: uma como `scheduled`, outra como saldo devedor do ciclo.

**Fechar:** excluir do termo `scheduled` as linhas cujo `recurring.kind = bill_payment` (ou marcar no `scheduled` que ele é pagamento de fatura), ou deixar de subtrair a fatura quando o pagamento já está comprometido. A regra precisa dizer qual dos dois números representa o compromisso.

### B4. `scheduled.confirm` cria o kind errado para recorrência de `bill_payment` e `transfer`

A regra da §7.4.2 é: "`confirm` decide o kind do evento pela conta: cartão ⇒ `card_purchase`; conta não `credit` ⇒ `expense_cash`". Mas `recurring.kind` inclui `bill_payment` e `transfer`; no `bill_payment` o `account_id` é o **cartão** e o `counter_account_id` é quem paga. Pela regra, confirmar a fatura criaria uma **compra no cartão** (`card_purchase`), não um pagamento. No `transfer`, criaria `expense_cash`, não uma transferência. A §7.6 diz o contrário ("confirmar posta o pagamento e a alocação se recalcula").

O invariante 6 também afirma que `paid` de `payable` só tem `expense_cash`/`card_purchase`, o que tornaria a recorrência de `bill_payment`/`transfer` inválida por definição.

**Fechar:** `confirm` decide o kind por `recurring.kind` quando a linha veio de recorrência, e só usa a regra da conta para `scheduled` manual. Atualizar o invariante 6 para aceitar `bill_payment` e `transfer` conforme a origem.

### B5. O índice único do import está invertido entre a decisão e o schema

D31 e §13.2 (item 4) dizem que a unicidade de linha é **`unique(batch_id, occurrence)`**. O schema (§7.4), o comentário do próprio `import_row` e a tabela de riscos (§11) dizem **`unique(batch_id, line_no)`**. Não é empate: `occurrence` é "o ordinal da linha dentro do lote **com o mesmo fingerprint**" (§7.11). Dois fingerprints diferentes no mesmo lote têm ambos `occurrence = 0`; `unique(batch_id, occurrence)` rejeitaria a segunda linha legítima.

**Fechar:** manter `unique(batch_id, line_no)` no schema e corrigir D31 e §13.2. O dedupe global continua sendo a consulta por `(account_id, fingerprint, occurrence)`.

### B6. Lançamento novo com data em mês fechado não soma em nenhum total

`corrects_month` vale para "estorno, ajuste, **lançamento retroativo** e linha importada" (§7.4.2). Para um lançamento retroativo que não é estorno, a competência própria é o mês do `occurred_on` — um mês já fechado. `categorias`, `anual`, `comparativo` e `fluxo` leem esse mês do `snapshot` e "nunca recalculam do ledger"; a seção "ajustes posteriores" é só exibição e **não soma em total nenhum** (D49). Logo, uma despesa datada de setembro e lançada em novembro, com setembro fechado, aparece no `saldo` (o caixa saiu) e na seção de ajustes, mas **não entra em nenhum total mensal ou anual, nunca**.

Isso é diferente de um estorno: o estorno de original fechado tem competência no mês corrente e soma lá. O lançamento retroativo novo não tem mês corrente.

**Fechar:** decidir explicitamente uma das duas: (a) lançamento novo com data em mês fechado recebe competência no mês do **posting** e `corrects_month` do mês antigo (espelhando o estorno), ou (b) `anual`/`comparativo` incluem os ajustes posteriores no total do ano. Sem isso, a importação tardia de um extrato antigo (§7.11) move o saldo e não move nenhum relatório.

### B7. O `income` de reembolso de item privado usa um campo que só existe em `card_purchase`

A §7.5 manda o `income` de reembolso "herdar o `private_to_member_id` do original". A §7.4.2 diz: "`private_to_member_id` só existe em `card_purchase`". As duas regras não podem valer juntas; a validação por kind rejeitaria o próprio reembolso que a §7.3 cria.

**Fechar:** declarar a exceção — o `income` de reembolso de estorno de `card_purchase` é o único `income` que carrega `private_to_member_id` — e ajustar a regra de campos por kind e o invariante 10.

### B8. `sees_finances = 0` não consegue lançar na casa, e o que ele consegue ler vaza finanças

Duas metades do mesmo problema:

- **Escrita impossível na prática.** A matriz dá `fam.ledger.post` a `sees_finances = 0`, mas `income` e `card_purchase` exigem `account_id`; `fam.account.*` é **GESTOR-only**. O membro com 0 não tem rota para descobrir o `account_id` e só consegue lançar `expense_cash` com `account_id = NULL` (pago fora). A escrita que a §5.2 promete ("pode lançar despesa e receita") não é executável pela UI.
- **Leitura que vaza.** A mesma matriz dá `fam.scheduled.*`, `fam.goal.*`, `fam.jar.*` e `fam.recurring.*` a `sees_finances = 0`. `fam.scheduled.list` devolve todas as contas a pagar com valor, conta e categoria; `goal`/`jar` devolvem alvos. Isso é finanças da casa por qualquer definição, e contradiz "não pode ler totais, extratos ou relatórios".

**Fechar:** (a) uma rota de leitura mínima de contas para todos (`id`, `name`, `kind`, sem saldo), ou aceitar `account_name` no post; (b) restringir `scheduled.list`/`goal.list`/`jar.list`/`recurring.list` a `sees_finances = 1`, ou declarar em D19/D37 que esses valores são visíveis a todos e por quê. A matriz atual não permite responder "o que exatamente é finanças?".

### B9. Não existe campo de origem nas escritas `fam.*`, então o feed do §4 não pode ser produzido

A §4 promete: toda escrita na casa vinda do chat pessoal grava uma `chat_message(role = system, origin = personal, author_member_id = ...)` no feed. Mas nenhuma rota de escrita do contrato (`fam.task.upsert`, `fam.list_item.upsert`, `fam.ledger.post`, …) carrega `origin`/`via`. O servidor vê apenas o `Bearer pass` do membro; não distingue a escrita feita no app da casa da escrita feita pela ferramenta `house_*` do turno pessoal. O critério 2 não é implementável como está.

**Fechar:** acrescentar `origin` (`household|personal`) ao corpo de toda escrita que gera feed, ou um header assinado pelo transporte, e declarar que o servidor ignora o valor quando a chamada vier da sessão da casa.

### B10. O cursor de leitura do chat não é devolvido por rota nenhuma; o full sync destrutivo o perde

O espelho tem `chat_read(member_device_id, last_seq)`, mas `fam.sync` não devolve `chat_read` (a lista de saída tem `household`, `member`, `schema_version`, `tasks`, `lists`, `list_items`, `reminders`, `members`, `deleted`) e `fam.chat.since` também não. Depois de uma migração destrutiva do espelho (versão menor), o app refaz `since_ms = 0`, apaga o `chat_read` local e **não tem de onde recuperar o cursor**: ou marca tudo como não lido (badge gigante e sync pesado), ou assume `max(seq)` e esconde não lidas reais.

O mesmo vale para o segundo aparelho: o aceite grava `chat_read.last_seq = member.joined_seq`, então um tablet novo nasce com **todo o histórico do membro como não lido**.

**Fechar:** `fam.sync` (ou `fam.chat.since`) devolve `chat_read.last_seq` do aparelho chamador; o full sync restaura o cursor. Declarar se o segundo aparelho começa em `joined_seq` ou em `max(seq)`.

## 3. Maiores

### M1. `statement.credit_cents` não é recalculado no estorno do pagamento

`credit_cents` é uma coluna gravada no `statement` (§7.5), e a §7.4.2 manda o estorno de `bill_payment` "reverter o pagamento; a fatura volta a ficar em aberto pelo valor estornado, e a alocação derivada se recalcula" — mas não manda zerar/recalcular o `credit_cents` que aquele pagamento criou. Como `credit_cents` entra na fórmula do saldo devedor, o estorno de um pagamento acima do saldo deixa um crédito fantasma que reduz a dívida para sempre, e nenhum dos 10 invariantes verifica isso.

**Fechar:** declarar `credit_cents` derivado (recalculado junto com `total_cents`) ou incluir o recálculo na transação do estorno, com invariante.

### M2. `installment_advance` não tem como nomear a compra

A §7.5 diz que o evento "nomeia a compra (pelo `account_id` do cartão) e as parcelas (`installment_ids`) ou, quando a lista vem vazia, todas as parcelas daquela compra". `account_id` identifica o **cartão**, não a compra, e `ledger_event` não tem `purchase_event_id`. Com `installment_ids` vazio, "aquela compra" não tem referente.

**Fechar:** acrescentar `purchase_event_id` ao payload (e à regra do kind) ou proibir lista vazia. Declarar a ordem das parcelas movidas.

### M3. O estorno de `installment_advance` pode reescrever um ciclo fechado

A §7.4.2 exige que o **ciclo de origem** esteja aberto para desfazer, mas não exige que o **ciclo de destino** (para onde as parcelas foram movidas) esteja aberto. Se o destino já fechou, mover de volta altera uma fatura com `snapshot` (D18). Também não se diz que o estorno limpa `anticipated_by_event_id`.

**Fechar:** exigir os dois ciclos abertos (origem e destino) e limpar `anticipated_by_event_id` no estorno.

### M4. `reversal.occurred_on` não tem regra

O schema tem `occurred_on` no `reversal`; a §7.4.2 só define o **efeito** ("oposto do estornado"), não a **data**. É a data que decide em que extrato o caixa volta, se o evento cai antes de `opening_on` (invariante 8) e qual é o saldo corrente. Se o estorno herdar a data do original, o caixa volta para o passado; se usar a data do estorno, o efeito é corrente. Nenhuma das duas está escrita.

**Fechar:** `occurred_on = data do estorno` por padrão, com a competência seguindo D8; declarar a exceção (se houver) e o efeito no invariante 8.

### M5. Turno sem superfície de estado: mensagem fica sem resposta e sem erro

`turn` é persistido, mas não há rota para lê-lo (`fam.turn.list`/`get`) e nenhum `chat_message` de erro é prometido. No boot, `running` vira `failed` (D42); o usuário fica com a mensagem dele no feed, nenhuma resposta e nenhum aviso — o `fam.turn.finished` só chega a quem está conectado. A reconexão no meio de um turno também não sabe se ele ainda roda.

Além disso, a §3.4 diz que o `seq` de fan-out é uma linha em `event_seq` e que a reconexão reemite "o que ficou para trás", mas não diz **quais** eventos são persistidos. Se `fam.chat.delta` entra no `event_seq`, o banco cresce com deltas efêmeros; se não entra, a reemissão não os tem.

**Fechar:** `fam.sync` devolve os `turn` abertos (`id`, `message_id`, `status`, `position`) e o servidor grava uma `chat_message` de erro quando um turno falha; declarar quais eventos ganham `seq` e quais são só transientes.

### M6. As rotas de `delete` não têm semântica para linha referenciada

`fam.account.delete`, `fam.category.delete`, `fam.budget.delete`, `fam.goal.delete`, `fam.jar.delete`, `fam.recurring.delete` e `fam.scheduled.delete` existem sem dizer o que acontece quando há eventos, parcelas, `statement`, `jar_entry` ou `scheduled` apontando para a linha. O ledger é imutável e o saldo histórico depende da conta; apagar uma conta com eventos quebra o invariante 3 ou deixa eventos órfãos. `credit_card` não tem `delete` nenhuma.

**Fechar:** conta com evento/`statement` só arquiva (`archived = 1`); categoria/goal/jar com referência só arquiva ou é recusada com `conflict`; `recurring.delete` mantém as ocorrências já geradas; `scheduled` pago não é apagável. Acrescentar `fam.credit_card.delete` ou declarar que se apaga junto com a conta.

### M7. A regra "nenhuma resposta de lista é ilimitada" é contradita pela própria tabela

A §3.4 termina com "Nenhuma resposta de lista é ilimitada". `fam.account.list`, `fam.category.list`, `fam.budget.list`, `fam.goal.list`, `fam.jar.list`, `fam.recurring.list`, `fam.scheduled.list` e `fam.household.audit` não têm `limit`/`has_more`; `fam.import.preview` devolve todas as linhas. `fam.sync` aceita `limit` mas não define se é por tabela ou total, nem como `before/after` convive com `since_ms` (o próximo cursor não é devolvido, e repetir `since_ms` com `limit` devolve a mesma página).

**Fechar:** ou a regra vale e todas as listas paginam, ou a frase vira "as listas grandes (`sync`, `chat.since`, `import.preview`, `audit`) paginam". Definir o cursor de continuação do `sync`.

### M8. A gramática de recorrência não define o número do dia da semana — e há dois motores

`weekly:<0-6>` e `biweekly:<0-6>` não dizem se 0 é domingo ou segunda. O motor Kotlin (`java.time.DayOfWeek`, 1 = segunda) e o TypeScript (`Date.getDay()`, 0 = domingo) partem de convenções diferentes: é exatamente a divergência silenciosa que D6 existe para impedir. Também ficam sem regra: a âncora do `biweekly` (o `start_on`? o `at`?), `yearly:02-29` em ano não bissexto, e se `end_on` é inclusivo.

**Fechar:** fixar `0 = domingo … 6 = sábado`, a âncora do `biweekly`, o fallback de 29/02 e a inclusividade de `end_on`, e pôr os quatro casos nas fixtures.

### M9. O prazo de 30 dias do chat não vale para o backup, e o espelho não é cifrado

A §6.1 promete apagar o texto em 30 dias e a §11 promete backup diário para fora da VPS, sem dizer por quanto tempo o backup é guardado. O texto apagado continua nos backups (e no `command_log` por 90 dias, se a resposta o contiver). "Apagar" não é apagar.

Além disso, `household.db` é Room comum, sem cifra; três telefones passam a guardar o financeiro da casa em claro, enquanto a spec é cuidadosa com o `pass` no `EncryptedSharedPreferences`.

**Fechar:** declarar a retenção do backup (e que o texto do chat sobrevive a ela) ou aplicar a mesma poda aos backups; declarar se o `household.db` é cifrado ou aceitar o risco explicitamente.

### M10. A janela de idempotência (90 dias) é menor que a janela de offline que a spec admite

`command_log` fica 90 dias; o `outbox` preserva a chave "para sempre" e a spec admite aparelho offline por tempo indeterminado. Depois de 90 dias, repetir o envio de `fam.task.upsert`/`fam.reminder.upsert`/`fam.chat.send` não acha o `command_log` e **cria a segunda linha** — o `ledger_event.idempotency_key` é permanente, mas as tabelas de chat/tarefa não têm chave única. A afirmação "`command_log` garante que não nascem duas linhas" é falsa fora da janela.

**Fechar:** ou a retenção do `command_log` acompanha o `outbox` (ou é permanente para escritas do app), ou o `outbox` expira junto; declarar o comportamento no vencimento.

### M11. O `seq` do chat é atribuído "dentro da transação da fila", mas a resposta é síncrona

A §6 diz que o `seq` é `max(seq)+1` "dentro da transação da fila"; a §3.4 diz que `fam.chat.send` devolve `seq` e `message` na hora, e a própria §6 exige que a mensagem apareça no feed enquanto está na fila ("Ana está perguntando — sua mensagem entra na sequência"). As duas coisas só coexistem se a mensagem for inserida no envio e a fila for só o `turn`. Como está, não se sabe quando a linha nasce, e a mensagem de quem espera pode não existir para os outros.

**Fechar:** declarar que o `seq` e a linha de `chat_message` são gravados no `send` (transação curta) e que a fila serializa só a execução do turno.

### M12. O estorno de compra parcelada pode deixar dívida residual e o reembolso tem destinatário ambíguo

Dois pontos do mesmo fluxo:

- Se a compra tem ciclos **fechados e não pagos**, eles "permanecem" (§7.3/§7.4.2), mas o estorno é aceito porque existe algum ciclo aberto. O usuário "estorna a compra" e continua devendo as parcelas dos ciclos fechados, sem aviso. A resposta deveria devolver o valor residual.
- O reembolso vai para o `counter_account_id` do **último** `bill_payment` que alocou "naqueles ciclos". Se dois pagamentos, de contas diferentes, cobriram ciclos diferentes, um deles recebe o reembolso inteiro. Não há regra de rateio (e rateio está fora de escopo), então a regra precisa escolher e declarar.

**Fechar:** devolver `residual_closed_cents` no estorno; definir o destinatário como a conta do pagamento mais recente (e declarar que é uma escolha, não um rateio).

### M13. `jar_entry` não é desfeito quando o evento ligado é estornado

`jar_entry.event_id` liga o aporte ao lançamento ("sobra do mês"). Se esse `income` é estornado, o `jar_entry` continua, e `reservado` segue contando um dinheiro que voltou — `disponível` fica menor para sempre. Nenhum invariante cobre isso.

**Fechar:** o estorno de um evento com `jar_entry.event_id` cria o `jar_entry` inverso na mesma transação (ou é recusado se o saldo da caixinha não cobrir).

### M14. A reserva de emergência não tem rota

A §7.7 define "Reserva de emergência = `emergency_multiple` × média dos gastos fixos dos últimos três meses", mas nenhum `kind` de `finance_report` a devolve (`resumo` devolve saldo, disponível, reservado, faturas e livre). O número existe na prosa e não no contrato.

**Fechar:** incluir no `resumo` (com a janela em `assumptions`) ou criar `kind="reserva"`.

### M15. Item privado de membro revogado fica invisível e inestornável

A §7.5 diz que o item privado só é visto pelo dono e que "os outros membros não o veem em lugar nenhum"; a §5.2 permite ao GESTOR estorná-lo. Se o dono é revogado, ninguém vê o item (nem o gestor) e só o gestor pode estorná-lo — às cegas. O item continua no `statement.total_cents` e no `private_by_member` do `snapshot` para sempre. O PDF de fatura ainda mostra "1 item privado — R$ X" ao gestor (§7.11), o que contradiz "em lugar nenhum".

**Fechar:** declarar que o GESTOR vê a linha mascarada (valor, sem descrição) e pode estornar; ou que o item do revogado é transferido para o gestor; ou que fica congelado e o relatório explica.

### M16. O retry do aceite devolve `invite_used` e não devolve os ids

D47 diz que o aceite é repetível porque o aparelho já tem o `pass`. Mas a resposta perdida continha `member_id`, `member_device_id` e `joined_seq`; no retry o servidor responde `invite_used` (erro), e o app não tem esses valores. O `fam.sync` devolve `member` (com `joined_seq`) mas não `member_device_id`, e a spec não diz que o app deve tratar `invite_used` como "siga para o sync".

**Fechar:** no retry com o mesmo `pass_hash`, devolver os ids (o servidor os conhece) ou declarar explicitamente o caminho `invite_used → fam.sync`, e incluir `member_device_id` no sync.

### M17. Mudar `closing_day`/`due_day` não tem regra para faturas existentes

`fam.credit_card.upsert` aceita `closing_day` e `due_day` a qualquer momento. As `statement` já gravadas guardam `closing_on`/`due_on` antigos; as `installment` guardam `cycle_month`; a alocação ordena por `due_on`. Mudar o dia pode criar ciclos sobrepostos ou um ciclo sem `statement`, e a compra seguinte passa a cair num ciclo diferente da mesma parcela. Nada disso é tratado.

**Fechar:** permitir a mudança só a partir do próximo ciclo sem parcelas/`statement`, ou recalcular os ciclos futuros explicitamente.

### M18. O recálculo de `opening_on` no import pode contar a própria linha importada

A §7.4.2 recalcula `opening_balance_cents = opening_balance_cents − soma dos eventos de caixa em [nova_data, opening_on_antiga)` na mesma transação do import. Se os eventos do lote forem inseridos antes do recálculo, e a linha mais antiga estiver nessa janela (é a própria `nova_data`), ela entra na subtração e o saldo fica errado. A ordem não é declarada.

**Fechar:** recalcular **antes** de inserir os eventos do lote, ou excluir `import:<batch>:%` da janela.

### M19. `livre para gastar` ignora recebíveis, mas o gasto diário usa "o próximo recebimento"

`livre` subtrai `scheduled` `payable` e não soma `receivable` (`forecast|confirmed`). Em seguida, "gasto diário possível = `livre` ÷ dias até o próximo recebimento". Se o salário de amanhã é uma recorrência `receivable`, o `livre` não o considera, mas o divisor sim; o número diário sai pessimista e a conta não fecha. Pode ser deliberado (conservador), mas não está declarado.

**Fechar:** declarar que `livre` é conservador e ignora recebíveis, ou somar os recebíveis confirmados até a data no numerador do gasto diário.

### M20. O `outbox` e o `chat_draft` aparecem dentro do `household.db` e depois são movidos para fora

A §3.3 lista, no schema do espelho v1, `chat_draft(...)`, `outbox(...)` e `sync_state(...)`; duas linhas depois diz que `chat_draft` e `outbox` "**não podem** viver no arquivo que a migração destrutiva recria: ficam em `household_outbox.db`". A §13.2 afirma que isso foi corrigido, mas a lista do schema continua com os dois. Quem implementar a lista cria as tabelas no arquivo errado.

**Fechar:** remover as duas da lista do `household.db` e deixar só `sync_state` (ou mover o `sync_state` junto, se ele também precisa sobreviver).

### M21. O payload de `fam.ledger.post` não é definido

A tabela do contrato diz só "`idempotency_key`, evento". O `ledger_event` não tem `installments` (o número de parcelas da compra) nem diz como `private_to_member_id`, `category_id`, `description` e `payer_member_id` viajam; `installments` é campo de `scheduled`/`recurring`, não do evento. Duas implementações (app e servidor) vão divergir no nome e no formato.

**Fechar:** uma tabela "campos por kind" no contrato, com `installments` só em `card_purchase`, `direction` só em `adjustment`, e a lista de proibições que a §7.4.2 já tem.

### M22. As ferramentas `house_member_*` podem fabricar convites e o contexto do modelo não é filtrado

`house_member_*` está na lista de ferramentas da casa (§8.1) sem dizer o que faz. Se incluir `invite`, um GESTOR pode pedir ao agente "convida a Ana" e o token de uso único entra no transcript do chat e no contexto do modelo — o oposto de D34. Além disso, a matriz de permissões cobre as rotas `fam.*`, mas não o **prompt/contexto** que o servidor monta para o turno: um membro com `sees_finances = 0` pode receber no contexto o histórico do chat (D20 só limita o que é anterior à entrada) e números financeiros ditos por outros. O modelo é um caminho de leitura não coberto.

**Fechar:** `house_member_*` só lê (ou o convite devolve um link que o app renderiza sem texto); declarar que o contexto do turno é montado com o mesmo filtro de `sees_finances` (e que o histórico do chat é a exceção já declarada em D20).

## 4. Menores

| # | Onde | Problema |
| --- | --- | --- |
| m1 | §4, §3.4 | `op_id` aparece na resposta `202` e não existe em nenhuma tabela nem em outro ponto do contrato. |
| m2 | §6 vs §7.4 | O `turn` da §6 não tem `position`; o schema da §7.4 tem. |
| m3 | §7.4 | `chat_message.author_member_id` não diz que é nulo para `role = assistant`; `origin` do assistant também não é definido. |
| m4 | §7.4.2 | A chave de replay é escopada por `(household, member, key)`, mas não pelo método: um `cmd:<uuid>` de chat e um de ledger com a mesma chave devolvem a resposta um do outro. |
| m5 | §5.1, D34 | Se a resposta do convite se perde, o replay devolve `invite_already_delivered` e o token não pode ser reexibido: o gestor precisa criar outro convite. Não está declarado. |
| m6 | §3.4 | `fingerprint_mismatch` é detectado no cliente (o servidor não vê o próprio fingerprint), mas está na lista de erros do servidor; `conflict` não é usado por nenhuma regra; não há código para erro interno. |
| m7 | §7.4.2 | O primeiro fechamento (qual mês inicial?), `recurring.end_on` inclusivo e `scheduled.delete` de linha paga não têm regra. |
| m8 | §7.4 | `budget` e `goal` não têm `created_at`/`updated_at`; `jar.account_id` não diz o que significa fora da caixinha da fatura; `saldo` não diz se `opening_balance` é no início ou no fim de `opening_on`; `extrato` não diz qual é o saldo inicial quando `from` é no meio do histórico. |
| m9 | §7.5 | `fam.finance.alerts.ack` não diz que só aceita ids do próprio membro; membro incluído depois do cruzamento não recebe o alerta retroativo; a métrica de "uso" do limite (dívida? fatura? alocado?) não é definida. |
| m10 | §7.11 | O `commit` de um lote não diz se é atômico (tudo ou nada) nem o que acontece com linhas `failed`; o limite de 4 MB não diz se é do base64 ou do arquivo; `preview` não pagina. |
| m11 | §7.11, D46 | `tesseract` sem `por.traineddata`, sem timeout e sem limite de tamanho/processos; um PDF malformado pode segurar o processo. |
| m12 | §5.1 | O aceite é um `POST` HTTP e o `Net.kt` atual é só WSS; o pin por fingerprint para essa chamada única não é descrito (e é justamente a chamada que carrega o token). |
| m13 | §3.3 | `RemoteHub.session` é usado por `MainActivity`, `Assist*`, `WatchRelay`, `BrowserEngine` e cards; a spec só cita `AgentRuntime`. A migração para "mapa por tipo" tem mais consumidores do que o texto sugere. |
| m14 | §5.1 | Um membro novo com `sees_finances = 1` vê todos os relatórios financeiros anteriores à entrada; o piso `joined_seq` só protege o chat. Não está declarado como consequência aceita. |
| m15 | §3.4 | `fam.list.upsert` não está na lista de rotas com `rev`; "as configurações do ledger aceitam `rev`" não nomeia quais. |
| m16 | §7.5 | `credit_cents` maior que a dívida deixa o saldo devedor negativo e o limite disponível no teto; não há invariante nem regra para o excedente. |
| m17 | §7.4.2 | `bill_payment` não proíbe `counter_account_id` de conta `credit`; o `income` de reembolso para essa conta violaria a regra de que `income` não aceita `credit`. |
| m18 | §7.4.2 | Uma `scheduled` paga por `card_purchase` que depois é estornada continua `paid` com `paid_event_id` apontando para evento estornado (o reset só existe para `bill_payment`). |
| m19 | §7.4.1 | As tabelas do ledger pessoal também serão criadas no `linked.db` (mesma classe `AppDb`), vazias; a spec não menciona. |

## 5. Contradições internas (resumo)

| A | B | Onde |
| --- | --- | --- |
| `unique(batch_id, occurrence)` (D31, §13.2) | `unique(batch_id, line_no)` (schema, §11) | B5 |
| `origin` no feed do §4 | nenhuma rota de escrita aceita `origin` | B9 |
| `income` herda `private_to_member_id` (§7.5) | `private_to_member_id` só em `card_purchase` (§7.4.2) | B7 |
| `confirm` decide pela conta (§7.4.2) | recorrência de `bill_payment`/`transfer` (§7.6) | B4 |
| `outbox`/`chat_draft` no `household.db` (§3.3) | "não podem viver" nele (§3.3, D45) | M20 |
| "Nenhuma resposta de lista é ilimitada" (§3.4) | 8 listas sem `limit` | M7 |
| "`command_log` garante que não nascem duas linhas" (§6) | retenção de 90 dias (§3.4) | M10 |
| "`sees_finances = 0` pode lançar" (§5.2) | `fam.account.*` é GESTOR-only | B8 |
| "Ajustes não somam" (D49) | lançamento retroativo com competência no mês fechado | B6 |
| "Nenhum ponto em aberto" (cabeçalho) | esta lista | — |

## 6. O que está sólido (não mexer)

- A separação dos dois eixos (caixa × competência) e a proibição de número na prosa (§7.8) são a melhor parte do documento.
- D23 (alocação derivada por FIFO de pagamentos) fecha a contradição de `statement_id` e o critério 9 é verificável.
- D8 + D44 (competência do estorno e `BEGIN IMMEDIATE` com o snapshot na mesma transação) resolvem a corrida de fechamento.
- D31/D33/D34/D36/D47 (dedupe, convite, resposta redigida, espelho sem hash, `pass` gerado no aparelho) são coerentes entre si, exceto os pontos B5/B7/M16.
- D39 (recuo de `opening_on` com recálculo) e D48 (`closing_on` em vez de `due_on`) são correções certas.
- A decisão de não ter push e de reutilizar o pipeline pessoal de lembrete (§6.2) é honesta e bem delimitada.
- As fixtures de conformidade (§8.2) são a defesa certa contra a divergência Kotlin/TypeScript; faltam os casos de B2, B4, B6 e M8.

## 7. Correções mínimas para uma Rev.7

Ordem sugerida, com decisões novas:

1. **D50** — `agent.db` sem `fallbackToDestructiveMigration` a partir da fase 3 (B1).
2. **D51** — relatórios de competência incluem `installment` por `cycle_month` com a categoria do evento pai (B2).
3. **D52** — `livre para gastar` não conta duas vezes a fatura paga por recorrência (B3).
4. **D53** — `scheduled.confirm` usa `recurring.kind` quando a linha é gerada; invariante 6 atualizado (B4).
5. Corrigir D31/§13.2 para `(batch_id, line_no)` (B5).
6. **D54** — lançamento novo com data em mês fechado: competência no mês do posting + `corrects_month`, ou inclusão no anual (B6).
7. **D55** — exceção de `private_to_member_id` no `income` de reembolso (B7).
8. **D56** — leitura mínima de contas para todos + restrição de `scheduled/goal/jar/recurring` por `sees_finances` (B8).
9. **D57** — `origin` obrigatório nas escritas que geram feed (B9).
10. **D58** — `fam.sync` devolve `chat_read` e os `turn` abertos (B10, M5).
11. **D59** — `credit_cents` derivado, recalculado no estorno de `bill_payment` (M1).
12. **D60** — `reversal.occurred_on` = data do estorno (M4); `installment_advance` com `purchase_event_id` e os dois ciclos abertos (M2, M3).
13. Fechar os majors M6–M22 e os menores na mesma revisão; nenhum exige redesenho, só uma frase de regra por item.
14. Acrescentar às fixtures: cartão em `categorias`/`orcamento`, `confirm` de `bill_payment` e `transfer`, retroativo em mês fechado, `credit_cents` após estorno, `installment_advance` com destino fechado, `income` de reembolso privado, e o dia da semana 0/6 nos dois motores.

## 8. Status recomendado

Trocar o cabeçalho para:

> Status: **aberto para revisão** — Rev.6 não está fechada para plano. B1–B10 são bloqueadores; M1–M22 e m1–m19 entram na Rev.7. Nenhuma fase deve começar antes de B1–B5; B6–B10 podem ser fechados junto com o plano da fase correspondente, mas precisam de decisão escrita antes.
