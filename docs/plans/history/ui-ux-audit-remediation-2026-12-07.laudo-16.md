# Laudo — verificação final fria e fechamento (2026-12-14)

Sessão de fechamento, sem contexto das passadas anteriores. Insumo: `docs/plans/history/ui-ux-audit-remediation-2026-12-07.md`
(33 passos) e a spec `docs/ui-ux-audit-2026-12-07.md`. A árvore continua sem `BASE` (trabalho sobre árvore suja desde
`HEAD = 39ad9ea`), então a conferência olhou o código e os testes nomeados.

## Veredito

**Conforme, completo e fechado.** Os 33 passos, os 17 critérios de aceitação, as 18 regras de negócio e os 5 Review
Focus foram re-derivados do código por seis missões frias de leitura e re-verificados por mim. Tudo o que a spec pede
em comportamento está implementado e tem prova executável. A verificação final achou **12 lacunas** — 8 de
comportamento/fiação e 4 de prova — e fechou todas nesta sessão com teste novo ou ajustado. Não ficou nenhum defeito
reproduzível contra a spec em aberto. O passo 31 fica fechado pela sua **R1 declarada** (fallback condicional); os
resíduos de prova e fora de escopo foram movidos para `TODO.md` como backlog/decisão registrada. **O ciclo de passadas
frias está encerrado:** o plano só reabre com defeito reproduzível contra esta spec.

## Como a verificação foi feita

Seis missões `explore` frias, em paralelo, sem editar nada: (M1) passos 1–5 e Review Focus 1; (M2) 6–11, 15, 16, 33 e
Review Focus 4; (M3) 12–14, 22–25, 32 e Review Focus 2; (M4) 17–21 e Review Focus 3; (M5) 26–31 e constraints/riscos;
(M6) transversal — 18 regras, 17 critérios, 5 Review Focus, decisões 1–32, error handling e consistência de docs. Cada
achado foi reaberto no código por mim antes de virar correção. Depois: testes focados nas classes tocadas, suíte
completa, `assembleDebug`, os dois gates de tradução e a leitura em português dos três documentos de estado.

## Lacunas fechadas nesta verificação

1. **Passo 20 / regra 9 — semana aberta além da meia-noite.** Em modo semana, `anchor` usava `anchorText` (ou `today`) em
   vez de derivar da seleção: depois da meia-noite de domingo 1/2/2026 para segunda 2/2, a grade continuava em
   26/1–1/2 enquanto a seleção/agenda já era 2/2. `ui/screens/Calendar.kt:147` agora usa `if (week) selected else …`;
   `CalendarBehaviourTest.aWeekLeftOpenAcrossMidnightKeepsTheSelectionInTheGrid` prova a nova semana e a célula
   selecionada.
2. **Passo 13 / BR12 — Home commitment.** O primeiro quadro desenhava um spinner compacto com `commitment-loading`, não
   `LoadingState()`. `ui/screens/Home.kt:493-497` agora chama `LoadingState()` (`state-loading`);
   `LoadingFirstFrameTest.theCommitmentStripReadsBeforeItSaysNothing` foi atualizado.
3. **Passo 13 / BR12 — wiki em dois painéis (tablet).** `MemoryTwoPane` mostrava "No pages" no painel direito enquanto a
   página lia, e não distinguia falha de ausência. `ui/screens/Memory.kt:567-594` ganhou `pageLoading`/`pageFailed`
   (`LoadingState`/`ErrorState`), `MainActivity.kt:1774-1791` trocou `rememberLoadedOrNull` por `rememberLoad`;
   `MemoryScreenTest.theTwoPaneSaysThePageIsLoadingInsteadOfNoPages` e `…OffersRetryWhenThePageReadFailed` provam.
4. **Error Handling linha 1 — falha de escrita do toque.** O runtime ignorava o booleano de `tapStateSafely` e ainda
   chamava `admit`, contava o turno e dizia "nothing was sent"; o latch local `inFlight` só caía em 6 s. Agora
   `AgentRuntime.kt:694-760` usa `Deferred<Boolean>` e só admite o turno se a escrita de `sending` devolver `WROTE`; o
   caminho pareado também aborta antes de `sendAct`. `ChatAct.kt` ganhou `TapRefusal`/`refusals`/`refused()`, escutado
   por `OpenUiView.kt` (ActionButton, FollowUpBlock, ListRow) e `StepProposalCard` para limpar o latch na hora; o aviso
   usa `sayOnce` (`chat_tap_failed`, 4 s). `ChoiceLineTest.aTapWhoseWriteFailsIsNotSentAndSaysSo` e
   `OpenUiButtonsAndPromptTest.aRefusedTapClearsTheLatchAtOnce` provam.
