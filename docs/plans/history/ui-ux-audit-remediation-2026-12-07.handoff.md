# Handoff — auditoria da implementação do plano de UI/UX (2026-12-07)

Escrito pela **sessão de auditoria fria** (skill `analyze-implementation`), não pela que implementou. Serve de
insumo para uma terceira passada: o que ela precisa, o que mudou e o que continua sem prova.

## Insumos

- **SPEC:** `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (o plano) e `docs/ui-ux-audit-2026-12-07.md`
  (o relatório que ele implementa). A seção **"Segunda passada — auditoria fria"** do relatório é o laudo.
- **BASE:** não existe. O plano foi implementado numa árvore cronicamente suja (417 modificados, 206 não
  rastreados), sem commit de base. Esta passada usou **mtime 2026-12-07 (314 arquivos)** sobre `HEAD = 39ad9ea`.
  Uma terceira passada deve tratar a árvore como base e auditar só o diff abaixo.
- **CHECKS** (todos rodados no estado final):
  - `:app:assembleDebug :app:testDebugUnitTest` — APK built; **4380 testes, 15 falhas**, todas nas classes de
    linha de base (`HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7). `NeedSwipeTest`
    passou a passar; nenhuma classe nova falhando. (Atualizado na passada 8: **4443 testes, 15 falhas**, as mesmas
    quatro classes — ver `## PASSADA 8` no fim.)
  - `python scripts/check-translations.py --quiet` → 54 locales, 0 problemas.
  - `python tools/translation-fill.py --check` → 0 chaves faltando em 54 pastas.
  - Classes novas: `ChatGesturesTest`; casos novos em `ChatWindowTest`, `ChatHistoryTest`, `ChatSearchTest`,
    `LoadingFirstFrameTest`, `TasksBehaviourTest`, `AppRoutesTest`, `CalendarBehaviourTest`.

## TOUCHED

Produção:

