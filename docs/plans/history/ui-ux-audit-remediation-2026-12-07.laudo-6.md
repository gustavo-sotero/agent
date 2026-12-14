# Laudo — auditoria fria (passada 6) do plano de remediação UI/UX

- **Spec:** `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos, ondas 1–5 + parte D).
- **Data:** 2026-12-08, sessão nova (skill `analyze-implementation`), sem o transcript da implementação.
- **BASE:** não existe; a árvore está suja por desenho (638 entradas em `git status --porcelain`), `HEAD = 39ad9ea`. A auditoria cobriu o estado inteiro da árvore, não um diff.
- **Método:** cada passo foi re-derivado da spec e do código, nunca do cabeçalho de status nem das passadas anteriores. Cinco missões de leitura paralelas (passos 1–8/10/16; 8/9/11–15; 17–21; 22–25/33; 26–32) levantaram evidência `arquivo:linha`, e cada teste citado foi aberto para responder se a sua asserção pode falhar. As correções desta passada foram feitas em código e provadas por teste novo ou reforçado; a validação está no fim.

## 1. Veredito

**Sem lacunas funcionais abertas.** Nenhuma lacuna crítica ou alta sobreviveu à passada; o que resta é declarado e tem dono (seção 4): uma decisão do §3 sem passo que a implemente, o fallback R1 do passo 31, um caso de validação do passo 23 que não pode ser escrito sem mentir, itens de idioma fora da lista do passo 29 e a revisão humana das imagens.

Dos 33 passos, 32 estão satisfeitos e provados por teste que pode falhar; o 23 está satisfeito no seu *What* (o `NavHost` saiu do `key(epoch)` e a recuperação navega para o chat) com o caso extra da validação retirado por impossibilidade técnica, provada abaixo. O passo 31 está fechado pelo seu próprio R1, com o atrito registrado em `docs/features.md:80`.

## 2. Cobertura requisito → código

| # | Passo | Veredito | Evidência |
|---|---|---|---|
| 1 | Estado do toque em helpers puros | satisfeito | `agent/ChatAct.kt` (`key`, `state`, `effective`, `mark`, `choiceText`, `STALE_SENDING_MS`); `ChatActTest` 7 casos |
| 2 | Botão do card com caminho, trava e rótulo | satisfeito | `ui/openui/OpenUiView.kt:424-475` (`latchable`, `inFlight`, rótulo mantido, estado desenhado, 52 dp), `:488-493` (OpenUrl com aviso); `assets/openui-prompt.txt:128`; `OpenUiButtonsAndPromptTest:123,133,141,163` |
| 3 | Linha de lista e follow-up com guarda | satisfeito | `OpenUiView.kt` `ListRow`/`FollowUpBlock`, caminhos `"$path/$i"` (`:122`); `OpenUiListGuardTest` 4 casos |
| 4 | Uma linha "Você escolheu", nunca no transcript | satisfeito | `agent/AgentRuntime.kt:717-734` (insere uma linha `choice`, `meta{of,key}`), `:753,:793,:821` (varredura); `Chat.kt:582-584` (texto plano, testTag `choice-$id`); `ChoiceLineTest` 5 casos, incluindo "não é entrada do modelo" |
| 5 | Card de pergunta responde uma vez | satisfeito | `AgentRuntime.kt:1157-1177` (remove antes de completar); `QuestionDoubleTapTest` 2 casos |
| 6 | Sheet do card mantém o estado enquanto vive | satisfeito | `ui/CardViews.kt:146-167` (`OpenUiTarget` local com meta na própria sheet); `CardSheetTapTest` |
| 7 | Fila de avisos (3 vivos, 10 s cada) | satisfeito | `ui/Sheets.kt:245` (`MAX_LIVE`), `:273` (`say`), `:283-311` (`dismiss(id)`, timer por aviso); `AppNoticeTest` (aviso novo não mata undo antigo, dois destrutivos seguidos, quarto derruba o mais velho) |
| 8 | Um contrato destrutivo por ação | satisfeito | `MainActivity.kt` — tarefa 1370, lista 1463, item 1512, hábito desmarcar 1558, arquivar 1579, lugar 1155, gatilho 1179, rotina 1787, memória em lista 1700, página 1766: todos `AppNotice.say(..., ui_undo, 10_000) { restore }`; `DestructiveContractTest` |
| 9 | Sheet só para irreversível; desfazer para o resto | satisfeito | `ui/screens/Memory.kt:482-487` (página ligada → `ConfirmSheet`, local → desfaz); testes novos `MemoryScreenTest.forgettingALinkedPageAsksFirstAndALocalOneJustGoes` e `forgettingALocalPageDoesNotAsk` |
| 10 | Editar, reenviar e regenerar confirmam | satisfeito | `Chat.kt:662-673` (`repliesBelow`/`questionBefore`/`guardReplace`), `:705` (regenerar conta a partir da pergunta), `:740` (reenviar), `:757-768` (folha de confirmação); `ChatActionsTest.anAnswerOffersCopyShareAndRegenerate` (recusa antes, confirma depois), `ChatGesturesTest` |
| 11 | Stop na linha de trabalho | satisfeito | `Chat.kt:2032` (testTag `working-stop`, 48 dp), Send continua Send com texto (`:2185-2236`); `ChatHeaderAndComposerTest` |
| 12 | Gaveta rola e chega a Ajustes a 360 dp | satisfeito | `ui/AppUi.kt:263` (`verticalScroll`), linhas `:286-290`; `DrawerScrollTest`, `DrawerReachTest` (360×640, itera todas as linhas) |
| 13 | Carregar ≠ vazio | satisfeito | `ui/Components.kt` `LoadingState`; `LoadingFirstFrameTest` (Home, Places, Focus, Inbox, Hábitos, Rotinas, wiki). Home usa a faixa própria `commitment-loading` em vez do bloco `ErrorState` de 88 dp — divergência de mecanismo registrada, critério atendido |
| 14 | Destinos da Home | satisfeito | `Home.kt` faixa de meta → tarefas, card de compromisso → calendário, leitura falha ≠ nada (`home_commitment_failed` + Retry), `:488-526`; `HomeDestinationsTest` |
| 15 | Falha de envio fora do chat notifica | satisfeito | `ui/Composer.kt:266-272` (`notifySendFailure`), chamadas `:321,:326`; `MainActivity.kt:1224-1226`; `SendFailureNoticeTest` 4 casos; `ProjectChat` com linha fixa `project-send-failed` |
| 16 | Rótulo diz a verdade (conectar, salvar, link) | satisfeito | `chat_answered` no card de conexão; `meta.saved` no card de arquivo; `openUri` falho → aviso (`OpenUiView.kt:488-493`); `LabelTruthTest` |
| 17 | Calendário é tarefa + hábito, nunca rotina | satisfeito | `plan/CalendarPlan.kt` (`CalendarEntry.Habit` substitui `Routine`); `CalendarPlanTest` 8 casos |
| 18 | Agenda contínua, teto 30 entradas / 14 dias | satisfeito | `CalendarPlan.agenda` com `cells(from, days.coerceIn(1, 14))` e parada em `max`; `CalendarPlanTest` (teto de 14 dias provado no motor) |
| 19 | Cabeçalho do dia sem toque; contagem no dia | satisfeito | `ui/screens/Calendar.kt` `stickyHeader` com `DateText.longDate`; célula com `calendar_day_count` na fala; `CalendarAgendaTest` (5 coisas → "5", rotina nunca listada, dia vazio com as duas ações, linha abre) |
| 20 | Setas, swipe e pular para data | satisfeito | `Calendar.kt` (`down`/`up` com seleção levada e clampada, setas 48 dp, `pointerInput` com `selectedText`, `DatePickerDialog`); `CalendarBehaviourTest`, `CalendarSwipeTest`, `CalendarWeekTest` |
| 21 | Fiação da tela e strings | satisfeito | `MainActivity.kt:1393-1421` (ações, `PlanSheetHost` na rota); pt-BR/pt-PT/es presentes; 4 PNGs de calendário distintos (`CalendarWeekTest`) |
| 22 | Linhas novas na gaveta e `topLevelOf` | satisfeito | `ui/AppUi.kt:128-147` (person/→people, `TopLevelRoutes`), `:286-290`; `AppRoutesTest`, `DrawerReachTest` (igualdade de chaves impede pular linha) |
| 23 | Pilha vazia não reconstrói o app | satisfeito no What, caso extra retirado | `MainActivity.kt:972-979` (`EmptyStackScreen(onReload = { nav.navigate(ChatRoute) { popUpTo(0) } })`, `NavHost` fora de qualquer `key(epoch)`); `ShellTest:219` prova a recuperação. O caso "o contador de uma tela sobrevive" não pode existir: pilha vazia significa que a própria tela foi removida, então não há estado vivo para sobreviver; o comentário obsoleto em `:1213` remanesce |
| 24 | Inbox separa estados; Done só em Done; adicionar acima da dobra | satisfeito | `Inbox.kt:115-123` (Novo/Adiado/Feito, sem All), `:194-208` (pílula com `contentDescription`); `Tasks.kt:216`; `Home.kt:361-369`; `InboxStateTest` 3 casos, `TasksBehaviourTest`, `HomeBlocksTest.theAddTaskButtonSitsAboveTheDay` (bounds) |
| 25 | Histórico que chega; busca que diz o alcance | satisfeito | `Chat.kt:533-580` (Show older cresce, Earlier ancora, `:653-656` pílula N), `:906-915` (busca parcial + buscar tudo); `ChatWindow.kt` (`chatSearchTerm` escapa `\ % _`); `Db.kt:378-383` (`ESCAPE '\'`); `ChatWindowTest` (crescimento estrito + curinga), `ChatSearchTest`, `ChatHistoryTest` |
| 26 | Formulários sobrevivem à rotação | satisfeito | `rememberSaveable` nos cinco (rotina, hábito, lugar, gatilho, página de memória); `FormRotationTest` cobre os cinco (`StateRestorationTester`, caminho do repo) |
| 27 | Validação que se explica | satisfeito | `Habits.kt` (`primaryEnabled` exige dia em weekly, `habits_pick_day`); `Focus` mostra `focus_minutes_range`; `HabitWeeklyValidationTest` 2 casos |
| 28 | Um gesto, um lugar, um vazio | satisfeito | `Habits.kt:148` (FAB), `:306-360` (toque completa e long press abre nos dois tabs, rótulos `tasks_mark_done`/`habits_open_details`); FAB em `Tasks.kt:138`, `Routines.kt:83`, `Memory.kt:234`, `Lists.kt:82`; Places com ícone de topo (`:115`); `EmptyState` em todas as listas, com ação quando existe |
| 29 | Tipo legível, alvo alcançável, semântica honesta | satisfeito | `Eyebrow` 12 sp; `MinTarget` 48 dp; grade de hábitos com `clearAndSetSemantics`; célula do calendário fala dia+contagem e **não** duplica o texto desenhado (`Calendar.kt` `clearAndSetSemantics` no conteúdo interno + `CalendarAgendaTest`); chaves `chat_refining`, `chat_sent_as_heard`, `chat_retry_short`, `approval_recommends` (`helpers_under_a_minute` dobrado em `ui_under_a_minute`); `ChatAccessibilityTest`, `TargetSizeTest` |
| 30 | Tradução: duas causas, dois consertos | satisfeito | `check-translations.py --quiet` → 54 pastas, 0 problemas; `--only values-pt-rBR` / `-rPT` → 0 idênticos; `translation-fill.py --check` → 0 faltando |
| 31 | Imagem no compositor | fechado pelo R1 | fallback de colar entrega com o atrito e a causa em `docs/features.md:80`; campo nativo não construído porque `ImageCommitDeviceTest` exige IME real |
| 32 | Ordem da sheet de anexos; long press no clipe | satisfeito | `Chat.kt:2077-2084` (foto, câmera, documento, gravação, colar), `:2169-2179` (long press → câmera); `ChatHeaderAndComposerTest.theCameraLivesInTheAttachSheet` (agora compara bounds: Foto < Tirar foto < Documento) |
| 33 | Três atalhos sem custar pixel | satisfeito | `Chat.kt:1009-1016` (nova conversa direta, Projeto… depois), `:1180-1182` (long press → sheet), `:677-692` (Copiar primeiro, Selecionar texto, regenerar desabilitado com `chat_regen_only_last`); `ChatGesturesTest` (projeto fechado, long press pós-seleção não abre sheet, `assertIsNotEnabled`), `ChatActionsTest` |

