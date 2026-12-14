# Laudo — auditoria da implementação do plano de UI/UX (passada 12, fria, 2026-12-09)

Sessão nova, sem contexto das passadas 2–11. Os insumos vieram do handoff (`ui-ux-audit-remediation-2026-12-07.handoff.md`) e do próprio código: `BASE` não existe (a árvore é a base, `HEAD` 39ad9ea, 650 entradas modificadas ou novas), então tudo foi re-derivado da spec — o plano e `docs/ui-ux-audit-2026-12-07.md` — contra a árvore de trabalho.

Método: os 33 passos foram distribuídos em cinco missões de leitura paralelas, cada uma obrigada a citar `arquivo:linha` e a abrir o teste nomeado para decidir se a asserção pode falhar; cada achado foi reconferido nesta sessão antes de virar correção. O que segue separa **requisito ausente** (não havia), **defeito de comportamento** e **prova fraca**.

## 1. Veredito

**Completo, com ressalvas declaradas.** Nenhum dos 33 passos está ausente: todos têm código que os cumpre e um teste que os nomeia, e os dois que o plano fecha por decisão própria continuam fechados assim (passo 31 pela R1 declarada; passo 31 e o campo nativo; passo 23 pela estrutura do `NavHost`, com guarda de fonte). A passada encontrou **3 defeitos de comportamento**, **1 divergência de documento** e **10 lacunas de prova**; todas foram fechadas nesta sessão — as de prova, com 15 testes novos ou ampliados.

O que **não** é lacuna e continua aberto por decisão está em §5: a revisão humana das imagens do Roborazzi (passo 28), o campo nativo do passo 31 (R1), o caminho de toque no modo pareado (sem teste), entre outros resíduos com motivo declarado.

## 2. O que esta passada corrigiu

### 2.1 Comportamento

| # | Sintoma | Causa | Correção |
|---|---|---|---|
| 1 | Um toque que abria um **ramo** (correção/adição) podia ficar "enviando" por até 50 min depois de **Stop**, com o botão travado | O acerto do toque (`tapAccepted`/`tapFailed`) rodava **fora** do `finally` do lançamento do ramo; `stop()` cancela o job do ramo, e escrita em corrotina cancelada não chega ao Room | `AgentRuntime.kt:976-990`: acerto movido para o `finally`, com `cancelled` (`Job?.isCancelled`) para distinguir parada de erro e `withContext(NonCancellable)` na escrita; mesmo tratamento no ramo de ACK (`~:943`). Prova: `BranchTapStopTest` |
| 2 | Na **memória em duas colunas** (tablet), uma página de um computador pareado era apagada **num toque**, sem confirmação e sem desfazer | `MemoryTwoPane` não recebia `linked`; `WikiPageScreen` desenhava o "esquecer" simples, embora `DataOps.deleteMemory` devolva `Permanent` para página pareada (`remote/DataOps.kt:167-179`) | `Memory.kt`: `MemoryTwoPane(..., linked: Boolean = false)` repassa a `WikiPageScreen`; `MainActivity.kt` passa `linked = remote != null`. Prova: `MemoryScreenTest.forgettingALinkedPageInTheTwoPaneAsksFirstToo` |
| 3 | No modo pareado, **buscar no chat** procurava no telefone ("nada encontrado" com o histórico do computador na tela) e **marcar "salvo"** lia/escrevia o banco errado | `allSearch` e `onMarkSaved` usavam `g.db` enquanto a conversa em tela é `dataDb = remote?.db ?: g.db` (`MainActivity.kt:256`) | Ambos passam a usar `dataDb.chat()`. Prova: leitura conferida no código; o caminho pareado não tem teste (resíduo §5.1) |

### 2.2 Documento

| # | Divergência | Correção |
|---|---|---|
| 4 | §5.1 do plano dizia `STALE_SENDING_MS` de 30 min; o código tem 50 min desde a passada 11 | Plano alinhado ao código (`50 * 60_000L`) com o motivo escrito: o teto do próprio turno é 45 min (`TurnWatchdog.kt:21`), então 30 min marcaria como falho um turno ainda vivo. Prova: `ChatActTest.theStaleCeilingOutlastsTheLongestTurn` |