- `ui/screens/Chat.kt` — step 25 (fatia que cresce com `pinnedStart` via `ChatWindow.grownToNewest`, âncora por id
  `anchorKey`/`revealOlder` no lugar do botão "Later", `selectFor`, `longPressModifier`, `ChatSearchResults` com
  alcance e "pesquisar tudo", `ChatActions.allSearch`/`onNewProjectConversation`) e step 33 (folha com "Select
  text" e `chat_regen_only_last`, segundo item do menu).
- `ui/ChatWindow.kt` — `ChatWindow.grownToNewest(start, total)` e o KDoc da janela.
- `ui/screens/Home.kt`, `MainActivity.kt` — primeiro frame do compromisso (`commitmentLoading`), `allSearch`,
  `onNewConversation = profileChatActions.onNewMainChat()`, `onNewProjectConversation`.
- `ui/AppUi.kt` — `topLevelOf("miniapp…")` deixa de apontar para uma linha inexistente.
- `data/Db.kt` — `ChatDao.search(term, limit)`.
- `ui/screens/Routines.kt` — editor com `rememberSaveable` + `ReminderSaver`.
- `app/src/main/res/...` — 6 chaves novas (`chat_search_partial`, `chat_search_everything`, `chat_search_whole`,
  `chat_new_project`, `chat_select_text`, `chat_regen_only_last`) em `values/`, pt-BR, pt-PT e nas outras 51 via
  `tools/translation-fill.py` + allowlist.

Testes: `ChatGesturesTest` (novo), `ChatWindowTest`, `ChatHistoryTest`, `ChatSearchTest`, `LoadingFirstFrameTest`,
`TasksBehaviourTest`, `AppRoutesTest`, `CalendarBehaviourTest`, `CalendarShotsTest` (KDoc).

Docs: `docs/features.md` (seção *Buttons on a card*, atrito do gesto de colar, histórico/gestos),
`docs/ui-ux-audit-2026-12-07.md` (laudo), `TODO.md`, e o cabeçalho de status do plano.

## GAPS (a terceira passada começa por aqui)

1. **Passo 31 — fechado pelo R1, não esquecido.** Sem campo nativo/`commitContent`, sem `ImageCommitTest`/`ImageCommitDeviceTest`; o fallback está no ar e o atrito está registrado (`docs/features.md:80`). Um `EditText` com `commitContent` teria de reimplementar `TextFieldValue`, o cursor do chip de menção, o foco e o IME-Send, e a aceitação é device-only: reabrir exige aparelho com teclado que ofereça colar imagem.
2. **Passo 28** — o gesto de concluir hábito já é um só (`ui/screens/Habits.kt:271-284`) e cada tela tem um lugar de adicionar; falta **olhar** as imagens re-gravadas de `ScreensTest`/`Screens360Test` (passo humano).
3. **Passo 23** — o teste "estado sobrevive à recuperação" como escrito afirma algo falso (um `popBackStack()` sem
   `saveState` descarta o estado salvo). Precisa de `saveState` explícito no cenário.
4. **Passo 26** — `FormRotationTest` precisa de uma activity de teste; `setContent` de uma compose rule não sobrevive
   a `recreate()`.
5. **Menor, verificado e aceito:** `CalendarPlanTest.aRoutineIsNeverListed` é tautológico (o tipo garante); o
   calendário recebe todas as hábitos e filtra arquivado no motor (`MainActivity.kt:1384` — passou a filtrar
   `active` também na rota, em duplicidade defensiva com o motor); `CalendarPlan.cells` recebe `now` sem usar.

## TERCEIRA PASSADA — resultado (2026-12-07)

Re-derivado só do código, sem as notas da implementação. Nada do que a segunda passada deu por verificado foi aceito
sem evidência; os passos 1–22, 25, 27 e 30–33 confirmaram. Quatro lacunas foram encontradas e **corrigidas nesta
passada**:

1. **Passo 26 — o rascunho ainda morria na rotação.** `PageEditor` (memória) usava `remember`, e o *estado de abertura*
   das folhas era `remember` segurando entidades: `Memory.adding`, `Routines.editing`, `Habits.adding/template/editing/
   detail`, `Places.adding/editing/managing/simulating` e o editor de gatilho dentro da folha de gestão. Ao girar, a
   folha fechava e levava junto os campos `rememberSaveable` — o cenário de aceitação do plano não passava. Agora todos
   são identidades `rememberSaveable` (id da linha, 0 = novo, índice do template) e a linha é re-resolvida na lista;
   `HabitEditor.whenOpen` também virou `rememberSaveable`. `FormRotationTest` (novo) prova em rotina, hábito vindo de
   template e página nova de memória, via `StateRestorationTester.emulateSavedInstanceStateRestore()` — o caminho que o
   repo já usa para o mesmo evento (`BackAndInsetsTest.kt:64`), porque não existe activity de teste e `setContent` não
   sobrevive a `recreate()`. Desvio do texto do plano registrado no cabeçalho.
2. **Passo 10 — regenerar era tocável sem nada para regenerar.** A linha agora é `enabled = regen != null`
   (`Chat.kt`), com `chat_regen_only_last` como motivo quando desabilitada.
3. **Passo 13 — o compromisso falho oferecia planejar o dia que não conseguiu ler.** `CommitmentBlock` passou a mostrar
   `ui_retry` (e `HomeActions.onReloadCommitment` reinicia o ciclo de leitura em `MainActivity.nextCommitmentCard(retry)`);
   "Plan my day" fica só no dia vazio de verdade. Alvo de 48 dp nos dois botões.
4. **Passo 21 — "Plan this day" no calendário não desenhava nada.** `PlanSheetHost` só era composto nas rotas Home e
   Tasks; a rota do calendário agora o compõe igual, com `openPlan(d)`/`applyPlan` compartilhados. A rota passa
   `habits.filter { it.active }` (o motor volta a filtrar).
5. **Passos 28/29 — dois resíduos mecânicos.** O estado vazio de Places era um `Text` solto e virou `EmptyState`
   (`Places.kt:144`); os cinco filtros da Activity eram `FilterChip` de 32 dp e agora usam uma pílula única de 48 dp
   (`ActChip` em `ActivityScreen.kt`), como Memória e Pessoas já faziam.

**Fechado com recusa registrada (não é pendência):** passo 23. O `NavHost` é descartado enquanto a pilha está vazia
(`MainActivity.kt:969-977`), então nenhum estado de tela *pode* sobreviver à recuperação; a versão afirmada na segunda
passada ("o contador de uma tela sobrevive") foi retirada do plano. O que `ShellTest` garante é o que existe: a
recuperação cai no chat, com uma entrada, e o drawer continua alcançável.

**Ainda divergente, deixado aberto com razão:** passo 28 (a semana não tem long press; o toque do cartão de hábito é um
contador em dia com meta > 1, por decisão comentada no código; Hábitos tem três lugares de adicionar e Listas dois) e
passo 29 (`Helpers.spanLabel` monta rótulo em inglês fora da composição; seu único chamador é
`HelperLive.lostBecause`, que não recebe `Context` e cuja frase inteira é inglesa — localizar é trocar assinatura, não
string). Ambos exigem decisão de produto, não um conserto mecânico.

## PASSADA 7 (cold, 2026-12-08) — auditoria de novo, sem aceitar as notas acima

Seis leituras paralelas (passos 1–5, 6–11/15/16/33, 12–14/22–25, 17–21, 26–32 e corte transversal) re-derivaram os 33
passos do código; cada teste citado foi aberto para ver se a asserção pode falhar. Achados e correções desta passada
estão em `docs/plans/ui-ux-audit-remediation-2026-12-07.laudo-8.md`. Em resumo:

- **Passo 23 deixou de ser uma recusa**: o `NavHost` já ficava composto sob o overlay; o que faltava era guarda de
  regressão. `ShellWiringGuardTest` (novo, JVM puro) lê `MainActivity.kt` e falha se o grafo voltar para dentro do ramo
  da pilha vazia, se a recuperação remontar (`key(`) ou se o overlay aparecer antes de uma tela ser desenhada. O caso
  “contador sobrevive” continua retirado, agora com o motivo certo (pilha vazia não tem destino vivo).
- **Follow-up dentro de cartão de pergunta** passou a preencher a resposta (`LocalOpenUiPick`) em vez de enviar; dois
  testes novos cobrem pick e fora-do-pick.
- **Gerador do prompt** (`tools/gen-agent-prompt.mjs`) ganhou a regra de um toque por botão, que antes só existia no
  asset e seria perdida ao regerar.
- **Project chat**: falha de envio é dita uma vez (linha fixa) e `showsListProblem` tem teste.
- **Calendário**: tocar célula de outro mês move o subtítulo junto; pular para data tem teste que prova a seleção e a
  agenda do dia escolhido; `routineSlots` ganhou seis casos (diário, noturno, limites, desabilitado, inválido, semanal,
  “at”).
- **Busca**: `ChatSearchEscapeTest` prova contra Room que `%`, `_` e `\` são literais, que só `user/agent/report` são
  buscados e que o limite corta pela ordem.
- **Carregamento**: Inbox esconde a contagem e Places espera a leitura de lugares no primeiro frame, ambos com teste.
- **Alvos**: dois botões de resposta do chat em 44 dp → 48 dp. Um botão de adicionar dentro do `EmptyState` duplicava o FAB e foi revertido (um lugar de adicionar).
- **Testes que faltavam**: gaveta da Activity, ordem completa do sheet de anexo + long press não abre o sheet,
  toque/long press da semana e fala dos sete dias, exclusão permanente de 21 páginas após o sheet, pílula “N novas
  mensagens”, e o caso do portão de tradução para a regra estrita de 1 palavra em pt.
- **Documento**: cabeçalho do plano corrigido (linha de base 15 falhas/4 classes; passo 23;
  `ImageCommitTest`/`ImageCommitDeviceTest` não construídos por causa do R1).

**Validação após a passada:** `:app:testDebugUnitTest` 4.436 testes, 15 falhas (linha de base: `HandoffTest` 3,
`MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7); `:app:assembleDebug` BUILD SUCCESSFUL;
`check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando; `test_check_translations.py` 15 OK.

## PASSADA 8 (fria, 2026-12-09) — resultado

Sessão nova, sem contexto das anteriores. Os 33 passos foram re-derivados do código em cinco missões de leitura
paralelas, cada uma obrigada a citar `arquivo:linha` e a abrir os testes nomeados para decidir se a asserção pode
falhar. Nenhum requisito ficou sem código correspondente.

**Lacunas fechadas (14):** o **Review Focus 3** (a maior, aberta desde a passada 7) — `now` congelado deixava o
calendário chamar ontem de hoje depois da meia-noite; agora `CalendarPlan.millisUntilDayChange` mede a próxima
meia-noite local (DST incluído), `CalendarScreen(clock:)` dorme até ela e relê, `ON_RESUME` cobre o doze, e o mês
deriva da seleção (regra 9); testes `CalendarPlanTest` (4 casos) e
`CalendarBehaviourTest.aScreenLeftOpenAcrossMidnightMovesToTheNewDayByItself`. Também: estado do toque durável no
runtime (`tapStateSafely`, `setMeta` booleano, sem "You chose:" órfã, `RemoteSession` chama `onFailed`), string
`chat_tap_failed` nos 54 locales, chat de projeto com uma só superfície de falha, edição sem mudança não abre
confirmação destrutiva, busca pelas correspondências mais novas + `wholeMore` vindo do store (51→50),
carregamento real da tela de Notificações, `applyPlan` no dia da prévia, e o "adicionar" único em Lists/Habits
(`testTag` `lists-add`/`habits-add`; dois testes antigos reescritos).

**Refutados com evidência:** o inglês do `ApprovalCard` (já mapeado em `:225-226`), as ações de dia vazio (o
passo 19 as pede ali), a rolagem da agenda ao trocar o dia (fora do spec) e o loading de Calendar/Tasks/Lists/
Approvals (o passo 13 não os nomeia).

**Decisões registradas (não lacunas):** folha de cartão marca o toque como enviado no ato; proposta de passos
usa envio silencioso; o check (a) do gate fica restrito a pt-BR/pt-PT por extenso — aplicado aos 52 locales que
enviam inglês por decisão 8 daria **5.018 problemas** e esconderia os vazamentos que ele existe para achar.

**Validação após a passada:** `:app:testDebugUnitTest` 4.443 testes, 15 falhas (só `HandoffTest` 3,
`MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova); `:app:assembleDebug` BUILD
SUCCESSFUL; `check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando;
`test_check_translations.py` 15 OK. **Laudo:** `docs/plans/ui-ux-audit-remediation-2026-12-07.laudo-9.md`.
**Pendências de teste (sem lacuna de comportamento):** dedup concorrente de `tapAccepted`; call sites reais de
exclusão por 10 s; fiação de falha de envio na `MainActivity`; segundo `openUri`/`onMarkSaved`; apertar longo em
bolha só de foto; ramo positivo da linha de colar; `Notice.at` (documentação).

## PASSADA 9 (fria, 2026-12-09) — resultado

Sessão nova, sem contexto das anteriores. Os 33 passos foram re-derivados do código em cinco missões de leitura
paralelas; cada achado foi conferido no código pelo auditor antes de virar correção, e cada teste nomeado foi aberto
para decidir se a asserção pode falhar. Nenhum requisito ficou sem código correspondente.

**Lacunas fechadas (20): 3 de comportamento e 17 de prova.**

- **Decisão 9/17 do §3 — hábitos fora do dia na aba Today.** Era o item que as passadas 6–8 deixaram como "sem passo
  dono". A spec C.10 (`docs/ui-ux-audit-2026-12-07.md:533-547`) o descreve como defeito, então não era vetoável por
  omissão. `Habits.kt:125` calcula `offToday`; a aba Today (`:239-256`) desenha uma seção sob o cabeçalho "Not today"
  com cartões `dimmed = true` (`Modifier.alpha(0.55f)`, `:293,330`), ainda clicáveis; a linha antiga só aparece quando
  não há nada devido nem fora do dia. `HabitsBehaviourTest.aHabitNotDueTodayStaysOnTodayAndCanBeMarked` prova com um
  hábito semanal de segunda numa terça.
- **Cartão da aba Today sem rótulos de gesto.** `Habits.kt:345-346` ganhou `onClickLabel` (`tasks_mark_done`, ou
  `ui_undo` quando feito) e `onLongClickLabel` (`habits_open_details`), como o WeekCard. Os dois testes de cartão
  asserem o rótulo na semântica.
- **Linha de lista do OpenUI abaixo de 48 dp.** `OpenUiView.kt:592` ganhou `heightIn(min = MinTarget)` +
  `height(IntrinsicSize.Min)`; `OpenUiListGuardTest.aListRowIsAtLeastFortyEightDpTall` mede uma linha sem subtítulo.

**Prova endurecida (17):** o WeekCard que nunca era desenhado (faltava `startTab = 1`); a semana da screenshot
estruturalmente diferente do mês (42 vs 7 células); a célula selecionada depois da seta; o swipe depois de escolher
outro dia; "Plan this day" com o dia escolhido (`CalendarAgendaTest`); a faixa 5–120 do Focus (`FocusValidationTest`,
novo); `ChoiceLineTest` sem as duas asserções que não podiam falhar; `QuestionDoubleTapTest` provando uma notícia e
nenhum turno; `CardSheetTapTest` com contador de dismiss; `ChatActionsTest` sem asserções sobre lista imutável e com
"edição sem mudança não abre a confirmação"; `ChatAccessibilityTest` conferindo o `contentDescription` do Stop;
`StepProposalKeepsAttachmentsTest` sem as asserções sobre um `ComposerBox` fora da composição; a linha de posição do
histórico no lugar da linha 180 frágil; o aviso "parcial" ausente com o chat inteiro carregado; as 18 linhas do
drawer; a ordem da folha de anexo; e a fiação de `MainActivity` num guarda novo (`PlanWiringGuardTest`), que fixa
`sendQuiet` na proposta de passos, `ChatOnScreen.showing()` no aviso de falha, `Routes.Habits`/`openPlan` no
calendário e `"saved"` no meta.

**Validação após a passada:** `:app:testDebugUnitTest` 4.456 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4,
`RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; os 13 testes a mais são os desta
passada. `check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando. Nada mudou em strings,
recursos, schema (segue 12) ou manifesto. **Laudo:**
`docs/plans/ui-ux-audit-remediation-2026-12-07.laudo-10.md`.

**Continua aberto (do laudo):** passo 31 pela R1 declarada; revisão visual humana das imagens; profundidade dos testes
do passo 9 no nível da `MainActivity`; 48 dp dos botões de resposta do chat sem caso em `TargetSizeTest`; ordem
"Paste por último" com imagem provada só por guarda de código; células de 22 dp da grade semanal (indicadores, não
alvos); `helpers_under_a_minute` realizado pela chave `ui_under_a_minute`; inglês fora da lista do passo 29; check (a)
restrito a pt-BR/pt-PT.

## PASSADA 10 (fria, 2026-12-09) — resultado

Sessão nova, sem contexto das anteriores. Os 33 passos foram re-derivados do código em cinco missões de leitura
paralelas (1–5; 6–11/15/16/33; 12–14/22–25; 17–21/26–27; 28–32 + restrições globais), cada uma obrigada a citar
`arquivo:linha` e a abrir os testes nomeados para decidir se a asserção pode falhar. Todo achado foi conferido no código
pelo auditor antes de virar correção. Nenhum requisito ficou sem código correspondente.

**Lacunas fechadas (14): 4 de comportamento e 10 de prova.**

- **S7 — a folha de cartão dizia "enviado" antes de enviar.** `ui/CardViews.kt:152-163` gravava `ChatAct.SENT` no
  toque; agora grava `SENDING`, e `ChatAct.effective` transforma um `SENDING` com mais de 30 min em `FAILED`.
  `CardSheetTapTest` segue verde.
- **S4 — o toque era aceito antes de o turno acabar.** `AgentRuntime.startBranch` chamava `tapAccepted` de forma
  otimista; um branch falhado deixava a linha "You chose:" como aceita. O registro passou para `launchTurn`, depois do
  `finally { endBranchTurn(b) }`, olhando `Branch.outcome` (`:943`): `"done"` → aceito, qualquer outro → falhado.
  `BranchingTest`/`ChoiceLineTest` verdes e o aviso de compilador da primeira tentativa sumiu.
- **S29 — "Your agent" fixo em inglês.** `ApprovalCard.kt:331` agora usa `chat_your_agent`.
- **S29 — três alvos abaixo de 48 dp.** "Read it" (`Chat.kt:1176`), "Try again" (`:1183`) e o retry do compositor
  (`:2167`) ganharam `heightIn(min = MinTarget)`.
- **Prova (10):** `TargetSizeTest` mede os botões de resposta do chat de projeto; `CalendarBehaviourTest` prova o
  `ON_RESUME` do calendário com `LifecycleOwner` falso; `FocusValidationTest` prova 5/120 inclusivos; `FormRotationTest`
  prova o tipo e o horário do rascunho de rotina após rotação; `InboxStateTest` prova a descrição do estado Done;
  `HomeBlocksTest` prova o adicionar da Home a 844 dp; `AppRoutesTest` fixa `person/3`→`people` e `notifications`;
  `ShellWiringGuardTest` recusa `key(` antes do `NavHost`; o `Row` de falha do chat de projeto foi extraído para
  `ProjectSendFailureRow` (novo `ProjectSendFailureRowTest`, com tag, texto com/sem detalhe, Retry de 48 dp e callback);
  e `ChatJumpTest` prova que o pill "Jump to latest" traz "message 200" para a tela.

**Validação após a passada:** `:app:testDebugUnitTest` 4.465 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4,
`RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL;
`check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando; `test_check_translations.py` 15 OK.
Nada mudou em strings, recursos, schema (segue 12) ou manifesto. **Laudo:**
`docs/plans/ui-ux-audit-remediation-2026-12-07.laudo-11.md`.

**Continua aberto (do laudo):** passo 31 pela R1 declarada; revisão visual humana das imagens; fiação de `MainActivity`
de ponta a ponta (só guardas de código e testes de tela); a Home usa spinner compacto e cartão de falha próprios em vez
de `LoadingState`/`ErrorState` (desvio registrado, comportamento equivalente); `rememberLoaded` mantido nas leituras
locais; truncamento da agenda sem "mais" explícito; provas que o Robolectric não sustenta (Save do `FileCard` via
`MediaStore`, semântica de seleção do "Select text", closures de undo exercitadas pelo DAO); `routineSlots`/`Habit.at`/
`now` sem chamador; `ModifierRoutesTest` citado pelo plano não existe neste repositório; inglês fora da lista do passo
29; check (a) restrito a pt-BR/pt-PT.

## PASSADA 11 (fria, 2026-12-09) ? resultado

Sess?o nova, sem contexto das anteriores; os 33 passos re-derivados do c?digo em cinco miss?es de leitura paralelas,
cada achado reconferido nesta sess?o e cada teste nomeado aberto para decidir se a asser??o pode falhar. Nenhum
requisito ausente. Fechadas **21 lacunas**: 17 de comportamento ou higiene e 4 de prova.

**Comportamento/higiene.** O acerto do toque roda em `NonCancellable` (um `stop()` cancelava a escrita e o bot?o ficava
"sending"); `send` grava `sending` no enfileiramento e recusa o segundo toque por `tapsQueued` (a ponte da tela libera em
6 s, o toque duplicava); no modo pareado o toque vai para `linked.db` via `tapRows()`/`setTapState` (antes ia para o banco
do telefone: aviso falso, sem `sent`, linha `choice` ?rf?) e `sent` ? monot?nico; `ChatAct.STALE_SENDING_MS` 30 -> 50 min
(o teto real do turno ? 45); `recordAnswer` avisa quando n?o conseguiu gravar (`chat_answer_failed`, nova); a confirma??o
de editar/regenerar conta as respostas que ser?o apagadas (`chat_replace_turn_count`, plural novo); os Undos de h?bito
(un-check e archive) recusam quando a linha mudou (`ui_undo_conflict`); Places n?o diz "nenhum acionador" enquanto l?
(`triggersLoading`); a agenda volta ao dia tocado (`rememberLazyListState` + `LaunchedEffect(selected)`); `planDate`
sobrevive ? rota??o (epoch day em `rememberSaveable`); a p?lula de novas mensagens vai ao ?ltimo item real; "mais 50" s?
aparece quando existe uma correspond?ncia a mais (a busca pede limite+1) ou quando o store diz que h? mais; o r?tulo
falado do cart?o de h?bito diz o gesto que o toque faz, nas duas abas; linhas de follow-up, chips de fonte e a c?lula do
calend?rio cumprem 48 dp (a c?lula por `minimumInteractiveComponentSize`, medida nos limites de toque a 360 dp); a mesma
foto entra uma vez (seletor por `addPhoto`, arquivo nomeado pelo SHA-1); sete frases em ingl?s no pt-BR/pt-PT passavam
pelo gate por uma linha `*` ? traduzidas e a allowlist virou por locale; dez `values-night/strings*.xml` duplicados e n?o
rastreados foram apagados (s? `colors.xml` fica); `docs/features.md` ganhou os tr?s fatos que faltavam (Not today, linha
de h?bito abre H?bitos, teto de 50 min).

**Prova.** `ChoiceLineTest` ganhou o caso de `deleteTurn`/`restoreTurn` com a linha de escolha; `AskNoTest` agora fornece
`LocalOpenUiTarget` e prova a guarda do pick; `PlacesScreenTest` prova o carregamento dos acionadores; `ComposerPasteTest`
prova a foto ?nica; `CalendarBehaviourTest` prova o reposicionamento da agenda; `TargetSizeTest` mede os limites de toque
da c?lula a 360 dp; `ChatSearchTest` ganhou os dois casos da linha de "mais" (p?gina exatamente cheia e uma a mais); e
`ChatActionsTest` passou a exigir a contagem na confirma??o.

**Valida??o ap?s a passada:** `:app:testDebugUnitTest` 4.472 testes, 15 falhas (s? `HandoffTest` 3, `MachinesTest` 4,
`RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL;
`check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando; `test_check_translations.py` 15 OK.
Schema segue 12. **Laudo:** `docs/plans/ui-ux-audit-remediation-2026-12-07.laudo-12.md`.

**Continua aberto (do laudo):** passo 31 pela R1 declarada; revis?o visual humana das imagens; fia??o de `MainActivity`
de ponta a ponta; `rememberLoaded` nas leituras locais (leitura que falha fica no spinner, n?o vira `ErrorState`);
truncamento da agenda sem "mais" expl?cito; ingl?s fora da lista do passo 29; check (a) restrito a pt-BR/pt-PT; provas que
o Robolectric n?o sustenta (Select text, Save do `FileCard` via `MediaStore`, arrasto num `ModalDrawerSheet` real, closures
de undo pelo DAO); `ModifierRoutesTest` n?o existe neste reposit?rio; res?duos escritos no laudo (`tapAccepted` com linha
sumida, `flowArrived` com segunda inst?ncia do flow, Home acima da dobra s? em dia leve, `ChatAct.mark` em meta ileg?vel,
`routineSlots`/`Habit.at`/`now` sem chamador).

## PASSADA 12 (fria, 2026-12-09) - resultado

Sessão nova, sem contexto das anteriores; os 33 passos re-derivados do código em cinco missões de leitura paralelas,
cada achado reconferido nesta sessão e cada teste nomeado aberto para decidir se a asserção pode falhar. Nenhum
requisito ausente. Fechadas **14 lacunas**: 3 de comportamento, 1 de documento e 10 de prova.

**Comportamento/higiene.** Um toque que abria **ramo** (correção ou adição) podia ficar "enviando" por até 50 min
depois de **Stop**, com o botão travado: o acerto (`tapAccepted`/`tapFailed`) corria fora do `finally`, e `stop()`
cancela o job do ramo — escrita em corrotina cancelada nunca chega ao Room. Agora o acerto está no `finally`, com
`cancelled` (`Job?.isCancelled`) separando parada de erro e `withContext(NonCancellable)` na escrita; o ramo de ACK
recebeu o mesmo tratamento (`AgentRuntime.kt:976-990` e `~:943`). No tablet, a memória em duas colunas nunca recebia
`linked`: uma página de computador pareado era apagada num toque, sem confirmação e sem desfazer, embora
`DataOps.deleteMemory` devolva `Permanent` para página pareada. `MemoryTwoPane` ganhou `linked` e repassa a
`WikiPageScreen`; `MainActivity` passa `linked = remote != null` (`Memory.kt`, `MainActivity.kt`). E no modo pareado a
busca do chat e o "salvo" usavam `g.db` enquanto a conversa em tela é `dataDb = remote?.db ?: g.db`: a busca procurava
no telefone e o "salvo" lia/escrevia o banco errado; ambos passaram a usar `dataDb.chat()`.

**Documento.** O plano ainda dizia `STALE_SENDING_MS` de 30 min; o código tem 50 desde a passada 11. §5.1 alinhado ao
código, com o motivo escrito (o teto do próprio turno é 45 min).

**Prova.** `ChatActTest` exige o teto maior que 45 min; `OpenUiButtonsAndPromptTest` prova o follow-up dentro de
cartão de pergunta chamando `pick` (sem envio nem toque), mede a linha em ≥48 dp e prova que um toque falho desenha
"Tocar para tentar de novo" e aceita novo toque; `BranchTapStopTest` (novo) para um ramo e exige `FAILED` e nenhuma
linha de escolha; `MemoryScreenTest` prova a confirmação na duas colunas pareada; `DrawerScrollTest` prova o arrasto
vertical rolando a gaveta sem fechá-la (Revisão 2); `PlanWiringGuardTest` fixa a Home apontando para cada tela, o
calendário só com hábitos ativos e o dia pedido, e "Nova conversa" chamando `startNewChat()`; `CalendarPlanTest` cobre
o dia de 25 h; `CalendarAgendaTest` prova que pausa não vira feito e que o dia vazio explica a agenda; e
`ChatHeaderAndComposerTest` prova "Colar" como última linha quando há foto no clipboard; e `ReplyNotificationTest`
passa a ouvir a ponte do telefone (uma `RecordingPhone`) em vez da gaveta de notificações, cujo id é um só na suíte
inteira — era o que fazia o caso sem chave falhar só nas execuções longas.

**Validação após a passada:** `:app:testDebugUnitTest` 4.486 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4,
`RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL;
`check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando; `test_check_translations.py` 15 OK.
Schema segue 12. **Laudo:** `docs/plans/ui-ux-audit-remediation-2026-12-07.laudo-13.md`.

**Continua aberto (do laudo):** o caminho de toque **pareado** sem teste (`tapsQueued`/`tapRows`/`setTapState`);
retenção de anexos após proposta de passo só por guarda de fonte; aviso de falha de `recordAnswer`; fechamentos de
exclusão provados no DAO e na tela; `flowArrived` sem teste e a rota Focus sem ramo de erro (`MainActivity.kt:1051`);
círculos de dia da semana em Rotinas com ~42 dp a 360 dp (`Routines.kt:296-302`, exige redesenho da linha); queda de
`DateText.format`; nome SHA-1 da foto; check (a) do gate estrito só para pt-BR/pt-PT; linhas `*`/`pt`/`night` na
allowlist; passo 31 entregando a linha de colar que já existia (R1) em vez do chip D.9.2; dicas próprias da Home em
sub-seções; `chat_opened_sign_in` sem uso; e a revisão humana das imagens, o IME real e a fiação de ponta a ponta, que
só aparelho e pessoa provam.

## PASSADA 13 (fria, 2026-12-10)

**Método.** Sessão nova, sem contexto das anteriores. `BASE` continua não existindo: a conferência usou
`HEAD = 39ad9ea` mais mtime, como as passadas 4–12. Os 33 passos foram re-derivados do código em cinco missões de
leitura paralelas — (1) 1–5, (2) 6–11/15/16/33, (3) 12–14/22–25, (4) 17–21/26/27, (5) 28–32 e as regras globais —,
cada uma obrigada a citar `arquivo:linha` e a abrir cada teste nomeado para decidir se a asserção pode falhar. Todo
achado foi reconferido no código antes de virar edição. Veredito: nenhum requisito ausente; **35 lacunas**
encontradas (12 de comportamento/higiene, 23 de prova), **33 fechadas** nesta sessão.

**Comportamento/higiene.** Um **Stop antes do turno** deixava o botão "enviando" para sempre: o acerto ficava fora do
`finally` do turno inteiro (a passada 12 só havia tratado o ramo). `runTurn` agora envolve o corpo num `finally` com
`NonCancellable` e um único ponto de liquidação (`accepted`). Uma escrita "enviando" atrasada reabria um botão já
falhado, porque o `at` era relido em cada sítio: `send()` captura um `at` e `setTapState` recusa carimbo mais antigo
que o gravado, nas duas pontas (inclusive o pareado). `tapAccepted` só insere a linha "Você escolheu" quando
`setTapState(SENT)` deu certo — antes, uma falha de escrita deixava a linha órfã. Toques mortos repetidos empilhavam o
mesmo aviso; `AppNotice.sayOnce` fecha a decisão 29 ("diz uma vez"). A volta da **semana para o mês** no calendário
usava a âncora e descartava o dia tocado na grade; agora volta por `selected`. O **cartão de meta** listava tarefas
concluídas na aba do agente, contra a decisão 15 (o progresso continua contando as concluídas). A **semântica da célula
do calendário** engolia o selo de contagem: número e selo passaram a limpar a própria fala e o selo ganhou `testTag`
(sem isso nenhum teste podia afirmá-lo). A **aprovação falha no assistente** dizia `Approval.FAILED` em inglês fixo;
agora usa `chat_approval_failed`, como o cartão do chat. Os **círculos de dia da rotina** tinham ~39 dp a 360 dp e
viraram um `FlowRow` de 48 dp com `testTag`. Toda **bolha** nascia em modo de seleção (`selecting` default `true`);
agora é `false` e só o item escolhido entra. A **allowlist de tradução** escondia vazamentos: saíram 3.140 linhas
`night <key>` mortas (a pasta `values-night` não existe mais) e as duas linhas `*` de frase inteira (`wake_up_intro`,
`onb_key_openai_3`), com 21 linhas por locale no lugar para os idiomas que legitimamente mantêm nomes de produto em
inglês. Três **citações do plano** estavam erradas: `AgentRuntime.kt:513` é `CardDeleteTool` (o `systemPrompt` começa
em `:524`), a chave do "menos de um minuto" é `ui_under_a_minute`, e o gate percorre 54 pastas de locale — corrigido
no plano, `AGENTS.md` e `CORE.md`.

**Prova.** `ShellWiringGuardTest` passou a exigir `navigate(…ChatRoute)` na recuperação (antes aceitava qualquer
`popUpTo(0)`); `InboxStateTest` conta os três chips selecionáveis em vez de procurar a ausência de "Tudo";
`LoadingFirstFrameTest` afirma que o texto de vazio de Focus/Rotinas/Lugares **não** está no primeiro quadro;
`ChatJumpTest` ganhou o caso com turno em andamento (o pill pulava para a linha de trabalho); `TargetSizeTest` mede os
sete círculos de dia; `HabitsEmptyTest`/`ListsBehaviourTest` exigem **uma** superfície de adicionar;
`ComposerPasteTest` fixa que seletor e clipboard passam ambos por `importImage` + `addPhoto`;
`OpenUiButtonsAndPromptTest` falha se `tools/gen-agent-prompt.mjs` perder a regra de um toque; `ChatGesturesTest` cobre
o toque longo na bolha **do agente**; `ChatActionsTest` cobre a edição vazia (Salvar desabilitado, nenhuma folha);
`ChoiceLineTest` exercita a deduplicação; `QuestionDoubleTapTest` o aviso único; `CalendarBehaviourTest` toca um dia
depois de rolar para outro; `CalendarPlanTest` usa 12/12/6 e prova o corte no meio do dia; `PlanWiringGuardTest` exige
`openPlan(d)` e lê o bloco do calendário; `TasksBehaviourTest` prova o cartão de meta; `CalendarAgendaTest` conta o
selo. Dois testes novos: `AssistApprovalFailureTest` (frase da aprovação falha no idioma do app) e
`DestructiveUndoWiringTest` (os 13 sítios de exclusão restaurável em `MainActivity.kt` ainda postam `ui_undo`, mais o
lote de memória). Um teste de `CalendarWeekTest` **passava por sorte de coordenada**: clicava no cabeçalho do seletor
de data, que troca para a grade de anos, e o toque caía numa célula do diálogo por acaso — foi reescrito para clicar na
célula do próprio seletor pelo texto que ela fala.

**Validação após a passada:** `:app:testDebugUnitTest` 4.500 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4,
`RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL;
`check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando; `test_check_translations.py` 15 OK.
Schema segue 12. **Laudo:** `docs/plans/ui-ux-audit-remediation-2026-12-07.laudo-14.md`.

**Continua aberto (do laudo):** cinco telas sem ramo de falha (Focus, Lugares, Inbox, Hábitos, Rotinas — `Room` emite
ou não emite; um `Failed` real pediria envelope de coleta novo); o fallback de `DateText` não é injetável; `planState`
não é salvável (a folha do plano fecha na rotação); a linha de hábito abre a lista, não o hábito (limite declarado pelo
plano); `RemoteAnswerTest` exercita `claimAnswer`, não o RPC; a linha `pt` da allowlist relaxa as duas pastas e a
checagem estrita de inglês vale só para pt-BR/pt-PT; ~11 `FilterChip` crus sem piso explícito de 48 dp; `ScreensTest`
sem asserção (revisão humana das imagens); `ChatSearchTest` injeta `olderHidden`; passo 31 pela R1 (campo nativo e
`ImageCommitDeviceTest` não construídos); fiação de `MainActivity` de ponta a ponta só no aparelho; e
`chat_opened_sign_in` sem uso.

## PASSADA 14 (fria, 2026-12-10)

**Método.** Sessão nova, sem contexto das anteriores. `BASE` continua não existindo: a conferência usou
`HEAD = 39ad9ea` mais mtime, como as passadas 4–13. Os 33 passos foram re-derivados do código em cinco missões de
leitura paralelas — (1) 1–5, (2) 6–11/15/16/33, (3) 12–14/22–25, (4) 17–21/26/27, (5) 28–32 e as regras globais —,
cada uma obrigada a citar `arquivo:linha` e a abrir cada teste nomeado para decidir se a asserção pode falhar. Todo
achado foi reconferido no código antes de virar edição. Veredito: nenhum requisito de comportamento ausente;
**6 lacunas** encontradas (2 de comportamento, 1 de higiene de tradução, 3 de prova), **todas fechadas**.

**Comportamento/higiene.** A **folha de cartão** gravava `ChatAct.SENDING` com `OpenUiTarget(id = -1)` e nenhum turno
para reportar; `ChatAct.effective` transformava isso em `FAILED` após 50 min, reabilitando o botão e anunciando
“falhou” para uma ação que só pede ao agente. Agora grava `SENT` depois de `onAct`, quando a fila aceita o toque
(`CardViews.kt:146-169`) e `CardSheetTapTest`
prova o estado estável, a folha aberta e o botão travado. O **swipe do calendário depois da meia-noite** partia de
ontem quando nenhum dia fora tocado: `pointerInput(week, monthText, anchorText, selectedText)` não mudava de chave
(seleção `null`), então o handler guardava o `selected` capturado antes da meia-noite; agora a chave leva `selected`
(`Calendar.kt:227-241`), com caso novo em `CalendarBehaviourTest`. A string **`chat_opened_sign_in`** seguia publicada
em 55 pastas sem nenhum emissor, e `LabelTruthTest` afirmava a ausência dela — um teste que não podia falhar; saiu das
55 pastas (filtro de linha preservando CRLF) e o teste virou `aConnectTapSaysAnsweredNotOpened`, afirmando
`chat_answered`.

**Prova.** O fallback de `DateText` não era exercitável: `DateText.applyFallback(skeleton, raw)` separa a decisão do
`DateFormat.getBestDateTimePattern`, e `DateTextTest` agora formata 07/12/2026 com o padrão devolvido para `null`
(`Monday, 7 December`), além de branco e skeleton desconhecido. `QuestionDoubleTapTest` limpa `AppNotice` no `@Before`
(o aviso global sobrevivia entre testes porque o host de timer não é composto). O caso de rotação da rotina comparava
`07:00`/`daily` com o rascunho em branco, que já nasce assim; agora escolhe o template **Bank watch** (email,
`from:alerts@mybank.co.za`) e prova o tipo e o campo de busca depois de restaurar. `CalendarBehaviourTest` ganhou o
swipe pós-meia-noite (31/01 23:59:59 → 01/02 00:00:01: fecha janeiro e pousa em março; sem o conserto pousava em
fevereiro).

**Documento.** Nove pontos do plano estavam errados ou obsoletos e foram corrigidos: o “ou o 1º” da regra 9 e do §6
(`monthStep` só clampa), `say` → `sayOnce` no passo 5, a assinatura `((ActSource) -> Unit)?` do passo 6, o timer do
passo 8 (ignora o retorno de `dismiss` e limpa o próprio id, um `LaunchedEffect` por linha), `EditMessageTest`/
`ResendTest` → `ChatActionsTest` no passo 10, “53” → **52** locales no passo 30 e na decisão 8, o bloco
**Shipped (R1)** do passo 31, a divergência aceita da leitura do calendário em §9 e o comentário do gate
(a checagem estrita de inglês vale só para pt-BR/pt-PT). `TODO.md:91-95` e o bloco de estado de
`docs/ui-ux-audit-2026-12-07.md:8-11` apontam a passada 14 e as duas pendências humanas.

**Segunda conferência.** Outro leitor, também sem contexto, refez a leitura e achou quatro divergências de documento e
uma de ordem: “53” ainda aparecia em **três** pontos normativos (linhas 93, 148, 688/R7), além dos três já corrigidos —
seis no total, todos **52**; o passo 7 ainda mandava `SENDING` e o código marcava `SENT` antes de entregar o toque à fila
(agora `fn` → `mark`, para uma lambda que lança não exibir “Enviado”); o passo 20 ainda descrevia `pointerInput(month)` e
`atDay(clamp(...))` (agora `CalendarPlan.monthStep` e a chave com `selected`); e a seção de 2026-12-07 do relatório de
auditoria afirmava que o handoff e o `FormRotationTest` não existiam — ganhou o aviso **Registro histórico** apontando
este laudo. Nenhum requisito ausente; `CardSheetTapTest` reexecutado depois da mudança de ordem.

**Validação após a passada:** `:app:testDebugUnitTest` 4.501 testes, 15 falhas (só `HandoffTest` 3, `MachinesTest` 4,
`RuntimePacksTest` 1, `ScreenSessionTest` 7; nenhuma classe nova), 10 pulados; `:app:assembleDebug` BUILD SUCCESSFUL;
`check-translations.py --quiet` 54/0; `translation-fill.py --check` 0 faltando; `test_check_translations.py` 15 OK.
Schema segue 12. **Laudo:** `docs/plans/ui-ux-audit-remediation-2026-12-07.laudo-15.md`.

**Continua aberto (do laudo):** cinco telas sem ramo de falha (Focus, Lugares, Inbox, Hábitos, Rotinas — `Room` emite
ou não emite; um `Failed` real pediria envelope de coleta novo); `planState` não é salvável (a folha do plano fecha na
rotação); a linha de hábito abre a lista, não o hábito (limite declarado pelo plano); `RemoteAnswerTest` exercita
`claimAnswer`, não o RPC; a allowlist `pt` tem 33 linhas por chave para valores genuinamente idênticos, e R7 significa
“sem isenção em bloco”, não “nenhuma chave pt”; ~11 `FilterChip` crus sem piso explícito de 48 dp; `ScreensTest` sem
asserção (revisão humana das imagens); provas de fiação que o Robolectric não sustenta (`LoadingFirstFrameTest` liga as
flags à mão, `HomeDestinationsTest` fornece as lambdas, `ShellTest` navega por conta própria, os guardas de fiação são
grep); `ChatSearchTest` injeta `olderHidden`; passo 31 pela R1 (campo nativo e `ImageCommitDeviceTest` não
construídos); e a fiação de `MainActivity` de ponta a ponta, que só aparelho e pessoa provam.

## FECHAMENTO — verificação final fria (2026-12-14)

Os 33 passos, 17 critérios, 18 regras e 5 Review Focus foram re-derivados do código em seis missões frias e
re-verificados; 12 lacunas reais foram fechadas com teste (âncora da semana após a meia-noite, `LoadingState` da Home e
do painel duplo de Memória, falha de escrita do toque sem contar turno + latch limpo na hora, replay após `sent`,
undo de datas/presentes de pessoa, `ErrorState` da Home, teto de 30 entradas no motor do calendário, `LabelTruthTest`,
prova real do composer em StepProposal, undos nas linhas certas e RPC real em `RemoteAnswerTest`). As capturas de
`ScreensTest`/`Screens360Test`/`TabletScreensTest` e as do plano foram revisadas imagem por imagem; resíduos de
prova/decisão estão no `TODO.md`, incluindo o passo 31 fechado pela R1. **O ciclo de passadas frias está encerrado:**
o plano só reabre com defeito reproduzível contra a spec. Plano, laudos 4–15, este handoff e o laudo final
(`ui-ux-audit-remediation-2026-12-07.laudo-16.md`) estão em `docs/plans/history/`. Validação final no laudo-16.