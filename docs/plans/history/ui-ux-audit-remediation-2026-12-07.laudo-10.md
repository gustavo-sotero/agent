# Laudo 10 — auditoria fria da implementação do plano de remediação UI/UX

- **Data:** 2026-12-09
- **Sessão:** nova, sem contexto das passadas anteriores (auditoria fria)
- **Spec:** `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos, ondas 1–5 + parte D)
- **Base:** `main` em `39ad9eaa682b3b6f7df22cc79b27d692f86b43cc`, árvore suja (sem commit-base; auditada a árvore inteira, como o handoff manda)
- **Método:** os 33 passos foram re-derivados do código em cinco missões de leitura paralelas (1–5; 6–11/15/16/33; 12–14/22–25; 17–21/26–27; 28–32 + restrições globais), cada uma obrigada a citar `arquivo:linha` e a abrir os testes nomeados para decidir se a asserção pode falhar. Todo achado foi re-verificado no código pelo auditor antes de virar correção. Nenhuma nota de implementação foi aceita como prova.
- **Laudo anterior:** `...laudo-9.md` (passada 8). Este é o laudo da passada 9.

---

## 1. Veredito

**33 de 33 passos têm implementação localizada no código.** Nenhum requisito do plano está ausente. Esta passada fechou **20 lacunas**: 3 de comportamento e 17 de prova (asserções que não podiam falhar, ou requisito com teste nomeado que não o exercitava). Nenhuma classe nova passou a falhar.

| Situação | Passos |
| --- | --- |
| Conforme, com código e teste que pode falhar | 1–30, 32, 33 (32 passos) |
| Conforme pela opção declarada do próprio passo | 31 (R1: a linha condicional de colar envia; a fricção está registrada) |
| Conforme com ressalva de alcance documentada | 30 (check (a) restrito a pt-BR/pt-PT por extenso, §5) |

- **Lacunas de comportamento fechadas:** 3 — hábitos fora do dia sumindo da aba Today (spec C.10 / decisão 9–17, até agora sem passo dono), cartão de hábito da aba Today sem rótulos de gesto para o TalkBack (S28/C.14), e linha de lista do OpenUI abaixo de 48 dp (S29).
- **Lacunas de prova fechadas:** 17 — detalhadas em §3.2; incluem testes que não podiam falhar (asserções sobre listas locais imutáveis, `onDismiss = {}`, `assertExists` de fixture) e requisitos com teste nomeado que não os exercitava (S19/S20/S21/S27/S32).
- **Decisão 17 do §3 do plano (habits not due today) está implementada e provada.** Era o item que as passadas 6–8 registraram como "sem passo dono"; a spec em `docs/ui-ux-audit-2026-12-07.md:533-547` (C.10) o descreve como defeito real, então não era vetoável por omissão.
- **Regressões:** nenhuma. A suíte completa terminou com os 15 casos do baseline do Windows e apenas eles (§4.1).
- **O que este laudo não afirma:** que as imagens Roborazzi gravadas foram vistas por um humano (passo 28), que a fiação de `MainActivity` foi exercitada num aparelho real (agora parcialmente pinada por guarda de código, §3.2), nem que exista tradução nativa nos 52 idiomas que enviam inglês por decisão (8).

---

## 2. Cobertura requisito → código

Cada linha cita a evidência principal; a lista completa de âncoras por passo está nas missões registradas no handoff. "Teste" indica o arquivo que prova o comportamento e que pode falhar.

| Passo | Veredito | Evidência (arquivo:linha) |
| --- | --- | --- |
| 1. ChatAct puro | Conforme | `agent/ChatAct.kt:16-57`; `ChatActTest.kt:13-59` |
| 2. Caminho de render OpenUI + ActionButton guardado | Conforme | `ui/openui/OpenUiView.kt:122,198,433-473,519-526`; `Chat.kt:1164,1338-1358`; `OpenUiButtonsAndPromptTest.kt:124-224` |
| 3. ListRow/FollowUpBlock guardados | Conforme | `OpenUiView.kt:541-553,577-609`; `OpenUiListGuardTest.kt:63-121` |
| 4. Runtime registra o toque | Conforme | `AgentRuntime.kt:681-762`; `Db.kt:426-427`; `ChoiceLineTest.kt:86-119` |
| 5. Pergunta responde uma vez | Conforme | `AgentRuntime.kt:1195-1216`; `RemoteSession.kt:739,766-775`; `QuestionDoubleTapTest.kt:65-110`; `RemoteAnswerTest.kt:28-47` |
| 6. Proposta de passos preserva anexos | Conforme | `MainActivity.kt:1257`; `StepProposalCard.kt:88-154`; `StepProposalKeepsAttachmentsTest.kt:43-80`; `PlanWiringGuardTest.kt:21-27` |
| 7. Folha de cartão com trava local | Conforme | `CardViews.kt:152-163`; `CardSheetTapTest.kt:41-107` |
| 8. Fila de avisos (3, 10 s) | Conforme | `Sheets.kt:245-311`; `AppUi.kt:108-113,252-255`; `AppNoticeTest.kt:59-139` |
| 9. Um contrato de exclusão | Conforme | `MainActivity.kt:1156-1192,1369-1375,1462-1521,1545-1592,1775-1792`; `Memory.kt:237,288,485`; `DestructiveContractTest.kt:52-141`; `DestructiveUndoTest.kt:39-179` |
| 10. Editar/regenerar confirma | Conforme | `Chat.kt:768-809`; `AgentRuntime.kt:814-828`; `ChatActionsTest.kt:148-320` |
| 11. Stop na linha de trabalho | Conforme | `Chat.kt:2051-2059,2208-2262`; `ChatAccessibilityTest.kt:139-165` |
| 12. Drawer rola | Conforme | `AppUi.kt:263`; `DrawerScrollTest.kt:31,47`; `DrawerReachTest.kt:29,70-77` |
| 13. Carregando ≠ vazio | Conforme | `Focus.kt:114-116`; `Places.kt:104,132-144`; `Inbox.kt:137-139`; `Habits.kt:166-168`; `Routines.kt:84`; `Memory.kt:444-446`; `Home.kt:493-519`; `LoadingFirstFrameTest.kt:57-148` |
| 14. Destinos da Home | Conforme | `MainActivity.kt:984,1001-1002`; `Home.kt:512-519`; `HomeDestinationsTest.kt:48-91` |
| 15. Aviso de envio falhado | Conforme | `Composer.kt:266-273`; `MainActivity.kt:1220-1222`; `ProjectChat.kt:238-260`; `SendFailureNoticeTest.kt`; `PlanWiringGuardTest.kt:29-34` |
| 16. Rótulos verdadeiros | Conforme | `Chat.kt:1745-1747,1824-1851`; `OpenUiView.kt:493,731`; `MainActivity.kt:1259-1267`; `LabelTruthTest.kt`; `PlanWiringGuardTest.kt:46-50` |
| 17. CalendarPlan: tarefa + hábito, nunca rotina | Conforme | `calendar/CalendarPlan.kt:17-21,35-90,134-160`; `CalendarPlanTest.kt:94-127,167-225` |
| 18. `DateText.longDate` | Conforme | `system/DateText.kt:53-54,94`; `DateTextTest.kt:135-153` |
| 19. Grade seleciona, agenda responde | Conforme | `Calendar.kt:286-289,301-306,377-401,407-421`; `CalendarAgendaTest.kt:104-148`; `CalendarBehaviourTest.kt:95-114`; `CalendarShotsTest.kt:82-83` |
| 20. Mês: seleção, gesto, salto | Conforme | `CalendarPlan.kt:49-52`; `Calendar.kt:141-175,225,316-339`; `CalendarSwipeTest.kt:60-90` |
| 21. Fiação do calendário | Conforme | `MainActivity.kt:784-801,1392-1421`; `CalendarAgendaTest.kt:104-131`; `PlanWiringGuardTest.kt:37-41` |
| 22. Linhas do drawer + `topLevelOf` completo | Conforme | `AppUi.kt:127-148,282-308`; `ActivityScreen.kt:69`; `AppRoutesTest.kt:19-24`; `DrawerReachTest.kt:70-77` |
| 23. NavHost composto sob o overlay | Conforme | `MainActivity.kt:975,2268-2275`; `ShellTest.kt:219-241`; `EmptyStackTest.kt:32-47`; `ShellWiringGuardTest.kt:24-51` |
| 24. Inbox com estados; Done; adicionar na Home | Conforme | `Inbox.kt:86,115-123,194-208`; `Tasks.kt:131,216`; `Home.kt:361-391`; `InboxStateTest.kt:64-106`; `TasksBehaviourTest.kt:106-114` |
| 25. Histórico e busca | Conforme | `Chat.kt:347-355,507-529,553-573,923-934`; `ChatWindow.kt:52-55,69-72,97-108`; `Db.kt:380-387`; `ChatWindowTest.kt:88-111`; `ChatSearchTest.kt:94-133`; `ChatSearchEscapeTest.kt:25-71` |
| 26. Formulários sobrevivem à rotação | Conforme | `Routines.kt:76,210-220`; `Habits.kt:109-112,485-508`; `Places.kt:96-99,238-243`; `Memory.kt:185,506-509`; `FormRotationTest.kt:47-115` |
| 27. Validação semanal + faixa do Focus | Conforme | `Habits.kt:535,585-588`; `Focus.kt:104,139-146,155-164`; `HabitWeeklyValidationTest.kt`; `FocusValidationTest.kt` |
| 28. Um gesto/um adicionar/um vazio/um filtro | Conforme | `Habits.kt:148,197-211,225-233,345-346,378-379`; `Components.kt:208-218`; `ScreensTest`/`Screens360Test` re-gravados |
| 29. Eyebrow 12sp, 48dp, semântica, inglês → recursos | Conforme | `Theme.kt:67`; `OpenUiView.kt:592`; `Chat.kt:1966-1967`; `Habits.kt:408-415`; `Calendar.kt:394-397`; `Helpers.kt:93-101` |
| 30. Traduções | Conforme¹ | só `values/wear.xml:4` restou `translatable="false"`; pt-BR/pt-PT traduzidos; 52 locales via `translation-fill.py`; `check-translations.py:238-303` |
| 31. Imagem no compositor | Conforme pela R1 | linha condicional `Chat.kt:2101-2108`; leitura só no toque `:2196-2201`; fricção `docs/features.md:80` |
| 32. Folha de anexo: Photo primeiro; apertar longo = câmera | Conforme | `Chat.kt:2101-2108,2193-2204`; `ChatHeaderAndComposerTest.kt:99-148`; ordem pinada em `PlanWiringGuardTest.kt:52-59` |
| 33. Nova conversa direta; apertar longo = ações | Conforme | `Chat.kt:692-738,1021-1041,1199-1205,1245,1350`; `MainActivity.kt:886-899,1284-1286`; `ChatGesturesTest.kt`; `ChatActionsTest.kt` |

¹ Conforme com o alcance do check (a) documentado na passada 8 e mantido aqui (§5).

### Review Focus

| # | Classe | Estado |
| --- | --- | --- |
| 1 | Toque correndo com a escrita | Coberto: trava de quadro em `OpenUiView.kt:433-446` + `meta` durável; `QuestionDoubleTapTest` agora prova também "uma única notícia, nenhum turno" |
| 2 | Rolagem do drawer vs. arrastar para fechar | Coberto: `DrawerScrollTest.kt:31,47`; `AppUi.kt:263` |
| 3 | Três relógios do calendário | Coberto desde a passada 8 (`millisUntilDayChange`, `CalendarScreen(clock:)`, `ON_RESUME`); esta passada acrescentou a célula selecionada após a seta (`CalendarBehaviourTest.kt:110-114`) |
| 4 | Segundo destrutivo com o primeiro undo vivo | Coberto: `AppNoticeTest` (`aNewerNoticeDoesNotRemoveAnOlderUndo`, `aFourthNoticeDropsTheOldest`) e `DestructiveUndoTest` |
| 5 | Imagem por IME vs. folha de colar | Não construível sem aparelho com IME real; o passo 31 existe pela sua R1 e a linha de colar é condicional (`Chat.kt:2107`) |

---

## 3. Lacunas

### 3.1 Comportamento (todas fechadas nesta passada)

1. **Hábitos fora do dia desapareciam da aba Today.** `Habits.kt:118` filtrava só `HabitPlan.applies`, e a aba Today (`:213-235`) listava apenas os devidos, com uma linha "Not today" quando vazia. A spec C.10 (`docs/ui-ux-audit-2026-12-07.md:533-547`) descreve exatamente este defeito — um hábito fora do dia não podia ser marcado sem trocar para a aba Week — e a decisão 9/17 do plano manda mantê-lo visível, esmaecido e clicável. **Correção:** `offToday` (`Habits.kt:125`), seção própria sob o cabeçalho "Not today" (`:239-256`), cartão com `dimmed = true` → `Modifier.alpha(0.55f)` (`:293,330`). **Prova:** `HabitsBehaviourTest.aHabitNotDueTodayStaysOnTodayAndCanBeMarked` (hábito semanal de segunda, hoje terça; o clique chega a `onCheck` com a data de hoje).
2. **O cartão de hábito da aba Today não nomeava seus gestos.** `Habits.kt:329-342` passava `onClick`/`onLongClick` sem rótulo, então o TalkBack lia dois "toque duplo para ativar"; só o WeekCard tinha rótulos (`:378-379`). **Correção:** `onClickLabel` (`tasks_mark_done`, ou `ui_undo` quando o dia está feito) e `onLongClickLabel` (`habits_open_details`) em `:345-346`. **Prova:** as duas asserções de rótulo dentro de `tapMarksDoneAndShowsUndo` e `aWeekCardTapCompletesAndLongPressOpensTheCard`.
3. **Linha de lista do OpenUI abaixo de 48 dp.** `OpenUiView.kt:592` desenhava a linha só com `padding(vertical = 6.dp)`: uma linha sem subtítulo ficava com ~32 dp, e o `TargetSizeTest` nunca cobria o OpenUI. **Correção:** `heightIn(min = MinTarget).height(IntrinsicSize.Min)` na mesma linha. **Prova:** `OpenUiListGuardTest.aListRowIsAtLeastFortyEightDpTall` (`assertHeightIsAtLeast(48.dp)` numa linha sem subtítulo).

### 3.2 Prova (todas fechadas nesta passada)

| # | Onde | O que não provava | Correção |
| --- | --- | --- | --- |
| 1 | S28 | `aWeekCardTapCompletesAndLongPressOpensTheCard` nunca passava `startTab = 1`, então desenhava o cartão da aba Today e não podia falhar para o WeekCard | `startTab = 1`, asserção da linha semanal (`habits_marked`) e do rótulo de clique |
| 2 | S19 | `CalendarShotsTest` gravava mês e semana mas nunca comparava; a "diferença" ficava só na revisão humana | contagem de células antes da captura (42 vs 7) |
| 3 | S19 | nada provava que a célula do dia selecionado continua na grade depois da seta | `assertIsSelected` na célula de `sameDayNextMonth` em `CalendarBehaviourTest` |
| 4 | S20 | o swipe só era testado a partir da seleção inicial; a correção do `pointerInput` ficava sem prova | `swipingAfterAnotherDayWasPickedStepsFromThatDay` (escolhe o dia 15, desliza, confere mês e seleção) |
| 5 | S21 | nenhum teste provava que "Plan this day" usa o dia escolhido (só o callback de hoje) | `planThisDayUsesTheChosenDate` em `CalendarAgendaTest` (dia +3) |
| 6 | S27 | a faixa 5–120 do Focus não tinha teste nenhum | `FocusValidationTest` (novo): "3" mostra `focus_minutes_range` e desabilita Start; "25" mostra o hint e habilita |
| 7 | A1 | `ChoiceLineTest` afirmava `!prompt.contains("You chose")`, mas o prefixo é só de render — asserção que não podia falhar | prompt e `turns` agora ambos negam o rótulo nu (`"Book a viewing"`) |
| 8 | A4 | o toque depois da pergunta assentada não provava "uma notícia" nem "nenhum turno" | conta exatamente 1 notícia e zero `ToolResult` "The user answered" |
| 9 | B2 | `CardSheetTapTest` afirmava "a folha continua aberta" com `onDismiss = {}` | contador `dismissed` e `assertEquals(0, dismissed)` |
| 10 | B4 | duas asserções de `ChatActionsTest` eram sobre listas locais imutáveis | removidas; resend confere o nó na tela; novo `anEditThatChangesNothingAsksForNothing` |
| 11 | B5 | o Stop da linha de trabalho era achado só por `testTag` | `assertContentDescriptionEquals(chat_stop)` |
| 12 | B1 | `StepProposalKeepsAttachmentsTest` afirmava sobre um `ComposerBox` que nunca entrava na composição | asserções mortas removidas; a garantia virou guarda de código (`PlanWiringGuardTest`) |
| 13 | C | `ChatWindowTest` afirmava que a linha 180 existia logo acima da 181 — composição não garante isso | a linha de posição mostra o início < 181 depois de "Earlier" |
| 14 | C | nada provava que o aviso "parcial" some quando o chat inteiro está carregado | `aWholeChatSearchSaysNothingWasLeftOut` |
| 15 | C | `AppRoutesTest` não fixava o número de linhas do drawer | `assertEquals(18, TopLevelRoutes.size)` |
| 16 | S32 | a ordem "Paste por último" só era provada ausente sem imagem | guarda de ordem na folha (`PlanWiringGuardTest`) |
| 17 | S6/S15/S16/S21 | fiação de `MainActivity` sem prova nenhuma no JVM | `PlanWiringGuardTest` (novo) fixa `sendQuiet` na proposta de passos, `ChatOnScreen.showing()` no aviso de falha, `Routes.Habits`/`openPlan` no calendário e `"saved"` no meta |

---

## 4. O que foi corrigido nesta sessão

### 4.1 Código de produção

- `app/src/main/java/com/past9/phoneaos/ui/screens/Habits.kt` — `offToday`; seção "Not today" com cartões esmaecidos e ainda clicáveis na aba Today; `TodayCard(dimmed)`; rótulos de gesto nos dois cartões.
- `app/src/main/java/com/past9/phoneaos/ui/openui/OpenUiView.kt` — piso de 48 dp na linha de lista.

### 4.2 Testes

- `HabitsBehaviourTest.kt` — novo `aHabitNotDueTodayStaysOnTodayAndCanBeMarked`; o teste do WeekCard agora desenha o WeekCard (`startTab = 1`, contagem semanal e rótulos); rótulo do cartão da aba Today.
- `OpenUiListGuardTest.kt` — altura mínima da linha.
- `CalendarShotsTest.kt` — 42 vs 7 células por vista.
- `CalendarBehaviourTest.kt` — célula selecionada acompanha a seta.
- `CalendarSwipeTest.kt` — swipe depois de escolher outro dia.
- `CalendarAgendaTest.kt` — "Plan this day" usa o dia escolhido.
- `FocusValidationTest.kt` (novo) — faixa de minutos do Focus.
- `QuestionDoubleTapTest.kt`, `ChoiceLineTest.kt`, `CardSheetTapTest.kt`, `ChatActionsTest.kt`, `ChatWindowTest.kt`, `ChatSearchTest.kt`, `ChatAccessibilityTest.kt`, `AppRoutesTest.kt`, `StepProposalKeepsAttachmentsTest.kt` — endurecimento descrito em §3.2.
- `PlanWiringGuardTest.kt` (novo) — as quatro fiações de `MainActivity` e a ordem da folha de anexo.

Nada foi alterado em strings, recursos, schema (Room segue `version = 12`, `Db.kt:691`), manifesto ou assets de runtime. Os dois portões de tradução continuam verdes sem mudança de texto.

### 4.3 Validação

- Suíte dirigida aos 17 arquivos tocados: **95 testes, 0 falhas** (`BUILD SUCCESSFUL`, `$TEMP\pass9-targeted3.log`).
- Suíte completa `:app:testDebugUnitTest`: **4456 testes, 15 falhas, 10 pulados** — exatamente o baseline do Windows (`HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7); **nenhuma classe nova falhando**. Os 13 testes a mais que a passada 8 (4443) são os acrescentados aqui.
- `python scripts/check-translations.py --quiet`: **54 locale folder(s) checked, 0 problem(s)** (exit 0).
- `python tools/translation-fill.py --check`: **3099 source key(s), 54 folder(s), 0 key(s) missing** (exit 0).