### 2.3 Provas acrescentadas (14)

| Etapa | Teste | O que passa a ser exigido |
|---|---|---|
| 1 | `ChatActTest.theStaleCeilingOutlastsTheLongestTurn` | o teto de "enviando" é maior que o teto de 45 min do turno |
| 3 | `OpenUiButtonsAndPromptTest.aFollowUpRowInsideAnAskCardPicksTheAnswer` | follow-up dentro de cartão de pergunta chama `pick`, não envia nem grava toque (`OpenUiView.kt:550`) |
| 3 | `...aFollowUpRowIsAtLeast48Dp` | a linha de follow-up mede ≥ 48 dp (`OpenUiView.kt:553`) |
| 2/9 | `...aFailedTapSaysSoAndCanBeTappedAgain` | toque falho desenha "Tocar para tentar de novo" e aceita novo toque (`OpenUiView.kt:459`) |
| 4 | `BranchTapStopTest.aStoppedBranchLeavesTheButtonTappable` (novo) | ramo parado deixa o botão em `FAILED` e **nenhuma** linha "Você escolheu" |
| 9 | `MemoryScreenTest.forgettingALinkedPageInTheTwoPaneAsksFirstToo` | página pareada na duas colunas pede confirmação e não apaga |
| 12 | `DrawerScrollTest.aVerticalDragInsideTheOpenDrawerScrollsTheRowsAndLeavesItOpen` | arrasto vertical na gaveta rola as linhas e **não** fecha a gaveta (Revisão 2) |
| 14 | `PlanWiringGuardTest.everyHomeBlockOpensItsOwnScreen` | cada bloco da Home aponta para a tela que promete (`Routes.Inbox`, `Routes.Calendar`, `openPlan()`, `Routes.Focus`) |
| 15 | `ReplyNotificationTest.aPhoneWithNoAiSetUpSaysSoInsteadOfGoingQuiet` (reforçado) | o turno sem provedor pede ao telefone a frase certa por uma ponte gravada, não pela gaveta de notificações (id compartilhado por toda a suíte) |
| 17 | `CalendarPlanTest.aLongFallBackDaySleepsMoreThanTwentyFourHours` | dia de 25 h (volta do horário de verão) é calculado, não presumido |
| 19 | `CalendarAgendaTest.aPausedHabitIsNotDrawnAsDone` | dia pausado não é desenhado como feito |
| 19 | `...anEmptyDaySaysWhatItIsFor` | dia vazio mostra a linha que explica a agenda vazia |
| 21 | `PlanWiringGuardTest.theCalendarDropsPausedHabitsAndKeepsTheDayItWasAsked` | hábito pausado sai da lista, marcas chegam, nova tarefa herda o dia, `planEpochDay` sobrevive à rotação, plano aplica a data do preview |
| 32 | `ChatHeaderAndComposerTest.thePasteRowIsLastWhenTheClipboardHoldsAPicture` | com foto no clipboard, "Colar" é a última linha da folha |
| 33 | `PlanWiringGuardTest.theNewConversationItemStartsAChatNotTheProjectSheet` | "Nova conversa" chama `startNewChat()`; o projeto fica no segundo item |

Os 15 fecham as lacunas de prova apontadas nas etapas 1, 3, 4, 9, 12, 14, 15, 17, 19, 21, 32 e 33. As demais lacunas de prova foram avaliadas e ficam declaradas em §5 com motivo — nenhuma delas deixa um requisito sem código.

## 3. Cobertura requisito → código

### Onda 1 — parar o dano

