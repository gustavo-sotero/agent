# Laudo — auditoria da implementação do plano de UI/UX (passada 11, fria, 2026-12-09)

Sessão nova, sem contexto das passadas 2–10. Os insumos vieram do handoff (`ui-ux-audit-remediation-2026-12-07.handoff.md`) e do próprio código: `BASE` não existe (a árvore é a base, `HEAD` 39ad9ea), então tudo foi re-derivado da spec — o plano e `docs/ui-ux-audit-2026-12-07.md` — contra a árvore de trabalho.

Método: os 33 passos foram distribuídos em cinco missões de leitura paralelas, cada uma obrigada a citar `arquivo:linha` e a abrir o teste nomeado para decidir se a asserção pode falhar; cada achado foi reconferido nesta sessão antes de virar correção. O que segue separa **requisito ausente** (não havia) de **defeito de comportamento** e de **prova fraca**.

## 1. Veredito

**Completo, com ressalvas declaradas.** Nenhum dos 33 passos está ausente: os 33 têm código que os cumpre e um teste que os nomeia, e os dois que o plano fecha por decisão própria continuam fechados assim (passo 31 pela R1 declarada; passo 23 pela estrutura do `NavHost`, com guarda de fonte). A passada encontrou **21 lacunas** — 17 de comportamento ou higiene e 4 de prova — e todas foram fechadas nesta sessão; nenhuma ficou aberta por falta de tempo.

O que **não** é lacuna e continua aberto por decisão: a revisão humana das imagens do Roborazzi (passo 28), a fiação de `MainActivity` exercitada só por testes de tela e guardas de fonte, e o campo nativo do passo 31 (R1). Estão listados em §5 com o motivo.

## 2. Cobertura requisito → código

### Onda 1 — parar o dano

| Passo | Evidência | Situação |
|---|---|---|
| 1 `ChatAct` puro | `agent/ChatAct.kt:15-61` (SENDING/SENT/FAILED, `STALE_SENDING_MS`, `key`, `state`, `effective`, `mark`, `choiceText`); `ChatActTest` | cumprido |
| 2 botão guardado | `ui/openui/OpenUiView.kt:77,86` (locals), `:425-504` (`ActionButton`: `tellsAgent`, `inFlight`, `releaseAfterAWhile`, rótulo preservado, `openui_sending`/`_at`/`_failed`, `heightIn(52.dp)`), `openui-prompt.txt:128` | cumprido |
| 3 lista e follow-up | `OpenUiView.kt:532-561` (follow-up), `:565-588` (`ListRow`), mesmas chaves e trava | cumprido |
| 4 toque é dado | `AgentRuntime.kt:680-796` (`sendQuiet(text, source)`, `tapsQueued`, `tapAccepted`/`tapFailed`/`tapStateSafely`/`setTapState`), `Db.kt:422-434` (`choices`/`choiceOf`/`ofChoice`/`keyOfChoice`), varredura em `resend`/`editAndResend`/`deleteTurn`; `ChoiceLineTest` | cumprido |
| 5 uma resposta aceita | `AgentRuntime.kt:1222-1242` (`pending.remove` antes de escrever; aviso `question_no_longer_waiting`), ramo remoto em `:1225`; `RemoteSession.claimAnswer`; `QuestionDoubleTapTest` | cumprido |
| 6 proposta não limpa o compositor | `StepProposalCard` + `ChatActions.onStepProposal` → `runtime.send` sem anexos; `StepProposalKeepsAttachmentsTest` | cumprido |
| 7 folha de cartão | `ui/CardViews.kt` (meta da folha, `SENDING` no ato), `MainActivity` mantém a folha aberta; `CardSheetTapTest` | cumprido |
| 8 fila de desfazer | `ui/Sheets.kt:231-342` (`MAX_LIVE = 3`, `dismiss(id)`, host por linha), `AppUi.kt:108-109` (`noticeClearance(count)`); `AppNoticeTest` | cumprido |
| 9 um contrato de exclusão | `MainActivity.kt` (hábito, item, tarefa, lista, memória), `ConfirmSheet` só para o irrestaurável; `DestructiveContractTest` | cumprido |
| 10 editar/regenerar pergunta antes | `Chat.kt:771-786` (`ConfirmSheet`, contagem no texto), runtime só apaga depois; `ChatActionsTest` | cumprido |
| 11 Stop na linha de trabalho | `Chat.kt:2050-2060` (`working-stop`, 48 dp, `chat_stop`); `ChatAccessibilityTest` | cumprido |
| 12 gaveta rola | `ui/AppUi.kt:259-310` (`verticalScroll`); `DrawerScrollTest`, `DrawerReachTest` | cumprido |