## 3. Lacunas encontradas e fechadas nesta passada

1. **Regenerar apagava sem perguntar.** `guardReplace(answered.id)` contava respostas abaixo da *resposta*, mas o runtime apaga a partir da *pergunta*, então a própria resposta era perdida sem confirmação. `Chat.kt:670` ganhou `questionBefore(id)` e `:705` passa a perguntar quando a regeneração de fato apaga algo; `ChatActionsTest` agora exige a recusa antes e a confirmação depois.
2. **O caso de validação "memória ligada → sheet; local → desfazer" não existia.** Dois testes novos em `MemoryScreenTest` provam as duas metades (página ligada mostra `memory_linked_delete_line` e espera; local apaga direto).
3. **Hábitos e Listas ainda adicionavam pelo ícone do cabeçalho.** Passaram a usar `ExtendedFloatingActionButton` (`Habits.kt:148`, `Lists.kt:82`), como Tarefas, Rotinas, Memória e Pessoas; Places segue com ícone de topo, como o plano manda.
4. **O swipe do calendário fechava sobre a seleção antiga.** O `pointerInput` da grade não incluía `selectedText` nas chaves, então um swipe logo após tocar noutro dia usava a seleção anterior. Corrigido em `Calendar.kt`.
5. **TalkBack lia o dia duas vezes.** A célula falava "segunda, 5 coisas, 8, 5" porque o número e o selo desenhados entravam na semântica do pai. O conteúdo interno agora é `clearAndSetSemantics {}` e `CalendarAgendaTest` falha se o texto voltar a se fundir.
6. **A busca "no chat inteiro" casava `%` e `_` como curingas.** `chatSearchTerm` (`ui/ChatWindow.kt`) escapa `\`, `%` e `_`, a query ganhou `ESCAPE '\'` (`data/Db.kt:380`) e `MainActivity.kt:1256` passa pelo helper; `ChatWindowTest.aWildcardInTheTermStaysATerm` prova as quatro formas.
7. **Uma leitura lenta podia pintar resultado de um termo antigo.** `onSearchWhole` captura o termo pedido e só grava se ele ainda for o texto atual; trocar a busca também zera `searchWholeLoading`.
8. **A pílula de mensagens novas e o rótulo "Enviar para …" eram inglês fixo.** Viraram `new_below_latest`/`new_below_one`/`new_below_many` e `chat_send_to` em `values/` + pt-BR + pt-PT, distribuídos às outras 51 pastas por `translation-fill.py`; `NewBelowTest` roda em Robolectric para ler `Resources`.
9. **O histórico de foco não usava `EmptyState`.** Agora usa, com `focus_empty_line` novo nos três idiomas.
10. **Testes que não podiam falhar foram endurecidos:** crescimento do slice do histórico exige a linha acima (sem `||`), "Selecionar texto" agora marca o balão como selecionado (semântica `selected` em `Chat.kt` `longPressModifier`) e falha se a fiação `selectFor` se perder, nova conversa exige a sheet de projeto fechada, regenerar exige `assertIsNotEnabled`, o botão de adicionar da Home é comparado por bounds com o digest, a ordem da sheet de anexos é comparada por bounds, e `FormRotationTest` cobre lugar e gatilho (os dois que faltavam dos cinco do passo 26).
11. **Apagar uma página local acontecia durante a composição.** O ramo local chamava `onDelete` dentro do `if (confirmingDelete)` da composição (escrita de estado em composição), o que impedia o teste recém-escrito de ver a página sair de forma determinística. A decisão passou para o clique em "Esquecer": página ligada abre a sheet, página local é apagada ali mesmo, com desfazer no aviso (`ui/screens/Memory.kt`).
12. **Modo de seleção agora é dito ao TalkBack.** `longPressModifier` aplica `selected = selecting`, então o balão em modo de seleção é anunciado como selecionado em vez de parecer um alvo de ação; é o sinal que o teste usa, já que o Robolectric não consegue pressionar dentro da seleção (o *popup* do ampliador NPEia no shadow).