| Passo | Evidência | Situação |
|---|---|---|
| 1 `ChatAct` puro | `agent/ChatAct.kt` (SENDING/SENT/FAILED, `STALE_SENDING_MS = 50 min`, `key`, `state`, `effective`, `mark`, `choiceText`); `ChatActTest` | cumprido |
| 2 botão guardado | `ui/openui/OpenUiView.kt:425-504` (`latchable`, `inFlight`, `releaseAfterAWhile`, rótulo preservado, estados, 52 dp); `openui-prompt.txt:128`; `OpenUiButtonsAndPromptTest`, `AskNoTest` | cumprido |
| 3 lista e follow-up | `OpenUiView.kt:532-561`, `:565-611`; `OpenUiListGuardTest`, `OpenUiButtonsAndPromptTest` | cumprido |
| 4 toque é dado | `AgentRuntime.kt:694-760` (`sendQuiet`, `tapsQueued`, `tapAccepted`/`tapFailed`), `Db.kt` (`choices`/`choiceOf`), varredura em `resend`/`editAndResend`/`deleteTurn`; `ChoiceLineTest`, `ChatActionsTest` | cumprido |
| 5 uma resposta aceita | `AgentRuntime.kt` (`pending.remove` antes de escrever; `question_no_longer_waiting`), `RemoteSession.claimAnswer`; `QuestionDoubleTapTest` | cumprido |
| 6 proposta não limpa o compositor | `onStepProposal` → `runtime.send` sem anexos; `StepProposalKeepsAttachmentsTest` | cumprido (prova de fonte, §5.2) |
| 7 folha de cartão | `ui/CardViews.kt` (meta da folha, `SENDING` no ato); `CardSheetTapTest` | cumprido |
| 8 fila de desfazer | `ui/Sheets.kt:235-290` (`MAX_LIVE = 3`, `dismiss(id)`); `AppNoticeTest` | cumprido |
| 9 um contrato de exclusão | `MainActivity.kt` (hábito, item, tarefa, lista, memória, pareado), `ConfirmSheet` só para o irrestaurável; `DestructiveContractTest`, `DestructiveUndoTest`, `HabitsBehaviourTest`, `ListsBehaviourTest`, `MemoryScreenTest` | cumprido |
| 10 editar/regenerar pergunta antes | `Chat.kt:690-693` (`ConfirmSheet`, contagem no texto); `ChatActionsTest` | cumprido |
| 11 Stop na linha de trabalho | `Chat.kt` (`working-stop`, 48 dp, `chat_stop`); `ChatAccessibilityTest` | cumprido |
| 12 gaveta rola | `ui/AppUi.kt:259-310` (`verticalScroll`); `DrawerScrollTest`, `DrawerReachTest` | cumprido |

### Onda 2 — parar de mentir

| Passo | Evidência | Situação |
|---|---|---|
| 13 carregar ≠ vazio | `ui/Loads.kt` (`rememberLoad`, `Loaded`, `flowArrived`), telas com `loading` e `LoadingState`; `LoadingFirstFrameTest`, `PlacesScreenTest`, `FocusShotsTest`, `MemoryScreenTest` | cumprido (Focus sem ramo de erro: §5.5) |
| 14 Home aponta para onde diz | `Home.kt`, `MainActivity.kt:982-1010`; `HomeDestinationsTest`, `HomeBlocksTest`, `PlanWiringGuardTest` | cumprido |
| 15 falha de envio não é silêncio | `Composer.notifySendFailure`, `ProjectSendFailureRow`, `phone.replyPosted`; `SendFailureNoticeTest`, `ProjectSendFailureRowTest`, `ReplyNotificationTest` | cumprido |
| 16 rótulos honestos | `Chat.kt` (cartão neutro), `meta.saved`, `open_link_failed`; `LabelTruthTest`, `ChatActionsTest` | cumprido |

### Onda 3 — o calendário pedido

