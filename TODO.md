# TODO — Backlog do Agent (`com.past9.phoneaos`)

> Backlog único de produto e engenharia do Agent. Cada tarefa traz **o que já existe no código** (com evidência), **o que falta**, **o design fechado**, **onde mexer**, **critérios de aceite** e **testes**. Atualizado em 2026-11-23, na revisão que transformou o documento numa árvore de dependências e marcou o item 1 como concluído.
>
> Legenda: ✅ feito · 🟡 parcial · ❌ não começou · `P0` prioridade máxima · esforço em dias de trabalho, não em linhas de código.

## Como este backlog está organizado

- **Aninhamento = bloqueio.** Uma tarefa fica **sob** a tarefa que precisa estar pronta para ela começar. Dependências secundárias aparecem na linha `Depende também` do cabeçalho da tarefa.
- **Uma entrega por tela.** Quando duas tarefas eram o mesmo trabalho na mesma tela e dividiam a mesma infraestrutura, elas viraram um nó só: **9.2 + 9.7** (gesto, desfazer e detalhe na tela de Tarefas).
- **Prioridade é do nó, não da trilha.** Promover uma dependência não promove os irmãos: 9.6 e 9.5 subiram para P1 porque bloqueiam itens P1; o resto continua como estava.
- **Feito sai daqui.** Item concluído vai para "Concluído" e para `docs/<feature>.md`; este arquivo guarda só o que falta.
- **A ordem de execução é a árvore em profundidade.** A seção "Ordem de execução" é a única fonte da sequência: cada tarefa aparece uma vez, numerada, com o motivo daquela posição. O "Mapa do backlog" mostra o mesmo em forma de árvore.

## Concluído

### 1 — Lembretes insistentes inteligentes ✅

Implementado na branch `feat/smart-insistent-reminders`, no working tree (ainda não commitado). O comportamento final está em `docs/reminders.md`; o spec, em `docs/plans/smart-insistent-reminders-2026-11-23.md`; o handoff da última passada, em `docs/plans/reminder-ring-tone-and-stop-on-open-2026-11-23.handoff.md`.

- **Entregue:** três intensidades com canal próprio (`reminders_<intensidade>_<som>`, com sufixo `_dnd` quando há acesso ao Não perturbe), repetição com limite de tentativas, tela cheia, **"Vi" ≠ "Concluí"**, "Vou fazer agora" com checagem em 25 min, adiar 1 h e parar.
- **Estado fora da tarefa:** `reminder_state` (`phase`, `tries`, `nextAt`, `ack`, `lastFiredAt`) em `data/Db.kt`; a tarefa ganhou `urgent`, `reminder`, `reminder_sound`, `reminder_repeat_min` e `reminder_max_tries`.
- **Não perturbe:** `triggers/ReminderDnd.kt` (regra pura) + `triggers/ReminderRingService.kt` (toque de ~3,5 s, filtro anterior guardado e reconciliado no `syncAll`).
- **Ferramentas:** `reminder_set` (`tools/ReminderTools.kt`), parâmetros de lembrete em `task_add`/`task_update`; `TaskSheet` e `AddTaskSheet` escolhem a intensidade.
- **Testes:** seis suítes `Reminder*` verdes (52 testes) e `scripts/check-translations.py` com 54 locales e 0 problemas.
- **Pendências conhecidas:** as linhas 8–14 do roteiro manual em `docs/reminders.md` não foram executadas (sem aparelho); a suíte JVM completa segue vermelha apenas nas quatro suítes de ambiente (`HandoffTest`, `MachinesTest`, `ScreenSessionTest`, `TranslationsCheckTest`).
- **Desbloqueou:** 2, 3, 6, 7 e 8, que reaproveitam alarmes, canais, ações e o teste de DND.

## Mapa do backlog

```text
[1] 9.1 O chat não é um destino — P0  (raiz)
    ├─ [2] 9.6 Feedback e consistência: shell com desfazer — P1
    │  └─ [3] 9.2 + 9.7 Tarefas: gesto com desfazer e detalhe alcançável — P1
    │     └─ [8] 4 Quebra automática de tarefas grandes — P1
    │        ├─ [9] 6 Modo Foco com acompanhamento da IA — P1
    │        └─ [10] 5 Planejamento diário automático — P2
    ├─ [5] 9.4 Nova conversa / limpar conversa no chat — P2
    ├─ [6] 9.5 "Hoje": a Home de quatro blocos — P1
    │  ├─ [7] 2 Consciência do tempo — P1
    │  └─ [12] 8 Caixa de entrada inteligente — P2
    ├─ [11] 3 Gerenciador completo de hábitos — P2
    └─ [13] 7 Lembretes contextuais por localização — P3

[4] 9.3 Nada de trabalho bloqueante na composição — P1  (raiz própria; regra para todas as telas)
```

> Leitura: um nó só começa quando o pai está pronto. `6` e `5` são filhos de `4`; `2` e `8` são filhos de `9.5`; `3` e `7` pendem de `9.1` apenas. Os números entre colchetes são os passos da ordem de execução.

## Ordem de execução

A ordem segue a árvore em profundidade: um nó só começa quando o pai está pronto. Irmãos podem trocar de lugar entre si; os passos abaixo são o caminho crítico, e a última coluna diz por que o item está nessa posição.

| Passo | Entrega | Estado hoje | Prioridade | Esforço | Depende de | Por que aqui |
|---|---|---|---|---|---|---|
| 1 | **9.1** Chat como destino + sidebar | ❌ (chat é um FAB; drawer escrito e sem call site) | **P0** | Médio | — | Tudo o mais é pendurado aqui; fazer depois significa refazer telas |
| 2 | **9.6** Shell: desfazer global, aviso com ação, estado selecionado | ❌ (sem `SnackbarHost`) | P1 | Pequeno | 9.1 | O desfazer dos passos 3, 5 e 6 mora nele |
| 3 | **9.2 + 9.7** Tarefas: arrastar conclui com desfazer; a tela abre a tarefa | ❌ | P1 | Médio | 9.6 | Fecha o bug relatado e deixa o `TaskSheet` alcançável |
| 4 | **9.3** Nada de trabalho bloqueante na composição | ❌ | P1 | Médio | — | As telas dos passos seguintes herdam a regra e já nascem rápidas |
| 5 | **9.4** Nova conversa / limpar conversa no chat | ❌ | P2 | Pequeno | 9.1 (+ 9.6) | Só depende do shell; o desfazer de 10 s usa o snackbar |
| 6 | **9.5** "Hoje": a Home de quatro blocos | ❌ | P1 | Médio | 9.1 | Antes de 2 e 8, que preenchem blocos dela |
| 7 | **2** Consciência do tempo (time blindness) | 🟡 (só aviso de reunião) | P1 | Médio | 9.5 (+ 1 ✅) | Preenche o bloco "Próximo compromisso" de "Hoje"; reusa os alarmes do item 1 |
| 8 | **4** Quebra automática de tarefas grandes | 🟡 (metas + tarefas, sem UX) | P1 | Pequeno/médio | 9.2 + 9.7 | É aqui que `priority` e `estimateMin` entram em `TaskRow` |
| 9 | **6** Modo Foco com acompanhamento da IA | ❌ | P1 | Médio | 4 (+ 2) | Reusa alarmes, TTS e notificações do item 1 e os marcos do item 2 |
| 10 | **5** Planejamento diário automático | 🟡 parcial | P2 | Alto | 4 (+ 2, 9.5) | Precisa de `estimateMin` do item 4 e dos compromissos do item 2 |
| 11 | **3** Gerenciador completo de hábitos | ❌ (rotinas genéricas) | P2 | Médio | 9.1 (+ 1 ✅) | Reusa as intensidades do item 1 e a entrada da sidebar |
| 12 | **8** Caixa de entrada inteligente | 🟡 (captura, sem triagem) | P2 | Médio | 9.5 (+ 1 ✅) | Fase 1 notificações, fase 2 e-mail; depois de "Hoje" existir |
| 13 | **7** Lembretes contextuais por localização | 🟡 (localização pontual, sem geofence) | P3 | Médio | 9.1 (+ 1 ✅) | Isolado; pode andar em paralelo a 11 e 12 sem tocar no resto |

Nada aqui está em aberto: prioridade, ordem, defaults e decisões de produto estão fechados neste documento, e o que ficou de fora está declarado em "Fora de escopo". Mudar qualquer decisão exige editar "Decisões de produto" e a seção do item correspondente.

## Contexto — revisão de UX de 2026-11-23 (base de 9.x)

> Origem: revisão de UX/UI de 2026-11-23, feita sobre código e strings (sem captura de tela). Diagnóstico: a camada visual está acima da média — tokens próprios, um acento com semântica declarada (`ui/theme/Theme.kt:20`: *"Amber is reserved for exactly one meaning: 'this needs you'"*), `DesignTokensTest` —, e a arquitetura de interação não é a de um app de chat. Nota de heurísticas: **17/40**. A distância entre o visual e o uso é o problema, não a estética.

**Diagnóstico (baseline para re-medir)**

| Heurística | Nota | O que puxa para baixo |
|---|---|---|
| Visibilidade do estado | 2/4 | Limpar não dá retorno; nenhuma navegação tem estado selecionado |
| Mundo real / modelo mental | 2/4 | "Limpar", "concluir" e "apagar" são três coisas invisíveis e diferentes |
| Controle e liberdade | 1/4 | Swipe destrutivo sem desfazer; limpar conversa inalcançável de dentro do chat |
| Consistência e padrões | 2/4 | Chat é FAB; drawer morto; seta de voltar chamada de "menu" |
| Prevenção de erro | 1/4 | Limpar sem querer; limpar conversa irreversível sem confirmação |
| Reconhecer em vez de lembrar | 2/4 | Onde cada coisa mora tem que ser memorizado |
| Flexibilidade e eficiência | 2/4 | Deep links existem; para humano, zero atalho |
| Estética e minimalismo | 2/4 | Home com ~10 seções; Configurações com ~60 linhas num Column não-lazy |
| Recuperação de erro | 1/4 | Não existe `SnackbarHost` nem desfazer em lugar nenhum do `ui/` |
| Ajuda e documentação | 2/4 | Strings longas compensam o modelo confuso |

## 9.1 — O chat não é um destino — P0

> **Depende de:** nada (raiz) · **Desbloqueia:** 9.6, 9.4, 9.5, 3, 7

**Estado atual (evidência)**

