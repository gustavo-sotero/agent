# Plan: UI/UX audit remediation (calendar, card buttons, destructive actions, navigation, facilitation)

- **Status:** CONCLUÍDO (verificação final fria, 2026-12-14) — os 33 passos existem e foram atendidos; 17 critérios de aceitação, 18 regras de negócio e 5 Review Focus re-verificados; as auditorias frias foram encerradas e o plano só reabre com defeito reproduzível contra esta spec (resíduos de prova/fora de escopo no `TODO.md`). Laudo da verificação final: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-16.md`. **Histórico da passada 2 (2026-12-07):** waves 1–4 landed, wave 5 in part, part D landed. **Audit pass 2 (cold, 2026-12-07):** steps 1–24, 26 (code), 27, 29, 30, 32 and 33 verified against the code; **step 25 implemented in that pass** (the drawn slice grows for "Show older"/"Earlier", the reader keeps their place, and the search states its range with a DAO-backed "search the whole chat"). Five gaps closed in the same pass: the month-arrow test asserted nothing, the completed-task filter had no test, `topLevelOf` mapped `miniapp/` to a row that is never drawn, the Home commitment strip said "nothing today" before reading, and the routine editor lost its draft on rotation. **Step 31 is closed by its own R1**: the conditional clipboard row ships, the friction and its cause are recorded in `docs/features.md:80`, and the native field was left unbuilt because a `TextFieldValue` composer (selection, mention cursor, focus, IME-Send) rewritten onto an `EditText` cannot be verified without a real IME on a device — the plan's own acceptance gate (`ImageCommitDeviceTest`). **Step 28's** habit-card tap and long-press land (`ui/screens/Habits.kt:271-295`), though pass 3 found the unification only partial (below); what remains there is also reviewing the re-recorded `ScreensTest`/`Screens360Test` images, which is a human step. **23** ("state survives an empty-stack recovery") cannot assert what it says: the stack being empty disposes the `NavHost` (`MainActivity.kt:969-977`), and pass 3 withdrew the case instead of writing a test that lies — **superseded by pass 7:** the `NavHost` now stays composed under the overlay and `ShellWiringGuardTest` pins that structure; **26** (`FormRotationTest`) was written in pass 3 on `StateRestorationTester`, the repo's own path for a config change (`BackAndInsetsTest.kt:64`).
- **Date:** 2026-12-07
- **Audit pass 3 (cold, 2026-12-07):** every step re-derived from the code alone, without the implementation notes. Steps 1–22, 25, 27 and 30–33 hold as pass 2 recorded them; four gaps were found and closed in this pass. (1) A rotation still closed every open sheet and took the draft with it: `PageEditor` used `remember`, and Memory's `adding`, Routines' `editing`, Habits' `adding`/`template`/`editing`/`detail` and Places' four sheet states held entities in `remember`, so the saveable fields died with the sheet — all are `rememberSaveable` identities now (`Routines.kt`, `Habits.kt`, `Places.kt`, `Memory.kt`), and `FormRotationTest` proves it on three of them. (2) The regenerate row was tappable when it had nothing to act on. (3) The Home commitment strip answered a *failed* calendar read with "Plan my day" instead of offering the read again, which is what step 13 asked for. (4) `PlanSheetHost` was composed only on Home and Tasks, so "Plan this day" from the calendar set a state nobody drew until the user happened to open Home. Two residues of steps 28/29 were closed as well: Places' empty state was a loose `Text` (`Places.kt:144` now uses `EmptyState`) and Activity's five filters were 32 dp `FilterChip`s, so they share one pill at `MinTarget` now. Three step-level divergences stay open on purpose: **step 28** ships the habit card's one tap but not its one gesture everywhere (a multi-step day's tap counts up, the week card has no long press, Habits keeps three add affordances and Lists two) — **since closed, see pass 6:** the week card has the same tap and long press (`ui/screens/Habits.kt:333-360`) and Habits/Lists add through one FAB; **step 29** gives the habit week grid a spoken day/state now but still builds helper labels in English outside composition (`Helpers.spanLabel`, called from `HelperLive.lostBecause`, which has no `Context` and whose whole sentence is English — localising it is a signature change, not a string swap), and **step 23**'s "a screen's counter survives the recovery" case is withdrawn: the `NavHost` is disposed while the stack is empty (`MainActivity.kt:969-977`), so nothing inside it can survive (superseded by pass 7: the `NavHost` is retained and the structure is now guarded), and what `ShellTest` asserts is the property that does hold — the recovery lands on chat, with one entry, and the drawer is reachable. Step 26's `FormRotationTest` runs on `StateRestorationTester`, the repo's own path for a config change (`BackAndInsetsTest.kt:64`), because the suite has no test Activity and a compose rule's `setContent` does not survive `recreate()`.
- **Audit pass 4 (cold, 2026-12-07):** all 33 steps re-derived from the code in a fresh session, with each step's test inspected for whether it can fail. Nineteen gaps were found and closed. Loading no longer lies: the wiki page drew "Not found" above its spinner and read the page twice, so a fast second read could show the gone branch — it now takes one `rememberLoad`, draws the neutral title while reading, and offers `ErrorState` with a retry on failure; Places gates its empty state on the first Room emission, not only on the capability read; Inbox hid neither its "0 items" count nor its bare `Text` while loading; the project chat passed `stringResource(proj_send_failed)` with no argument, printing a literal `%1$s`; a send failure away from the chat now names the chat (`chat_send_failed_named`); and the Home commitment read caught its own cancellation and reported a failed calendar. Chat history anchors on the first drawn row rather than on a history-only row, the partial-search banner appears only when older messages are actually hidden, the openui asset no longer promises that a button without an action sends its label (it did not — `ActionButton` draws it inert), and Memory's filters became the shared single-choice pills. The calendar's agenda clamps to 14 days in the engine (business rule 10, previously only at the call site), the "week" screenshot rendered the month because the toggle was clicked on a frozen clock — both images were byte-identical — and the week view had no test at all; `CalendarWeekTest` now proves 7 cells, week arrows, the swipe guard and the jump dialog, and the four calendar images differ. The tautological `aRoutineIsNeverListed` (empty in, empty out) became the agenda's 14-day cap, the date fallback is asserted through `fallbackPattern`, `CalendarAgendaTest` proves the task and habit rows open their screens and a done habit says done, and `Approvals`/`Calendar` sheet state survives rotation. The remote question path, which the plan left on its own contract, had no guard and no test: a second tap re-wrote `meta.answer` and re-sent the RPC. `RemoteSession.claimAnswer` now holds a `Mutex`, refuses an already-answered row, and `RemoteAnswerTest` pins it; the first tap still records and the failure path still clears the answer so a retry works. Four test-only failures introduced by these edits (`CalendarAgendaTest`'s three "Stretch" rows, `ChatSearchTest`'s helper not passing `olderHidden`, `ShellTest`'s back-stack count, which now counts chat entries because the graph entry returns) were fixed. The Spanish `calendar_empty_day_line` still said "rutinas"; it names tasks and habits now. **Remaining open after pass 4:** step 29's helper labels built in English outside composition (`Helpers.spanLabel`/`HelperLive.lostBecause`, a signature change rather than a string swap), the native composer field of step 31 (its declared R1 fallback ships, friction at `docs/features.md:80`), the human review of the re-recorded screenshots, and a human diff review of `values-pt-rBR/strings_screens.xml` and `values-pt-rPT/strings_screens.xml`, which had to be rebuilt from the packaged resources after a PowerShell rewrite double-encoded them and a `git checkout` dropped their uncommitted keys (the gates are green; the two files' ordering may differ from the pre-incident state). **Final validation:** `:app:testDebugUnitTest` 4397 tests, 15 failures (exactly the Windows baseline: `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7), `:app:assembleDebug` BUILD SUCCESSFUL, and both translation gates exit 0. The full laudo is `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-4.md`.
- **Audit pass 5 (2026-12-08), blockers resolved:** the two declared residues of pass 4 were closed. **Step 29 is complete**: `spanLabel` takes `Resources`, and `HelperLive.lostBecause`/`reapPlan`/`reconciled`/`dismissed` take it too, so a helper's "lost" sentence is built in the phone's language at the moment it is written into `endReason` instead of being fixed English; rendering goes through `lostLine(h)` with `LocalContext` (`ui/Helpers.kt`, `ui/HelperLive.kt`), six keys (`helpers_lost_queued`, `helpers_lost_not_listed`, `helpers_lost_no_word_from`, `helpers_lost_nothing`, `helpers_lost_owner_gone`, `helpers_dismissed_here`) landed in `values/`, pt-BR and pt-PT and reached the other 52 folders through `tools/translation-fill.py`, and `StaleHelpersTest` runs on Robolectric to have `Resources` (14 tests green). **The two Portuguese files I damaged are proven faithful**, not merely gate-green: for both `values-pt-rBR` and `values-pt-rPT`, every one of the 3.086 ids of the compiled folder is present with an identical value, all 686 `strings_screens` resources have a Portuguese value somewhere in the folder, no key committed at `HEAD` was lost (459 checked; the 62 changed values are the batch's own translations, sampled and correct), per-quantity plural specifiers match, the files decode as UTF-8 with no `U+FFFD` and no mojibake marker, and no name is duplicated — only key order differs, which aapt and the gate do not read. Fifteen test-only failures from pass 4 stayed fixed. **Final validation after pass 5:** `:app:testDebugUnitTest` 4397 tests, 15 failures (exactly the Windows baseline), `:app:assembleDebug` BUILD SUCCESSFUL, `check-translations.py --quiet` 54 folders/0 problems, `translation-fill.py --check` 0 missing. **Remaining open:** step 31's native field (declared R1 fallback ships; acceptance is device-only) and the owner's visual review of the re-recorded images.
- **Audit pass 6 (cold, 2026-12-08):** all 33 steps re-derived from the code in a fresh session — five parallel read missions plus a re-check of every claim, each test opened to see whether its assertion can fail — and twelve gaps found and closed. **Step 10:** regenerate asked nothing before deleting the very answer it regenerated (the guard counted replies below the *answer*, while the runtime deletes from the *question*); `Chat.kt` gained `questionBefore`, and `ChatActionsTest` proves the refusal before and the write after. **Step 9's own validation case** (a linked page asks, a local one just goes) had no test — and the local branch deleted *during composition*; the delete now happens from the click, and `MemoryScreenTest` proves both halves. **Step 28:** Habits and Lists still added through the header icon and now use `ExtendedFloatingActionButton` like Tasks, Routines, Memory and People (Places keeps the header icon); with the week card already sharing the tap and long press, **step 28 is satisfied**. **Step 20:** the calendar's swipe ran on a stale selection (`pointerInput` key now carries `selectedText`). **Step 29:** a day cell also fed its drawn number and badge into the spoken line (`clearAndSetSemantics`, `CalendarAgendaTest` fails on the merge) and a message in selection mode is announced as selected, so "Select text" is provable without Robolectric's magnifier NPE. **Step 25:** the whole-chat search treated `%`/`_` as wildcards (`chatSearchTerm` + `ESCAPE '\'`), could paint a slow term over a newer one, and the N-pill and "Send to …" were fixed English (`new_below_latest`/`_one`/`_many`, `chat_send_to`, 55 folders). **Step 13:** Focus history now uses `EmptyState` (`focus_empty_line`). Tests that could not fail were hardened: history growth strict (no `||`), the project sheet closed after "New conversation", regenerate `assertIsNotEnabled`, Home's add button above the digest by bounds, the attach sheet's order by bounds, and `FormRotationTest` now covers all five forms (place and trigger were missing). **Step 23's extra case stays withdrawn** for the reason above. Open after this pass: step 31's declared R1, the owner's visual review of the re-recorded images, decisão #17 (spec §3) (not-due habits on Today, which has no owning step), and English outside step 29's list (`ApprovalCard.kt`'s "You asked for this at …", Activity log lines, `AgentRuntime` fallbacks). **Final validation:** `:app:testDebugUnitTest` 4403 tests, 15 failures (exactly the Windows baseline — 15, not the 18 this header recorded; `NeedSwipeTest` no longer fails), `:app:assembleDebug` BUILD SUCCESSFUL, `check-translations.py --quiet` 54 folders/0 problems, `--only values-pt-rBR`/`-rPT` ok, `translation-fill.py --check` 0 missing. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-6.md`.
- **Audit pass 7 (cold, 2026-12-08):** the 33 steps re-derived again in a fresh session, with six parallel read missions (steps 1–5, 6–11/15/16/33, 12–14/22–25, 17–21, 26–32 and cross-cutting) and every cited test opened to see whether it can fail; eighteen gaps found and closed, plus one load-sensitive test wait raised to 60 s. **Step 3:** a `FollowUpBlock` drawn inside an ask card sent instead of answering — it now consults `LocalOpenUiPick`, and two new `OpenUiButtonsAndPromptTest` cases prove the pick and non-pick paths. **Prompt source:** `tools/gen-agent-prompt.mjs` lacked the one-tap rule, so regenerating the asset would have dropped it; the rule is in the generator now. **Step 15:** the project chat could say a send failure twice; `showsListProblem` suppresses the list copy and the pinned row has a test. **Step 20/19:** tapping a leading/trailing cell moved the selection without moving the month subtitle (fixed), and the jump dialog had no test that the chosen day is selected — `CalendarWeekTest` now clicks the merged date node, confirms and checks the selected cell and the agenda. **Step 17:** `routineSlots` had only the interval branch tested; six cases now cover daily, nightly, boundaries, disabled/invalid and weekly. **Step 25:** `ChatSearchEscapeTest` proves against Room that `%`, `_` and `\` are literal, that only `user/agent/report` are searched and that the limit cuts by order. **Step 13:** `LoadingFirstFrameTest` now proves Inbox hides its count and Places waits for the stored read, not only the capability. **Step 22:** the Activity drawer button has a test. **Step 32:** the attach sheet's full order (Document before Recordings, Paste only with a picture) and the long press leaving it closed are asserted. **Step 28:** the week card's tap and long press and the seven spoken days are tested; an add button inside the empty state was tried and reverted because it duplicated the FAB (one place to add), which `FormRotationTest` caught as two “New routine” nodes. **Step 29:** the chat reply buttons moved from 44 dp to `MinTarget`. **Step 30:** the translation gate gained the cases for its strict one-word pt rule (14→15 tests). **Step 23:** the withdrawn counter case is replaced by `ShellWiringGuardTest`, a source guard that fails if the `NavHost` moves back into the empty-stack branch or is remounted by the recovery; the impossible case stays withdrawn for the correct reason (an empty stack has no live destination). Also corrected in this document: the Windows baseline is 15 failures in four classes (not 18/5 — `NeedSwipeTest` passes), and `ImageCommitTest`/`ImageCommitDeviceTest` are marked as not built because step 31 ships its R1 fallback. Open after this pass: step 31's R1, the owner's visual review of the recorded images, decisão #17 (spec §3), English outside step 29's list, `MainActivity` wiring that only a device can exercise end to end, and the frozen `now` of the calendar. **Final validation:** `:app:testDebugUnitTest` 4,436 tests, 15 failures (the Windows baseline only: `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; no new failing class), `:app:assembleDebug` BUILD SUCCESSFUL, `check-translations.py --quiet` 54 folders/0 problems, `--only values-pt-rBR`/`-rPT` ok, `translation-fill.py --check` 0 missing, `scripts/test_check_translations.py` 15 tests OK. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-8.md`.

- **Passada 8 (fria, 2026-12-09).** Sessão nova, sem contexto das anteriores; os 33 passos foram re-derivados do código em cinco missões de leitura paralelas, cada uma obrigada a citar `arquivo:linha` e a abrir os testes nomeados para decidir se a asserção pode falhar. Nenhum requisito está ausente. Fechadas **14 lacunas**, entre elas a que a passada 7 deixou aberta: o **Review Focus 3** — o calendário congelava `now` em `remember` e uma tela aberta durante a meia-noite continuava chamando ontem de hoje. Agora `CalendarPlan.millisUntilDayChange` (`calendar/CalendarPlan.kt:59`) mede a próxima meia-noite local (DST incluído), `CalendarScreen(clock:)` dorme até ela e relê o relógio, e um observador de `ON_RESUME` cobre o doze (`ui/screens/Calendar.kt:108-130`, incluindo a regra 9: o mês deriva da seleção). Provam: `calendar/CalendarPlanTest` (quatro casos) e `CalendarBehaviourTest.aScreenLeftOpenAcrossMidnightMovesToTheNewDayByItself` (relógio falso, janeiro → fevereiro, janeiro some). As demais: estado do toque durável no runtime (`AgentRuntime.kt:697-759`, aviso `chat_tap_failed`, sem linha "You chose:" órfã), chat de projeto com **uma** superfície de falha (`ProjectChat.kt:257-258`), edição sem mudança não abre a confirmação destrutiva, busca pelas correspondências **mais novas** com aviso de "mais" vindo do store (`Db.kt`, `Chat.kt:343,954-956`), carregamento real da tela de Notificações (`MainActivity.kt:1065-1073`), `applyPlan` no dia da prévia (`:797`), e o "adicionar" único em Lists/Habits. **Validação final:** `:app:testDebugUnitTest` 4.443 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), `:app:assembleDebug` BUILD SUCCESSFUL, `check-translations.py --quiet` 54/0, `translation-fill.py --check` 0 missing, `scripts/test_check_translations.py` 15 OK. Ressalvas documentadas: o check (a) do gate fica restrito a pt-BR/pt-PT por extenso (aplicado aos 52 locales que enviam inglês por decisão 8 daria **5.018 problemas**, escondendo os vazamentos que ele existe para achar), a folha de cartão marca o toque como enviado no ato e a proposta de passos usa envio silencioso — decisões registradas, não lacunas. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-9.md`.
- **Passada 9 (fria, 2026-12-09).** Sessão nova, sem contexto das anteriores; os 33 passos foram re-derivados do código em cinco missões de leitura paralelas, cada uma obrigada a citar `arquivo:linha` e a abrir os testes nomeados para decidir se a asserção pode falhar. Nenhum requisito está ausente. Fechadas **20 lacunas**: 3 de comportamento e 17 de prova. A de comportamento mais antiga era a **decisão 9/17 do §3** (a que as passadas 6–8 registraram como “sem passo dono”): hábitos fora do dia sumiam da aba Today, e a spec C.10 (`docs/ui-ux-audit-2026-12-07.md:533-547`) descreve isso como defeito — agora `offToday` (`Habits.kt:125`) os mantém visíveis, esmaecidos (`alpha(0.55f)`) e clicáveis sob o cabeçalho “Not today”, com `HabitsBehaviourTest.aHabitNotDueTodayStaysOnTodayAndCanBeMarked`. As outras duas: o cartão de hábito da aba Today não nomeava seus gestos para o TalkBack (`Habits.kt:345-346`, rótulos nos dois cartões) e a linha de lista do OpenUI ficava com ~32 dp (`OpenUiView.kt:592`, piso de 48 dp, `OpenUiListGuardTest.aListRowIsAtLeastFortyEightDpTall`). As 17 de prova incluem o WeekCard que nunca era desenhado (`startTab = 1`), a célula selecionada após a seta (`CalendarBehaviourTest`), o swipe depois de escolher outro dia (`CalendarSwipeTest`), “Plan this day” no dia escolhido (`CalendarAgendaTest`), a faixa 5–120 do Focus (`FocusValidationTest`, novo), as asserções que não podiam falhar em `ChoiceLineTest`/`ChatActionsTest`/`CardSheetTapTest`/`StepProposalKeepsAttachmentsTest`, a notícia única do duplo toque (`QuestionDoubleTapTest`), o `contentDescription` do Stop, a linha de posição do histórico, o aviso “parcial” ausente com o chat inteiro carregado, as 18 linhas do drawer e a fiação de `MainActivity` (novo `PlanWiringGuardTest`, que também fixa a ordem da folha de anexo). **Validação final:** `:app:testDebugUnitTest` 4.456 testes, 15 falhas (só o baseline do Windows: `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), `check-translations.py --quiet` 54/0, `translation-fill.py --check` 0 missing. Mantidas as ressalvas da passada 8 (check (a) restrito a pt-BR/pt-PT; folha de cartão marca o toque no ato; proposta de passos usa envio silencioso) e o passo 31 pela R1. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-10.md`.
- **Passada 10 (fria, 2026-12-09).** Sessão nova, sem contexto das anteriores; os 33 passos re-derivados do código em cinco missões de leitura paralelas, cada achado re-verificado no código e cada teste nomeado aberto para decidir se a asserção pode falhar. Nenhum requisito ausente. Fechadas **14 lacunas**: 4 de comportamento e 10 de prova. Comportamento: a folha de cartão marcava o toque como enviado no ato (`CardViews.kt`, agora `ChatAct.SENDING`); o runtime aceitava o toque do cartão antes de o branch terminar (`AgentRuntime.kt:943`, agora liquida por `Branch.outcome`, então um turno falhado não deixa "You chose:" órfã); `ApprovalCard.kt:331` montava "Your agent" em inglês fixo (agora `chat_your_agent`); e "Read it", "Try again" e o retry do compositor (`Chat.kt:1176,1183,2167`) ficavam abaixo de 48 dp (agora `MinTarget`). Prova: `TargetSizeTest` mede os botões de resposta do chat de projeto; `CalendarBehaviourTest` prova o `ON_RESUME` do calendário; `FocusValidationTest` prova 5/120 inclusivos; `FormRotationTest` prova tipo e horário do rascunho de rotina; `InboxStateTest` prova a descrição do estado Done; `HomeBlocksTest` prova o adicionar da Home a 844 dp; `AppRoutesTest` fixa `person/`→People e `notifications`; `ShellWiringGuardTest` recusa `key(` antes do `NavHost`; o `Row` de falha do chat de projeto foi extraído (`ProjectSendFailureRow`, novo `ProjectSendFailureRowTest`); e `ChatJumpTest` prova que o pill "Jump to latest" traz a mensagem mais nova para a tela. **Validação final:** `:app:testDebugUnitTest` 4.465 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL; `check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 missing; `scripts/test_check_translations.py` 15 OK. Ressalvas mantidas e ampliadas em §5 do laudo: passo 31 pela R1, revisão humana das imagens, fiação de `MainActivity` de ponta a ponta, o spinner compacto da Home em vez de `LoadingState`, `rememberLoaded` nas leituras locais, truncamento da agenda e provas que o Robolectric não sustenta. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-11.md`.
- **Passada 11 (fria, 2026-12-09).** Sessão nova, sem contexto das anteriores; os 33 passos re-derivados do código em cinco missões de leitura paralelas, cada achado reconferido e cada teste nomeado aberto para decidir se a asserção pode falhar. Nenhum requisito ausente. Fechadas **21 lacunas**: 17 de comportamento/higiene e 4 de prova. As de comportamento: o acerto do toque em `NonCancellable` (um `stop()` cancelava a escrita e deixava o botão em `sending`); `sending` gravado no enfileiramento e segundo toque recusado por `tapsQueued` (a ponte da tela libera em 6 s); no modo pareado o toque vai para `linked.db` (`tapRows`/`setTapState`) e `sent` é monotônico; `STALE_SENDING_MS` 30 → 50 min (teto real do turno: 45); `recordAnswer` avisa quando não gravou (`chat_answer_failed`); a confirmação de editar/regenerar conta as respostas apagadas (`chat_replace_turn_count`); Undos de hábito recusam quando a linha mudou (`ui_undo_conflict`); Places não diz “nenhum acionador” enquanto lê; a agenda volta ao dia tocado; `planDate` sobrevive à rotação; a pílula de novas mensagens vai ao último item real; “mais 50” só com uma correspondência a mais de fato; o rótulo falado do cartão de hábito diz o gesto; follow-ups, chips de fonte e célula do calendário cumprem 48 dp (a célula por `minimumInteractiveComponentSize`, medida a 360 dp); a mesma foto entra uma vez (SHA-1 + `addPhoto`); sete frases em inglês no pt-BR/pt-PT traduzidas e a allowlist virou por locale; dez `values-night/strings*.xml` duplicados apagados; `docs/features.md` com os três fatos que faltavam. As de prova: `deleteTurn`/`restoreTurn` com linha de escolha, a guarda do pick com alvo real, o carregamento dos acionadores em Places, a foto única, o reposicionamento da agenda, os limites de toque da célula, os dois casos da linha de “mais” e a contagem na confirmação. **Validação final:** `:app:testDebugUnitTest` 4.472 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL; `check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 missing; `test_check_translations.py` 15 OK. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-12.md`.
- **Passada 12 (fria, 2026-12-09).** Sessão nova, sem contexto das anteriores; os 33 passos re-derivados do código em cinco missões de leitura paralelas, cada achado reconferido e cada teste nomeado aberto para decidir se a asserção pode falhar. Nenhum requisito ausente. Fechadas **14 lacunas**: 3 de comportamento, 1 de documento e 10 de prova. Comportamento: um toque que abria ramo (correção/adição) podia ficar “enviando” por até 50 min após **Stop**, porque o acerto corria fora do `finally` e a escrita numa corrotina cancelada não chega ao Room (agora `AgentRuntime.kt:976-990`, acerto no `finally` com `NonCancellable` e `cancelled`; mesmo tratamento no ACK); no tablet, uma página de memória de computador pareado era apagada num toque, sem confirmação nem desfazer (`MemoryTwoPane` agora recebe `linked` e repassa a `WikiPageScreen`); e no modo pareado a busca do chat e o “salvo” liam/escreviam `g.db` em vez de `dataDb`. Documento: §5.1 alinhado ao código (50 min, com o motivo — o teto do turno é 45). Prova: `ChatActTest` (teto > 45 min); `OpenUiButtonsAndPromptTest` (follow-up chama `pick`, mede 48 dp; toque falho diz “tocar para tentar de novo” e aceita novo toque); `BranchTapStopTest` (ramo parado deixa o botão em `FAILED` e nenhuma linha de escolha); `MemoryScreenTest` (pareado pede confirmação); `DrawerScrollTest` (arrasto rola e não fecha — Revisão 2); `PlanWiringGuardTest` (Home aponta para cada tela, calendário só com hábitos ativos e o dia pedido, “Nova conversa” chama `startNewChat`); `CalendarPlanTest` (dia de 25 h); `CalendarAgendaTest` (pausa não vira feito; dia vazio explica); `ChatHeaderAndComposerTest` (Colar é a última linha com foto no clipboard); `ReplyNotificationTest` (o turno sem chave pede a frase certa ao telefone por uma ponte gravada, e não pela gaveta de notificações, cujo id é um só na suíte inteira e já aparecia trocado em execuções longas). **Validação final:** `:app:testDebugUnitTest` 4.486 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL; `check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 missing; `test_check_translations.py` 15 OK. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-13.md`.
- **Passada 13 (fria, 2026-12-10).** Sessão nova, sem contexto das anteriores; os 33 passos re-derivados do código em cinco missões de leitura paralelas, cada achado reconferido no código e cada teste nomeado aberto para decidir se a asserção pode falhar. Nenhum requisito ausente. Fechadas **33 de 35 lacunas** (12 de comportamento/higiene e 23 de prova). Comportamento: um Stop antes do turno deixava o botão “enviando” para sempre (agora `runTurn` liquida no `finally` com `NonCancellable` e um único `accepted`); uma escrita “enviando” atrasada reabria um botão já falhado (`send()` captura um `at`, `setTapState` recusa carimbo mais antigo nas duas pontas); toque aceito sem estado gravado deixava linha “Você escolheu” órfã (insere só se o `SENT` deu certo); toques mortos repetidos empilhavam o mesmo aviso (`AppNotice.sayOnce`); a volta da semana para o mês descartava o dia tocado (volta por `selected`); o cartão de meta listava concluídas (decisão 15, o progresso continua contando); a semântica da célula do calendário engolia o selo de contagem (número e selo limpam a própria fala; o selo ganhou `testTag`); a aprovação falha no assistente dizia inglês fixo (`Approval.FAILED` → `chat_approval_failed`); os círculos de dia da rotina tinham ~39 dp (`FlowRow` de 48 dp); toda bolha nascia em modo de seleção (`selecting` default `false`); a allowlist de tradução escondia vazamentos (3.140 linhas `night` mortas e as duas linhas `*` de frase inteira removidas, 21 linhas por locale no lugar); e três citações do plano estavam erradas (`AgentRuntime.kt:513` → `:524`, `helpers_under_a_minute` → `ui_under_a_minute`, 54 pastas de locale) — corrigidas no plano, `AGENTS.md` e `CORE.md`. Provas endurecidas: o guarda de fiação passou a exigir `ChatRoute` na recuperação; Inbox conta os três chips; o primeiro quadro prova a **ausência** do texto de vazio; o pill de mensagens novas pula a linha de trabalho; `AssistApprovalFailureTest` e `DestructiveUndoWiringTest` (novos) cobrem a frase da aprovação falha e os 13 sítios de exclusão restaurável; tamanho de alvo dos dias da rotina; um só lugar de adicionar; seletor e clipboard do mesmo `importImage`+`addPhoto`; o gerador do prompt ainda carrega a regra de um toque; toque longo na bolha do agente; edição vazia; deduplicação da linha de escolha; aviso único do toque morto; âncora e teto da agenda; `openPlan(d)`; cartão de meta; e o selo de contagem do dia. Um teste de `CalendarWeekTest` passava por sorte de coordenada no seletor de data e foi reescrito para clicar na célula do próprio diálogo. **Validação final:** `:app:testDebugUnitTest` 4.500 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL; `check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 missing; `test_check_translations.py` 15 OK. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-14.md`.
- **Passada 14 (fria, 2026-12-10).** Sessão nova, sem contexto das anteriores; os 33 passos re-derivados do código em cinco missões de leitura paralelas, cada achado reconferido no código e cada teste nomeado aberto para decidir se a asserção pode falhar. Nenhum requisito de comportamento ausente. Fechadas **6 lacunas**: 2 de comportamento, 1 de higiene de tradução e 3 de prova. Comportamento: a folha de cartão gravava `SENDING` com alvo `-1` e nenhum turno para liquidar, então o botão virava `FAILED` aos 50 min e voltava a aceitar toque (agora grava `SENT` depois de `onAct`, quando a fila aceita o toque); o swipe do calendário ficava com o `selected` capturado antes da meia-noite quando nenhum dia fora tocado (`pointerInput` agora leva `selected`, não `selectedText`). Higiene: `chat_opened_sign_in` seguia publicada em 55 pastas sem nenhum emissor, e `LabelTruthTest` afirmava sua ausência (string removida; o teste afirma `chat_answered`). Prova: o fallback de `DateText` virou `applyFallback(skeleton, raw)` e o teste formata uma data com o padrão devolvido em vez de comparar a constante do mapa; `QuestionDoubleTapTest` limpa `AppNotice` no `@Before`; o caso de rotação da rotina escolhe o template **Bank watch** (email + busca do Gmail) em vez de comparar `07:00`/`daily` com o rascunho em branco; e um caso novo prova o swipe depois da meia-noite (31/01 23:59:59 → 01/02 00:00:01, fecha janeiro e pousa em março). Documento: corrigidos nove pontos do plano — o "ou o 1º" da regra 9/§6 (o código só clampa), `say` → `sayOnce` no passo 5, a assinatura `((ActSource) -> Unit)?` do passo 6, o timer do passo 8 (ignora o booleano e limpa o próprio id), `EditMessageTest`/`ResendTest` → `ChatActionsTest` no passo 10, "53" → **52** locales no passo 30 e na decisão 8, o bloco **Shipped (R1)** do passo 31, a divergência aceita do calendário em §9 e o comentário do gate (checagem estrita só pt-BR/pt-PT); `TODO.md` e o bloco de estado do relatório de auditoria apontam a passada 14. A segunda conferência (outro leitor, contexto limpo) ampliou "53" → **52** para seis ocorrências (linhas 93/148/688 além da decisão 8 e do passo 30), reescreveu a ordem do passo 7 (`fn` e depois `SENT`) e a chave do passo 20 (`monthStep` + `pointerInput(week, monthText, anchorText, selected)`), e marcou como **Registro histórico** a seção de 2026-12-07 do relatório de auditoria. **Validação final:** `:app:testDebugUnitTest` 4.501 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL; `check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 missing; `test_check_translations.py` 15 OK. Schema segue 12. Laudo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-15.md`.
- **Scope:** Implement every finding of `docs/ui-ux-audit-2026-12-07.md` (waves 1–5 plus part D) as one sequenced batch, from stopping accidental double execution and silent data loss up to the calendar rewrite, navigation reachability and translation.

> **For agentic workers:** REQUIRED SUB-SKILL: use `implement-spec`. Work the steps in order; each step ends with the validation named under it. Do not start a later wave before the earlier one is green — wave 1 stops harm and the rest builds on it.

**Goal:** Make the agent's UI stop lying and stop hiding: a card button fires once and still says what it did, deletions can be undone, loading never reads as empty, the calendar shows what the day holds, every screen is reachable, and the composer keeps its one-gesture promise without gaining a single fixed control.

**Architecture:** Four independent layers are touched, in this order: (1) *chat item state* — per-button tap state moves from `remember` into the `ChatItem.meta` JSON (no schema change), and the runtime's question/turn path learns to write only on an accepted turn; (2) *destructive actions* — one contract (undo queue + confirmation only where restore is impossible) with the repairs already exposed by M7 (`FocusActions.abandon`, `InboxActions.unsnooze`, `Routines.runNow`) reused; (3) *calendar* — `CalendarPlan` becomes task+habit only and gains a compact-grid projection, `CalendarScreen` becomes grid-as-selector over a continuous agenda; (4) *navigation and copy* — the existing drawer gains scroll and the missing routes, and the loading/translation work lands last because it touches every screen.

**Tech Stack:** Kotlin 2.2.10, Compose (BOM 2026.09.00, Material 3 1.5.0-alpha29), Room 2.7.0 (schema 12), Robolectric 4.16.1 + Roborazzi 1.75.0, Gradle 9.3.1.

**Spec:** `docs/ui-ux-audit-2026-12-07.md`

## Global Constraints

Every step inherits these verbatim.

- Every new user-visible string goes to `app/src/main/res/values/` **and** every translated locale, then `python scripts/check-translations.py --quiet` must exit 0 (`docs/plans/backlog-m2-m3-m5-m7-m8-m9-2026-12-06.md`, decision 22).
- A capability change updates the app's self-description in the same change: `agent/AgentRuntime.kt:524` (`systemPrompt`), `assist/LiveAssistCore.kt`, `voice/CallController.kt`, `assist/ScreenContext.kt:232`, `docs/features.md`, and — because this batch changes what a drawn button does — `app/src/main/assets/openui-prompt.txt` with `OpenUiButtonsAndPromptTest.thePromptSectionTeachesOnlyWhatTheAppDraws` extended to the new sentence.
- No new fixed control in the composer: the camera button was removed on purpose to keep the input clean (audit D.0.1). New affordances must be gesture (level 1), reorder/condition (level 2) or transient (level 3).
- Room schema stays `version = 12` (`data/Db.kt:660`). Per-item state lives in the `meta` JSON string; any real column needs a schema-13 migration plus JSON in `app/schemas/`.
- Roborazzi screenshots are recorded light and dark; a green run records nothing unless `roborazzi.test.record=true` (already set in `app/build.gradle.kts`).
- No project repos added in module builds (`settings.gradle.kts` sets `FAIL_ON_PROJECT_REPOS`); never edit `app/src/main/jniLibs/` or the runtime assets.
- Do not reverse a documented decision silently. Two from `docs/plans/chat-reliability-and-actions-2026-12-04.md` are reversed here **on purpose and listed in §3**: Delete keeps its 10-second undo (not a dialog), and long-press on a message bubble becomes the actions sheet (selection moves into it).
- Validation command for every behaviour step: `./gradlew testDebugUnitTest --tests "<class>"`. The Windows baseline classes are `HandoffTest`, `MachinesTest`, `RuntimePacksTest` and `ScreenSessionTest` (`TODO.md`); the baseline count moves with the environment — final run 2026-12-14: 14 failures (`HandoffTest` 3, `MachinesTest` 3, `RuntimePacksTest` 1, `ScreenSessionTest` 7), earlier passes recorded 15 (`MachinesTest` 4); `NeedSwipeTest` passes, so the older 18/5 figure is stale. Those failures are not regressions and any *new* failing class is.

## Decisions to veto

Each line is a `default — vetoable` row from §3. Say the sentence to flip it.

1. **Undo notice becomes a queue (max 3 live, 10 s each)** instead of a single slot — "keep the single notice slot."
2. **Editing or regenerating a message asks for confirmation before deleting the replies below it** — "delete first and offer undo, like Resolve."
3. **Long-press on a message bubble opens its actions sheet (Copy first), with "Select text" as an item** — "keep long-press on text selection and leave copy in the ⋯ menu", which reverses audit D.3 and keeps the 2026-12-04 default.
4. **"New conversation" in the chat menu creates the main chat directly; "Project chat…" becomes a second item** — "keep the project sheet in front of every new conversation."
5. **Attach sheet orders Photo first; long-press on the clip opens the camera directly** — "keep the sheet order and give the camera no gesture."
6. **Inbox gets an explicit state marker (new / snoozed / done) on each card, and "All" is dropped from the filter row** — "keep one merged All list."
7. **Completed tasks stop being appended under every task filter; a "Done" filter becomes the only place they appear** — "keep completed rows under every filter."
8. **Search says it only covers loaded messages, and offers "search the whole chat" as a second step** — "leave search silent about its range."
9. **Habits that are not due today stay visible (dimmed, tappable) on the habits Today tab** — "keep the Today tab showing only what is due."
10. **Focus, Places, Memory, Inbox, Habits and Routines show a loading line instead of an empty state for the first frame** — "keep the current empty-first rendering."
11. **A failed send that happens while the user left the chat posts a localized notification** — "keep send failures inside the composer only."
12. **`Eyebrow` rises from 11 sp to 12 sp and every interactive target is at least 48 dp** — "keep the 11 sp eyebrow and the current target sizes."
13. **The agenda lists the selected day plus the following days with content, capped at 30 entries over 14 days** — "show only the selected day."
14. **Month navigation gains a horizontal swipe and a "jump to date" sheet** — "keep the arrows only."
15. **Stop moves into the working line, which exists only while a turn runs** — "keep Stop where it is."
16. **An answer that arrives after its question stopped waiting is dropped with a notice and the card stays unanswered** — "record the answer on the card anyway."

## 1. Context

The audit (`docs/ui-ux-audit-2026-12-07.md`) is the spec and carries the full evidence set; this section restates only what the plan builds on.

**Chat cards are the surface where the app acts in the user's name, and their state is not persisted.** `ActionButton` keeps `sent` in `remember { mutableStateOf(false) }` (`ui/openui/OpenUiView.kt:425`), sets it only for `Action.ToAssistant` (`:422-423`) and replaces the label with `openui_sent` (`:437`, string at `values/strings_chat.xml:199`). `ListRow` (`:479-482`, label at `:500`) and `FollowUpBlock` (`:145-152`) have no guard at all. `Action.OpenUrl` failures are swallowed by `runCatching` with no branch (`:457`). A card button tap reaches the agent through `sendQuiet` (`agent/AgentRuntime.kt:673`), which deliberately writes no user row (`:831`) and prefixes the text with "[The user tapped a button on a card you drew…]" (`:836`). The question card is the counter-example the audit points at: it keeps the question and shows `chat_you_answered` from `meta.answer` (`ui/screens/Chat.kt:1493-1499`), but it rewrites `meta.answer` on every tap (`agent/AgentRuntime.kt:1126-1127`) while completing the pending turn once (`:1153`).

**Destructive actions have four different contracts.** Habit un-check and habit archive delete with no confirmation and no undo (`ui/screens/Habits.kt:270-277`, `:378-382`); list items delete outright (`ui/screens/Lists.kt:232-235`); tasks and lists confirm but cannot be undone; places, triggers, routines and memory delete with a 10-second undo. The undo lives in a single-slot notice (`ui/Sheets.kt:239,243,248`), so any second notice in those 10 s makes the first undo unlosable-but-unreachable.

**The calendar is a day picker, not an agenda.** `CalendarScreen(tasks, routines, weekStart, actions)` (`ui/screens/Calendar.kt:69-75`) draws a fixed six-week grid (`calendar/CalendarPlan.kt:41`) whose cells show the day number plus up to three 4 dp bars coloured only by `is CalendarEntry.Task` (`Calendar.kt:229-242`), with no text, no "+N" and no semantics. The panel below is a bare `LazyColumn` of the selected day with no date header (`:162-169`). Selection is `selectedText` falling back to today (`:81`, `:89`); the month arrows touch only `monthText` (`:116-133`), so after a month change the panel still lists today while no cell is highlighted (A.5). `now` is frozen in `remember` (`:77`) while `today` recomputes (`:90`). Eight calendar strings are `translatable="false"` with English text (`values/strings_screens.xml:135-142`).

**The app hides what it has.** The drawer content is a plain `Column` with no scroll (`ui/AppUi.kt:244-245`) holding 13 rows of 56 dp (`:302`), two section eyebrows and a header — about 930 dp against a 640–800 dp phone viewport, so Settings' row (`:283`) is unreachable. `TopLevelRoutes` (`:114-115`) omits `places`, `focus`, `inbox`, `people`, `notifications`; `topLevelOf` (`:122-132`) maps `person/` to `people` and everything else to itself, so no drawer row is highlighted there. Both routes exist and are reached today only from Home's bell and people strip (`MainActivity.kt:983`, `:1053`, `:1495`). Activity is in the set but renders `SubScreen(topLevel = false)` (`ui/screens/ActivityScreen.kt:66`), so its drawer button is replaced by a back arrow (`ui/Components.kt:278`). The whole `NavHost` sits inside `key(epoch)` (`MainActivity.kt:971-972`), so recovering an empty stack rebuilds every screen.

**Loading is indistinguishable from empty.** Focus renders `FocusUi(null, emptyList())` and shows "start a block" while the state is still null (`MainActivity.kt:1021`, `ui/screens/Focus.kt:232-235`); Places builds `PlaceEnvironment(loading = true)` and the screen never reads `loading` (`MainActivity.kt:1106-1108`, `ui/screens/Places.kt:121-128`); a memory page draws "not found" before the first read (`MainActivity.kt:1649`, `ui/screens/Memory.kt:425`); Home's calendar swallows read failures into an empty list (`MainActivity.kt:2393-2395`, `ui/screens/Home.kt:484-490`).

**Translation has two distinct failures.** 110 strings carry `translatable="false"` — 75 in `values/strings_screens.xml:104-178`, 35 in `values/strings_watch.xml:4-38`, and 1 in `values/wear.xml:4` — and 124 keys exist in `values-pt-rBR/` with the English value. The 110th is `android_wear_capabilities` (`values/wear.xml:4`), a `string-array` holding the watch capability token `agent_phone_relay`: it must stay untranslatable, so the batch removes **109** attributes, not 110. `scripts/check-translations.py` skips untranslatable keys by design and its English-left heuristic only fires on three or more English words (`scripts/check-translations.py:250`), so it reports "0 problema(s)" for both. `values-pt-rPT` carries the same 124 English values as pt-BR (`habits_frequency`, `habits_days`, `habits_off` at `values-pt-rPT/strings_screens.xml:478,481,487`).

**The composer refuses the gesture it supports.** The field is a `BasicTextField` (`ui/screens/Chat.kt:2000`) that advertises no `image/*` to the IME (no `InputConnectionCompat`/`commitContent` anywhere in `app/src/main`), so the system answers "not supported" for a clipboard image; the same image pasted through the app's own sheet works, because the clip tap reads the clipboard (`:1971-1976`) and the sheet offers `composer_paste_image` only then. Inbound `ACTION_SEND` for `image/*` is already declared (`AndroidManifest.xml:126-142`).

## 2. Goal and Non-Goals

**Goal.** Ship the audit as one batch whose order is set by damage, not effort: (1) nothing executes twice or deletes without a way back; (2) the UI stops asserting states it has not verified; (3) the calendar answers "what is in this day" without a tap; (4) every screen is reachable and navigable from the drawer; (5) the same gesture means the same thing across screens; (6) the composer gains the system paste gesture without gaining a control.

**Non-Goals.**

- No tab bar. The shell keeps the drawer; audit decision (c) resolved to "drawer, scrollable and complete".
- No new fixed composer control (no camera icon, no permanent chip row, no second clip). The model chip stays conditioned as it is (audit D.7 is recorded as accepted friction).
- No events table, no recurrence engine, no external calendar sync: the calendar stays a projection of tasks, habits and (no longer) routines.
- No Room schema change. Everything new is `meta` JSON or derived state.
- No rewrite of the agent loop, the tool registry or the provider layer.
- No machine translation of the 52 remaining locales in this batch (decision 8).
- No change to `targetSdk` or the runtime-download path.

## 3. Decisions

`Source` is one of `user-confirmed`, `evidence <path:line>`, `judgment`, `default — vetoable`.

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | One plan covers all five waves and part D, sequenced wave by wave | `user-confirmed` | One plan per wave | The owner asked for a single plan (round 1), over the skill's one-plan-per-subsystem rule; the waves are ordered by damage so the sequence itself is the plan |
| 2 | Calendar = compact month grid with a per-day count, plus a continuous agenda grouped by day below, with a date header; the grid is a selector that repositions the agenda | `user-confirmed` | Six-week grid + improved panel; defects-only | Resolves A.1/A.2/A.4/A.6 at once and matches the calendar the owner named (Google/Samsung) |
| 3 | The calendar shows tasks and habits; routines are removed from it | `user-confirmed` | Keep routines as a third entry kind | Round 1 note: routines are jobs the agent runs; they are not commitments the user plans around |
| 4 | A card button persists its tap in the item's `meta`, keeps its label, shows a send state, and appends one non-editable "You chose: …" line to the conversation | `user-confirmed` | Label + state only; replace the button with the log line | B.1+B.2+B.3 share one cause: the tap is not data. Persisting it once fixes all three |
| 5 | Navigation keeps the drawer; the drawer scrolls, gains Inbox, Focus, Places, People and Notifications (the five screens the owner named), Activity becomes a top-level screen, `topLevelOf` maps every route | `user-confirmed` | Bottom tab bar; drawer + Home icon in the chat header | Zero new pixels in the chat and the smallest change that makes every screen reachable; People and Notifications already have routes (`MainActivity.kt:1053`, `:1495`) and only lack a row |
| 6 | The composer field advertises `image/*` through `InputConnectionCompat` so the system paste gesture works | `user-confirmed` | Conditional "Paste image" chip; both | Level 1 of the D.0.1 budget: absorbs a gesture, costs no pixel; the chip remains a fallback if IME support proves broken |
| 7 | One deletion contract: 10-second undo for everything restorable, confirmation only for irreversible or bulk deletion | `user-confirmed` | Confirm + undo everywhere; undo everywhere without confirmation | Four contracts today; undo is the faster default and confirmation stays where undo cannot reach |
| 8 | pt-BR and pt-PT are completed now; the other 52 locales receive the keys with the English value plus `<locale> <key>` allowlist lines, translated in a later batch | `user-confirmed` | All 55 locales now; keys only | Unblocks the screens the owner reads; keeps the gate honest instead of red |
| 9 | The undo notice becomes a bounded queue (3 live, 10 s each) | `default — vetoable` | Keep the single slot | A single slot loses the first undo the moment a second notice fires (`ui/Sheets.kt:239-249`); 3 bounds memory and keeps the last actions reachable |
| 10 | Edit and regenerate ask before deleting the replies below | `default — vetoable` | Delete then offer undo | The deleted rows are the model transcript (`agent/AgentRuntime.kt:759-763`); undo of a turn is not the same as undo of a row |
| 11 | Long-press on a message bubble opens the actions sheet, Copy first; "Select text" becomes an item | `default — vetoable` | Keep long-press = selection, copy stays in ⋯ | Deliberately reverses `chat-reliability-and-actions-2026-12-04` (its D10) and is listed in Decisions to veto; audit D.3: the most predictable action of a chat is the most hidden one |
| 12 | "New conversation" creates the main chat immediately; "Project chat…" is a second menu item | `default — vetoable` | Keep the project sheet in front | 90% of new conversations are the main chat (audit D.5); costs no icon |
| 13 | Attach sheet orders Photo first; long-press on the clip opens the camera | `default — vetoable` | Keep sheet order; give the camera no gesture | Recovers the camera's shortcut through a gesture, not a button (audit D.2/D.6) |
| 14 | Inbox cards carry an explicit state marker; the state is filtered by a chip row rather than a merged "All" | `default — vetoable` | Keep All | "All" mixes new, snoozed and done with no marker (`ui/screens/Inbox.kt:84-89`) |
| 15 | Completed tasks appear only under a "Done" filter | `default — vetoable` | Keep completed under every filter | Today they dominate every filter (`ui/screens/Tasks.kt:205-216`) |
| 16 | Search states that it covers loaded messages and offers "search everything" as a second, explicit step | `default — vetoable` | Leave it silent | A partial search that says "No matches" is a false claim (`ui/screens/Chat.kt:770`) |
| 17 | Habits not due today stay on the Today tab, dimmed and tappable | `default — vetoable` | Keep Today = due only | A habit done today currently reads as "Not today" (`ui/screens/Habits.kt:183-191`) |
| 18 | Every list screen renders a loading state for its first frame instead of an empty state | `default — vetoable` | Keep empty-first | C.11: the longest-lived lies in the app are the loading frames |
| 19 | A send failure while the chat is not visible posts a notification | `default — vetoable` | Keep failures in the composer | C.6: today the failure is invisible after leaving the chat |
| 20 | `Eyebrow` becomes 12 sp and interactive targets are at least 48 dp | `default — vetoable` | Keep 11 sp / current sizes | C.14: 11 sp sits under the readable floor and several targets are 32–44 dp |
| 21 | The "You chose: …" line is a `ChatItem.kind = "choice"` row whose `meta` is `{"of": <sourceItemId>, "key": <tapKey>}`, inserted when the turn is accepted (so it reads at the moment of the tap, not under the source message), rendered read-only, and deleted with its source's turn by a `meta.of` sweep — not by the id range | `judgment` | Reuse `notice`; store in `meta` only; render the line inside the source bubble | Chat rows are ordered by `id` (`data/Db.kt:328`), so a row inserted now is the newest row, wherever the source message sits; `deleteAnswersBetween` is an id range (`data/Db.kt:404`) and would miss a line inserted after a later user message, so the source id has to be in the row itself |
| 22 | Button tap identity is the pair `(node path, label)` inside the item's `meta.acted` object | `judgment` | Index alone; action text alone | The path is stable per parsed block (same source string), the label survives prompt edits, and the pair distinguishes two identical buttons in different rows |
| 23 | The calendar projection keeps `CalendarCell(date, entries)` and gains `CalendarEntry.Habit`; `routineSlots` stays (used by the engine's own tests) but `monthCells`/`weekCells` stop producing routines | `judgment` | New projection type; keep routines hidden at draw time | Keeping the cell type leaves the grid and the agenda reading one structure; hiding at draw time would still ship routine data to the screen |
| 24 | The agenda lists the selected day plus the following days that have content, capped at 30 entries and 14 days | `default — vetoable` | One day only; unbounded | One day reproduces the current footer; 14 days × entries is bounded work per frame |
| 25 | Month navigation gains horizontal swipe and a "jump to date" sheet; the week view keeps its own header | `default — vetoable` | Arrows only | A.10; swipe is the platform reflex and the jump sheet is the only way to reach December of next year |
| 26 | Stop moves into the "working" line, which exists only while a turn runs; the send button keeps saying Send when there is text | `default — vetoable` | Stop replaces Send while working; a second small stop button beside Send | The working line is transient (level 3), so Stop becomes reachable without spending idle pixels or stealing Send |
| 27 | A tap inside the card sheet keeps its state for the life of the sheet and no longer; there is no durable record for it | `judgment` | Persist per-card tap state in the card store | The sheet is not a chat item and its card JSON is shared across chats, so a `choice` row has no source id to point at; the sheet's own latch is the honest scope |
| 28 | The composer field is replaced by a native `EditText` that advertises `image/*`; if it cannot keep the current composer behaviour, the current Compose field plus the conditional clipboard chip ships instead | `user-confirmed` | Chip only; both | Only a native field can answer `commitContent`; the fallback is bounded and declared (§15 R1). The risk this row used to carry is not a Source value; it lives in R1 |
| 29 | A question answer that arrives when the question is no longer pending (a second tap, a notification, the watch or a call replayed after process death) writes nothing and says so once; the card stays unanswered | `default — vetoable` | Write the answer anyway; send the option as a typed message | The agent never received it, so a chip claiming otherwise is exactly the lie C.1 describes; `pending` is in memory only (`agent/AgentRuntime.kt:133`) |
| 30 | A `sending` tap state older than the turn's ceiling reads as `failed` and can be retried | `judgment` | Leave it sending; clear it on app start | The tap state survives process death on purpose, so a crash mid-turn would otherwise leave a permanently dead button; `TurnWatchdog` already defines the ceiling (`agent/AgentLoop.kt:78`) |
| 31 | Only a button whose action sends to the assistant latches; a `@OpenUrl`-only button stays tappable after opening | `evidence ui/openui/OpenUiView.kt:423` | Latch every button | The one-shot complaint is about actions in the user's name; a link is navigation the user may repeat, and C.3 already complains about dead-looking controls |
| 32 | The "You chose: …" line stores the raw label and builds its prefix at render from one string resource | `judgment` | Store the finished sentence | Storing a localized sentence freezes the language of old rows when the user switches language |

## 4. Architecture

Nine workstreams over four existing layers. Nothing new is introduced at the framework level: the plan extends files that already exist and creates five small pure-Kotlin files with a test each.

| Layer | Files | Change |
|---|---|---|
| Chat item state | `agent/ChatAct.kt` (new, pure), `ui/openui/OpenUiView.kt`, `ui/screens/Chat.kt`, `agent/AgentRuntime.kt`, `data/Db.kt` (`choicesOf`) | tap state moves from `remember` to `ChatItem.meta`; the item id reaches the button through a new `CompositionLocal`; the `choice` line dies with its turn |
| Destructive actions | `ui/Sheets.kt`, `ui/screens/{Habits,Lists,Tasks,Routines,Memory}.kt`, `MainActivity.kt` | one contract: undo queue + confirmation where restore is impossible |
| Calendar | `calendar/CalendarPlan.kt`, `ui/screens/Calendar.kt`, `system/DateText.kt`, `MainActivity.kt` | projection becomes task+habit, screen becomes grid-as-selector over an agenda |
| Loading and copy | `ui/Loads.kt` (reuse `rememberLoad`), `ui/screens/*`, `MainActivity.kt` | first frame says "reading", not "empty" |
| Navigation | `ui/AppUi.kt`, `ui/Routes.kt`, `MainActivity.kt` | drawer scrolls and gains rows; `topLevelOf` covers every route |
| Lists and history | `ui/screens/{Inbox,Tasks}.kt`, `ui/screens/Chat.kt`, `ui/ChatWindow.kt` | filters separate state; history navigation anchors |
| Consistency | `ui/screens/*`, `ui/Components.kt`, `ui/theme/Theme.kt` | one gesture, one add affordance, one empty state, one filter control, 12 sp floor, 48 dp targets |
| Translation | `app/src/main/res/values*/`, `scripts/check-translations.py`, `scripts/translation-allowlist.txt`, `tools/translation-fill.py` (new) | 109 strings become translatable; the 124 English values are translated in pt-BR and pt-PT; 52 folders gain the keys through a generated allowlist; the gate learns both checks |
| Facilitação | `ui/Composer.kt` (new field), `ui/screens/Chat.kt` | the system image-paste gesture; two gesture shortcuts; no new fixed control |

```mermaid
flowchart TD
  subgraph Chat
    A[ActionButton tap] --> B[ChatAct.key path+label]
    B --> C{meta state?}
    C -->|none| D[run action]
    D --> E[AgentRuntime.sendQuiet text, ActSource]
    E --> F[meta.acted key = sending]
    F --> G[turn accepted] --> H[meta.acted key = sent]
    F --> I[turn failed] --> J[meta.acted key = failed]
    C -->|sending/sent| K[disabled, label kept]
    C -->|failed| D
    E --> L[insert kind=choice row: You chose X]
  end
  subgraph Calendar
    M[tasks dueAt] --> P[CalendarPlan]
    N[habits active + applies] --> P
    P --> Q[compact grid: count per day]
    P --> R[agenda: selected day + next days]
    Q --> S[tap day]
    S --> T[selection moves, agenda scrolls]
  end
```

## 5. Contracts

### 5.1 Chat tap state (`agent/ChatAct.kt`, new, pure Kotlin — no `android`/`androidx` imports)

```kotlin
data class ActState(val state: String, val at: Long)

object ChatAct {
    const val SENDING = "sending"
    const val SENT = "sent"
    const val FAILED = "failed"

    /** Identity of one button inside one item: the render path plus the label the user reads. */
    fun key(path: String, label: String): String

    /** The recorded state for [key], or null when the button has never been tapped. */
    fun state(meta: String, key: String): ActState?

    /** The state to draw at [now]: `sending` older than [STALE_SENDING_MS] reads as `failed` (decision 30). */
    fun effective(state: ActState?, now: Long): String?

    /** [meta] with [key] set to [state] at [at]; every other key is preserved. */
    fun mark(meta: String, key: String, state: String, at: Long): String

    /** The raw label a `choice` row stores; the "You chose:" prefix is a resource added at render (decision 32). */
    fun choiceText(label: String): String

    /** Taps older than this are not `sending` any more: past the turn's own 45-minute ceiling, with slack. */
    const val STALE_SENDING_MS = 50 * 60_000L
}
```

Meta shape (inside `ChatItem.meta`, no schema change):

```json
{ "acted": { "1/0/2:Book a viewing": { "s": "sent", "at": 1765100000000 } } }
```

### 5.2 OpenUI target (`ui/openui/OpenUiView.kt`)

```kotlin
/** Who owns the block being drawn and what it has already answered. Null outside a chat message. */
data class OpenUiTarget(val id: Long, val meta: String, val onTap: (ActSource) -> Unit)

val LocalOpenUiTarget = compositionLocalOf<OpenUiTarget?> { null }

private fun Comp(n: Node, path: String = "0")                  // path = "0/3/1", root = "0"
private fun ActionButton(n: Node, path: String, modifier: Modifier)
private fun ListRow(i: Int, path: String, it: Node, numbered: Boolean, connectBelow: Boolean = false)
private fun FollowUpBlock(n: Node, path: String)
```

The provider sits in `Chat.kt`'s `AgentMessage`, wrapping the `Markdown` call at `Chat.kt:1164`:

```kotlin
val meta = remember(item.meta) { item.meta }
CompositionLocalProvider(LocalOpenUiTarget provides OpenUiTarget(item.id, meta) { src -> actions.onActKeyed?.invoke(src) }) { ... }
```

`ChatActions` gains `onActKeyed: ((ActSource) -> Unit)? = null` beside `onAct` (`ui/screens/Chat.kt:95-98`), and `MainActivity` passes it at the `ChatActions(...)` site (`MainActivity.kt:1219-1248`). The target carries the whole `ActSource` so the runtime never has to split the key back into a label (a label may itself contain `:`).

`LocalOpenUiAct` / `LocalOpenUiSend` stay where they are; the target only adds identity.

### 5.3 Runtime (`agent/AgentRuntime.kt`)

```kotlin
data class ActSource(val itemId: Long, val key: String, val label: String, val path: String)

fun sendQuiet(text: String, source: ActSource? = null)                 // was sendQuiet(text)
private suspend fun setMeta(itemId: Long, edit: (JSONObject) -> Unit)  // generalises setHelperMeta (:1517)
```

`send(..., quiet = true, source = source)` keeps `AgentRuntime.kt:831`/`:836` untouched; the only additions are the meta writes and the `choice` row. The row is `ChatItem(kind = "choice", text = source.label, meta = {"of": <itemId>, "key": <key>})`, inserted once on acceptance (decision 21).

Deletion: `editAndResend` and the regenerate path keep `deleteAnswersBetween` + `turnsOf`, and gain one more sweep — `ChatDao.choicesOf(after, before)` returns `kind = 'choice'` rows whose `meta.of` is in `(after, before)`, and each is deleted, so the line dies with the turn it reports regardless of where its id landed. `choice` rows are not part of the model transcript: the transcript is the `turns` table (`data/Db.kt:33-41`, `AgentRuntime.kt:1157-1162`), built from `TurnRow`, never from `ChatItem.kind`.

### 5.4 Calendar (`calendar/CalendarPlan.kt`)

```kotlin
sealed interface CalendarEntry {
    data class Task(val task: TaskRow) : CalendarEntry
    /** A habit that expects a check-in on the day; [at] is its HH:mm preferred time, [dueAt] resolves it in the day's zone. */
    data class Habit(val habit: HabitRow, val at: String, val dueAt: Long) : CalendarEntry
}

data class CalendarCell(val date: LocalDate, val entries: List<CalendarEntry>)

object CalendarPlan {
    fun monthCells(month: YearMonth, weekStart: DayOfWeek, tasks: List<TaskRow>, habits: List<HabitRow>, now: Long, zone: ZoneId): List<CalendarCell>
    fun weekCells(anchor: LocalDate, weekStart: DayOfWeek, tasks: List<TaskRow>, habits: List<HabitRow>, now: Long, zone: ZoneId): List<CalendarCell>
    /** The selected day plus the next days that have content, at most [max] entries over at most [days] days. */
    fun agenda(from: LocalDate, days: Int, weekStart: DayOfWeek, tasks: List<TaskRow>, habits: List<HabitRow>, now: Long, zone: ZoneId, max: Int = 30): List<CalendarCell>
    fun routineSlots(trigger: TriggerRow, from: Long, to: Long, zone: ZoneId): List<Long>   // kept, no longer called by cells()
}
```

`CalendarEntry.Routine` is removed. Both kinds sort by one comparable key — the task's `dueAt`, or the habit's `dueAt` (`date.atTime(LocalTime.parse(preferredTime)).atZone(zone)`) — so a habit and a task interleave exactly as routines and tasks did, and the DST case keeps a meaning (the habit's local time survives, the instant moves). `CalendarPlanTest.theSpringForwardDayKeepsTheLocalTime` is rewritten against a habit, not deleted. `CalendarActions` becomes:

```kotlin
data class CalendarActions(
    val onBack: () -> Unit,
    val onOpenTask: (TaskRow) -> Unit,
    val onOpenHabit: (HabitRow) -> Unit,
    val onNewTask: (LocalDate) -> Unit,
    val onPlanDay: (LocalDate) -> Unit,
)
```

### 5.5 Date text (`system/DateText.kt`)

```kotlin
fun longDate(context: Context, at: Long, zone: ZoneId = ZoneId.systemDefault()): String  // skeleton "EEEEdMMMM"
```

with `"EEEEdMMMM"` added to `FALLBACKS` (`DateText.kt:82-91`).

### 5.6 Undo queue (`ui/Sheets.kt`)

```kotlin
data class Notice(val id: Long, val text: String, val action: String? = null, val onAction: (() -> Unit)? = null, val at: Long, val durationMs: Long)

object AppNotice {
    const val MAX_LIVE = 3
    val current: StateFlow<List<Notice>>      // newest first; was StateFlow<Notice?>
    fun say(text: String, action: String? = null, durationMs: Long = 4_000, onAction: (() -> Unit)? = null)
    fun dismiss(id: Long): Boolean        // only the named notice; false when it was already gone or replaced
}
```

`AppNoticeHost` renders up to three stacked notices, each with its own timer.

## 6. Data Flow

**A card button tap, end to end.** `ActionButton` reads `LocalOpenUiTarget` → if the tap state for its key is `sent` (or `sending`, see `effective`) the surface is disabled and draws the check, the original label and the time; if `failed`, enabled with the label and "tap to retry". Only a button whose action contains `Action.ToAssistant` latches (`tellsAgent`, `ui/openui/OpenUiView.kt:423`); a `@OpenUrl`-only button stays tappable (decision 31). A live tap (1) sets a local `inFlight` remember for that key so a second tap inside the same frame is refused while the first write is in flight — the durable record is still `meta`, the latch is only the bridge to it; (2) calls `run()` (unchanged `runner`) for the non-sending steps; (3) calls `target.onTap(ActSource(item.id, key, label, path))`, which is `MainActivity`'s `ChatActions.onActKeyed` → `runtime.sendQuiet(text, source)`. The runtime writes `sending`, runs the turn, writes `sent` on acceptance and `failed` on a turn error, and inserts the `choice` row when the turn is accepted. On reopen the button state comes from `item.meta`, so scroll, rotation and process death change nothing; a `sending` older than `ChatAct.STALE_SENDING_MS` draws as `failed` so a crash mid-turn never leaves a dead button (decision 30).

**A question card answer.** `Runtime.answer` takes the deferred out first: `pending.remove(itemId)?.complete(option)` — a second tap finds nothing pending and writes nothing, so the chip can never disagree with what the agent received. When nothing was pending (replay from the notification shade, the watch, a call, or a tap after process death — `pending` is in memory only, `agent/AgentRuntime.kt:133`), the card stays unanswered and one `AppNotice` says the question is no longer waiting (decision 29); the answer is never written to `meta.answer` without reaching the agent. The remote path is a different mechanism and keeps its own contract: `RemoteSession.answer` (`remote/RemoteSession.kt:716-747`) sends the decision to the computer and writes `meta.answer` from the result, including its conflict path — it is not given this guard.

**The calendar.** `MainActivity` already collects `tasks` (`:303`), `habits` (`:304`) and `habitMarks` (`:309-313`). `CalendarScreen(tasks, habits, habitMarks, weekStart, actions)` derives `monthCells` for the grid and `agenda(selected, 14, …, max = 30)` for the list. The grid draw is `remember(tasks, habits, month, week, weekStart)`; the agenda is `remember(tasks, habits, selected, week)`. Tapping a day sets `selectedText`; changing month sets `monthText` **and** `selectedText` to the same day-of-month clamped to the new month's last day, so the panel never describes a day that is not on screen. A day cell shows the day number and, when it has entries, a count badge; the agenda is grouped by `DateText.longDate` with a sticky header per day.

**A destructive action.** Habit un-check → `deleteCheckin` snapshot in the notice closure, notice with Undo (10 s) → `AppNotice.say(..., MAX_LIVE queue)`; archive → undo only, no sheet: `archive(id, now)` then `say(habits_archived, ui_undo) { update(row.copy(active = true, archivedAt = null)) }`, because the row can be put back and decision 7 reserves the extra tap for what cannot. List item delete → in-memory snapshot (id, listId, position, text) → undo re-inserts at the same position. Task/list delete → same shape as the existing `DestructiveUndoTest` restores. The single confirmation in the batch is a delete that cannot be restored: a linked computer's memory row (the phone cannot put it back) and a bulk selection above `MemoryLimits.UNDO_MAX`.

## 7. Integrations and Dependencies

| Dependency | Already in the build | Role |
|---|---|---|
| Compose Material 3 `ModalNavigationDrawer` / `NavigationDrawerItem` | yes | scrolling drawer; `ModalDrawerSheet` needs the `Column` to scroll itself |
| `androidx.compose.foundation.gestures.detectHorizontalDragGestures` | via Compose foundation | month swipe; guarded by `ModifierRoutesTest`'s modal-route rule |
| `androidx.core.view.inputmethod.InputConnectionCompat` | `androidx.core:core-ktx` | image commit on the native composer field |
| `ClipboardManager.addPrimaryClipChangedListener` | platform | fallback chip (R1) and the existing clip-tap read |
| The composer's existing image copier (`MainActivity.importImage`, used by `pasteImage` at `MainActivity.kt:640-648`) | yes | the committed `image/*` URI becomes a file of ours before the IME's grant ends |
| Room 2.7.0 | yes | no schema change; `ChatDao.update` used for meta |
| Roborazzi 1.75.0 | yes | calendar, habits, drawer, composer baselines |
| `scripts/check-translations.py` | yes | gate; gains two checks |

`Calendar.events()` (device calendar) is **not** integrated into the app calendar in this batch: the audit's calendar is the app's own projection (`docs/features.md:84`).

## 8. Business Rules

1. A button whose action sends to the assistant and whose state is `sent` or `sending` cannot fire again; `failed` can, and re-enters `sending`; a `sending` older than `ChatAct.STALE_SENDING_MS` reads as `failed`; a `@OpenUrl`-only button never latches.
2. A button underneath `LocalOpenUiPick` (the question card) is never latched — `AskNoTest.aTappedButtonStaysTappable` is the contract.
3. A tap records exactly one `choice` row per `(item, key)`; a retry after `failed` finds that row by `meta.of` + `meta.key` and leaves one row.
4. The `choice` row is never part of the model transcript (the transcript is the `turns` table) and is deleted with the turn it reports by the `meta.of` sweep, not by its id.
5. `meta.answer` is written only when the pending question is still open.
6. Every deletion either has a 10-second Undo or a confirmation that names the exact object; never neither.
7. The undo queue holds at most 3 notices and drops the oldest first; a notice's timer dismisses only its own id.
8. The calendar shows a habit only when `habit.active` and `HabitPlan.applies(habit, date)`; a task only when `dueAt != null`. A `times_per_week` habit applies every day by definition (`habits/HabitPlan.kt:31-34`) and therefore appears on every day, as it already does on the habits Today tab.
9. The calendar selection always lies inside the rendered grid; changing month or week resets it to the same day-of-month clamped to the new month's last day.
10. The agenda never shows a day before the selected day, never more than 14 days, never more than 30 entries.
11. A `sent` button label is the original label; "Sent" is a suffix, never a replacement.
12. A screen's first frame that has not read its rows renders `LoadingState()`, never `EmptyState`.
13. Every route maps to exactly one drawer row through `topLevelOf`; once the drawer is scrolled, every mapped row is reachable on a 360 dp phone (the list is longer than the viewport on purpose).
14. No new fixed control in the composer; the model chip's condition is unchanged.
15. Every interactive target is at least 48 dp; no text style below 12 sp.
16. An answer that reaches `Runtime.answer` with no pending question completes nothing, writes nothing and says so once (decision 29).
17. A `choice` row is inserted when its turn is accepted and reads at the end of the chat, the moment the tap happened; its text is the raw label (decision 32).
18. A `choice` row and its tap state are written by the same runtime path that writes `sending`/`sent`, so a failed turn shows a `failed` button and no line.

## 9. Error Handling

| Failure | Behaviour |
|---|---|
| Tap write fails (DB) | the local `inFlight` latch is cleared, the button stays enabled, shows "Could not record" for 4 s via `AppNotice`, the tap is not counted |
| Turn fails after a tap | `meta.acted[key] = failed`; button re-enables with "Tap to retry"; the standard turn-error row appears |
| `Action.OpenUrl` has no handler | `runCatching` gains `onFailure` → `AppNotice.say(open_link_failed)`; nothing silent |
| Undo action 4th while 3 live | oldest is dropped and its action becomes unreachable (it already is today); no crash |
| Undo closure throws | `AppNotice` catches, shows a localized failure notice (`AppNoticeTest.actionFailureShowsLocalizedNotice` pattern) |
| Calendar read of tasks fails | Room's task and habit flows emit or cancel; no failure reaches the screen, so the calendar never invents one and shows its `EmptyState`. The Home commitment strip, whose read can report, draws `ErrorState(onRetry)`. Accepted divergence (pass 14): a failure branch here would be dead code. |
| Habit marks list is empty on first frame | agenda draws entries without done styling; the grid count is already correct |
| Drawer's last row still off-screen on a very short viewport | the `Column` scrolls; Settings is reachable by scrolling, never clipped |
| Paste of a non-image clipboard | unchanged: the sheet offers no paste row |
| `commitContent` of an unsupported mime on the native field | the field ignores it; the clip sheet stays the fallback |
| A committed `image/*` URI cannot be read, or its grant ends before the bytes are copied | the bytes are copied at commit through `importImage` (`MainActivity.kt:640-648`); an unreadable URI shows `composer_paste_failed` and adds no attachment |
| An answer arrives with no pending question | nothing is written; one `AppNotice(question_no_longer_waiting)`; the card keeps its buttons (decision 29) |
| A tap stays `sending` past `ChatAct.STALE_SENDING_MS` (app killed mid-turn) | it draws as `failed` with "tap to retry"; the same rule covers every button on every row |
| The `choice` row cannot be inserted (DB failure) | the tap state still flips to `sent`, and the failure is not silent: `AppNotice` says the line could not be written |

## 10. Security

- The `choice` row stores what the user tapped, not model output; it is rendered as plain text, never as markdown.
- `ChatAct.key` includes the label, which may contain user data; it lives in `meta` and is never sent to a provider.
- The native composer field must keep `autofillHints = null`, `isSaveEnabled = false` and the existing no-clipboard-polling rule: the clipboard is read only on a tap.
- `commitContent` accepts only `image/*`; it does not call `InputContentInfoCompat.takePersistablePermission`, because the bytes are copied into the app's own storage at commit (`importImage`, the same routine `pasteImage` uses, `MainActivity.kt:640-648`). The grant is never stored, and an unreadable URI adds nothing and says why.
- No new exported component, no new permission. `targetSdk` untouched.
- Deletion undo holds the row in memory for 10 s only; nothing is written to disk to support it.

## 11. Performance

- One `ChatAct.state` JSON parse per button per recomposition is avoided by keying `remember(item.meta)`; the block already re-parses only on `source` change (`OpenUiView.kt:99`).
- `agenda` is bounded at 30 entries / 14 days; `monthCells` stays 42 cells; habit expansion is O(habits × 42) with no DAO call inside the loop.
- The drawer becomes a single `verticalScroll` `Column`; 18 rows (`AppUi.kt:264-283` plus five) is below the cost of a `LazyColumn` and keeps the existing `Item` composables.
- No new N+1: the calendar reuses `habits`/`habitMarks` already collected at the Activity root; no per-day query.
- The native field must not enable `TextView`'s spell-checker on a 4000-character draft; `inputType = TYPE_CLASS_TEXT or TYPE_TEXT_FLAG_CAP_SENTENCES or TYPE_TEXT_FLAG_MULTI_LINE`, `imeOptions = IME_ACTION_SEND`.

## 12. Observability

- New `meta.acted` entries are visible in bug reports; `agent_events` gains no new kind.
- `ChatAct` is pure, so its behaviour is pinned by unit tests rather than logs.
- A tap left `sending` past the turn's ceiling is not a repair job for `system/Stuck.kt`: it is read back as `failed` at draw time (decision 30), so the repair screen never has to know about a button.
- No analytics or telemetry exists in this project; none is added.

## 13. Migrations

None. `ChatItem.meta` is an opaque JSON string (`data/Db.kt:28`) and already carries `answer`, `dismissed`, `dictation`, `routine`, `replyTo`; `acted` is one more key. Room stays `version = 12`. Existing rows without `acted` read as "never tapped", which is the correct default for old messages. No backfill, no rollback story needed.

## 14. Implementation Steps

### Wave 1 — stop the damage

#### Step 1 — Pure tap-state helpers
- **What:** Create `ChatAct` with `key`, `state`, `mark`, `choiceText` and the three state constants.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/ChatAct.kt` (create); `app/src/test/java/com/past9/phoneaos/ChatActTest.kt` (create).
- **How:** `key(path, label) = "$path:${label.trim()}"`. `state` reads `meta.acted[key]` via `org.json.JSONObject`, returning `ActState(s, at)` or null for any malformed input. `effective(state, now)` returns the state, or `FAILED` when it is `SENDING` and `now - at > STALE_SENDING_MS`, or null. `mark` parses, `put`s the object, returns `toString()`. `choiceText(label) = label.trim()`. No Android imports.
- **Why:** Every later step depends on one definition of identity and one parser; a pure file gets a fast JVM test and keeps the rule out of Compose.
- **Dependencies/Impacts:** None. Mirrors `agent/AskOptions.kt` as the repo's pure-decision precedent.
- **Validation:** `./gradlew testDebugUnitTest --tests "*ChatActTest"` green with: unknown key → null; malformed meta → null; mark preserves other keys; two keys coexist; label with a colon stays one key.

#### Step 2 — OpenUI path and the guarded button
- **What:** Thread a render path into `Comp`, add `LocalOpenUiTarget`, and make `ActionButton` read and write the tap state while keeping its label.
- **Where:** `ui/openui/OpenUiView.kt` (modify `Comp` dispatch `:108-158`, `ButtonsComp` `:408-416`, `ActionButton` `:418-440`, `StackComp`/`CardComp`/`ProductComp` recursion); `app/src/main/assets/openui-prompt.txt` (one sentence: a button that sends to the assistant is tapped once and then says so).
- **How:** `Comp(n, path)` with children receiving `"$path/$i"` (a default `path = "0"` keeps the internal `Comp(Node("Callout", …))` call at `:131` compiling). `ActionButton(n, path, modifier)`: `val key = ChatAct.key(path, label)`; `val st = target?.let { ChatAct.state(it.meta, key) }`; `val effective = ChatAct.effective(st, now)`; `val latchable = !picking && tellsAgent`; `latched = latchable && effective != null && effective != FAILED`; `enabled = !latched`; on tap: `inFlight[key] = true` (a `remember` `mutableStateOf` set, so two taps in one frame cannot both pass), `run()`, and `if (latchable) target?.onTap(ActSource(itemId, key, label, path))`; when the state is `failed` clear the local latch so retry works. The row draws `Check` + `Text(label)` + a trailing `Text(stateLabel)` where `stateLabel` is `sending` → `openui_sending`, `sent` → `openui_sent_at` with `st.at`, `failed` → `openui_sent_failed`. Keep `heightIn(min = 52.dp)`. The `picking` guard is what keeps `AskCard`'s buttons tappable even if a target is ever provided above it.
- **Why:** B.1, B.2 and B.4 in one place; the label survives because the check is an addition, not a replacement.
- **Dependencies/Impacts:** Step 1. `AskNoTest.aTappedButtonStaysTappable` must stay green — the `latchable` flag in the How above is what keeps a pick card out of the latch.
- **Validation:** `./gradlew testDebugUnitTest --tests "*OpenUiButtonsAndPromptTest" --tests "*AskNoTest"` green, including `thePromptSectionTeachesOnlyWhatTheAppDraws` against the edited asset; new test `aTappedButtonKeepsItsLabelAndCannotFireAgain` (it provides `LocalOpenUiTarget` with a fake `onTap`, since the current fixtures only provide `LocalOpenUiSend`) asserts one send after two clicks and the label still present; `anOpenUrlButtonStaysTappableAfterOneTap` covers decision 31.

#### Step 3 — List rows and follow-ups obey the same guard
- **What:** `ListRow` and `FollowUpBlock` use `LocalOpenUiTarget`; `actionLabel` is drawn only when the row has an action.
- **Where:** `ui/openui/OpenUiView.kt:145-152`, `:477-503`.
- **How:** `ListRow` keys by `ChatAct.key(path, title)`; `FollowUpBlock` keys by `ChatAct.key(path, text)`. Both latch only when the action sends to the assistant (decision 31: a `@OpenUrl` row still opens), disable on `sent`/`sending` and re-enable on `failed`. `actionLabel` moves inside `if (clickable)`.
- **Why:** B.4 — the same gesture must not have two rules depending on which component the model chose.
- **Dependencies/Impacts:** Step 2.
- **Validation:** `./gradlew testDebugUnitTest --tests "*OpenUiListGuardTest"` green with: a two-row list sends once per row, a tapped row is disabled, a row without an action draws no `actionLabel`, and an `@OpenUrl` row still fires twice.

#### Step 4 — Record the tap, leave the line
- **What:** `sendQuiet` learns its source; the runtime writes `sending`/`sent`/`failed` and inserts the `choice` row; `Chat.kt` renders `choice`; the delete sweep removes it with its turn.
- **Where:** `agent/AgentRuntime.kt` (`:673`, `:740-767`, `:1515-1519`), `ui/screens/Chat.kt` (`ChatActions` `:95-98`, row dispatch `:514-519`), `MainActivity.kt` (`ChatActions(...)` `:1219-1248`), `data/Db.kt` (`ChatDao`, beside `deleteAnswersBetween` `:404`).
- **How:** Add `ActSource` and `sendQuiet(text, source)`; generalise `setHelperMeta` to `setMeta(itemId, edit)` and reuse the `metaLock` for both the tap state and the answer. On acceptance insert `ChatItem(kind = "choice", text = ChatAct.choiceText(label), meta = {"of": itemId, "key": key})` — the chat is ordered by `id`, so this row reads at the bottom, the moment of the tap (decision 21); it is not inserted "under" the source. On a turn error call `setMeta(item.id) { it.put("acted", …) }` with `FAILED`. `sent` marks the moment the runtime took the turn (queued), not the model's answer; the card sheet records it itself because it owns no turn (step 7). `Chat.kt` renders `"choice"` as one dim `Text(stringResource(R.string.chat_choice_line, item.text))` with `testTag("choice-${item.id}")`, no actions. Add `ChatDao.choicesOf(after, before)` (kind `choice`, `meta.of` inside the range) and call it from both delete sites (`:721`, `:760-761`) so the line dies with its turn. Add `chat_choice_line`, `chat_choice_failed` and the `openui_*` state strings to `values/` in this step (step 30 translates them).
- **Why:** B.3 and B.5 — a record the user can read days later, a send state that reflects what actually happened, and a line that cannot outlive the turn it belongs to.
- **Dependencies/Impacts:** Steps 1, 2. The model transcript is the `turns` table (`AgentRuntime.kt:1157-1162`), so a new chat kind cannot reach it; the step adds `aChoiceLineNeverReachesTheModel` to pin that, and `aChoiceLineDiesWithItsTurn` (tap, then edit an earlier message that now has a later user row) to pin the sweep — the id range alone misses it.
- **Validation:** `./gradlew testDebugUnitTest --tests "*ChatActTest" --tests "*ChoiceLineTest" --tests "*ChatActionsTest"` green with: one line per accepted tap, a retry after `failed` leaves one row, the line is absent from the next turn's prompt input, and the sweep removes it; manual: tap a button, kill the app, reopen — the line and the button state are both there.

#### Step 5 — One tap, one accepted answer
- **What:** `answer()` writes `meta.answer` only when the question is still pending.
- **Where:** `agent/AgentRuntime.kt:1119-1155`.
- **How:** Take the deferred out first: `val d = pending.remove(itemId)`; when `d == null`, write nothing, `mainQuestions.remove(itemId)`, `publishPending()`, `AppNotice.sayOnce(question_no_longer_waiting)` and return (decision 29). When `d != null`, write meta with `put("answer", option)` through `setMeta` (the same `metaLock`), then `mainQuestions.remove`, `publishPending`, `d.complete(option)`. The remote branch (`:1122`) still returns before any of this.
- **Why:** C.1 — today the chip can show B while the agent received A, and a tap after the process died leaves a chip claiming an answer the agent never got.
- **Dependencies/Impacts:** `remote/RemoteSession.kt:716-747` is **not** the same shape: it has no in-memory pending map, it asks the computer (`chat.answer`/`chat.decide`) and writes `meta.answer` from the reply, including `CardConflict` on failure. It keeps its own contract and is only given a test that a second tap on a settled card sends no second RPC.
- **Validation:** `./gradlew testDebugUnitTest --tests "*QuestionDoubleTapTest"` green with: two taps 50 ms apart produce one completion and one `meta.answer`; a tap after `pending.clear()` produces no completion, no `meta.answer` and one notice.

#### Step 6 — Step proposals stop clearing the composer
- **What:** The step proposal sends its instruction on a path that neither carries nor clears the composer's attachments, and its three actions latch.
- **Where:** `ui/cards/StepProposalCard.kt:88,93-94`, `ui/screens/Chat.kt:539-541` (`ChatActions` `:95-98`), `MainActivity.kt` (`ChatActions(...)` `:1219-1248`).
- **How:** Add `ChatActions.onStepProposal: ((ActSource) -> Unit)? = null`, wired in `MainActivity` to `g.runtime.sendQuiet(src.text, src)` — words only, no `attachments`, no `docPaths`, no `clear()`. `StepProposalCard` already draws its three buttons through `LocalOpenUiTarget`, so the chat supplies that target (one per item, latched) instead of `onSend`. Do **not** reuse `composerSend`: `composerActionsFor`'s send appends `box.docText()` and every image (`ui/Composer.kt:276`) and then clears exactly what travelled (`:301`), so it would ship the user's photos with the instruction and empty the box — the same loss, worse. Wrap each of the three buttons in `ChatAct` state keyed by its constant.
- **Why:** C.1 — "Add all" silently wiping the user's photos is data loss with no warning.
- **Dependencies/Impacts:** Step 1. `BreakdownCardTest` asserts the three instructions and must stay green; the legacy `ChatActions.onSend` (`MainActivity.kt:1232-1235`) keeps serving the welcome suggestions and its `docPaths` leak is out of scope.
- **Validation:** `./gradlew testDebugUnitTest --tests "*StepProposalKeepsAttachmentsTest" --tests "*BreakdownCardTest"` green: with one attachment and one document in the box, "Add all" sends exactly the instruction and leaves both in place; a second tap sends nothing.

#### Step 7 — The card sheet reports its own tap
- **What:** A button inside the card sheet latches for the life of the sheet and the sheet stays open.
- **Where:** `ui/CardViews.kt:146-154` (the provider), `MainActivity.kt:2119-2131` (the `onAct` lambda only).
- **How:** Inside `if (c.isOpenUi)`, hold `val sheetMeta = remember(c.id) { mutableStateOf("{}") }` and provide `LocalOpenUiTarget(OpenUiTarget(id = -1, meta = sheetMeta.value) { src -> actions.onAct?.invoke(c, src.label); sheetMeta.value = ChatAct.mark(sheetMeta.value, src.key, SENT, now) })` around `OpenUiBlock`. The mark comes **after** `onAct` (it is written when the runtime takes the tap, so a throwing lambda cannot claim "Sent"), and it is `SENT`, never `SENDING`: the sheet owns no turn to settle a `sending`, so `ChatAct.effective` would age it into `FAILED` at 50 min and re-enable the button. `MainActivity`'s `onAct` keeps `openCard` as it is (drop `openCard = null` and `nav.openChat()`), so the tap shows in place. There is no chat item here, so no `choice` row: the sheet's state is the sheet's, and it resets when it closes (decision 27).
- **Why:** B.6 — closing the card on the tap loses the context exactly when the user acted.
- **Dependencies/Impacts:** Step 2. `ScreensTest.cardSheetOpenUi` still renders with `CardSheetActions()` defaults.
- **Validation:** `./gradlew testDebugUnitTest --tests "*CardSheetTapTest"` green: tapping "Keep watching" keeps the sheet and disables that button; closing and reopening resets it (decision 27).

#### Step 8 — The undo notice becomes a bounded queue
- **What:** `AppNotice` holds up to three live notices, each with its own timer; `AppNoticeHost` stacks them.
- **Where:** `ui/Sheets.kt:227-304`, `MainActivity.kt:1295-1297`.
- **How:** Replace `MutableStateFlow<Notice?>` with `MutableStateFlow<List<Notice>>`; `say` prepends and drops the oldest beyond `MAX_LIVE`; `dismiss(id)` removes only that id and returns whether it did (the click uses the boolean; each line's timer ignores it and just clears its own id after `durationMs`); the host renders the list in a `Column` with `AnimatedVisibility`, one `LaunchedEffect(id)` per line, so a new notice never restarts an older countdown. `ui/AppUi.kt:96` `noticeClearance(route, navInset)` must take the drawn notice count so a FAB clears a stack, not one line (`AppUi.kt:238`).
- **Why:** C.4 — one slot means the second notice of the day destroys the first undo.
- **Dependencies/Impacts:** `AppNoticeTest` (5 tests) encodes single-slot semantics; rewrite `staleActionCannotDismissNewerNotice` into `aNewerNoticeDoesNotRemoveAnOlderUndo`, and keep `dismiss` returning `false` for an id already gone.
- **Validation:** `./gradlew testDebugUnitTest --tests "*AppNoticeTest"` green with the rewritten cases plus `aFourthNoticeDropsTheOldest` and `threeNoticesStackAboveTheFabBand`.

#### Step 9 — One deletion contract
- **What:** Habit done/archive, list item, task, list and memory-forget all get the contract chosen in decision 7: undo for what can be put back, a sheet only for what cannot.
- **Where:** `MainActivity.kt:1472-1489` (habit), `:1439` (item), `:1331` (task), `:1402` (list), `:1658-1669` (memory); `ui/screens/Memory.kt:461-466`; screens only where the affordance changes.
- **How:** Habit un-check: snapshot `(habitId, date)` before `deleteCheckin`, then `AppNotice.say(habit_undone, ui_undo) { upsertCheckin(snapshot) }`. Archive: **undo only, no sheet** — `archive(id, now)` then `say(habits_archived, ui_undo) { update(row.copy(active = true, archivedAt = null)) }`; the row is restorable, so decision 7 gives it no extra tap. List item: snapshot + re-insert at the same position. Task/list: add `restoreTask`/`restoreList` beside `remote/DataOps.kt:105`'s delete (the file is `remote/DataOps.kt`, not `RemoteDataOps`). Memory: local forget is undo-only (snapshot the row and re-insert); the `ConfirmSheet` stays exactly where it is today — the `linked` case (`Memory.kt:461-466`), which the phone cannot restore — and a bulk selection above `MemoryLimits.UNDO_MAX` (`Memory.kt:236`).
- **Why:** C.9 — the same action currently has four contracts, and the two most used have none; undo is the faster default and the sheet is reserved for the irreversible.
- **Dependencies/Impacts:** `HabitsBehaviourTest`, `ListsBehaviourTest` (its `anItemCanBeDeletedFromItsMenu` asserts the old immediate path), `MemoryScreenTest`, `DestructiveUndoTest`.
- **Validation:** `./gradlew testDebugUnitTest --tests "*DestructiveContractTest" --tests "*DestructiveUndoTest" --tests "*HabitsBehaviourTest" --tests "*ListsBehaviourTest" --tests "*MemoryScreenTest"` green with one case per action: delete → notice with Undo → undo restores the identical row; archive → one notice, no sheet, undo restores `active`; linked memory forget → sheet, local → undo.

#### Step 10 — Editing and regenerating ask first
- **What:** A confirmation naming the replies that will be deleted precedes edit-save, regenerate and resend.
- **Where:** `ui/screens/Chat.kt:661`, `:591`, `:621`; `MainActivity.kt:1282`; `agent/AgentRuntime.kt:759-763`.
- **How:** One shared sheet using the real signature — `ConfirmSheet(icon, eyebrow, title, line, confirm, onConfirm, onDismiss, destructive = true)` (`ui/Sheets.kt:173`) — on the three entry points, with `chat_replace_turn` as the eyebrow and `chat_replace_turn_line` as the line; the delete stays in `AgentRuntime.editAndResend` so a cancelled sheet changes nothing. The empty-edit case (`:664-683`) keeps its own message and never opens the sheet.
- **Why:** C.4 — the replies below are the model transcript; the current one-tap delete is unrecoverable.
- **Dependencies/Impacts:** `ChatActionsTest` (it owns the write and cancel cases for edit, regenerate and resend).
- **Validation:** `./gradlew testDebugUnitTest --tests "*ChatActionsTest"` green with the cancel case: cancelling the sheet leaves every row and turn untouched.

#### Step 11 — Stop lives in the working line
- **What:** The "working" row gains a Stop affordance; the composer keeps Send whenever there is text.
- **Where:** `ui/screens/Chat.kt:1837-1843` (working row), `:1979-1987`.
- **How:** The working row becomes a `Row` with the label and an `IconButton(Icons.Rounded.Stop, contentDescription = chat_stop, size = 48.dp)` calling `actions.onStop`. `stopNow` keeps its current meaning only when nothing is typed; with text the button is Send.
- **Why:** C.2 — the only way out of a running turn is currently hidden by typing.
- **Dependencies/Impacts:** `ChatAccessibilityTest.stopWhenNothingToSendStopsInsteadOfSending` stays; add `stopStaysReachableWhileTyping`.
- **Validation:** `./gradlew testDebugUnitTest --tests "*ChatAccessibilityTest"` green; Roborazzi `chatWorkingStop-*.png`.

#### Step 12 — The drawer scrolls
- **What:** The drawer content scrolls, so Settings is reachable on a 360 dp phone.
- **Where:** `ui/AppUi.kt:242-285`.
- **How:** `Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 20.dp))`; nothing else moves.
- **Why:** C.16 — the most direct defect in the report: a row that exists and cannot be tapped.
- **Dependencies/Impacts:** None; `ModalDrawerSheet` keeps its own drag-to-close.
- **Validation:** `./gradlew testDebugUnitTest --tests "*DrawerScrollTest"` green at `w360dp-h780dp`: `onNodeWithText(ui_nav_settings).assertIsDisplayed()` after `performScrollTo()`; before the fix it is not attached.

### Wave 2 — stop lying

#### Step 13 — Loading is not empty
- **What:** Focus, Places, Inbox, Habits, Routines, the wiki page and Home's commitment card render `LoadingState()` until their read returns.
- **Where:** `MainActivity.kt:1008-1021`, `:1100-1108`, `:1066-1079`, `:1446-1452`, `:1672-1676`, `:1647-1652`, `:2386-2413`; `ui/screens/{Focus,Places,Inbox,Habits,Routines,Memory,Home}.kt`.
- **How:** Switch `rememberLoaded` → `rememberLoad` where absence and failure differ (`Loaded.Loading/Ready/Absent/Failed`), and add a `loading: Boolean = false` parameter to each screen; the first frame draws `LoadingState()` instead of the empty branch. Places passes `loading = environment.loading` and suppresses the capability card while loading. `WikiPageScreen` gains `loading` and skips the "gone" branch until `Ready`/`Absent`. Home's `produceState` gains a `loaded` flag so a failure draws `ErrorState(onRetry)`.
- **Why:** C.11 — the longest-lived lies are the loading frames; Places and Focus actively induce the wrong action.
- **Dependencies/Impacts:** `FocusShotsTest.startCard` and `PlacesScreenTest` pass explicit data with the default `loading = false`, so they must stay green — that is the check that the default is right.
- **Validation:** `./gradlew testDebugUnitTest --tests "*PlacesScreenTest" --tests "*FocusShotsTest" --tests "*MemoryScreenTest" --tests "*LoadingFirstFrameTest"` green: the first three unchanged, and `LoadingFirstFrameTest` asserts `state-loading` exists before the read resolves for each screen.

#### Step 14 — Home points where its cards say
- **What:** "Working on" opens the goal's tasks, the commitment card opens the calendar, and a failed calendar read is not "nothing today".
- **Where:** `MainActivity.kt:979`, `:995`, `ui/screens/Home.kt:243-259`, `:275`, `:481-500`.
- **How:** `onGoal = { nav.navigate(Routes.Tasks) }` with `TaskFocus.openGoal(...)` (or the goals tab) instead of `profile`; `CommitmentBlock(..., onOpen = { nav.navigate(Routes.Calendar) }, ...)`; a `CommitmentCard?` plus `failed` flag replaces the bare null.
- **Why:** C.8 — two cards promise a destination and deliver another.
- **Dependencies/Impacts:** `HomeBlocksTest`, `HomeShotsTest`.
- **Validation:** `./gradlew testDebugUnitTest --tests "*HomeDestinationsTest" --tests "*HomeBlocksTest"` green: tapping the goal strip calls the goal target, tapping the commitment calls the calendar target.

#### Step 15 — A failed send is not silent
- **What:** A send failure posts a notification when the chat is not the current screen; the project chat pins its error beside the action.
- **Where:** `MainActivity.kt:1199-1205`, `ui/Composer.kt:302-311`, `ui/screens/ProjectChat.kt:167-175,270-292`.
- **How:** Wire `onFailed` for the main chat into the existing notification path used by turn completion; `ProjectChat` keeps the error as a sticky row above the composer, not only as a list item.
- **Why:** C.6 — today the failure can arrive 11 minutes later, inside a screen the user left.
- **Dependencies/Impacts:** `ReplyNotificationTest` (watchdog-adjacent), `ProjectChat` shots.
- **Validation:** `./gradlew testDebugUnitTest --tests "*SendFailureNoticeTest"` green: a failed send while on Home posts one notification naming the chat.

#### Step 16 — Labels stop asserting what did not happen
- **What:** "Opened sign-in" becomes the neutral answered state; "Saved" persists in the item; a failed `openUri` says so.
- **Where:** `ui/screens/Chat.kt:1539-1540`, `:1640-1642`, `ui/openui/OpenUiView.kt:457`, `:620`.
- **How:** Connect card: keep `chat_you_answered` styling and drop the "Opened" claim until the browser session reports open. File card: store `saved` in `meta` and read it. Both `runCatching { uri.openUri }` sites gain `onFailure { AppNotice.say(open_link_failed) }`.
- **Why:** C.2, C.3 — a label that claims an action is worse than no label.
- **Dependencies/Impacts:** `ChatActionsTest`, `OpenUiButtonsAndPromptTest.openListingOpensTheLinkAndSendsNothing`.
- **Validation:** `./gradlew testDebugUnitTest --tests "*LabelTruthTest" --tests "*ChatActionsTest"` green: an unanswered connect card never says opened; a saved file card still says saved after reopening the chat (recompose with the same `meta`); a failed link shows the notice.

### Wave 3 — the calendar that was asked for

#### Step 17 — The engine projects tasks and habits
- **What:** `CalendarEntry.Routine` is replaced by `CalendarEntry.Habit`; `monthCells`/`weekCells` take habits; `agenda` is added.
- **Where:** `calendar/CalendarPlan.kt`; `app/src/test/java/com/past9/phoneaos/calendar/CalendarPlanTest.kt`.
- **How:** In `cells`, replace the routine block (`:85-94`) with per-day `habits.filter { it.active && HabitPlan.applies(it, day) }` mapped to `Habit(habit, habit.preferredTime, day.atTime(LocalTime.parse(habit.preferredTime)).atZone(zone).toInstant().toEpochMilli())`; sort by `dueAt` for both kinds (`:96-103`). An unparsable `preferredTime` falls back to the start of the day, never drops the habit. `agenda` walks from `from` for `days`, keeps cells with entries, cuts at `max`. `routineSlots` stays, still covered by `anIntervalRoutineHasNoWallClockSlot`.
- **Why:** Decision 3; keeps the projection pure and cheap, and removes routine data before it reaches the screen.
- **Dependencies/Impacts:** `CalendarPlanTest` is rewritten case by case, not wholesale: routine cases at `:54`, `:60`, `:66`, `:73` become habit cases; the mixed-order case at `:77` and the spring-forward case at `:89` are rewritten against a habit (they are the sort and DST guarantees, not routine tests); the week case at `:100-106` only changes its arguments. `CalendarBehaviourTest.aRoutineOnItsDayIsListed` (`:73`) is deleted with a habit replacement.
- **Validation:** `./gradlew testDebugUnitTest --tests "*CalendarPlanTest"` green with: a daily habit on every day, a weekly habit only on its days, a `times_per_week` habit on every day, an archived habit on none, a habit and a task interleaved by time, the spring-forward day keeping its 09:00, an agenda capped at 30, an agenda skipping empty days.

#### Step 18 — One call for "Friday, 5 December"
- **What:** `DateText.longDate`.
- **Where:** `system/DateText.kt:46-56`, `FALLBACKS:82-91`; `DateTextTest.kt`.
- **How:** `fun longDate(context, at, zone) = format(context, "EEEEdMMMM", at, zone)` + a `FALLBACKS` entry; the fallback is `"EEEE, d MMMM"` so it never degrades to a short date.
- **Why:** The agenda needs a header the platform orders correctly in every locale, and `weekday + shortDate` loses the month name.
- **Dependencies/Impacts:** None.
- **Validation:** `./gradlew testDebugUnitTest --tests "*DateTextTest"`: pt-BR yields a string containing "segunda-feira" for a known Monday; en yields "Monday"; a locale with no ICU pattern falls back to "EEEE, d MMMM".

#### Step 19 — Grid as selector, agenda as the screen
- **What:** `CalendarScreen` shows a compact month (count per day) and a continuous agenda grouped by day with a sticky date header.
- **Where:** `ui/screens/Calendar.kt` (rewrite `:104-173`, `DayCell :197-244`, delete `RoutineLine`); `app/src/test/java/com/past9/phoneaos/CalendarShotsTest.kt` (`:46-63`).
- **How:** `DayCell` keeps the number, drops the three bars, adds a count `Badge` when `entries.isNotEmpty()` and a `semantics { contentDescription = "<longDate>, <count> things" }`. The agenda is one `LazyColumn` with `stickyHeader` per `CalendarCell` inside it; each header is `DateText.longDate` with a "today" suffix when it is today. `selected` is always inside `cells`; `TaskLine` keeps its click, `HabitLine` gets `onClick = onOpenHabit` and a done check from `habitMarks[habit.id]?.get(date)`. The empty branch becomes `EmptyState(..., action = { Row { … new task, plan this day } })` (the `action` slot is a composable, `ui/Components.kt:309`).
- **Why:** A.1, A.2, A.4, A.6, A.7, A.8 — the grid answers "how much", the agenda answers "what".
- **Dependencies/Impacts:** Steps 17, 18. `CalendarShotsTest` calls `CalendarScreen(tasks, routines, …)` (`:63`) and stops compiling with the new signature: its data becomes tasks + habits and both baselines are re-recorded light and dark in this step.
- **Validation:** `./gradlew testDebugUnitTest --tests "*CalendarAgendaTest" --tests "*CalendarBehaviourTest" --tests "*CalendarShotsTest"` green: the day header is visible without a tap; a day with 5 entries shows "5"; a routine is never listed; an empty day offers both actions; the new month/week images exist.

#### Step 20 — Selection, swipe, jump and language
- **What:** Selection follows the month, the grid swipes, "jump to date" exists, and the calendar's fixed English is written for the new content.
- **Where:** `ui/screens/Calendar.kt:76-135`, `values/strings_screens.xml:135-142`.
- **How:** Prev/next call `CalendarPlan.monthStep(selected, ±1)` and set both `monthText` and `selectedText` from the result. `Modifier.pointerInput(week, monthText, anchorText, selected) { if (!week) detectHorizontalDragGestures(...) }` on the grid: the key carries the selection, so a swipe right after midnight pages from the new day, not from yesterday; the block is inert in week mode. A `calendar_jump` `IconButton` opens a `DatePickerDialog`; its result sets both. Add `calendar_jump` and rewrite `calendar_empty_day_line` to name tasks and habits. **Do not** remove `translatable="false"` here: the eight keys only become translatable in step 30, together with the other 101, because removing the attribute alone makes `check-translations.py` demand those keys in all 55 folders immediately.
- **Why:** A.5 is the worst defect in the report (a screen showing the wrong day's content), and A.10 makes distant months unreachable.
- **Dependencies/Impacts:** Step 30 owns the locale files and the attribute removal; this step only edits the English text and adds the two keys.
- **Validation:** `./gradlew testDebugUnitTest --tests "*CalendarBehaviourTest" --tests "*CalendarSwipeTest"` green; `theArrowsMoveTheCalendar` is strengthened to assert the listed day is in the new month.

#### Step 21 — Wire the calendar to habits and to real destinations
- **What:** `MainActivity` passes habits, marks and the five calendar actions, each to a destination that exists.
- **Where:** `MainActivity.kt:1347-1361`; `openPlan`/`loadPlan`/`applyPlan` (`:763-800`).
- **How:** `CalendarScreen(tasks = tasks, habits = habits.filter { it.active }, habitMarks = habitMarks, weekStart = g.settings.habitWeekStart(), actions = CalendarActions(onBack = { nav.popBackStack() }, onOpenTask = { … existing … }, onOpenHabit = { nav.navigate(Routes.Habits) { launchSingleTop = true } }, onNewTask = { d -> com.past9.phoneaos.capture.CaptureNav.ask(dueAt = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()) }, onPlanDay = { d -> openPlan(d) }))`. There is no `openTaskSheet(date)` helper today: `capture\CaptureNav.ask(text, dueAt)` (`capture/CaptureNav.kt:19`) is the existing entry, consumed by the `AddTaskSheet(initial = TaskDraft(dueAt = …))` at `MainActivity.kt:935`. `openPlan()` currently takes no date and applies to today (`:779`, `:787`), while `PlanTools.preview(date)` and `apply(proposal, date)` already accept one (`tools/PlanTools.kt:50`, `:110`): change `openPlan(date: LocalDate = LocalDate.now())`, keep the date in a `planDate` state and use it in `applyPlan`. `HabitFocus`-style targeting does not exist, so the habit row opens the habits screen and that limit is recorded.
- **Why:** The projection is useless without the two destinations that make an empty day actionable.
- **Dependencies/Impacts:** Steps 17, 19; `PlanSheet` call site at `MainActivity.kt:1330-1345` gains the date it already passes to the tools.
- **Validation:** `./gradlew testDebugUnitTest --tests "*CalendarBehaviourTest"` green; manual: tapping a habit row opens Habits, "plan this day" on a day next week shows that week's preview and applies to that date.

### Wave 4 — make the app findable

#### Step 22 — Every route has a row
- **What:** Inbox, Focus, Places, People and Notifications become drawer rows; Activity draws the drawer button; `topLevelOf` maps every route to one of those rows.
- **Where:** `ui/AppUi.kt:113-132`, `:242-285`; `ui/Routes.kt`; `ui/screens/{ActivityScreen,Places,Focus}.kt`.
- **How:** `TopLevelRoutes += setOf("focus", "inbox", "places", "people", "notifications")`. Rows added after Home in the "your day" group: Inbox (`Icons.Rounded.Inbox`), Focus (`Icons.Rounded.Timer`), Places (`Icons.Rounded.Place`), People (`Icons.Rounded.People`), Notifications (`Icons.Rounded.Notifications`), each labelled with an existing title (`inbox_title`, `focus_title`, `places_title`, `people_title`, `notif_title`). `topLevelOf`: `route == "notifications" -> "notifications"` and `route.startsWith("person/") -> "people"` (it already returns `people` for `people`); no route falls through to a row that does not exist. `ActivityScreen` and `PlacesScreen`/`FocusScreen` call `SubScreen(..., topLevel = true)`.
- **Why:** C.8 — five features exist and cannot be found; Activity shows a back arrow for a drawer destination.
- **Dependencies/Impacts:** Step 12 (a longer list needs the scroll). `AppRoutesTest.everyDrawerRowHighlightsItself` must stay green and now covers 18 rows; `person/{id}` (`MainActivity.kt:1532`) and `notifications` (`:1053`) get their highlight.
- **Validation:** `./gradlew testDebugUnitTest --tests "*AppRoutesTest" --tests "*ShellTest" --tests "*DrawerReachTest"` green; `DrawerReachTest` at 360 dp asserts every `TopLevelRoutes` entry is displayed after `performScrollTo()`, including the five new ones.

#### Step 23 — An empty stack does not rebuild the app
- **What:** Recovering from an empty back stack navigates to the chat instead of recreating the `NavHost`.
- **Where:** `MainActivity.kt:964-972`.
- **How:** Hoist `NavHost` out of `key(epoch)`; the empty branch calls `nav.navigate(ChatRoute) { popUpTo(0) }` and drops `epoch`.
- **Why:** C.8 — `key(epoch)` throws away every screen's state as a side effect of a recovery.
- **Dependencies/Impacts:** `ShellTest.chatIsReachableWhenTheStackIsEmpty`.
- **Validation:** `./gradlew testDebugUnitTest --tests "*ShellTest" --tests "*EmptyStackTest" --tests "*ShellWiringGuardTest"` green. The "screen's counter survives the recovery" case is **withdrawn**: a stack with no current entry has no live destination, so no counter can survive. What is provable is pinned instead — `ShellWiringGuardTest` reads `MainActivity.kt` and fails if the `NavHost` is moved after the overlay or remounted by the recovery, `EmptyStackTest` proves the overlay's two actions, and `ShellTest.chatIsReachableWhenTheStackIsEmpty` proves the recovery lands on chat with one entry.

#### Step 24 — Lists separate their states
- **What:** Inbox cards carry a state marker and the filter row drops "All"; completed tasks live only under "Done"; the Home add-task button moves above the fold.
- **Where:** `ui/screens/Inbox.kt:84-113`, `:180-238`; `ui/screens/Tasks.kt:132`, `:205-216`; `ui/screens/Home.kt:379-383`.
- **How:** Card leading badge from `item.state` (`new`/`snoozed`/`done`) with a `contentDescription`; chips become New/Snoozed/Done with New the default. Tasks: the completed block renders only when `filter == "done"`. Home: the add button moves directly under the to-dos header.
- **Why:** C.10 — a merged list cannot answer "what is still waiting".
- **Dependencies/Impacts:** `InboxTriageTest`, `InboxShotsTest` (new filter row changes the shot), `TasksBehaviourTest`, `HomeBlocksTest.homeRendersExactlyFourBlocks`.
- **Validation:** `./gradlew testDebugUnitTest --tests "*InboxStateTest" --tests "*InboxTriageTest" --tests "*TasksBehaviourTest"` green: three states render three distinct markers; "Done" shows only done; a completed task is absent under "Open".

#### Step 25 — History navigation that arrives
- **What:** "Show older" shows what it loads, "Earlier" anchors on the boundary message, the N pill jumps to the newest, and search states its range.
- **Where:** `ui/screens/Chat.kt:472-497`, `:574-576`, `:770`; `ui/ChatWindow.kt:79-84`; `app/src/test/java/com/past9/phoneaos/ChatHistoryTest.kt` (exists — extend it, do not create a second class).
- **How:** Loaded window becomes `pinnedStart`'s page plus the older page, so the drawn slice grows; `Earlier` sets `pinnedStart = shown.start - CHAT_PAGE` and the `LazyColumn` scrolls to the item whose id equals the previous first id; the pill scrolls to `items.last().key`; search renders `chat_search_partial` above results with a "search everything" action that queries the DAO.
- **Why:** C.5 — four controls that appear to work and do not.
- **Dependencies/Impacts:** `ChatWindow` slice helpers; the search DAO query may add `ChatDao.search(term, limit)`; `ChatSearchTest` and `ChatWindowTest` cover the current slices.
- **Validation:** `./gradlew testDebugUnitTest --tests "*ChatHistoryTest" --tests "*ChatSearchTest" --tests "*ChatWindowTest"` green: after "Show older" the older message is displayed; after "Earlier" the previous first message is still on screen; the partial-search line shows only while the DAO has more.

### Wave 5 — consistency, accessibility, language

#### Step 26 — Forms survive rotation
- **What:** Routine, habit, place, trigger and memory-page drafts move out of `remember` into `rememberSaveable` (or the ViewModel).
- **Where:** `ui/screens/Routines.kt:72,188-198`; `Habits.kt:101-104`; `Places.kt:91-94`; `Memory.kt:184,481-484`.
- **How:** `rememberSaveable` for the primitive fields; for multi-field sheets, a small `@Parcelize`-free `Saver` on the draft data class.
- **Why:** C.12 — losing a whole form to a rotation makes people stop creating.
- **Dependencies/Impacts:** Sheets that are composed inside a `ModalBottomSheet` must stay saveable across the sheet's own dismissal — the state moves to the caller.
- **Validation:** `./gradlew testDebugUnitTest --tests "*FormRotationTest"` green: `activityRule.scenario.recreate()` with a half-filled routine keeps the title and time.

#### Step 27 — Validation that explains itself
- **What:** A weekly habit cannot be saved without a day; Save's disabled reason is shown; Focus's minute range is stated.
- **Where:** `ui/screens/Habits.kt:485,517-534`; `ui/screens/Focus.kt:97-102`.
- **How:** `primaryEnabled` also requires `chosenDays.isNotEmpty()` when `frequency == "weekly"`, with a `habits_pick_day` line under the chips; the task-editor pattern's reason line is reused; Focus shows `focus_minutes_range`.
- **Why:** C.12 — a habit saved without a day never fires, silently.
- **Dependencies/Impacts:** `HabitsBehaviourTest`.
- **Validation:** `./gradlew testDebugUnitTest --tests "*HabitWeeklyValidationTest"` green: no day → cannot save and the reason is displayed; a day chosen → saves.

#### Step 28 — One gesture, one place, one empty state
- **What:** Completing is one gesture everywhere, adding is in one place per screen type, empty states share one shape, filters use one control.
- **Where:** `Habits.kt:266-278,305`; `Tasks.kt:128,132`; `Memory.kt:232-253`; `Lists.kt:83,196`; `Places.kt:103`; `Calendar.kt:112`; `Inbox.kt:102-113`; `Focus.kt:232`; `Home.kt:319,358`.
- **How:** Habit card: tap completes on both tabs, long-press opens the detail on both (`combinedClickable(onClickLabel = habits_mark_done, onLongClickLabel = habits_details)`). Add: a `FloatingActionButton` on list screens (Tasks, Lists, Routines, Memory, Habits) and a header icon only where a FAB would cover content (Places). Filters: `ChoiceChips` everywhere. Empty: `EmptyState` everywhere, with an action when one exists.
- **Why:** C.13 — the app reads as a set of screens rather than a product.
- **Dependencies/Impacts:** Every screen shot in `ScreensTest`/`Screens360Test` re-records; that is expected and is the review artefact.
- **Validation:** `./gradlew testDebugUnitTest --tests "*Screens360Test" --tests "*ScreensTest"` exits 0 with `roborazzi.test.record=true` and the new images written; the review gate is the image diff per screen, listed in the PR body.

#### Step 29 — Readable type, reachable targets, honest semantics
- **What:** `Eyebrow` 12 sp; every interactive node ≥ 48 dp; the habit week grid and calendar cells carry semantics; the hardcoded English strings become resources.
- **Where:** `ui/theme/Theme.kt:63-67`; `ui/Components.kt:260`; `Habits.kt:330-349,522-532`; `Calendar.kt:188,213-221`; `Chat.kt:1133-1138,1430-1436,1757-1758`; `ui/openui/OpenUiView.kt:147-149,620-621`; `ApprovalCard.kt:330`; `ui/Helpers.kt:91`; `ui/HelperLive.kt:163-166`.
- **How:** `labelSmall` override or `Eyebrow = 12.sp`; `heightIn(min = MinTarget)` on the listed nodes; `semantics { contentDescription }` per habit cell (`"<habit>, <state>"`) and per calendar day; new keys `chat_refining`, `chat_sent_as_heard`, `chat_retry_short`, `approval_recommends`, `helpers_under_a_minute` with `%1$s` where a name is interpolated.
- **Why:** C.14 — the barriers are ones the app already avoids elsewhere.
- **Dependencies/Impacts:** Translation step 30 must land after this so the new keys are included.
- **Validation:** `./gradlew testDebugUnitTest --tests "*ChatAccessibilityTest" --tests "*TargetSizeTest"` green; `TargetSizeTest` sweeps the listed tags for `height >= 48.dp`.

#### Step 30 — Translation: two causes, two fixes
- **What:** The 109 untranslatable strings become translatable (the 110th, `android_wear_capabilities`, must stay untranslatable); the 124 English values are translated in pt-BR **and** pt-PT; the other 52 locales gain the keys; the gate learns both checks.
- **Where:** `values/strings_screens.xml:104-178`, `values/strings_watch.xml:4-38` (**not** `values/wear.xml:4`); `values-pt-rBR/`, `values-pt-rPT/` and the other 52 `values-*/`; `scripts/check-translations.py`; `scripts/translation-allowlist.txt`; a new `tools/translation-fill.py`.
- **How:** Remove the 109 `translatable="false"` attributes, leaving `android_wear_capabilities` alone. Translate the 109 into `values-pt-rBR` and `values-pt-rPT`, and the 124 identical values into **both** Portuguese folders (pt-PT carries the same English today: `habits_frequency`, `habits_days`, `habits_off` at `values-pt-rPT/strings_screens.xml:478,481,487`). For the other 52 locales, add the 109 keys carrying the English value and one `<lang> <key>` line each in `translation-allowlist.txt` — 5,777 keys and 5,777 lines, so the addition is scripted (`tools/translation-fill.py`, idempotent, refuses to write a placeholder or an HTML tag change) and reviewed as one diff per locale folder. The allowlist already parses `<lang> <key>` and `* <key>` (`scripts/check-translations.py:114-126`); use the language code, not the folder name. Add two gate checks: (a) a value identical to its English source is reported when the key is not allowlisted for that language — **recorded divergence (pass 8):** the final gate applies the strict one-word check only to `values-pt-rBR` and `values-pt-rPT` (`STRICT` in `scripts/check-translations.py:241`); the other 52 folders keep the three-word threshold because decision 8 deliberately fills them with English (that stricter check over 52 would report 5,018 problems and hide real leaks), and `--only values-es` remains green; (b) every key in `values/` is present in `values-pt-rBR` and `values-pt-rPT` with a value that either differs from English or is brand-allowlisted.
- **Why:** C.15 — the screens the owner uses are English while the gate is green.
- **Dependencies/Impacts:** Every earlier step that adds a key must land first: 2 (`openui_sending`, `openui_sent_at`, `openui_sent_failed`), 4 (`chat_choice_line`), 5 (`question_no_longer_waiting`), 8 (none), 9 (`habit_undone`, `habits_archived`), 10 (`chat_replace_turn`, `chat_replace_turn_line`), 11 (`chat_stop` exists), 16 (`open_link_failed`), 20 (`calendar_jump`), 24 (inbox state markers), 25 (`chat_search_partial`, `chat_search_everything`), 27 (`habits_pick_day`, `focus_minutes_range`), 29 (new keys), 33 (`chat_regen_only_last`). Glossary for consistency: task=tarefa, habit=hábito, routine=rotina, reminder=lembrete, streak=sequência, focus=foco, list=lista, approval=aprovação, place=lugar, trigger=acionador, inbox=caixa de entrada, done=feito, snoozed=adiado.
- **Validation:** `python scripts/check-translations.py --quiet` exits 0; `--only values-pt-rBR` and `--only values-pt-rPT` report 0 identical values; `--only values-es` still passes with its allowlisted keys; `tools/translation-fill.py --check` reports 0 missing keys in all 54 locale folders (plus the base = 55 resource folders).

### Part D — facilitação, without a new control

#### Step 31 — The field answers the system paste
- **What:** The composer's text field advertises `image/*` and delivers a committed image to the existing attachment path.
- **Where:** `ui/Composer.kt` (new `ImageTextField`), `ui/screens/Chat.kt:2000`.
- **How:** A `ComposeView`-hosted `EditText` (via `AndroidView`) whose `onCreateInputConnection` wraps the field's own connection in `InputConnectionCompat`-style `commitContent` handling: `getMimeTypes()` returns `image/*`; on commit, the `InputContentInfoCompat` URI is **copied immediately** through the composer's existing `importImage` path (`MainActivity.kt:640-648`, the same rule and comment `pasteImage` already follows) and the resulting file path is handed to `box.addPhoto(path)`; the IME's URI is never stored, because its grant ends. Return `true` once the copy is accepted, `false` for an unsupported mime so the IME falls back. The wrapper keeps `autofillHints = null`, `isSaveEnabled = false`, `inputType` from §11, the same `TextStyle`/color from `AppTheme`, and the `onValueChange` model the composer already uses.
- **Why:** D.1 — the gesture the user already has, with no pixel spent. It is the only way to answer `commitContent`.
- **Dependencies/Impacts:** The composer's swipe-to-voice, chips and model condition live in `MessageComposer`, not in the field, so they are unaffected; `ComposerPasteTest`, `CameraAttachmentsTest`, `ComposerConcurrencyTest`, `ChatHeaderAndComposerTest` are the regression set. **If any of them cannot be kept green with the native field, stop and implement the fallback in §15 R1 instead of forcing it.**
- **Validation:** `./gradlew testDebugUnitTest --tests "*ComposerPasteTest" --tests "*CameraAttachmentsTest" --tests "*ComposerConcurrencyTest" --tests "*ChatHeaderAndComposerTest"` green.
- **Shipped (R1):** the native `ImageTextField` was not built; its fallback is what runs. The composer keeps `BasicTextField`, and the attach sheet offers **Paste** as its last row only when `ClipboardManager` holds an image (`Chat.kt:2129-2131`), copied through the same `importImage` path. No `ImageCommitTest` exists and none can: the `commitContent` route is only exercised by a real IME, which the JVM suite does not have. Acceptance is the device check in §17.

#### Step 32 — The clip does the likely thing; the long press does the rest
- **What:** The attach sheet lists Photo first; long-press on the clip opens the camera; the clipboard row stays conditional.
- **Where:** `ui/screens/Chat.kt:1859-1890`.
- **How:** Reorder `SheetChoice` calls: `photo`, `cam`, `doc`, `rec`, `paste` last. Wrap the clip `IconButton` in `combinedClickable(onClick = { attachMenu = true }, onLongClick = { launchCamera() })` or add `Modifier.pointerInput` with `detectTapGestures(onLongPress = …)`; the clipboard read stays inside the tap path only.
- **Why:** D.2, D.6 — the camera's shortcut returns as a gesture, and photo stops paying the menu's cost.
- **Dependencies/Impacts:** `ChatHeaderAndComposerTest` asserts the camera lives in the sheet; it must be updated to assert both paths.
- **Validation:** `./gradlew testDebugUnitTest --tests "*ChatHeaderAndComposerTest"` green with `aLongPressOnTheClipOpensTheCamera`.

#### Step 33 — Three shortcuts that cost no pixel
- **What:** "New conversation" creates the main chat; a second item opens the project sheet; long-press on a bubble opens its actions; regenerate explains why it is unavailable.
- **Where:** `ui/screens/Chat.kt:585-596`, `:611-630`, `:850-863`, `:1046-1064`, `:1152-1177`; `MainActivity.kt:1248,1304`.
- **How:** Header menu: "New conversation" → `newMainChat()` directly; "Project chat…" → the existing sheet. Long-press: the chat already holds per-item sheet state (`responseFor`, `userFor`, `Chat.kt:293-312`); add `selectFor: Long?` beside them, and apply `Modifier.pointerInput(item.id, selectFor) { detectTapGestures(onLongPress = { onActions?.invoke() }) }` to `UserBubble`/`AgentMessage` **only while `selectFor != item.id`** (a `combinedClickable` with an empty `onClick` would also swallow taps and add a ripple the bubble never had). Render `SelectionContainer` only for the item whose id equals `selectFor`. The sheet gains a "Select text" item that closes the sheet and sets `selectFor = id`. `SelectionContainer` cannot be entered programmatically, so this flag is the only mechanism — it is state for the screen, not for the message. Regenerate: when `regen == null`, the sheet shows a disabled row with `chat_regen_only_last` as its supporting text.
- **Why:** D.3, D.4, D.5 — the three most predictable gestures in a chat, none of them more than two taps.
- **Dependencies/Impacts:** Reverses the 2026-12-04 default (decision 11, listed to veto). `ChatActionsTest` and `ChatAccessibilityTest` cover the menu contents; `SelectionContainer` leaving the default path changes TalkBack's selection semantics, so `ChatAccessibilityTest` gains a case that the "Select text" item restores them.
- **Validation:** `./gradlew testDebugUnitTest --tests "*ChatActionsTest" --tests "*ChatAccessibilityTest" --tests "*ChatGesturesTest"` green: long-press opens the sheet with Copy first; "Select text" then long-press selects; "New conversation" never opens the project sheet.

## 15. Risks and Impacts

| # | Risk | Likelihood / impact | Mitigation |
|---|---|---|---|
| R1 | The native composer field cannot keep the current behaviour (IME, swipe-to-voice, chips, tests) | Medium / high | The step's exit criterion is the five composer test classes; if they fail, ship the conditional clipboard chip (audit D.9.2) and record the accepted friction. Nothing else in the plan depends on the field |
| R2 | Threading a render path through `Comp` breaks a chart/table branch | Low / medium | The path is additive and unused by leaf composables; `OpenUiSpikeTest` and `OpenUiRealCasesTest` parse and draw every fixture |
| R3 | Meta read-modify-write races between the tap, the turn and the remote session | Medium / medium | The tap state and the answer both go through `setMeta` on `metaLock` (`AgentRuntime.kt:1516-1519`). Not every writer does today: `AgentRuntime.kt:754-758` (edit), `:1126-1127` (answer) and `MainActivity.kt:1222-1228` (dismissed error) write `meta` directly, and `RemoteSession.kt:719/726/741/890` writes question, conflict and helper rows. The step moves the first two onto `setMeta`; the tap never touches a remote question row, so there is no merge path to design |
| R4 | The `choice` row reaches the model transcript | Low / high | It cannot: the transcript is the `turns` table (`AgentRuntime.kt:1157-1162`), not `chat_items`. Step 4 still adds `aChoiceLineNeverReachesTheModel`, asserting the next turn's stored rows, so the property is pinned rather than assumed |
| R5 | Calendar rewrite regresses DST or week-start behaviour | Low / medium | One sort key (`dueAt`) keeps task/habit order; the spring-forward case is rewritten against a habit, not deleted; week-start cases are untouched (`CalendarPlanTest:31-40`) |
| R6 | Drawer + 3 rows + scroll hides Settings behind a drag on very short screens | Low / low | `DrawerReachTest` at 360×780; scrolling is the platform expectation for a drawer that long |
| R7 | Translation batch introduces a placeholder or HTML error across 55 folders | Medium / medium | The gate runs per locale; the allowlist carries the 52 deferred locales plus per-key entries where a pt value is legitimately identical to English, never a wholesale pt-BR/pt-PT exemption |
| R8 | Long-press for actions conflicts with text selection users already learned | Medium / low | Decision 11 is listed to veto; "Select text" stays one item away |
| R9 | Screenshot churn across ~20 screens makes review hard | High / low | Baselines are re-recorded per wave, not at the end, so each wave's diff is reviewable |
| R10 | The calendar signature change leaves a test class that no longer compiles | Low / high | `CalendarShotsTest` (`:63`) and `CalendarBehaviourTest` (`:52`) both call the old signature and are named in steps 19-21 with the command that exercises them |
| R11 | The translation fill floods the allowlist and a later edit cannot tell a deliberate English value from a missed one | Medium / medium | Every line is `<lang> <key>`, generated by `tools/translation-fill.py`, scoped to the 109 keys only (never a wholesale pt exemption); the strict identical-to-English check runs on `values-pt-rBR` and `values-pt-rPT`, while the 52 deferred locales keep the three-word threshold by recorded decision 8 (pass 8), so a missed *new* key fails in Portuguese instead of hiding |

Blast radius: chat rendering, the calendar, the drawer and every list screen. Untouched: the agent loop, providers, tools, remote protocol, wear module, watch faces, the runtime packs and the Room schema.

## 16. Test Strategy

**Unit (pure, no Robolectric)** — `ChatActTest` (state parsing, keys, marks, `effective` turning a stale `sending` into `failed`, OpenUrl never latched), `CalendarPlanTest` (tasks + habits, agenda bounds, DST), `HabitPlanTest` (unchanged; it guards the rule the calendar reuses), `AskNoTest` (unchanged; it guards the pick path that must stay tappable).

**Compose (Robolectric)** — `OpenUiButtonsAndPromptTest` (label kept, one send, an OpenUrl button still fires), `OpenUiListGuardTest` (new), `ChoiceLineTest` (new; line lives, line dies with its turn), `QuestionDoubleTapTest` (new; second tap and post-restart replay), `StepProposalKeepsAttachmentsTest` (new), `CardSheetTapTest` (new), `AppNoticeTest` (queue), `DestructiveContractTest` (new), `DrawerScrollTest` (new), `DrawerReachTest` (new), `LoadingFirstFrameTest` (new), `CalendarAgendaTest` (new), `CalendarSwipeTest` (new), `InboxStateTest` (new), `ChatHistoryTest` (extended), `FormRotationTest` (new), `HabitWeeklyValidationTest` (new), `TargetSizeTest` (new), `ChatGesturesTest` (new), `ImageCommitTest` (not built — step 31 took its declared R1 fallback; see §15), `HomeDestinationsTest` (new), `SendFailureNoticeTest` (new), `LabelTruthTest` (new).

**Screenshots (Roborazzi, light + dark)** — `CalendarShotsTest` re-recorded (month, week, with habits), the agenda with a sticky date, the drawer at 360 dp scrolled to Settings, the working row with Stop, the composer with an attachment chip, the habits screen after the gesture unification, and every screen `ScreensTest` already covers (re-recorded because `Eyebrow` and targets change).

**Instrumented (device)** — `ImageCommitDeviceTest` was the R1 acceptance gate; it is not built because step 31 ships the declared fallback (the conditional clipboard row), and the native field stays unbuilt (see §15 and `docs/features.md:80`).

**Fixtures** — extend `app/src/test/resources/openui/` with a card holding two identical labels (`flats.md` already has two "Details" in different rows) and a list with one actionable and one plain row.

## 17. Acceptance Criteria

- [x] A card button fires at most once; after scrolling away, closing the chat and restarting the app its state survives and its label is intact; a `@OpenUrl` button still opens again (decision 31).
- [x] After a tap the conversation shows one "You chose: <label>" line, the model transcript contains no such line, and editing an earlier message removes the line with the turn it reports.
- [x] A question card cannot record two answers; the chip always equals what the agent received; a second tap after the question settled writes nothing and says so.
- [x] "Add all" on a step proposal sends only its instruction and leaves the composer's attachments and documents untouched.
- [x] Stop is reachable while text is typed and a turn is running.
- [x] Habit un-check, habit archive, list item, task, list, place, trigger, routine and local memory forget each have a 10-second Undo, and the only sheets are for the irreversible (a linked computer's memory row, a bulk selection above the undo limit).
- [x] Two destructive actions within 10 s both keep a working Undo.
- [x] Editing or regenerating a message cannot lose the replies below without a confirmation.
- [x] The drawer reaches Settings on a 360 dp phone, and every `TopLevelRoutes` entry is visible after scrolling.
- [x] Places, Focus, Inbox, People and Notifications are reachable from the drawer; Activity opens the drawer instead of showing a back arrow.
- [x] The calendar lists tasks and habits, never routines; a day with five entries says five; the agenda shows a date header without a tap.
- [x] Changing month never leaves the panel on a day outside the grid.
- [x] No screen shows "empty" or "unavailable" while its read is still running.
- [x] Every listed screen and the calendar are fully in the app's language in pt-BR, and `check-translations.py` exits 0.
- [x] A clipboard image pastes through the system gesture, or the declared fallback ships and the friction is recorded. — **fallback ships, friction recorded** (`docs/features.md:80`); the system gesture waits for a device with a real IME (step 31).
- [x] Long-press on a bubble opens the actions sheet with Copy first; "New conversation" is two taps.
- [x] `./gradlew testDebugUnitTest` shows no new failing class against the Windows baseline (final run 2026-12-14: 4.513 tests, 14 failures in the documented classes — `HandoffTest` 3, `MachinesTest` 3, `RuntimePacksTest` 1, `ScreenSessionTest` 7; the baseline count moves with the environment and earlier passes had 15 with `MachinesTest` 4; `NeedSwipeTest` passes).

## 18. Final Checklist

- [x] All 33 steps executed in order and each validated by the command named under it — 32 are implemented and pinned by tests; **31** is closed by its own R1 (fallback + recorded friction); **28**'s images were reviewed screen by screen on 2026-12-14 (laudo-16)
- [x] Tests added for every new behaviour and for each of the five Review Focus classes — pass 8 closed the last one (3, the calendar's day rollover), with `CalendarPlanTest` and `CalendarBehaviourTest.aScreenLeftOpenAcrossMidnightMovesToTheNewDayByItself`
- [x] `./gradlew assembleDebug` clean — built the APK at the end of the audit's pass, after the last code change
- [x] `./gradlew testDebugUnitTest` green apart from the documented Windows baseline - final run 2026-12-14: 4,513 tests, 14 failures, all in the four baseline classes (`HandoffTest` 3, `MachinesTest` 3, `RuntimePacksTest` 1, `ScreenSessionTest` 7; `NeedSwipeTest` passes), 10 skipped, no new failing class
- [x] Roborazzi baselines re-recorded light and dark, reviewed wave by wave — recorded (the suite runs with `roborazzi.test.record=true`); all pairs of `ScreensTest`/`Screens360Test` and the plan's shots were reviewed on 2026-12-14, with the per-screen summary in laudo-16 (plus `AppNotice.clear()` in the screenshot tests to stop a static notice leaking between Robolectric classes)
- [x] `python scripts/check-translations.py --quiet` exits 0 — 54 locales, 0 problems; `tools/translation-fill.py --check` reports 0 missing
- [x] `docs/features.md` updated for the calendar's content rule and the new card-button behaviour — plus *Buttons on a card*, the history/search behaviour and the paste friction
- [x] `agent/AgentRuntime.kt:524`, `assist/LiveAssistCore.kt`, `voice/CallController.kt`, `assist/ScreenContext.kt:232` and `assets/openui-prompt.txt` updated together with the new button behaviour, with `OpenUiButtonsAndPromptTest` extended — the asset is the button self-description and reaches the main and routine prompts through `OpenUiPrompt.section` (`AgentRuntime.kt:650`); helpers are deliberately excluded (`role != PromptRole.HELPER`, pinned by `OpenUiButtonsAndPromptTest`), and the three voice prompts never draw a card, so they carry no button line (checked, not assumed)
- [x] No new fixed control in the composer
- [x] `docs/ui-ux-audit-2026-12-07.md` marked as implemented and closed, linking this plan in `docs/plans/history/` — with the second cold pass and the final 2026-12-14 verification recorded in the same file

## Review Focus

Tests this spec implies but no step above would otherwise write; each gets one in its owning step.

1. **Tap racing the write** — two taps inside one frame before `meta` returns: Step 2's `inFlight` latch plus `aSecondTapBeforeTheRecordLandsSendsOnce` on the button path; Step 5's `QuestionDoubleTapTest` covers the question path.
2. **Drawer scroll against the drawer's own drag-to-close** — a vertical drag inside the drawer must scroll, not dismiss: Step 12.
3. **Three clocks in the calendar** — selection, `now` and the day rollover across midnight while the screen is open: Step 19.
4. **Second destructive action while the first undo is live** — Step 8/9 must prove both undos fire on the right rows.
5. **IME image commit vs the clipboard sheet** — the same image through both paths must not attach twice, and a committed URI must still open after its grant ends: Step 31.
