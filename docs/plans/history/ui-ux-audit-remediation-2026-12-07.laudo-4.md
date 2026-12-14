# Laudo — auditoria fria (passada 4) do plano de remediação UI/UX

- **Spec:** `docs/plans/ui-ux-audit-remediation-2026-12-07.md` (33 passos, ondas 1–5 + parte D).
- **Data:** 2026-12-07, sessão nova (skill `analyze-implementation`), sem o transcript da implementação.
- **BASE:** não existe; a árvore está suja por desenho (634 entradas em `git status --porcelain`), `HEAD = 39ad9ea`. A auditoria cobriu o estado inteiro da árvore, não um diff.

## 1. Veredito

**Com lacunas** — nenhuma lacuna funcional nova sobreviveu à passada. Contagem: 0 lacunas críticas, 0 altas, **1 média declarada** (passo 31) e **1 verificação humana** (revisão visual das imagens re-gravadas).

O plano foi implementado de fato: dos 33 passos, **31 estão satisfeitos** e provados por teste que pode falhar; o passo 23 foi retirado com justificativa técnica (o `NavHost` não é composto com a pilha vazia, então estado interno não pode sobreviver); o 29 foi concluído nesta sessão (as frases de helper agora nascem localizadas, com `Resources` na assinatura); o 31 está fechado pelo seu próprio R1 (fallback do gesto de colar, atrito registrado em `docs/features.md:80`).

Os dois arquivos de tradução que eu havia corrompido foram **provados fiéis**: a pasta pt-BR e a pt-PT reproduzem, chave por chave e valor por valor, o artefato compilado, nenhuma chave de `HEAD` se perdeu, todos os 686 recursos de `strings_screens` têm valor em português, os plurais mantêm os mesmos especificadores e os arquivos são UTF-8 sem `U+FFFD`. Só a ordem difere — o que o aapt não lê.

## 2. Cobertura requisito → código