- A barra inferior é `HomeBar` (`ui/screens/Home.kt:477-496`: `HorizontalFloatingToolbar` com FAB + `ToggleButton`s) e só aparece em cinco rotas: `barRoutes = setOf("home","tasks","memory","routines","connections")` (`MainActivity.kt:528`, render em `:1021-1023`).
- O chat não está entre elas. Só é alcançável pelo FAB da barra (`Home.kt:482` → `nav.navigate("chat")` em `MainActivity.kt:1023`) e por cartões da Home. De Tarefas, Memória, Rotinas ou Conexões **não existe nenhum controle para o chat**.
- `go()` (`MainActivity.kt:518`) sempre faz `popUpTo("home")`, então alternar de aba descarta o contexto da anterior.
- A sidebar já está escrita e **nunca foi ligada**: `AppDrawer` (`ui/AppUi.kt:23-48`) com `ModalDrawerSheet`, avatar, `Eyebrow` "Your agent" e itens chat/tarefas/memória/rotinas/navegador/conexões/config; o kdoc `:23` diz "chat is home; everything else is a secondary view one tap away". Zero call sites; `ModalNavigationDrawer`, `rememberDrawerState` e `DrawerValue` estão importados e sem uso (`MainActivity.kt:17-19`). O `Item` fixa `selected = false` (`AppUi.kt:55`), então nem existe estado de "onde estou".
- O voltar do chat é uma seta que faz `popBackStack` (`MainActivity.kt:629`) e se chama `onMenu`: a tela principal se comporta como sub-tela.

**Objetivo**

O chat é o lugar principal: um toque de qualquer tela de topo, sempre com o destino marcado, e o voltar do sistema nunca leva a lugar nenhum estranho.

**Design decidido**

- `startDestination = "chat"` no `NavHost` (`MainActivity.kt:546`); a Home/dashboard deixa de ser porta de entrada e vira "Hoje" (ver 9.5).
- Chat como destino permanente da navegação de topo; a barra/drawer aparece em **todas** as telas de topo, e `barRoutes` deixa de existir.
- Ligar `AppDrawer` com `selected = currentRoute` e fechar ao navegar; ícone de menu no topo (no chat, hambúrguer no lugar da seta).
- Um só idioma de navegação: barra/drawer para topo, seta para empilhamento (configurações → sub-páginas).
- Celular: **sem barra inferior**, por decisão do teste no aparelho (2026-11-24): a pílula flutuante cobria o campo de digitação do chat e o toque no destino "Chat" não respondia. A sidebar (hambúrguer no topo e arrastar da borda) leva a tudo — Chat, Início, Tarefas, Memória, Rotinas, Navegador, Conexões e Configurações, com as contagens de `NavCounts` — e fecha ao navegar. Sidebar fixa a partir de `widthClass() == EXPANDED`.

### 9.6 — Feedback e consistência — P1 (era P3)

> **Depende de:** 9.1 · **Desbloqueia:** 9.2 + 9.7, 9.4 · **Por que subiu:** o desfazer de 9.2/9.7 e de 9.4 mora no `SnackbarHost` deste shell

**Estado atual (evidência)**

Nenhum `SnackbarHost` no `ui/`; `AppDrawer` com `selected = false` (`AppUi.kt:55`); barra que aparece e some conforme a rota (`MainActivity.kt:1021`), fazendo o shell piscar; `items(kinds)` sem `key` (`Memory.kt:123`); `LaunchedEffect(machines.map { it.id })` cria lista nova a cada recomposição e reinicia o efeito (`Machines.kt:84`); `People.kt:48-49` faz matemática de data por linha duas vezes por composição.

**Design decidido**

- Um `AppScaffold` de shell com **um** `SnackbarHost`, usado por todas as telas de topo.
- Padrão "ação feita + desfazer" para tudo que é destrutivo.
- Estado selecionado em toda navegação de topo; `key` em toda lista; chaves de efeito estáveis.

#### 9.2 + 9.7 — Tarefas: um gesto, uma consequência, um detalhe alcançável — P1

> **Depende de:** 9.6 · **Desbloqueia:** 4 · **Por que juntas:** as duas mexem no mesmo gesto da mesma tela e dependem do mesmo desfazer; separá-las obrigava a passar duas vezes pela tela de Tarefas

**9.2 — Arrastar que limpa sem querer — P1**

**Estado atual (evidência)**

- `NeedSwipe` (`ui/screens/HomeNeeds.kt:191-206`): `onDismiss = { onCleared() }` (`:198`) **ignora a direção**; `enableDismissFromStartToEnd`/`EndToStart` não são passados, então qualquer arrasto horizontal limpa.
- O mesmo cartão responde a toque e toque longo (`Home.kt:194`, `combinedClickable`), então um arrasto diagonal durante a rolagem vertical dispara a limpeza.
- "Limpar" não apaga: `clear()` (`Home.kt:128`) → `store.dismiss()` → chave em SharedPreferences `"home_needs"` (`HomeNeeds.kt:141`, `:164`, `:174-176`). A linha do Room fica intacta e Tarefas lê o fluxo sem filtro (`data/Db.kt:187`; `ui/screens/Tasks.kt:58-59`) — a tarefa reaparece na outra tela.
- A própria string confessa o modelo: "Clear it from Home without ticking it off" (`HomeNeeds.kt:130`).
- No sentido oposto, **não existe apagar tarefa pela UI**: `TaskActions.onDelete` é declarado (`Tasks.kt:41`) e ligado (`MainActivity.kt:653`), mas nunca renderizado; a única remoção real é a ferramenta do agente (`tools/TaskTools.kt:133`).

**Objetivo**

Um gesto, uma consequência visível e desfazível; e apagar disponível para quem está olhando a tela.

**Design decidido**

- **Arrastar = concluir**, uma direção só (para a direita), com limiar de 40% da largura e fundo "Concluir". O arrasto para a esquerda fica desligado: nada de dois significados no mesmo gesto.
- A tarefa concluída sai da Home **e** da lista aberta de Tarefas no mesmo instante (`status = done`) — é um estado só, não duas noções de "limpo".
- **"Esconder" deixa de existir para tarefa.** Nos itens da Home que não são tarefa (cartão, alerta), o gesto continua sendo dispensar e o rótulo diz isso ("Dispensar"), porque a origem não é apagada.
- Bloqueio do agente (`b*`): o gesto é **"Entendi"**, não "limpar" — some da Home, volta se o bloqueio mudar, e a tarefa continua em Tarefas com o `blocker`.
- Desfazer real: `SnackbarHost` no shell com "Concluída · Desfazer", restaurando o `status` anterior. A infraestrutura serve todas as telas (9.6).
- `TaskSheet` ganha **Apagar** (confirmação) ligado ao `onDelete` que já está passando fio solto.
- `NeedHidden` (`home_needs`) passa a guardar só chaves sem tarefa por trás; as de tarefa são podadas na migração.

**9.7 — A tela de Tarefas não abre a tarefa — P1**

**Estado atual (evidência)**

- `ui/screens/Tasks.kt:75` chama `TodoLine(it, today, actions.onToggle)` **sem** `onOpen` e **sem** `onMore`. Em `Home.kt:407`, quando `onOpen == null`, a linha inteira vira `Modifier.clickable { onToggle(t) }` ⇒ **tocar no texto de uma tarefa a conclui na hora**, sem confirmação e sem desfazer (`MainActivity.kt:676` apenas alterna `done`↔`todo`).
- A Home documenta o comportamento certo no próprio código (`Home.kt:395-397`: *"a tap opens the task and a hold (or the more button) opens its sheet; the box alone ticks it"*). Mesmo toque, dois significados opostos entre as duas telas.
- `TaskSheet` (`Tasks.kt:148-189`) — único lugar com intensidade, estado da escalada, "Em 1 hora" e "Parar" — só abre por `TaskFocus` (`Tasks.kt:55`), alimentado pelos cartões da Home. Nenhum `onOpen`/`onMore` é passado em `Tasks.kt:75`, `:79`, `:90` ou `:124` ⇒ **da tela de Tarefas não existe caminho para ver notas, reagendar, adiar ou parar um lembrete**.
- `Tasks.kt:79` `done.take(30)`: concluídas além de 30 desaparecem sem "carregar mais" e sem aviso.
- `Tasks.kt:74`: ordenação fixa por `dueAt`; sem busca (grep de `SearchBar|query` em `ui/` = 0 resultados), sem filtro além de Mine/Agent (`:65`), sem agrupamento por dia — enquanto Memória tem busca e filtros (`Memory.kt:97-100`).
- `Tasks.kt:75`, `:79`, `:90` e `:124`: listas dentro de um único `AppCard` com `forEach`, não `items()` lazy ⇒ 200 tarefas compõem 200 linhas de uma vez (mesma família de 9.3/9.6).
- Atraso aparece em apenas uma das três renderizações: `Home.kt:400-405` marca em vermelho (`home_overdue_on`, `strings_screens.xml:52`) na lista aberta; `Tasks.kt:136` (`TaskLine`) e `:162` (`TaskSheet`) mostram a data sem nenhum sinal. A mesma tarefa parece atrasada numa tela e neutra na outra.
- `SheetField` (`ui/Sheets.kt:237-261`) — o campo de todo formulário (tarefa, rotina, pessoa, memória, máquina) — desenha `Text(label.uppercase())` como **irmão** do `BasicTextField`, sem `semantics`/`contentDescription`: leitor de tela anuncia caixa sem nome. Não tem `isError`/`supportingText`, então nenhum formulário consegue explicar por que o botão está desabilitado — é o caso de `Routines.kt:183-186`.
- `ChoiceChips` (`ui/Sheets.kt:267-279`) fixa `height(40.dp)`, abaixo do alvo mínimo de 48dp, nos chips de data, lembrete e intensidade de todas as telas.
- Texto em inglês fixo, sem string equivalente em nenhum `values-*` (grep): `MainActivity.kt:693`, `:697`, `:725`; `Home.kt:240`, `:242`, `:247`; `Chat.kt:652`, `:655`, `:657`; `LiveCallParts.kt:76`, `:82`; `AssistantSheet.kt:136`, `:138`.
- `rememberSaveable` não aparece em nenhum arquivo de `ui/` ⇒ rascunho de formulário, aba escolhida e paginação somem na morte do processo. Rotação e tema **não** recriam a Activity (`AndroidManifest.xml:142`), então o problema é morte de processo e mudança de escala de fonte, não girar o telefone.
- `AppNotice` (`ui/Sheets.kt:216-233`) não tem slot de ação e expira em 4 s, com ~20 chamadas de `AppNotice.say` ⇒ nenhuma ação destrutiva pode oferecer desfazer hoje, nem a que já tem o ponto de chamada (`TaskActions.onDelete`, `Tasks.kt:41`, ligado em `MainActivity.kt:678` e nunca renderizado).
- Nenhum sheet de criação foca o primeiro campo: `FocusRequester` só existe em `share/ShareActivity.kt:207`, `assist/AssistSheet.kt:224` e `ui/screens/Onboarding.kt:226`.