### Onda 2 — parar de mentir

| Passo | Evidência | Situação |
|---|---|---|
| 13 carregar ≠ vazio | `rememberLoad`/`Loaded` (`ui/Loads.kt:38-58`), telas com `loading`; `LoadingFirstFrameTest` (Inbox conta escondida, Places espera o store) | cumprido |
| 14 Home aponta para onde diz | `Home.kt:86-92,488-535`, `MainActivity` (commitment → calendário, goal → tarefas); `HomeDestinationsTest`, `HomeBlocksTest` | cumprido |
| 15 falha de envio não é silêncio | `Composer.notifySendFailure` (`ui/Composer.kt:266-273`), `ProjectSendFailureRow`; `SendFailureNoticeTest`, `ProjectSendFailureRowTest` | cumprido |
| 16 rótulos honestos | `Chat.kt` (cartão de conexão neutro), `meta.saved`, `open_link_failed` nos dois `runCatching`; `LabelTruthTest` | cumprido |

### Onda 3 — o calendário pedido

| Passo | Evidência | Situação |
|---|---|---|
| 17 motor só tarefas + hábitos | `calendar/CalendarPlan.kt:17-22` (`CalendarEntry`), `:134-146` (ativo + `HabitPlan.applies`), `:148-155` (ordem por instante), `:81-103` (`agenda` 1..14 dias, 30 entradas), `routineSlots` mantido; `CalendarPlanTest` | cumprido |
| 18 uma data longa | `system/DateText.kt:52-54,94` (skeleton + fallback `EEEE, d MMMM`); `DateTextTest` | cumprido |
| 19 grade seleciona, agenda responde | `Calendar.kt` (badge de contagem, `stickyHeader`, estado vazio com duas ações, `TaskLine`/`HabitLine`); `CalendarAgendaTest` | cumprido |
| 20 seleção, swipe, salto | `Calendar.kt:159-176` (`monthStep`, mês e seleção juntos), `:218-237` (swipe só no mês), `:316-339` (diálogo); `CalendarBehaviourTest`, `CalendarSwipeTest` | cumprido |
| 21 fiação real | `MainActivity.kt:1392-1421` (hábitos ativos, marcas, 5 ações; `planDate`), `openPlan(date)`/`applyPlan(preview.date)`, `CaptureNav.ask`; `CalendarBehaviourTest` | cumprido |

### Onda 4 — o app se acha

| Passo | Evidência | Situação |
|---|---|---|
| 22 toda rota tem linha | `AppUi.kt:127-148` (18 rotas, `topLevelOf` sem beco sem saída), `AppDrawerContent`; `AppRoutesTest`, `DrawerReachTest` | cumprido |
| 23 pilha vazia não remonta | `MainActivity.kt:975` (`NavHost` fora de `key(epoch)`, que não existe mais); `ShellWiringGuardTest`, `EmptyStackTest`, `ShellTest` | cumprido |
| 24 listas separam estados | `Inbox.kt` (marcador de estado, chips New/Snoozed/Done), `Tasks.kt` (concluídas só em Done), `Home.kt`; `InboxStateTest`, `TasksBehaviourTest` | cumprido |
| 25 histórico que chega | `Chat.kt` (janela cresce com `pinnedStart`, pilula vai ao último item real, aviso de parcial + busca no DAO), `Db.kt` (`chatSearchTerm` + `ESCAPE`); `ChatHistoryTest`, `ChatSearchTest`, `ChatSearchEscapeTest`, `ChatJumpTest` | cumprido |

### Onda 5 — consistência, acessibilidade, língua