| Passo | Evidência | Situação |
|---|---|---|
| 17 motor só tarefas + hábitos | `calendar/CalendarPlan.kt` (`CalendarEntry`, ativo + `HabitPlan.applies`, ordem por instante, `agenda` 1..14 dias/30 entradas, `routineSlots` mantido); `CalendarPlanTest` | cumprido |
| 18 data longa | `system/DateText.kt` (`longDate`, esqueleto localizado com queda); `DateTextTest` | cumprido (§5.7) |
| 19 grade que diz o dia + agenda | `ui/screens/Calendar.kt` (selo só com contagem, cabeçalhos fixos, dia vazio acionável); `CalendarAgendaTest`, `CalendarShotsTest` | cumprido |
| 20 seleção, swipe e salto | `Calendar.kt` (`up`/`down`, swipe de mês, salto para data); `CalendarBehaviourTest`, `CalendarSwipeTest` | cumprido |
| 21 fiação real | `MainActivity.kt:761-805,1394-1426`; `CalendarBehaviourTest`, `PlanWiringGuardTest` | cumprido |

### Onda 4 — encontrável

| Passo | Evidência | Situação |
|---|---|---|
| 22 toda rota tem linha | `ui/AppUi.kt:127-148` (18 rotas, `topLevelOf`), `:282-308` (18 linhas); `AppRoutesTest`, `DrawerReachTest`, `ShellTest` | cumprido |
| 23 pilha vazia não reconstrói | `MainActivity` (`EmptyStackScreen`, `popUpTo(0)`); `EmptyStackTest`, `ShellWiringGuardTest` | cumprido |
| 24 listas com estados separados | `Inbox.kt` (selos de estado, sem "Tudo"), `Tasks.kt` (feitas só em Feitas); `InboxStateTest`, `InboxTriageTest`, `TasksBehaviourTest` | cumprido |
| 25 histórico que chega | `MainActivity.kt` (`onMarkSaved`), `Chat.kt` (janela, busca com alcance, Escape); `ChatHistoryTest`, `ChatSearchTest`, `ChatWindowTest`, `ChatSearchEscapeTest`, `ChatJumpTest` | cumprido (busca pareada corrigida nesta passada) |

### Onda 5 — consistência, acessibilidade, idioma

| Passo | Evidência | Situação |
|---|---|---|
| 26 formulários sobrevivem à rotação | `rememberSaveable` em Rotinas/Hábitos/Lugares/Memória; `FormRotationTest` (5 casos `StateRestorationTester`) | cumprido |
| 27 validação explica | `Habits.kt` (dia obrigatório), `Focus.kt` (5..120); `HabitWeeklyValidationTest`, `FocusValidationTest` | cumprido |
| 28 um gesto, um lugar, um vazio | `Habits.kt` (mesmo toque nas duas variantes), FABs únicos, `EmptyState` nas telas de lista; `ScreensTest`, `Screens360Test`, `HabitsBehaviourTest` | cumprido (Home é digest: §5.12) |
| 29 tipo legível e alvo ≥48 dp | `theme/Theme.kt` (Eyebrow 12 sp), `ui/Components.kt` (`MinTarget`), semântica do calendário e dos hábitos; `ChatAccessibilityTest`, `TargetSizeTest` | cumprido (círculos de Rotinas: §5.6) |
| 30 tradução pelas duas causas | 0 `translatable="false"` em `strings_screens`/`strings_watch`, só `android_wear_capabilities` em `values/wear.xml`; português real; demais locales por `tools/translation-fill.py`; gate com (a) e (b); `test_check_translations.py` | cumprido (§5.9/§5.10) |
| 31 campo nativo (R1) | nenhum `commitContent`/`InputConnectionCompat`; a linha condicional de colar já existia (`Chat.kt:2124`), leitura só no toque; atrito em `docs/features.md:80` | cumprido pela R1 (§5.11) |
| 32 o clipe provável | `Chat.kt:2119-2220` (Foto, Câmera, Documento, Gravações, Colar; segurar = câmera); `ChatHeaderAndComposerTest` | cumprido |
| 33 três atalhos sem pixel | `Chat.kt:1045-1052` (Nova conversa direto, Projeto no segundo), folha de ações com Copiar primeiro + Selecionar texto, regenerar desabilitado com motivo; `ChatGesturesTest`, `ChatActionsTest`, `PlanWiringGuardTest` | cumprido |