**Design decidido**

- **Toque na tarefa abre o `TaskSheet`; só a caixa marca.** Toque longo e o botão "mais" abrem o mesmo sheet. `onOpen` deixa de ser opcional em `TodoLine`/`TaskLine`, para o próximo call site não repetir o erro.
- **Concluir tem desfazer.** O toggle guarda o `status` anterior e o shell oferece "Concluída · Desfazer" (herda o `SnackbarHost` de 9.6); sem o desfazer disponível, a tarefa não muda. Não existe concluir sem retorno.
- **Uma renderização por tarefa.** `TodoLine` (lista aberta, Home e meta) mostra atraso, bloqueio, notas e lembrete a partir da mesma fonte de rótulo (`dueLabel` + estado de atraso), para a mesma tarefa nunca parecer diferente em duas telas.
- **`TaskSheet` ganha editar:** título, notas, data e hora (o mesmo seletor `dueChoice` do `AddTaskSheet`) e **Apagar** com confirmação. `onDelete` deixa de ser fio solto.
- **Concluídas paginadas:** "mostrar mais" por chave (`id < :before`, `LIMIT 30`) com contagem total visível; nada truncado em silêncio.
- **Busca e filtros em Tarefas:** campo de busca no topo (mesmo padrão de `Memory.kt`) e chips "Abertas / Hoje / Atrasadas / Concluídas", com o estado preservado ao voltar.
- **Listas lazy:** cada linha é um `item(key = "t${it.id}")`; o `Card` continua como agrupamento visual (`shape`/`container`), não como contêiner de 200 `Row`.
- **`SheetField` herda do `AppTextField`:** aceita `isError`, `supportingText` e `enabled`, e emite `Modifier.semantics { contentDescription = label }` no campo (ou passa a usar o `AppTextField` por dentro). `ChoiceChips` vai a `heightIn(min = 48.dp)`.
- **Formulário com erro explícito:** botão desabilitado sempre tem motivo visível no campo — `Routines.kt:183-186` mostra a linha de erro em vez de escondê-la no `enabled`.
- **i18n sem exceção:** os literais viram strings em `res/values/strings_*.xml` e recebem tradução nos ~55 locales. O padrão de ids em inglês + `localChoice` (`HomeNeeds.kt:264-275`) continua valendo para as camadas puras, não para texto visível.
- **Rascunho sobrevive:** `rememberSaveable` nos campos de título/notas/data dos sheets de criação; morte de processo não perde o que foi digitado.

**Onde mexer**

- `ui/screens/Tasks.kt` — `onOpen`/`onMore` obrigatórios, busca, filtros, atraso unificado, concluídas paginadas, editar e apagar no `TaskSheet`, `items()` lazy.
- `ui/screens/Home.kt` / `ui/screens/HomeNeeds.kt` — `TodoLine` sem bifurcação de gesto; atraso e lembrete na mesma linha.
- `ui/Sheets.kt` — `SheetField` (semântica, `isError`, `enabled`) e `ChoiceChips` (48dp); `AppNotice` ganha slot de ação opcional.
- `ui/screens/Routines.kt`, `ui/screens/Person.kt`, `ui/screens/Memory.kt`, `ui/screens/Machines.kt` — erro por campo e foco inicial.
- `MainActivity.kt` — `AppNotice` com ação, literais de contatos e de data.
- `ui/screens/Chat.kt`, `ui/screens/LiveCallParts.kt`, `ui/screens/AssistantSheet.kt`, `ui/screens/Home.kt` — literais para `strings_*.xml`.
- `res/values/strings_*.xml` + `values-*` — doze strings novas nos ~55 locales.

**Critérios de aceite**

- [ ] Tocar numa tarefa na tela de Tarefas abre o detalhe; só a caixa conclui.
- [ ] Concluir mostra "Desfazer" e o desfazer restaura o `status` anterior.
- [ ] Da tela de Tarefas é possível reagendar, adiar, parar o lembrete, ler as notas e apagar a tarefa.
- [ ] Atraso aparece igual na Home, na lista e no detalhe.
- [ ] Concluídas além de 30 são alcançáveis por "mostrar mais", com a contagem total visível.
- [ ] Buscar e filtrar em Tarefas não reordena a lista inteira a cada tecla.
- [ ] TalkBack anuncia o nome de cada campo de formulário.
- [ ] Os chips têm alvo de toque de pelo menos 48dp.
- [ ] Formulário inválido diz o motivo no campo; nenhum botão fica desabilitado sem explicação.
- [ ] Nenhum texto visível de UI em inglês fora dos `strings_*.xml` (verificado por grep).
- [ ] Rascunho de formulário sobrevive à morte do processo.

**Testes**

- Compose/Robolectric: toque na linha abre `TaskSheet`; toque na caixa conclui; desfazer restaura `status`.
- Puro: o rótulo de atraso usado pelas três renderizações devolve o mesmo texto para a mesma tarefa.
- Robolectric: consulta paginada de concluídas (limite + cursor) devolve a página seguinte sem repetir.
- Roborazzi: Tarefas com busca, filtros, atraso e "mostrar mais", além de `SheetField` com erro — claro e escuro.
- A11y: `SemanticsNodeInteraction` com o `contentDescription` do campo; `assertHeightIsAtLeast(48.dp)` nos chips.
- i18n: `python scripts/check-translations.py` e um grep que falha ao encontrar literal em `Text("`.

**Fora de escopo (por ora)**

- Redesenho da tela de Tarefas: a estrutura atual fica; mudam comportamento e affordance.
- Seleção múltipla e edição em massa.
- Tarefas recorrentes (o item 3, hábitos, cobre esse caso).

##### 4 — Quebra automática de tarefas grandes — P1

> **Depende de:** 9.2 + 9.7 (o `TaskSheet` editável é onde os campos entram) · **Desbloqueia:** 6, 5

**Estado atual (evidência)**

- `goal_create` (`tools/TaskTools.kt`) cria uma meta e tarefas em ordem; passos que só o usuário pode fazer usam o prefixo `You:` e viram `owner = "user"`.
- `task_add` cria tarefa avulsa com `owner`, `notes`, `goal_id`, `due`.
- `TaskRow` tem `status` (`todo|doing|done|blocked`), `notes`, `blocker`, `dueAt` — **não** tem duração estimada, dificuldade nem pré-requisitos.
- A tela `ui/screens/Tasks.kt` mostra progresso da meta (`CircularWavyProgressIndicator`), lista todos os passos e tem um botão "pedir ajuda ao agente" por tarefa. Não há modo "só o próximo passo".
- O agente já sabe quebrar metas em passos por prompt, mas não há UX dedicada nem dados para isso.

**Objetivo**

Diante de "preciso organizar meu quarto", o Agent propõe ações pequenas e concretas, mostra **apenas o próximo passo** quando o usuário quiser, com duração estimada, dificuldade percebida e pré-requisitos. Aproveitar `goal_create` e `task_add`.

**Design decidido**

- **Campos novos em `TaskRow`** (não em tabela separada): `estimateMin: Int?`, `difficulty: String?` (`easy|medium|hard`), `prereq: String` (texto curto), `order: Int` (posição dentro da meta).
- **Ferramenta `task_breakdown`**: recebe `task_id` ou `title` e devolve passos propostos (não grava). O agente usa o modelo para gerar; a ferramenta só valida o formato: 3–7 passos, cada um com `title`, `estimate_min`, `difficulty`, `prereq`, e o primeiro passo ≤ 15 min.
- **Aplicação**: um cartão no chat/openui com os passos e "Adicionar todos" / "Editar" / "Só o primeiro". Gravar via `goal_create`/`task_add` existentes, preservando a meta original.
- **Modo próximo passo**: interruptor **global** em Configurações (`focus_next_only`), sem override por meta. Quando ativo:
  - Home e notificação mostram só o primeiro passo cujo `prereq` está satisfeito e status ≠ `done`.
  - Ao concluir, o próximo aparece na mesma hora.
  - A tela de Tarefas ganha o botão "Mostrar todos os passos".
- **Bloqueio por pré-requisito**: se o próximo passo depende de terceiro, usar `status = blocked` + `blocker` (já existe) em vez de um campo novo.
- **Duração**: alimenta o item 5 (planejamento) e o item 6 (foco). Sem duração, o planejador usa 25 min como padrão.
- **UI**: `TaskSheet` ganha "Quebrar em passos" e os campos de estimativa/dificuldade; `GoalCard` mostra "próximo: <passo> · 10 min".
- **Prompt**: instruir o agente a quebrar quando a tarefa for vaga ou > 45 min, e a não criar mais de 7 passos.

**Onde mexer**

- `data/Db.kt` — campos novos em `TaskRow`; migração/versão.
- `tools/TaskTools.kt` — `task_breakdown`, parâmetros em `task_add`/`task_update`.
- `ui/screens/Tasks.kt` — modo próximo passo, campos, ação de quebrar.
- `ui/cards`/`ui/openui` — cartão de proposta de passos.
- `agent/AgentRuntime.kt` — instruções e registro da ferramenta.
- `data/Db.kt::TaskDao` — consulta "próximo passo por meta" (evitar N+1 na lista).

**Critérios de aceite**

- [ ] "Organizar meu quarto" gera 3–7 passos concretos, o primeiro executável em ≤ 15 min.
- [ ] Os passos entram na meta existente, na ordem proposta, com estimativa e dificuldade.
- [ ] No modo próximo passo, só um passo aparece; concluí-lo revela o seguinte.
- [ ] Um passo com pré-requisito não aparece como "próximo" antes de o pré-requisito ser atendido.
- [ ] Editar/remover um passo não corrompe a ordem dos demais.
- [ ] Metas antigas (sem estimativa) continuam funcionando.

**Testes**

- Puro: validação do plano de passos (limites, ordem, primeiro passo).
- Robolectric: gravação via `goal_create`/`task_add`, consulta do próximo passo.
- Roborazzi: `GoalCard` com próximo passo e `TaskSheet` com os campos novos.
- Teste de regressão: `task_list` continua legível e informativo.

###### 6 — Modo Foco com acompanhamento da IA — P1

> **Depende de:** 4 · **Depende também:** 2 (marcos e voz), 9.1 (rota) · **Desbloqueia:** nada

**Estado atual (evidência)**

- **Não existe** Pomodoro, sessão de foco ou cronômetro de produtividade.
- Existem as peças: TTS (`system/Phone.kt::Speaker`, `App.speak`, `voice/Tts.kt`), notificações (`system/Phone.kt`), alarmes exatos (`system/Alarms.kt`), `AskUserTool` para perguntas no chat e `task_update` para mover a tarefa para `doing`.
- A tela de tarefas tem "pedir ajuda ao agente" por tarefa, mas não um modo de sessão.

