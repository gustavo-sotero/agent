# Auditoria de UX — agente/chat × telas, notificações, hábitos e histórico do chat (2026-12-28)

> **Arquivo único desta sessão.** Reúne a auditoria de paridade agente/chat × telas (lote A, achados A1–A11), a spec aprovada no grilling e a auditoria de notificações, hábitos, histórico do chat e UX (lote B, achados B1–B8), com ledger, cobertura, limites e bloco de status.

Data: 2026-12-28.
Procedência: `main` em `11f6b3f5` (árvore suja pré-existente preservada); itens do lote B registrados em `TODO.md` (seção "Levantado em 2026-12-28 (notificações, hábitos e histórico do chat)") e auditados diretamente no código.
Método: leitura de código, comparação das `ToolSpec`s registradas contra telas/DAO/repositórios (lote A) e leitura direta dos arquivos citados, emissores de notificação, rotas e renderizadores (lote B), confrontando as citações do TODO; execução de testes-alvo. Nenhum arquivo de código, configuração ou dado do usuário foi alterado; o único artefato criado é este relatório.
Testes-alvo: lote A — `ListToolsTest`, `PromptCoverageTest`, `DestructiveContractTest` (`BUILD SUCCESSFUL in 15s`, JDK 17); lote B — `ChatRetentionTest`, `HabitReminderFlowTest`, `ReminderChannelTest`, `QuietNoticeTest`, `OpenUiButtonsAndPromptTest`, `RoutineToolsTest` (`BUILD SUCCESSFUL in 31s`, JDK 17).
Confiança: "confirmado" = evidência lida no código (ou confirmado no levantamento registrado, quando indicado); "parcialmente confirmado" = parte da premissa se confirmou e parte foi corrigida; "refutado" = premissa literal não se sustenta.
Severidade: crítico = dados/dinheiro/autorização/sistema fora; alto = função quebrada sob condição plausível; médio = degrada ou encarece mudança; baixo = ruído. A prioridade original do `TODO.md` (P0/P1/P2) aparece entre parênteses.

## Veredito

O problema relatado — o agente não consegue excluir nem editar um item da lista de mercado — **não é isolado**. É um padrão sistêmico: em quatro domínios centrais (Listas, Pessoas, Lugares e Inbox) a tela, o banco e os repositórios já têm ações de edição/exclusão/arquivamento, mas as ferramentas expostas ao agente cobrem apenas criar, ler ou alternar. O agente fica amputado da principal experiência do usuário, o chat, e precisa mandar o usuário abrir a tela para terminar tarefas banais.

O caso das listas é ainda mais grave porque `docs/features.md:80` afirma que o agente alcança as mesmas linhas da tela com `list_add`, `list_check` e `list_items` — o que é falso para mover, excluir item e excluir lista. Além disso, a própria tela de Listas **não edita o texto de um item nem renomeia uma lista**, embora o DAO suporte `updateItem`/`updateList`; ou seja, “editar item” não existe em nenhum dos dois lados hoje.

Classificação de severidade usada: crítico = dados/dinheiro/autorização/sistema fora; alto = função quebrada sob condição plausível; médio = degrada ou encarece mudança; baixo = ruído. **Nenhum achado se qualifica como crítico** por esse critério; o caso reportado é **alto (P0 de UX)**.

### Lote B

Escopo independente dos achados A1-A11 (paridade agente/chat × telas).

Os oito itens se agrupam em três frentes: (1) contexto e histórico do chat (B1); (2) notificações e hábitos — coerência com o tipo, destino/deep link, tom e limpeza (B2, B3, B4, B7); (3) superfícies de retomada, rotinas internas e entrada de texto do agente (B5, B6, B8). A auditoria confirmou o núcleo dos oito problemas, mas corrigiu premissas relevantes: em **B1** a compactação **não apaga nem esconde `chat_items`** (o comentário de `AgentRuntime.compact()` diz explicitamente “The chat the user sees stays”); o defeito real é o reset silencioso do contexto do modelo (`turns`/`claude_session`) sem marcador visível, com a retenção de 90 dias já existente. Em **B2** o `+1` é sempre adicionado, mas `setProgress` só é aplicado quando `target > 1`. Em **B4**, `QUIET` é reconhecido por wakes (`WakePlan.isQuiet`), não por rotinas (que só aceitam `[[no-update]]`/`[SILENT]`), e `Replanner` não notifica — quem notifica é `MorningSummary`, no mesmo arquivo. Em **B6** já existem trabalhos internos fora da tabela de rotinas (`InboxTriage`, `Replanner`, `MorningSummary` via WorkManager), mas só `Wakes` e `CardScripts` são filtrados da UI; `CardScripts` ainda vaza no `routine_list`, e `Overnight` cria rotina visível. Em **B7**, hábitos **não** definem `VISIBILITY_PRIVATE` (só lembretes e foco definem); rótulos e plural foram conferidos nas strings. Em **B5**, tocar numa sugestão hoje **só preenche o composer**, não envia. **B8** foi confirmado: não há input OpenUI e o prompt manda texto livre para `ask_user` (`allow_custom: true`), cujo cartão nativo já cobre o caso. B3 e B7 (deep link, tom/voz do agente, emissores, ações, quiet hours, privacidade, canais) foram os mais confirmados e ampliados. Pelo critério de severidade, o lote não tem críticos: B1 fica reclassificado de “alto/P0” para **médio (P0 de produto)** porque não há perda do visual; B2 e B3 seguem **altos**; B4–B8 seguem médios.

## Críticos

Nenhum (lote A e lote B).

## Ledger ranqueado

| ID | Sev. | Eixo | Achado | Local principal | Confiança | Custo |
|---|---|---|---|---|---|---|
| A1 | Alto | interface | Listas: agente não exclui/edita/move item, não exclui/renomeia lista, não lista listas e não recebe ids; erros e duplicação | `tools/ListTools.kt:33-100` | confirmado | M |
| A1b | Médio | interface | Tela de Listas também não edita texto do item nem renomeia lista, apesar de `ListDao` suportar | `ui/screens/Lists.kt:57-66,176-218` | confirmado | S |
| A2 | Alto | interface | Pessoas: agente não edita/exclui pessoa, não remove data/presente/log, não favorita; `person_get` omite ids | `tools/PersonTools.kt:38-140` | confirmado | M |
| A3 | Alto | interface | Lugares: agente não edita/exclui lugar nem edita/liga-desliga trigger; só cria, lê e remove trigger | `places/PlaceTools.kt:20-114` | confirmado | M |
| A4 | Alto | interface | Inbox: agente não cria tarefa, não faz snooze/arquiva/restaura/desfaz snooze de item | `tools/InboxTools.kt:16-50` | confirmado | M |
| A5 | Médio | interface | Tarefas concluídas são invisíveis para `task_list`; agente não descobre id para reabrir/editar/apagar | `tools/TaskTools.kt:309-322` | confirmado | S |
| A6 | Médio | segurança | Library: agente cria share link mas não lista nem revoga; tela e servidor já revogam | `tools/LibraryTools.kt:94-107` | confirmado | S |
| A7 | Médio | interface | Meetings (flag): agente não lista reuniões nem apaga transcrição; tela e servidor já fazem | `tools/AdvancedServerTools.kt:104-140` | confirmado (flag) | S |
| A8 | Médio | interface | Mail: agente cria reply draft mas não lista/edita/cancela/apaga draft; servidor tem rotas, UI não mostra drafts | `tools/MailTools.kt:82-102` | confirmado | S |
| A9 | Médio | interface | Inbox: `inbox_mute` é mão única; não existe tool para desmutar app (só Settings UI) | `tools/InboxTools.kt:53-68` | confirmado | S |
| A10 | Baixo | arquitetura | Documentação/AppKnowledge vendem paridade inexistente e não dizem ao agente o que é UI-only nesses domínios | `docs/features.md:80`; `agent/AppKnowledge.kt:29-44` | confirmado | S |
| A11 | Baixo | interface | Flags P2: Workflow sem update/delete; CRM sem delete de contato/deal (off por padrão) | `tools/WorkflowTools.kt:36-124`; `tools/CrmTools.kt:104-256` | confirmado (flag) | S |
| B1 | Médio (P0) | interface | Compactação noturna limpa `turns`/`claude_session` sem marcador visível; o visual `chat_items` **não** é apagado (premissa do TODO corrigida); retenção de 90 dias já existe | `agent/AgentRuntime.kt:2462-2465,830,1634-1640`; `triggers/Overnight.kt:125-126`; `data/ChatRetention.kt:14,23-39`; `triggers/Reminders.kt:298-299`; `system/Alarms.kt:167` | confirmado com premissa corrigida | M |
| B2 | Alto (P1) | interface | Hábito check sempre recebe `+1` (progresso só existe para `target > 1`); toque abre `MainActivity` sem extra e a tela da manhã (`hour >= 4`) engole o toque à noite; sem item de chat | `triggers/HabitReminders.kt:282-287,324-328`; `triggers/Overnight.kt:28,47-51`; `MainActivity.kt:514-518,1428-1430`; `ui/Routes.kt` (`habitsWith`) | parcialmente confirmado (premissa de `setProgress` corrigida) | S/M |
| B3 | Alto (P1) | interface | Deep link `chat_item` só existe para pergunta múltipla/custom e falha fora das 400 linhas; rotina/lembretes/hábitos/lugares/datas/manhã/heads-up/notify_user sem `ChatItem`/destino; tom seco; riscos de duplicidade, badge, lockscreen e chat remoto | `system/Phone.kt:40-78,88-109`; `MainActivity.kt:201-209,269,287-289`; `ui/screens/Chat.kt:391-403,417-418`; `triggers/Reminders.kt:705-709`; `triggers/FocusAlarms.kt:82-92`; `agent/AgentRuntime.kt:2383-2393,2411-2415,1634-1640` | confirmado e ampliado | L |
| B4 | Médio (P1) | interface | `QUIET` não é marcador de rotina (é de wake); `Reminders.notice` duplica card em fim natural de 1 tentativa; `notify_user` sem quiet hours/dedupe e IDs timestamp empilhando; vários emissores sem destino/quiet; `Replanner` não notifica (`MorningSummary` sim) | `agent/SilentMarker.kt`; `triggers/Routines.kt:417-482`; `agent/AgentRuntime.kt:2412-2415`; `triggers/Reminders.kt:258-261,387-390,404-459,781-799`; `system/Phone.kt:63`; `triggers/Replanner.kt:47-49,77-134`; `triggers/Proactive.kt:406-407`; `triggers/Wakes.kt:143,146-154` | confirmado com correções | L |
| B5 | Médio (P2) | interface | “Experimente” só aparece em boas-vindas (chat vazio) ou na tela da manhã; não há faixa ao retomar após horas/dia com histórico; toque só preenche o composer (não envia) | `ui/screens/Chat.kt:543-547,1081-1138,161-162,489-491`; `MainActivity.kt:1378,1428-1430`; `triggers/Overnight.kt:111` | confirmado com nuance | M |
| B6 | Médio (P2) | arquitetura | Sem flag/registro de rotinas internas: só `Wakes`/`CardScripts` são filtrados da UI; `CardScripts` vaza no `routine_list`; `routine_update/delete` sem guarda de kind; `Overnight` é rotina visível; já existem jobs internos soltos via WorkManager | `MainActivity.kt:1982-2006`; `tools/AgentTools.kt:237-290`; `data/Db.kt:154-187,546`; `ui/screens/Routines.kt:73-116`; `App.kt:58`; `inbox/InboxTriage.kt:26`; `triggers/Replanner.kt:32,78`; `Settings.kt:255-262` | parcialmente confirmado | M |
| B7 | Médio (P2) | interface | 4 ações em hábito, 4/5 em tarefa, só 1 em rotina; quiet hours não centralizado (vários chamadores diretos furam); canais acumulados sem limpeza; visibilidade privada só em lembretes/foco (hábitos não); check-in repete copy de lembrete; rótulos variam e `svc_reminder_gave_up` tem “1 tries” | `system/Phone.kt:40-78,88-109,63`; `triggers/Reminders.kt:350,366-371,384,606-607,685-799`; `triggers/HabitReminders.kt:122,324-328`; `triggers/ReminderEscalation.kt:77-88`; `system/Channels.kt`; emissores diretos (`places/Geofences`, `people/PersonReminders`, `inbox/InboxActions`, `triggers/FocusAlarms`, `triggers/Wakes`, `remote/Mentions`, `assist/LiveHost`) | confirmado com correções | S/M |
| B8 | Médio (P2) | interface | OpenUI não tem input/texto livre; ações só `@ToAssistant`/`@OpenUrl`; prompt manda texto livre para `ask_user` (`allow_custom: true`), e `AskUserCard` já cobre texto livre/estados/erro | `ui/openui/OpenUiView.kt`; `ui/openui/OpenUiLang.kt`; `app/src/main/assets/openui-prompt.txt:73-80,132-134`; `ui/AskUserCard.kt`; `ui/screens/Chat.kt:1732`; `Home.kt:623` | confirmado | S/M |

## Achados detalhados

### A1 — Listas: CRUD do agente atrás da tela e da documentação

- **id**: A1
- **eixo**: interface (contrato de ferramentas do agente)
- **local**: `app/src/main/java/com/past9/phoneaos/tools/ListTools.kt:33-100`; `agent/AppKnowledge.kt:29-30`; `docs/features.md:80`
- **evidência**:
  - Só existem três classes de tool: `ListAddTool` (`ListTools.kt:33-55`), `ListCheckTool` (`:57-81`) e `ListItemsTool` (`:83-100`).
  - `list_add` não deduplica: para cada texto insere `ListItemRow` com `nextPosition` (`:49-51`); `"Added N to <title>"` (`:53`).
  - `list_check` procura por nome exato da lista e retorna `"Not changed: no list called $name."` sem listar listas (`:68-69`); para 0 matches por trecho retorna `"Not changed: $wanted matches 0: ."` (`:72-75`); não devolve id do item (`:79`).
  - `list_items` só devolve `text` e `checked` por item, sem `id` (`:94-95`), e o único jeito de descobrir os títulos das listas é errar o nome e receber `{error, lists:[...]}` (`:92`).
  - `AppKnowledge.capabilities` expõe ao modelo apenas `list_add, list_check, list_items` (`AppKnowledge.kt:29-30`).
  - A tela tem `onDeleteList` (`ui/screens/Lists.kt:61`, botão lixeira `:113`), `onDeleteItem` (`:65`, menu `:186-217`) e `onMove` (`:64`, cima/baixo `:204-213`), com Undo (`DestructiveContractTest.kt:26-30,68-106`); o DAO já tem `updateItem`, `deleteItem`, `moveItem`, `updateList`, `deleteListWithItems` (`data/Db.kt:627-678`).
  - `docs/features.md:80`: “The agent reaches the same rows with `list_add`, `list_check` and `list_items`” — afirmação falsa para reorder/delete/excluir lista.
  - `ListToolsTest.kt` só testa add/check/items; não há teste de delete/update/list_lists porque as tools não existem.