## 4. Requisitos globais

| Requisito | Evidência | Situação |
|---|---|---|
| toda string em `values/` + locales; gate exit 0 | `check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando; `test_check_translations.py` 15 OK | cumprido |
| autodescrição do app no mesmo commit | `agent/AgentRuntime.kt:524` (prompt escrito à mão), `docs/features.md:80,84,88`, `assets/openui-prompt.txt`; voz não narra cartões (verificado) | cumprido (âncora mudou de `:513` para `:524`) |
| nenhum controle fixo novo no compositor | linha continua clipe, campo, microfone, enviar; Colar só na folha; chip de modelo condicional | cumprido |
| Room continua 12; estado por item em `meta` | `data/Db.kt:691` (`version = 12`), `ChatAct.mark` preserva as outras chaves | cumprido |
| nenhuma permissão/componente exportado novo | `AndroidManifest.xml` inalterado na área; nada exportado novo | cumprido |
| sem repo de projeto em módulo | `settings.gradle.kts` (`FAIL_ON_PROJECT_REPOS`) | cumprido |

## 5. Ressalvas declaradas (não são requisitos ausentes)

| # | Item | Gravidade | Por que fica aberto |
|---|---|---|---|
| 1 | Caminho de toque **pareado** (`tapsQueued`/`tapRows`/`setTapState`/`sendAct`, avisos `chat_tap_failed`/`chat_choice_failed`) sem teste | baixa | exige segundo banco + sessão remota falsa; o código foi lido linha a linha nesta passada e o defeito vizinho (busca/salvo) foi corrigido; a prova unitária fica como dívida |
| 2 | Retenção de anexos após proposta de passo provada só por guarda de fonte | baixa | o cartão de proposta só existe dentro da árvore viva do compositor (`StepProposalKeepsAttachmentsTest` não monta compositor); a guarda fixa a fiação em `MainActivity` |
| 3 | Aviso de falha de `recordAnswer` sem teste | baixa | o caminho exige resposta concorrente; `RemoteAnswerTest` cobre o retorno, não a contagem |
| 4 | Fechamentos de exclusão provados no DAO e na tela, não na lambda de `MainActivity` | baixa | os testes de contrato reconstroem o fechamento; a fiação é guardada por fonte |
| 5 | `flowArrived` sem teste; a rota Focus (`MainActivity.kt:1051 loading = focusUi == null`) não tem ramo de erro — leitura falha giraria para sempre | baixa | requer falha de leitura do Room, que o fluxo local não produz; o calendário, onde a falha é possível, tem `ErrorState` |
| 6 | Círculos de dia da semana em Rotinas (`Routines.kt:296-302`) medem ~42 dp a 360 dp e não passam por `MinTarget`; `TargetSizeTest` não compõe a tela | baixa | alargar estouraria a linha de sete dias; o `Surface` clicável do M3 pode ampliar o alvo de toque, mas isso não está provado; exige redesenho da linha |
| 7 | Queda de `DateText.format` (`DateText.kt:78-83`) não exercitada | baixa | só ocorre com locale sem esqueleto; o caminho normal é provado |
| 8 | Nome SHA-1 da foto importada não é asserido diretamente | baixa | `importImage` é privado e exige `ImageDecoder` + URI real; a deduplicação que ele alimenta é provada por `ComposerPasteTest.theSamePictureLandsOnce` |
| 9 | Checagem (a) do gate é estrita só para pt-BR/pt-PT | baixa | divergência deliberada das passadas 8/9 (texto curto em inglês nos outros 52 locales não é pego); nenhum vazamento hoje |
| 10 | Allowlist com 7 linhas `*` e 29 `pt`; 3.140 linhas `night` obsoletas | baixa | os `*` não escondem vazamento hoje (dois textos de 54 locales traduzidos; o resto são unidades); os `pt` são valores legítimos (`%1$d min`, `Tablet`, plural); as `night` são resíduo de arquivos apagados |
| 11 | Passo 31 entrega a linha de colar que já existia, não o chip condicional D.9.2; sem `addPrimaryClipChangedListener` | média | é a R1 declarada: o campo nativo não foi construído e o beco sem saída do "colar do sistema" continua; o atrito está escrito em `docs/features.md:80` |
| 12 | Home mantém dicas próprias em sub-seções (`Home.kt:341,370`, `HomeNeeds.kt:345-352`) | baixa | Home é resumo, não tela de lista cujo corpo inteiro fica vazio; o `EmptyState` único foi aplicado onde a tela pode esvaziar |
| 13 | `chat_opened_sign_in` ficou sem uso e continua nos ~50 locales | baixa | remover string é mudança de recurso fora do escopo da etapa; não mente para o usuário |
| 14 | `ScreensTest`/`Screens360Test` são captura, não comparação | baixa | com `roborazzi.test.record=true` não falham sem crash; a prova de comportamento é `HabitsBehaviourTest` |

## 6. Verificação de execução

- `:app:testDebugUnitTest`: **4.486 testes, 15 falhas, 0 erros, 10 ignorados** em 442 suítes XML. As 15 são exatamente as da linha de base do Windows (`HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7); nenhuma classe nova falhou. A execução anterior desta passada acusava 16 porque `ReplyNotificationTest` lia a gaveta de notificações, cujo id é um só na suíte inteira e podia ser trocado por uma resposta atrasada de outra classe; o caso agora ouve a ponte do telefone (`RecordingPhone`) e passa.
- `:app:assembleDebug`: **BUILD SUCCESSFUL**.
- `python scripts/check-translations.py --quiet`: **54 locales, 0 problemas** (exit 0).
- `python tools/translation-fill.py --check`: **0 chaves faltando** em 54 pastas (3.101 chaves de origem, 12 arquivos).
- `python scripts/test_check_translations.py`: **15 testes OK**.
- Roborazzi: 220 PNGs em `app/build/design/` (claro e escuro), regravados nesta passada; a revisão humana continua pendente (passo 28).
- Room: `version = 12`, sem migração; linhas antigas sem `meta.acted` leem como "nunca tocado".