**Objetivo**

Sessões Pomodoro ou personalizadas, com cronômetro, avisos de intervalo e acompanhamento por voz. "Vou estudar por 25 minutos" inicia a sessão; ao final, o assistente pergunta se o usuário conseguiu avançar ou precisa de ajuda para retomar.

**Design decidido**

- **Tabela `focus_sessions`**: `id`, `label`, `taskId?`, `plannedMin`, `startedAt`, `endedAt`, `state` (`running|paused|done|abandoned`), `completedMin`, `outcome` (`advanced|stuck|partial`), `note`.
- **Máquina de estados pura** (`focus/FocusPlan.kt`): iniciar, pausar, retomar, encerrar por tempo, encerrar pelo usuário, intervalo. Testável sem Android.
- **Tempo**: alarme exato no fim do bloco (e no fim do intervalo) — não depender de timer em memória. O cronômetro visual recalcula a partir de `startedAt`, então sobrevive a recriação de tela. Presets **25/5** e **50/10**, mais duração livre de 5 a 120 min. Reboot encerra a sessão como `abandoned`, com motivo registrado.
- **Notificação**: canal `focus` com progresso, ações **Pausar**, **Encerrar** e **+5 min**; sem tela cheia.
- **Registro no chat**: ao iniciar, uma atividade "Foco: <tarefa> · 25 min"; ao terminar, `AskUserTool` com "Conseguiu avançar?", "Preciso de ajuda para retomar", "Foi parcial" — a resposta vira `outcome` e o agente age (quebra o próximo passo, sugere pausa, reagenda).
- **Voz**: opcional e **desligada por padrão**; fala no início, no fim e no intervalo, sempre respeitando horas de silêncio. Em silêncio, o fim da sessão chega pela notificação do canal `focus`, nunca por voz.
- **Integração com tarefas**: iniciar foco numa tarefa a coloca em `doing`; ao encerrar com "avancei", o agente pergunta se concluiu ou se quer quebrar o resto (item 4).
- **UI**: `FocusScreen`/sheet com anel grande, tempo restante, botões pausar/encerrar, histórico do dia. Atalho na Home ("Focar 25 min") e no `TaskSheet`.
- **Ferramentas**: `focus_start(label, minutes, task_id?)`, `focus_status`, `focus_stop`. O agente inicia quando o usuário pedir explicitamente.

**Onde mexer**

- `data/Db.kt` — `focus_sessions`.
- `focus/FocusPlan.kt` — lógica pura.
- `triggers/FocusAlarms.kt` ou reutilizar `ExactAlarms` com nova ação.
- `ui/screens/Focus.kt`, rota em `MainActivity.kt`, atalhos em `Home.kt`/`Tasks.kt`.
- `tools/FocusTools.kt` + registro.
- `system/Phone.kt` / `App.speak` — voz.
- `agent/AgentRuntime.kt` — prompt de acompanhamento e check-in.

**Critérios de aceite**

- [ ] "Vou estudar por 25 minutos" inicia a sessão e mostra o cronômetro correndo.
- [ ] Fechar e reabrir o app mantém o tempo correto (recalculado, não congelado).
- [ ] Ao fim, a pergunta de acompanhamento aparece com as três respostas.
- [ ] "Preciso de ajuda para retomar" leva o agente a propor um próximo passo concreto.
- [ ] Pausar/retomar não conta o tempo pausado.
- [ ] Encerrar antes do fim registra `abandoned` e não culpa o usuário.
- [ ] Depois de reboot, a sessão em andamento é encerrada como `abandoned` com motivo reinício — nunca fica "fantasma" nem soma tempo parado.
- [ ] Nenhum microfone é aberto no modo foco.

**Testes**

- Puro: máquina de estados e cálculo de tempo (pausa, retomada, virada de hora, DST).
- Robolectric: notificação/ações, persistência, reagendamento após reboot.
- Roborazzi: tela de foco e sheet de check-in.
- Teste de integração: `focus_stop` com `advanced` não marca a tarefa como `done` sem confirmação.

###### 5 — Planejamento diário automático — P2

> **Depende de:** 4 · **Depende também:** 2 (compromissos e deslocamento), 9.5 (linha do tempo de "Hoje")

**Estado atual (evidência)**

- Tarefas do usuário têm `dueAt`; a tela ordena por vencimento (`ui/screens/Tasks.kt`).
- O calendário é legível (`triggers/Wakes.kt::Calendar.events`, permissão `READ_CALENDAR`), mas é usado só para avisos de reunião.
- O agente recebe instrução para manter a lista verdadeira (`agent/AgentRuntime.kt`, bloco do `task_add`/`task_update`), porém **não há motor de plano**: nada calcula janelas livres, duração ou ordem executável.
- Rotinas `catchUp` recuperam o que passou; não replanejam.
- O item 4 (quebra) fornecerá `estimateMin` e `difficulty`, que faltam hoje.

**Objetivo**

Um planejador que consulta compromissos, prioridades, duração das tarefas e janelas livres e **sugere quando executá-las**, em vez de só listar pendências. Se uma atividade atrasar, propor um novo plano com autorização do usuário.

**Design decidido**

- **Pré-requisitos de dados**: `TaskRow.priority` (`high|normal|low`) e `estimateMin` (item 4); `Settings.workHours` (**09:00–18:00**), `defaultTaskMin` (**25 min**), `bufferMin` (**10 min**), `planDaysAhead` (**1 dia**).
- **Motor puro `DayPlan`**:
  - Entradas: compromissos do dia (início/fim), tarefas abertas com prioridade/estimativa/vencimento, janelas de trabalho, buffers, "não planejar depois de X".
  - Saída: blocos `(taskId, start, end)` sem sobreposição, respeitando buffers; tarefas de alta prioridade e vencimento no dia primeiro; o que não couber vai para "não cabe hoje" com motivo.
  - Nunca agenda em cima de reunião; nunca ultrapassa o fim do dia útil.
- **Aplicação**: `plan_day` gera a proposta e o agente a mostra num cartão; "Aplicar plano" grava `scheduledAt` nas tarefas (novo campo) + um registro `day_plans` (data, JSON, versão). Sem aplicar, nada muda.
- **Replanejamento**: watcher a cada 30 min e ao abrir o app detecta tarefa planejada que passou do fim sem `done`/`doing` e **propõe** um plano novo. Nunca reescreve `scheduledAt` sozinho: aplicar exige um toque.
- **"Hoje"**: o bloco de compromisso (item 9.5) vira a linha do tempo do dia quando existe plano aplicado — agora, próximo bloco, próxima reunião, janela livre seguinte. Sem plano, o mesmo bloco mostra "Planejar meu dia". Nenhuma seção nova na tela.
- **Notificação**: resumo matinal **desligado por padrão**, com interruptor e horário padrão **07:30**, trazendo o plano do dia; sem IA quando já existe plano aplicado.
- **Ferramentas**: `plan_day` (propor), `plan_apply` (aplicar/realocar com confirmação), `plan_show`.
- **Interação com o item 2**: compromissos e deslocamento entram como blocos ocupados; o plano não agenda tarefa em cima do tempo de preparo/deslocamento.

**Onde mexer**

- `data/Db.kt` — `priority`, `scheduledAt` em `TaskRow`; tabela `day_plans`.
- `plan/DayPlan.kt` — motor puro (novo pacote, como `triggers` é puro onde importa).
- `tools/PlanTools.kt` + registro no `AgentRuntime`.
- `ui/screens/Home.kt` — seção "Seu dia".
- `ui/screens/Tasks.kt` — horário planejado por tarefa e ação de replanejar.
- `triggers/` — watcher de replanejamento (WorkManager periódico; não alarme exato).
- `data/Settings.kt` — janelas, buffers, resumo matinal.

**Critérios de aceite**

- [ ] Com 3 tarefas e 2 reuniões às 10:00–11:00 e 15:00–15:30, o plano preenche as janelas livres sem sobreposição e com buffer.
- [ ] Tarefa de alta prioridade com vencimento hoje vem antes de tarefa normal sem prazo.
- [ ] O que não cabe no dia aparece como "não cabe hoje", com motivo — não é silenciosamente escondido.
- [ ] Aplicar o plano grava os horários; recusar não altera nada.
- [ ] Atrasar uma tarefa gera proposta de novo plano, e só aplica após confirmação.
- [ ] O plano não escreve no calendário nem cria compromissos falsos.
- [ ] Recalcular duas vezes com as mesmas entradas produz o mesmo plano (determinístico).

**Testes**

- Puro e extenso: `DayPlan` (sobreposição, buffers, prioridade, vencimento, janela curta, dia vazio, dia cheio, tarefa maior que a janela).
- Robolectric: persistência/aplicação do plano, watcher de atraso.
- Roborazzi: seção "Seu dia" e cartão de proposta.
- Teste de idempotência: aplicar duas vezes não duplica blocos.

**Fora de escopo (por ora)**

- Otimização multi-dia (semana inteira) e dependências entre tarefas no plano.
- Integração com Google Calendar Tasks/To Do de terceiros.

### 9.4 — Limpar a conversa onde a conversa está — P2

> **Depende de:** 9.1 (o chat) · **Depende também:** 9.6 (desfazer de 10 s)

**Estado atual (evidência)**

- `ChatTopBar` (`ui/screens/Chat.kt:415-451`) tem voltar, avatar, pill de modelo, parar fala, ligar e navegador — **nenhum overflow**.
- O único "limpar" está em Configurações → "Your data" (`ui/screens/Settings.kt:235`) → `clearConversation()` (`agent/AgentRuntime.kt:1701-1718`), que apaga `chat_items`, `turns`, turns de branch e os ids de sessão do provedor: irreversível e **sem confirmação** (compare: o reset total tem `ConfirmSheet`, `Settings.kt:272`).
- Existe um `NewChatChoice` pronto (`ui/screens/ProfileProjects.kt:138`) sem nenhum call site de produção.

**Objetivo**

Nova conversa e limpar conversa onde a conversa acontece, com confirmação.

**Design decidido**

- Overflow no topo do chat com **"Nova conversa"**: limpa a conversa atual e oferece **desfazer por 10 s**. As linhas de `chat_items` e `turns` são fotografadas em memória antes do `clearChat()` e reinseridas no desfazer; passados os 10 s, é definitivo.
- Regra geral do app: **destrutivo com desfazer não pede confirmação; irreversível pede.** "Nova conversa" cai no primeiro caso.
- A entrada em Configurações chama a mesma função, sem segundo caminho, e o `NewChatChoice` órfão (`ui/screens/ProfileProjects.kt:138`) vira o botão do overflow.
- Lista de conversas arquivadas (várias threads) fica fora desta versão.