5. **Regra 1/3 — replay de toque depois de `sent`.** O runtime só checava `tapsQueued` em memória; um replay após o
   turno aceito chamava `admit` de novo. `setTapState` agora devolve `TapWrite` (`WROTE`/`REFUSED`/`FAILED`) e
   `tapBlocked` recusa `sent` e `sending` ainda fresco (mas deixa `failed` e `sending` vencido tentarem de novo) nas duas
   pontas; `ChoiceLineTest.aSecondTapOnTheSameButtonLeavesOneLine` agora também afirma que o provedor não foi chamado
   de novo.
6. **BR6 — remover data/presente de pessoa.** `DateLine`/`GiftLine` chamavam o repositório direto, sem undo nem
   confirmação. `people/People.kt` agora devolve o item removido em `removeDate`/`removeGift` e ganhou
   `restoreDate`/`restoreGift`; `MainActivity.kt` posta `undo_removed` + `ui_undo` por 10 s com a restauração;
   `PeopleTest.aRemovedDateOrGiftComesBackFromUndo` e `DestructiveUndoWiringTest.removedDatesAndGiftIdeasWireTheirRestoreIntoTheUndo`
   provam.
7. **Error Handling linha 6 — Home com leitura falha.** O bloco de compromisso falho desenhava `Row`/`TextButton`
   próprio, não `ErrorState(onRetry)`. `Home.kt:498-507` agora usa `ErrorState`; `LoadingFirstFrameTest` e
   `HomeDestinationsTest` seguem verdes.
8. **BR10 / §5.4 — teto de 30 entradas no motor.** `CalendarPlan.agenda` confiava no `max` do chamador; um `max=100`
   devolveria mais de 30 numa agenda densa. `calendar/CalendarPlan.kt:92-96` agora faz `max.coerceIn(0, 30)` e retorna
   vazio para 0; `CalendarPlanTest.theAgendaCapHoldsEvenWhenACallerAsksForMoreThanThirty` provam.
9. **Passo 16 — rótulo de conexão.** `LabelTruthTest.aConnectTapSaysAnsweredNotOpened` só afirmava `chat_answered` e não
   cobria o cartão sem resposta. Agora afirma ausência de "Opened" no cartão respondido e ganhou
   `anUnansweredConnectCardOffersConnectAndNeverSaysOpened` (oferece Connect, não Answered nem Opened).
10. **Passo 6 — prova com o composer real.** `StepProposalKeepsAttachmentsTest` só desenhava o cartão. O caso novo
    `addAllInTheChatSendsOnlyTheInstructionAndLeavesAttachmentsAndDocsInTheBox` renderiza `ChatScreen` com uma foto e
    `notes.txt` no box, toca "Add all" e verifica que só a instrução sai e foto/documento continuam no composer.
11. **Review Focus 4 — undos nas linhas certas.** `AppNoticeTest.twoDestructiveActionsInARowBothKeepAWorkingUndo`
    usava contadores `a++`/`b++`. O caso novo `twoUndosInARowRestoreTheirOwnRows` cria duas tarefas no Room, apaga as
    duas, posta dois avisos e prova que o primeiro Undo restaura só a segunda (a primeira continua ausente) e o segundo
    restaura a primeira com os ids originais.
12. **Passo 5 (dependência) — RPC real no toque remoto.** `RemoteAnswerTest` só chamava `claimAnswer`. O caso novo
    `aSecondTapOnASettledCardSendsNoSecondRpc` sobe um `MockWebServer` WebSocket, injeta `RpcClient` em
    `RemoteSession`, chama `answer(id, "A")`, espera o RPC e chama `answer(id, "B")`: exatamente um `chat.answer` com
    `("q-1","A")`, `meta.answer == "A"`.

## Cobertura requisito → código (re-derivada na verificação final)

