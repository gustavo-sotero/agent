# Laudo — passada 14 (fria, 2026-12-10)

Sessão nova, sem contexto das anteriores. Insumo: `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos) e a
spec `docs/ui-ux-audit-2026-12-07.md`. O `BASE` não existe (o trabalho foi feito sobre uma árvore já suja): a comparação
usou `HEAD = 39ad9ea` ("Docs: log the 0.15.83 upstream sync") mais a data de modificação dos arquivos, como as passadas
4–13.

## Veredito

**Conforme, com resíduos de prova e duas pendências humanas.** Os 33 passos foram re-derivados do código e estão
presentes; nenhum requisito de comportamento ficou ausente. A passada achou **6 lacunas** — 2 de comportamento, 1 de
higiene de tradução e 3 de prova — e fechou todas nesta sessão. O que resta não é requisito não implementado: são
asserções que o Robolectric não sustenta (ou que exigem aparelho/IME) e duas decisões humanas já declaradas (revisão
visual das imagens e o passo 31 pela R1). Nenhuma lacuna de severidade alta ficou em aberto sem justificativa em §5.

## Como a passada foi feita

Cinco missões de leitura paralelas, cada uma obrigada a citar `arquivo:linha` e a abrir cada teste nomeado para decidir se
a asserção pode falhar: (1) passos 1–5, (2) 6–11/15/16/33, (3) 12–14/22–25, (4) 17–21/26/27, (5) 28–32 e as regras
globais. Todo achado foi reconferido no código por mim antes de virar edição. As missões não receberam resumo do que foi
construído, e o cabeçalho do plano (com as treze passadas anteriores) foi lido como pista, nunca como veredito.

## Cobertura requisito → código

| Passo | Evidência que satisfaz | Situação |
|---|---|---|
| 1 `ChatAct` puro | `agent/ChatAct.kt:15-63` (três estados, chave `path:label`, `effective` vira FAILED após 50 min, `mark` preserva outras chaves); `ChatActTest` cobre meta inválida, duas chaves, rótulo com `:`, teto | conforme |
| 2 botão guardado + path | `ui/openui/OpenUiView.kt:425-475` (`Comp(n, path)`, `LocalOpenUiTarget`, `tellsAgent`/`latchable`, `picking` nunca trava, `inFlight` + 6 s), regra no asset `openui-prompt.txt:128`; `OpenUiButtonsAndPromptTest` | conforme |
| 3 lista e follow-up | `OpenUiView.kt:544-609` (`ListRow`/`FollowUpBlock` com a mesma chave, `actionLabel` só com ação); `OpenUiListGuardTest` (5 casos) | conforme |
| 4 linha "You chose" | `AgentRuntime.kt:684,736-768,825-893` (SENDING antes da fila, SENT + linha só depois da escrita, varredura em editar/regenerar/apagar), `Chat.kt` desenha `kind="choice"`; `ChoiceLineTest` | conforme |
| 5 uma resposta aceita | `AgentRuntime.kt:1254-1259` tira o deferred antes de escrever e avisa quando não há pergunta (`sayOnce`); `stop()` limpa `pending` (`:1223`); `QuestionDoubleTapTest` | conforme |
| 6 proposta de passos | `ChatActions.onStepProposal: ((ActSource) -> Unit)?` (`Chat.kt:107`) → `sendQuiet(src.text, src)` (`MainActivity.kt:1263`), sem anexos e sem `clear()`; `StepProposalCard.kt:141-153` latcha; `StepProposalKeepsAttachmentsTest` | conforme |
| 7 folha de cartão | `CardViews.kt:146-169` grava `ChatAct.SENT` ao entregar o toque à fila (sem virar FAILED depois), folha não fecha no toque (`MainActivity.kt:2274-2275`); `CardSheetTapTest` (3 casos) | conforme, lacuna fechada (§3.1) |
| 8 fila de desfazer | `ui/Sheets.kt:245-326` (`MAX_LIVE = 3`, lista, `dismiss(id): Boolean`, `sayOnce`, um timer por linha); `AppNoticeTest` (8 casos) | conforme |
| 9 um contrato de exclusão | 13 sítios em `MainActivity.kt` (hábito `:1576-1597`, arquivo `:1604-1630`, listas `:1469-1529`, tarefa `:1376-1382`, memória `:1745-1813`) com `say(..., ui_undo)` + restauração; folha só no pareado (`Memory.kt:485-489`) e lote > `UNDO_MAX`; `DestructiveContractTest`, `DestructiveUndoWiringTest` | conforme |
| 10 editar/regenerar pergunta | `Chat.kt:684-697,783-828` (`repliesCount`/`questionBefore`/`guardReplace` + `ConfirmSheet` destrutivo, contagem plural); `ChatActionsTest:184-337` (confirma, cancela, vazio) | conforme |
| 11 Stop na linha de trabalho | `Chat.kt:669`, `WorkingRow:2075-2083` (48 dp, `working-stop`), `stopNow` só sem texto; `ChatAccessibilityTest:145-167` | conforme |
| 12 gaveta rola | `ui/AppUi.kt:263` `verticalScroll`, 18 linhas; `DrawerScrollTest:49-52` (arrasto rola e não fecha) | conforme |
| 13 carregar ≠ vazio | `LoadingState` (`ui/Components.kt:308`, `state-loading`) em Focus `MainActivity:1051`, Inbox `:1096`, Places `:1140-1141`, Habits `:1544`, Rotinas `:1822`, wiki `:1817`, Home `:772-773`; Home com retry `Home.kt:505-525`; `LoadingFirstFrameTest` | conforme, resíduo §5.1 |
| 14 Home aponta onde diz | `MainActivity:988` (meta → `TaskFocus.openGoal`), `:1006` (compromisso → calendário); `Home.kt:341-369`; `Tasks.kt:107-129,231`; `HomeDestinationsTest`, `HomeBlocksTest` | conforme, resíduo §5.2 |
| 15 envio falho não é silencioso | `MainActivity.kt:1225-1228` → `Composer.notifySendFailure` (`Composer.kt:318-326`); `ProjectSendFailureRow` extraído com teste próprio | conforme |
| 16 rótulos não mentem | cartão de conexão diz "Respondido/Recusado" (`Chat.kt:1766-1768`), "Salvo" lido do `meta` e persistido (`:1845,1872`, `MainActivity:1266-1273`), `openUri` com `onFailure` (`OpenUiView.kt:493,731`); `LabelTruthTest` | conforme |
| 17 motor tarefas + hábitos | `calendar/CalendarPlan.kt:17-22,35,65,134-160` (só `Task`/`Habit`, hábito inativo fora, `HabitPlan.applies`, hora inválida → meia-noite, ordenação por instante), agenda 14 dias/30 linhas; `CalendarPlanTest` | conforme |
| 18 `DateText.longDate` | `system/DateText.kt:53-54`, `FALLBACKS:92-99`, fallback agora injetável (`applyFallback:82-86`); `DateTextTest` | conforme, lacuna fechada (§3.3) |
| 19 grade seleciona, agenda é a tela | `Calendar.kt:276-305,379-439` (selo de contagem, cabeçalho fixo por dia, linha de hábito, vazio, `scrollToItem`); `CalendarAgendaTest` | conforme |
| 20 seleção, swipe, salto, idioma | `monthStep` (`CalendarPlan.kt:49-52`) + seleção clampada, swipe só no mês e re-keyed pela seleção (`Calendar.kt:229`), `DatePickerDialog`, strings em recursos; `CalendarBehaviourTest`, `CalendarSwipeTest`, `CalendarWeekTest` | conforme, lacuna fechada (§3.2) |
| 21 fiação do calendário | `MainActivity.kt:1400-1417`, `planEpochDay` `rememberSaveable:761,788-805`, `CaptureNav.ask(dueAt)`; `PlanWiringGuardTest` | conforme, resíduo §5.3 |
| 22 toda rota tem linha | `AppUi.kt:128-148` (18 rotas, `topLevelOf` completo), linhas `:286-290`; Activity/Places/Focus com `topLevel = true`; `AppRoutesTest`, `DrawerReachTest` | conforme |
| 23 pilha vazia não reconstrói | `NavHost` incondicional `MainActivity.kt:979`, overlay `:2306-2311`, recuperação `navigate(ChatRoute) { popUpTo(0) }`; `ShellWiringGuardTest` | conforme, resíduo §5.4 |
| 24 listas separam estados | Inbox com três chips e marcador por cartão (`Inbox.kt:98-123,190-208`), tarefas concluídas só em "Feito" (`Tasks.kt:210-227`), adicionar da Home acima da dobra (`Home.kt:341-369`); `InboxStateTest`, `TasksBehaviourTest` | conforme |
| 25 histórico que chega | `Chat.kt:551` + `ChatWindow.grownToNewest:52-55`, âncora `:573-580`, pill `:673-678` (índice real, não a linha de trabalho), busca parcial + chat inteiro com escape (`Db.kt:380-387`); `ChatWindowTest`, `ChatSearchTest`, `ChatJumpTest` | conforme, resíduo §5.5 |
| 26 formulários sobrevivem à rotação | `rememberSaveable` em Routines `:194-221`, Habits `:535-558`, Places `:239-249`, Memory `:506-509`, trigger `:406-410`; `FormRotationTest` (5 formulários) | conforme, lacuna fechada (§3.5) |
| 27 validação que explica | hábito semanal sem dia não salva e diz por quê (`Habits.kt:585,635-638`); foco 5–120 (`FocusPlan.kt:14-15`, `Focus.kt:104,137-157`); `HabitWeeklyValidationTest`, `FocusValidationTest` | conforme |
| 28 um gesto, um lugar, um vazio | `combinedClickable` nos dois cartões (`Habits.kt:334-354,387-397`), um FAB por lista (`Tasks:138`, `Lists:83`, `Routines:84`, `Memory:234`, `Habits:153`), `EmptyState` compartilhado, `ChoiceChips`; `ScreensTest` é captura (resíduo §5.6) | conforme |
| 29 tipo legível, alvo alcançável, semântica | `Theme.kt:63,67` (Eyebrow 12 sp), `Components.kt:269` (`MinTarget`), grade de hábito falada (`Habits.kt:430-437`), célula do calendário com contagem e descrição (`Calendar.kt:400-408`); `TargetSizeTest` | conforme, resíduo §5.7 |
| 30 tradução: duas causas, dois consertos | 0 `translatable="false"` em `strings_screens`/`strings_watch`, 1 em `wear.xml`; pt-BR/pt-PT completos; 52 locales com as chaves e allowlist; gate com as duas checagens (`check-translations.py:240,260,299-302`); `test_check_translations.py` 15 casos | conforme |
| 31 campo responde ao colar do sistema | **R1 declarada**: campo continua `BasicTextField`, sem `InputConnectionCompat`; linha "Colar imagem" condicional (`Chat.kt:2129-2131`); fricção em `docs/features.md:80` | conforme pela R1 |
| 32 clipe faz o provável | ordem foto → câmera → documento → gravação → colar (`Chat.kt:2125-2131`); toque longo abre a câmera (`:2217-2228`); `ChatHeaderAndComposerTest:99-136` | conforme |
| 33 três atalhos sem pixel | menu nova conversa `Chat.kt:1046-1061` → `MainActivity:1291,1293`; toque longo na bolha `:1220-1226,1266,1371`; folhas `:744-771,706-733`; regenerar desabilitado com motivo; `ChatGesturesTest:61-129` | conforme |

## Lacunas encontradas e fechadas

### Comportamento

1. **A folha de cartão nunca liquidava o toque.** `CardViews.kt` gravava `ChatAct.SENDING` com `OpenUiTarget(id = -1)`
   e nenhum turno para reportar; `ChatAct.effective` transforma esse estado em FAILED após 50 min, então o botão voltava
   a aceitar toque e a folha passava a dizer "falhou" para uma ação que só pede ao agente. Agora grava `SENT` quando o
   runtime aceita o toque, depois de `onAct` (`CardViews.kt:146-169`), e `CardSheetTapTest` prova o estado estável
   (`onNodeWithText("Sent", substring = true)`), além da folha aberta e do botão travado.
2. **O swipe do calendário depois da meia-noite partia de ontem.** `pointerInput(week, monthText, anchorText,
   selectedText)` não mudava de chave quando a seleção era `null` (o caso de quem nunca tocou num dia), então o handler
   ficava com o `selected` capturado antes da meia-noite. Agora a chave carrega `selected` (`Calendar.kt:227-241`), e
   `CalendarBehaviourTest.aSwipeAfterMidnightPagesFromTheNewDay` (relógio falso, 31/01 23:59:59 → 01/02 00:00:01, green
   antes do swipe e março depois) falha sem o conserto — antes ele pousava em fevereiro.

### Higiene

3. **`chat_opened_sign_in` era uma string morta em 55 pastas.** O cartão de conexão parou de afirmar "aberto" na passada
   13, mas a string continuou publicada em todos os `values*/strings_chat.xml`, e `LabelTruthTest` afirmava a *ausência*
   dela — um teste que nunca podia falhar. Removida das 55 pastas (filtro de linha preservando CRLF); o teste virou
   `aConnectTapSaysAnsweredNotOpened` e afirma só `chat_answered`.

### Prova

4. **O fallback de `DateText` não era exercitável.** `DateTextTest` comparava a constante do mapa, não o caminho de
   degradação. `DateText.applyFallback(skeleton, raw)` (`system/DateText.kt:82-86`) separa a decisão do
   `DateFormat.getBestDateTimePattern`, e o teste agora formata 07/12/2026 com o padrão devolvido para `null`, exige
   `Monday, 7 December`, e cobre resolução em branco e skeleton desconhecido (`d MMM yyyy`).
5. **`QuestionDoubleTapTest` podia passar por sobra.** O aviso global não era limpo entre testes (o host de timer não é
   composto no teste), então a asserção de "uma vez" podia ler um aviso de outra classe. `@Before` agora começa com
   `AppNotice.clear()`, como `AppNoticeTest`.
6. **O caso de rotação da rotina era tautológico.** Comparava `07:00`/`daily` restaurados com o rascunho em branco, que
   já nasce `07:00`/`daily`. Agora escolhe o template **Bank watch** (tipo email, `from:alerts@mybank.co.za`) e prova,
   depois da restauração, o tipo (`routines_kind_email`) e o campo de busca do Gmail com o texto do template.

## Divergências de spec corrigidas no plano

O código estava certo e o texto do plano errado (ou obsoleto) em nove pontos, corrigidos nesta passada (e ampliados na
segunda conferência, abaixo):

- Regra 9 e §6 prometiam "ou o dia 1º" quando o mês não tem o dia; `monthStep` e as setas só **clampam** ao último dia do
  mês. Texto corrigido (linha 311 e regra 9), sem mudar código.
- Passo 5 mandava `AppNotice.say(question_no_longer_waiting)`; o código usa `sayOnce` (deduplicação, decisão 29).
- Passo 6 declarava `onStepProposal: ((String) -> Unit)?` e "o cartão recebe a lambda no lugar de `onSend`"; a assinatura
  real é `((ActSource) -> Unit)?`, e o cartão já desenha pelo `LocalOpenUiTarget`.
- Passo 8 dizia que "os timers dependem do booleano" de `dismiss`; o timer ignora o retorno e limpa o próprio id, e cada
  linha tem seu `LaunchedEffect`.
- Passo 10 nomeava `EditMessageTest`/`ResendTest`, que não existem; os casos de cancelamento vivem em
  `ChatActionsTest:184-337`. Validação corrigida.
- Passo 30 dizia "os outros 53 locales"; a árvore tem 54 pastas de locale + base = 55, então são **52**. Seis ocorrências
  no plano: a decisão 8, as três do passo 30 e as linhas 93, 148 e 688 (R7), corrigidas na segunda conferência.
- Passo 31 ainda especificava o campo nativo `ImageTextField` e o `ImageCommitTest`; ganhou um bloco **Shipped (R1)**
  dizendo o que roda (fallback condicional), por que o teste não existe e onde fica a aceitação.
- §9 prometia `ErrorState(onRetry)` para a leitura de tarefas do calendário; o `Flow` do Room emite ou cancela, não há
  sinal de falha a desenhar. A linha agora registra a divergência aceita (o ramo de erro da Home, que tem leitura que
  reporta, continua sendo o coberto).
- O comentário do gate (`scripts/check-translations.py:238`) dizia "em todo locale"; a checagem estrita vale para
  `values-pt-rBR`/`values-pt-rPT`. Comentário corrigido para nomear as duas pastas.

Também foram atualizados `TODO.md:91-95` (o item do passo 23 e o `FormRotationTest`, ambos já resolvidos) e o bloco de
estado de `docs/ui-ux-audit-2026-12-07.md:8-11` (aponta o laudo mais recente e nomeia as duas pendências humanas).

## Segunda conferência (outro leitor, contexto limpo)

Depois da primeira rodada de consertos, uma segunda leitura integral do mesmo insumo — também sem o contexto da
implementação — achou quatro divergências de documento e um detalhe de ordem no código:

1. **"53 locales" ainda em três pontos normativos** (linhas 93, 148 e 688/R7), além dos três já corrigidos no passo 30 e
   na decisão 8. Todos passaram a **52** (54 pastas + base = 55). A seção histórica de `docs/ui-ux-audit-2026-12-07.md`
   mantém o número da época, agora sob um aviso **Registro histórico**.
2. **Passo 7 ainda mandava gravar `SENDING`.** Além do texto, a ordem no código merecia cuidado: marcar `SENT` antes de
   entregar o toque à fila mostraria "Enviado" mesmo se a lambda lançasse. `CardViews.kt:155-161` agora chama
   `fn(c, tap.text)` **e depois** grava `ChatAct.SENT`; o passo 7 foi reescrito nessa ordem.
3. **Passo 20 descrevia `pointerInput(month)` e `next.atDay(clamp(...))`**, que não são o código. Reescrito para
   `CalendarPlan.monthStep(selected, ±1)` e para a chave `(week, monthText, anchorText, selected)`, com o motivo (o swipe
   depois da meia-noite).
4. **A seção histórica da auditoria afirmava que o handoff e o `FormRotationTest` não existiam.** O bloco **Registro
   histórico** diz que a seção é um retrato de 2026-12-07 e aponta o laudo-15 para o estado atual.

O passo 4 ganhou ainda uma frase dizendo o que `sent` significa (o instante em que o runtime tomou o turno, não a
resposta do modelo) e por que a folha de cartão grava o próprio estado. A segunda conferência não achou requisito
ausente: os 33 continuam presentes, e o único código tocado por ela foi a ordem `fn` → `mark`.

## O que ficou em aberto

1. **Cinco telas sem ramo de falha** (Focus, Lugares, Inbox, Hábitos, Rotinas): `rememberLoaded`/`flowArrived` não capturam
   exceção; um `Flow` do Room emite ou não emite, e um `Failed` de verdade pediria um envelope de coleta novo em cinco
   telas. O plano nomeou erro só para calendário (divergência aceita, §9) e Home (feito).
2. **`planState` não é salvável**: a folha do plano fecha na rotação (o dia sobrevive em `planEpochDay`). Uma proposta não
   é `Saveable` sem um `Saver` próprio.
3. **A linha de hábito na agenda abre a lista de Hábitos**, não o hábito — limite declarado pelo próprio plano.
4. **`RemoteAnswerTest` exercita `claimAnswer`**, não o RPC de `RemoteSession.answer` (precisaria de um transporte falso).
5. **Allowlist `pt`**: 33 linhas por chave relaxam pt-BR e pt-PT ao mesmo tempo; são valores genuinamente idênticos ao
   inglês (unidades, plurais, nomes de marca) e a checagem estrita de inglês vale só para as duas pastas portuguesas
   (documentado desde a passada 8). R7 significa "sem isenção em bloco para pt", não "nenhuma chave pt".
6. **~11 `FilterChip` crus** não declaram o piso de 48 dp explicitamente (o Material 3 aplica o mínimo interativo; o
   `ChoiceChips` do app declara).
7. **`ScreensTest`/`Screens360Test` não têm asserção** — são artefato de imagem; a revisão das capturas é humana, e é a
   pendência registrada no `TODO.md`.
8. **Provas de fiação que o Robolectric não sustenta**: `LoadingFirstFrameTest` liga as flags à mão (não lê a fiação do
   `MainActivity`), `HomeDestinationsTest` fornece as lambdas (restaurar `navigate("profile")` continuaria verde),
   `ShellTest.chatIsReachableWhenTheStackIsEmpty` navega por conta própria, e `PlanWiringGuardTest`/
   `DestructiveUndoWiringTest` são guardas de fonte (grep), não execução. A fiação de ponta a ponta só um aparelho
   exercita; os guardas estruturais cobrem o que dá para ler do código.
9. **`ChatSearchTest` injeta `olderHidden`** em vez de exercitar a contagem que vem do store (a contagem tem teste em
   `ChatSearchEscapeTest`, contra Room).
10. **Passo 31 pela R1**: o campo nativo e `ImageCommitDeviceTest` não foram construídos; a linha "Colar imagem"
    condicional é o que existe, e só um IME real prova o gesto do sistema.

## Validação

Todas as checagens rodaram sobre o estado final, depois da última edição de teste.

- `./.gradlew-lf.sh :app:testDebugUnitTest`: **4.501 testes, 15 falhas, 10 pulados**. As 15 falhas são exatamente
  o baseline Windows, nas mesmas quatro classes e com as mesmas contagens: `HandoffTest` 3, `MachinesTest` 4,
  `RuntimePacksTest` 1, `ScreenSessionTest` 7. Nenhuma classe nova falhou; o único teste acrescentado
  (`CalendarBehaviourTest.aSwipeAfterMidnightPagesFromTheNewDay`) passou, assim como todo o resto da classe.
- Rodada isolada das seis classes tocadas (33 casos, 0 falhas): `FormRotationTest` 5, `CalendarBehaviourTest` 8,
  `CardSheetTapTest` 3, `DateTextTest` 12, `QuestionDoubleTapTest` 3, `LabelTruthTest` 2. Depois da segunda conferência,
  que mudou a ordem em `CardViews` (`fn` antes de `mark`), a classe voltou a rodar sozinha: **3 casos, 0 falhas**.
- `./.gradlew-lf.sh :app:assembleDebug`: **BUILD SUCCESSFUL** (APK de debug gerado, 156.171.909 bytes).
- `python scripts/check-translations.py --quiet`: 54 pastas de locale, **0 problemas**.
- `python tools/translation-fill.py --check`: 3.100 chaves em 12 arquivos, 54 pastas completas, **0 faltando**.
- `python scripts/test_check_translations.py`: **15 testes, OK**.
- Schema do Room segue na versão 12 (`data/Db.kt`), sem migração nesta passada.

A primeira rodada completa desta passada (anterior aos consertos) também deu 4.500 testes e as mesmas 15 falhas; ela
serviu para fixar o baseline e foi descartada como validação porque o XML de `CalendarBehaviourTest` não continha o caso
novo — compilava a árvore antiga. A rodada final foi repetida **depois** da segunda conferência (mudança de ordem em
`CardViews` e edições de plano), com os mesmos 4.501/15/10 e as mesmas quatro classes; é a que vale.