### 9.5 — A Home compete consigo mesma — P1 (era P2)

> **Depende de:** 9.1 · **Bloqueia:** 2, 5, 8 · **Por que subiu:** é o slot do cartão "Próximo compromisso" do item 2 e o estado vazio "Planejar meu dia" do item 5

**Estado atual (evidência)**

`ui/screens/Home.kt:136-320` empilha dez seções com peso semelhante: data/saudação, cartão do agente com progresso, "Needs you", cartões vivos, mini-apps fixados, tarefas, pessoas, metas, "em breve", notificações e última mensagem. O sistema diz que âmbar significa **uma** coisa ("isto precisa de você", `ui/theme/Theme.kt:20`) numa tela onde dez coisas disputam atenção.

**Objetivo**

Uma tela de chegada que responde "o que importa agora" — não um índice do app.

**Design decidido**

- Chat na entrada (9.1). "Hoje" tem **quatro blocos, nesta ordem**: needs (máx. 5), próximo compromisso (item 2), 3 próximos to-dos e "última resposta do agente".
- Pessoas, metas, notificações e mini-apps saem de "Hoje": cada um já tem tela própria, alcançada pelo "ver tudo" da seção.
- Âmbar reservado a "precisa de você" (`ui/theme/Theme.kt:20`); o resto em superfície neutra.
- Sem nada para mostrar, "Hoje" tem um estado vazio curto com o botão "Planejar meu dia" (item 5) — nunca tela em branco.

#### 2 — Consciência do tempo (time blindness) — P1

> **Depende de:** 9.5 (o bloco "Próximo compromisso" de "Hoje") · **Depende também:** 1 ✅ (alarmes, merge de 10 min, horas de silêncio) · **Desbloqueia:** 6, 5

**Estado atual (evidência)**

- Compromissos vêm do calendário do telefone: `triggers/Wakes.kt` (`Calendar.events`) e `WakePlan.calendarWakes` criam um **único** aviso 30 min antes de uma reunião (`PREP_BEFORE = 30 * MIN`), via `Check.HEADS_UP` — código puro, sem IA (`triggers/Proactive.kt`).
- `WakePlan.effectiveAt` empurra avisos não urgentes para o fim das horas de silêncio; avisos de calendário são `urgent = true`.
- Voz existe: `system/Phone.kt` (`Speaker`, TTS do sistema) e `App.speak` com provedores Gemini/OpenAI/ElevenLabs (`voice/Tts.kt`), além de `settings.ttsProvider`.
- Não há contador visual, contagem regressiva, avisos progressivos, nem cálculo de preparo/deslocamento.

**Objetivo**

Um contador visual (e falado, quando a voz está ligada) para compromissos e tarefas, com marcos progressivos: "Faltam 30 minutos para sair", "Você precisa começar a se arrumar", "Hora de sair agora". Incluir **tempo de preparo** e **deslocamento** no cálculo.

**Design decidido**

- **Modelo de compromisso**: derivar de eventos do calendário e de tarefas com hora. Para cada um, calcular o instante de partida:
  `sair = início − deslocamento` e `começar a se arrumar = sair − preparo`.
- **Marcos fixos**: três por compromisso — **começar a se arrumar** (início − preparo − deslocamento), **hora de sair** (início − deslocamento) e **começou** (início). Se um marco já passou quando o evento aparece no calendário, ele não dispara: nada de aviso retroativo. Cada marco é um `Wake` com `Check.HEADS_UP` — reutiliza a máquina existente, o merge de 10 min, as horas de silêncio e o alarme exato.
- **Preparo/deslocamento**: padrões globais em Settings (**preparo 20 min**, **deslocamento 25 min**) e override **por evento** no detalhe do compromisso. Override por lugar fica para depois; sem API de trânsito e sem histórico de deslocamento — nada de localização vai ao modelo.
- **Visual**: cartão "Próximo compromisso" no topo de "Hoje" (9.5) com tempo restante em destaque, anel de progresso até o próximo marco e a instrução atual ("Comece a se arrumar"). Fonte: um `StateFlow` calculado a cada minuto enquanto a tela está visível (não polling em background).
- **Falado**: usar `Speaker.say` só nos marcos, **desligado por padrão**, respeitando horas de silêncio e um interruptor "falar os avisos". Não falar a cada minuto.
- **Notificação persistente (desligada por padrão)**: durante a janela de preparo, uma notificação de baixa importância com o contador ("faltam 12 min para sair"), atualizada pelo mesmo agendador — sem serviço em primeiro plano só para isso.
- **Ferramentas**: `time_until` ("quanto tempo até X?") e `commitment_plan` (ver/ajustar preparo e deslocamento de um compromisso). Leitura apenas; não escrever no calendário.
- **Atraso**: se o usuário não saiu no marco **hora de sair**, um único aviso extra ("já passou da hora de sair") — sem loop.

**Onde mexer**

- `triggers/Proactive.kt` — generalizar `calendarWakes` para uma lista de marcos por evento; manter `key` idempotente (`prep:<event>:<begin>`, `leave:<event>:<begin>`, ...).
- `triggers/Wakes.kt` / `triggers/Wakes.kt::Calendar` — trazer `EventInfo` com local e duração; já há `event_location` na consulta.
- `data/Settings.kt` — `prep_minutes`, `travel_minutes`, `speak_countdown`, padrões por lugar (JSON).
- `system/Phone.kt` — usar `Speaker` existente.
- `ui/screens/Home.kt` — cartão do próximo compromisso.
- `agent/AgentRuntime.kt` — registrar as ferramentas e explicar o cálculo.
- `tools/` — novo `TimeTools.kt`.

**Critérios de aceite**

- [ ] Evento às 15:00, preparo 20 min, deslocamento 25 min ⇒ marcos em 14:15 ("comece a se arrumar"), 14:35 ("hora de sair") e 15:00 ("começou").
- [ ] Mudar o evento no calendário recalcula os marcos e remove os antigos (o `calendar-changed` worker já existe).
- [ ] Evento cancelado não gera aviso.
- [ ] Horas de silêncio adiam avisos não urgentes; o de "hora de sair" é urgente.
- [ ] Nenhum aviso é falado duas vezes; desligar a voz silencia sem perder o aviso visual.
- [ ] O contador da Home não mantém CPU acordada com a tela apagada.

**Testes**

- Puro: `WakePlan` com marcos (instantes exatos, dedupe, `done` keys, evento movido/cancelado).
- Puro: cálculo de preparo/deslocamento (incluindo overrides e valores negativos).
- Robolectric: `Speaker` não é chamado em horas de silêncio; notificação de contador atualiza o texto.
- Roborazzi: cartão "Próximo compromisso" nos dois temas.

**Fora de escopo (por ora)**

- Tempo de trânsito em tempo real (API externa) e notificações de "saia agora" baseadas em trânsito.
- Escrever/editar eventos no calendário (exigiria `WRITE_CALENDAR`).

#### 8 — Caixa de entrada inteligente — P2

> **Depende de:** 9.5 (cartão "Precisa de você") · **Depende também:** 1 ✅ (snooze por alarme), 9.1 (rota)

**Estado atual (evidência)**

- Captura de notificações: `data/Db.kt` (`notifications`, `NotificationDao` com `recent`, `since`, `dupes`, `prune`, `forget`), alimentada por `system/NotificationReader.kt` (`NotificationListenerService`), com allowlist `settings.notifApps`.
- Leitura pelo agente: `tools/NotificationTools.kt` (`notifications_read`, `notification_act`) e `NotificationRow`.
- Tela `ui/screens/Notifications.kt`: permissão de acesso, "visto recentemente" (6 itens) e a lista de apps permitidos — **não é uma caixa de entrada**.
- E-mail: rotinas com `kind = "email"` (busca no Gmail) e integrações Composio; o agente reage a e-mails, mas não há item persistente nem triagem.
- Não há estado de triagem (`novo/lido/ação/arquivado`), prioridade, vínculo com tarefa, snooze ou tela unificada.

**Objetivo**

Uma tela unificada para e-mails, notificações e solicitações importantes, com sugestões de tarefas e lembretes. O Agent já lê notificações autorizadas e reage a e-mails; falta a camada persistente de triagem, prioridade e acompanhamento do que ficou pendente.

**Design decidido**

- **Tabela `inbox_items`**: `id`, `source` (`notification|email`), `sourceRef` (id da notificação ou id da mensagem), `app`, `title`, `body`, `receivedAt`, `priority` (`high|normal|low`), `state` (`new|seen|actioned|dismissed|snoozed`), `taskId?`, `snoozedUntil?`, `why` (motivo da sugestão), `createdAt`.
  - Manter `notifications` como captura bruta; `inbox_items` é a camada de triagem e pode referenciar a linha bruta.
  - **Fase 1 é só notificação.** `source = email` já existe no schema, mas o coletor de e-mail (Composio/Gmail, `sourceRef` estável, sem duplicar) só entra na fase 2 deste item.
- **Regras locais antes da IA** (`InboxRules` puro): apps silenciados, palavras-chave, remetentes, "sempre baixa prioridade", dedupe por `sourceRef`. O que a regra resolve não gasta modelo.
- **Triagem com IA**: roda em lote a cada **30 min** (WorkManager) e ao abrir a caixa, classificando só itens `new` permitidos e gravando `priority` + `why` + uma sugestão (`criar tarefa`, `lembrete`, `arquivar`). **Sempre sugestão, nunca criação automática**: criar tarefa exige um toque. "Confiar em alta prioridade" não existe nesta versão — o app não age sozinho sobre conteúdo de terceiros.
- **UI `InboxScreen`**: abas/filtros "Precisa de você", "Tudo", "Arquivados"; por item: app/origem + hora, título, trecho, selo de prioridade, e ações **Virou tarefa**, **Lembrar depois** (snooze), **Arquivar**, **Silenciar app**. Contagem no topo e na Home.
- **Snooze**: `snoozedUntil` + reagendamento simples (alarme ou WorkManager); ao voltar, `state = new` com marca de retorno.
- **Privacidade**: conteúdo só é enviado ao modelo quando o item é triado; itens de apps não permitidos nunca entram; retenção **30 dias** por padrão, ajustável (`prune` já existe), e "esquecer este app" (`forget`). A caixa é local — documentar em `README.md` e `docs/`.
- **Ferramentas**: `inbox_list` (filtros), `inbox_triage` (agir sobre ids), `inbox_mute`. O agente pode consultar o que ficou pendente ao responder "o que eu perdi?".
- **Home**: cartão "Precisa de você" com os 3 itens de maior prioridade e um atalho para a caixa.
- **Não** transformar isso em um cliente de e-mail: responder e-mail continua nas integrações; a caixa é para triagem.

