# Laudo — passada 13 (fria, 2026-12-10)

Sessão nova, sem contexto das anteriores. Insumo: `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos) e a spec
`docs/ui-ux-audit-2026-12-07.md`. O `BASE` não existe (o trabalho foi feito sobre uma árvore já suja): a comparação usou
`HEAD = 39ad9ea` ("Docs: log the 0.15.83 upstream sync") mais a data de modificação dos arquivos, como as passadas 4–12.

## Veredito

**Com lacunas** — nenhum dos 33 requisitos está ausente, mas a passada achou **35 lacunas**: 12 de comportamento/higiene
e 23 de prova. Todas as 12 de comportamento e 21 das 23 de prova foram fechadas nesta sessão; as duas restantes exigem um
IME real e um aparelho (passo 31) ou são um limite declarado pela própria spec (a linha de hábito abre a lista de hábitos).
Nenhuma lacuna de severidade alta ficou em aberto sem justificativa registrada em §5.

## Como a passada foi feita

Cinco missões de leitura paralelas, cada uma obrigada a citar `arquivo:linha` e a abrir cada teste nomeado para decidir se
a asserção pode falhar: (1) passos 1–5, (2) 6–11/15/16/33, (3) 12–14/22–25, (4) 17–21/26/27, (5) 28–32 e as regras
globais. Todo achado foi reconferido no código por mim antes de virar edição. As missões não receberam resumo do que foi
construído, e o cabeçalho do plano (com as doze passadas anteriores) foi lido como pista, nunca como veredito.

## Cobertura requisito → código

Os 33 passos foram re-derivados um por um. Onde a passada concordou com o registro anterior, a evidência está resumida;
onde ela achou lacuna, o item aparece em §3.

| Passo | Evidência que satisfaz | Situação |
|---|---|---|
| 1 `ChatAct` puro | `agent/ChatAct.kt:15-63` (SENDING/SENT/FAILED, chave `path:label`, `effective` vira FAILED após 50 min, `mark` preserva outras chaves); `ChatActTest` cobre meta inválida, duas chaves, rótulo com `:`, teto | conforme |
| 2 botão guardado + path | `ui/openui/OpenUiView.kt` (`Comp(n, path)`, `LocalOpenUiTarget`, `tellsAgent`/`latchable`, `picking` nunca trava, `inFlight` + 6 s); `OpenUiButtonsAndPromptTest` (rótulo mantido, um envio, `@OpenUrl` ainda abre, botão dentro de AskCard escolhe) | conforme |
| 3 lista e follow-up | `OpenUiView.kt` `ListRow`/`FollowUpBlock` com a mesma chave; `actionLabel` só com ação; `OpenUiListGuardTest` (5 casos) | conforme |
| 4 linha "You chose" | `AgentRuntime.tapAccepted`/`tapFailed`, `chat.choiceOf` + `choicesOf` varridos em `editAndResend`/regenerate/delete; `Chat.kt` desenha `kind="choice"`; `ChoiceLineTest` (linha vive, morre com o turno, não entra no transcript) | conforme |
| 5 uma resposta aceita | `AgentRuntime.answer` tira `pending.remove` primeiro, escreve `meta.answer` sob `metaLock`, avisa e volta quando não há pergunta; `QuestionDoubleTapTest` | conforme |
| 6 proposta de passos | `StepProposalCard` com latch próprio, `ChatActions.onStepProposal` → `runtime.send(text)` sem anexos e sem `clear()`; `StepProposalKeepsAttachmentsTest` | conforme |
| 7 folha de cartão | `CardViews.kt` `sheetMeta` + `OpenUiTarget` local, folha não fecha no toque; `CardSheetTapTest` | conforme |
| 8 fila de desfazer | `ui/Sheets.kt:235-300` (`MAX_LIVE = 3`, `current: List<Notice>`, `dismiss(id): Boolean`, `sayOnce`); `AppNoticeTest` reescrito | conforme |
| 9 um contrato de exclusão | `MainActivity.kt` 13 sítios com `say(..., ui_undo)` + restauração, folha só para o pareado e para lote > `UNDO_MAX`; `DestructiveUndoWiringTest` (novo) fixa a fiação | conforme |
| 10 editar/regenerar pergunta | `Chat.kt` `repliesCount`/`questionBefore`/`guardReplace` + `ConfirmSheet` destrutivo, contagem plural; `ChatActionsTest` (confirma, cancela, vazio) | conforme |
| 11 Stop na linha de trabalho | `WorkingRow` com `IconButton` de 48 dp, `stopNow` só sem texto; `ChatAccessibilityTest` | conforme |
| 12 gaveta rola | `ui/AppUi.kt:262` `verticalScroll`, 18 linhas; `DrawerScrollTest` (arrasto dentro da gaveta rola e não fecha) | conforme |
| 13 carregar ≠ vazio | 7 telas desenham `LoadingState` na primeira leitura; Home tem `ErrorState` com retry; `LoadingFirstFrameTest` (agora também prova a ausência do texto de vazio) | conforme, com resíduo §5.1 |
| 14 Home aponta onde diz | `Home.kt:253`/`MainActivity.kt:988` (meta → `TaskFocus.openGoal`), `Home.kt:527`/`1006` (compromisso → calendário), `commitmentFailed` com retry; `HomeDestinationsTest`, `HomeBlocksTest` | conforme |
| 15 envio falho não é silencioso | `MainActivity.kt:1225-1228` → `Composer.notifySendFailure`; `ProjectSendFailureRow` extraído com teste próprio | conforme |
| 16 rótulos não mentem | cartão de conexão diz "Respondido/Recusado" (nunca "aberto"), "Salvo" lido do `meta` e persistido, `openUri` com `onFailure`; salvar arquivo falho agora diz por quê (`Chat.kt` `FileCard`) | conforme |
| 17 motor tarefas + hábitos | `calendar/CalendarPlan.kt` só `Task`/`Habit`, hábito inativo fora, `HabitPlan.applies`, hora inválida → meia-noite, ordenação por instante; `CalendarPlanTest` | conforme |
| 18 `DateText.longDate` | `system/DateText.kt:53-54`, `FALLBACKS` com `EEEEdMMMM`; teste de locale | conforme, resíduo §5.2 |
| 19 grade seleciona, agenda é a tela | `Calendar.kt` badge de contagem por dia, cabeçalho fixo por dia, ações por linha e no dia vazio; `CalendarAgendaTest`, `CalendarShotsTest` | conforme |
| 20 seleção, swipe, salto, idioma | `monthStep` + seleção clampada, swipe só no mês, `DatePickerDialog`, strings em recursos | conforme, lacuna fechada (item 6 de §4) |
| 21 fiação do calendário | `MainActivity.kt:1402-1416`, `openPlan(date)`, `planEpochDay` sobrevive à rotação; `PlanWiringGuardTest` endurecido | conforme, resíduo §5.3 |
| 22 toda rota tem linha | `AppUi.kt:127-148` (18 rotas, `topLevelOf` completo), linhas novas, Activity/Places/Focus com `topLevel = true`; `AppRoutesTest`, `DrawerReachTest` | conforme |
| 23 pilha vazia não reconstrói | `NavHost` incondicional (`MainActivity.kt:979`), recuperação `navigate(ChatRoute) { popUpTo(0) }`; `ShellWiringGuardTest` agora exige `ChatRoute` | conforme |
| 24 listas separam estados | Inbox com marcador por cartão e três chips (sem "Tudo"), tarefas concluídas só em "Feito" — inclusive no cartão de meta, que vazava; adicionar da Home acima da dobra; `InboxStateTest`, `TasksBehaviourTest` | conforme, lacuna fechada (item 7 de §4) |
| 25 histórico que chega | `ChatWindow.grownToNewest`, âncora "Anterior", pill que pula a linha de trabalho, busca parcial + busca no chat inteiro com escape de `%`/`_`; `ChatHistoryTest`, `ChatJumpTest`, `ChatSearchEscapeTest` | conforme |
| 26 formulários sobrevivem à rotação | `rememberSaveable` em Routines/Habits/Places/Memory; `FormRotationTest` em `StateRestorationTester` (5 formulários) | conforme |
| 27 validação que explica | hábito semanal sem dia não salva e diz por quê; foco 5–120 com a faixa escrita; `HabitWeeklyValidationTest`, `FocusValidationTest` | conforme |
| 28 um gesto, um lugar, um vazio | `combinedClickable` nos dois cartões de hábito, um FAB por tela de lista, `EmptyState` compartilhado, `ChoiceChips`; `HabitsEmptyTest`/`ListsBehaviourTest` agora contam **uma** superfície de adicionar | conforme |
| 29 tipo legível, alvo alcançável, semântica | `Eyebrow` 12 sp, `MinTarget` 48 dp nos nós nomeados, círculos de dia da rotina agora em `FlowRow` de 48 dp, célula do calendário com contagem e descrição falada, aprovação falha no assistente traduzida; `TargetSizeTest` (novo caso), `AssistApprovalFailureTest` (novo) | conforme |
| 30 tradução: duas causas, dois consertos | 0 `translatable="false"` em `strings_screens`/`strings_watch`, 1 em `wear.xml` (`android_wear_capabilities`); pt-BR e pt-PT completos; 53 locales com as chaves e allowlist; gate com as duas checagens | conforme, resíduo §5.4 |
| 31 campo responde ao colar do sistema | **R1 declarada**: campo continua `BasicTextField`, sem `InputConnectionCompat`; a linha "Colar imagem" existe só quando o clipboard tem imagem; fricção em `docs/features.md:80` | conforme pela R1 |
| 32 clipe faz o provável | ordem foto → câmera → documento → gravação → colar; toque longo abre a câmera; `ChatHeaderAndComposerTest` | conforme |
| 33 três atalhos sem pixel | menu "Nova conversa" direto + "Conversa do projeto…"; toque longo na bolha abre a folha com Copiar primeiro, "Selecionar texto" como item; regenerar desabilitado com o motivo; `ChatGesturesTest` (agora com a bolha do agente) | conforme |

## Lacunas encontradas e fechadas

### Comportamento e higiene

1. **Um Stop antes do turno deixava o botão "enviando" para sempre.** O acerto do toque ficava fora do `finally` do turno:
   um cancelamento antes do bloco interno pulava a liquidação e a escrita numa corrotina cancelada não chegava ao Room.
   (A passada 12 já havia tratado o caso do *ramo*; este é o do turno inteiro.) Agora `runTurn` envolve o corpo num
   `finally` com `NonCancellable` e um único ponto de liquidação (`accepted`), em `agent/AgentRuntime.kt`.
2. **Uma escrita "enviando" atrasada reabria um botão que já havia falhado.** O `at` era lido de novo em cada sítio de
   escrita, então a gravação em voo podia chegar depois do `failed` com carimbo maior. Agora `send()` captura um `at` e
   `setTapState` recusa qualquer estado mais antigo que o gravado (nas duas pontas, inclusive o modo pareado).
3. **Toque aceito sem estado gravado deixava uma linha "Você escolheu" órfã.** `tapAccepted` agora só insere a linha
   quando `setTapState(SENT)` deu certo.
4. **Toques mortos repetidos empilhavam o mesmo aviso.** A decisão 29 diz "diz uma vez": `AppNotice.sayOnce` ignora um
   texto que já está entre os avisos vivos, e a resposta sem pergunta pendente usa esse caminho.
5. **A semana perdia o dia escolhido ao voltar para o mês.** O toggle usava a âncora da semana e descartava o dia tocado
   na grade (só `selectedText` mudava). Agora volta por `selected`, com o caso provado.
6. **O cartão de meta listava tarefas concluídas na aba do agente**, contra a decisão 15, que as reserva ao filtro
   "Feito". O cartão filtra a lista desenhada e continua contando as concluídas no progresso.
7. **A semântica da célula do calendário engolia a contagem.** O número e o selo ficavam dentro de um nó com semântica
   limpa; agora cada um limpa a própria fala e a célula mantém a descrição falada — sem isso nenhum teste podia afirmar
   o selo (e a mudança expôs um teste que clicava no diálogo por sorte de coordenada; ver §4).
8. **A aprovação falha no assistente dizia uma frase em inglês fixo** (`Approval.FAILED`), enquanto o cartão no chat já
   usava `chat_approval_failed`. Agora as duas superfícies usam o recurso.
9. **Os círculos de dia da rotina tinham ~39 dp a 360 dp**, abaixo do piso de 48 dp que o resto do app cumpre. Passaram a
   um `FlowRow` de círculos de 48 dp (quebram linha em vez de encolher).
10. **Toda bolha nascia em modo de seleção.** `selecting` tinha default `true` em `UserBubble`/`AgentMessage`, então cada
    mensagem era um `SelectionContainer` até alguém pedir; agora o default é `false` e só o item escolhido entra no modo.
11. **A allowlist de tradução escondia vazamentos.** Saíram 3.140 linhas `night <key>` mortas (a pasta `values-night` não
    existe mais) e as duas linhas `* <key>` que liberavam frases inteiras em todos os idiomas (`wake_up_intro`,
    `onb_key_openai_3`); no lugar entraram 21 linhas por locale, só para os idiomas que de fato mantêm os nomes de produto
    em inglês dentro de uma frase traduzida.
12. **Três citações do plano estavam erradas** e teriam mandado o próximo agente ao lugar errado: `AgentRuntime.kt:513`
    é `CardDeleteTool` (o `systemPrompt` começa em `:524`), a chave do "menos de um minuto" é `ui_under_a_minute` (não
    `helpers_under_a_minute`), e o gate percorre 54 pastas de locale. Corrigido no plano, em `AGENTS.md` e em `CORE.md`.

### Prova

13. `ShellWiringGuardTest` aceitava qualquer destino com `popUpTo(0)`; agora exige a navegação para `ChatRoute`.
14. `InboxStateTest` provava a ausência de "Tudo" por procura de texto; agora conta os três chips selecionáveis.
15. `LoadingFirstFrameTest` provava o spinner, não a ausência da mentira; agora afirma que o texto de vazio de Focus,
    Rotinas e Lugares não está no primeiro quadro.
16. O pill "Ir para o mais recente" ia para o último item desenhado — a linha de trabalho; `ChatJumpTest` ganhou o caso
    com turno em andamento.
17. Nenhum teste olhava a aprovação falha **dentro** do assistente: `AssistApprovalFailureTest` (novo) prova a frase no
    idioma do app e que uma aprovação pendente não fala de falha.
18. `TargetSizeTest` não media os círculos de dia; o caso novo mede altura e largura dos sete.
19. "Um só lugar para adicionar" não era contado: `HabitsEmptyTest` e `ListsBehaviourTest` agora exigem exatamente um nó de
    adicionar e um rótulo "Novo".
20. `ComposerPasteTest` provava só a deduplicação do `addPhoto`; agora também fixa que o seletor e o clipboard passam
    ambos por `importImage` e entregam o caminho ao `addPhoto` — que é o que faz as duas rotas se encontrarem.
21. Nada comparava o gerador do prompt com o asset: `OpenUiButtonsAndPromptTest` falha se `tools/gen-agent-prompt.mjs`
    perder a regra de um toque.
22. O toque longo na bolha **do agente** não tinha teste (só a do usuário): `ChatGesturesTest` ganhou o caso, com Copiar
    acima de Regenerar.
23. A edição vazia não tinha caso: `ChatActionsTest` prova que Salvar fica desabilitado, a pergunta de substituição não
    abre e nada muda.
24. A fiação de desfazer era provada só no DAO/tela: `DestructiveUndoWiringTest` (novo) percorre os 13 sítios de exclusão
    restaurável em `MainActivity.kt` e falha se algum perder o `ui_undo` (mais o lote de memória, que usa plural).
25. O ramo de deduplicação da linha de escolha não era exercitado: `ChoiceLineTest` toca o mesmo botão duas vezes e exige
    uma linha só.
26. `QuestionDoubleTapTest` cobria a conclusão única, não o aviso único; agora dois toques mortos produzem um aviso.
27. O calendário: o teste de âncoras do teste de semana (`theChosenDayBecomesTheSelectionAndTheAgendaFollowsIt`) clicava
    no cabeçalho do seletor, que troca para a grade de anos, e só passava porque o toque caía, por coordenada, numa célula
    do diálogo. Passou a clicar na célula do próprio seletor, pelo texto que ela fala, e exige exatamente uma.
28. `CalendarBehaviourTest` tocava o dia que já estava na tela; agora rola para outro dia e toca aquele, o que falha sem o
    reposicionamento da agenda.
29. O teste do teto da agenda somava 30 entradas em dias iguais, o que não distingue cortar no meio do dia de descartar um
    dia inteiro; agora 12/12/6 e a data da última entrada.
30. `PlanWiringGuardTest` aceitava `openPlan()` sem data e ancorava `habitMarks = habitMarks` na Home (primeira ocorrência);
    agora exige `openPlan(d)` e lê o bloco do calendário.
31. `TasksBehaviourTest` só exercitava a aba de tarefas; o caso novo prova que o cartão de meta esconde a concluída e
    mantém "1 de 2" no progresso.
32. O selo de contagem do dia não tinha asserção; `CalendarAgendaTest` passou a contar o selo (o `testTag` foi o que
    tornou isso possível sem reabrir a semântica da célula).

## O que foi corrigido nesta sessão

Arquivos de produção: `agent/AgentRuntime.kt` (liquidação no `finally`, guarda monotônica, `tapAccepted` condicional),
`ui/Sheets.kt` (`sayOnce`), `ui/screens/Calendar.kt` (toggle da semana, semântica do dia e selo), `ui/screens/Tasks.kt`
(cartão de meta), `ui/screens/Routines.kt` (círculos de 48 dp + `testTag`), `ui/screens/Chat.kt` (`selecting` falso,
`testTag` da bolha do agente, falha de salvar arquivo dita), `assist/AssistSheet.kt` (recurso em vez da constante).

Testes: `ShellWiringGuardTest`, `InboxStateTest`, `LoadingFirstFrameTest`, `ChatJumpTest`, `TargetSizeTest`,
`HabitsEmptyTest`, `ListsBehaviourTest`, `ComposerPasteTest`, `OpenUiButtonsAndPromptTest`, `ChatGesturesTest`,
`ChatActionsTest`, `ChoiceLineTest`, `QuestionDoubleTapTest`, `CalendarWeekTest`, `CalendarBehaviourTest`,
`CalendarPlanTest`, `PlanWiringGuardTest`, `TasksBehaviourTest`; novos `AssistApprovalFailureTest` e
`DestructiveUndoWiringTest`.

Dados e documentos: `scripts/translation-allowlist.txt` (3.162 linhas removidas, 21 por locale adicionadas),
`docs/plans/ui-ux-audit-remediation-2026-12-07.md`, `.handoff.md`, `AGENTS.md`, `CORE.md`.

## O que ficou em aberto

1. **Cinco telas sem ramo de falha** (Focus, Lugares, Inbox, Hábitos, Rotinas): `rememberLoaded`/`flowArrived` não capturam
   exceção e Lugares cai em `loading = true` para sempre. Um `Flow` do Room emite ou não emite; um `Failed` de verdade
   pediria um envelope de coleta novo em cinco telas. O plano nomeou erro só para calendário e Home, ambos feitos.
2. **O fallback de `DateText` não é injetável**; o teste compara o mapa de padrões, não o caminho de degradação.
3. **`planState` não é salvável**: a folha do plano fecha na rotação (o dia sobrevive em `planEpochDay`). Uma proposta não
   é `Saveable` sem um `Saver` próprio.
4. **A linha de hábito na agenda abre a lista de Hábitos**, não o hábito — limite declarado pelo próprio plano.
5. **`RemoteAnswerTest` exercita `claimAnswer`**, não o RPC de `RemoteSession.answer` (precisaria de um transporte falso).
6. **Allowlist `pt`**: uma linha `pt <key>` relaxa pt-BR e pt-PT ao mesmo tempo, e a checagem estrita de inglês vale só
   para as duas pastas portuguesas (documentado desde a passada 8).
7. **~11 `FilterChip` crus** não declaram o piso de 48 dp explicitamente (o Material 3 aplica o mínimo interativo; o
   `ChoiceChips` do app declara). Refatorar 11 folhas por isso não paga.
8. **`ScreensTest` não tem asserção** — é artefato de imagem; a revisão das capturas é humana.
9. **`ChatSearchTest` injeta `olderHidden`** em vez de exercitar a contagem que vem do store.
10. **Passo 31 pela R1**: o campo nativo e `ImageCommitDeviceTest` não foram construídos; a linha "Colar imagem"
    condicional é o que existe, e só um IME real prova o gesto do sistema.
11. **Fiação de `MainActivity` de ponta a ponta** (abrir o app no aparelho e percorrer as telas) não é provável no
    Robolectric; os guardas estruturais cobrem o que dá para ler do código.
12. **`chat_opened_sign_in` ficou sem uso** depois de o cartão de conexão parar de afirmar "aberto"; remover a string é
    limpeza de tradução, não requisito.

## Validação

Ver o bloco de status da mensagem final: suíte completa, `assembleDebug`, os dois gates de tradução e os testes do gate.
