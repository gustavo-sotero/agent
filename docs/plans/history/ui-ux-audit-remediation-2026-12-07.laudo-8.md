# Laudo — auditoria fria (passada 8) do plano de remediação UI/UX

- **Spec:** `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos, ondas 1–5 + parte D).
- **Data:** 2026-12-08, sessão nova (skill `analyze-implementation`), sem o transcript da implementação.
- **BASE:** não existe; a árvore está suja por desenho (643 entradas em `git status --porcelain`), `HEAD = 39ad9ea`. A auditoria cobriu o estado inteiro da árvore, não um diff.
- **Método:** os 33 passos foram re-derivados da spec e do código, nunca do cabeçalho de status nem das passadas anteriores. Seis missões de leitura paralelas levantaram evidência `arquivo:linha` (passos 1–5, 6–11/15/16/33, 12–14/22–25, 17–21, 26–32 e o corte transversal); cada teste citado foi aberto para responder se a sua asserção pode falhar. As lacunas encontradas nesta passada foram corrigidas em código ou teste e provadas por execução, não por inspeção.

## 1. Veredito

**Sem lacunas funcionais abertas.** Nenhuma lacuna crítica ou alta sobreviveu à passada. Os 33 passos estão implementados; o passo 23 mantém o `NavHost` composto sob a tela de pilha vazia e essa estrutura passou a ter guarda de regressão; o passo 31 está fechado pelo seu próprio R1, com o atrito registrado em `docs/features.md:80`.

O que resta é declarado e tem dono (seção 4): a revisão visual humana das imagens Roborazzi, a decisão §3 #17 (hábitos não devidos na Home), itens de idioma fora da lista do passo 29, cobertura de fiação de `MainActivity` que os testes de composable não alcançam, e a linha de base do Windows. Nada disso é uma regressão funcional silenciosa.

## 2. Cobertura requisito → código

| # | Passo | Veredito | Evidência |
|---|---|---|---|
| 1 | Estado do toque em helpers puros | satisfeito | `agent/ChatAct.kt` (`key`, `state`, `effective`, `mark`, `choiceText`, `STALE_SENDING_MS = 30 min`); `ChatActTest`; sem imports Android |
| 2 | Botão do card com caminho, trava e rótulo | satisfeito | `ui/openui/OpenUiView.kt:425-475` (`picking`, `tellsAgent`, `latchable`, `inFlight`, rótulo mantido, `OpenUrl` com aviso); `assets/openui-prompt.txt:128`; `OpenUiButtonsAndPromptTest` (inclui “um toque por botão” e o segundo toque na mesma janela) |
| 3 | Linha de lista e follow-up com guarda | satisfeito | `OpenUiView.kt:561-...` (`ListRow` com `picking`/`tellsAgent`) e `:531-559` (`FollowUpBlock` agora com a mesma guarda de `LocalOpenUiPick`); `OpenUiListGuardTest`, casos novos em `OpenUiButtonsAndPromptTest` |
| 4 | Uma linha “Você escolheu”, nunca no transcript | satisfeito | `AgentRuntime.kt:691-720` grava `SENDING` antes de enfileirar; `:723-731` insere linha `kind="choice"` com `meta{of,key}` e deduplica por `choiceOf`; `Chat.kt` desenha a linha; `ChoiceLineTest` |
| 5 | Card de pergunta responde uma vez | satisfeito | `AgentRuntime.kt:1163-1183` remove o pendente antes de escrever; sem pendente não grava `meta.answer` e avisa (`question_no_longer_waiting`); `QuestionDoubleTapTest` |
| 6 | Sheet do card mantém o estado enquanto vive | satisfeito | `ui/CardViews.kt` usa `remember(c.id)` para o meta do sheet; `CardSheetTapTest` |
| 7 | Fila de avisos (3 vivos, 10 s cada) | satisfeito | `ui/Sheets.kt:243-290` (`MAX_LIVE = 3`, CAS, `dismiss(id)` falso quando já saiu, timer por aviso); `AppNoticeTest` |
| 8 | Um contrato destrutivo por ação | satisfeito | `AppNotice.say(..., ui_undo, 10_000) { restore }` em tarefa, lista, item, hábito, arquivo, lugar, gatilho, rotina, memória e página; `DestructiveContractTest`, `DestructiveUndoTest` |
| 9 | Sheet só para irreversível; desfazer para o resto | satisfeito | memória ligada pede confirmação, local desfaz (`Memory.kt:237,290-294`); o último “−1” do hábito usa `onUndo` e restaura o check-in exato; `HabitsBehaviourTest.lastMinusTakesTheUndoPath`, `MemoryScreenTest` |
| 10 | Editar, reenviar e regenerar confirmam | satisfeito | `Chat.kt` (`repliesBelow`/`questionBefore`, `ConfirmSheet chat_replace_turn_line`), edição em branco não salva, regenerar desabilitado com motivo; `ChatActionsTest`, `ChatGesturesTest` |
| 11 | Stop na linha de trabalho | satisfeito | `Chat.kt` desenha Stop apenas quando `status.working`, com alvo de 48 dp, mesmo com pergunta antiga ou rascunho; `ChatAccessibilityTest` |
| 12 | Gaveta rola e chega a Ajustes a 360 dp | satisfeito | `ui/AppUi.kt:263` `verticalScroll`; `DrawerScrollTest`, `DrawerReachTest` |
| 13 | Carregar ≠ vazio | satisfeito | `LoadingState` em Focus, Places, Inbox, Habits, Routines, página wiki e compromisso da Home; Inbox esconde a contagem e Places soma `placesLoading` ao primeiro frame (`testes novos em LoadingFirstFrameTest`); `Wakes.eventsOrNull` distingue falha de dia vazio |
| 14 | Destinos da Home | satisfeito | `Home.kt` meta → tarefas, compromisso → calendário, falha → retry; `HomeDestinationsTest` |
| 15 | Falha de envio fora do chat notifica | satisfeito | `Composer.notifySendFailure`; `MainActivity` liga `onFailed` uma vez; `SendFailureNoticeTest`; `ProjectChat` mostra a falha de envio uma única vez na linha fixa (`showsListProblem`), com teste |
| 16 | Rótulo diz a verdade (conectar, salvar, link) | satisfeito | connect neutro, `meta.saved` no card de arquivo, `openUri` falho → aviso; `LabelTruthTest`, `ChatActionsTest` |
| 17 | Calendário é tarefa + hábito, nunca rotina | satisfeito | `calendar/CalendarPlan.kt` só recebe `tasks`/`habits` (sem parâmetro de rotina), filtra `active` e `HabitPlan.applies`, hora ilegível → meia-noite; `CalendarPlanTest` |
| 18 | Data longa localizada | satisfeito | `DateText.longDate` (esqueleto `EEEEdMMMM`, fallback `EEEE, d MMMM`); teste do fallback via `fallbackPattern` |
| 19 | Grade é seletor; agenda com cabeçalho fixo | satisfeito | `Calendar.kt` `stickyHeader` com `DateText.longDate`, badge com contagem, dia vazio selecionado mantém as duas ações; `CalendarAgendaTest` |
| 20 | Setas, swipe e pular para data | satisfeito | `Calendar.kt` setas 48 dp, swipe, `DatePickerDialog`, clamp de mês em `CalendarPlan.monthStep`; célula de outro mês move o subtítulo junto (corrigido nesta passada); `CalendarWeekTest.confirmingTheJumpClosesTheDialog` e o caso novo de seleção por dia |
| 21 | Fiação da tela e strings | satisfeito | `MainActivity.kt` passa tarefas, `habits.filter { active }`, marcas, cinco ações (incluindo `onHabit`, `onNewTask`, `onPlanDay`) e `PlanSheetHost`; `PlanFlowTest`, `CalendarAgendaTest` |
| 22 | Linhas novas na gaveta e `topLevelOf` | satisfeito | `ui/AppUi.kt` `TopLevelRoutes` com as cinco rotas, `topLevelOf` sem cair em linha inexistente, Activity `topLevel = true`; `AppRoutesTest`, `DrawerReachTest`; botão de gaveta da Activity agora tem teste |
| 23 | Pilha vazia não reconstrói o app | satisfeito | `MainActivity.kt:972-973` compõe o `NavHost` incondicionalmente; `EmptyStackScreen` é overlay em `:2265-2270` sob `started && backEntry == null`; `ShellWiringGuardTest` (novo) falha se o grafo voltar para dentro do `else` ou for remontado; `EmptyStackTest`, `ShellTest` |
| 24 | Inbox separa estados; Done só em Done; adicionar acima da dobra | satisfeito | `Inbox.kt` Novo/Adiado/Feito com marcador e `contentDescription`; `Tasks.kt` Done separado; `Home.kt` botão acima do digest; `InboxStateTest`, `TasksBehaviourTest`, `HomeBlocksTest` |
| 25 | Histórico que chega; busca que diz o alcance | satisfeito | `Chat.kt` Show older/Earlier e pílula N com nova idade e novas mensagens; `chatSearchTerm` escapa `\ % _`, DAO com `ESCAPE '\'` e só `user/agent/report`; `ChatSearchEscapeTest` (novo, contra Room real), `ChatWindowTest`, `ChatSearchTest` |
| 26 | Formulários sobrevivem à rotação | satisfeito | `rememberSaveable` nos cinco formulários + identidade do sheet saveable; `FormRotationTest` com `StateRestorationTester` |
| 27 | Validação que se explica | satisfeito | dia obrigatório em semanal com motivo visível; faixa de Focus só no preset personalizado; `HabitWeeklyValidationTest`, `HabitsBehaviourTest` |
| 28 | Um gesto, um lugar, um vazio | satisfeito | FAB único em Tasks/Routines/Memory/People/Habits/Lists; cartão de hábito e semana com toque = concluir e long press = detalhes, com rótulos nos dois; `EmptyState` com ação onde existe adicionar (Tasks, Routines, Memory, Places); testes de comportamento novos |
| 29 | Tipografia, alvos e semântica | satisfeito | `Eyebrow` 12 sp, `labelSmall` 12 sp, nenhum texto 8–11 sp; alvos ≥ 48 dp incl. botões de resposta do chat; grade semanal fala “hábito, dia, estado”; `TargetSizeTest`, `ChatAccessibilityTest` |
| 30 | Traduções completas | satisfeito | `check-translations.py --quiet` 54 pastas/0 problemas; `--only values-pt-rBR`/`-rPT` ok; `translation-fill.py --check` 3097 chaves/0 faltando; apenas `android_wear_capabilities` continua `translatable="false"`; teste do gate cobre a ramificação estrita (1 palavra) que antes não tinha caso |
| 31 | Gesture de colar imagem sem controle fixo | satisfeito via R1 | linha condicional da área de transferência em `Chat.kt` só quando há imagem; atrito em `docs/features.md:80`; `ClipboardPictureTest` |
| 32 | Anexo: foto primeiro, câmera no long press | satisfeito | `Chat.kt:2090-2097`: Photo, Camera (long press também), Document, Recordings, Paste condicional; `ChatHeaderAndComposerTest` verifica ordem por coordenadas, ausência de Paste sem imagem e que o long press não abre o sheet |
| 33 | Nova conversa e ações da mensagem | satisfeito | conversa principal direta + Project chat como segundo item; regenerar desabilitado com motivo; Copy primeiro e “Select text”; `ChatGesturesTest` |