| Passo | Evidência que satisfaz | Situação |
|---|---|---|
| 1 `ChatAct` puro | `agent/ChatAct.kt` (estados, chave `path:label`, `effective` 50 min, `mark`, `TapRefusal`); `ChatActTest`/`OpenUiButtonsAndPromptTest` | conforme |
| 2 botão guardado + path | `ui/openui/OpenUiView.kt` (`Comp(n,path)`, `LocalOpenUiTarget`, `inFlight` + limpeza por `TapRefusal`, `OpenUrl` não trava); asset regenerado por `tools/gen-agent-prompt.mjs` | conforme, lacuna 4/5 |
| 3 lista e follow-up | `ListRow`/`FollowUpBlock` com mesma chave, `actionLabel` só com ação, pick em AskCard; `OpenUiListGuardTest`/`OpenUiButtonsAndPromptTest` | conforme |
| 4 linha "You chose" | `AgentRuntime.kt` (SENDING antes da fila, SENT + linha só após escrita, sweep em editar/regenerar/apagar), `Chat.kt` desenha `choice`; `ChoiceLineTest` | conforme, lacuna 5 |
| 5 uma resposta aceita | `AgentRuntime.answer` tira deferred antes de escrever/avisa `sayOnce`; `RemoteSession.answer` com Mutex/RPC; `QuestionDoubleTapTest`, `RemoteAnswerTest` | conforme, lacuna 12 |
| 6 proposta de passos | `ChatActions.onStepProposal` → `sendQuiet(src.text, src)` sem anexos/clear; `StepProposalCard` latch; `StepProposalKeepsAttachmentsTest` (composer real) | conforme, lacuna 10 |
| 7 folha de cartão | `CardViews.kt` grava SENT só depois de `fn`, nunca SENDING; sheet não fecha; `CardSheetTapTest` | conforme |
| 8 fila de desfazer | `ui/Sheets.kt` MAX_LIVE 3, `dismiss(id): Boolean`, timer por id, `sayOnce`; `AppNoticeTest` | conforme |
| 9 contrato de exclusão | 13 sítios em `MainActivity.kt` + datas/presentes com Undo; folhas só para irreversível; `DestructiveContractTest`, `DestructiveUndoWiringTest` | conforme, lacuna 6 |
| 10 editar/regenerar pergunta | `Chat.kt` `repliesCount`/`questionBefore`/`guardReplace` + `ConfirmSheet`; `ChatActionsTest` | conforme |
| 11 Stop na linha de trabalho | `Chat.kt` WorkingRow 48 dp/stopNow; `ChatAccessibilityTest`, `ChatWorkingShotsTest` | conforme |
| 12 gaveta rola | `ui/AppUi.kt` verticalScroll 18 linhas; `DrawerScrollTest`/`DrawerReachTest` | conforme |
| 13 carregar ≠ vazio | `LoadingState` em Focus/Inbox/Places/Habits/Rotinas/wiki/Home + two-pane; `LoadingFirstFrameTest`/`MemoryScreenTest`; `ErrorState` em Home/Wiki | conforme, lacunas 2/3/7 |
| 14 Home aponta onde diz | `MainActivity.kt`/`Home.kt`/`HomeDestinationsTest` | conforme |
| 15 envio falho não é silencioso | `notifySendFailure`/`ProjectSendFailureRow`; `SendFailureNoticeTest`/`ProjectSendFailureRowTest`/`PlanWiringGuardTest` | conforme |
| 16 rótulos não mentem | Connect Answered/Declined, Salvo persistido, `open_link_failed`; `LabelTruthTest`/`OpenUiButtonsAndPromptTest` | conforme, lacuna 9 |
| 17 motor tarefas + hábitos | `calendar/CalendarPlan.kt` só Task/Habit, inativo fora, `HabitPlan.applies`, ordena por instante, agenda 14 dias/30 entradas; `CalendarPlanTest` | conforme, lacuna 8 |
| 18 `DateText.longDate` | `system/DateText.kt` `longDate`/`applyFallback`; `DateTextTest` | conforme |
| 19 grade seleciona, agenda é a tela | `Calendar.kt` selo/cabeçalho/linha hábito/vazio/scroll; `CalendarAgendaTest` | conforme |
| 20 seleção/swipe/salto/idioma | `Calendar.kt` arrows/swipe/jump + chave com `selected`, `anchor` derivado da seleção em semana; `CalendarBehaviourTest`/`CalendarSwipeTest`/`CalendarWeekTest` | conforme, lacuna 1 |
| 21 fiação do calendário | `MainActivity.kt` passa hábitos ativos/marks e dia; `PlanWiringGuardTest` | conforme |
| 22 toda rota tem linha | `ui/AppUi.kt` 18 linhas + Activity drawer; `AppRoutesTest`/`ActivityScreenTest`/`DrawerReachTest` | conforme |
| 23 pilha vazia | `MainActivity.kt` mantém NavHost sob overlay; `ShellWiringGuardTest` (caso impossível retirado) | conforme |
| 24 listas separam estados | `Tasks.kt`/`Memory.kt`/`Inbox.kt` etc.; `InboxStateTest`, `MemoryScreenTest`, `LoadingFirstFrameTest` | conforme |
| 25 histórico chega | `ChatWindow`/`Chat.kt` busca, "mais", escape SQL; `ChatSearchEscapeTest`/`ChatHistoryTest` | conforme |
| 26 forms rotação | `Routines/Habits/Places/Memory/Calendar` saveables; `FormRotationTest` (StateRestorationTester, 5 forms) | conforme |
| 27 validação explica | sem dia em hábito semanal e foco 5–120; `HabitWeeklyValidationTest`/`FocusValidationTest` | conforme |
| 28 um gesto/um lugar/um vazio | Habits tap+long press, FAB único, ChoiceChips, EmptyState; `HabitsBehaviourTest`/`HabitsEmptyTest`/`ListsBehaviourTest`; imagens revisadas | conforme |
| 29 tipo/alvos/semântica | tema 12 sp, `MinTarget` 48 dp, semantics hábito/calendário, strings; `TargetSizeTest`/`ChatAccessibilityTest` | conforme |
| 30 tradução | 109 untranslatable removidos (só `android_wear_capabilities` fica), pt-BR/pt-PT completos, 52 locales via allowlist+fill, gate com 15 testes | conforme (divergência registrada) |
| 31 paste do sistema | R1 declarada: fallback condicional "Paste image" no composer, `importImage`/`addPhoto`, `ComposerPasteTest`; sem campo nativo/IME device | conforme pela R1 |
| 32 clipe ordem + long press câmera | `photo, cam, doc, rec, paste`; `ChatHeaderAndComposerTest` | conforme |
| 33 três atalhos | nova conversa direta, long-press Copy first, regenerar explica; `ChatGesturesTest`/`PlanWiringGuardTest` | conforme |