---

## 5. O que ficou em aberto

1. **Passo 31 (declarado):** o campo nativo com `commitContent` não foi construído; a R1 do próprio passo entrega a linha condicional de colar e registra a fricção em `docs/features.md:80`. A aceitação (`ImageCommitDeviceTest`) é só em aparelho.
2. **Revisão visual humana** das imagens Roborazzi re-gravadas (`ScreensTest`, `Screens360Test`, `CalendarShotsTest`). O código e a estrutura estão provados; o julgamento estético não.
3. **Fiação de `MainActivity` em aparelho:** agora há guarda de código para as quatro ligações que importam (`PlanWiringGuardTest`), mas um teste de atividade real continua fora do alcance da suíte JVM.
4. **Profundidade dos testes do passo 9:** `DestructiveContractTest` ainda executa o undo pelo DAO em vez de pelas closures de `MainActivity`, a duração de 10 s não é asserida em nenhum teste, `PlaceStore.restoreTrigger` não tem teste próprio e o arquivamento de hábito "uma notícia, sem folha" não é exercitado. O comportamento existe e foi lido no código (`MainActivity.kt:1156-1192,1462-1521,1584-1592`); o que falta é prova no nível da atividade.
5. **Duas lacunas pontuais de prova, sem defeito de comportamento:** os botões de resposta do chat de projeto têm 48 dp em código (`Chat.kt:1966-1967`) mas nenhum caso em `TargetSizeTest`; e a linha "Paste image" só é provada ausente sem imagem — a ordem "por último" com imagem presente é fixada por guarda de código, não por render (o `ClipboardManager` do Robolectric não fornece um MIME de imagem sem fixture de provider).
6. **Células de dia da grade semanal de hábitos têm 22 dp:** são indicadores dentro de um cartão cujo alvo é o cartão inteiro (toque conclui, toque longo abre), com semântica falada por dia (`Habits.kt:408-415`). Não são alvos interativos; transformá-las em alvos de 48 dp incharia o cartão. Registrado como deliberado, não como lacuna.
7. **`helpers_under_a_minute` não existe:** o inglês do passo 29 foi localizado pela chave pré-existente `ui_under_a_minute` (`Helpers.kt:93-101`). O comportamento está cumprido; criar a chave nova só duplicaria texto.
8. **Inglês fora da lista do passo 29** (`ApprovalCard.kt` "You asked for this at …", linhas do log de Activity, fallbacks de `AgentRuntime`): o plano nomeia um conjunto fechado e ele está coberto; o restante não faz parte deste lote.
9. **Check (a) do portão de tradução** segue restrito a pt-BR/pt-PT por extenso, como a passada 8 decidiu: aplicado aos 52 locales que enviam inglês por decisão 8, ele produziria 5.018 problemas e esconderia os vazamentos reais.