- **quebra**: o usuário pede no chat “apaga leite da lista de mercado”, “muda arroz para arroz integral”, “remove a lista de viagem”, “junta tudo na lista X”, e o agente não consegue executar; em conversa nova nem sequer descobre os nomes das listas sem errar um chute, e não recebe ids estáveis para editar/remover. `list_add` repetido duplica itens; `list_check` ambíguo/zero match dá resposta pobre. Quem usa a tela também não consegue editar o texto do item nem renomear a lista.
- **severidade**: alto (P0 de UX; função cotidiana quebrada sempre)
- **confiança**: confirmado
- **como confirmar**: já confirmado por leitura completa de `ListTools.kt` e teste existente só cobrindo 3 tools. Teste manual: pedir no chat para apagar/editar item de lista e observar ausência de tool/recusa. Teste automatizado novo (após correção) deve cobrir delete/update/move por id, rename/delete list, `list_lists`, descoberta de id e mensagens de erro.
- **correção**: expor no mínimo `list_lists` (títulos + ids), `list_items` com `id` por item, `list_item_add`/`list_add` idempotente ou com aviso de duplicata, `list_item_update`, `list_item_delete`, `list_item_move`, `list_rename`, `list_delete`; padronizar respostas (JSON de erro com listas/candidatos e ids, sem `"matches 0: ."`). Atualizar `AppKnowledge.capabilities`, prompts e `docs/features.md` no mesmo commit e passar `PromptCoverageTest`/`AppKnowledgeTest`. Para ações destrutivas, seguir o contrato de confirmação/undo da UI (`DestructiveContractTest`): aprovação para exclusão irreversível e, se possível, soft-delete/undo. Corrigir também a tela (editar texto do item e renomear lista) usando `updateItem`/`updateList` existentes, ou documentar explicitamente que é intencional — hoje o usuário espera “editar” e não há em lugar nenhum.
- **custo**: M (2–3 arquivos de tools + conhecimento/prompts + testes; UI de edição é S adicional)

### A1b — Tela de Listas não oferece edição de texto nem renome

- **id**: A1b
- **eixo**: interface
- **local**: `ui/screens/Lists.kt:57-66, 176-218`; `data/Db.kt:627-678`
- **evidência**: `ListsActions` só tem onCreate/onDeleteList/onAddItem/onToggle/onMove/onDeleteItem (`:57-66`); o menu do item só mostra `lists_move_up`, `lists_move_down`, `routines_delete` (`:204-217`); `ListItemRow` é exibido como `Text` sem edição (`:179-185`). O DAO tem `updateItem`/`updateList` (`Db.kt:627-678`).
- **quebra**: o usuário que quer corrigir “leite integral” → “leite desnatado” precisa apagar e recriar; renomear lista também exige apagar/recriar. O agente, se ganhar `list_item_update`, fica mais capaz que a tela — paridade sobe só num lado.
- **severidade**: médio
- **confiança**: confirmado
- **como confirmar**: abrir detalhe de lista e procurar ação de editar/renomear; só há checkbox, mover e excluir.
- **correção**: decidir explicitamente se edição/renome é escopo; se sim, adicionar ações na tela com o mesmo DAO e reutilizar contrato de undo/confirmação. Se não, registrar em `docs/features.md` que a tela é intencionalmente sem edição de texto (mas o agente deve poder, já que o usuário pediu).
- **custo**: S

### A2 — Pessoas: agente só cria/lê, tela já edita/exclui/remove tudo

- **id**: A2
- **eixo**: interface
- **local**: `tools/PersonTools.kt:38-140`; `ui/screens/Person.kt:47-62,151,158,182,184-185`; `people/People.kt:252-339`; `agent/AppKnowledge.kt:43-44`
- **evidência**:
  - Tools existentes: `person_add` (`PersonTools.kt:38-53`), `person_log` (`:55-68`), `person_list` (`:70-81`), `person_get` (`:83-104`), `person_date_add` (`:106-125`), `gift_add` (`:127-140`). Nenhuma tool de update/delete/favorite/remove date/remove gift/remove log.
  - `person_get` devolve datas, presentes e timeline só como texto (`:93-101`), sem ids/key; portanto não há identificador para futura remoção/edição.
  - UI: `PersonActions` tem `onRemoveDate`, `onRemoveGift`, `onDelete`, `onFavorite`, `onSaveContact` (`Person.kt:51-57`); remove data (`:151`), remove presente (`:158`), salva contato (`:182`), confirma remoção (`:184-185`), favorita (`People.kt:271`).
  - Repositório já implementa `saveContact`, `setFavorite`, `removeDate`, `removeGift`, `restoreDate/restoreGift` (undo), `rename`, `updateNote`, `delete`, `deleteLog` (`people/People.kt:252-339`); DAO tem `deletePerson`, `deleteLog`, `updatePerson` (`data/People.kt:50-62`).
- **quebra**: no chat, “apaga o aniversário da Maria”, “remove a ideia de presente”, “muda a nota do João”, “apaga o log de ontem”, “marca a Ana como favorita” ou “apaga a Maria” são pedidos plausíveis que falham; o agente ainda pode induzir erro porque não recebe ids para uma remoção segura.
- **severidade**: alto
- **confiança**: confirmado
- **como confirmar**: ler specs em `PersonTools.kt` e comparar com `PersonActions`; teste manual pedindo remoção de data/presente no chat. Após correção, testes devem cobrir update/delete/remove/favorite com ids e confirmação.
- **correção**: adicionar `person_update` (nome/nota/contato), `person_delete`, `person_favorite`, `person_date_update`, `person_date_remove`, `gift_update`, `gift_remove`/`gift_mark_given`, `person_log_delete`; fazer `person_list`/`person_get` devolverem ids/chaves estáveis (datas, presentes, logs). Reutilizar `PeopleRepository` e o Undo onde possível; atualizar `AppKnowledge`, prompts e `docs/features.md`; testes de tools + `PromptCoverageTest`.
- **custo**: M

### A3 — Lugares/geofences: agente não edita lugar nem controla trigger além de remover

- **id**: A3
- **eixo**: interface
- **local**: `places/PlaceTools.kt:20-114`; `ui/screens/Places.kt:67-75,199-200,406-408,417-434`; `agent/AppKnowledge.kt:39-40`
- **evidência**:
  - Tools: `place_add` (`PlaceTools.kt:20-42`, usa posição atual), `place_list` (`:44-54`), `geofence_add` (`:56-87`), `geofence_list` (`:89-102`), `geofence_remove` (`:104-114`). Não há `place_update`/`place_remove`, nem `geofence_update`/toggle.
  - UI: `PlaceActions` tem `onEdit`, `onDelete`, `onDeleteTrigger`, `onToggleTrigger` (`Places.kt:67-75`); card do lugar tem lápis e lixeira (`:199-200`); trigger tem `Switch(checked = t.enabled, onCheckedChange = ...)` (`:406`), excluir (`:408`) e editor add/edit com enabled/cooldown (`:417-434`).
- **quebra**: “muda o raio de casa para 250 m”, “apaga o lugar Academia”, “desliga o aviso de sair do trabalho”, “muda o texto do trigger para ‘levar guarda-chuva’” falham no chat. O usuário precisa abrir Places e fazer manualmente; o agente só remove trigger, não pausa nem edita.
- **severidade**: alto
- **confiança**: confirmado
- **como confirmar**: comparar `PlaceTools.kt` com `PlaceActions`; teste manual no chat pedindo editar lugar/desligar trigger. Após correção, testes com place id/trigger id e validação de limites (50 places/100 triggers, raio 100–500, cooldown 1–1440).
- **correção**: adicionar `place_update` (nome/raio/kind; coordenadas se houver fluxo seguro), `place_remove`, `geofence_update` (event/action/text/cooldown/enabled), `geofence_toggle` ou enabled no update. Manter `Geofences.syncNow(context)` após mudanças, validação de `GeofencePlan` e mensagens JSON consistentes. Atualizar `AppKnowledge`/prompts/testes.
- **custo**: M

### A4 — Inbox: ações centrais da tela ausentes no chat

- **id**: A4
- **eixo**: interface
- **local**: `tools/InboxTools.kt:16-50`; `inbox/InboxActions.kt:18-71,80-116`; `ui/screens/Inbox.kt:164-199,266-271`; `docs/features.md:52`
- **evidência**:
  - Tools só `inbox_list` (`:16-40`), `inbox_triage` (`:42-50`), `inbox_mute` (`:53-68`). `inbox_list` devolve ids (`:28`), então a descoberta existe, mas não há ação por item.
  - UI tem botão primário “criar tarefa” (`Inbox.kt:267-271`), sheet com snooze/archive/mute (`:169-171`), `onToTask`, `onSnooze`, `onArchive`, `onRestore`, `onUnsnooze` (`InboxActions.kt:18-116`); `docs/features.md:52` documenta criar tarefa, snooze, archive e mute.
- **quebra**: “arquiva essa notificação”, “me lembra disso em 1 hora”, “transforma isso em tarefa”, “desfaz o snooze” não funcionam via agente; ele até lista e triagem, mas não fecha o ciclo do inbox.
- **severidade**: alto
- **confiança**: confirmado
- **como confirmar**: ler `InboxTools.kt`; teste manual pedindo por id “cria tarefa disso” e “arquiva”. Após correção, testes cobrindo item id, estados e vínculo de task.
- **correção**: adicionar `inbox_to_task`, `inbox_snooze` (minutos/timestamp), `inbox_archive`/dismiss, `inbox_restore`/unsnooze, seguindo `InboxActions` e as regras de alarme/lembrete (`unsnooze/rearm`). Atualizar `AppKnowledge` (hoje só cita auto-task/retention/allowed como UI-only) e `docs/features.md`.
- **custo**: M

### A5 — Tarefas concluídas: agente não lista histórico para reabrir/editar

- **id**: A5
- **eixo**: interface
- **local**: `tools/TaskTools.kt:309-322`; `ui/screens/Tasks.kt:165-171,185-224,329`; `docs/features.md:76`
- **evidência**:
  - `TaskListTool` spec “List open goals and tasks.” e usa `dao.openGoals()`/`dao.openTasks()` (`TaskTools.kt:309-322`), retornando só abertas com `#id [status] título`.
  - UI tem filtro Done e seção Done/histórico (`Tasks.kt:165-171,185-224`), ação de reabrir `tasks_reopen` (`:329`); `docs/features.md:76` diz que o histórico permanece inteiro.
  - `task_update` aceita status done→todo se o modelo souber o id.
- **quebra**: “reabre a tarefa de comprar leite que eu marquei feita”, “apaga a tarefa concluída X” ou “muda a data da tarefa concluída” falham em conversa nova: o id não está no contexto e `task_list` omite concluídas. Em uma mesma conversa antiga pode funcionar se o id ainda estiver no histórico, o que não é confiável.
- **severidade**: médio
- **confiança**: confirmado
- **como confirmar**: pedir `task_list` com tarefas done; nenhuma aparece. Teste manual no chat após concluir uma tarefa: pedir para reabrir; falha. Após correção, teste de `task_list` com `status=done`/`include_done` e reabertura por id.
- **correção**: adicionar parâmetro `status`/`done` (ou `task_history`/busca) e `limit` em `task_list`, mantendo default aberto para não inflar o prompt; devolver id e status. Considerar busca por texto. Atualizar `AppKnowledge` (hoje descreve task_list como abertas) e prompts.
- **custo**: S

### A6 — Library: share link criado pelo agente não pode ser revogado pelo agente

- **id**: A6
- **eixo**: segurança (revogação de acesso/privacidade) com reflexo de UX
- **local**: `tools/LibraryTools.kt:94-107`; `ui/screens/LibraryScreen.kt:234-251,312-316,624`; `server-personal/src/routes/library.ts:179-196`; `tools/ServerRev2Tools.kt:16-18,53-59`
- **evidência**:
  - `library_share` (spec: link “can be revoked”) (`LibraryTools.kt:94-97`); `library_delete` apaga item e shares com aprovação (`:100-107`). Não há `library_share_list`/`library_share_revoke`.
  - A tela lista shares e tem botão Revogar por share com confirmação (`LibraryScreen.kt:234-251,312-316,624`).
  - Servidor tem `GET /v1/library/shares` (`library.ts:179-182`) e `DELETE /v1/library/shares/:tokenHash` (`:185-196`).
- **quebra**: com servidor configurado, o usuário cria um link de compartilhamento no chat e depois pede “revoga o link que você criou”; o agente não sabe listar tokens/id nem revogar, e só resta apagar o item inteiro (perdendo conteúdo) ou mandar abrir a tela. O spec da própria tool promete algo que ela não entrega.
- **severidade**: médio
- **confiança**: confirmado (impacto condicionado a `ServerLink` configurado)
- **como confirmar**: ler specs/registro; teste manual com servidor: `library_share` e pedir revogação no chat. Após correção, teste com rota fake cobrindo list/revoke por token/id e autorização.
- **correção**: adicionar `library_share_list` e `library_share_revoke` chamando as rotas existentes; confirmar antes de revogar (ou aprovação) e nunca expor token completo em log/card. Atualizar `AppKnowledge`/prompts/testes.
- **custo**: S

### A7 — Meetings: sem listagem nem exclusão de transcrição no agente (flag `meetings`)

- **id**: A7
- **eixo**: interface
- **local**: `tools/AdvancedServerTools.kt:104-140`; `tools/ServerRev2Tools.kt:38-40`; `server-personal/src/routes/meetings.ts:29,174`; `ui/screens/MeetingScreen.kt:129-157,167-189,604`; `docs/features.md:208`
- **evidência**:
  - Tools registradas com a flag `meetings`: `meeting_brief_prepare` (`:104-106`), `meeting_notes_upload` (`:110-127`), `meeting_get` (`:132-134`), `meeting_followup_draft` (`:138-140`). Sem `meeting_list`/`meeting_delete_transcript`.
  - Servidor tem `GET /v1/meetings` (`meetings.ts:29`) e `DELETE /v1/meetings/:id/transcript` (`:174`); a UI lista reuniões (`MeetingScreen.kt:129-157`) e apaga transcrição com confirmação (`:167-189,604`); `docs/features.md:208`.
- **quebra**: com servidor + flag, “lista minhas reuniões de hoje”, “apaga a transcrição da reunião X” (e derivados de mídia) não funcionam no chat; o agente só opera se já tiver um `meeting_id` vindo de outro contexto.
- **severidade**: médio (feature-flag; impacto só com `meetings` ligada)
- **confiança**: confirmado no código; impacto condicionado a flag ligada
- **como confirmar**: ler registro em `ServerRev2Tools`; teste manual com flag e servidor fake. Após correção, testes de list + delete transcript e limpeza de derivados.
- **correção**: adicionar `meeting_list` e `meeting_delete_transcript` (com aviso de irreversibilidade), usando as rotas existentes; atualizar spec de `meeting_notes_upload` que já cita purga. Atualizar `AppKnowledge`/prompts/testes.
- **custo**: S

### A8 — Mail: rascunho criado pelo agente fica órfão (sem listar/editar/cancelar)