**Onde mexer**

- `data/Db.kt` — `inbox_items`, DAO, índice por `(source, sourceRef)` e por `state/receivedAt`.
- `inbox/InboxRules.kt` — regras puras e priorização determinística.
- `inbox/InboxCollect.kt` — ingestão de notificações e e-mails (idempotente).
- `tools/InboxTools.kt` + registro no `AgentRuntime`.
- `ui/screens/Inbox.kt`, rota em `MainActivity.kt`, cartão em `Home.kt`.
- `ui/screens/Notifications.kt` — deixar de ser "configuração + 6 recentes" e apontar para a caixa.
- `data/Settings.kt` — retenção, silenciados, "criar tarefa automaticamente" (desligado por padrão).

**Critérios de aceite**

- [ ] Um alerta de banco entra uma vez, com prioridade e motivo visíveis.
- [ ] "Virou tarefa" cria a tarefa e marca o item como `actioned`, sem duplicar ao repetir a ação.
- [ ] "Silenciar app" impede novos itens daquele app, sem apagar o histórico.
- [ ] Snooze faz o item voltar no horário e não antes.
- [ ] Itens de apps não autorizados nunca aparecem.
- [ ] Nenhuma tarefa é criada automaticamente sem confirmação (padrão).
- [ ] A triagem não reprocessa o mesmo item a cada run (cursor/idempotência).
- [ ] A tela funciona com centenas de itens (paginação/limite, sem N+1).

**Testes**

- Puro: `InboxRules` (silenciados, palavras-chave, prioridade, dedupe) e o seletor de "o que triar".
- Robolectric: DAO (índice único, paginação), ingestão idempotente, snooze.
- Roborazzi: `InboxScreen` (vazia, com itens, filtros) em claro/escuro.
- Teste de privacidade: app fora da allowlist não gera linha nem prompt.

**Fora de escopo (por ora)**

- Responder e-mail dentro da caixa.
- Sincronização de "lido/arquivado" de volta ao Gmail.
- Classificação em tempo real a cada notificação (custo e bateria); a triagem roda em lote/sob demanda.

### 3 — Gerenciador completo de hábitos — P2

> **Depende de:** 9.1 (entrada pela sidebar) · **Depende também:** 1 ✅ (intensidades e canais de lembrete)

**Estado atual (evidência)**

- **Não existe** a palavra "hábito" no código.
- O que existe é o sistema de rotinas: `triggers/Routines.kt` com `at`, `daily`, `weekly` (via `parseWeekly`), `interval`, `email`, `notification`; `TriggerRow` guarda `lastRunAt` e `lastResult`; `RunLedger` evita execução dupla; `catchUp` roda uma vez o que passou enquanto o app estava morto.
- Rotinas são "QUANDO + prompt para o agente", não um registro de prática com histórico de adesão. `Overnight.kt` é um tipo especial de rotina diária.
- UI de rotinas existe (`ui/screens/Routines.kt`), mas não há tela de hábitos, check-in, sequência (streak) nem análise.

**Objetivo**

Hábitos com frequência, horário preferido, meta semanal, check-ins, histórico e análise de consistência. Registrar um dia como **pausado** ou **não aplicável** sem tratá-lo como falha: o objetivo é manter a rotina, não criar pressão.

**Design decidido**

- **Tabelas**:
  - `habits`: `id`, `title`, `icon`, `frequency` (`daily` | `weekly` | `times_per_week`), `daysOfWeek` (para dias fixos), `perWeek` (meta), `preferredTime` (`HH:mm`), `reminderIntensity` (reutiliza o item 1), `active`, `createdAt`, `archivedAt`.
  - `habit_checkins`: `id`, `habitId`, `date` (`YYYY-MM-DD`, fuso local), `state` (`done` | `partial` | `paused` | `not_applicable`), `note`, `at`. Índice único `(habitId, date)` para idempotência.
- **Agendamento**: um alarme diário no `preferredTime` por hábito ativo, no mesmo padrão de `ExactAlarms`/`Reminders`, com ações **Feito**, **Pausar hoje**, **Não se aplica** e **Adiar 30 min**. Não usar WorkManager para o horário exato (já existe a infraestrutura de alarme).
- **Consistência** (pura, testável):
  - Dia aplicável = dia previsto pela frequência e sem `paused`/`not_applicable`.
  - Taxa = `done / aplicáveis` na janela (7/30/90 dias), ignorando pausados.
  - Sequência atual = dias aplicáveis consecutivos com `done`. **Pausado e "não se aplica" são neutros**: nem contam como aplicáveis, nem quebram a sequência.
  - `partial` conta como meio ponto apenas na visualização, nunca na sequência.
- **Metas semanais**: `times_per_week` mostra "3 de 5 nesta semana", com a semana começando na segunda (padrão) e ajuste em Settings.
- **UI**: tela própria `Habits.kt` com lista do dia (toque = feito, toque longo = menu), grade semanal (7 bolinhas por hábito) e detalhe com histórico e taxa. Entrada pela sidebar; **sem** bloco em "Hoje" e **sem** aba nova na barra inferior.
- **Voz/tom**: mensagens neutras ("Você marcou 4 de 5 nesta semana") e nunca "você falhou".
- **Ferramentas**: `habit_add`, `habit_list`, `habit_checkin` (com `state`), `habit_update`, `habit_archive`. O agente pode marcar `done` quando o usuário disser que fez, mas **não** deve marcar falha automaticamente.
- **Rotinas x hábitos**: manter separados. Uma rotina pode *criar* um hábito (o agente sugere), mas hábito não é um `TriggerRow` para não misturar histórico de adesão com log de execução.

**Onde mexer**

- `data/Db.kt` — entidades, DAOs, bump de versão do `AppDb`.
- `habits/Habits.kt` — lógica pura de aplicabilidade, taxa e sequência.
- `triggers/HabitReminders.kt` — alarme, notificação e receiver (pode compartilhar canais do item 1).
- `ui/screens/Habits.kt` + `MainActivity.kt` (rota) + `ui/screens/Home.kt` (cartão).
- `tools/HabitTools.kt` + registro em `agent/AgentRuntime.kt`.
- `res/values*/strings_*.xml` — textos nos 55 locales.

**Critérios de aceite**

- [ ] Criar hábito "alongar, 3×/semana, 08:00" e receber o lembrete no horário.
- [ ] "Pausar hoje" e "Não se aplica" não contam como falha nem quebram a sequência.
- [ ] A taxa semanal ignora dias pausados e mostra "3 de 3" quando a meta é batida.
- [ ] Check-in repetido no mesmo dia não duplica nem corrompe o histórico.
- [ ] Fuso e virada de dia não atribuem o check-in ao dia errado.
- [ ] Arquivar um hábito mantém o histórico e para os lembretes.
- [ ] Nenhum texto da UI culpa o usuário por um dia não aplicável.

**Testes**

- Puro: `HabitPlan` — dias previstos, taxa, sequência, pausa, semana que cruza mês/ano, DST.
- Robolectric: DAO (índice único), receiver de check-in, reagendamento após reboot.
- Roborazzi: lista do dia, grade semanal e detalhe (claro/escuro).
- Teste de strings: `python scripts/check-translations.py` (no Windows; `python3` no README).

### 7 — Lembretes contextuais por localização — P3

> **Depende de:** 9.1 (rota e tela de lugares) · **Depende também:** 1 ✅ (ações Feito / Adiar na notificação) · **P3: isolado, pode andar em paralelo a 11 e 12**

**Estado atual (evidência)**

- `tools/PhoneLocation.kt`: localização **pontual** para o agente (última posição conhecida ou um fix), com fluxo de permissão em primeiro plano e em segundo plano, Geocoder local para subúrbio/cidade. O comentário do arquivo é explícito: "One answer, never tracking".
- Manifesto: `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`; `RECEIVE_BOOT_COMPLETED` já existe.
- **Não há geofencing**: sem `GeofencingClient`, sem `play-services-location` no catálogo de versões (só `play-services-wearable`), sem receiver de geofence, sem tabela de lugares.
- Não há histórico de deslocamento persistido — o que é bom para privacidade e deve continuar assim.

**Objetivo**

"Quando eu chegar ao mercado, lembre de comprar café" e "quando sair de casa, confira se peguei os documentos". Geofences **locais**, com permissões específicas de localização, **sem** enviar continuamente o histórico de deslocamento à IA.

**Design decidido**

- **Tabelas**:
  - `places`: `id`, `name`, `lat`, `lng`, `radiusM`, `kind` (`home|work|custom`), `createdAt`.
  - `geofence_triggers`: `id`, `placeId`, `event` (`enter|exit`), `action` (`remind` | `task` | `wake`), `text`, `taskId?`, `enabled`, `lastFiredAt`, `cooldownMin`.
- **API**: `GeofencingClient` (`com.google.android.gms:play-services-location`), caminho único. Sem Play Services no aparelho, a tela de lugares explica a indisponibilidade e o recurso fica desligado — sem simulação e sem fallback por `LocationManager`: fence que não dispara é pior que fence anunciada como indisponível.
- **Permissão**: reaproveitar `PhoneLocation` para o pedido de "o tempo todo"; nunca pedir sem uma explicação na tela. A permissão em segundo plano é indispensável para geofence.
- **Registro**: `GeofenceBroadcastReceiver` recebe `ENTER`/`EXIT` + `KEY_*`; valida no banco (trigger ativo, cooldown, dedupe por `lastFiredAt`), então:
  - `remind` → notificação local com ações (Feito / Adiar 1 h).
  - `task` → cria tarefa `owner = user` com `dueAt = agora` (idempotente por trigger/dia).
  - `wake` → agenda um `Wake` imediato para o agente (ex.: "cheguei em casa, preparar jantar").
- **Re-registro**: após boot, atualização e mudança de local, re-registrar as fences (o app já tem fluxo de boot em `system/Phone.kt`).
- **Limites**: Android permite ~100 geofences por app; validar ao adicionar e dizer o limite. Raio mínimo prático ~100 m; avisar sobre precisão e bateria.
- **UX**: lugar por "usar localização atual" + raio (**padrão 150 m**, slider 100–500 m) + busca por endereço via Geocoder. Gatilho de entrada **só notifica**; criar tarefa automática é interruptor por gatilho, desligado. Cooldown **30 min** por gatilho. Sem SDK de mapa nesta versão.
- **Privacidade**: coordenadas e nomes ficam apenas no banco local; o agente recebe apenas o evento ("chegou em casa") e o texto configurado, nunca coordenadas ou trajeto. Documentar em `README.md` e `docs/`.
- **Ferramentas**: `place_add`, `place_list`, `geofence_add`, `geofence_list`, `geofence_remove`. O agente deve confirmar o lugar (nome + endereço) antes de criar.
- **Debug**: uma tela/serviço de teste para simular `ENTER`/`EXIT` sem se deslocar (essencial para QA).

