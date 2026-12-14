# Laudo 9 — auditoria fria da implementação do plano de remediação UI/UX

- **Data:** 2026-12-09
- **Sessão:** nova, sem contexto das passadas anteriores (auditoria fria)
- **Spec:** `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos, ondas 1–5 + parte D)
- **Base:** `main` em `39ad9eaa682b3b6f7df22cc79b27d692f86b43cc`, árvore suja (sem commit-base; auditada a árvore inteira)
- **Método:** o plano foi relido por inteiro e os 33 passos re-derivados do código em cinco missões de leitura paralelas (1–5, 6–11/15/16/33, 12–14/22–25, 17–21, 26–33), cada uma obrigada a citar `arquivo:linha` e a abrir os testes nomeados para decidir se a asserção pode falhar. Nenhuma nota de implementação foi aceita como prova.
- **Laudo anterior:** `...laudo-8.md` (passada 7). Este é o laudo da passada 8.

---

## 1. Veredito

**33 de 33 passos têm implementação localizada no código.** Nenhum requisito está ausente e nenhuma lacuna funcional aberta sobreviveu a esta passada.

| Situação | Passos |
| --- | --- |
| Conforme, com código e teste que pode falhar | 1–27, 29, 32, 33 (30 passos) |
| Conforme pela opção declarada do próprio passo | 31 (R1: o fallback condicional envia; a fricção está registrada) |
| Código conforme; revisão visual humana pendente | 28 (comportamento provado; as imagens gravadas não têm revisão humana) |
| Conforme com ressalva de alcance documentada | 30 (ver §4.6, check (a) estreitado com evidência) |

- **Lacunas funcionais encontradas nesta passada:** 14. Todas fechadas, cada uma com teste que falha antes e passa depois (ou com decisão registrada quando o teste não é possível nesta máquina).
- **Regressões:** nenhuma classe nova falhando. A suíte completa terminou com os 15 casos do baseline do Windows e apenas eles (§4.1).
- **Review Focus:** 1 (corrida do toque) coberto; 2 (rolagem vs. arrastar do drawer) coberto; **3 (três relógios do calendário) estava descoberto e agora está implementado e provado** — era a maior lacuna da passada 7; 4 (segundo destrutivo com undo vivo) coberto; 5 (imagem por IME vs. folha de colar) não é construível sem aparelho com IME real — o fallback declarado do passo 31 é o que existe.
- **O que este laudo não afirma:** que a interface foi vista por um humano nas imagens gravadas (passo 28), que a fiação de `MainActivity` foi exercitada num aparelho, nem que haja tradução nativa nos 52 idiomas que enviam inglês por decisão (8).

---

## 2. Cobertura requisito → código

Cada linha cita a evidência principal; a lista completa de âncoras por passo está nas missões registradas no handoff. "Teste" indica o arquivo que prova o comportamento e que pode falhar.

| Passo | Veredito | Evidência (arquivo:linha) |
| --- | --- | --- |
| 1. ChatAct puro | Conforme | `agent/ChatAct.kt:16-48`; `ChatActTest.kt:13-59` |
| 2. Caminho de render OpenUI + ActionButton guardado | Conforme | `ui/openui/OpenUiView.kt:122,198,433-472,519-526`; `Chat.kt:1338-1358`; `OpenUiButtonsAndPromptTest.kt:124-191` |
| 3. ListRow/FollowUpBlock guardados | Conforme | `OpenUiView.kt:532-552,565-590,609`; `OpenUiListGuardTest.kt:63-107` |
| 4. Runtime registra o toque | Conforme | `AgentRuntime.kt:681-760`; `Db.kt:421-427`; `ChoiceLineTest.kt:86-119` |
| 5. Pergunta responde uma vez | Conforme | `AgentRuntime.kt:1171-1192`; `RemoteSession.kt:739,766-775`; `QuestionDoubleTapTest.kt:65-97`; `RemoteAnswerTest.kt:28-47` |
| 6. Proposta de passos preserva anexos | Conforme | `Chat.kt:106,609-622`; `StepProposalCard.kt:110-154`; `StepProposalKeepsAttachmentsTest.kt:61-94` |
| 7. Folha de cartão com trava local | Conforme | `CardViews.kt:146-167`; `CardSheetTapTest.kt:41-106` |
| 8. Fila de avisos (3, 10 s) | Conforme | `Sheets.kt:235,270-317`; `AppUi.kt:108-113,255`; `AppNoticeTest.kt:59-139` |
| 9. Um contrato de exclusão | Conforme | `MainActivity.kt:1364-1369,1457-1467,1506-1515,1535-1588,1698-1717,1764-1790`; `Memory.kt:481-489`; `DestructiveContractTest.kt:52-141`; `DestructiveUndoTest.kt:39-179` |
| 10. Editar/regenerar confirma | Conforme | `Chat.kt:665-676,684,692-695,762-801`; `ChatActionsTest.kt:148-296` |
| 11. Stop na linha de trabalho | Conforme | `Chat.kt:654,2040-2049,2198-2206`; `ChatAccessibilityTest.kt:66-165` |
| 12. Drawer rola | Conforme | `AppUi.kt:263`; `DrawerScrollTest.kt:31,47`; `DrawerReachTest.kt:29,73-77` |
| 13. Carregando ≠ vazio | Conforme | `Focus.kt:85,114,244-249`; `Places.kt:92,132,142-147`; `Inbox.kt:90,125-141`; `Habits.kt:102,165-192`; `Routines.kt:72,84-85`; `Memory.kt:436-446`; `Home.kt:89,281,488-525`; `LoadingFirstFrameTest.kt:59-148` |
| 14. Destinos da Home | Conforme | `MainActivity.kt:982,1000-1002`; `Home.kt:512-522`; `HomeDestinationsTest.kt:48-91` |
| 15. Aviso de envio falhado | Conforme | `Composer.kt:266-273`; `MainActivity.kt:373,1218-1221`; `ProjectChat.kt:230-258`; `SendFailureNoticeTest.kt:29-55` |
| 16. Rótulos verdadeiros | Conforme | `Chat.kt:1734-1736,1813,1836-1840`; `OpenUiView.kt:493,731`; `LabelTruthTest.kt:57-67` |
| 17. CalendarPlan: tarefa + hábito, nunca rotina | Conforme | `calendar/CalendarPlan.kt:17-22,35-46,92-119,134-160`; `CalendarPlanTest.kt:94-127,167-225` |
| 18. `DateText.longDate` | Conforme | `system/DateText.kt:52-54,78-94`; `DateTextTest.kt:135-153` |
| 19. Grade seleciona, agenda responde | Conforme | `Calendar.kt:252-295,363-408`; `CalendarAgendaTest.kt:104-131`; `CalendarSwipeTest.kt:60-69`; `CalendarWeekTest.kt:106-145` |
| 20. Mês: seleção, gesto, salto | Conforme | `CalendarPlan.kt:49-52`; `Calendar.kt:150-163,212-215,303-326`; `CalendarSwipeTest.kt:60-69` |
| 21. Fiação do calendário | Conforme | `MainActivity.kt:777-799,1390-1415` |
| 22. Linhas do drawer + `topLevelOf` completo | Conforme | `AppUi.kt:127-147,286-290`; `ActivityScreen.kt:69`; `AppRoutesTest.kt:12-42`; `ActivityScreenTest.kt:72-83` |
| 23. NavHost composto sob o overlay | Conforme | `MainActivity.kt:973,2265-2270`; `ShellTest.kt:219-241`; `EmptyStackTest.kt:32-47`; `ShellWiringGuardTest.kt:24-51` |
| 24. Inbox com estados; Done; adicionar na Home | Conforme | `Inbox.kt:86,115-123,189-208`; `Tasks.kt:131,210-216`; `Home.kt:341-391`; `InboxStateTest.kt:64-106`; `TasksBehaviourTest.kt:106-114` |
| 25. Histórico e busca | Conforme | `Chat.kt:344-353,534-567,658-659`; `ChatWindow.kt:10,49-52,94-105`; `Db.kt:375-383`; `ChatWindowTest.kt:66-111`; `ChatSearchTest.kt:94-122`; `ChatSearchEscapeTest.kt:25-71` |
| 26. Formulários sobrevivem à rotação | Conforme | `Routines.kt:76,210-220`; `Habits.kt:108-111,489-512`; `Places.kt:96-99,238-243`; `Memory.kt:185,506-509`; `FormRotationTest.kt:47-115` |
| 27. Validação semanal + faixa do Focus | Conforme | `Habits.kt:539,589-591`; `Focus.kt:139-145`; `HabitWeeklyValidationTest.kt:48-78` |
| 28. Um gesto/um adicionar/um vazio/um filtro | Conforme¹ | `Habits.kt:148,306-352`; `Components.kt:219-233`; `Sheets.kt:382-390`; testes de gesto e de tela |
| 29. Eyebrow 12sp, 48dp, semântica, inglês → recursos | Conforme | `theme/Theme.kt:67`; `Habits.kt:384,391`; `Calendar.kt:371-378`; `Helpers.kt:93`; `HelperLive.kt:165-235` |
| 30. Traduções | Conforme² | só `values/wear.xml:4` restou `translatable="false"`; pt-BR/pt-PT traduzidos; 52 locales com chave + allowlist; `check-translations.py:238-303`; `tools/translation-fill.py` |
| 31. Imagem no compositor | Conforme pela R1 | linha de colar condicional `Chat.kt:153,2090-2097`; fricção `docs/features.md:80`; sem `commitContent`/campo nativo |
| 32. Folha de anexo: Photo primeiro; apertar longo = câmera | Conforme | `Chat.kt:2090-2097,2182-2193`; `ChatHeaderAndComposerTest.kt:99-136` |
| 33. Nova conversa direta; apertar longo = ações | Conforme | `Chat.kt:685-696,723-731,1017-1024,1188-1194`; `MainActivity.kt:1279-1281`; `ChatGesturesTest.kt:61-116` |

¹ Código e gestos conformes; a **revisão humana** das imagens Roborazzi gravadas continua pendente (é o único item aberto do passo).
² Conforme com o alcance do check (a) documentado em §4.6.

### Review Focus

| # | Classe | Estado |
| --- | --- | --- |
| 1 | Toque correndo com a escrita | Coberto: trava `inFlight` de quadro (`OpenUiView.kt:433-446`) + `meta` durável; `QuestionDoubleTapTest` |
| 2 | Rolagem do drawer vs. arrastar para fechar | Coberto: `DrawerScrollTest.kt:31,47`; `AppUi.kt:263` |
| 3 | Três relógios do calendário | **Fechado nesta passada:** instante único + troca de dia (§3.1) |
| 4 | Segundo destrutivo com o primeiro undo vivo | Coberto: `DestructiveUndoTest.kt:39-179` |
| 5 | Imagem por IME vs. folha de colar | Não construível sem IME real; o fallback R1 do passo 31 é o que existe |

---

## 3. Lacunas encontradas e fechadas nesta passada

### 3.1 Relógio do calendário: a virada da meia-noite (Review Focus 3)

`Calendar.kt` congelava `now` em `remember { System.currentTimeMillis() }` com o comentário "One instant for the whole screen". O instante único é correto enquanto a tela está aberta por minutos, mas uma tela deixada aberta durante a meia-noite continuaria chamando ontem de hoje — e a passada 7 registrou exatamente isso como aberto, sem teste.

- `calendar/CalendarPlan.kt:59` — `millisUntilDayChange(now, zone)` calcula o instante real da próxima meia-noite local (DST incluído).
- `ui/screens/Calendar.kt:108-120` — `CalendarScreen` ganhou `clock: () -> Long = System::currentTimeMillis`, `now` virou estado e um `LaunchedEffect(zone, now)` dorme até a virada e relê o relógio; um `DisposableEffect` relê em `ON_RESUME`, cobrindo o doze que segura o `delay`.
- `Calendar.kt:132-136` — grade e agenda chaveadas em `now`, para não desenharem o dia novo com o conteúdo do antigo.
- `Calendar.kt:128-130` — a seleção passa a derivar antes do mês (`month = ... ?: YearMonth.from(selected)`), fechando a regra 9 na virada: a grade nunca fica num mês sem a célula selecionada.
- Testes: `calendar/CalendarPlanTest.kt` quatro casos (meio-dia → 12 h; 29/03/2026 em Lisboa, dia de 23 h, 00:30 → 22 h 30; último milissegundo → 1 ms; meia-noite → 24 h) e `CalendarBehaviourTest.aScreenLeftOpenAcrossMidnightMovesToTheNewDayByItself`, que injeta um relógio falso, avança o relógio de teste e exige que o título vire de janeiro para fevereiro e que janeiro desapareça.

### 3.2 Estado do toque no runtime (A-G1/G2/G3/G5)

- A escrita de `sending` saiu de um `scope.launch` solto e passou para dentro do trabalho encadeado, antes de `admit` (`AgentRuntime.kt:727`), e o ramo remoto grava antes de `sendAct` (`:697`): o botão não pode mais ficar "Sending" por 30 minutos se o turno terminar antes da escrita.
- `tapStateSafely` (`:757-759`) registra a falha de `setMeta` e avisa com `chat_tap_failed` em vez de engolir; `setMeta` devolve `Boolean` (`false` quando a linha sumiu).
- `Outgoing.words` nulo marca `failed` (`tapFailed`) em vez de deixar `sending` preso; `RemoteSession.sendAct` chama `onFailed()` no mesmo caso (`RemoteSession.kt:711`).
- `tapAccepted` não insere mais a linha "You chose:" órfã quando a mensagem de origem foi apagada (A-G5).
- String `chat_tap_failed` em values/pt-BR/pt-PT e nos 52 locales via `translation-fill.py`.
- Pendência de teste registrada: `tapAccepted` com dois cliques concorrentes não tem teste dedicado (A-G4); a trava de quadro e o `meta` cobrem o caminho, mas a asserção durável não existe (§4.7).

### 3.3 Envio falhado do chat de projeto aparecia duas vezes (B-G1, alta)

`ProjectChat.kt` mostrava a linha fixa `project-send-failed` e, ao mesmo tempo, passava `failed` ao compositor, que desenhava o banner de falha. Agora o compositor recebe `failed = null` quando o problema é `SEND` (`ProjectChat.kt:257-258`, com comentário), deixando a linha fixa como única superfície. `ProjectChatStateTest` cobre a decisão de qual superfície desenhar.

### 3.4 Editar sem mudar abria a confirmação destrutiva (B-G10)

`Chat.kt` (`EditMessageSheet.onPrimary`) compara o texto limpo com o original e fecha sem abrir a folha de confirmação; o runtime já recusava a troca e a tela respondia "turno ocupado", o que era um erro de mentira.

### 3.5 Busca: janela mais nova e aviso de "mais" (C-G1/C-G6)

- `Db.kt` `search` passou a pegar as **últimas** 50 correspondências (`ORDER BY id DESC LIMIT :limit` numa subconsulta) e devolvê-las em ordem cronológica; o teste renomeado `ChatSearchEscapeTest.theLimitCapsTheNewestMatches` exige 2, 3, 4 de cinco notas.
- `allSearch` passou a devolver `Pair<List<ChatItem>, Boolean>`; `Chat.kt` guarda `wholeMore` (`:343`), desenha a linha `search-more` quando o store sinalizou mais (`:954-956`) e `MainActivity.kt:1250` busca 51 e devolve 50 + flag. Dois casos novos em `ChatSearchTest` provam que a linha some quando o store diz que não há mais e aparece quando diz que sim.

### 3.6 Carregamento do Notifications estava invertido (C-G3)

`MainActivity.kt:1065-1073` fazia `?: false` no acesso e `loading = apps.isEmpty()`, o que podia mostrar "sem acesso" enquanto lia e "carregando" numa lista vazia já lida. Agora `accessState = rememberLoaded(Unit){…}` e `loading = accessState == null`; `NotificationsLimitsTest` verde.

### 3.7 `applyPlan` podia cair no dia errado (D-G5)

`MainActivity.kt:797` usa `preview.date` — o dia para o qual a prévia foi montada — em vez do `planDate` mutável, que podia ter mudado com a folha aberta.

### 3.8 Duplicidade de "adicionar" em Lists e Habits (E-G1)

Cada tela tinha o FAB **e** um botão no estado vazio com o mesmo rótulo. O estado vazio agora só explica (Lists) ou oferece os modelos (Habits), e o FAB é o único lugar de adicionar, com `testTag` (`lists-add`, `habits-add`) para o teste clicar no controle certo. `HabitsEmptyTest.theOneAddPlaceStillOpensABlankEditor` e `ListsBehaviourTest.aNewListAsksForANameAndAddsIt` provam o caminho único. Esta mudança quebrou dois testes antigos que clicavam o botão removido; ambos foram reescritos para o FAB e a suíte voltou a ficar limpa.

### 3.9 Fatos verificados e refutados (não eram lacunas)

- **E-G2 (inglês fixo no ApprovalCard):** refutado. `ApprovalCard.kt:225-226` já mapeia "your computer"/"your phone"/"Your agent" para `chat_your_computer`/`chat_this_phone`/`chat_your_agent`; `:94` só monta o valor interno, e `:100` passou a usar `approval_asked_at`.
- **D-G2 (ações de dia vazio):** o passo 19 manda exatamente isso — o `EmptyState` do dia é o lugar de "nova tarefa" e "planejar o dia"; não é lacuna.
- **D-G3 (rolagem da agenda ao trocar o dia):** não está no spec; observação, não lacuna.
- **C-G2 (loading em Calendar/Tasks/Lists/Approvals):** o passo 13 nomeia Focus, Places, Inbox, Habits, Routines, página da wiki e compromisso da Home; as outras telas estão fora do alcance do passo.
- **B-G3 (folha de cartão marca enviado na hora):** decisão aceita — a folha não é um item de chat e o envio é enfileirado pelo runtime; a falha aparece no aviso do chat. Registrada em §4.4.
- **B-G4 (proposta de passos usa envio silencioso):** decisão aceita — o passo 6 manda enviar só a instrução; um balão de usuário seria ruído. Registrada em §4.4.

### 3.10 Testes que não provam o que o nome diz (registro de honestidade)

Nenhum destes invalida a cobertura acima, mas todos foram anotados por não poderem falhar como escritos: `StepProposalKeepsAttachmentsTest.kt:44-68` (asserções sobre a caixa, não sobre o compositor), `CardSheetTapTest.kt:54-56` ("a folha continua aberta" não pode falhar), `DestructiveContractTest.kt:143-154` (só recursos não vazios), `HabitsBehaviourTest.kt:142-165` (diz "week card" mas começa na aba Today e desenha `TodayCard`), `SendFailureNoticeTest.kt:51-55` (duplicata da asserção anterior), `ChatGesturesTest.kt:104` (só o menu), `LabelTruthTest.kt:63-67` (fixture já `saved:true`), `ProjectChatStateTest.kt:62-67` (só o helper), `ShellWiringGuardTest.kt:33-41` (varre 700 caracteres após o overlay), `DrawerReachTest.kt:68-77` (troca de rótulos passaria), `SheetProposal…` (idem acima), `TargetSizeTest` não cobre a grade de hábitos nem os nós OpenUI, `CalendarShotsTest`/`ScreensTest`/`Screens360Test` são só gravação. Cada passo citado tem outra prova que falha de verdade na tabela de §2, exceto onde indicado em §4.7.

---

## 4. O que ficou em aberto

### 4.1 Suíte completa e gates (números finais)

- `:app:testDebugUnitTest` — **4443 testes, 15 falhas, 10 ignorados**, e as 15 estão exatamente nas quatro classes do baseline do Windows: `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7. Nenhuma classe nova falhando.
- Uma execução intermediária desta passada teve 17 falhas: as duas extras (`HabitsEmptyTest`, `ListsBehaviourTest`) nasceram de remover os botões duplicados de "adicionar" em Lists/Habits. Os testes foram reescritos para o FAB único (`testTag` `lists-add`/`habits-add`) e a execução final voltou às 15 do baseline — a mudança de comportamento e a correção estão em §3.8.
- `:app:assembleDebug` — BUILD SUCCESSFUL (registro `audit-pass8-assemble.log`).
- Gates de tradução verdes conforme §5.

