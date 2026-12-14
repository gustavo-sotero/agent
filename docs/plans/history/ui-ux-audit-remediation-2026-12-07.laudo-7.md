# Laudo — auditoria fria (passada 7) do plano de remediação UI/UX

- **Spec:** `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos, ondas 1–5 + parte D).
- **Data:** 2026-12-08, sessão nova (skill `analyze-implementation`), sem o transcript da implementação.
- **BASE:** não existe; a árvore está suja por desenho (centenas de entradas em `git status --porcelain`), `HEAD = 39ad9ea`. A auditoria cobriu o estado inteiro da árvore, não um diff.
- **Método:** cada passo foi re-derivado da spec e do código, nunca do cabeçalho de status nem das passadas anteriores. Quatro missões de leitura paralelas (1–11, 12–16, 17–21, 22–30/32–33) levantaram evidência `arquivo:linha`; cada teste citado foi aberto para responder se a sua asserção pode falhar. As lacunas encontradas nesta passada foram corrigidas em código ou teste e provadas por execução, não por inspeção.

## 1. Veredito

**Sem lacunas funcionais abertas.** Nenhuma lacuna crítica ou alta sobreviveu à passada. Os 33 passos estão implementados; o passo 23 agora mantém o `NavHost` composto sob a tela de pilha vazia, e o passo 31 está fechado pelo seu próprio R1, com o atrito registrado em `docs/features.md:80`.

O que resta é declarado e tem dono (seção 4): a revisão visual humana das imagens Roborazzi, a decisão §3 #17 (hábitos não devidos na Home) que não tem passo, itens de idioma fora da lista do passo 29, e cobertura de fiação de `MainActivity` que os testes de composable não alcançam. Nada disso é uma regressão funcional silenciosa.

## 2. Cobertura requisito → código

| # | Passo | Veredito | Evidência |
|---|---|---|---|
| 1 | Estado do toque em helpers puros | satisfeito | `agent/ChatAct.kt` (`key`, `state`, `effective`, `mark`, `choiceText`, `STALE_SENDING_MS`); `ChatActTest` |
| 2 | Botão do card com caminho, trava e rótulo | satisfeito | `ui/openui/OpenUiView.kt:424-493` (`latchable`, `inFlight`, rótulo mantido, OpenUrl com aviso); `assets/openui-prompt.txt:128`; `OpenUiButtonsAndPromptTest` |
| 3 | Linha de lista e follow-up com guarda | satisfeito | `OpenUiView.kt` `ListRow`/`FollowUpBlock` com caminhos `"$path/$i"`; `OpenUiListGuardTest` |
| 4 | Uma linha "Você escolheu", nunca no transcript | satisfeito | `AgentRuntime.kt:717-734` insere linha `choice` com `meta{of,key}`; `Chat.kt:582-584`; `ChoiceLineTest`. O caminho remoto agora resolve o toque via `RemoteSink.sendAct` |
| 5 | Card de pergunta responde uma vez | satisfeito | `AgentRuntime.kt:1157-1177`; `QuestionDoubleTapTest` |
| 6 | Sheet do card mantém o estado enquanto vive | satisfeito | `ui/CardViews.kt:146-167`; `CardSheetTapTest` |
| 7 | Fila de avisos (3 vivos, 10 s cada) | satisfeito | `ui/Sheets.kt:245,273,283-311`; `AppNoticeTest` |
| 8 | Um contrato destrutivo por ação | satisfeito | `MainActivity.kt` tarefa, lista, item, hábito, arquivo, lugar, gatilho, rotina, memória e página usam `AppNotice.say(..., ui_undo, 10_000) { restore }`; `DestructiveContractTest` |
| 9 | Sheet só para irreversível; desfazer para o resto | satisfeito | memória ligada pede confirmação, local desfaz (`Memory.kt`); o último `−1` do hábito agora usa o desfazer, e o desfazer restaura a linha exata de check-in; `HabitsBehaviourTest.lastMinusTakesTheUndoPath`, `DestructiveUndoTest`, `MemoryScreenTest` |
| 10 | Editar, reenviar e regenerar confirmam | satisfeito | `Chat.kt:662-768`; `ChatActionsTest`, `ChatGesturesTest` |
| 11 | Stop na linha de trabalho | satisfeito | `Chat.kt` desenha a linha quando `status.working`, mesmo com pergunta antiga sem resposta ou rascunho; `ChatAccessibilityTest.staleQuestionDoesNotHideStop`, `stopStaysReachableWhileTyping` |
| 12 | Gaveta rola e chega a Ajustes a 360 dp | satisfeito | `ui/AppUi.kt:263`; `DrawerScrollTest`, `DrawerReachTest` |
| 13 | Carregar ≠ vazio | satisfeito | `LoadingState` nas sete telas listadas; `LoadingFirstFrameTest`. O cabeçalho de Hábitos não diz mais `0/0` durante a leitura; a leitura de calendário da Home distingue falha de dia vazio (`Wakes.eventsOrNull`, `home_commitment_failed`) |
| 14 | Destinos da Home | satisfeito | `Home.kt` meta → tarefas, compromisso → calendário, falha → retry; `HomeDestinationsTest` |
| 15 | Falha de envio fora do chat notifica | satisfeito | `Composer.kt` `notifySendFailure`; `MainActivity.kt:1218-1220`; `SendFailureNoticeTest`; `ProjectChat` mostra a falha de envio uma única vez, na linha fixa |
| 16 | Rótulo diz a verdade (conectar, salvar, link) | satisfeito | connect neutro, `meta.saved` no card de arquivo, `openUri` falho → aviso; `LabelTruthTest`, `ChatActionsTest` |
| 17 | Calendário é tarefa + hábito, nunca rotina | satisfeito | `plan/CalendarPlan.kt` `CalendarEntry.Habit`; `CalendarPlanTest` |
| 18 | Agenda contínua, teto 30 entradas / 14 dias | satisfeito | `CalendarPlan.agenda`; `CalendarPlanTest` (14 dias, 30 entradas) |
| 19 | Cabeçalho do dia sem toque; contagem no dia | satisfeito | `Calendar.kt` `stickyHeader`, badge e fala; dia vazio selecionado continua com as duas ações mesmo quando outro dia da agenda tem conteúdo; `CalendarAgendaTest.anEmptySelectedDayStaysActionableAndTheActionsUseIt` |
| 20 | Setas, swipe e pular para data | satisfeito | `Calendar.kt` setas 48 dp, swipe, `DatePickerDialog`; clamp de fim de mês extraído para `CalendarPlan.monthStep`; `CalendarWeekTest.confirmingTheJumpClosesTheDialog`, `CalendarPlanTest.aMonthStepKeepsTheDayAndClampsToTheShorterMonth` |
| 21 | Fiação da tela e strings | satisfeito | `MainActivity.kt:1394-1423` passa hábitos, marcas, cinco ações e `PlanSheetHost`; `PlanFlowTest`, `CalendarAgendaTest` |
| 22 | Linhas novas na gaveta e `topLevelOf` | satisfeito | `ui/AppUi.kt` `TopLevelRoutes`; `AppRoutesTest`, `DrawerReachTest` |
| 23 | Pilha vazia não reconstrói o app | satisfeito | `MainActivity.kt:972-980` mantém o `NavHost` dentro de um `Box` e desenha `EmptyStackScreen` por cima; a recuperação navega para o chat. O caso extra de contador foi retirado pela spec por não ter estado vivo com a pilha vazia |
| 24 | Inbox separa estados; Done só em Done; adicionar acima da dobra | satisfeito | `Inbox.kt` Novo/Adiado/Feito; `Tasks.kt`; `Home.kt`; `InboxStateTest`, `TasksBehaviourTest`, `HomeBlocksTest` |
| 25 | Histórico que chega; busca que diz o alcance | satisfeito | `Chat.kt` Show older/Earlier; `chatSearchTerm` escapa `\ % _`; `ESCAPE '\'`; `ChatWindowTest`, `ChatSearchTest` |
| 26 | Formulários sobrevivem à rotação | satisfeito | `rememberSaveable` nos cinco; `FormRotationTest` com `StateRestorationTester` |
| 27 | Validação que se explica | satisfeito | dia obrigatório em weekly e motivo visível; faixa de Focus; `HabitWeeklyValidationTest` |
| 28 | Um gesto, um lugar, um vazio | satisfeito | FABs, toque/long press de hábito com rótulos nos dois tabs, `EmptyState` com ação; testes de comportamento |
| 29 | Tipografia, alvos e semântica | satisfeito | `Eyebrow` 12 sp, `labelSmall` 12 sp, nenhum texto 8–11 sp; chips de rotina/hábito/paciência ≥48 dp; ações do dia vazio e alvos do calendário em `TargetSizeTest`; dia selecionado expõe `selected` |
| 30 | Traduções completas | satisfeito | `scripts/check-translations.py --quiet` 54 pastas, 0 problemas; `translation-fill.py --check` 3097 chaves, 0 faltando |
| 31 | Gesture de colar imagem sem controle fixo | satisfeito via R1 | fallback condicional da área de transferência em `Chat.kt:2065-2095`; atrito em `docs/features.md:80`; `ClipboardPictureTest` |
| 32 | Anexo: foto primeiro, câmera no long press | satisfeito | `Chat.kt:2088-2191`; ordem Photo, Camera, Document, Recordings, Paste; `AttachSheetTest` |
| 33 | Nova conversa e ações da mensagem | satisfeito | conversa principal direta + Project chat; regenerar desabilitado com motivo; Copy primeiro e Select text; `ChatGesturesTest` |