**Onde mexer**

- `gradle/libs.versions.toml` + `app/build.gradle.kts` — `play-services-location`.
- `AndroidManifest.xml` — receiver de geofence (não exportado).
- `data/Db.kt` — `places`, `geofence_triggers`.
- `places/Geofences.kt` — registro/remoção, validação pura (`GeofencePlan`) + parte Android.
- `places/GeofenceReceiver.kt` — evento e efeitos.
- `tools/PlaceTools.kt` + registro.
- `ui/screens/Places.kt` (ou sheet dentro de Lembretes) + rota.
- `system/Phone.kt` (boot) e `system/Background.kt` (diagnóstico de permissão).

**Critérios de aceite**

- [ ] Criar "mercado" pela localização atual e um gatilho de entrada "comprar café".
- [ ] Ao entrar no raio, a notificação aparece **uma vez**; sair e entrar de novo só repete após o cooldown.
- [ ] "Sair de casa" dispara ao sair, não ao entrar.
- [ ] Reboot e atualização do app mantêm as fences ativas.
- [ ] Sem permissão de localização em segundo plano, a tela explica e leva ao ajuste — nada falha em silêncio.
- [ ] Nenhuma coordenada, endereço ou histórico é enviado ao modelo; o agente vê só o evento e o texto.
- [ ] Remover um lugar remove as fences e os gatilhos associados.

**Testes**

- Puro: `GeofencePlan` (enter/exit, cooldown, dedupe, gatilho desabilitado, limite de 100).
- Robolectric: receiver (sem Play Services no JVM — isolar a lógica), criação de tarefa idempotente.
- Teste manual documentado: simulação de geofence e bateria em aparelho real.
- Roborazzi: tela de lugares e sheet de criação.

**Fora de escopo (por ora)**

- Mapa interativo e desenho de área.
- Rastreamento contínuo, histórico de trajeto ou ETA.
- Geofence por Wi-Fi/célula (menos preciso, mais economia).

## Apêndice — Blocos comuns da casca (9.1, 9.2, 9.4, 9.5, 9.6)

> Não é um nó da árvore: são os detalhes compartilhados pelas tarefas da casca. Inclui o teste de `StrictMode` de 9.3.

**Onde mexer**

- `MainActivity.kt` — `startDestination`, rotas, fim de `barRoutes`, shell (Scaffold + SnackbarHost + drawer), remoção do scan de pacotes da rota `notifications`.
- `ui/AppUi.kt` — `AppDrawer` ligado, `selected` real, fechar ao navegar.
- `ui/screens/Home.kt` / `ui/screens/HomeNeeds.kt` — fim do swipe cego, desfazer, "Hoje".
- `ui/screens/Chat.kt` — overflow com nova/limpar conversa.
- `ui/screens/Tasks.kt` — apagar e "mostrar todos".
- `ui/screens/Settings.kt`, `ui/screens/Notifications.kt`, `ui/screens/Connections.kt`, `ui/screens/Memory.kt` — listas não bloqueantes e filtros derivados.
- `system/AppIndex.kt` (novo) — índice de apps com cache fora da thread principal.
- `data/Db.kt` — consultas por página, se a pergunta 11 for sim.
- `res/values*/strings_*.xml` — textos novos (nova conversa, desfazer, escondidas, apagar) nos ~55 locales.

**Critérios de aceite**

- [ ] De qualquer tela de topo (Tarefas, Memória, Rotinas, Conexões, Configurações) o chat é alcançável em **um** toque, com o destino marcado.
- [ ] O voltar do sistema nunca sai do app a partir de uma tela de topo.
- [ ] Arrastar na Home não remove nada sem oferecer desfazer; o desfazer restaura o estado anterior.
- [ ] Tarefa arrastada sai da Home e da lista aberta no mesmo instante (`status = done`), com desfazer; não existe mais "some daqui e continua ali".
- [ ] É possível apagar uma tarefa pela UI, com confirmação.
- [ ] "Nova conversa" e "Limpar conversa" existem no chat; limpar pede confirmação.
- [ ] Abrir Configurações e a página de acesso a notificações não faz trabalho bloqueante na thread principal (verificado com `StrictMode` em debug).
- [ ] Digitar num filtro não reordena a lista inteira por tecla na thread principal.
- [ ] Nenhuma seção da Home tem peso visual igual a "precisa de você"; o âmbar só aparece ali.
- [ ] Toda ação destrutiva tem desfazer ou confirmação.

**Testes**

- Compose/Robolectric (`TestNavHostController`): `chat` é start e existe caminho de cada rota de topo para `chat`.
- Puro: `NeedStore` (esconder, desfazer, poda por status) — hoje não há teste de desfazer porque não existe.
- Robolectric: `TaskSheet` com "Apagar" chama `onDelete`; desfazer restaura `status`.
- `StrictMode` (`detectDiskReads`, `detectCustomSlowCalls`, `penaltyLog`) ligado nos testes das rotas de configuração: zero avisos.
- Roborazzi: shell com drawer aberto e destino selecionado, "Hoje", chat com overflow — claro e escuro.
- Manual em aparelho com 150+ apps: abrir a página de acesso a notificações e medir o primeiro frame.

**Fora de escopo (por ora)**

- Redesenho visual: tokens, tipografia e o acento único ficam como estão (`ui/theme/Theme.kt`).
- Animações de transição além do que o `MotionScheme.expressive()` já faz.
- Navegação do relógio (`wear/` tem a própria).

## 9.3 — Nada de trabalho bloqueante na composição — P1

> **Depende de:** nada (raiz própria) · **Vale para:** todas as telas criadas depois; fazer antes de 3, 4, 5, 6, 7 e 8 para elas já nascerem rápidas

**Estado atual (evidência)**

- Rota `notifications` (`MainActivity.kt:576-586`): `queryIntentActivities` em todos os apps com launcher e, por pacote, `getApplicationInfo` + `getApplicationLabel` + `getApplicationIcon(...).toBitmap(96,96)` — dentro de `remember { }`, thread principal, antes do primeiro frame.
- A chave é `remember(backEntry)` (`:587`), então o scan inteiro roda de novo a cada mudança de back stack enquanto a rota está composta.
- O padrão se repete: a linha de mídia roda o scan **ao abrir Configurações** (`ui/screens/Settings.kt:206` → 4× `queryIntentActivities` + `getActiveSessions` por IPC); `sub.info()` caminha a pasta de runtime na composição (`MainActivity.kt:859`, `runtime/SubscriptionRuntime.kt:90-93`); `Recordings.kt:84` lê todos os arquivos de ditado; `ScreenRunsSheets.kt:262-274` lista pastas e passos; `Memory.kt:97` roda `Recall.rank` a cada tecla; `Notifications.kt:73` filtra e ordena a lista inteira por recomposição; `Connections.kt:194`/`:236` filtra **dentro** do lambda de cada item; `SettingsActions` (~35 lambdas) e `AutomationInfo` (lê `EncryptedSharedPreferences`) são reconstruídos a cada recomposição (`MainActivity.kt:860-927`).
- Nenhuma lista usa Paging; as consultas carregam tudo (`data/Db.kt:150`, `:174`, `:186`) e só a janela do chat é limitada na UI (`ui/screens/Chat.kt:155`).

**Objetivo**

Primeira composição sem trabalho bloqueante: nada de `PackageManager`, disco, rede ou `EncryptedSharedPreferences` na thread principal.

**Design decidido**

- `AppIndex` (novo): `Flow<List<PhoneApp>>` com cache em memória, carga em `Dispatchers.IO`; a tela mostra esqueleto enquanto carrega, e ícones chegam prontos.
- Ícones por Coil (`AsyncImage`/`SubcomposeAsyncImage`, já usado em `ui/screens/Connections.kt:284`) em vez de bitmap ansioso.
- Filtros com `derivedStateOf`/`remember(query, list)`; `Connections.kt` agrupa uma vez por estado, não por item.
- Ações de tela construídas uma vez (`remember(...)`), não a cada recomposição; `remember(backEntry)` removido.
- **Sem Paging 3**: paginação por chave (`id < :before`, `LIMIT 50/120`) com "carregar mais". Dependência nova não se paga aqui; o chat já janela em 120 (`ui/screens/Chat.kt:155`) e o padrão se repete nas demais listas.

## Transversais (valem para todos os itens)

### Desempenho de tela (regra)

- Nada de `PackageManager`, disco, rede, `EncryptedSharedPreferences` ou decodificação de bitmap dentro de `remember { }`/corpo de composable: carregar em `viewModelScope`/`produceState` com `Dispatchers.IO` e publicar estado.
- Ícone de app em lista: Coil, não `getApplicationIcon(...).toBitmap(...)`.
- Filtro/ordenação com `derivedStateOf`/`remember(chave)`; nunca dentro do lambda de `items`.
- Lista que cresce com o uso precisa de `key =` e limite/paginação; `SELECT *` de tudo e filtrar na UI não escala (`data/Db.kt:150`, `:174`).
- Baseline atual e alvos por tela: item 9.3.

### Banco de dados

- `AppDb` está na **versão 3** e usa `fallbackToDestructiveMigration(true)` com o comentário "Pre-release: no installed users yet, so schema changes simply rebuild. Real migrations from 1.0." (`data/Db.kt`). Enquanto isso valer, criar tabelas/campos é barato; **se houver instalação real**, é obrigatório escrever migração e exportar o schema em `app/schemas/com.past9.phoneaos.data.AppDb/`.
- Novas consultas devem ser pensadas para lista (paginação/limite), não para "carregar tudo e filtrar na UI".

### Ferramentas do agente

- Registrar em `agent/AgentRuntime.kt` (`tools()`), e também em `routineTools()` quando a ferramenta fizer sentido numa rotina.
- Ferramentas que um computador pareado pode chamar precisam entrar na lista de `remote/DeviceTools.kt`.
- Descrições de ferramenta são em inglês por decisão do projeto (`README.md`); textos de UI são localizados.

### Strings e traduções

- Base em inglês nos `res/values/strings*.xml`; **~55 locales** em `values-*`.
- Toda string nova precisa de tradução e do gate: `python scripts/check-translations.py` (Windows) / `python3` (README) e `scripts/test_check_translations.py`.
- Preservar `%1$s`, `%d`, tags HTML e apóstrofos escapados.
- Nenhum texto visível em literal no Kotlin (decisão 15): se aparece na tela, vem de `strings_*.xml`. Ids, chaves e rótulos de teste podem ficar em inglês.