| Passo | Evidência | Situação |
|---|---|---|
| 26 formulários sobrevivem à rotação | `rememberSaveable` em rotinas, hábitos, lugares, memória, calendário, aprovações; `FormRotationTest` (5 formulários) | cumprido |
| 27 validação que explica | `Habits.kt:567,617-620` (dia obrigatório + motivo), `Focus.kt:99-104` (5..120); `HabitWeeklyValidationTest`, `FocusValidationTest` | cumprido |
| 28 um gesto, um lugar, um vazio | `Habits.kt` (toque e longo iguais nas duas abas, rótulos falados fiéis), FAB único por ecrã de lista, `EmptyState`/`ChoiceChips`; `ScreensTest`/`Screens360Test` (imagens), `HabitsBehaviourTest` | cumprido (revisão visual é humana) |
| 29 tipo, alvos, semântica | `theme/Theme.kt:63,67` (12 sp), `ui/Components.kt:256,269` (`MinTarget`), células do calendário com descrição falada, alvos ≥48 dp; `TargetSizeTest`, `ChatAccessibilityTest`, `CalendarAgendaTest` | cumprido |
| 30 tradução: duas causas | 109 `translatable="false"` removidos (`values/wear.xml:4` preservado), pt-BR e pt-PT traduzidos, 51 locales via `translation-fill.py` + allowlist por locale, gate com (a) e (b); `check-translations.py --quiet` 54/0 | cumprido |
| 31 o campo responde ao paste do sistema | **R1 declarado**: não foi construído; a linha de colar condicional existe e a fricção está registrada em `docs/features.md:80`; aceitação é só em aparelho | fechado pela R1 |
| 32 o clipe faz o provável | `Chat.kt:2101-2108` (Photo, Camera, Document, Recordings, Paste por último e condicional), longo toque abre a câmera; `ChatHeaderAndComposerTest`, `PlanWiringGuardTest` | cumprido |
| 33 atalhos sem pixel novo | `Chat.kt` (New conversation direto, Project chat como segundo item, longo toque abre a folha com Copy primeiro, Select text como item, regenerar desabilitado com motivo); `ChatActionsTest`, `ChatGesturesTest`, `ChatAccessibilityTest` | cumprido |

## 3. Lacunas fechadas nesta passada

### Comportamento