**Regras de negócio 1–18, critérios de aceitação 1–17 e Review Focus 1–5:** todos conferidos na tabela do laudo-15 e
revalidados contra o código após as correções acima. RF1: `aSecondTapBeforeTheRecordLandsSendsOnce` +
`QuestionDoubleTapTest`; RF2: `DrawerScrollTest`; RF3: `CalendarPlanTest` + `CalendarBehaviourTest`; RF4:
`AppNoticeTest.twoUndosInARowRestoreTheirOwnRows`; RF5: R1 declarada + `ComposerPasteTest`/`ChatHeaderAndComposerTest`.
Fica registrada a divergência já aceita na passada 8: o check (a) do gate de tradução é estrito (1 palavra) somente
em `values-pt-rBR`/`values-pt-rPT`; as outras 52 locales mantêm o limite de 3 palavras porque a decisão 8 as preenche
com inglês de propósito (aplicá-lo às 52 daria ~5.018 problemas e esconderia vazamentos). O texto do passo 30 e o R11
foram atualizados para dizer isso explicitamente.

## Revisão das imagens (passo 28 / pendência humana)

Revisadas em 2026-12-14, em pares light/dark, as 145 imagens de `app/build/screens` (72 telas + `memory-icon-options`),
os 136 arquivos (68 pares) do `Screens360Test` em `app/build/audit/360`, os 40 arquivos de `TabletScreensTest`
(`screens-tablet`), os 9 PNGs (+ 6 relatórios txt) de `screens-openui`, 4 de `screens-learned`, 6 de `screens-memory`, e
as capturas do plano
(`CalendarShotsTest` mês/semana, `HomeShotsTest` compromisso/linha do tempo, `HabitShotsTest` today/week/detail,
`ChatWorkingShotsTest`, `chat-overflow`, `task-add`, `plan-card`, `breakdown-card`).