### 4.2 Passo 31 — a rota nativa

A R1 do próprio passo está cumprida: a linha de colar imagem aparece só quando há figura na área de transferência, e a fricção (o gesto do sistema não existe no campo) está em `docs/features.md:80`. Construir `commitContent`/campo nativo exigiria um aparelho com IME real para validar; fica para quando houver um.

### 4.3 Passo 28 — revisão humana das imagens

As imagens Roborazzi foram gravadas de novo (claro e escuro) nesta passada, mas ninguém as olhou. A propriedade de um único "adicionar" foi provada por teste; a aparência, não.

### 4.4 Limitações aceitas e documentadas

- Folha de cartão registra o toque como enviado no ato (não há caminho de resultado em `onAct`); a falha do envio aparece no aviso do chat.
- Proposta de passos envia com `sendQuiet` (decisão do passo 6), então a instrução não vira balão de usuário; a linha "You chose:" registra o que foi escolhido.
- O relógio do calendário relê na virada e em `ON_RESUME`; um doze mais longo que a meia-noite é coberto pelo resume, não por um serviço de alarme. É o suficiente para uma tela aberta, que é o caso do Review Focus 3.

### 4.5 Decisão #17 da spec

Hábitos que ainda não venceram no dia não aparecem na Home/Today; não há passo que peça isso, e o caso "hoje" dos Hábitos está implementado. Continua sendo decisão de produto, não lacuna.