- **id**: A8
- **eixo**: interface
- **local**: `tools/MailTools.kt:82-137`; `server-personal/src/routes/mail.ts:41,48-50,64-73`; `ui/screens/MailScreens.kt:87-91`
- **evidência**:
  - `mail_reply_draft` só cria draft (`MailTools.kt:82-92`); `mail_send` exige `draft_id` (`:100-137`). Não há list/update/cancel/delete de draft. `MailScreens.kt` só tem identity/threads/refresh (`:87-91`), sem UI de drafts.
  - Servidor já tem `DELETE /v1/mail/threads/:id` (`mail.ts:41`), `GET /v1/mail/drafts` (`:48-50`), `POST /drafts/:id/cancel` (`:70-73`) e `DELETE /drafts/:id` (`:64-67`).
- **quebra**: no chat, o agente prepara resposta, o usuário muda de ideia e pede “cancela esse rascunho” ou “muda o tom do rascunho”; não há como. O draft fica órfão no servidor e invisível na UI; o único destino é enviar ou criar outro.
- **severidade**: médio
- **confiança**: confirmado
- **como confirmar**: chamar `mail_reply_draft` e depois pedir cancelamento; nenhuma tool corresponde. Após correção, testes de list/update/cancel/delete drafts e de thread delete com aprovação.
- **correção**: adicionar `mail_draft_list`, `mail_draft_update` (ou regenerar), `mail_draft_cancel`/`mail_draft_delete`; se thread delete for desejado, `mail_thread_delete`. Expor drafts na `MailScreen` se a UX de e-mail for completa. Atualizar `AppKnowledge`/prompts/testes.
- **custo**: S/M

### A9 — Inbox mute sem desmutar pelo agente

- **id**: A9
- **eixo**: interface
- **local**: `tools/InboxTools.kt:53-68`; `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt` (~871); `docs/features.md:52,117`
- **evidência**: `InboxMuteTool` só faz `inboxMuted() + pkg` e grava (`InboxTools.kt:65-66`); não há remoção de pacote nem tool `inbox_unmute`. A UI de Settings tem `setInboxMuted` (~`Settings.kt:871`); `docs/features.md:117` lista settings UI-only, mas `inbox_mute` é tool e o usuário pode esquecer como reverter.
- **quebra**: “desmutou o WhatsApp?” / “volta a me avisar das notificações do Banco” não funciona no chat; o agente silencia para sempre até a tela Settings ser usada manualmente.
- **severidade**: médio
- **confiança**: confirmado
- **como confirmar**: ler `InboxMuteTool`; pedir desmute no chat. Após correção, teste de mute/unmute por label e package, idempotente.
- **correção**: adicionar `inbox_unmute` (por app label/package) e retornar lista de apps permitidos/muted consistente; atualizar `AppKnowledge` e prompts (o texto atual só cita inbox_mute).
- **custo**: S

### A10 — Documentação e AppKnowledge afirmam paridade inexistente

- **id**: A10
- **eixo**: arquitetura (contrato/documentação divergentes do código)
- **local**: `docs/features.md:80,208,212`; `agent/AppKnowledge.kt:29-30,37-40,43-44`; `agent/AgentRuntime.kt:764`
- **evidência**:
  - `docs/features.md:80`: “The agent reaches the same rows with `list_add`, `list_check` and `list_items`” — falso para reorder/delete/delete list.
  - `AppKnowledge.kt` lists capabilities com apenas 3 tools para lists (`:29-30`), 3 para inbox (`:37-38`), 5 para places (`:39-40`), 6 para people (`:43-44`), mas `screens` descreve as telas completas; em `settings` (`:51-53`) há a disciplina explícita “UI-only” que falta aqui. O agente pode não saber que a tela resolve e muito menos qual caminho indicar, ou pode insistir que a ação está feita se o modelo alucinar.
  - `AgentRuntime.kt:764` manda pedir `request_approval` antes de algo que “deletes something”; porém a cobertura de tools destrutivas é irregular (não há tools de delete nos domínios citados, e as existentes dependem do prompt).
- **quebra**: mantenedores e testes assumem paridade que não existe (a frase em `features.md` engana revisão), e o agente não recebe instrução verdadeira de fallback (“isso é UI-only”) para os domínios com lacuna. A mudança futura fica mais cara porque `AppKnowledge`, prompts, docs e telas podem divergir em silêncio.
- **severidade**: baixo (documentação), com efeito colateral médio na orientação
- **confiança**: confirmado
- **como confirmar**: comparar a frase de `features.md:80` com `ListTools.kt`; revisar capabilities de `AppKnowledge.kt`. Após correção, adicionar teste que compare ações-chave das telas/DAOs com tools registradas (ou allowlist explícita de UI-only).
- **correção**: corrigir `docs/features.md:80` removendo “same rows” e listando exatamente o que o agente não faz; em `AppKnowledge` explicitar, por domínio, o que é UI-only (`lists` delete/move/rename, `people` update/delete/remove, `places` update/delete/toggle, `inbox` item actions, `library` share revoke etc.) para o agente instruir o usuário sem fingir. Atualizar prompts e testes junto, como manda a regra do repositório (`CORE.md`).
- **custo**: S

### A11 — Flags P2: Workflow e CRM com CRUD incompleto

- **id**: A11
- **eixo**: interface
- **local**: `tools/WorkflowTools.kt:36-124`; `tools/CrmTools.kt:104-256`; `agent/AppKnowledge.kt:84`
- **evidência**:
  - WorkflowTools: `workflow_create` (`:36`), `workflow_list` (`:65`), `workflow_run` (`:84`), `workflow_cancel` (`:105`); não há update/delete.
  - CrmTools: `crm_contact_upsert` (`:104`), `crm_deal_create` (`:138`), `crm_deal_update` (`:174`), `crm_deal_list` (`:233`), `crm_pipeline_summary` (`:256`); não há delete de deal/contato (pode marcar stage/perdido, mas contato não).
  - Ambos são feature-flagged off por padrão (`AppKnowledge`/docs; flags no runtime).
- **quebra**: com as flags ligadas, “apaga o workflow X”/“muda o workflow X” e “remove o contato/deal Y” não funcionam no chat; como estão desligadas por padrão, o impacto atual é baixo.
- **severidade**: baixo (feature-flag)
- **confiança**: confirmado (código); impacto depende de flag ligada
- **como confirmar**: ativar flags em ambiente de teste e pedir update/delete no chat; testes de tools com db em memória.
- **correção**: adicionar `workflow_update`/`workflow_delete` (com cancelamento de runs ativos) e `crm_deal_delete`/`crm_contact_delete`/`crm_contact_get` conforme o servidor expuser; atualizar `AppKnowledge` e testes.
- **custo**: S/M

### B1 — Compactação de contexto sem apagar o histórico visual; retenção de 90 dias permitida

- **id**: B1
- **eixo**: interface (histórico do chat e contexto do agente)
- **local**: `agent/AgentRuntime.kt:2462-2465` (`compact`), `:830` (`story` no system prompt), `:1634-1640` (`loadHistory`); `triggers/Overnight.kt:125-126`; `data/ChatRetention.kt:14,23-39`; `triggers/Reminders.kt:298-299`; `system/Alarms.kt:167`; `MainActivity.kt:287-289,1320`; `data/Db.kt:413-426`
- **evidência**:
  - **Premissa corrigida**: `AgentRuntime.compact()` limpa `turns` da thread `main` e `claude_session`, mas **não apaga `chat_items`**; o comentário no método diz “The chat the user sees stays.” A janela visual segue em `chatWindow(400)` (`MainActivity.kt:287-289`) com “Show older” (`:1320`), e a retenção de 90 dias (`ChatRetention.DEFAULT_DAYS = 90`, `prune` de turns e items, `pruneIfDue` em `Reminders.kt:299` e `Alarms.kt:167`) é o único caminho automático de apagamento.
  - O que falta: a compactação não deixa **nenhum marcador visível** no chat; o contexto do modelo é zerado (`turns` + `claude_session`) e o `story` salvo pelo overnight passa a ser a única memória no system prompt (“WHERE THINGS STAND (your own notes, written overnight; earlier chat is folded into these)”, `AgentRuntime.kt:830`). `loadHistory` lê `recentTurns(thread, 60)`, não `chat_items`.
  - O overnight chama `compact()` quando `full` e a última mensagem do usuário tem mais de 2h (`Overnight.kt:125-126`). “Limpar conversa” explícito é outro caminho (`clearLocalChat`, `AgentRuntime.kt:2543-2547`, que limpa `chat_items` + turns + sessão).
  - A tela da manhã (`hour >= 4` em `Overnight.kt:28,47-51`) pode esconder o chat na primeira abertura do dia, o que agrava a sensação de conversa limpa (ver B2/B3).
- **quebra**: o usuário não é avisado de que o agente compactou o contexto; o chat continua rolável, mas conversas antigas deixam de estar nos turnos do modelo e o agente pode parecer ter esquecido o que foi dito — sem distinção visual entre compactação, retenção de 90 dias e “limpar conversa”. A premissa literal de “apagar o visual” **não se confirmou**.
- **severidade**: médio (P0 de produto no TODO; premissa de perda visual refutada; o risco real é contexto silenciosamente resetado sem marcador)
- **confiança**: confirmado por leitura de código com premissa corrigida; teste-alvo `ChatRetentionTest` passou
- **como confirmar**: `ChatRetentionTest` cobre retenção; após correção, rodar `compact()`/overnight e abrir o chat para validar que `chat_items`, `readMark` e rota permanecem, que o marcador aparece uma única vez no lugar cronológico e que o visual antigo continua acessível com “Show older”; complementar com print em cold/warm start.
- **correção**: manter `chat_items` sempre visível até a retenção de 90 dias ou ação explícita do usuário; ao compactar, inserir **um marcador visível no chat** (`ChatItem(kind="notice")` com meta de compactação/resumo e texto localizado, ex.: “Conversa compactada: o agente guardou um resumo do contexto; as mensagens anteriores continuam aqui”), sem duplicar a cada noite e sem apagar mensagens, `readMark` ou rota; manter o resumo/`story` alimentando o contexto do modelo e o visual rolável (400 linhas + “Show older”); documentar a diferença entre compactação e retenção/limpeza. Cobrir: compactar insere marcador e preserva `chat_items`; overnight não limpa visual; posição cronológica; tradução nas ~55 locales; atualizar `AppKnowledge.kt`/`docs/features.md` e testes.
- **custo**: M

### B2 — Notificação de hábito incoerente com o tipo, abrindo o destino errado e sem o agente no chat