1. **O botão ficava "enviando" para sempre quando o turno era cancelado.** O `finally` do turno gravava numa corrotina já cancelada, e a escrita do Room nunca chegava. Agora o acerto (`tapAccepted`/`tapFailed`) roda em `withContext(NonCancellable)` (`AgentRuntime.kt:1413-1421`).
2. **Dois toques separados por mais de 6 s passavam pela trava.** A ponte da tela libera em 6 s (`OpenUiView.kt:496-504`) e o `sending` durável só era escrito dentro do job preguiçoso de admissão. Agora `send` grava `sending` no ato do enfileiramento e recusa o segundo toque pelo mapa `tapsQueued`, limpando a chave quando o job termina (`AgentRuntime.kt:698-743`).
3. **No modo pareado o toque era escrito no banco errado.** As linhas desenhadas vivem em `linked.db` (`RemoteSession.kt:1754`; a UI lê `remote?.db ?: g.db`), mas o runtime gravava em `AppDb.open(app)`: aviso falso de "toque não registrado", `sent` que nunca chegava e uma linha `choice` órfã no banco do telefone. `tapRows()` e `setTapState` agora escolhem o store das linhas desenhadas, e `sent` é monotônico (um `sending` atrasado não reabre o botão) (`AgentRuntime.kt:746-796`).
4. **O `sending` vencia antes do turno.** `ChatAct.STALE_SENDING_MS` era 30 min e o teto real do turno é 45 (`agent/TurnWatchdog.kt`, `AgentLoop`): um turno vivo virava "falhou" e podia ser tocado de novo. Agora são 50 min, com o motivo escrito no código (`ChatAct.kt:20-24`) e em `docs/features.md`.
5. **A resposta da pergunta não avisava quando não conseguia ser gravada.** O agente era respondido e o cartão continuava com os botões, sem notícia. `recordAnswer` agora checa o retorno de `setMeta` e diz `chat_answer_failed` (`AgentRuntime.kt:1245-1256`; string nova em `values/`, pt-BR, pt-PT e nos 51 locales).
6. **A confirmação de editar/regenerar não nomeava o que ia apagar.** Agora ela abre com uma linha de plural dizendo quantas respostas serão apagadas (`chat_replace_turn_count`, `Chat.kt:771-786`), antes da frase sobre irreversibilidade.
7. **O desfazer de hábito podia sobrescrever trabalho mais novo.** O un-check restaurava com `upsertCheckin` (REPLACE) e o archive restaurava por id: uma marca ou um archive feito nos 10 s seguintes era perdido. Os dois Undos agora só agem quando a linha ainda é a que foi capturada (ou está ausente) e, quando não é, dizem `ui_undo_conflict` (`MainActivity.kt`, bloco de hábitos).
8. **Places dizia "nenhum acionador" enquanto lia.** `triggers` era `rememberLoaded(...) ?: emptyList()` e cada cartão desenhava a linha de vazio. Agora `triggersLoading` atravessa a tela e a linha só aparece depois da leitura (`MainActivity.kt:1117`, `Places.kt:80-95,150,187`).
9. **A agenda não voltava ao dia escolhido.** Depois de rolar 14 dias, tocar num dia mudava o destaque e deixava a lista onde estava. `rememberLazyListState` + `LaunchedEffect(selected) { scrollToItem(0) }` (`Calendar.kt:265-270`), com teste.
10. **O dia do plano se perdia na rotação.** `planDate` era `remember`; agora é `rememberSaveable` por epoch day e o preview usa `planDay()` (`MainActivity.kt:758-760,786-800`).
11. **A pílula de "novas mensagens" mirava num índice que não é o último item.** `rows.lastIndex` ignora os itens extras da `LazyColumn`; agora ela vai a `totalItemsCount - 1` (`Chat.kt:665`).
12. **"Mais 50" podia ser falso.** A linha vinha de "a página encheu". Agora a busca carrega um resultado além do limite e a linha só aparece quando existe de fato uma correspondência a mais — ou quando o store diz que há mais no histórico inteiro (`Chat.kt:341-345,471-478,517-518,930-970`).
13. **O rótulo falado do cartão de hábito não era o gesto.** O cartão da semana dizia sempre "marcar feito" mesmo quando o toque contava +1, abria o detalhe ou desfazia; o cartão de hoje dizia "desfazer" num dia feito que abre o detalhe. Os dois agora derivam o rótulo da mesma condição que o toque usa (`Habits.kt:332-355,374-395`).
14. **Alvos abaixo de 48 dp.** As linhas de follow-up (~40 dp) e os chips de fonte (~26 dp) do OpenUI, e a célula do calendário (42 dp de face a 360 dp) não tinham o piso. Os dois primeiros ganharam `heightIn(min = MinTarget)`; a célula usa `minimumInteractiveComponentSize()`, que amplia a área de toque sem esticar a grade (`OpenUiView.kt:548-561,731-732`, `Calendar.kt:396-400`), e `TargetSizeTest` mede os limites de toque a 360 dp.
15. **A mesma foto podia entrar duas vezes.** O seletor escrevia direto em `box.attachments`, sem passar por `addPhoto`, e o arquivo importado era nomeado pelo relógio. Agora o seletor usa `addPhoto` e `importImage` nomeia o arquivo pelo SHA-1 do JPEG, então a mesma imagem é um caminho só (`MainActivity.kt:430-434,2474-2492`), com teste.
16. **Sete frases em inglês no pt-BR e no pt-PT passavam pelo gate.** `shell_empty_*`, `person_missing_*`, `person_corrupt_*` e `open_unknown` estavam sob uma linha `*` da allowlist, que o check estrito consulta antes de acusar. Foram traduzidas nos dois idiomas e a linha `*` virou linhas por locale (os 51 locales que ainda enviam inglês por decisão 8).
17. **Dez arquivos `values-night/strings*.xml` duplicavam todas as strings base.** Cópias exatas, não rastreadas, criadas por acidente (mesma classe do incidente pt-BR da passada 4): no modo escuro elas sombreavam qualquer correção futura e dobravam o texto embarcado. Foram apagadas; `values-night/colors.xml` ficou. Não é passo do plano — é higiene do repositório.
18. **`docs/features.md` não contava três fatos que o código já faz.** Hábitos fora do dia ficam visíveis e esmaecidos em "Not today" (decisão 17), a linha de hábito no calendário abre a tela de Hábitos (o limite do passo 21), e o teto do toque é 50 minutos.

### Prova

19. `deleteTurn`/`restoreTurn` não tinham teste do `meta.of`: o novo caso em `ChoiceLineTest` apaga um turno com linha de escolha e confirma que o snapshot a contém e que o Undo a devolve.
20. `AskNoTest.aTappedButtonStaysTappable` não podia falhar pela guarda de pick — não havia `LocalOpenUiTarget` em escopo. Agora fornece um alvo real e prova que o cartão de pergunta não registra toque nenhum.
21. A linha de "mais" da busca e o carregamento de Places não tinham caso negativo; os dois ganharam (`ChatSearchTest.exactlyAFullPageOfMatchesSaysNothingMore`, `oneMatchPastThePageSaysThereIsMore`, `PlacesScreenTest.whileTheTriggersAreStillBeingReadTheCardDoesNotSayThereAreNone`).

## 4. O que foi corrigido nesta sessão

