# Laudo 11 — auditoria fria da implementação do plano de remediação UI/UX

- **Data:** 2026-12-09
- **Sessão:** nova, sem contexto das passadas anteriores (auditoria fria)
- **Spec:** `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos, ondas 1–5 + parte D)
- **Base:** `main` em `39ad9ea`, árvore suja (sem commit-base; a árvore inteira foi auditada, como o handoff manda)
- **Método:** os 33 passos foram re-derivados do código em cinco missões de leitura paralelas (1–5; 6–11/15/16/33; 12–14/22–25; 17–21/26–27; 28–32 + restrições globais), cada uma obrigada a citar `arquivo:linha` e a abrir os testes nomeados para decidir se a asserção pode falhar. Todo achado foi re-verificado no código pelo auditor antes de virar correção. Nenhuma nota de implementação foi aceita como prova.
- **Laudo anterior:** `...laudo-10.md` (passada 9). Este é o laudo da passada 10.

---

## 1. Veredito

**33 de 33 passos têm implementação localizada no código.** Nenhum requisito do plano está ausente. Esta passada fechou **14 lacunas**: 4 de comportamento e 10 de prova. Nenhuma classe nova passou a falhar.

| Situação | Passos |
| --- | --- |
| Conforme, com código e teste que pode falhar | 1–30, 32, 33 (32 passos) |
| Conforme pela opção declarada do próprio passo | 31 (R1: a linha condicional de colar envia; a fricção está registrada em `docs/features.md:80`) |
| Conforme com ressalva de alcance documentada | 30 (check (a) restrito a pt-BR/pt-PT por extenso, §5) |

- **Lacunas de comportamento fechadas:** 4 — a folha de cartão marcava o toque como **enviado** no ato (agora `SENDING`, e um envio falhado deixa de mentir); o runtime registrava o toque do cartão como **aceito antes** de o turno terminar (um turno falhado deixava a linha "You chose:" órfã — agora o registro é liquidado pelo desfecho do branch); o cartão de aprovação ainda montava `"Your agent"` em inglês fixo (agora `chat_your_agent`); e três `TextButton`s do chat ("Read it", "Try again" e o retry do compositor) ficavam abaixo de 48 dp (agora `MinTarget`).
- **Lacunas de prova fechadas:** 10 — botões de resposta do chat de projeto em `TargetSizeTest`; `ON_RESUME` do calendário; limites 5/120 do Focus; tipo e horário do rascunho de rotina após rotação; descrição do estado Done no Inbox; botão de adicionar da Home na altura real de telefone; mapeamento `person/`→People e `notifications`; guarda de que nada envolve o `NavHost` em `key(`; linha fixa de falha do chat de projeto; e o pill "Jump to latest" realmente trazendo a mensagem mais nova para a tela.
- **Regressões:** nenhuma. A suíte completa terminou com os 15 casos do baseline do Windows e apenas eles (§4.3).
- **O que este laudo não afirma:** que as imagens Roborazzi gravadas foram vistas por um humano (passo 28); que a fiação de `MainActivity` foi exercitada num aparelho real; nem que exista tradução nativa nos 52 idiomas que enviam inglês por decisão (8).

---

## 2. Cobertura requisito → código

Cada linha cita a evidência principal; "teste" indica o arquivo que prova o comportamento e que pode falhar.

| Passo | Veredito | Evidência (arquivo:linha) |
| --- | --- | --- |
| 1. ChatAct puro | Conforme | `agent/ChatAct.kt:15-59` (chave, estados, `STALE_SENDING_MS=30 min`, `effective`, `mark`, `choiceText`); `ChatActTest.kt` |
| 2. Caminho de render OpenUI + ActionButton guardado | Conforme | `ui/openui/OpenUiView.kt:424-475` (pick, tellsAgent, latch de 6 s, `sending`/`sent_at`/`failed`); `OpenUiButtonsAndPromptTest.kt` |
| 3. ListRow/FollowUpBlock guardados | Conforme | `OpenUiView.kt:531-562,564-612` (mesma trava; piso de 48 dp); `OpenUiListGuardTest.kt` |
| 4. Runtime registra o toque | Conforme | `AgentRuntime.kt:943` (aceito/falhado liquidado por `Branch.outcome`); `BranchingTest`, `ChoiceLineTest`, `ChatActTest` |
| 5. Pergunta responde uma vez | Conforme | `RemoteSession.claimAnswer` (mutex, recusa já respondida); `QuestionDoubleTapTest`, `RemoteAnswerTest` |
| 6. Proposta de passos preserva anexos | Conforme | `MainActivity.kt:1256-1257`; `StepProposalCard.kt:85-155`; `StepProposalKeepsAttachmentsTest.kt`; `PlanWiringGuardTest.kt` |
| 7. Folha de cartão com trava local | Conforme | `ui/CardViews.kt:152-163` (agora `ChatAct.SENDING`, não `SENT`); `CardSheetTapTest.kt` |
| 8. Fila de avisos (3, 10 s) | Conforme | `Sheets.kt:245-317`; `AppUi.kt:108-113,252-255`; `AppNoticeTest.kt` |
| 9. Um contrato de exclusão | Conforme | `MainActivity.kt:1369-1374,1462-1473,1511-1520,1561-1592,1703-1716,1772-1777` (janela de 10 s); `DataOps.kt:117-179`; `DestructiveContractTest`, `DestructiveUndoTest`, `HabitsBehaviourTest` |
| 10. Editar/regenerar confirma | Conforme | `Chat.kt:670-783` (`questionBefore`, `guardReplace`, folha única); `ChatActionsTest` (cancelar edição e reenvio deixa linhas e turnos intactos) |
| 11. Stop na linha de trabalho | Conforme | `Chat.kt:2051-2059` (48 dp, `working-stop`); `ChatAccessibilityTest` |
| 12. Drawer rola | Conforme | `AppUi.kt:263`; `DrawerScrollTest`, `DrawerReachTest` |
| 13. Carregando ≠ vazio | Conforme com desvio documentado | `LoadingState`/`ErrorState` em Focus/Places/Inbox/Habits/Routines/wiki (`Components.kt:307-341`; `LoadingFirstFrameTest`); Home mantém spinner compacto e cartão de falha com retry (§5) |
| 14. Destinos da Home | Conforme | `MainActivity.kt:984,1001-1004`; `Home.kt:202-203,253,281,488-541`; `HomeDestinationsTest` |
| 15. Aviso de envio falhado | Conforme | `Composer.kt:266-273`; `MainActivity.kt:1220-1222`; `ProjectChat.kt:238-260` + `ProjectSendFailureRow`; `SendFailureNoticeTest`, `ProjectSendFailureRowTest` |
| 16. Rótulos verdadeiros | Conforme | `Chat.kt:1739-1749,1824-1851`; `MainActivity.kt:1259-1266`; `OpenUiView.kt:487-494`; `LabelTruthTest`, `OpenUiButtonsAndPromptTest` |
| 17. CalendarPlan: tarefa + hábito, nunca rotina | Conforme | `calendar/CalendarPlan.kt:21,35-103,131-160`; `CalendarPlanTest` |
| 18. `DateText.longDate` | Conforme | `system/DateText.kt:52-54,78-94`; `DateTextTest` |
| 19. Grade seleciona, agenda responde | Conforme | `Calendar.kt:286-297,371-424`; `CalendarAgendaTest`, `CalendarBehaviourTest`, `CalendarShotsTest` |
| 20. Mês: seleção, gesto, salto | Conforme | `Calendar.kt:159-176,225-237,316-339`; `CalendarSwipeTest`, `CalendarWeekTest` |
| 21. Fiação do calendário | Conforme | `MainActivity.kt:1392-1421`; `CalendarAgendaTest`; `PlanWiringGuardTest` |
| 22. Linhas do drawer + `topLevelOf` completo | Conforme | `AppUi.kt:127-148,286-290`; `AppRoutesTest` (agora fixa `person/3`→`people` e `notifications`) |
| 23. NavHost composto sob o overlay | Conforme | `MainActivity.kt:975,2268-2275`; `ShellTest`, `EmptyStackTest`; `ShellWiringGuardTest` (agora recusa `key(` antes do `NavHost`) |
| 24. Inbox com estados; Done; adicionar na Home | Conforme | `Inbox.kt:114-123,189-208`; `Tasks.kt:210-227`; `Home.kt:341-392`; `InboxStateTest` (Done incluído), `TasksBehaviourTest`, `HomeBlocksTest` (agora a 844 dp) |
| 25. Histórico e busca | Conforme | `Chat.kt:219,347-356,540-573,664-666,923-958`; `ChatWindow.kt:52-55,101-108`; `Db.kt:380-387`; `ChatWindowTest`, `ChatSearchTest`, `ChatSearchEscapeTest`, `ChatJumpTest` |
| 26. Formulários sobrevivem à rotação | Conforme | `Routines.kt:210-217`; `Habits.kt`, `Places.kt`, `Memory.kt` (estados `rememberSaveable`); `FormRotationTest` (5 formulários; rotina agora prova tipo e horário) |
| 27. Validação semanal + faixa do Focus | Conforme | `Habits.kt` (linha de razão); `Focus.kt:139-164`; `HabitWeeklyValidationTest`, `FocusValidationTest` (agora 5/120 inclusivos) |
| 28. Um gesto/um adicionar/um vazio/um filtro | Conforme | `Habits.kt:148,197-213,334-346`; `Components.kt:208-218`; `HabitsEmptyTest`; `ScreensTest`/`Screens360Test` re-gravados |
| 29. Eyebrow 12sp, 48dp, semântica, inglês → recursos | Conforme | `Theme.kt:66-67`; `OpenUiView.kt:592`; `Chat.kt:1176,1183,1966-1967,2167` (todos `MinTarget`); `ApprovalCard.kt:331` (recurso); `Helpers.kt:93-101`; `TargetSizeTest` |
| 30. Traduções | Conforme¹ | só `values/wear.xml:4` restou `translatable="false"`; pt-BR/pt-PT traduzidos; 52 locales via `translation-fill.py`; `check-translations.py:238-303` |
| 31. Imagem no compositor | Conforme pela R1 | linha condicional `Chat.kt:2102-2107`; leitura só no toque `:2196-2201`; fricção `docs/features.md:80` |
| 32. Folha de anexo: Photo primeiro; apertar longo = câmera | Conforme | `Chat.kt:2102-2107,2192-2204`; `ChatHeaderAndComposerTest`; `PlanWiringGuardTest` |
| 33. Nova conversa direta; apertar longo = ações | Conforme | `Chat.kt:697-701,1021-1035,1199-1205,1245,1350`; `MainActivity.kt:886-898,1284-1286`; `ChatGesturesTest`, `ChatAccessibilityTest` |

¹ Conforme com o alcance do check (a) documentado na passada 8 e mantido aqui (§5).

---

## 3. Lacunas

### 3.1 Comportamento (todas fechadas nesta passada)

1. **S7 — a folha de cartão dizia "enviado" antes de enviar.** `ui/CardViews.kt` gravava `ChatAct.SENT` no toque. Passou a gravar `SENDING`; `ChatAct.effective` converte um `SENDING` com mais de 30 min em `FAILED`, e o botão continua desabilitado naquela abertura de folha. `CardSheetTapTest` continua verde (um envio, rótulo visível, reabrir reabilita).
2. **S4 — o toque era aceito antes do turno.** `AgentRuntime.startBranch` chamava `tapAccepted` de forma otimista; se o turno falhasse, a linha "You chose:" ficava como aceita. O registro agora acontece em `launchTurn`, depois do `finally` do branch, olhando `Branch.outcome` (`"done"` → aceito, qualquer outro → falhado). `AgentRuntime.kt:943`. `BranchingTest`/`ChoiceLineTest` verdes; o aviso de compilador que a primeira tentativa produziu desapareceu.
3. **S29 — inglês fixo no cartão de aprovação.** `ApprovalCard.kt:331` montava `"Your agent"` quando o nome vinha vazio, embora `chat_your_agent` já existisse. Agora usa o recurso.
4. **S29 — três alvos abaixo de 48 dp.** "Read it" (`Chat.kt:1176`), "Try again" (`:1183`) e o retry do compositor (`:2167`) eram `TextButton`s sem piso. Todos ganharam `heightIn(min = MinTarget)`.

### 3.2 Prova (todas fechadas nesta passada)

1. **S29 — botões de resposta do chat de projeto.** Tinham 48 dp em `Chat.kt:1966-1967`, mas nenhum caso de `TargetSizeTest` os media. Novo `theProjectReplyButtonsMeetTheFloor()` renderiza `MentionReplyCard` e exige o piso nos dois rótulos.
2. **Review Focus 3 — `ON_RESUME`.** O observer de `Calendar.kt:124-131` não tinha teste; o caso de meia-noite cobria só o `delay`/relógio. `CalendarBehaviourTest.comingBackToTheScreenReReadsTheClock()` usa um `LifecycleOwner` falso e um relógio que vira janeiro→fevereiro entre `STARTED` e `RESUMED`.
3. **S27 — limites do Focus.** Os casos existentes usavam 3 e 25 (fora da faixa). Novo `theRangeEndsAreInclusive()` prova 5 e 120 habilitados, 4 e 121 desabilitados.
4. **S26 — o rascunho de rotina guardava o tipo e o horário?** O teste só olhava título e prompt. Agora clica no template "Morning brief", e depois da restauração exige o chip `routines_kind_daily` selecionado e `07:00` selecionado.
5. **S24 — o estado Done do Inbox.** `InboxStateTest` contava os textos, mas não a descrição falada do pill; o caso Done agora exige `inbox_state_is` com `inbox_filter_done`.
6. **S24 — "adicionar" acima da dobra.** `HomeBlocksTest` comparava posições a 1400 dp de altura, o que não prova nada sobre um telefone. Novo caso a `w390dp-h844dp` exige o botão `home_capture` visível sem rolar.
7. **S22 — o mapeamento de `person/`.** `everyMappingLandsOnADrawnRow` só verificava que o destino era uma linha desenhada; se `person/3` voltasse para chat, passaria. Novo caso fixa `topLevelOf("person/3") == "people"` e `topLevelOf("notifications") == "notifications"`.
8. **S23 — a guarda do `NavHost`.** `ShellWiringGuardTest` checava ordem textual e a janela depois do overlay; um `key(epoch) { NavHost(...) }` passaria. Novo `nothingKeysTheGraphBeforeItStarts()` recusa qualquer `key(` no texto anterior a `NavHost(nav, startDestination`.
9. **S15 — a linha fixa de falha do chat de projeto.** O `Row` estava embutido no `bottomBar` e não era testável sem uma sessão remota. Foi extraído para `ProjectSendFailureRow(problem, onRetry)` e o novo `ProjectSendFailureRowTest` prova tag, texto com e sem detalhe, piso de 48 dp do Retry e o callback.
10. **S25 — o pill "Jump to latest" realmente chega?** O teste só provava o callback. Novo caso em `ChatJumpTest` com 200 mensagens: rola ao topo, clica no pill e exige "message 200" **exibida**.

---

## 4. O que foi corrigido nesta sessão

### 4.1 Código de produção

- `ui/CardViews.kt` — `ChatAct.SENDING` no toque da folha.
- `agent/AgentRuntime.kt` — `startBranch(source)` + liquidação do toque em `launchTurn` por `Branch.outcome` (`:943`).
- `ui/screens/ApprovalCard.kt:331` — `chat_your_agent` no lugar do literal.
- `ui/screens/Chat.kt` — piso de 48 dp em "Read it", "Try again" e retry do compositor.
- `ui/screens/ProjectChat.kt` — `ProjectSendFailureRow` extraído e reutilizado no `bottomBar`.

### 4.2 Testes

- Ajustados: `TargetSizeTest`, `CalendarBehaviourTest`, `FocusValidationTest`, `FormRotationTest`, `InboxStateTest`, `HomeBlocksTest`, `AppRoutesTest`, `ShellWiringGuardTest`, `ChatJumpTest`.
- Novo: `ProjectSendFailureRowTest`.
- Todo teste novo/alterado foi executado em lote direcionado antes da suíte completa; o único que falhou na primeira tentativa foi o de rotação de rotina (dois nós "Morning brief" na árvore), corrigido no seletor e reexecutado verde.

### 4.3 Validação

- `:app:testDebugUnitTest` — 4.465 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados. Os 9 testes a mais são os desta passada. A primeira execução da suíte foi abortada por uma violação de acesso do JVM de teste do Windows (`NTSTATUS 0xC0000005`), sem teste nomeado associado; a reexecução completou com o baseline e apenas ele.
- `:app:assembleDebug` — BUILD SUCCESSFUL (62 tarefas, 4 executadas).
- `python scripts/check-translations.py --quiet` — `54 locale folder(s) checked, 0 problem(s)`.
- `python tools/translation-fill.py --check` — 3.099 chaves, 54 pastas, `0 key(s) missing`.
- `python scripts/test_check_translations.py` — 15 testes, OK.

---

## 5. O que ficou em aberto (documentado, não lacuna de requisito)

1. **Passo 31 pela R1 declarada.** Sem campo nativo/`commitContent`: o compositor é `BasicTextField` com seleção, menção, foco e IME-Send, e trocá-lo por `EditText` não se verifica sem um IME real (o próprio gate do plano, `ImageCommitDeviceTest`, é de aparelho). A linha condicional de colar envia, e a fricção está em `docs/features.md:80`.
2. **Revisão humana das imagens Roborazzi** (`ScreensTest`, `Screens360Test`, `CalendarShotsTest`): a suíte prova contagens e que os arquivos são gravados; não prova que a imagem está visualmente certa.
3. **Fiação de `MainActivity` de ponta a ponta.** `PlanWiringGuardTest`, `ShellWiringGuardTest` e os testes de tela cobrem o contrato por código; um teste de atividade real (com a navegação e o grafo completos) continua sendo passo de aparelho.
4. **Home commitment usa spinner compacto e cartão de falha próprios** (`Home.kt:493-525`) em vez de `LoadingState`/`ErrorState`. O comportamento exigido (não dizer "nada hoje" antes de ler; oferecer retry na falha) está implementado e provado; o componente compartilhado não caberia na faixa sem mudar o desenho. Desvio registrado.
5. **`rememberLoaded` mantido em Focus/Places/Inbox/Habits/Routines.** O plano sugeria `rememberLoad` "onde ausência e falha diferem"; nessas telas a leitura é local e não há ramo de ausência distinto. People e wiki usam `rememberLoad`. Desvio registrado.
6. **Assinatura de `onStepProposal`**: o plano escrevia `(String)->Unit`; o código usa `(ActSource)->Unit` para atribuir o toque e inserir a linha de escolha. Comportamento equivalente e mais forte.
7. **Semântica da célula do calendário com contagem zero**: o plano escrevia sempre `"<longDate>, <count> things"`; o código omite o sufixo quando não há nada. Decisão de leitura; `CalendarAgendaTest` cobre o caso com contagem.
8. **Truncamento da agenda**: o teto de 30 linhas pode cortar um dia ao meio (badge 7, três linhas). O teto é requisito; um "mais" explícito não estava no passo. Registrado.
9. **Provas que o Robolectric não sustenta**: o clique em Save do `FileCard` depende do `MediaStore` (o teste existente prova o `meta.saved` persistido); a semântica de seleção do "Select text" não é observável de forma estável na JVM; as closures de undo vivem em `MainActivity` e os testes as exercitam pelo DAO/`DataOps`. Registrado.
10. **Código sem chamador**: `routineSlots` (`CalendarPlan.kt:106-119`), `Habit.at` e o `now` threaded de `CalendarPlan` não são lidos em produção. Não muda comportamento; candidato a limpeza fora deste lote.
11. **`ModifierRoutesTest`** citado na linha 315 do plano não existe neste repositório (dependência de outro plano); o gesto do calendário é coberto por `CalendarSwipeTest`.
12. **Inglês fora da lista do passo 29** (Activity log, fallbacks do `AgentRuntime`), **decisão 17 do §3** e **check (a) do gate restrito a pt-BR/pt-PT** permanecem como nas passadas 8–10.