- **id**: B2
- **eixo**: interface (notificações, hábitos e chat)
- **local**: `triggers/HabitReminders.kt:282-287,324-328`; `triggers/Overnight.kt:28,47-51`; `MainActivity.kt:514-518,1428-1430`; `ui/OpenRoute.kt:10-25`; `ui/Routes.kt` (`HabitsPattern`/`habitsWith`); `ui/AppUi.kt:161`
- **evidência**:
  - `HabitReminders.post` adiciona **sempre** as 4 ações (`+1`, `rt_done`, `habits_silence_today`, `inbox_snooze`) em `:324-328`, inclusive para hábito check (`dailyTarget == 1`, sem unidade). **Correção da premissa do TODO**: `setProgress` só é chamado `if (target > 1)` (`:328`), então não há barra de progresso em hábito check; o `+1` inexistente é que continua errado.
  - O conteúdo textual já usa `habit_due` (“It's time.”) quando `target <= 1`, `habits_progress` quando há contagem e unidade quando existe (`:298-305`). Id da notificação: `350_000 + habit.id`; não define `setVisibility(VISIBILITY_PRIVATE)`.
  - O `PendingIntent` de toque abre `MainActivity` sem extras (`:282-287`). `Overnight.onAppOpen` considera manhã qualquer `hour >= 4` (`Overnight.kt:28,47-51`), e `MainActivity` mostra a tela da manhã no chat (`:514-518,1428-1430`), então às 23h o toque cai em “Bom dia”/Welcome com `chat_pick_up` em vez do hábito.
  - `Routes.kt` já tem `HabitsPattern = "habits?habitId={habitId}"` e `habitsWith(id)`; `AppUi.kt:161` mapeia `habits?` para a rota; mas `KnownOpenRoutes`/`parseOpen` só aceitam `open == "habits"` exato (`OpenRoute.kt:10-25`) e a notificação não passa `open`/`habitId`.
  - Não há criação de `ChatItem` para o lembrete nem para o check-in; `HabitActionReceiver` chama `ack`/`silence`/`snooze`, que só mexem em prefs/alarmes/notificação.
- **quebra**: hábito check oferece `+1` que não corresponde ao modelo; à noite o toque abre a tela da manhã em vez do detalhe/registro do hábito ou do chat, engolindo o check-in; o agente não tem mensagem no chat para o lembrete nem para o registro.
- **severidade**: alto (P1 no TODO; notificação incorreta e toque quebrado em horário plausível)
- **confiança**: parcialmente confirmado (núcleo confirmado; premissa de `setProgress` em check corrigida); testes-alvo `HabitReminderFlowTest` e `HabitDeepLinkTest` passaram
- **como confirmar**: disparar hábito check vs contagem em horário noturno (23h) com app frio e quente; observar ações/progresso e rota do toque; após correção, testes de check vs contagem, toque cold/warm e às 23h.
- **correção**: para check (`dailyTarget == 1`) não mostrar `+1` — ações só **Pronto/Done**, **Silenciar hoje** (e Adiar se fizer sentido); manter `+1`/contador só para alvo > 1/unidade; adicionar destino explícito (`open=habits` + id do hábito, usando `habitsWith(id)`/rota de detalhe) e item de chat correspondente (lembrete de hábito com progresso/ações e registro do check-in ali; toque abre a mensagem no chat); limitar a tela da manhã a uma janela da manhã (ex.: 04:00–12:00) e dar prioridade ao deep link da notificação (não deixar a tela da manhã engolir o toque); testes de check vs contagem, toque com app frio/quente e às 23h.
- **custo**: S/M

### B3 — Deep link de notificação → chat na mensagem exata, com toda notificação útil gerando uma mensagem natural no chat

- **id**: B3
- **eixo**: interface (notificações → chat, voz do agente e consistência de estado)
- **local**: `system/Phone.kt:40-78,88-109`; `MainActivity.kt:201-209,269,287-289,1378`; `ui/screens/Chat.kt:391-403,417-418,543-547`; `triggers/Reminders.kt:705-709`; `triggers/FocusAlarms.kt:82-92`; `agent/AgentRuntime.kt:2383-2393,2411-2415,1634-1640`; emissores `HabitReminders`, `Reminders`, `places/Geofences.kt:266-295`, `people/PersonReminders.kt:121-160`, `triggers/Replanner.kt:77-134` (`MorningSummary`), `triggers/Wakes.kt:146-154`, `triggers/Watchers.kt:84,98`, `inbox/InboxTriage.kt:95-97`, `remote/Mentions.kt:237`, `assist/LiveHost.kt:92`; `res/values/strings_more.xml:818`
- **evidência**:
  - `AndroidPhone.notify/notifyQuestion` (`Phone.kt:40-78`) só adiciona `open=chat` + `chat_item` quando `multiOrCustom` (`:52`); pergunta de escolha única abre `approvals`; notificação simples abre `chat` **sem** `chat_item` e oferece ação de resposta. O id de notificação simples é `System.currentTimeMillis() % 100000` (`:63`), então cada `notify_user` empilha um card novo. Não há `setVisibility(VISIBILITY_PRIVATE)`, quiet hours, `setGroup` ou dedupe. `replyPosted` (`:88-109`) usa `NID_REPLY` fixo, abre só `chat` e também não define visibilidade.
  - `MainActivity.handle` lê `chat_item` e seta `ChatFocus.id` (`:209`), mas `Chat.kt:391-403` (`jumpTo`) procura o id apenas na lista `items` atual; a janela é de 400 linhas (`MainActivity.kt:287-289`), então id antigo falha com `chat_message_not_loaded` = “That message is not on this phone.” (`strings_more.xml:818`).
  - Rotinas já inserem `ChatItem(kind="agent")` em `runBackground` (`AgentRuntime.kt:2391-2393`, silencioso em `:2383-2389`), mas `announce` (`:2411-2415`) passa só título/corpo para `Reminders.alertRoutine`/`phone.notify`, perdendo o id; lembrete de rotina abre `open=tasks` (`Reminders.kt:705-709`).
  - **Emissores sem item de chat**: hábitos (`HabitReminders`), lembretes de tarefa (`Reminders.show`), lugares (`Geofences.notify` — PendingIntent sem extras), datas (`PersonReminders.show` — abre `person=id`), `MorningSummary` (`Replanner.kt:120-124` — abre `MainActivity` sem extra), heads-up de calendário/wake (`Wakes.Notifier.tell`, `Wakes.kt:146-154`), watchers (`Watchers.kt:84,98`), triagem de inbox (`InboxTriage.kt:95-97`), menções/replies remotos (`Mentions.kt:237`) e `LiveHost.watchAway` (`assist/LiveHost.kt:92`). Exceção: `FocusAlarms.fire` cria `ChatItem(kind="question")` com o desfecho (`FocusAlarms.kt:82-92`), mas a notificação de fim não leva `chat_item` e abre `open=focus`.
  - Tom: templates secos (`habit_due` = “It's time.”, `svc_reminder_time` = “It's time.”; strings em `res/values/strings_screens.xml`, `strings_app.xml`), e itens `notice` são linha de sistema, não voz do agente.
  - **Problemas adicionais confirmados/ajustados**: (a) `loadHistory` lê `turns` (60), não `chat_items` (`AgentRuntime.kt:1634-1640`), e ações de notificação (`ack`/`finish`/`start`/`later`/`snooze` em `Reminders.kt`) não tocam `chat_items` nem criam turno — agente cego ao que disparou/foi respondido; (b) ações não atualizam card do chat porque na maioria não há card; (c) repetições por tentativa/slot/snooze tendem a duplicar se cada emissão criar item; (d) `notify_user` durante turno interativo pode duplicar mensagem; (e) no modo pareado `dataDb = remote?.db ?: g.db` (`MainActivity.kt:269`), item local não aparece no chat remoto e `chat_item` local não existe no DB remoto; (f) novos itens de lembrete entram na contagem de não lidos/primeiro não lido; (g) retenção de 90 dias/“limpar conversa” pode apagar o item com notificação ainda ativa; (h) notificações já postadas não têm `chat_item` e precisam de fallback no toque; (i) privacidade no lockscreen e ~55 locales para templates/variações.
- **quebra**: tocar em notificação útil não leva à mensagem exata (especialmente antiga além das 400 linhas, rotina/chat remoto, app frio/quente e fila); várias notificações não deixam rastro no chat e o agente fica cego para o que disparou/foi respondido; o tom de sistema seco quebra a persona; há risco de duplicidade/spam, badge bagunçado, card pendente após ação e vazamento no lockscreen.
- **severidade**: alto (P1 no TODO; deep link e presença do agente no chat quebram em fluxos cotidianos)
- **confiança**: confirmado e ampliado por leitura de código; testes-alvo `HabitReminderFlowTest`, `ReminderChannelTest` e `OpenUiButtonsAndPromptTest` passaram (os dois primeiros cobrem hábito/canal; não há teste novo de deep link antigo)
- **como confirmar**: tocar notificações com app frio/quente, fila de notificações, id antigo > 400 linhas, id de conversa limpa; validar UI/semântica; após correção, testes de UI/semântica e prints.
- **correção**: definir contrato único de notificação→destino e mensagem: toda notificação útil deve ter um `ChatItem` correspondente no chat, **criado se ainda não existir** (para hábitos: card/mensagem de lembrete com progresso/ações e registro do check-in ali; lembretes de tarefa: mensagem com título/notas e ações; lugares/datas/calendário: mensagem-resumo do evento; rotina: usar o id do item `kind=agent/notice` já criado em `runBackground`; `notify_user`: registrar a mensagem enviada; foco: linkar o `ChatItem` de desfecho já criado), com meta indicando a origem; em lembretes repetidos/reposts/atualizações de estado, reaproveitar o mesmo `ChatItem` (atualizar texto/ações) em vez de duplicar; o `PendingIntent` deve abrir `open=chat` + `chat_item=<id>` (ou rota específica com a mensagem de referência no chat); ações da notificação (Pronto/Silenciar/Adiar/Done) refletem no item do chat. Notificações puras de status/serviço que não mereçam mensagem devem ser eliminadas/silenciadas (B4), não linkadas. Mensagem na voz do agente (`agentName`, mesma persona/avatar, primeira pessoa, curta e contextual ao hábito/tarefa/lugar/data/horário/progresso — ex.: “Já passou das 21h — bora ler um pouco antes de dormir? Quando terminar, é só marcar aqui”), variar sem repetir texto igual todos os dias, aparecer como card/mensagem rica do agente (não `notice` cinza) com ações inline (Pronto/Silenciar/Adiar), no idioma do usuário; usar templates locais personalizados/variados + avaliação de geração pelo agente em background com cache (sem custo/latência por lembrete), mantendo o corpo da notificação discreto no lockscreen quando o conteúdo for sensível. No chat, ao receber foco, expandir a janela/carregar em volta do id se estiver fora das 400 linhas (`itemsBetween`/página), rolar, destacar e tratar item apagado (fallback “mensagem não está mais aqui” sem travar); dar prioridade ao deep link sobre a tela da manhã e sobre a rolagem inicial; espelhar eventos/ações do dia em algo que o agente veja (turno/estado resumido) e cobrir (a)–(i). Atualizar `agent/AppKnowledge.kt`/`docs/features.md` se o contrato de notificações mudar.
- **custo**: L

### B4 — Limpeza/refatoração das notificações inúteis, duplicadas e sem destino

- **id**: B4
- **eixo**: interface (poluição e consistência de notificações)
- **local**: emissores `system/Phone.kt`, `triggers/Routines.kt`, `triggers/Watchers.kt`, `triggers/Reminders.kt`, `triggers/HabitReminders.kt`, `triggers/FocusAlarms.kt`, `places/Geofences.kt`, `inbox/InboxTriage.kt`, `inbox/InboxActions.kt`, `triggers/Replanner.kt` (`Replanner` e `MorningSummary`), `people/PersonReminders.kt`, `triggers/Wakes.kt`, `remote/Mentions.kt`, `assist/LiveHost.kt`, `tools/CoreTools.kt` (`notify_user`); `agent/SilentMarker.kt`; `triggers/Routines.kt:417-482`; `agent/AgentRuntime.kt:2412-2415`; `triggers/Reminders.kt:258-261,387-390,404-459,781-799`; `triggers/Replanner.kt:47-49,77-134`; `system/Phone.kt:63`; `triggers/Proactive.kt:22-107,406-407`; `triggers/Wakes.kt:41-43,143,146-154`
- **evidência**:
  - **Premissa corrigida (a)**: `SilentMarker.kt` aceita só `[[no-update]]`/`[SILENT]`; rotinas usam `SilentMarker::isSilent` (`Routines.kt:417,432-436,457-460`) e o ramo silencioso de `runBackground` (`AgentRuntime.kt:2383-2389`). Um retorno `QUIET` numa rotina **não é silencioso** e seria postado/escalado (“QUIET” não aparece em `Routines.kt`). `QUIET` é marcador de **wake** (`Proactive.QUIET`/`isQuiet` `:406-407`; `Wakes.kt:143` usa `WakePlan::isQuiet`), e o heads-up de calendário/wake notifica direto via `Wakes.Notifier.tell` (`:146-154`). A afirmação literal do TODO (“rotina de check com lembrete notifica e escala QUIET”) não se confirma como descrita; o problema real é a divergência de marcadores (`QUIET` só em wakes; rotina só aceita `[[no-update]]`/`[SILENT]`) e o caminho de falha de rotina notificar quando `Wakes.quietNotice` (`Routines.kt:461-465`).
  - (b) `Reminders.notice` (`:781-799`, canal `reminders_status` LOW, sem som/vibração, sem `contentIntent` nem visibilidade, id `300_000+id`) é postado como segundo card enquanto o card do lembrete (`200_000+id`) não é cancelado explicitamente: em `fire` quando `next == null && !checkin` (`:387-390`), em `fireRoutine` sempre que expira (`:404-459`) e em `syncAll` para missed/stale (`:258-261`) — inclusive em fim natural de 1 tentativa. Texto `svc_reminder_gave_up` = “Reminder stopped after %1$d tries” (`strings_app.xml`), com “1 tries” em inglês; deveria ser pluralizado.
  - (c) `notify_user` cai em `ctx.notify` → `phone.notify` (`AgentRuntime.kt` ponte do ToolContext) e `AndroidPhone.notify`/`notifyQuestion` não checam quiet hours, não agrupam (`setGroup`/resumo) e não fazem dedupe; cada notify sem `questionItemId` gera id novo `(System.currentTimeMillis() % 100000)` (`Phone.kt:63`), empilhando cards. `replyPosted` (`:88-109`) usa id fixo, mas sem quiet/visibilidade.
  - (d) Notificações de serviço/estado: `WorkService` usa id 42, canal `work` IMPORTANCE_MIN, notificação ongoing reutilizada; `Phone.init` cria `messages` HIGH e `work` MIN. Ainda assim há avisos opcionais/heads-up diretos e cards duplicados que precisam de catálogo para decidir o essencial (sem som/vibração/consolidação).
  - (e) Lembrete de rotina abre `open=tasks` (`Reminders.kt:705-709`), não a rotina/trigger nem o chat.
  - (f) Emissores sem destino útil ou sem link ao chat: `MorningSummary` (`Replanner.kt:120-124`) abre `MainActivity` sem extra; `FocusAlarms` termina com `open=focus` e sem `chat_item`; `Places.notify`, `PersonReminders.show`, `InboxActions.unsnooze`, `Mentions`, `LiveHost.watchAway` e `Wakes.Notifier.tell` dependem de rotas/`phone.notify` genéricos. **Correção da premissa**: `Replanner.check` **não** notifica — apenas mostra `AppNotice` in-app (`Replanner.kt:47-49`); o `notify` da linha 133 é de `MorningSummary` (`:77-134`), WorkManager diário ativo só com `settings.morningSummary()` (`Settings.kt:255-262`, default false), canal `morning`, id `410_000`, lê o plano do dia e usa os 3 primeiros blocos.
  - Quiet hours: `QuietHours` default 23:00–07:00 e `QuietMode.URGENT` (`Proactive.kt:22-107`); `Wakes.quietNotice` só testa `!hours.isQuiet(now)` (`Wakes.kt:41-43`). `InboxTriage` (`:95-97`) e `Watchers` (`:84,98`) checam `quietNotice`; `HabitReminders.fire` (`:122`) e `Reminders` checam quiet state; `notify_user`/`Phone.notify`/`replyPosted`, `Places`, `PersonReminders`, `InboxActions`, `Mentions`, `LiveHost`, `FocusAlarms` (fim) e `Wakes.Notifier.tell` não passam pela política.
- **quebra**: marcadores de silêncio divergentes entre wake e rotina; cards duplicados/fantasmas de lembrete; `notify_user` sem quiet hours/dedupe empilhando cards; notificações sem destino útil; rotina que abre tela errada; notificações de manhã/foco/lembretes perdendo o vínculo com o chat.
- **severidade**: médio (P1 no TODO; degradação recorrente da experiência)
- **confiança**: confirmado com correções (item (a) e a atribuição Replanner/MorningSummary ajustadas por leitura de código); testes-alvo `ReminderChannelTest` e `QuietNoticeTest` passaram
- **como confirmar**: montar catálogo por notificação (gatilho, necessidade, canal/importância, quiet hours, destino, agrupamento) e validar com prints antes/depois; testar marcador `QUIET` em rotina vs wake, fim de 1 tentativa, `notify_user`, serviço/estado, `open=tasks`, `MorningSummary` e `FocusAlarms`.
- **correção**: executar a auditoria dos emissores e o catálogo; resolver (a)–(f): aceitar `QUIET` em rotinas ou unificar marcadores e nunca escalar/notificar resultado silencioso; ajustar card de interrupção (não postar em fim natural de 1 tentativa ou substituir/atualizar o mesmo ID, plural e “encerrado”, limpar ao expirar, limpar card ativo); quiet hours + agrupamento + IDs por origem em `notify_user`/`Phone.notify`; revisar serviço/estado para manter só o essencial sem som/vibração/consolidado; destino certo do lembrete de rotina (rotina/chat, não `tasks`); eliminar ou atualizar silenciosamente no chat notificações sem destino; corrigir `MorningSummary`/`FocusAlarms` e demais emissores. Atualizar `agent/AppKnowledge.kt`/`docs/features.md` e testes; validar com prints antes/depois.
- **custo**: L

### B5 — Sugestões rápidas “Experimente” ao voltar depois de horas/dia

- **id**: B5
- **eixo**: interface (retomada do chat)
- **local**: `ui/screens/Chat.kt:543-547,1081-1138,161-162,489-491`; `MainActivity.kt:1378,1428-1430`; `triggers/Overnight.kt:111`; `res/values/strings_chat.xml:31-32`
- **evidência**: “Experimente” (`chat_try` = “TRY”) só existe em `Welcome` (`Chat.kt:1096-1138`), exibido quando `items.isEmpty() || morning != null` (`:543-547`), ou na `MorningUi`/brief da manhã (`:1081-1093`, `Overnight.kt:111` em `morning_brief`). As ideias vêm de `morning.ideas` ou de 4 strings estáticas (`chat_idea_contracts/_week/_news/_flights`). **Nuance confirmada**: tocar chama `onSuggest`, que preenche o draft e foca o composer, **sem enviar** (`MainActivity.kt:1378` `onSuggest = { text -> mainBox.draft = text }`; `Chat.kt:161-162` doc “fills the box and focuses it, never sends”; `focusTick++` em `:489-491`). Não existe faixa perto do composer, limiar de inatividade/config persistida, cache geral de sugestões nem regra de dismiss ao digitar/navegar/deep link.
- **quebra**: ao voltar depois de horas/dia com histórico, o chat não oferece ponto de partida tocável; o usuário precisa lembrar sozinho do que pedir. O TODO descreve “tocáveis para enviar”, mas o comportamento atual é preencher o composer — a decisão precisa ser explícita.
- **severidade**: médio (P2 no TODO; lacuna de UX, não função quebrada)
- **confiança**: confirmado com nuance por leitura de código; sem teste específico de sugestão ao retomar
- **como confirmar**: abrir o app após >= 8 h ou troca de dia com histórico; verificar ausência da faixa; após correção, validar dismiss e testes de UI/semântica + capturas claro/escuro.
- **correção**: exibir faixa/cards compactos (3–4, mesma linguagem visual do “Experimente”) perto do composer quando `ChatScreen` abrir/retomar após limiar de inatividade (ex.: >= 8 h ou troca de dia; definir e persistir em `SettingsStore` se necessário), com dismiss ao digitar/enviar, ao navegar para outra rota ou deep link de notificação, e sem modais. Fonte: reutilizar as ideias do brief da manhã quando forem de hoje; senão sugestões determinísticas baratas (tarefas atrasadas/de hoje, plano do dia, lista de mercado, hábitos pendentes, criar rotina) ou no máximo uma chamada ao agente por período com cache — nunca uma chamada por abertura. Decidir se o toque envia via `onSend` (como o TODO pedia) ou mantém o prefill atual (`onSuggest`); o TODO fala em enviar via `onSend`/`suggest`, então alinhar UI/testes a uma escolha. Atualizar strings nas ~55 locales, `AppKnowledge.kt`/`docs/features.md`, testes de UI/semântica e capturas claro/escuro.
- **custo**: M

### B6 — Rotinas internas ocultas para polimento de UX

- **id**: B6
- **eixo**: arquitetura (trabalhos de fundo e UX proativa)
- **local**: `MainActivity.kt:1982-2006` (filtro `1989-1990`); `tools/AgentTools.kt:237-290`; `data/Db.kt:154-187,546`; `ui/screens/Routines.kt:73-116`; `App.kt:58`; `triggers/Overnight.kt:63-71`; `inbox/InboxTriage.kt:26,112-118`; `triggers/Replanner.kt:32,77-134`; `Settings.kt:255-262`; `agent/AppKnowledge.kt`; `agent/SettingsGuide.kt`; `assist/ScreenContext.kt`; `docs/features.md`
- **evidência**:
  - **Premissa ajustada**: não há um registro unificado de rotinas internas nem flag `hidden`/kind interno em `TriggerRow` (`data/Db.kt:154-187`: id, name, kind, spec, prompt, enabled, lastRunAt, lastResult, cursor, createdAt, reminder*, urgent, predicate, flowJson, location). Porém **já existem** trabalhos internos fora da tabela `triggers`, como objetos próprios com WorkManager: `InboxTriage` (`inbox/InboxTriage.kt:26` `WORK="inbox_triage"`, periódico 30 min, `ensure` em `MainActivity.kt:1148`), `Replanner` (`triggers/Replanner.kt:32` `WORK="plan_watch"`, só `AppNotice` in-app) e `MorningSummary` (`triggers/Replanner.kt:78` `WORK="morning_summary"`, diário, notifica, toggle `settings.morningSummary()` em `Settings.kt:255-262`).
  - Na UI de Rotinas, `MainActivity.kt:1989-1990` filtra **só** `CardScripts.KIND` e `Wakes.KIND`; `RoutinesScreen` (`ui/screens/Routines.kt:73-116`) renderiza todas as outras linhas (inclui `kind=nightly` do Overnight, `watch` dos Watchers, email/notification) com edição/toggle/run/delete. `Overnight.ensureRoutine` (`triggers/Overnight.kt:63-71`, chamado em `App.kt:58`) cria rotina `kind="nightly"` visível e editável (“Overnight: tidy up and plan your morning”, 02:00); se apagada, não recria.
  - No lado do agente, `ScheduleListTool` (`routine_list`, `tools/AgentTools.kt:237-242`) filtra **só** `kind != "wake"`; `CardScripts.KIND` e `nightly/watch` aparecem, e `ScheduleUpdateTool`/`ScheduleDeleteTool` (`:244-290`) não têm guarda de kind — o agente pode editar/apagar linhas internas não-wake. Não foi encontrada cota de rotinas de usuário (só cota de hábitos).
  - Nenhum toggle “Ajudas de UX”/“Sugestões inteligentes” existe em `SettingsGuide`/UI; o `MorningSummary` é o único switch vizinho. Bases parciais já existem para algumas ideias: `ChatRetention.pruneIfDue`, `Rearm.all`/`Wakes.rearm`/`Routines.catchUp` no boot/start (`App.kt:76,81`; `Phone` BootReceiver), `ChannelMaintenance.tick` (só canais P2.8, `App.kt:64-73`), `Stuck.scan` (reparo manual), `FocusAlarms.current()` expira foco órfão. Não há retomada contextual, prefetch do PC pareado, aquecimento de destino de notificação, indexação de memória/busca, detector de atritos, atalhos adaptativos, autosave de rascunho nem limpeza de temporários/gravações.
  - As dez ideias do TODO seguem como escopo: (1) retomada contextual “onde a gente parou” no reabrir após horas/dia (sem notificação); (2) faxina silenciosa de estado/bandeja (cancelar cards encerrados, remover notificações obsoletas, fechar foco abandonado, rearmar alarmes/WorkManager, corrigir itens presos, limpar temporários/órfãos); (3) compactação incremental em ociosidade com marcador; (4) “Preparar o Hoje” antecipado (Hoje/NeedsYou, horários livres, atrasadas, hábitos); (5) indexação/dedupe de memória e busca local; (6) detector de atritos só in-app, frequência controlada; (7) atalhos/ordem adaptativa com reset; (8) prefetch do computador pareado em Wi-Fi/carregando; (9) aquecimento de destinos de notificação; (10) autosave de rascunho e limpeza periódica de temporários/gravações antigas.
- **quebra**: sem um registro/flag de rotinas internas, trabalhos de preparação de UX não têm onde viver sem aparecer como rotinas editáveis/apagáveis pelo usuário ou pelo agente (o `routine_list` já vê `card`/`nightly`; `Overnight` é visível por design), sem consumir cota ou postar notificações próprias; as dez melhorias ficam sem base arquitetural.
- **severidade**: médio (P2 no TODO; lacuna de arquitetura/UX)
- **confiança**: parcialmente confirmado (existem jobs internos soltos; faltam flag/registry/proteção e as ideias de UX); teste-alvo `RoutineToolsTest` passou
- **como confirmar**: inspecionar `Routines`/`TriggerRow`/registry atual e confirmar ausência; após correção, testar que rotinas internas não aparecem em Rotinas, não podem ser editadas/apagadas pelo usuário ou pelo agente, não contam cota, não notificam, respeitam quiet hours e que “Experimente”/resumos ficam melhores sem custo perceptível.
- **correção**: criar registro de rotinas internas separado das do usuário (ex.: flag/kind interno em `TriggerRow` invisível em `ui/screens/Routines.kt` e negado por `routine_list/update/delete`, ou registry próprio com `WorkManager`/`ExactAlarms` como `InboxTriage`, `Replanner`, `MorningSummary` já fazem; `Overnight.ensureRoutine` continua caso à parte visível). Elas não aparecem na lista, não podem ser editadas/apagadas pelo usuário nem pelo agente, não contam cota e não postam notificações próprias (no máximo alimentam dados/cache/derivados); fechar o vazamento de `CardScripts` no `routine_list` e as guardas de kind. Implementar as ideias (1)–(10) priorizadas, respeitando horário silencioso, política/pausas, bateria e rede, sem modificar dados do usuário sem aprovação, falhando em silêncio e limitando chamadas ao modelo (determinístico quando der, cache por período). Oferecer toggle UI-only em Configurações (ex.: “Ajudas de UX”/“Sugestões inteligentes”) e atualizar `AppKnowledge.kt`/`SettingsGuide.kt`/`ScreenContext.kt`/`docs/features.md` quando houver linha/seção nova; testar ausência em Rotinas, ausência de notificações, quiet hours e melhoria do “Experimente”/resumos sem custo perceptível.
- **custo**: M

### B7 — Outros atritos de notificações e hábitos encontrados na revisão

- **id**: B7
- **eixo**: interface (notificações, quiet hours, privacidade e consistência)
- **local**: `system/Phone.kt:40-78,88-109,63`; `triggers/Reminders.kt:350,366-371,384,606-607,685-799`; `triggers/HabitReminders.kt:122,324-328`; `triggers/ReminderEscalation.kt:38-45,77-88`; `system/Channels.kt`; `places/Geofences.kt:266-295`; `people/PersonReminders.kt:121-160`; `inbox/InboxTriage.kt:95-97`; `inbox/InboxActions.kt:90-116`; `triggers/FocusAlarms.kt:138,163,180,284-292`; `triggers/Wakes.kt:41-43,146-154`; `remote/Mentions.kt:237`; `assist/LiveHost.kt:92`; `res/values/strings_app.xml`/`strings_screens.xml` (`svc_reminder_try`, `svc_reminder_gave_up`, `svc_reminder_doing`, `svc_reminder_saw`, `svc_reminder_later`, `rt_done`, `habits_silence_today`, `inbox_snooze`)
- **evidência**:
  - (a) **Mais ações do que o Android mostra**: hábito sempre adiciona 4 (`+1`, Done, Silence today, Snooze; `HabitReminders.kt:324-328`); tarefa adiciona 4 base (Doing it now/Saw it/Done/In 1 hour) e mais STOP durante ring (`Reminders.kt:752,757-760`) — até 5; rotina tem só 1 ação (Saw it, `:753-755`). O Android padrão exibe até 3 botões de ação.
  - (b) **Quiet hours não centralizado (confirmado com lista ampliada)**: `AndroidPhone.notify`/`notifyQuestion`/`replyPosted` não checam quiet hours; chamadores diretos que também não passam por cheque: `Geofences.notify`, `PersonReminders.show`, `InboxActions.unsnooze`, `Mentions`, `LiveHost.watchAway`, `Wakes.Notifier.tell` (heads-up), `notify_user` e o fim de `FocusAlarms`. Já passam: `HabitReminders.fire` (`:122`), `Reminders` (fire/fireRoutine), `InboxTriage` (`:95-97`), `Watchers` (`:84,98`), rotinas (via `Wakes.quietNotice`). `QuietHours` default 23:00–07:00 e `QuietMode.URGENT` (`Proactive.kt:22-107`).
  - (c) **Canais acumulados**: `ReminderEscalation.channelId` gera `reminders_<intensity>_<sound>` + `_r2` para INSISTENT + `_dnd` (`:77-88`); `Reminders.channelId` cria canais sob demanda sem limpeza; legado `reminders`, `reminders_status`; `Channels.kt` cria `habit` reusando channel de lembrete/`habits_insistent_<sound>[_dnd]`, `focus`, `inbox`, `places`, `morning`; `Phone` cria `messages` e `work`; `people` cria canal `"people"` HIGH. Nenhum `deleteNotificationChannel`/consolidação.
  - (d) **Privacidade no lockscreen (premissa corrigida)**: `Phone.notify`/`notifyQuestion`/`replyPosted`, `Geofences.notify`, `PersonReminders.show`, `MorningSummary`, `Reminders.notice` e **também `HabitReminders.post`** não definem `VISIBILITY_PRIVATE`. Hoje só `Reminders.buildNotification` (`:739`), o canal de lembrete (`:678`) e `FocusAlarms` (ongoing/fim) definem visibilidade privada explicitamente; `Channels.kt` não configura `lockscreenVisibility` em `habit`/`focus`/`inbox`/`places`/`morning`. Ou seja, hábitos **não** estavam protegidos como o TODO sugeria; o risco é maior.
  - (e) **Check-in do “Doing it now” parece lembrete repetido**: em `Reminders.fire`, quando `phase == PHASE_CHECKIN` (`:350`), usa `shown = rule.copy(intensity=GENTLE, sound=SOFT, repeatMin=0, maxTries=1)` (`:366-371`), mas chama o mesmo `show(context, id, t.title, body(context, t), shown, tries, shown.maxTries, ...)` (`:384`); título é a tarefa, corpo é `task.notes.take(200).ifBlank { "It's time." }` (`:606-607`), subtexto `svc_reminder_try` = “Attempt %1$d of %2$d” (vira “Attempt 1 of 1”) e as mesmas ações de lembrete. Não há copy/ações de check-in (“Como foi com X?”, “Terminei”, “Ainda estou nisso”, “Adiar”).
  - (f) **Rótulos/plural**: tarefa usa “Doing it now”, “Saw it”, “Done”, “In 1 hour”; hábito usa “+1”, “Done”, “Silence today”, “Snooze”; rotina só “Saw it”; `svc_reminder_gave_up` = “Reminder stopped after %1$d tries” (`strings_app.xml`) → “1 tries” em inglês, sem `plurals`; `svc_reminder_try` é string simples (“Attempt %1$d of %2$d”); `rt_done` = “Done”. A colisão de “Pronto” com o status “Pronto” do cabeçalho em pt-BR não foi reconferida nesta rodada (a string inglesa é “Done”); vale revisar nas traduções.
- **quebra**: ações secundárias somem no Android (ou o sistema corta em 3), notificações tocam no horário silencioso, canais se acumulam na tela do sistema, conteúdo sensível (inclusive de hábitos) aparece no lockscreen, o check-in se confunde com novo lembrete e a linguagem/plural fica inconsistente entre superfícies.
- **severidade**: médio (P2 no TODO; degrada a experiência e expõe privacidade)
- **confiança**: confirmado com correções por leitura de código (hábitos sem `VISIBILITY_PRIVATE`; strings/plural conferidas); testes-alvo `ReminderChannelTest` e `QuietNoticeTest` passaram
- **como confirmar**: matriz de testes/capturas para contagem de ações por tipo, quiet hours nos chamadores diretos, visibilidade no lockscreen e canais criados; disparar `phase == checkin` e revisar textos/plurais.
- **correção**: (a) priorizar as 3 ações principais conforme o tipo (check: Done/Adiar/Silenciar; ação secundária no card in-app/menu expandido), com teste/print por tipo; (b) centralizar quiet hours no envio (`Phone.notify`/`notifyQuestion`/emissor comum), com exceções explícitas para aprovações/perguntas/urgência, e migrar chamadores diretos; (c) revisar ids/consolidar e remover canais obsoletos onde o Android permitir; (d) aplicar `VISIBILITY_PRIVATE`/versão pública discreta por padrão em `Phone.notify`/`notifyQuestion`/`replyPosted`, hábitos e demais emissores/canais, revisando `setVisibility`/`lockscreenVisibility` em todos; (e) trocar copy/ações de check-in (“Como foi com X?”, “Terminei”, “Ainda estou nisso”, “Adiar”); (f) unificar linguagem e usar `plurals`/corrigir “1 tries” e “Attempt”; (g) adicionar a matriz de testes/capturas.
- **custo**: S/M

### B8 — Campo de texto livre nos cards OpenUI

- **id**: B8
- **eixo**: interface (cards OpenUI e entrada de texto do agente)
- **local**: `ui/openui/OpenUiView.kt`; `ui/openui/OpenUiLang.kt`; `app/src/main/assets/openui-prompt.txt:73-80,132-134`; `ui/AskUserCard.kt`; `ui/screens/Chat.kt:497,633-636,1732`; `ui/CardViews.kt:146-166`; `ui/Markdown.kt:46`; `ui/screens/Home.kt:442,623`; `MainActivity.kt:1441-1442`; `agent/AgentRuntime.kt:828`; `tools/CoreTools.kt` (`ask_user`)
- **evidência**:
  - `OpenUiLang.kt` (doc linha 9: “Operators, queries, mutations and forms are not run yet”) não tem `Input`/`TextField` na LIBRARY; `render` só aceita `@ToAssistant`/`@OpenUrl` (outro `@x` vira erro “unsupported @x”); `OpenUiView.kt` (lido até o fim, ~659 linhas) renderiza Stack/Card/Table/Charts/Buttons/List/FollowUp/Steps/Tag/Image/Entity/TextCallout/Icon/Product e `ActionButton` com latch/durable/refusal, sem composable de input.
  - `app/src/main/assets/openui-prompt.txt` diz explicitamente nas linhas 132-134: “OpenUI has no text inputs, forms or free-text fields. Never fake an input field with text or buttons. Use buttons for one-tap actions. If you need a free-text answer, call ask_user with allow_custom: true and give 2-4 short options.” Ações documentadas nas linhas 73-80: só `@ToAssistant`/`@OpenUrl`.
  - `AskUserCard` já cobre o contorno de forma robusta: escolha única/múltipla, `allowCustom` (campo “Other”), `fields` estruturados (text/secret/date), botão Send, estado enviando/erro/retry/conflito, bloqueio de duplicidade, aceite persistido e segredo fora do estado salvo; usado em `Chat.kt:1732` e `Home.kt:623`. `agent/AgentRuntime.kt:828` anexa o prompt OpenUI; `OpenUiLang.plainText` alimenta notificações/watch/assist.
  - Superfícies que renderizam OpenUI passam por `Markdown.kt:46` e `CardViews.kt:146-166` (chat, `Home.kt:442`/cards, folhas/cards de assistente, conversa de projeto via Markdown/CardViews) e pela rota de report em `MainActivity.kt:1441-1442`; não há outro `OpenUiBlock` direto.
  - Decisão em aberto: input no OpenUI vs. só evoluir `ask_user` (que já cobre texto livre com cartão nativo e estado de envio).
- **quebra**: quando um card OpenUI precisa de texto livre (token, nome, observação), o usuário precisa sair do card e usar outro cartão nativo, quebrando o fluxo; não há estado vazio/desabilitado/enviando nem limite/erro no OpenUI.
- **severidade**: médio (P2 no TODO; lacuna de UX, há contorno via `ask_user`)
- **confiança**: confirmado por leitura de código; teste-alvo `OpenUiButtonsAndPromptTest` passou
- **como confirmar**: ler parser/render/prompt OpenUI e tentar texto livre num card; após correção, testes de parser/render/semântica (atualizar `OpenUiButtonsAndPromptTest` e afins), teclado/IME, strings nas ~55 locales e capturas claro/escuro.
- **correção**: decidir antes entre input no OpenUI e só evoluir `ask_user`; se implementar no OpenUI: componente de input (curto/longo) com botão Enviar que devolve o valor digitado ao agente via `@ToAssistant` (ex.: token `@Input`/placeholder na ação), com estado vazio/desabilitado/enviando, limite de caracteres, sem envio duplicado e erro tratado; manter compatibilidade com cards antigos e com todas as superfícies que renderizam OpenUI (chat, Hoje, folhas de voz/assistente, conversa de projeto, report); orientar no prompt do OpenUI/`AgentRuntime` quando usar o input no card e quando preferir `ask_user`. Cuidar de acessibilidade/semântica e teclado/IME; atualizar strings nas ~55 locales, `AppKnowledge.kt`/`docs/features.md`, testes de parser/render/semântica e capturas claro/escuro.
- **custo**: S/M

## Hipóteses (não confirmadas)

- **H1 — comportamento do modelo diante da lacuna**: em execução real com o modelo principal, pedidos de exclusão/edição nesses domínios devem terminar em desculpa genérica, oferta de abrir a tela ou tentativa de contornar com `memory_*`/`open_settings`. Não executei o modelo ao vivo; é inferência forte pelo contrato de tools, não fato medido.
- **H2 — confirmação de ações destrutivas via agente**: `AgentRuntime.kt:764` exige `request_approval` antes de excluir, mas não verifiquei se o `AgentLoop`/policy aplica bloqueio em runtime ou se depende só do prompt. Se um modelo pular a instrução, `task_delete`/`routine_delete` etc. podem executar sem confirmação. Precisa de teste com tool call forçada; não afirmo que ocorre.
- **H3 — descoberta indireta de skills**: `skill_save/read/find` não têm delete, mas `memory_search` + `memory_update(delete=true)` pode cobrir o ciclo; não validei o formato de ids nem a UX de dois passos. Provavelmente atrito, não lacuna dura.

## Cobertura e o que saiu limpo

Olhado:
- Todas as `ToolSpec`s de `app/src/main/java/com/past9/phoneaos/tools/` e `places/PlaceTools.kt`, confrontadas com telas/DAOs/repositórios de Lists, People, Places, Inbox, Tasks, Library, Meetings, Mail, Habits, Routines/Watchers, Workflows, CRM, Memory/Skills, Profile, Webhooks, LocalVault, Checkout, Rooms e Channels.
- `AppKnowledge.kt`, `AgentRuntime.kt` (registro/prompt relevante), `docs/features.md` (trechos de Lists/Inbox/Places/Tasks/Calendar/Profiles), `DestructiveContractTest`, `ListToolsTest`, `InboxToolsTest`, `PromptCoverageTest`.
- Rotas de servidor diretamente ligadas a Library share, Meetings, Mail drafts/threads.
- Testes-alvo executados em 2026-12-28 com JDK 17:
  `ListToolsTest`, `PromptCoverageTest`, `DestructiveContractTest` → **BUILD SUCCESSFUL in 15s** (via `java -classpath gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest ...`; o `gradlew` do repo está sem `.bat` e com CRLF neste Windows, então invoquei o wrapper direto).

Saiu limpo / refutado (não são bugs):
- **Hábitos**: `habit_archive` existe e a UI só arquiva; não há delete/desarquivar na tela — paridade coerente (não há divergência encontrada).
- **Routines e Watchers**: `routine_create/list/update/delete` cobre rotinas; `routine_list` lista watchers também (kind != wake) e `routine_update`/`routine_delete` operam por id — não falta tool exclusiva de watcher.
- **Memória**: `memory_search/get/save/update` cobre criar, ler, atualizar e apagar (`delete=true`); bloqueio de páginas `userControlled` é regra de negócio.
- **Calendar**: `calendar_read` é read-only por desenho; `docs/features.md:90` explica que eventos externos não são editáveis no app e que o calendário é view. Não é lacuna.
- **Profiles**: edição/exclusão são user-only por decisão documentada; `profile_create` só existe no main para criar perfil auxiliar. Intencional, não bug.
- **Channels**: app local append-only por desenho; feature P2 desligada por padrão. Não reportado como CRUD faltante.
- **Webhooks/Webhook**: `webhook_create/list/delete` cobre o ciclo; update não é necessário (delete+create).
- **LocalVault**: `vault_local_list/add/fill/revoke` cobre o ciclo.
- **Settings**: a maioria dos campos é UI-only explícita em `AppKnowledge.kt:51-53`; `open_settings`/`settings_status` existem e o texto é deliberado.

### Cobertura e limites do lote B

- **Coberto**: os oito itens da seção “Levantado em 2026-12-28 (notificações, hábitos e histórico do chat)” do `TODO.md`, agora com auditoria direta de código em `main` `11f6b3f5`: `AgentRuntime.kt`, `Overnight.kt`, `ChatRetention.kt`, `Db.kt` (Dao/window/prune), `Reminders.kt`, `HabitReminders.kt`, `Routines.kt`, `Watchers.kt`, `Wakes.kt`, `Proactive.kt`, `ReminderEscalation.kt`, `FocusAlarms.kt`, `Replanner.kt`, `SilentMarker.kt`, `Phone.kt`, `Channels.kt`, `ReplyReceiver`/`WorkService` (via `Phone.kt`), emissores `Geofences.kt`, `PersonReminders.kt`, `InboxTriage.kt`, `InboxActions.kt`, `Mentions.kt`, `LiveHost.kt`, `CoreTools.kt`/`AgentTools.kt`, `MainActivity.kt`, `Chat.kt`, `OpenRoute.kt`, `Routes.kt`, `Routines.kt` (tela), `OpenUiLang.kt`, `OpenUiView.kt`, `AskUserCard.kt`, `CardViews.kt`, `Markdown.kt`, `Home.kt`, `openui-prompt.txt` e strings em `res/values/strings_*.xml`.
- **Premissas refutadas/corrigidas**: (1) B1 não apaga/esconde `chat_items`; o reset de contexto é silencioso e sem marcador. (2) B2 não chama `setProgress` em hábito check; `+1` é sempre adicionado. (3) B4 `QUIET` é de wake, não de rotina; `Replanner` não notifica — `MorningSummary` notifica. (4) B5 o toque no “Experimente” só preenche o composer. (5) B6 já há jobs internos soltos via WorkManager; só `Wakes`/`CardScripts` somem da UI e `CardScripts` aparece no `routine_list`. (6) B7 hábitos não definem `VISIBILITY_PRIVATE`; só lembretes/foco; `svc_reminder_gave_up` tem “1 tries”. (7) B8 e B3 confirmados sem refutação de núcleo.
- **Testes**: `java -classpath gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ChatRetentionTest" --tests "com.past9.phoneaos.HabitReminderFlowTest" --tests "com.past9.phoneaos.ReminderChannelTest" --tests "com.past9.phoneaos.QuietNoticeTest" --tests "com.past9.phoneaos.OpenUiButtonsAndPromptTest" --tests "com.past9.phoneaos.RoutineToolsTest"` → `BUILD SUCCESSFUL in 31s` (53 tasks acionáveis). Nenhum teste novo foi escrito e não houve suíte completa.
- **Limites**: não foram executados device/emulador, Roborazzi, print citado do hábito, notificação real no lockscreen ou provider/modelo ao vivo; o comportamento visual de notificações e a reprodução do “Bom dia às 23:12” foram confirmados por leitura de código (PendingIntent sem extra + `morningNow` por hora >= 4), não por captura. Detalhes de implementação de B3/B4/B6/B7 (contratos de meta, catálogo final de canais, registry interno, templates/localização) ficam abertos até a decisão de implementação; B8 depende da decisão input no OpenUI vs. `ask_user`.

## Já conhecido × novo

Já conhecido/intencional (documentado ou flag): calendar read-only, profiles user-only, settings UI-only, inbox auto-task/retenção/allowlist UI-only, channels append-only, features P2 atrás de flags, ausência de UI de compose em Rooms/Mail e de tela CRM (registrada em `CORE.md`/`AGENTS.md`).

Novo (não achei registro em TODO/auditorias anteriores): os gaps de paridade A1–A9 e a afirmação falsa de `docs/features.md:80` (A10). As auditorias anteriores (`docs/ui-ux-audit-2026-11-27.md`, `docs/ui-ux-audit-2026-12-07.md`) trataram de layout, gestos, calendário, botões e carregamento; não de cobertura CRUD das tools do agente.

## Não verificado / limites

- Não rodei a suíte completa (`testDebugUnitTest` inteira): o baseline Windows já tem falhas ambientais conhecidas em HandoffTest/MachinesTest/RuntimePacksTest/ScreenSessionTest; nenhum código foi alterado, então a suíte completa não acrescentaria sinal a esta auditoria. Rodei só os três testes-alvo acima.
- Não rodei teste em aparelho, Roborazzi, nem modelo/provider ao vivo; os achados são de contrato/código. Não verifiquei transcrições reais de chat para medir com que frequência o modelo alucina sucesso (H1).
- Não li integralmente todas as telas de todo domínio nem todos os testes de UI; não avaliei detalhadamente Checkout (cancelamento), Rooms (delete), Channels, Sentinel/Guardian, MCP, Webhooks, Vault TOTP, nem o servidor além das rotas citadas.
- Não ativei flags P2 para exercitar Workflow/CRM/Meetings ao vivo; A7/A11 têm impacto condicionado a flags, declarado.
- Não verifiquei a política de aprovação em runtime (H2); a instrução de prompt está citada, mas enforcement real não foi testado.

## Próximo passo sugerido (sem implementar aqui)

1. Corrigir A1 primeiro (caso reportado) com desenho de ids/erros/descoberta e atualizar `AppKnowledge`/prompts/`docs/features.md`/testes no mesmo commit; decidir A1b (edição/renome na tela) junto, porque a UX de “editar item” fica incompleta em ambos os lados.
2. Fechar os gaps altos A2, A3 e A4 usando os repositórios/DAOs já existentes; adicionar testes de contrato para cada tool nova e rodar `PromptCoverageTest`/`AppKnowledgeTest`.
3. Fechar A5, A6, A7, A8 e A9 (S/M cada), respeitando aprovação/undo para exclusões e a regra de que o agente não deve expor tokens/segredos.
4. Corrigir documentação e AppKnowledge (A10) e adicionar um teste de paridade tela×tools (ou allowlist explícita de UI-only) para impedir que a frase “mesmas linhas” volte a mentir.
5. Se flags P2 forem prioridade, tratar A11; caso contrário, registrar explicitamente como UI-only/flag-only para o agente saber instruir o usuário.

### Próximo passo sugerido (lote B)

1. Resolver B1 (P0 de produto) primeiro: manter `chat_items` visíveis, inserir o marcador de compactação e cobrir overnight/posição/localização/testes (a retenção de 90 dias já existe).
2. Fechar B2 e B3 (P1) juntos pelo contrato notificação→`ChatItem`→destino: tipo de hábito (sem `+1` em check), destino explícito via `habitsWith(id)`, voz do agente, deep link além das 400 linhas, ações refletidas no card e no estado visto pelo agente, prioridade sobre a tela da manhã.
3. Executar B4 e B7 (P1/P2): catálogo de notificações, marcador silencioso único (corrigindo `QUIET` × `[[no-update]]`/`[SILENT]`), quiet hours centralizado, dedupe/IDs, até 3 ações, `VISIBILITY_PRIVATE` em todos os emissores/canais, card de status sem duplicar/“1 tries”, check-in com copy própria e rótulos/plurais.
4. Tratar B5, B6 e B8 (P2) conforme prioridade de produto, decidindo antes o escopo de B8 (OpenUI input vs. `ask_user`) e o comportamento do “Experimente” (prefill vs. envio).

## Spec aprovada (decisões do grilling, 2026-12-28)

Decisões confirmadas pela usuária no grilling de 2026-12-28 (três rodadas); **nada implementado nesta sessão** (árvore de código preservada). O desenho fino de A1/A1b, A2–A11 e do lote B (B1–B8) está fechado abaixo.

**Princípio norteador — foco em experiência completa pelo agente/chat:** o projeto deve focar em fornecer uma **experiência completa pelo agente/chat**, que é a interface principal. Toda ação cotidiana que a tela oferece (criar, ler, editar, mover, concluir, arquivar, restaurar, excluir, revogar, mutar/desmutar) deve ser executável pelo agente, com ids estáveis, erros úteis e aprovação quando destrutiva; nenhuma tarefa deve obrigar o usuário a abrir a tela para terminar. Exceções (UI-only/flag-only, como configurações sensíveis, perfis, calendário externo, ou A7/A11 nesta rodada) precisam ser explícitas no `AppKnowledge`/docs para o agente orientar o usuário sem fingir. O alvo é experiência completa via chat — não paridade cega; cada exceção fica registrada.

### Transversais

- **Escopo e ordem:** lotes A e B são sequenciais. No lote A: A1/A1b primeiro como fatia entregável e testada; depois A2, A3, A4 (altos) e em seguida A5, A6, A8, A9, A10. A7/A11 ficam adiados e registrados no `AppKnowledge` como flag/UI-only (flags P2 não são prioridade). Só depois do lote A fechado entra o lote B, na ordem `B1 → B2+B3 → B4+B7 → B5 → B6 → B8` (detalhada na seção do lote B).
- **Aprovação de ações destrutivas (corrigido no round 3):** a tool destrutiva pede aprovação **por dentro** com `ctx.ask("APPROVAL|título|detalhe", listOf("Approve", "Decline"))`, devolvendo `approval_required: ...` sem interação e `policy_denied: ...` quando recusada — padrão da casa (`LibraryDeleteTool`, `MailSendTool`, `MeetingNotesUploadTool`, `SentinelGuardianTools`, `AppGuard`), sem depender de o modelo chamar `request_approval` antes. Edições e ações reversíveis (marcar/desmarcar, toggle, snooze, favoritar, restaurar) executam direto. Onde a UI tem Undo, o repositório já suporta restauração; a tool não desfaz por conta própria. `TaskDeleteTool`/`GoalDeleteTool` não são retrofits nesta rodada e o risco H2 delas fica registrado.
- **Contrato das tools novas:** uma tool granular por ação da UI; ids estáveis expostos em `*_list`/`*_get`; erros em JSON com candidatos/ids; `list_add` sem duplicar.
- **Árvore suja:** os 277 arquivos pré-existentes não são commitados nem descartados; commits futuros incluem só os arquivos de cada achado, um conjunto por finding.
- **Verificação:** testes-alvo por finding + `PromptCoverageTest` + `AppKnowledgeTest`/`SettingsGuideTest` + `DestructiveContractTest` + suíte completa comparada ao baseline conhecido de Windows (sem novas falhas). Sem device, Roborazzi ou provider ao vivo; pendências declaradas no relatório final.
- **Paridade (A10):** além de corrigir `docs/features.md` e `AppKnowledge`, adicionar teste de paridade tela×tools ou allowlist explícita de UI-only.

### A1 — Tools de Listas

- **Conjunto:** mantém `list_add`, `list_check`, `list_items` compatíveis e adiciona `list_lists`, `list_create`, `list_rename`, `list_delete`, `list_item_update`, `list_item_delete`, `list_item_move`. Sem tool consolidada. `list_create` cobre lista vazia (paridade com o FAB); `list_add` cria a lista quando não existe.
- **Endereçamento:** `list_id`/`item_id` preferidos; fallback por nome da lista (ignorando caixa) e, para item, por texto exato e depois trecho único (mesma regra do `list_check` atual). Ambíguo ou zero match → erro JSON com candidatos contendo id e texto.
- **Formato:** leituras em JSON com ids (`list_lists`: `id`, `title`; `list_items`: `id`, `text`, `checked`, `position`, mantendo o campo legado `text`); mutações devolvem confirmação curta em texto; qualquer erro é JSON `{error, lists|candidates}` com ids (substitui `"Not changed: X matches 0: ."`). Atualizar asserções de `ListToolsTest` ao novo contrato.
- **`list_add` e duplicatas:** pula item cujo texto já existe na lista (sem caixa, sem espaços nas pontas, contra qualquer item marcado ou não) e informa quantos/nomes foram pulados; tudo duplicado devolve `"Nothing added: <texto> is already on <lista>"` (não é erro); misto devolve `"Added N to <lista> (M already there: ...)"`.
- **`list_item_move`:** só `direction: "up" | "down"`, espelhando `moveItem`/UI (troca com vizinho); no topo/fim retorna `moved: false`/erro sem alterar; sem índice absoluto ou top/bottom.
- **Exclusão:** `list_delete` (apaga itens junto, `deleteListWithItems`) e `list_item_delete` são definitivas após aprovação; sem tool de restore nesta rodada. Descrições das tools deixam claro o que é irreversível.

### A1b — Edição na tela de Listas

- Editar texto do item e renomear lista via sheet com campo pré-preenchido (reutilizando `TextSheet` como editor), não inline.
- Acesso: "Editar texto" no menu de estouro do item; "Renomear lista" no menu de estouro do card da lista (além de excluir).
- Renomear para título já existente (sem caixa) é recusado com aviso; texto em branco mantém salvar desabilitado (mesma regra de adicionar).
- Strings: novas chaves `lists_*` em `values/` traduzidas em todos os ~55 locales para `scripts/check-translations.py`; reutilizar genéricas existentes onde couber (`routines_delete`, `ui_undo`, `lists_name`).
- Testes: novos casos em `ListsBehaviourTest`; revisar `ListsShotsTest`.

### A2 — Pessoas

- **Tools:** `person_update` (campos parciais: `name` → `PeopleRepository.rename`, `note` → `updateNote`, `phone`/`email`/`favorite` → `saveContact`; nome duplicado devolve erro com o `#id` existente), `person_delete` (apaga a pessoa e seus logs), `person_favorite` (`on: bool`), `person_date_update` (por `key`; `label`/`date`/`yearly`/`days_before`), `person_date_remove` (por `key`), `gift_update` (por `key`; `text`/`occasion`/`given`), `gift_remove` (por `key`), `person_log_delete` (por `log_id`). Sem `person_log_update` (a UI não edita log).
- **Ids expostos:** `person_get` continua em texto legível e passa a mostrar chaves/ids: datas como `- Birthday [d1a2b3c4]: ...`, presentes como `- <texto> [g...]` com `(given)` quando `given=true`, logs como `- <data> #<id>: call · ...`. `person_list` já traz `#id`.
- **Aprovação:** `person_delete` e `person_log_delete` pedem aprovação inline via `ctx.ask("APPROVAL|...")` (irreversíveis); `person_date_remove` e `gift_remove` executam direto porque `restoreDate`/`restoreGift` existem (paridade com o Undo da UI).
- **Lembretes:** toda alteração de data (add/update/remove) ou exclusão de pessoa chama o `onChange` para recalcular lembretes, como o `person_date_add`.

### A3 — Lugares e geofences

- **`place_update`:** aceita parciais `name`, `radius_m` (clamp 100–500), `kind` e opcionalmente `use_current_location: true` para relocar lat/lng/address pela posição atual (espelha o botão de localização do editor); **não** aceita lat/lng crus do modelo.
- **`place_remove`:** apaga o lugar e seus triggers (`deleteTriggersFor`), com aprovação inline.
- **`geofence_update`:** parciais `place_id` (mover trigger), `event`, `action`, `text`, `cooldown_min`, `enabled` (o switch da UI vira `enabled` no update; sem tool `geofence_toggle` separada).
- **`geofence_remove`:** continua direto (recriável).
- **Validação/sync:** toda mutação valida com `GeofencePlan` (`validationError`/`triggerError`; ao editar, descontar o trigger atual do limite de 100) e chama `Geofences.syncNow(context)`; erros em JSON.

### A4/A9 — Inbox e mute

- **Tools:** `inbox_to_task` (`id`; usa `InboxActions.toTask`, idempotente, devolve `task_id` e relê o vínculo existente se já convertido), `inbox_snooze` (`id`, `minutes` ≥ 1), `inbox_archive` (`id` → `dismissed`), `inbox_restore` (`id` → `new` + cancela alarme; cobre desfazer archive e desfazer snooze, sem tool `unsnooze` separada), `inbox_unmute` (`app` por label ou package; remove de `inboxMuted`, idempotente, devolve `muted`/`unmuted` e a lista atual).
- **`inbox_mute`:** passa a devolver também a lista `muted` atual. Sem `inbox_unmute` para package desconhecido: se o label não resolver, erro com a lista `muted` atual.
- **Aprovação:** snooze/archive/restore/to_task são reversíveis ou não destrutivos → executam direto.

### A5 — Tarefas concluídas

- **`task_list`:** ganha `status` (`"open"` padrão | `"done"` | `"all"`), `query` (filtra título/notas) e `limit` (padrão 50, máx 200); default continua aberto para não inflar o prompt.
- Tarefas concluídas aparecem com `#id [done] título`; com `status=done`/`all`, as mais recentes primeiro. Reabrir continua via `task_update(status="todo")`.

### A6 — Library shares

- **Tools:** `library_share_list` (GET `/v1/library/shares`, filtro opcional `item_id`, nunca expõe token), `library_share_revoke` (DELETE `/v1/library/shares/{id ou token_hash}`; aceita `id` preferido ou `token_hash` — o servidor já aceita ambos no mesmo parâmetro).
- **Aprovação:** execução **direta sem aprovação** (revogar reduz exposição e é reversível criando novo link); nunca logar token completo.

### A7/A11 — Meetings, Workflows e CRM (adiados)

- Sem tools nem mudanças de servidor nesta rodada; apenas registrar no `AppKnowledge`/docs que essas ações são flag/UI-only, para o agente saber instruir o usuário sem fingir.

### A8 — Mail

- **Tools:** `mail_draft_list` (GET `/v1/mail/drafts`) e `mail_draft_cancel` (POST `/v1/mail/drafts/:id/cancel`; sem tool para o DELETE porque o servidor executa o mesmo `cancelMailDraft`).
- **Sem `mail_draft_update`:** o servidor não tem rota de update; editar é cancelar e criar novo via `mail_reply_draft`. **Sem `mail_thread_delete`:** sem paridade na UI.
- **UI:** painel de drafts na `MailScreen` fica adiado e documentado como pendência no relatório final.

### A10 — Documentação, AppKnowledge e portão de paridade

- `docs/features.md:80`: substituir “the same rows” pelo conjunto real de tools de Listas e listar o que é UI-only; revisar as demais frases de paridade.
- `AppKnowledge.capabilities`: atualizar lists/people/places/inbox/tasks/library/mail conforme as tools novas; meetings/workflows/crm como flag/UI-only.
- **`AgentParityTest`:** tabela explícita domínio→ação→tool ou motivo UI-only, no código do teste (como `DestructiveContractTest`, não em doc separado); falha se uma tool mapeada não existir no registro, se uma capability listar tool inexistente ou se um motivo UI-only estiver vazio.

## Spec aprovada — lote B (decisões do grilling, 2026-12-28)

### Ordem e transversais do lote B

- **Ordem:** executar somente depois de fechar o lote A (`A1/A1b → A2 → A3 → A4 → A5 → A6 → A8 → A9 → A10`): `B1 → B2+B3 → B4+B7 → B5 → B6 → B8`. B2 e B3 fecham juntos; B4 e B7 também. Achados adiados (A7/A11, ideias 4–9 de B6, B8 revisitado) ficam registrados, não implementados.
- **Escopo desta sessão:** spec fechada apenas neste documento; nenhum arquivo de código, configuração ou dado alterado.
- **Voz e templates:** voz determinística por templates locais localizados (idioma do app/dispositivo), primeira pessoa, curta, sem emoji, sem geração por modelo em segundo plano; 2–4 variantes por tipo alternando sem repetir a anterior; interface plugável para permitir troca futura do provedor de texto.
- **Privacidade na tela bloqueada (global):** `VISIBILITY_PRIVATE` + versão pública genérica por padrão em todo emissor de conteúdo e canal; canais de serviço/só estado com importância mínima e nenhum conteúdo sensível.
- **Ações e reuso:** ações de cartão reutilizam os repositórios/DAOs, aprovações e Undo existentes; nenhum protocolo novo de desktop. Aprovações e perguntas existentes continuam com seu fluxo atual.
- **Commits:** um conjunto de arquivos por finding, sem misturar achados no mesmo commit.
- **Verificação:** testes-alvo por finding + `ChatRetentionTest`, `HabitReminderFlowTest`, `ReminderChannelTest`, `QuietNoticeTest`, `RoutineToolsTest`, `OpenUiButtonsAndPromptTest`, `PromptCoverageTest`, `AppKnowledgeTest`/`SettingsGuideTest`/`SettingsTruthTest`/`SettingsStatusToolTest`, `scripts/check-translations.py` e suíte completa comparada ao baseline conhecido de Windows (sem novas falhas). Sem device, Roborazzi ou provider ao vivo; pendências declaradas no relatório final.

### B1 — Compactação visível no chat

- Inserir um único `ChatItem` estático de aviso no momento da compactação (`compact()` manual/overnight e também a compactação incremental em ociosidade de B6-3), com texto localizado, ex.: “Conversa compactada: o agente guardou um resumo do contexto; as mensagens anteriores continuam aqui”. Sem botão, sem entrar no contexto do modelo e sem contar como não lida/nova mensagem.
- No máximo um marcador por ciclo de compactação; não duplicar em compactações encadeadas sem mensagens visíveis novas desde o marcador anterior; um novo marcador só aparece em outro dia/ciclo com atividade nova.
- O marcador permanece até a retenção normal de 90 dias (novo tipo/notice é apagado como linha comum após o corte, salvo proteção de `autoAnswer`); `clearConversation` continua limpando tudo como hoje. Histórico visual (`chat_items`), scroll, posição, marcas de leitura (`chatRead`) e rota da mensagem ficam preservados; o resumo `story` continua sendo a memória do contexto.
- Documentar a distinção entre compactação (resumo + marcador no chat), retenção (corte de 90 dias) e limpar conversa (apaga o chat).

### B2+B3 — Notificações como cartões do agente no chat

- **Contrato do cartão:** toda notificação útil (hábito, tarefa, lugar, data de pessoa, calendário, rotina, resumo da manhã, foco, `notify_user` e demais emissores) vira um cartão de agente em um tipo próprio de `ChatItem` com branch explícito de renderização (não cair no aviso cinza genérico). Visual: avatar e nome do agente, texto curto em primeira pessoa, até 3 ações inline no cartão, estado depois da ação (“Feito às HH:mm”) e “Desfazer” quando reversível. Não conta como não lida nem nova mensagem (`NewBelow`/divisória de não lidas ficam fora), e o estado do cartão fica sincronizado nos dois sentidos com a notificação da bandeja.
- **Destino e deep link:** tocar na notificação abre o chat no cartão correspondente; se o cartão estiver fora da janela carregada de 400 linhas, carregar ao redor do id. Deep link sempre vence a tela da manhã e o scroll inicial. Cartão inexistente (retenção, limpar conversa ou apagado) abre o chat no fim atual e mostra o aviso existente de que a mensagem não está mais aqui, sem travar o foco. Notificações antigas sem `chat_item` mantêm a rota `open=` legada. A faxina cancela notificações da bandeja sem cartão válido. O card traz ainda, como ação secundária/link, a rota de domínio correspondente (`habitsWith(id)`, `person=id`, etc.).
- **Identidade lógica e dedupe:** tentativas, escaladas e atualizações da mesma ocorrência reutilizam o mesmo cartão e o mesmo id de notificação; a ocorrência seguinte (próximo dia, próximo horário) cria cartão novo. Ação pela notificação atualiza o cartão no lugar. `notify_user` durante turno interativo reaproveita a própria mensagem do turno (sem cartão separado) e não empurra notificação se o chat estiver na tela; `notify_user` em segundo plano cria/atualiza um cartão próprio com dedupe pela mesma chave lógica. IDs de notificação deixam de colidir entre emissores (ex.: pessoa `400_000+id` × foco `400_000+sessionId`) e passam a ser derivados da chave lógica.
- **Agente enxerga o que aconteceu:** bloco dinâmico compacto no contexto do agente com eventos recentes de notificação/ação das últimas 24 h (no máximo 5–8, ex.: “hábito concluído 14:22”, “lembrete adiado 14:30”), lidos do `meta` dos cartões. Não são turnos falsos de usuário/assistente; eventos mais antigos ficam só no histórico visual/cartões; orçamento curto de prompt.
- **Ações (máximo 3 na notificação) e prioridade:** hábito com alvo 1 → Feito / Adiar / Silenciar hoje; hábito contínuo (alvo > 1) → +1 / Feito / Adiar (Silenciar só no cartão); check-in de tarefa → Terminei / Ainda estou nisso / Adiar; lembrete de tarefa → Fazer agora / Concluir / Depois; durante o toque/alarme → Parar / Concluir / Depois; rotina → Vi (1 ação). Foco, resumo da manhã, perguntas e aprovações permanecem como hoje (toque abre o cartão; pergunta/aprovação mantém suas ações e campos). Ações secundárias ficam só no cartão. Bandeja agrupada por categoria (Hábitos, Lembretes, Chat, Inbox), mantendo ações individuais.
- **Resumo da manhã:** o `MorningSummary` grava o resumo do dia como cartão/mensagem no chat, com as ideias como chips/ações; a notificação abre esse cartão. A tela de bom dia (`MorningUi`) permanece apenas como saudação da primeira abertura do dia, usando o mesmo resumo, sem gerar outro push.
- **Hábitos (B2):** o check-in de hábito deixa de oferecer `+1`/barra de progresso indevidos e usa texto/ações de check (alvo 1 ou contínuo conforme o mapa acima); o toque na notificação abre o cartão do hábito no chat e o estado/ação atualiza cartão e bandeja.
- **Modo pareado:** o chat visível é o espelho `linked.db`, enquanto lembretes, hábitos, foco e `notify_user` locais rodam no `g.db`. Notificações locais do telefone gravam um cartão local no `linked.db`, protegido contra a substituição do sync exatamente como as linhas “lent-ask” (`RemoteAsk`) já são, com toque e ações resolvidos localmente; notificações vindas do computador continuam como estão. Ao desemparelhar, os cartões locais somem junto com o espelho (comportamento atual). Registrar que são cartões só do telefone até o desktop suportar o tipo, sem mudar o protocolo.
- **Limpar conversa e retenção:** “Limpar conversa” cancela imediatamente as notificações da bandeja cujos cartões foram apagados naquele chat (sem tocar em notificações sem cartão nem nas de outros chats); a retenção de 90 dias apaga o cartão e a faxina silenciosa cancela a notificação órfã correspondente. Sempre aplicar `VISIBILITY_PRIVATE` + versão pública genérica (transversal global).

### B4+B7 — Silêncio, lembrete encerrado, check-in e canais

- **Marcador silencioso único:** um só helper aceita `QUIET`, `[[no-update]]` e `[SILENT]`, como aliases, em rotinas e wakes, com a mesma normalização (trim/caixa/marcas). Rotina silenciosa nunca escala nem notifica, inclusive no caminho de falha (`Wakes.quietNotice`).
- **Fim do aviso “desisti” separado:** eliminar `Reminders.notice`. Ao esgotar tentativas naturais ou perder a janela de sync, cancelar a notificação ativa e atualizar o cartão existente para estado discreto de encerrado (“Não deu tempo hoje” ou similar), sem novo push; se não houver cartão, nada novo aparece. Remover/ajustar os textos `svc_reminder_gave_up`/`svc_reminder_try` (incluindo o antigo “1 tries”) quando deixarem de ser usados.
- **Horário silencioso central:** um único portão de despacho para notificações. Em horário silencioso, pushes não urgentes são suprimidos; o cartão no chat ainda pode ser atualizado silenciosamente, sem push adiado depois. Exceções: resposta direta a mensagem do usuário (`replyPosted`), alarme de despertar e, somente no modo Urgente, lembretes que estão tocando/urgentes e foco. Perguntas/aprovações em segundo plano, hábitos, lugares, datas, resumo da manhã, inbox/vigias e `notify_user` obedecem ao horário silencioso.
- **Check-in de tarefa:** depois de “Fazer agora”/“Doing it now”, a tarefa fica em `doing` e um check-in gentil é agendado a cada 25 min. O check-in tem texto próprio (“Como foi com X?”) e ações Terminei / Ainda estou nisso / Adiar, sem “Attempt 1 of 1”. “Ainda estou nisso” mantém `doing` e agenda outro check-in gentil em 25 min, repetível até concluir, adiar ou silenciar, respeitando o horário silencioso, atualizando o mesmo cartão e reutilizando o mesmo slot de notificação. “Adiar” usa o adiamento/later atual; “Terminei” conclui e fecha.
- **Canais, IDs, agrupamento e rótulos:** canais dinâmicos continuam imutáveis por intensidade/som/dnd; a faxina remove canais obsoletos/legados (`reminders`, `reminders_status`, insistentes antigos sem `_r2`, fora do catálogo) sem tocar em canais ativos. Todos os emissores e canais de conteúdo recebem `VISIBILITY_PRIVATE` + versão pública genérica; canais de serviço/só estado ficam com importância mínima e nenhum conteúdo sensível. Corrigir colisões de IDs entre emissores e agrupar a bandeja por categoria. Revisar rótulos/plurais inconsistentes (ex.: `rt_done` = “Done”, textos de tentativas) com `<plurals>` e `check-translations.py`.
- **Emissores sem destino:** lugares, datas de pessoas, cabeçalhos de calendário, vigias, triagem de inbox, menções remotas, `LiveHost.watchAway`, foco e demais emissores diretos passam pelo portão central, pela privacidade de lockscreen e pelo cartão no chat; notificações de foco passam a carregar `chat_item` e abrir o cartão.

### B5 — Faixa de retomada no chat (unifica B5 + B6-1)

- Uma única faixa compacta no chat, exibida ao abrir uma conversa com histórico quando passou ≥ 8 h desde a última mensagem do usuário **ou** houve troca de dia, uma vez por janela de inatividade. Linha curta de contexto determinística com tempo relativo e contagens (ex.: “Você parou há 9 h · 2 tarefas, 1 hábito”) + no máximo 4 chips na prioridade: tarefas atrasadas/de hoje → hábitos pendentes → ideias do resumo da manhã de hoje → plano do dia/lista. Rótulos específicos quando houver item concreto (“Retomar «Pagar boleto»”) ou comando curto (“Ver minhas tarefas de hoje”).
- Toque em chip envia a frase curta diretamente via `onSend`. O Welcome mantém o comportamento de prefill sem envio (`onSuggest`). Sem fontes determinísticas disponíveis, a faixa não aparece.
- Persistência em `SettingsStore`: marcada como mostrada por janela; reabrir sem interagir não repete; nova janela só depois de nova mensagem do usuário seguida do critério de tempo/dia. Nunca aparece em chat vazio/Welcome/`MorningUi`/deep link; some ao digitar, enviar ou navegar. Sem cartão separado, sem notificação e sem chamada ao modelo na abertura. Controlada pelo toggle “Ajudas de UX” (B6).

### B6 — Ajudas internas, “Ajudas de UX” e faxina silenciosa

- **Registro interno e guardas:** registro próprio em código para ajudas internas, fora de `TriggerRow`. `InboxTriage`, `Replanner` e `MorningSummary` entram como internos, invisíveis ao usuário e ao agente, sem cota nem notificação de rotina. `card` e `wake` ficam invisíveis na tela de Rotinas e para `routine_*`; `routine_create`, `routine_update` e `routine_delete` os recusam com erro útil apontando a ferramenta correta (cartões/wake), e `routine_list` deixa de vazar `card`. O `nightly` (Overnight) e o `watch` do usuário continuam visíveis e gerenciáveis; o `Overnight` continua como está.
- **Toggle “Ajudas de UX”:** único toggle UI-only em Configurações > Segundo plano, junto de `background-morning` (logo após essa linha), padrão **ligado**. Desligado pausa as quatro ajudas novas (faixa de retomada, faxina silenciosa, compactação incremental em ociosidade, rascunho/limpeza de temporários), sem desligar notificações, lembretes, Overnight, `MorningSummary`, `InboxTriage` nem `Replanner`. Estado persistido em `SettingsStore`; expor `ux_helpers` booleano somente leitura em `settings_status` (mapear a linha como `statused`, não `actionOnly`; toggle continua UI-only, o agente não muda). Atualizar `SettingsGuide`/`AppKnowledge`/`ScreenContext`/`docs/features.md`, strings em todos os locales e gates: `SettingsGuideTest` (56→57 linhas, 15 seções), `SettingsTruthTest` (56→57) e `SettingsStatusToolTest`.
- **Compactação incremental em ociosidade (ideia 3):** só com provedor configurado; após ≥ 2 h sem mensagem do usuário e com o app ocioso (nunca no meio de turno ou ferramenta), uma chamada curta ao modelo atualiza o resumo `story`, depois limpa os turnos antigos e registra o marcador B1. Se falhar ou não houver provedor, nada é limpo. No máximo uma tentativa por janela de ociosidade; `Overnight` continua como está.
- **Faxina silenciosa, canais e temporários (ideias 2 e 10):** roda na abertura do app e diariamente, sem gerar notificação própria, respeitando “Ajudas de UX”: cancela notificações expiradas/órfãs sem cartão válido, encerra foco abandonado, rearma alarmes/WorkManager, remove canais obsoletos/legados do B4/B7 sem tocar em canais ativos, e poda caches regeneráveis e temporários órfãos com mais de 7 dias (respeitando transferências/gravações/mídias em uso). **Nunca** apaga, conclui ou edita tarefas, hábitos, listas, memórias, mídias do usuário, cofre, nem pastas de dados do usuário (`uploads`, `workspace`/attachments, `dictation`, `takes`, `shared`, `reports`, `cards`, `linked-notes`, `library-outbox` referenciado, `downloads`, runtime/whisper/wakeword/mcp etc.). O rascunho de texto do composer já é persistido por `DraftStore` (debounce + flush no pause) e restaurado ao reabrir; o trabalho novo é apenas expirar/limpar rascunho parado com mais de 7 dias e resíduos temporários, mantendo o rascunho ativo e limpando ao enviar/limpar como já ocorre.
- **Adiados explicitamente:** ideias 4–9 do B6 (preparar o Hoje antecipado, indexação/dedupe memória+search, detector de atritos in-app, atalhos/ordem adaptativa, prefetch de PC pareado, aquecimento de destinos de notificação) ficam para outra rodada.

### B8 — OpenUI e texto livre

- Nada de campo de texto livre no OpenUI nesta rodada: `ask_user` (`allow_custom`/`fields`) continua sendo o único caminho oficial de texto livre; reforçar a instrução no prompt/asset para que o agente use `ask_user` com `allow_custom` em vez de tentar inputs no OpenUI. O `AskUserCard` já cobre texto livre/segredo/data/erro/retry; revisitar o OpenUI só mediante necessidade concreta.

## Bloco de status

Done: auditoria de paridade agente/chat × telas (lote A) concluída; auditoria real de código do lote B (notificações, hábitos, histórico do chat e UX) concluída e consolidada neste **arquivo único** com a spec aprovada no grilling (três rodadas: 10 + 14 + 3 decisões) e o bloco de status; ledger A1–A11 + B1–B8, achados detalhados, cobertura, limites e premissas corrigidas/referências reconferidas; spec do lote B fechada, incluindo modo pareado, retenção/limpar conversa, toggle “Ajudas de UX” e escopo da faxina; nesta sessão, nenhum arquivo de código, configuração ou dado existente foi alterado (somente este documento foi editado por esta sessão; alterações concorrentes de terceiros na árvore não foram tocadas).
Verified: leitura completa de `ListTools.kt`, `PersonTools.kt`, `places/PlaceTools.kt`, `InboxTools.kt`, `LibraryTools.kt`, `MailTools.kt`, `TaskTools.kt` (trechos), `CrmTools.kt` (trechos), `WorkflowTools.kt` (trechos), `ServerRev2Tools.kt`, `InboxActions.kt`, `People.kt` (repositório), `data/People.kt` e rotas de mail/meetings/library citadas; fatos de B3/B5/B6/B7 reconferidos em `MainActivity.kt`, `remote/RemoteSession.kt`, `remote/DeviceTools.kt`, `data/Db.kt`, `data/DraftStore.kt`, `data/ChatRetention.kt`, `ui/NewBelow.kt`, `ui/screens/Settings.kt`, `agent/SettingsGuide.kt`, `ui/screens/SettingsCatalog.kt`, `tests` de Settings e `ChatRetentionTest`; testes-alvo históricos do lote A `ListToolsTest`, `PromptCoverageTest` e `DestructiveContractTest` passaram (`BUILD SUCCESSFUL in 15s`, JDK 17); testes-alvo do lote B `ChatRetentionTest`, `HabitReminderFlowTest`, `ReminderChannelTest`, `QuietNoticeTest`, `OpenUiButtonsAndPromptTest` e `RoutineToolsTest` passaram (`BUILD SUCCESSFUL in 31s`, JDK 17); commit de referência da auditoria `11f6b3f5`, árvore de trabalho em `8759db9e` (correções de `4c3bfe80`).
Remaining: os achados A1–A11 e B1–B8 não foram corrigidos por instrução explícita (auditoria sem implementação); A7/A11 adiados (flag/UI-only); ideias 4–9 do B6 adiadas; painel de drafts na MailScreen adiado; `TaskDeleteTool`/`GoalDeleteTool` continuam sem aprovação inline (H2 residual); suíte completa, device/Roborazzi, print citado e modelo ao vivo não foram executados; B8 só será revisitado se houver necessidade concreta de input no OpenUI.
Needs from the user: iniciar a implementação quando quiser, seguindo a ordem da spec: lote A começando por A1/A1b, depois A2→A3→A4→A5→A6→A8→A9→A10; em seguida lote B na ordem B1→B2+B3→B4+B7→B5→B6→B8. Nada mais está aberto no desenho.