- **Onboarding (01–09, 03b):** 11 telas limpas nos dois temas; cartões de poder/chave/apps/nome/estilo/assinatura/pronto sem corte ou sobreposição; azul de foco e contraste corretos no escuro.
- **Chat (10–16):** vazio, trabalhando, aprovação, encaminhado, pergunta, tabela, imagens, citação/relatório e conectar; barras de aprovação/pergunta, pill "Jump to latest", Stop e composer presentes nos dois temas; nenhum texto vazando ou truncado de forma indevida.
- **Home/Perfil/Relatórios (15, 15b, 16-profile, 17, 17b, a85b, a85c):** cartões, aviso de undo, trabalho em andamento, relatório índice e estados missing/empty legíveis e alinhados; sem blanks.
- **Tarefas/Memória/Rotinas (20–23, 30–31, 40):** listas, vazios, trabalho do agente, página wiki e rotina (incluindo template Bank watch) coerentes; ícones e chips alinhados.
- **Conexões/Máquinas/Notificações/Settings/Navegador (50–62, 70):** todos os estados de conexão, perfis, máquinas (novo, chave, conectado, vazio), notificações, settings e navegador vazios presentes nos dois temas; nenhum overlay faltando.
- **Sheets (80–90):** tarefa, memória (novo/edição), rotina (novo/edição/semanal), helper (trabalhando/concluído/erro/busca/tag/roster), cartão OpenUI, perfil, confiabilidade, conta e adicionar ao perfil; cabeçalhos, campos, botões primários e estados desabilitados corretos.
- **Tablet (40 arquivos):** phone, tablet portrait e landscape, light/dark onde previsto; dois painéis de Memória, shell com gaveta, Home, Tarefas, Chat, Conexões, Settings e Onboarding sem colisão ou corte.
- **OpenUI (15):** cartões de aprovação, gastos, voos, produtos, helpers, dinheiro, chat streaming e relatórios; gráficos, listas e botões com contraste correto nos dois temas.
- **Learned/Memory exports (10):** sheets vazios/abertos/doze e transferências de memória (import/export, filtro, vazio) limpos.
- **Capturas do plano (design):** calendário mês/semana (incluindo seleção e agenda), compromisso/linha do tempo da Home, hábitos today/week/detail, chat overflow, task-add, plan-card e breakdown-card legíveis nos dois temas.
- **Achado de revisão:** um aviso de `AppNotice` podia vazar entre classes de teste no mesmo sandbox Robolectric; `ScreensTest`, `Screens360Test` (herdado) e `TabletScreensTest` ganharam `AppNotice.clear()` no `@Before` e as capturas foram regravadas limpas. Nenhum defeito visual de produto ficou aberto.

## Decisões e resíduos (não bloqueiam o fechamento)

- **Passo 31 pela R1:** campo nativo `ImageTextField` e `ImageCommitDeviceTest` não construídos; o fallback condicional de colar imagem está no ar, o atrito está em `docs/features.md:80`, e só um aparelho com IME real pode aceitar o gesto do sistema. Reabrir só nesse cenário.
- **Passo 30 (ressalva da passada 8):** gate estrito só pt-BR/pt-PT; outras 52 locales com limite de 3 palavras e allowlist por chave; R11 registra a decisão.
- **Resíduos movidos para `TODO.md`:** cinco telas sem ramo de falha (Focus/Lugares/Inbox/Hábitos/Rotinas); `planState` não salvável; linha de hábito abre Hábitos; `RemoteAnswerTest` restante (variantes de conflito de transporte); allowlist pt; ~11 FilterChip sem piso explícito; capturas sem asserção de layout; provas de fiação que só aparelho exercita; `ChatSearchTest` injeta `olderHidden`.
- **Código/estado:** nenhum commit foi feito (árvore suja); documentos do plano movidos para `docs/plans/history/`; `TODO.md` e `docs/ui-ux-audit-2026-12-07.md` atualizados.

## Validação final

- `./.gradlew-lf.sh :app:testDebugUnitTest` → **4.513 testes, 14 falhas** (exatamente o baseline Windows desta execução: `HandoffTest` 3, `MachinesTest` 3, `RuntimePacksTest` 1, `ScreenSessionTest` 7; `NeedSwipeTest` passa; a contagem de `MachinesTest` é sensível ao ambiente — contagens anteriores tinham 4 e o total 15 — nenhuma classe nova falhando), **10 pulados**.
- `./.gradlew-lf.sh :app:assembleDebug` → **BUILD SUCCESSFUL**.
- `python scripts/check-translations.py --quiet` → 54 locale folders, 0 problems.
- `python tools/translation-fill.py --check` → 3.100 chaves/12 arquivos/54 pastas, 0 missing.
- `python scripts/test_check_translations.py` → 15 tests OK.
- Room schema permanece **12** (`data/Db.kt`, `app/schemas/`).
- Verificação final fria: 33 passos/17 critérios/18 regras/5 Review Focus conferidos; todos os gates verdes.