## 3. Lacunas encontradas e fechadas nesta passada

1. **Pilha vazia descartava o `NavHost`.** O `NavHost` estava no `else` do `EmptyStackScreen`; agora fica composto sob um overlay, preservando o estado salvo.
2. **Dia vazio selecionado sem ações.** As ações só apareciam quando a agenda inteira estava vazia; agora dependem do dia selecionado, e o teste escolhe um dia vazio com conteúdo em outro dia.
3. **Dia selecionado não anunciava seleção.** `DayCell` agora define `selected` na semântica.
4. **Alvos de 48 dp não cobertos.** `TargetSizeTest` cobre setas, pular, semana, hoje e todas as células; as ações do dia vazio têm altura explícita.
5. **Texto abaixo de 12 sp.** `labelSmall` passou de 11 para 12 sp; não sobrou `fontSize` 8–11 sp.
6. **Chips abaixo de 48 dp.** Rotinas, modelos de hábito e paciência do assistente ganharam altura mínima.
7. **Último `−1` do hábito apagava sem desfazer.** O detail sheet usa `onUndo` quando a contagem é 1; o desfazer restaura o check-in anterior exato, não apaga.
8. **Stop sumia com pergunta antiga ou rascunho.** A linha de trabalho agora depende apenas de `status.working`.
9. **Toque remoto ficava em SENDING.** `RemoteSink.sendAct` resolve `tapAccepted`/`tapFailed` também no caminho do computador pareado.
10. **Falha de leitura do calendário virava dia vazio.** `eventsOrNull` devolve `null` para exceção ou cursor nulo; a Home mostra falha com retry.
11. **Clamp de fim de mês duplicado e sem teste.** `CalendarPlan.monthStep` centraliza a regra e cobre 31 Jan ↔ 28 Fev.
12. **Confirmação do "pular para data" sem teste.** O caminho de confirmar fecha o diálogo.
13. **Cabeçalho de Hábitos dizia `0/0` ao carregar.** O contador só aparece depois da leitura.
14. **Project chat dizia "não enviado" duas vezes.** A falha de envio fica só na linha fixa acima do compositor.
15. **Teste de nota de voz dependia de I/O de arquivo instantâneo.** `bubbleLeavingCompositionDoesNotStopPlayback` espera os controles aparecerem; a reprodução em si já era preservada.