Produção: `agent/ChatAct.kt`, `agent/AgentRuntime.kt`, `ui/screens/Chat.kt`, `ui/screens/Calendar.kt`, `ui/screens/Habits.kt`, `ui/screens/Places.kt`, `ui/openui/OpenUiView.kt`, `MainActivity.kt`, `res/values/strings_chat.xml`, `res/values/strings_more.xml`, `res/values-pt-rBR/*`, `res/values-pt-rPT/*`, `scripts/translation-allowlist.txt`, `docs/features.md`.

Testes: `ChoiceLineTest`, `AskNoTest`, `PlacesScreenTest`, `ComposerPasteTest`, `CalendarBehaviourTest`, `TargetSizeTest`, `ChatSearchTest`, `ChatActionsTest`.

Repositório: removidos os dez `app/src/main/res/values-night/strings*.xml` duplicados (mantido `colors.xml`).

Nada foi corrigido em silêncio: cada item de §3 nomeia o arquivo e o motivo.

## 5. O que continua aberto (por decisão, não por falta)

- **Passo 31 pela R1 declarada.** O campo nativo que responde `commitContent` não foi construído; ships a linha de colar condicional e a fricção está em `docs/features.md:80`. A aceitação (`ImageCommitDeviceTest`) exige IME real em aparelho e continua sendo o critério de quem retomar o passo.
- **Revisão humana das imagens do Roborazzi** (passo 28): a suíte grava, mas aprovar o diff visual é do dono.
- **Fiação de `MainActivity` de ponta a ponta**: as guardas são de fonte e os testes de tela exercitam telas com lambdas; só um aparelho prova o caminho inteiro.
- **`rememberLoaded` nas leituras locais** (Focus, Places, Inbox, Hábitos, Rotinas): o primeiro frame é honesto, mas uma leitura que falhe não vira `ErrorState` — a tela fica no spinner. Registrado desde a passada 10; trocar por `rememberLoad` em cada sítio é trabalho de uma próxima passada, não um requisito do plano.
- **Truncamento da agenda** não diz "há mais": o limite de 30/14 é regra de negócio (regra 10) e a tela não afirma o contrário.
- **Inglês fora da lista do passo 29** (linhas do log de Atividade, fallbacks do `AgentRuntime`): o passo 29 nomeia os seus; o resto continua, documentado.
- **Check (a) do gate restrito a pt-BR/pt-PT**: aplicado aos 51 locales que enviam inglês por decisão 8, ele daria 5.018 problemas e esconderia os vazamentos que existe para achar. A allowlist agora é por locale, então o que é deliberado está nomeado.
- **Provas que o Robolectric não sustenta**: seleção de texto do "Select text", gravação do cartão de arquivo via MediaStore, arrasto dentro de um `ModalDrawerSheet` real, e as closures de desfazer exercitadas só pelo DAO. Os testes que existem provam o que é provável; o resto está dito.
- **`ModifierRoutesTest`, `ImageCommitTest`/`ImageCommitDeviceTest`**: o primeiro não existe neste repositório (o plano o cita); os dois últimos não são construídos por causa da R1.
- **Resíduos aceitos e agora escritos**: `tapAccepted` não reescreve o botão quando a linha de origem sumiu (não há o que desenhar); `flowArrived` coleta uma segunda instância do mesmo flow, então um frame vazio é possível por microssegundos; o botão de adicionar da Home fica acima da dobra num dia leve, não num dia cheio a 640 dp; `ChatAct.mark` num `meta` ilegível recomeça o objeto (não havia o que preservar); `routineSlots`, `Habit.at` e o parâmetro `now` de `cells` não têm chamador de produção.

## 6. Validação final

Executada nesta árvore, depois da última correção:

| Comando | Resultado |
|---|---|
| `:app:testDebugUnitTest` | **4.472 testes, 15 falhas, 10 pulados** — exatamente o baseline do Windows: `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7. Nenhuma classe nova falhando; o `ChatSearchTest` que esta passada quebrou e corrigiu voltou verde |
| `:app:assembleDebug` | **BUILD SUCCESSFUL** |
| `python scripts/check-translations.py --quiet` | 54 pastas, **0 problemas** |
| `python tools/translation-fill.py --check` | **0 chaves faltando** nas 54 pastas |
| `python scripts/test_check_translations.py` | **15 testes OK** |
| `git status --porcelain app/src/main/res/values-night` | vazio (só `colors.xml`, rastreado) |

Os 15 do baseline são de ambiente (SSH, handoff, pacotes de runtime, sessão de tela) e não são regressão desta passada: a lista é idêntica à que o handoff da passada 10 registra, classe por classe.