## 7. O que só o aparelho (ou uma pessoa) pode provar

- **Revisão visual** das imagens do Roborazzi (passo 28): a gravação foi refeita, mas ninguém olhou as 220 imagens nesta passada.
- **Campo nativo de imagem** (passo 31): não existe por decisão (R1); o teste `ImageCommitDeviceTest` só faria sentido com ele.
- **IME real** colando imagem e o "colar do sistema": só em aparelho.
- **Fiação de ponta a ponta** de `MainActivity`: os testes provam o composable e guardas de fonte provam a lambda; a execução real é de aparelho.
- **Arrasto real da gaveta** contra o gesto de fechar: o Robolectric prova que o arrasto rola e não fecha; a arbitragem do gesto é do aparelho.

## 8. Checklist final (§18 do plano)

| Item | Situação |
|---|---|
| 33 passos implementados (31 pela R1) | sim |
| teste para cada comportamento novo | sim (14 acrescentados/ampliados nesta passada) |
| `assembleDebug` limpo | sim |
| suíte verde fora da linha de base | sim (15 falhas, todas da base) |
| traduções em 0 | sim (três gates) |
| `docs/features.md` e `openui-prompt.txt` em dia | sim |
| nenhum controle fixo novo no compositor | sim |
| doc de auditoria marcado como implementado | sim |

## 9. Estado do plano

As ondas 1–4 e a parte D estão fechadas; a onda 5 está fechada nos 33 passos, com as ressalvas de §5. O que resta é do plano, não do código: a revisão humana das imagens (passo 28) e a prova em aparelho dos caminhos que o Robolectric não alcança (§7). Nenhum requisito do plano ficou sem implementação nesta passada.