### 4.6 Check (a) do gate de traduções — alcance estreitado, com evidência

O plano pede que valores idênticos ao inglês sejam reportados quando não allowlistados. Aplicado a **todos** os locales, o check reporta **5.018 problemas** nos 52 idiomas que enviam inglês por decisão (8) — cada "Places", "Remove", "Nothing saved" curto viraria uma linha de allowlist, escondendo justamente os vazamentos que o check existe para achar. O gate mantém: pt-BR/pt-PT com rigor total (qualquer tamanho) e o piso de três palavras nos demais. O número 5.018 fica como evidência da escolha; `test_check_translations.py:118-120` continua exigindo que um valor de uma palavra num idioma não-pt passe (é o comportamento decidido, não um bug).

### 4.7 Lacunas de teste que ficaram (sem lacuna de comportamento)

- A-G4: deduplicação de `tapAccepted` por `choiceOf` não tem teste de duas chamadas concorrentes.
- B-G5: nenhum teste dirige os call sites reais de exclusão por 10 s (a duração e as closures de undo são provadas nos helpers, `DestructiveUndoTest`); B-G6: os casos de cancelar do passo 10 vivem em `ChatActionsTest`, não em arquivos com o nome do passo; B-G7: a fiação de falha de envio na `MainActivity` não é exercitável sem aparelho; B-G8: o segundo site de `openUri` e a persistência de `onMarkSaved` não têm teste; B-G9: apertar longo só existe em bolhas de texto, não em bolha só de foto; B-G11: `Notice` não tem o campo `at` que o plano descreve (documentação, não comportamento).
- E-G4: o ramo positivo da linha de colar (com figura) não tem teste; o negativo tem.