## 4. Lacunas e ressalvas abertas (com dono)

| Severidade | Item | Por que fica |
|---|---|---|
| Declarada | Passo 31: campo nativo de imagem | R1 do próprio plano; aceitação é só em aparelho com IME real. Fallback entrega e o atrito está em `docs/features.md:80` |
| Humana | Revisão visual das imagens re-gravadas de `ScreensTest`/`Screens360Test` | Artefato de revisão, não de teste; o plano exige o diff no PR |
| Baixa | Passo 23: caso "o contador sobrevive" não escrito | Pilha vazia remove a tela: não há estado interno para sobreviver, e escrever o teste seria encenar. O What do passo está cumprido e a recuperação é provada por `ShellTest` |
| Baixa | "Long press fica livre" no modo de seleção é provado por código, não por gesto | O Robolectric não consegue pressionar dentro da seleção: o *popup* do ampliador estoura NPE no shadow (`Magnifier$InternalPopupWindow.destroy`). O teste prova a entrada em seleção (sheet fechada + balão marcado `selected`) e a guarda `selecting` está em `Chat.kt` `longPressModifier`; num aparelho o gesto é o do sistema |
| Baixa | `guardReplace` conta apenas as respostas na fatia carregada | Uma resposta fora da janela carregada seria apagada sem pergunta; a janela é de 120 mensagens e o caso exige rolagem muito antiga + editar |
| Baixa | Calendário: data escolhida no "pular para" não é asserida; clamp de fim de mês não tem teste; selo desenhado é asserido pela fala | Cobertura de detalhe; o comportamento visível está provado |
| Baixa | `FollowUpBlock` não tem a guarda `picking`/`tellsAgent` | Inalcançável hoje (nenhum uso dentro de uma escolha aberta); registrado |
| Baixa | `UserBubble`/`AgentMessage(selecting = true)` como padrão | Seguro pelo único call site, mas um call site novo silenciosamente volta a selecionar tudo |
| Informativo | Inglês fixo fora da lista do passo 29: frase do card de aprovação (`ApprovalCard.kt:99-101`), linhas do log de atividade (`InboxTriage.kt:52,96`, `Overnight.kt:120,125`, `Routines.kt:300,321,326,330`), fallbacks do `AgentRuntime` | Não são as strings que o passo nomeia; traduzir agora seria escopo novo |
| Informativo | Decisão §3 nº 17 (hábitos não devidos hoje, esmaecidos) não tem passo que a implemente | O código atual corresponde à frase de veto; fica como decisão sem dono para a próxima rodada |
| Informativo | `chat_opened_sign_in` ficou morta em 55 pastas + allowlist | Limpeza opcional |
| Informativo | Pessoas e Atividade filtram com `FilterChip` (≥48 dp, localizado), não com o `ChoiceChips` compartilhado | Fora do `Where` do passo 28; mesma linguagem visual |
| Informativo | `topLevelOf("link")` → chat, enquanto `"linked"` → Ajustes | `AppUi.kt:145` documenta links/chamadas como intencionais |