## 3. Lacunas encontradas e fechadas nesta passada

1. **Follow-up de um card dentro de um cartão de pergunta enviava em vez de responder.** `FollowUpBlock` não consultava `LocalOpenUiPick`; agora preenche a resposta como `ListRow`/`ActionButton`, e dois testes novos provam os dois caminhos (fora do pick: um toque, trava depois; dentro do pick: preenche, não envia).
2. **O gerador do prompt podia apagar a regra nova.** `tools/gen-agent-prompt.mjs` não continha a frase de “um toque por botão”; a frase foi adicionada à fonte para que regerar o asset não derrube `OpenUiButtonsAndPromptTest`.
3. **Falha de envio do Project chat podia ser dita duas vezes.** Extraído `showsListProblem` e o item da lista deixou de renderizar falhas de `SEND`, que ficam só na linha fixa acima do compositor; `ProjectChatStateTest` cobre os três casos.
4. **Célula de dia de outro mês movia a seleção sem mover o subtítulo.** Tocar a célula inicial/final da grade agora atualiza `monthText` quando o mês da célula difere do exibido; `CalendarSwipeTest` prova.
5. **Pular para data não tinha prova de que a seleção segue o dia escolhido.** Novo caso em `CalendarWeekTest` clica o dia no `DatePicker` (nó mesclado com a data completa), confirma e verifica a célula selecionada e a entrada daquele dia na agenda.
6. **`routineSlots` não tinha testes dos seus ramos.** Seis casos em `CalendarPlanTest`: diário, noturno, limites inclusivo/exclusivo, desabilitado, hora e dia inválidos, semanal em dois dias da semana e “at” único.
7. **A busca no histórico não provava o escape de `%`/`_`/`\` nem o filtro de tipos.** Novo `ChatSearchEscapeTest` contra `AppDb` em memória: curinga literal, sublinhado literal, barra invertida literal, só `user/agent/report` e limite por ordem.
8. **Inbox e Places não provavam que a contagem/primeiro frame esperam.** `LoadingFirstFrameTest` agora verifica a contagem de Inbox ausente durante a leitura e o estado de carregamento de Places vindo também da leitura de lugares, não só da capacidade.
9. **Activity podia voltar a desenhar seta de voltar.** Teste novo com `LocalDrawer` garante botão de menu e ausência de voltar.
10. **Folha de anexo não provava o fim da ordem nem o gesto da câmera.** `ChatHeaderAndComposerTest` verifica Document < Recordings, Paste ausente sem imagem e que o long press abre a câmera sem abrir o sheet.
11. **Gesto da semana e fala da grade sem teste de comportamento.** `HabitsBehaviourTest` prova toque = concluir (com check-in no banco), long press = detalhes, e que os sete dias anunciam o hábito e o estado de hoje.
12. **Estados vazios com ação de adicionar foram testados e revertidos.** Pôr um botão de adicionar dentro do `EmptyState` de Tasks, Routines, Memory e Places duplicava o FAB (ou o ícone do cabeçalho, em Places) e quebrava `FormRotationTest` com dois nós “New routine”/“New page”; o plano pede *um* lugar de adicionar, então o FAB/ícone continua sendo o único. O que ficou: `EmptyState` em todas as telas e o FAB sempre visível.
13. **Dois botões de resposta do chat ficavam em 44 dp.** Passaram a `MinTarget` (48 dp).
14. **Exclusão permanente de memória (> 20) não provava o sheet nem a contagem.** `MemoryScreenTest` seleciona 21, confirma que nada foi apagado antes do sheet e que o sheet apaga exatamente as 21.
15. **Pílula “N novas mensagens” não tinha teste de clique.** Novo `NewBelowPillTest`: com contagem lê “3 new messages” e com zero “Jump to latest”; ambas chamam o caminho para baixo.
16. **O portão de tradução não tinha caso para a regra estrita de 1 palavra em pt.** `scripts/test_check_translations.py` ganhou os casos vermelho (pt-BR) e verde (espanhol); roda 15 testes OK.
17. **Passo 23 dependia de uma asserção impossível.** O caso “contador sobrevive” saiu do plano e entrou `ShellWiringGuardTest`, que falha se o `NavHost` voltar para dentro do ramo da pilha vazia ou for remontado pela recuperação.
18. **Cabeçalho do plano desatualizado.** Corrigidos: linha de base (15 falhas/4 classes, sem `NeedSwipeTest`), texto do passo 23, menção a `ImageCommitTest`/`ImageCommitDeviceTest` (não construídos; R1) e a nota de que o `NavHost` era descartado.
19. **Aviso de envio sem IA podia estourar o tempo sob a suíte cheia.** `ReplyNotificationTest` esperava 20 s; com 4.436 testes em paralelo o aviso às vezes não chegava a tempo. A espera subiu para 60 s (o teste passa sozinho e em carga); nada de produção mudou.

## 4. Pendências declaradas (não são lacunas funcionais)

1. **Passo 31 — fechado pelo R1.** Sem campo nativo/`commitContent`; o fallback condicional está no ar e o atrito em `docs/features.md:80`. Reabrir exige aparelho com teclado que ofereça colar imagem.
2. **Revisão visual humana** das imagens Roborazzi re-gravadas (`ScreensTest`/`Screens360Test`, calendário, gaveta, linha de trabalho): o teste prova que as imagens existem e diferem, não que estão boas.
3. **Decisão §3 #17** (hábitos não devidos na Home, esmaecidos) não tem passo dono; o caso de hoje em Hábitos está implementado.
4. **Idioma fora da lista do passo 29:** `ApprovalCard.kt` (“That did not go through. Try again.”, “You asked for this at …”), linhas do log de Activity e fallbacks do `AgentRuntime` continuam em inglês.
5. **Fiação de `MainActivity`:** os testes de composable não compõem a rota real do calendário nem a árvore inteira; o que dá para provar sem instrumentação está provado por engine, tela e guarda estrutural.
6. **`CalendarPlan.cells` recebe `now` sem usar** (hábitos projetam em dias anteriores à criação; `createdAt` existe, mas a spec não pede o corte) e o `now` da tela é congelado por composição (vira meia-noite sem recomposição).
7. **Linha de base do Windows:** 15 falhas em quatro classes; qualquer classe nova falhando é regressão.

## 5. Validação final

- `:app:testDebugUnitTest` — 4.436 testes, 15 falhas (linha de base do Windows: `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7); nenhuma classe nova falhando.
- `:app:assembleDebug` — BUILD SUCCESSFUL.
- `python scripts/check-translations.py --quiet` — 54 pastas, 0 problemas; `--only values-pt-rBR` e `-rPT` ok.
- `python tools/translation-fill.py --check` — 3097 chaves, 0 faltando.
- `python scripts/test_check_translations.py` — 15 testes OK.