| # | Passo | Veredito | Evidência |
|---|---|---|---|
| 1 | Helpers puros de estado do toque | satisfeito | `agent/ChatAct.kt` (`key`, `state`, `effective`, `mark`, `choiceText`, `STALE_SENDING_MS`); `ChatActTest` |
| 2 | Botão do card com caminho e trava | satisfeito | `ui/openui/OpenUiView.kt:84-86` (`OpenUiTarget`/`LocalOpenUiTarget`), `:424-475` (`latchable`, rótulo mantido, estado desenhado, 52 dp); `assets/openui-prompt.txt:128`; `OpenUiButtonsAndPromptTest` |
| 3 | Listas e follow-ups com a mesma trava | satisfeito | `OpenUiView.kt:531-559`, `:561-609`; `OpenUiListGuardTest` |
| 4 | Toque gravado e linha "You chose" | satisfeito | `AgentRuntime.kt:681`, `:717-725`, `:772-800`; `data/Db.kt:419-426`; `ui/screens/Chat.kt:579-581`; `ChoiceLineTest` |
| 5 | Uma resposta aceita por pergunta | satisfeito | `AgentRuntime.kt:1157-1180` (`pending.remove` antes de escrever); `QuestionDoubleTapTest`; remoto em `RemoteSession.claimAnswer` + `RemoteAnswerTest` |
| 6 | Proposta de passos não limpa o compositor | satisfeito | `ui/cards/StepProposalCard.kt`; `Chat.kt:606-616`; `MainActivity.kt:1254` (`sendQuiet` só com palavras); `StepProposalKeepsAttachmentsTest` |
| 7 | Folha do card relata o próprio toque | satisfeito | `ui/CardViews.kt:146-163`; `MainActivity.kt:2226-2231` (não fecha, não navega); `CardSheetTapTest` |
| 8 | Fila de desfazer (3 × 10 s) | satisfeito | `ui/Sheets.kt:227-345`; `ui/AppUi.kt:108`, `:255`; `AppNoticeTest` |
| 9 | Um contrato de exclusão | satisfeito | `MainActivity.kt:1366-1371` (tarefa), `:1456-1468` (lista), `:1508-1519` (item), `:1542/:1559-1564` (check-in), `:1580` (arquivar), `:1696-1702` (memória); `Memory.kt:465-466` (só o caso `linked`); `DestructiveContractTest` |
| 10 | Editar/regenerar pedem confirmação | satisfeito | `Chat.kt:333`, `:664`, `:751`, `:754-762`; `EditMessageTest`, `ResendTest` |
| 11 | Stop na linha de trabalho | satisfeito | `Chat.kt:2022-2029` (48 dp, `working-stop`); envio mantém Send com texto; `ChatAccessibilityTest` |
| 12 | Gaveta rola | satisfeito | `ui/AppUi.kt:263` (`verticalScroll`); `DrawerScrollTest`, `DrawerReachTest` |
| 13 | Carregando ≠ vazio | satisfeito | `Memory.kt` (título neutro, `failed`/`onRetry`), `Places.kt` (`environment.loading || placesLoading`), `Inbox.kt` (contagem só fora do loading), Home com retry; `LoadingFirstFrameTest` |
| 14 | Home aponta para onde os cartões dizem | satisfeito | `ui/screens/Home.kt:243-259`, `:505-525`; `MainActivity` (`onReloadCommitment`); `HomeDestinationsTest` |
| 15 | Envio falho não é silencioso | satisfeito | `ui/Composer.kt:266` (`chat_send_failed_named`); `ui/screens/ProjectChat.kt` (linha fixa com `pinned.detail`); `SendFailureNoticeTest` |
| 16 | Rótulos sem afirmar o que não houve | satisfeito | `Chat.kt` (conectar neutro, arquivo salvo em `meta`); `OpenUiView.kt:493` (`open_link_failed`); `LabelTruthTest` |
| 17 | Motor do calendário = tarefas + hábitos | satisfeito | `calendar/CalendarPlan.kt:17-22`, `:35-46`, `:103-139`, `:64-85` (agenda, `days.coerceIn(1,14)`); `CalendarPlanTest` |
| 18 | Data longa localizada | satisfeito | `system/DateText.kt:52-54`, `:91` (`"EEEE, d MMMM"`, `fallbackPattern`); `DateTextTest` |
| 19 | Grade seleciona, agenda responde | satisfeito | `ui/screens/Calendar.kt:228`, `:245-258`, `:331-381`, `:384-441`; `CalendarAgendaTest` |
| 20 | Seleção, swipe, salto e texto | satisfeito | `Calendar.kt:137-160`, `:196-208`, `:277-300`; `CalendarSwipeTest`, `CalendarWeekTest` |
| 21 | Calendário ligado a hábitos e destinos reais | satisfeito | `MainActivity.kt:1390-1407`, `:783-794`, `:1411-1417`; `CalendarBehaviourTest` |
| 22 | Toda rota tem linha na gaveta | satisfeito | `AppUi.kt:127-147`, `:286-290`; `Components.kt:278` (`topLevel`); `AppRoutesTest` |
| 23 | Pilha vazia não reconstrói o app | retirado, com prova | `MainActivity.kt:971-979` (desenha `EmptyStackScreen`, não o `NavHost`); `ShellTest` prova a recuperação em chat com uma entrada |
| 24 | Listas separam estados | satisfeito | `Inbox.kt:114-143` (marcador + `inbox_state_is`, sem "All"); `Tasks.kt` (feitos só em "Done"); `InboxStateTest`, `TasksBehaviourTest` |
| 25 | Histórico que chega | satisfeito | `Chat.kt:299`, `:519`, `:550-560`, `:901-908`; `ChatWindow.grownToNewest`; `ChatHistoryTest`, `ChatSearchTest` |
| 26 | Formulários sobrevivem à rotação | satisfeito | `rememberSaveable` em Routines/Habits/Places/Memory (`editing`), Approvals e Calendar; `FormRotationTest` |
| 27 | Validação que se explica | satisfeito | `Habits.kt:511`, `:561-564`; `Focus.kt:136-156`; `HabitWeeklyValidationTest` |
| 28 | Um gesto, um lugar, um estado vazio | satisfeito | `Habits.kt` (cartão do dia e da semana: toque conclui/conta, toque longo abre), `Components.kt` (rótulos de gesto), `ChoiceChips` em Memória, `EmptyState`; `ScreensTest`/`Screens360Test` |
| 29 | Tipo legível, alvo alcançável, semântica | satisfeito | `Theme.kt:67` (`Eyebrow` 12 sp), `MinTarget` 48 dp, semântica de hábito/célula; as frases de helper agora nascem localizadas — `Helpers.kt` (`spanLabel(res, ms)`, `lostLine`), `HelperLive.kt` (`lostBecause`/`reapPlan`/`reconciled`/`dismissed` recebem `Resources`), 6 chaves novas em `strings_more.xml` (pt-BR, pt-PT e 52 locales via `translation-fill.py`); `StaleHelpersTest` roda em Robolectric e vê a frase montada por `Resources` |
| 30 | Tradução: duas causas, duas correções | satisfeito | 54 pastas, `check-translations.py --quiet` = 0; `translation-fill.py --check` = 0; só `values/wear.xml:4` segue `translatable="false"` |
| 31 | Campo responde ao colar do sistema | **fechado pelo R1** | fallback (linha condicional de colar) no ar; atrito e causa em `docs/features.md:80`; sem `ImageCommitTest` por desenho |
| 32 | Clipe faz o provável; toque longo o resto | satisfeito | `Chat.kt:2073-2078` (Foto primeiro), `:2163-2177` (toque longo = câmera); `ChatHeaderAndComposerTest` |
| 33 | Três atalhos sem pixel | satisfeito | `Chat.kt:1004-1011` (Nova conversa direta + Projeto…), `:674-735` (Copiar primeiro, "Selecionar texto"), regenerar desabilitado com motivo; `ChatGesturesTest` |