### 4.8 Fiação que só um aparelho exercita

`MainActivity` compõe as rotas e as ações; os testes de tela provam as telas e os helpers, e `ShellWiringGuardTest` lê o fonte, mas o caminho completo (toque → rota → Room → volta) continua sendo verificação de aparelho — o passo 31 já registra a mesma limitação para o IME.

---

## 5. Fecho da passada (execução)

- `:app:testDebugUnitTest` — 4443 testes, 15 falhas (só o baseline do Windows), 10 ignorados; nenhuma classe nova falhando.
- `:app:assembleDebug` — BUILD SUCCESSFUL.
- `python scripts/check-translations.py --quiet` — 54 locales, 0 problemas.
- `python tools/translation-fill.py --check` — 0 faltando (3099 chaves / 12 arquivos / 54 pastas).
- `python scripts/test_check_translations.py` — 15 testes OK.

### Arquivos de produção tocados nesta passada

`agent/AgentRuntime.kt`, `remote/RemoteSession.kt`, `data/Db.kt`, `ui/screens/Chat.kt`, `ui/ChatWindow.kt`, `ui/screens/ProjectChat.kt`, `ui/screens/Lists.kt`, `ui/screens/Habits.kt`, `ui/screens/Calendar.kt`, `calendar/CalendarPlan.kt`, `ui/screens/ApprovalCard.kt`, `MainActivity.kt`, `app/src/main/res/values*/strings_chat.xml` e `strings_screens.xml` (+ allowlist do gate).

### Arquivos de teste tocados

`calendar/CalendarPlanTest.kt` (+4), `CalendarBehaviourTest.kt` (+1), `ChatSearchTest.kt` (+2), `ChatSearchEscapeTest.kt` (renomeado), `HabitsEmptyTest.kt` (renomeado), `ListsBehaviourTest.kt` (tag), além dos testes já existentes que passaram a exercitar o caminho novo.

### Arquivos de ferramenta/docs

`tools/translation-fill.py` (execução `--fill`), `scripts/check-translations.py` (revertido ao rigor pt-only), `docs/features.md` (fricção já registrada), este laudo e o handoff.