## 5. Validação

- Conjunto dirigido (19 filtros, cobrindo todos os arquivos tocados): os primeiros arquivos falharam só onde os testes novos ainda estavam errados — corrigidos — e a rodada final de `ChatGesturesTest` + `MemoryScreenTest` + `ChatAccessibilityTest` passou com 15 testes verdes. `FormRotationTest` cobre agora os cinco formulários.
- Suíte completa `:app:testDebugUnitTest`: **4403 testes, 15 falhas — exatamente a linha de base do Windows** (`HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7). Uma execução intermediária somou uma décima sexta falha isolada, `VoiceNoteIntegrationTest.bubbleLeavingCompositionDoesNotStopPlayback`, que passou 4/4 na sequência e na execução final: o arquivo não está na árvore suja (`git status` limpo; último commit `75b5e80` da feature de voice notes) e `VoiceBubble` não foi tocado nesta passada — instabilidade de tempo sob carga, não regressão. A linha de base medida é 15, não as 18 em cinco classes que o cabeçalho do plano registrava (o `NeedSwipeTest` 3 deixou de falhar).
- `:app:assembleDebug`: BUILD SUCCESSFUL.
- `python scripts/check-translations.py --quiet`: 54 pastas, 0 problemas, exit 0.
- `python tools/translation-fill.py --check`: 0 chaves faltando.
- Guards de tradução por locale: `--only values-pt-rBR` e `--only values-pt-rPT` → `ok`, 0 problemas (nenhum valor idêntico ao inglês).

## 6. O que segue com o dono

1. Revisar o diff das imagens re-gravadas (passo 28) e aprovar.
2. Decidir sobre a decisão §3 nº 17 (hábitos não devidos no Today): implementá-la exige um passo novo, porque nenhum dos 33 a cobre.
3. Opcional: remover `chat_opened_sign_in` das 55 pastas e do allowlist.