## 3. Lacunas

1. **Passo 31 — médio, fechado pelo R1 do próprio plano.** Sem `commitContent`, o gesto de colar imagem no campo não funciona; o fallback (linha "Colar imagem" quando o clipe vê imagem) está no ar e o atrito está escrito. A aceitação é device-only (`ImageCommitDeviceTest`), então não se fecha nesta máquina.
2. **Verificação humana — imagens.** `ScreensTest`/`Screens360Test`/`CalendarShotsTest` foram re-gravados (claro e escuro); as quatro imagens do calendário agora diferem entre mês e semana (hashes distintos), mas a revisão visual é do dono.
3. **Passo 23 — retirado, não lacuna.** O teste "o contador da tela sobrevive" afirma algo falso: a pilha vazia descarta o `NavHost`. `ShellTest` passou a provar o que vale (recuperação em chat, uma entrada de chat, gaveta alcançável).

**Resolvido nesta sessão: passo 29 e os dois arquivos de tradução.** O passo 29 deixou de ser divergência: as frases de helper nascem localizadas. Os dois `strings_screens.xml` recuperados foram provados fiéis ao artefato compilado — 3.086 ids da pasta, 0 ausentes, 0 valores divergentes; 686 recursos de `strings_screens`, 0 sem valor em português; 459 chaves de `HEAD`, 0 perdidas (62 valores alterados pelo próprio lote, amostrados e corretos); 0 divergência de especificador em plural; UTF-8 válido, 0 `U+FFFD`, 0 marcador de mojibake, 0 nome duplicado. Só a ordem difere do arquivo não commitado, e ordem não é lida por aapt nem pelo portão.

## 4. O que foi corrigido nesta sessão

As correções desta sessão, todas com o arquivo e o efeito:

- **Wiki:** lia a página duas vezes e desenhava "Not found" sobre o spinner; agora uma leitura (`rememberLoad`), título neutro enquanto carrega, `ErrorState` com retry na falha, e o editor de página sobrevive à rotação (`Memory.kt`, `MainActivity.kt`).
- **Places:** o vazio aparecia antes da primeira emissão do Room; a rota passa `placesLoading = !flowArrived(placesFlow)` e a tela espera as duas leituras (`Places.kt`, `MainActivity.kt`).
- **Inbox:** a contagem "0 itens" aparecia durante o carregamento e o vazio era um `Text` solto; contagem só fora do loading, `EmptyState`, e o marcador de estado ganhou descrição falada (`Inbox.kt`, `Components.kt`).
- **Project chat:** `proj_send_failed` era chamado sem argumento e imprimia `%1$s` literal; a linha fixa e o erro agora usam `pinned.detail` (`ProjectChat.kt`).
- **Falha de envio:** a notificação nomeia a conversa (`chat_send_failed_named`), em vez do corpo genérico (`Composer.kt`, `MainActivity.kt`).
- **Home:** a leitura do compromisso capturava o próprio cancelamento e virava "não consegui ler"; `CancellationException` é relançada.
- **Histórico:** "Earlier" ancorava na primeira linha desenhada (que podia ser um separador de histórico); ancora na primeira linha real. O aviso de busca parcial só aparece quando há mensagens antigas escondidas (`Chat.kt`).
- **Gaveta/compositor:** a asset `openui-prompt.txt:76` prometia que um botão sem ação envia o rótulo; o app o desenha inerte. A frase agora ensina o que o app faz.
- **Memória:** os filtros viraram as pílulas compartilhadas de escolha única (`ChoiceChips`).
- **Calendário:** a agenda limita 14 dias no motor (regra 10); a captura da semana desenhava o mês (clique com relógio congelado — duas imagens idênticas) e não havia teste da semana; `CalendarWeekTest` prova 7 células, setas de semana, swipe bloqueado e diálogo de salto, e as quatro imagens diferem. O teste tautológico `aRoutineIsNeverListed` virou o limite de 14 dias da agenda; `CalendarAgendaTest` prova que tarefa e hábito abrem suas telas e que hábito feito diz feito; o fallback de data é assertado por `fallbackPattern`.
- **Folhas:** `Approvals` e `Calendar` mantêm a folha aberta na rotação (`rememberSaveable`), como o passo 26 pediu.
- **Remoto:** `RemoteSession.answer` não tinha guarda nem teste — um segundo toque reescrevia `meta.answer` e reenviava o RPC. `claimAnswer` sob `Mutex` recusa linha já respondida; `RemoteAnswerTest` prova o primeiro toque e a recusa do segundo; a falha continua limpando a resposta para permitir retry.
- **Estado do compositor:** `selectFor` no chat segue em `remember` (estado de seleção é de sessão de tela, não de formulário); registrado, não corrigido.
- **Espanhol:** `calendar_empty_day_line` ainda dizia "rutinas"; agora nomeia tarefas e hábitos.
- **Honestidade de teste:** `HomeDestinationsTest` não tem mais `assertNull(null)`; `SendFailureNoticeTest` verifica o nome da conversa; `InboxStateTest` verifica a descrição do estado; `LoadingFirstFrameTest` verifica a ausência de "Not found"; `ShellTest` conta entradas de chat.
- **Passo 29 — frases de helper localizadas:** `spanLabel` passou a receber `Resources`; `HelperLive.lostBecause`, `reapPlan`, `reconciled` e `dismissed` também, de modo que a frase é montada no idioma do telefone no momento em que é escrita em `endReason` (antes ia em inglês fixo para dentro da linha). Renderização usa `lostLine(h)` com `LocalContext`. Seis chaves novas (`helpers_lost_queued`, `helpers_lost_not_listed`, `helpers_lost_no_word_from`, `helpers_lost_nothing`, `helpers_lost_owner_gone`, `helpers_dismissed_here`) em inglês, pt-BR e pt-PT, mais as 52 pastas por `translation-fill.py`; `StaleHelpersTest` agora roda em Robolectric para ter `Resources`.
- **Tradução — prova de fidelidade:** as duas pastas recuperadas reproduzem o artefato compilado (0 chaves ausentes, 0 valores divergentes), não perdem nenhuma chave de `HEAD`, cobrem todos os recursos de `strings_screens` em português, mantêm os especificadores de plural, decodificam em UTF-8 sem `U+FFFD`/mojibake e não têm nomes duplicados.

## 5. O que ficou em aberto

- Campo nativo com `commitContent` (passo 31): precisa de aparelho com IME que ofereça colar imagem; o fallback é o que o plano manda entregar nesse caso.
- Revisão visual das imagens re-gravadas (item 2 da seção 3).

## 6. Validação

Executada sobre o estado final, com o único invocador que existe nesta cópia (não há `gradlew.bat` nem `sh`):

- `java -cp gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --console=plain` → **4397 testes, 15 falhas, 10 ignorados**. As 15 falhas são exatamente a linha de base do Windows: `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1, `ScreenSessionTest` 7. **Nenhuma classe nova falhou**; `NeedSwipeTest` passa (a linha de base documentada de 18 incluía 3 dele). Reexecutado depois das mudanças do passo 29 (tradução das frases de helper), com o mesmo resultado.
- `java -cp gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:assembleDebug --console=plain` → **BUILD SUCCESSFUL**; `app/build/outputs/apk/debug/app-debug.apk`.
- `python scripts/check-translations.py --quiet` → `54 locale folder(s) checked, 0 problem(s)`, saída 0.
- `python tools/translation-fill.py --check` → 3.092 chaves de origem em 12 arquivos, 54 pastas, `0 key(s) missing`, saída 0.

Com isso a regra de encerramento da skill está cumprida: a última passada completa não encontrou lacuna corrigível por mim; o que resta é o passo 31, que o próprio plano fecha pelo R1 (campo nativo device-only), e a revisão visual das imagens, que é do dono.