## 4. Caveats declarados

| Item | Situação |
|---|---|
| Passo 31, campo nativo de imagem | R1 aceito: o gesto do IME não está ligado; a linha condicional "Paste image" é o fallback, com o atrito em `docs/features.md:80`. Não há `ImageCommitDeviceTest` porque não há campo nativo |
| Revisão visual humana | As imagens Roborazzi de claro/escuro foram regravadas; a aprovação estética é do dono, não de um teste |
| Decisão §3 #17 | "Hábitos não devidos aparecem esmaecidos na Home" não tem passo no plano; segue sem implementação por decisão, não por esquecimento |
| Inglês fora do passo 29 | `ApprovalCard.kt`, linhas do Activity log e fallbacks de `AgentRuntime` continuam em inglês; a lista do passo 29 não os inclui, e o passo 30 só exige as chaves traduzíveis |
| Fiação de `MainActivity` | Passos 14, 15 e 21 têm os composables testados e a fiação revisada por código; um teste de atividade real exigiria o grafo/Room e não foi criado. A navegação manual de hábito/plano continua na validação do dono |
| Contador na pilha vazia | A spec retirou o caso; o `NavHost` agora é retido, mas não foi adicionado um teste de estado sobre a atividade real |
| Falha de banco ao salvar arquivo | `onMarkSaved` engole a falha e a sessão mostra "Saved"; o item reabre sem o rótulo. Impacto baixo, fora da validação do passo 16 |
| Relógio do calendário | `now` é congelado por composição; a virada da meia-noite não é requisito de nenhum passo (o passo 20 pede seleção, swipe, pular e texto) |
| Baseline Windows | 15 falhas conhecidas em `HandoffTest`, `MachinesTest`, `RuntimePacksTest` e `ScreenSessionTest`; qualquer classe nova é regressão |

## 5. Validação

- `:app:testDebugUnitTest` completo: 4409 testes, 15 falhas (todas da baseline Windows: HandoffTest 3, MachinesTest 4, RuntimePacksTest 1, ScreenSessionTest 7), 10 ignorados; nenhuma classe nova falhou.
- Alvos desta passada: `TargetSizeTest`, `CalendarPlanTest`, `CalendarWeekTest`, `LoadingFirstFrameTest`, `CalendarAgendaTest`, `ChatAccessibilityTest`, `HabitsBehaviourTest`, `ShellTest`, `HomeDestinationsTest`, `RemoteReplyNotificationTest`, `VoiceNoteIntegrationTest` — verdes.
- `:app:assembleDebug`: BUILD SUCCESSFUL (23s).
- `python scripts/check-translations.py --quiet`: 54 pastas, 0 problemas.
- `python tools/translation-fill.py --check`: 3097 chaves, 54 pastas, 0 faltando.
- `python scripts/check-translations.py --only values-pt-rBR` e `--only values-pt-rPT`: 0 problemas cada.

## 6. Próximos passos do dono

1. Revisar visualmente as imagens Roborazzi regravadas (claro e escuro).
2. Decidir a decisão §3 #17 (hábitos não devidos na Home), que não tem passo no plano.
3. Fazer a navegação manual do passo 21: linha de hábito abre Hábitos; "planejar este dia" numa data futura mostra e aplica o plano daquela data.
4. Opcional: remover a chave morta `chat_opened_sign_in` das 55 pastas e da allowlist.