### Permissões e confiabilidade

- Nenhuma permissão nova sem: justificativa na UI, fluxo de pedido (`system/PermissionBroker`), e entrada no diagnóstico (`system/Background.kt`, `ui/screens/Reliability.kt`).
- Permissões já disponíveis: localização (fina/coarse/segundo plano), notificações, alarmes exatos, tela cheia, política de notificações (DND), boot, calendário (leitura), serviço em primeiro plano `mediaPlayback`.
- `targetSdk = 28` é deliberado (rota Termux para runtimes baixados). Não elevar sem rework do download de runtime.
- Alarmes exatos: usar `ExactAlarms` (`setAlarmClock`) e tratar `SCHEDULE_EXACT_ALARM` negado com degradação visível, não silenciosa.

### Notificações

- Canais são imutáveis: cada intensidade/tipo novo ganha canal próprio (`reminders_*`, `focus`, `inbox`).
- Ações de notificação devem ser idempotentes (receiver pode rodar duas vezes) e não depender de processo vivo.

### Voz e acessibilidade

- TTS existente (`Speaker`, `App.speak`) deve ser opcional, respeitar silêncio quando fizer sentido e nunca ser o único canal de um aviso.
- Contraste, tamanho de toque e leitores de tela: seguir os padrões das telas atuais (`ui/Adaptive.kt`, `sidePad`, `Readable`).
- Nada de textos que julguem o usuário (especialmente hábitos e foco).

### Testes e "pronto"

- Unitários JVM com Robolectric; lógica de tempo/plano em objetos puros (padrão `ReminderPlan`, `WakePlan`).
- `./gradlew testDebugUnitTest` verde; screenshots com Roborazzi (claro e escuro) quando houver UI nova.
- Sem CI no repositório: a definição de pronto é suíte verde + diff revisado + traduções passando.
- Para qualquer item: atualizar `README.md`/`docs/` quando o comportamento do usuário mudar.

### Privacidade (regra do produto)

- Localização é **pontual** hoje e deve continuar sem histórico; geofence só reage a eventos locais.
- Conteúdo de notificações/e-mails só vai ao modelo quando autorizado e triado.
- Memória e configurações ficam no aparelho; nada de servidor do projeto.

## Decisões de produto (fechadas)

Nenhuma pergunta em aberto. As respostas abaixo valem como decisão: mudar uma exige editar esta tabela e a seção do item.

| # | Tema | Decisão |
|---|---|---|
| 1 | Som e vibração | Por intensidade; override por lembrete quando o campo existe (`null` herda). Tentativas: `gentle` **1** (sem repetição), `normal` **3** a cada 5 min, `insistent` **5** a cada 2 min. |
| 2 | "Vou fazer agora" | Janela de **25 min**, assumida; 10 / 25 / 60 na notificação expandida. Não altera `dueAt`. |
| 3 | Preparo/deslocamento | Globais (**20** e **25 min**) + override **por evento**. Nada por lugar, nada de trânsito, nada de histórico. |
| 4 | Hábitos | Por hábito: dias fixos **ou** "X vezes por semana" (os dois campos, um ativo). Pausa e "não se aplica" são neutros: nem contam, nem quebram sequência. Semana começa na segunda. |
| 5 | Planejamento | Janela **09:00–18:00**, buffer **10 min**, tarefa padrão **25 min**, **1 dia** à frente. Replanejar **sempre** com autorização. |
| 6 | Foco | Presets **25/5** e **50/10** + duração livre (5–120 min). Voz desligada por padrão; em silêncio, o fim chega por notificação. |
| 7 | Geofence | Raio **150 m** (100–500), cooldown **30 min**, entrada **só notifica**. `play-services-location` é dependência aceita; sem Play Services o recurso fica indisponível, com explicação. |
| 8 | Caixa de entrada | Fase 1 só notificações; e-mail na fase 2. Triagem em lote a cada **30 min** + ao abrir. Retenção **30 dias**. Nunca cria tarefa sozinha. |
| 9 | Navegação | Chat é `startDestination`. **Sem barra inferior**: a sidebar (hambúrguer e borda) leva a Chat, Início, Tarefas, Memória, Rotinas, Navegador, Conexões e Configurações. |
| 10 | "Limpar" no arrastar | Arrastar = **concluir** (uma direção, com desfazer). "Esconder" só existe para item sem tarefa, rotulado "Dispensar". |
| 11 | Listas longas | Sem dependência nova: paginação por chave + "carregar mais". |
| 12 | Limpar conversa | **"Nova conversa" com desfazer de 10 s**; passou, é definitivo. Conversas arquivadas ficam fora desta versão. |
| 13 | Toque na tarefa | Toque abre o detalhe; **só a caixa marca**. Concluir sempre oferece desfazer, e não existe concluir sem retorno. |
| 14 | Formulário | `SheetField` com rótulo acessível e erro no campo; chips com alvo de **48dp**; botão desabilitado sempre explica o motivo. |
| 15 | Texto de UI | Nenhum literal visível em inglês no Kotlin: todo texto vem de `strings_*.xml` nos ~55 locales. Ids de lógica podem ficar em inglês. |

> As decisões 1 (som, vibração e tentativas) e 2 ("Vou fazer agora") já estão implementadas no item 1 ✅; continuam aqui porque 3, 7 e 8 as reutilizam.

## Registro de decisões

| Data | Decisão | Motivo |
|---|---|---|
| 2026-11-23 | Documento criado com 8 funcionalidades | Pedido do usuário |
| 2026-11-23 | "Vi" não altera status da tarefa | Reconhecer o aviso ≠ concluir a tarefa (requisito explícito) |
| 2026-11-23 | Hábitos separados de `TriggerRow` | Histórico de adesão não é log de execução de rotina |
| 2026-11-23 | Geofence sem histórico de localização | Privacidade: só o evento chega ao agente |
| 2026-11-23 | Lembrete `insistent` urgente fura o "Não perturbe", inclusive "Silêncio total", por ~10 s e restaura o filtro | Pedido do usuário: o lembrete não pode falhar justamente quando o telefone está silenciado |
| 2026-11-23 | Item 9 criado; chat passa a ser o destino principal e a `AppDrawer` de `ui/AppUi.kt` é ligada | Pedido do usuário: "chat principal e uma sidebar para outras páginas, com um jeito fácil de retornar para o chat" |
| 2026-11-23 | Nenhum gesto pode remover algo sem desfazer ou confirmação; o shell ganha desfazer global | Relato do usuário: arrastar na Home limpa sem querer e a tarefa continua em Tarefas |
| 2026-11-23 | Proibido trabalho bloqueante na composição (PackageManager, disco, bitmap, EncryptedSharedPreferences) | Relato do usuário: a página de acesso a notificações trava ~2 s com muitos apps |
| 2026-11-23 | Prioridades fechadas: P0 = 1 e 9 · P1 = 2, 4, 6 · P2 = 3, 5, 8 · P3 = 7 | Pedido do usuário: nada em aberto |
| 2026-11-23 | Todas as perguntas abertas fechadas em "Decisões de produto" | Pedido do usuário: nada em aberto no documento |
| 2026-11-23 | Item 9.7 criado: toque na tarefa abre, só a caixa marca, e o `TaskSheet` passa a ser alcançável de toda linha | Segunda passada da revisão: na tela de Tarefas o toque no texto concluía sem retorno, e não havia caminho para reagendar, adiar ou parar lembrete |
| 2026-11-23 | Formulário: rótulo semântico no campo, erro por campo, chips de 48dp | Auditoria: TalkBack lia caixa sem nome em todos os sheets e nenhum formulário explicava botão desabilitado |
| 2026-11-23 | Nenhum texto visível em inglês no Kotlin | Auditoria: doze textos visíveis em inglês num app de ~55 locales, sem string equivalente |
| 2026-11-23 | Atraso renderizado pela mesma fonte nas três telas | Auditoria: a mesma tarefa aparecia atrasada na lista da Home e neutra na lista e no detalhe |
| 2026-11-23 | Backlog reorganizado em árvore de dependência; 9.6 e 9.5 promovidos a P1; 9.2 e 9.7 fundidos num nó | Revisão: o desfazer de 9.2/9.7 e 9.4 dependia do `SnackbarHost` de 9.6, que vinha *depois* na ordem antiga; 9.5 é o slot do cartão do item 2 |
| 2026-11-23 | Item 1 marcado como concluído e retirado do backlog | Implementado na branch `feat/smart-insistent-reminders` (working tree); o desenho final foi para `docs/reminders.md` |
| 2026-11-23 | "`DateTimeSheet` do item 1" trocado pelo seletor real | O item 1 não criou `DateTimeSheet`; o campo de data é o `dueChoice` do `AddTaskSheet` |
| 2026-11-23 | "Ordem de execução" virou a única fonte da sequência: uma tabela numerada com estado, prioridade, esforço, dependência e motivo da posição; o "Mapa" ganhou os mesmos números | A tabela de resumo antiga estava em ordem de árvore (9.3 no fim, 9.4 e 9.5 fora de lugar) e a sequência aparecia duas vezes, em dois formatos |
| 2026-11-23 | Toque do lembrete `insistent` encurtado de 10 s para 3,5 s (`ReminderDnd.RING_MS`); o teto de 120 s não muda | Pedido do usuário: 10 s de toque era longo demais; a próxima tentativa já vem 2 min depois |
| 2026-11-24 | Dock inferior flutuante removida; a sidebar passa a ser a única navegação de topo, com "Início" como linha própria | Teste no aparelho: a pílula cobria o campo de digitação do chat e o toque no destino "Chat" não respondia, de Início, Tarefas e Memória |

> Ao implementar, mover o item para um `docs/<feature>.md` com o desenho final e deixar aqui apenas o que falta.

## Follow-ups do sync com o upstream (2026-11-29)

Ficaram de fora do merge de propósito (`docs/upstream.md`); nenhum bloqueia o app.

- [ ] `.gitattributes` com `* text=auto eol=lf` e um `git add --renormalize .` único — hoje o `core.autocrlf=true` global enche o `git add` de avisos em cada sync.
- [ ] Workflow semanal `upstream-drift` (`.github/workflows/`) rodando `tools/upstream-sync.sh status` e abrindo issue quando `behind > 0`. O diretório `.github/` passou a existir com o merge.
- [ ] Decidir sobre `tools/hooks/pre-commit` e `.gitleaks.toml` do upstream: ficaram como arquivos, sem `core.hooksPath`. Instalar é decisão de segurança, não efeito colateral de merge.
