# Auditoria de UI/UX — sessão de 27/11/2026

> **Arquivo único desta sessão.** Reúne os três pedidos feitos hoje: (A) General, criação de tarefa e navegação, (B) hábitos e (E) as telas de criação — tarefa, hábito e rotina. As partes 1–3 continuam em `docs/ui-ux-audit.md`; a antiga "parte 4" daquele arquivo foi trazida para cá e o arquivo separado de hábitos foi absorvido aqui.
> Método: leitura do código, **nenhuma correção aplicada**. Cada afirmação tem arquivo e linha.
> Branch: `feat/smart-insistent-reminders`. Data: 2026-11-27.
> **Status: aprovado integralmente em 27/11/2026** — "tudo aprovado, do jeito que você falou aí". As direções abaixo são decisão fechada; nenhuma linha de código foi alterada ainda. Este é o backlog acordado. A Parte E entrou no mesmo dia, com o formato escolhido pelo usuário, e também está fechada.

## O que foi pedido

### Pedido 1 — General, tarefas e navegação

Nas palavras do usuário:

1. Na tela de início (não o chat), na seção "Suas tarefas", os três itens na mesma linha estouram o espaçamento e o texto quebra em duas a quatro linhas.
2. Renomear a página "Início" para "Geral".
3. Repaginar a General: mais clean, mais bonita e mais funcional, com coisas mais interessantes para o usuário.
4. Na criação de tarefa, a estimativa não volta a zero nem a "indefinido" depois que sobe.
5. Hoje/amanhã/fim de semana/semana que vem **e** o seletor de data dizem a mesma coisa; quer um controle só.
6. (Retirado pelo próprio usuário no meio do pedido: repetição e número de tentativas **já existem**.)

### Pedido 2 — Hábitos

Criar um hábito de beber água e poder dizer: **das 08:00 às 22:00, tocar a cada 1 hora (ou 2)**. Hoje o hábito toca **uma vez por dia**, num horário só. Além disso: sugestões para o sistema de hábitos e sugestões gerais de UX do app.

### Veredito em duas linhas

- **General**: o cabeçalho quebra por duas causas somadas (slot com quatro itens + string pt-BR traduzida errada), a data tem três controles para um campo, e a tela carrega dados que nunca desenha. Nada disso exige redesenho para o item 1; o item 5 (repaginação) exige.
- **Hábitos**: o que falta não é um campo de intervalo. O modelo guarda **um check-in por dia** e o agendador guarda **um alarme por hábito**. Janela + repetição exige mudar os dois — e, para água, também uma **meta diária** (8 copos), que hoje não existe.

---

## Aprovação (27/11/2026)

O usuário aprovou o pacote inteiro depois de ler o resumo das sugestões: "tudo aprovado, do jeito que você falou aí". Nada ficou marcado como "depois"; o escopo aprovado é exatamente o que está neste arquivo, nas nove fases da Parte D.

| Bloco | O que foi aprovado |
| --- | --- |
| A.1 | Cabeçalho "Suas tarefas" de uma linha, com contagem; ações no menu "..." |
| A.2 | O menos no piso devolve "sem estimativa" (`—`) |
| A.3 | Um controle só de data: linha "Quando" que abre a folha |
| A.4 | "Início" → "Geral"; a tela vira destino de raiz, sem seta de voltar |
| A.5 | Repaginação completa: cabeçalho curto, status do agente, "Agora", captura rápida, faixa do dia |
| B | Janela + intervalo + meta, com `dailyTarget = 1` reproduzindo o comportamento atual |
| C | As 10 sugestões gerais, todas, na ordem em que estão |
| D | A ordem de implementação em 9 fases |

### Decisões fechadas (onde havia mais de um caminho)

| Pergunta | Decisão |
| --- | --- |
| Data: linha "Quando" ou chips com seleção real? | **Linha "Quando"** + folha (Hoje / Amanhã / Fim de semana / Semana que vem / Outra data / Sem data) |
| Ações do cabeçalho de tarefas: linha própria ou menu? | **Menu "..."** com "Abrir foco" e "Ver todas" |
| A General é raiz ou página do chat? | **Raiz**: some a seta de voltar; a gaveta é o caminho de volta |
| Rota e arquivo (`"home"`, `Home.kt`) mudam? | **Não** — só o rótulo visível muda |
| Estimativa: `null` no piso ou chip "Sem estimativa"? | **`null` no piso** (mostra `—`), sem chip extra |
| Meta padrão do hábito | **1** — comportamento idêntico ao de hoje |
| Meta sugerida ao escolher a janela | **= número de slots**; se o usuário quiser mais, o editor avisa ("8 copos em 4 toques: 2 por lembrete") |
| Quiet hours vencem a janela do hábito? | **Sim, sempre** |
| Toque no cartão com meta > 1 | **+1**; "Concluir" continua na notificação |
| Widget e atalhos | **Fase 9**, não pré-requisito |

# Parte A — General, criação de tarefa e navegação

## A.0. O que já mudou desde as partes 1 e 3 (para não auditar duas vezes)

O código andou depois daquelas partes. Antes dos itens novos, o status do que já foi resolvido:

| Item antigo | Status | Evidência |
| --- | --- | --- |
| Parte 1 §1 — salvar reescrevia o horário para 09:00 | **resolvido** | não existe mais `dueId`/`dueChoice` no `ui/`; o rascunho guarda o instante exato (`ui/TaskDraft.kt:19`) e o chip só escreve uma vez (`Tasks.kt:415-425`) |
| Parte 1 §2 — sem seletor de data e hora | **resolvido** | `DateTimeSheet` em `Tasks.kt:479-485`; botão "Escolher data exata" em `:434` |
| Parte 1 §3 — som, intervalo e tentativas eram campos mortos | **resolvido** | `AdjustControls` (`ui/ReminderContract.kt:116-150`) atrás de "Ajustar" (`Tasks.kt:546`), escrito no rascunho (`TaskDraft.kt:21-25`) |
| Parte 3 — a tela nunca escrevia som/tentativas/intervalo | **resolvido** | mesmo caminho acima; o usuário confirmou ("acabei de ver que já tem") |
| Parte 1 §6 — commit misto (lembrete gravava na hora) | **resolvido** | tudo passa pelo `TaskDraft` e sai no Salvar (`Tasks.kt:500-503`) |

O que **continua** valendo dos itens antigos: a redundância de data (A.3), a estimativa sem estado "indefinido" (A.2), e a descrição do lembrete ainda depender de adjetivo em alguns pontos.

## A.1. P1 — "Suas tarefas": três coisas disputando a mesma linha

O cabeçalho é `SectionHeader(título, subtítulo) { dois TextButton }` (`Home.kt:320-325`). O componente é um `Row` com uma coluna de peso 1 e o slot `trailing` colado à direita (`ui/Components.kt:152-160`). Nessa linha cabem, competindo pelos mesmos ~328 dp de um telefone de 360 dp:

| Peça | Texto real (pt-BR) | Largura aproximada |
| --- | --- | --- |
| Eyebrow | `SUAS TAREFAS` (maiúsculas, com letter-spacing) | ~120 dp |
| Subtítulo | `3 abertas, as mais próximas primeiro` (`strings_screens.xml:23-27`) | ~250 dp |
| Botão 1 | `Temporizador de foco aberto` (`strings_more.xml:914`) | ~200 dp |
| Botão 2 | `Todas` (`strings_screens.xml:28`) | ~70 dp |

Resultado: a coluna encolhe para menos de 60 dp no pior caso, e tanto o eyebrow quanto o subtítulo quebram em 2–4 linhas — exatamente o que o usuário viu. O bloco também fica desalinhado em relação aos outros, que não têm `trailing`, e o `verticalAlignment = Alignment.Bottom` prende os botões ao pé de um texto de quatro linhas.

Duas causas somadas, e a segunda é a que ninguém suspeita:

1. **O slot foi usado para duas ações de naturezas diferentes** — um modo ("abrir o foco") e uma saída de lista ("todas") — com o mesmo peso visual de um texto que já é longo.
2. **A string pt-BR do botão está errada.** O inglês é `Open focus timer` (`values/strings_more.xml:899`), um verbo. A tradução virou `Temporizador de foco aberto`, um substantivo de 27 caracteres — o dobro do inglês. Ela é, sozinha, o maior item da linha.

O mesmo padrão já está armado em "Precisa de você" (`Home.kt:256-259`), que soma subtítulo + botão "Caixa de entrada", e em qualquer outro `SectionHeader` com `trailing`: **o slot é o lugar onde a linha estoura**. Não é um caso isolado da General.

Direção aprovada (não implementada):

- Cabeçalho só com título e contagem (`Suas tarefas · 3`), contagem como pill/chip no fim da linha do título, sem subtítulo de frase inteira.
- Ações num único `MoreVert` com "Abrir foco" e "Ver todas" (**decidido**: menu, não linha própria).
- Corrigir `home_open_focus` para um verbo em todos os locales ("Abrir foco", "Abrir modo foco") — é uma correção de tradução que muda o layout sozinha.
- Se o padrão for mantido, `SectionHeader` precisa de um limite: `trailing` com no máximo um item, e o texto do botão com `maxLines = 1`. Hoje o componente não impõe nada disso.

**Decidido:** título + contagem na linha, menu `MoreVert` com as duas ações, e `home_open_focus` corrigido para "Abrir foco" nos 55 locales.

## A.2. P1 — Estimativa que só sobe (não volta para zero nem para "indefinido")

`estimateStep` (`ui/TaskPresentation.kt:127-141`) tem piso fixo: `ESTIMATE_MIN = 5`. Com o campo vazio, qualquer toque — inclusive no **menos** — devolve 5 (`:135`); descendo, para em 5 (`:140`). A tela desenha `—` quando é nulo e o número quando existe (`Tasks.kt:445`), mas não há caminho de volta ao `—`.

O dado suporta o que a tela não oferece:

- `TaskRow.estimateMin` é `Int?` (`data/Db.kt:96`), e as ferramentas do agente limpam com `0` ou omitindo (`tools/TaskTools.kt:107` "0 clears it", `:143`).
- `TaskDraft.applyTo`/`toNewRow` reaplicam `coerceIn(5, 480)` (`ui/TaskDraft.kt:44,63`), então um rascunho nulo continua nulo — mas um valor 0 vindo de qualquer lugar vira 5, e um 1–4 existente é elevado a 5 ao salvar, sem aviso.

Efeito: o botão de menos no piso é um controle que não faz nada (mesmo defeito do foco, parte 2 §11), e quem tocou em "+" por engano não tem como desfazer sem apagar a tarefa. Não existe "sem estimativa" na tela, embora seja o estado padrão de toda tarefa nova (`TaskDraft.kt:26`).

Direção aprovada (não implementada): o menos no piso leva a `null` (mostra `—`/`Indefinido`), ou um chip `Sem estimativa` ao lado do número — o mesmo padrão que dificuldade já usa com "nenhum" + `AllInclusive` (`Tasks.kt:451-454`). Mostrar a unidade ("25 min") resolve a dúvida do que é o número. **Decidido:** `null` no piso, mostrando `—`; sem chip extra.

## A.3. P1 — Data: três controles para um campo só

O bloco em `Tasks.kt:413-437`, na ordem em que aparece:

1. Quatro chips — `Hoje`, `Amanhã`, `Este fim de semana`, `Semana que vem` — que escrevem `09:00` do dia escolhido (`chipInstant`, `:489-498`).
2. `Sem data` (`TextButton`, `:426-429`), que só existe quando já há data, no meio do caminho.
3. Eyebrow `QUANDO` + a data por extenso (`dueLabel`) + `Escolher data exata` (`:431-437`), que abre o `DateTimeSheet`.

Os três são o mesmo campo (`dueAt`), empilhados em ~150 dp, e nenhum deles é a "fonte da verdade" visual:

- **Nenhum chip fica marcado.** `ChoiceChips(..., selected = "")` (`:416-425`) — o valor selecionado é uma string vazia fixa. Como um instante nunca é convertido de volta em preset (decisão correta, comentário em `:413-414`), o chip é um comando de disparo único: toca, o chip "desmarca", e o usuário precisa ler a linha de baixo para saber o que escolheu. A intenção de "seleção" (`FilterChip` com `selected`, `Sheets.kt:344-356`) é desperdiçada.
- **O eyebrow `QUANDO` existe só para o texto que o chip já produziu**, e a linha duplica a informação do chip, porque os presets nunca aparecem nela.
- **As horas continuam invisíveis**: os quatro chips gravam 09:00; "fim de semana" é o próximo sábado 09:00; "semana que vem" é **o mesmo dia da semana em +7 dias** 09:00 (`:495`), não a segunda — a parte 1 dizia segunda e isso mudou. "Hoje" às 09:00 pode nascer no passado, se forem 15h.
- **A ordem dos controles é ilógica**: presets → limpar → ler o resultado → escolher exato. O limpar fica antes do valor que ele limpa.

Direção aprovada (não implementada): um controle só. Duas formas eram aceitáveis — **decidida a primeira**:

- **Uma linha "Quando"** (valor + chevron) que abre uma folha com `Hoje / Amanhã / Este fim de semana / Semana que vem / Outra data… / Sem data`, com o item atual marcado de verdade e a hora exata dentro da folha. O usuário vê uma coisa, escolhe uma coisa.
- **Chips como seleção real**: manter os chips, remover o eyebrow e a linha `QUANDO`, marcar o preset quando o instante cair exatamente no preset, e adicionar um chip `Outra data…` que abre o `DateTimeSheet`. Custa uma regra nova de "qual preset este instante representa", mas mantém o acesso rápido.

Em qualquer das duas, dizer a hora no chip ou no resumo ("Amanhã, 09:00") — hoje o `dueLabel` esconde 09:00 (parte 1 §8), então o valor real do preset nunca aparece.

## A.4. P2 — "Início" → "Geral", e a identidade da tela

O rótulo vem de `home_tab_home`, usado na gaveta em `ui/AppUi.kt:176`. Ele existe em **55 arquivos** de locale; `values` diz `Home` (`strings_screens.xml:67`) e `values-pt-rBR`/`values-pt-rPT` dizem `Início` (`:70`).

O nome já está resolvido no discurso: a parte 2 deste documento chama a tela de **General** e explica por quê (`:118-121`) — o app abre no chat (`NavHost(startDestination = ChatRoute)`), então essa tela não é uma home screen. O que falta é o rótulo acompanhar.

Junto do nome, três decisões que precisam ser tomadas na mesma passada:

- **Ela é destino de raiz ou página do chat?** A tela é um item da gaveta, mas desenha seta de voltar (`Home.kt:194-197`) e o retorno cai no chat (`MainActivity.kt:845`). Se é destino de raiz, a seta sobra; se é página, ela não deveria competir com a gaveta.
- **Rota e arquivo ficam como estão** (`"home"`, `Home.kt`) para não quebrar busca no código — só o rótulo muda, como a parte 2 já fez na nomenclatura.
- **Tradução**: 55 locales × `Geral/Overview`. Não é um `sed` cego: "Visão geral", "Resumo", "Overview", "Übersicht" e "Panorama" cabem melhor que traduções literais de "general" em várias línguas.

## A.5. P2 — Repaginação da General: o que a tela é hoje

Oito blocos, em duas colunas só em tablet (`Home.kt:372-378`), 14 dp de espaço entre eles:

| # | Bloco | Conteúdo | Evidência |
| --- | --- | --- | --- |
| 1 | Cabeçalho | seta, data (dia da semana), saudação, ajustes | `:194-203` |
| 2 | Cartão do agente | avatar + "agora", objetivo em foco + barra, helpers rodando, ligar, navegador | `:206-248` |
| 3 | Cartões fixados | cards ao vivo do usuário | `:250-253` |
| 4 | Precisa de você | até 5 cartões + contagem + "ver todos" | `:254-296` |
| 5 | Dia de hoje | timeline do plano **ou** próximo compromisso | `:297-304` |
| 6 | Banner de foco | só quando o modo de uma etapa está ligado | `:307-319` |
| 7 | Suas tarefas | até 3 to-dos + "mais N" | `:320-348` |
| 8 | Última resposta | a última fala do agente, cortada em 4 linhas | `:349-370` |

O que justifica a queixa de "não está clean / não é funcional":

- **O cabeçalho tem quatro alvos e um deles é inútil** (a seta de voltar num item de gaveta). Data em `dd MMMM` maiúsculo compete com a saudação, que já diz o período do dia — "QUINTA-FEIRA, 27 DE NOVEMBRO" + "Boa tarde" é a mesma informação duas vezes.
- **O cartão do agente é o maior bloco e o mais misturado**: status, objetivo, progresso, helpers, chamada e navegador no mesmo retângulo (`:206-248`). É o herói da tela sem ser o herói da tarefa do usuário.
- **O bloco do dia é o único que muda de forma**: timeline quando há plano, compromisso quando não há. E o compromisso é clicável com `onNextCommitment = { }` (`MainActivity.kt:842`) — **o cartão não faz nada**. O estado vazio, por sua vez, oferece "Planejar meu dia".
- **A tela não cria nada.** `HomeActions` (`Home.kt:96-127`) tem `onChat`, `onTasks`, `onFocus`, mas nenhuma entrada de captura: para anotar uma tarefa é preciso sair da General. A tela que deveria ser o começo do dia não aceita a primeira coisa que o dia pede.
- **Não há resumo de objetivos, hábitos, pessoas ou mini-apps** — `HomeState` carrega `routines`, `notifications24h`, `miniApps` e `people` (`:70-83`) e a tela **não desenha nenhum deles**; `people` só aparece na declaração (busca por `s.people` no arquivo: uma ocorrência, o campo). Dado buscado no banco, passado por parâmetro e jogado fora.
- **Cinco cartões de necessidade antes das tarefas** fazem a lista de to-dos começar depois de uma rolagem inteira; `focusNextOnly` reduz tudo a um item, mas não há como ligar o modo a partir da própria tela.

Direção aprovada (não implementada) — uma passada de design, não um remendo:

- **Cabeçalho**: data curta ("qui, 27 nov") + saudação + ajustes; sem seta se a tela virar raiz.
- **Linha de status do agente**, não cartão-herói: avatar pequeno, uma linha do que ele está fazendo, botão de ligar. Objetivo em foco vira uma faixa própria, com progresso e um toque para abrir.
- **"Agora"**: o bloco do dia sobe para logo depois do status — próximo compromisso ou timeline, com o card realmente clicável (`onNextCommitment` hoje é vazio) e o plano a um toque.
- **Precisa de você**: no máximo 2 + "mais N" (já existe o mecanismo de contagem, `:261-276`); o resto atrás do contador.
- **Suas tarefas**: cabeçalho de uma linha (A.1), 3 itens, "mais N".
- **Captura rápida**: um botão fixo (ou campo) na General que abre a criação já existente (`AddTaskSheet`) ou manda uma linha ao agente — a tela passa a servir para começar, não só para olhar.
- **Uma faixa de "seu dia em números"** com o que já existe no banco: tarefas abertas/atrasadas, hábitos de hoje, próximo lembrete. É o "mais interessante para o usuário" sem inventar feature nova. (B.9 detalha a parte de hábitos.)
- **Cartões fixados e mini-apps** só quando o usuário fixou algo; hoje `miniApps` nem é desenhado.
- **Ritmo visual**: um acento por bloco (hoje `primaryContainer` no agente e `tertiaryContainer` nas necessidades convivem), eyebrow + contagem no lugar de subtítulo + botões, e os 14 dp de intervalo viram uma grade consistente de 8 dp.

## A.6. P3 — Achados menores da mesma passada

- "Abrir foco" e o temporizador de foco usam a mesma palavra para dois conceitos (já na parte 2 §15); o botão do cabeçalho e o banner de foco (`:307-319`) brigam pelo mesmo vocabulário.
- `greeting()` e o eyebrow da data usam `ZonedDateTime.now()` (`:199`, `:450`), enquanto o resto da tela usa `s.now` — previews e testes não conseguem fixar a data do cabeçalho.
- A contagem de tarefas usa plural (`home_todos_open`) mas o botão ao lado diz só "Todas" — duas escalas de informação na mesma linha.
- O "mais N" (`home_more`, `:345`) e o "N abertas" do subtítulo podem dizer números diferentes: um conta as visíveis, o outro o total de `myTodos` — vale unificar a fonte da contagem.

---

# Parte B — Hábitos

## B.1. Como o sistema de hábitos é hoje

| Peça | Onde | O que faz |
| --- | --- | --- |
| Modelo | `data/Db.kt:158-175` | `HabitRow`: `title`, `frequency` (daily/weekly/times_per_week), `daysOfWeek`, `perWeek`, **`preferredTime` (um HH:mm)**, `reminderIntensity` |
| Check-in | `data/Db.kt:177-188` | `HabitCheckinRow`: índice único `(habitId, date)`, `state` done/partial/paused/not_applicable |
| Regras do dia | `habits/HabitPlan.kt:25-28` | `applies()` olha só o padrão de dias; hora e janela não entram |
| Alarme | `triggers/HabitReminders.kt:27-34` | "One exact alarm per active habit, at its own preferred time" |
| Re-arme | `HabitReminders.kt:109-123` | `nextAt()` varre até 366 dias e devolve **o próximo dia** naquele horário |
| Toque | `HabitReminders.kt:50-72` | `fire()` re-arma amanhã **antes** de postar; se já respondeu hoje, não posta |
| Notificação | `HabitReminders.kt:125-165` | id fixo por hábito (`350_000 + id`), `onlyAlertOnce(true)` (:157), 4 ações (:159-162) |
| Soneca | `HabitReminders.kt:94-103` | prefs `snooze_date_$habitId` — **um** valor por hábito |
| Editor | `ui/screens/Habits.kt:329-441` | frequência, dias/vezes, **um** horário, intensidade |
| Tela do dia | `ui/screens/Habits.kt:169-204` | cartão com toggle done/undo; subtítulo `scheduleLabel · preferredTime` |
| Agente | `tools/HabitTools.kt:20-47`, `:88-122` | `habit_add`/`habit_update` só aceitam `preferred_time` e `intensity` |
| Testes | `HabitPlanTest`, `HabitReminderFlowTest`, `HabitsBehaviourTest`, `HabitTimeTest`, `HabitToolsTest`, `HabitShotsTest` | já cobrem o comportamento atual, incluindo o alarme |

### O que já existe e dá para reaproveitar

- **Quiet hours** de verdade: `QuietHours(start = 23:00, end = 07:00)` em `triggers/Proactive.kt:22`, com tela e preferência. Uma cadência de 15 toques/dia precisa passar por aí.
- **Alarme exato** com uma ação por hábito (`ExactAlarms.ACTION_HABIT`), já com permissão tratada.
- **Seletor só de hora**: `TimeSheet` em `ui/screens/ReliabilityQuietHours.kt:202-217` — hoje `private`, e é exatamente o controle que falta no editor de hábito.
- **Escalonamento de lembrete** de tarefa (`ReminderEscalation.rule`, `triggers/Reminders.kt:79`) com tentativas e intervalo: a ideia de "repetir até responder" já está resolvida para tarefas, não para hábitos.
- **Canais por intensidade** (`Channels.habit`, `HabitReminders.kt:148`), com `gentle/normal/insistent/none`.

## B.2. As três lacunas do caso "beber água"

### B.2.1 Janela + intervalo (o pedido literal)

Não há campo para início/fim de janela nem para cadência. `preferredTime` é um instante; `nextAt()` só sabe pular para o dia seguinte (`HabitReminders.kt:116-121`). Um hábito de água fica com **um** toque às 08:00 e nenhum até amanhã.

### B.2.2 Quantidade (a lacuna que o pedido revela)

"Beber água" não é um sim/não: são 8 copos. O banco permite **um** check-in por dia (`@Index(value = ["habitId","date"], unique = true)`, `Db.kt:178`) com estados fixos — não há contador. Consequência prática: ao beber o primeiro copo, o usuário marca "done", a cadência para, e o app considera o dia cumprido. A parte que interessa (o 2º ao 8º copo) desaparece.

Isso não é detalhe de implementação: muda a pergunta que a tela faz. Hoje ela pergunta "fez?"; para água precisa perguntar "quantos?".

### B.2.3 Continuidade depois da primeira resposta

`ack()` cancela o alarme e arma o dia seguinte (`HabitReminders.kt:87-91`). Para hábito binário está certo. Para meta 8, qualquer resposta encerra o dia. Mesmo `partial` encerra.

## B.3. Modelo proposto (compatível com o que existe)

Campos novos em `HabitRow`, todos com default que reproduz o comportamento atual:

```kotlin
// data/Db.kt — HabitRow
val preferredTime: String = "08:00", // já existe: horário único OU início da janela
val windowEnd: String = "",          // "22:00"; vazio = sem janela (hoje)
val everyMin: Int = 0,               // 0 = um toque; 60/120/… = cadência dentro da janela
val dailyTarget: Int = 1,            // 1 = binário (hoje); 8 = oito copos
val unit: String = "",               // "copos", "páginas"; vazio = sem unidade
val maxPerDay: Int = 0,              // 0 = derivar da janela; teto de segurança
```

Check-in ganha contador, mantendo o índice único:

```kotlin
// HabitCheckinRow
val count: Int = 0, // done/partial passam a ser derivados: count >= target → done
```

Regra de compatibilidade, que precisa ser explícita no código e no teste:

- `windowEnd == "" && everyMin == 0 && dailyTarget == 1` → **exatamente** o comportamento de hoje, inclusive `state` gravado como está.
- Migração Room: colunas com default, sem reescrever histórico; `count` de check-ins antigos = 1 quando `state == "done"`, 0 caso contrário.
- `HabitPlan.applies()` continua sendo só o padrão de dias; janela entra no cálculo de **slot**, não em `applies` (senão `rate` e streak mudam de significado).

### Decisões de produto (aprovadas)

| Pergunta | Recomendação | Por quê |
| --- | --- | --- |
| Hábito é meta diária ou lembrete recorrente? | **Os dois, num campo só**: `dailyTarget` diz a meta; `everyMin` diz a cadência | evita dois tipos de hábito na UI e no agente |
| Quiet hours vencem a janela? | **Sim**, sempre, exceto se existir "urgente" (não existe para hábito) | 22:00–07:00 é o default do app; furar isso quebra a confiança |
| Toque no cartão: +1 ou concluir? | **+1** quando `dailyTarget > 1`; concluir/desfazer quando `= 1` | é o gesto que o usuário repete 8 vezes |
| Meta pode ser maior que os slots da janela? | **Sim, mas avisar** ("8 copos em 4 toques: 2 por lembrete") | não bloquear o usuário por matemática |
| Meta sugerida | **= número de slots** da janela | 08–22 a cada 2h = 8 toques = 8 copos; sai de graça |

## B.4. Agendamento proposto

### B.4.1 Slots, não dias

Substituir `nextAt()` por um cálculo de próximo **slot**:

```
slots(habit, date) = preferredTime + k * everyMin, enquanto <= windowEnd
próximo = primeiro slot > now, na data aplicável, que:
  - não esteja em quiet hours
  - não tenha a meta atingida
  - o dia não esteja respondido como paused/not_applicable
```

- Um alarme por hábito continua valendo: o slot seguinte usa o **mesmo** request code (`ACTION_HABIT`, `habit.id`). Não precisa de N alarmes.
- `fire()` muda de ordem: hoje ele arma amanhã antes de postar (`HabitReminders.kt:67`). Na janela, deve armar **o próximo slot de hoje**; só quando não houver mais slot (ou meta atingida) arma o primeiro de amanhã.
- Fim de janela é inclusivo: 08:00–22:00 a cada 1h = 08, 09, …, 22 (15 toques). A cada 2h = 8. A cada 4h = 4.
- `maxPerDay` como teto: 0 = derivado; valor explícito protege contra janela de 18h a cada 30min (36 toques).

### B.4.2 Estado do dia por slot

- **+1** (copo): grava `count+1`; se `count+1 >= target` → `done` e cancela a cadência; senão `partial` e **mantém** o próximo slot.
- **Concluir**: `count = target`, `done`, cancela o resto do dia.
- **Pular/Pausar**: `not_applicable`/`paused`, cancela o dia — igual a hoje.
- **Adiar 30 min**: soneca local; precisa deixar de ser um único `snooze_date_$habitId` e virar `snooze_at_$habitId` (timestamp do próximo toque), senão duas sonecas no mesmo dia se sobrescrevem.
- **Silenciar hoje** (novo): `silenced_date_$habitId`; não apaga o check-in, só para os toques do dia.

### B.4.3 Anti-fadiga (o que impede o recurso de virar spam)

O app já tem princípio explícito de copy que não cobra (`HabitDetailSheet`, "never a scolding"). Cadência precisa do mesmo cuidado:

1. **Contagem visível antes de salvar**: "isso são 15 lembretes por dia" no editor. Surpresa é o que gera desinstalação.
2. **Progresso no texto**: "Água — 3 de 8" em vez de "É hora.".
3. **Ignorou duas vezes seguidas → dobra o intervalo** (1h → 2h → 4h) até o fim da janela; volta ao normal amanhã. Reaproveita a lógica de tentativas que `Reminders.kt` já tem.
4. **Um cartão vivo por hábito**, não 15 notificações empilhadas (mesmo `notificationId`); `setOnlyAlertOnce` deixa de ser `true` para cadência — ver B.5.1.
5. **Nunca tocar em quiet hours**, nem "insistente".

## B.5. Armadilhas técnicas (verificadas no código)

1. **`setOnlyAlertOnce(true)` + id fixo** (`HabitReminders.kt:157`): re-postar o mesmo id **não volta a tocar**. Para cadência, ou o replay usa `onlyAlertOnce = false`, ou cada slot tem id próprio e o cartão é agrupado. Sem isso, o recurso "funciona" no teste e é silencioso no aparelho.
2. **`nextAt` não conhece a meta**: hoje ele não consulta check-ins. Precisa receber a contagem do dia, senão continua armando toque depois de 8/8.
3. **`fire()` re-arma amanhã antes de postar** (`:67`): inverter a ordem sem cuidado cria dia sem toque quando o app é morto no meio.
4. **Soneca é um valor só** (`snooze_date_$habitId`, `:99-100`): com vários toques/dia, vira timestamp e ganha chave própria.
5. **Índice único `(habitId, date)`** (`Db.kt:178`): o contador tem que ser `UPDATE`, não um segundo check-in; `upsertCheckin` já substitui, então `count` precisa ser lido antes de gravar.
6. **`preferredTime` como texto** ordena a lista do dia (`Habits.kt:93`): com janela, ordenar pelo **próximo slot**, não pelo início.
7. **DST**: `nextAt` já trabalha em `LocalDate`/`LocalTime`; slot precisa do mesmo cuidado (nunca somar milissegundos).
8. **55 locales**: 6–10 strings novas (`janela`, `a cada`, `meta`, `unidade`, `silenciar hoje`, `X de Y`), e o checker de tradução roda no teste.
9. **Paridade com o agente**: `habit_add`/`habit_update` precisam dos campos novos, senão o agente cria hábito que a tela não consegue editar sem perder a janela (`HabitTools.kt:38-42` monta `HabitRow` campo a campo).
10. **Teto de alarmes**: 20 hábitos × 15 slots não é 300 alarmes (é um por hábito), mas é 300 posts/dia; o teto `maxPerDay` e a dobra de intervalo existem por isso.

## B.6. Notificação proposta

Hoje: título = hábito, texto = `habit_due` "É hora." (`values/strings_screens.xml:433`), ações Concluir / Pular / Pausar / Adiar (`HabitReminders.kt:159-162`).

Proposta para hábito com meta:

```
Água                                  3 de 8 · 750 ml
[+1 copo]  [Concluir]  [Silenciar hoje]  [Adiar 30 min]
```

- Título com progresso; barra de progresso (`setProgress`) quando `dailyTarget > 1`.
- A primeira ação é a que o usuário repete; "Concluir" existe para quem bebeu tudo de uma vez.
- "Silenciar hoje" no lugar de "Pausar" para o caso da cadência (pausar é semântica de dia, silenciar é de hoje).
- Texto por hábito: `unit` + meta ("8 copos") — `habit_due` genérico some para hábitos com meta.
- Sem "urgente": hábito nunca fura DND. Se o usuário quiser, é uma tarefa, não um hábito.

## B.7. Tela proposta

### B.7.1 Editor (`HabitEditor`, `Habits.kt:329-441`)

Hoje: título → frequência → dias/vezes → **um** horário → intensidade. Proposta, mantendo a ordem e o vocabulário:

1. **Título** (igual).
2. **Frequência** (igual: diário, dias fixos, vezes por semana).
3. **Meta do dia** — novo, antes do lembrete:
   `[1x] [2x] [3x] [5x] [8x] [outro]` + campo de unidade ("copos"). Com `1x`, o resto da tela é idêntico a hoje.
   Quando a janela já estiver escolhida, mostrar "sugerido: 8 (um por lembrete)".
4. **Como lembrar** — três modos, um controle só (não três blocos):
   - `Uma vez` → seletor **só de hora** (reusar `TimeSheet`, hoje `private` em `ReliabilityQuietHours.kt:204`);
   - `Em uma janela` → `De [08:00] até [22:00]`, `a cada [30 min | 1h | 2h | 3h | 4h]`;
   - `Sem lembrete` → intensidade `none` (hoje é um chip separado, o que duplica a decisão).
5. **Prévia em uma linha**, sempre visível: `Hoje: 08:00–22:00, a cada 2h · 8 lembretes · meta 8 copos`.
6. **Intensidade** (igual), com a prévia do `ReminderContract.summary` que já existe (`Habits.kt:435-439`).

Ganho colateral: o `DateTimeSheet` que o editor usa hoje (`Habits.kt:411-419`) **pede uma data e joga fora** — só a hora é aproveitada. É um seletor de data para escolher "08:00", o mesmo defeito de redundância apontado em A.3 para tarefas.

### B.7.2 Cartão do dia (`TodayCard`, `Habits.kt:169-204`)

- `dailyTarget > 1`: anel/segmentos de progresso (3 de 8), toque = **+1**, toque longo = desfazer, "..." abre detalhe. Hoje o cartão inteiro alterna done/undo (`:180`) e o "..." é o único caminho para o detalhe.
- Subtítulo: `08:00–22:00 · a cada 2h · 3 de 8` em vez de `scheduleLabel · preferredTime` (`:187`).
- Com meta atingida, o cartão fica na lista, no fim, como "feito" — sumir com o que foi feito é o que faz o usuário achar que perdeu o registro.

### B.7.3 Estado vazio e primeira vez

Hoje: uma linha cinza "Nenhum hábito ainda" (`habits_empty`). Proposta: três modelos prontos que já abrem o editor preenchido — **Beber água** (08–22, 2h, 8 copos), **Caminhada** (1x, 18:00), **Ler 10 páginas** (1x, 21:00). É o caminho mais curto entre "quero criar" e "criei", e resolve o caso do usuário sem formulário.

### B.7.4 Detalhe (`HabitDetailSheet`)

- Histórico hoje mostra `date.toString()` cru ("2026-11-25", `Habits.kt:320`): trocar por "ontem · terça" e agrupar por semana.
- Para meta, o histórico precisa mostrar `3 de 8`, não `parcial` — "parcial" não diz nada quando a meta é 8.

## B.8. Paridade com o agente

`habit_add` (`HabitTools.kt:20-47`) e `habit_update` (`:88-122`) montam `HabitRow` campo a campo. Com os campos novos:

- aceitar `window_end`, `every_min`, `daily_target`, `unit`, `max_per_day`;
- validar: `every_min in 0..720`, `window_end` depois do início (ou vazio), `daily_target >= 1`;
- `habit_list` (`:54-62`) devolve os campos novos, senão o agente "não vê" a janela que a tela mostra;
- descrição da tool precisa dizer a diferença: água = `daily_target 8`, `every_min 120`.

Sem isso, o agente cria "Beber água às 08:00, normal" e o usuário não entende por que só tocou uma vez.

## B.9. Onde os hábitos aparecem hoje (e por que quase não aparecem)

`HomeState` não tem campo de hábitos (A.5), então o dia do usuário é invisível na General até a notificação tocar. Na gaveta, hábitos são o único destino "do dia" sem contagem (`AppUi.kt:178`), enquanto tarefas e rotinas mostram badge (`:177`, `:180`).

Direção aprovada: a faixa "seu dia em números" da General (A.5) inclui hábitos — 3–5 anéis de progresso, com o "3 de 8" da água. É o único lugar onde marcar um copo custa um toque a partir da tela inicial.

---

# Parte C — Sugestões gerais de UX (aprovadas)

Ordenadas por ganho sobre esforço. As três primeiras conversam com A.5; nenhuma repete o que já está em `docs/ui-ux-audit.md`. **As 10 foram aprovadas em 27/11/2026, sem cortes e sem reordenação.**

1. **Hábitos existem no Geral?** Hoje não (B.9). A faixa "hoje" com anéis resolve e é o lugar natural do "3 de 8".
2. **Badge de hábito na gaveta** (`AppUi.kt:178`): tarefas e rotinas têm contagem; hábitos não. Uma linha de código evita abrir a tela para descobrir.
3. **Gaveta é uma lista plana de 9 itens.** Agrupar em **Seu dia** (chat, geral, tarefas, hábitos) e **Agente** (memória, rotinas, navegador, conexões) reduz a varredura e explica o produto. Configurações fica no rodapé.
4. **Hábito vs. rotina não é explicado em lugar nenhum.** Dois itens vizinhos, ícones parecidos (`Loop` e `Schedule`), nomes que o usuário não distingue. Uma linha de descrição na gaveta (ou no estado vazio das duas telas) evita criar rotina achando que é hábito.
5. **Estados vazios são becos sem saída**: "Nenhum hábito ainda", "Nada hoje", "—" no histórico. Nenhum tem ação. Modelos prontos (B.7.3) e um botão "Criar o primeiro" mudam a primeira impressão sem tocar no fluxo principal.
6. **Subtítulo "Small things"** (`habits_sub`, `values/strings_screens.xml:438`) não informa. A tela já sabe o número: "Hoje: 3 de 5" é subtítulo melhor que um slogan.
7. **Sem widget nem atalho.** Não existe `AppWidgetProvider`/`GlanceAppWidget` no app (busca no código: zero ocorrências). Hábito é o caso clássico de widget 2x1 ("Hoje: 3 de 8, toque para +1") e de tile de configurações rápidas. É o único jeito de marcar água sem abrir o app em 4 toques.
8. **Tela e notificação não têm as mesmas ações.** A notificação oferece Pular/Pausar/Adiar (`HabitReminders.kt:159-162`); a tela só marca/desmarca. Quem ignora a notificação e abre o app não consegue fazer o que faria na notificação.
9. **Mistura de seletores.** O app já tem `TimeSheet` só-hora, `DateTimeSheet` (data+hora) e chips de presets; cada tela escolhe um. Padronizar ("só hora" para hora, "data+hora" só quando a data importa) evita o caso do editor de hábito que pede data para guardar hora (B.7.1) e o do A.3.
10. **Sem feedback de sequência.** Streak existe em `HabitPlan` (`dayStreak`, `weekStreak`, `HabitPlan.kt:59-87`) e **não é desenhado em lugar nenhum** — a tela mostra "3 de 7 nesta semana" e uma taxa em %. Um "12 dias" no cartão é o retorno emocional que faz hábito pegar, e o dado já está calculado.

---

# Parte E — Telas de criação: o mesmo defeito em três telas

## E.0. De onde veio esta parte

Pedido feito no mesmo dia, depois da aprovação de A–D: *"a tela de criar uma tarefa manualmente é poluída… notas poderia ser uma parada opcional, com um maisinho para abrir o campo… o problema não é ter muitas funcionalidades, é apresentar coisas de maneira redundante, como o problema da data, ou colocar tudo de uma vez para o usuário preencher, sendo que tem coisas que são completamente opcionais."*

Método igual ao resto do arquivo: leitura de código, **nenhuma correção aplicada**. Decisão registrada no mesmo dia: **formato A** (Notas e "Mais opções" recolhidos) e **só registrar na auditoria** — nenhum código alterado.

> Esta parte vem antes da Parte D de propósito: D é a fila de trabalho, e o arquivo termina nela. As duas fases novas da E estão marcadas como 3b e 5b naquela tabela.

## E.1. O que a folha de criar tarefa mostra hoje

`AddTaskSheet` (`ui/screens/Tasks.kt:600-627`) desenha `TaskDraftFields` (`:401-499`), sempre na mesma ordem:

| # | Bloco | Obrigatório? | Onde |
| --- | --- | --- | --- |
| 1 | "O que precisa ser feito" (título grande) | **sim** | `:417-421` |
| 2 | Notas — caixa de 2 linhas, **sempre aberta** | não | `:423` |
| 3 | 4 chips de data (Hoje / Amanhã / Fim de semana / Semana que vem) | não | `:428-437` |
| 4 | "Sem data" (só existe quando já há data) | não | `:438-441` |
| 5 | `QUANDO` + a data por extenso + "Escolher data exata" | não | `:443-449` |
| 6 | Estimativa (− 25 +), sem unidade no número | não | `:452-461` |
| 7 | Dificuldade (4 chips) | não | `:463-466` |
| 8 | Pré-requisito (linha + seletor) | não | `:469-488` |
| 9 | `LEMBRETE` — 3 cartões com explicação + desligar + ajustar | não | `:489`, `:516-571` |

São **8 blocos antes de qualquer data e 9 depois** — para **uma** decisão obrigatória. Os itens 3, 4 e 5 são o mesmo campo (`dueAt`) em três controles: é o A.3 visto de perto, e o item 4 fica **antes** do valor que ele limpa. O item 9 ocupa meia tela explicando um recurso que a maioria das tarefas não usa, e o item 2 é espaço morto em toda criação.

## E.2. O padrão que o app já tem — e não usa aqui

Não é preciso inventar componente. Três lugares já fazem "essencial na frente, o resto atrás de um toque":

- **Pré-requisito**: uma linha com o valor (`"Sem pré-requisito"`) e um botão que abre o seletor (`Tasks.kt:469-488`).
- **Ajustar** do lembrete: som, tentativas e intervalo moram em `AdjustSheet` (`:574-597`), abertos por um botão (`:562`), nunca inline.
- **"Começar de um modelo"**: a faixa de modelos só existe na criação, não na edição (`Routines.kt:201-210`).
- E o `+` de seção já existe como componente: `SectionRow` em `ui/screens/Person.kt:218-229` (eyebrow + `IconButton(Add)` na mesma linha).

## E.3. Formato aprovado (A) — a folha de criar tarefa

Ordem nova, de cima para baixo: **título → linha "Quando" → linha "Lembrete" → `+ Notas` → `+ Mais opções` → ação primária → "O agente faz para mim"**.

| Bloco novo | Comportamento |
| --- | --- |
| **Quando** | Uma linha (label + valor + chevron). O valor vem de `dueLabel(dueAt)`, hoje usado em `:445`. Sem data, mostra "Sem data". Abre a folha que já existe (`DateTimeSheet`, `:491-497`), agora com `Hoje / Amanhã / Este fim de semana / Semana que vem / Outra data… / Sem data` — com o item atual marcado e a hora dentro da folha. |
| **Lembrete** | Uma linha: `ReminderContract.summary(...)` (a mesma string de `:546-549`) ou "Desligado". Abre uma folha com os 3 cartões, desligar e "Ajustar" — o conteúdo de `ReminderFields` (`:516-571`) muda de lugar, não de forma. Sem data, a linha diz o que falta e leva ao "Quando" (regra que já existe em `:520-524`). |
| **+ Notas** | Recolhida: uma linha de 48 dp. Toca, o campo entra **no mesmo lugar**, com foco. Se `draft.notes` já tem texto ao abrir (edição), a linha mostra a primeira linha da nota e o campo já está aberto. |
| **+ Mais opções** | Abre inline (são controles pequenos, não seletores): estimativa, dificuldade, pré-requisito. Quando algum tem valor diferente do padrão, a linha resume: "Mais opções · 25 min · difícil". |

O que **não** muda: a ação primária dinâmica (`:608`), o "O agente faz para mim" (`:611-614`), e o rascunho — `TaskDraft` (`ui/TaskDraft.kt:15-29`), `applyTo` (`:34-48`), `toNewRow` (`:51-68`) e o `Saver` (`:87-108`) ficam intocados. **Nenhum campo do banco é criado, alterado ou escondido**: a mudança é de apresentação.

Estados que precisam de teste: título vazio (primária desligada, já é o comportamento); lembrete sem data (abre o Quando, não a folha do lembrete); editar tarefa com nota (linha aberta); editar tarefa com lembrete (linha mostra o resumo real); "Mais opções" aberto com valores padrão (não mostra resumo).

## E.4. As outras duas telas

**Hábito** (`HabitEditor`, `Habits.kt:329-441`) — seis decisões empilhadas: título, frequência, dias/vezes, **um** horário, intensidade e o resumo. O B.7.1 já propõe o conteúdo novo; o E acrescenta só a regra de apresentação: frequência e dias são **um** controle (o segundo só aparece quando a frequência o pede — o código já faz isso em `:371-392`, mas o rótulo "Dias" continua na tela), o horário vira uma linha com `TimeSheet` (só hora), e "Sem lembrete" deixa de ser um chip separado da intensidade, porque hoje ele duplica a mesma decisão (`:422-433`).

**Rotina** (`RoutineEditor`, `Routines.kt:177`) — o pior caso dos três. Ao abrir, aparecem **cinco cartões de "quando"** em três linhas de dois (diário, semanal, data exata, intervalo, e-mail; mais `nightly`/`watch` quando a rotina é desse tipo, `:216-233`), e só depois a hora. Direção: **uma linha "Quando"** com a forma escolhida, abrindo uma folha com as cinco formas e a explicação de cada uma (`routines_kind_*_sub`, `:217-221`); abaixo, só a especificação da forma escolhida. A faixa de modelos (`:201-210`) fica como está — é o caminho mais curto para criar.

**A regra que fica para o resto do app:** essencial na frente; opcional atrás de um `+`; e nunca o campo derivado (dias, hora, data exata) ao lado do campo que o gera.

## E.5. Riscos e o que se perde

- **"Sem data" vai para dentro da folha** — limpar uma data passa de um toque para dois. Aceito: hoje o controle fica antes do valor que limpa (`:438`), o que é pior.
- **Estimativa e dificuldade escondidos** podem ser usados menos. O resumo na linha do "Mais opções" mitiga (mostra o valor sem abrir).
- **Baselines de screenshot**: `TaskShotsTest` (claro e escuro) muda inteiro; é o custo real da fase.
- **Acessibilidade**: cada linha é **um** botão de 48 dp que lê o label e o valor; os `+` leem como botão com `expanded`. Hoje o mesmo conteúdo é lido como sete controles.

---

# Parte D — Ordem de implementação (aprovada)

Uma ordem só, misturando as três partes. Cada fase termina com teste verde; nada aqui foi implementado ainda. **Aprovada em 27/11/2026 como está** — é a fila de trabalho, não uma sugestão. As fases **3b** e **5b** entraram depois, com a Parte E; a numeração original foi mantida para não renumerar a fila aprovada.

| # | Entrega | Por que nesta posição | Testes |
| --- | --- | --- | --- |
| 1 | **A.1** — cabeçalho "Suas tarefas" + correção de `home_open_focus` | menor mudança, maior alívio visual | `HomeBlocksTest`, `HomeShotsTest`/Roborazzi |
| 2 | **A.4** — "Início" → "Geral" + decisão da seta | uma decisão, 55 strings | `LanguageGuardTest`, `TranslationsCheckTest` |
| 3 | **A.2 + A.3** — estimativa volta a `null`; data num controle só | mesma folha, mesma passada | `TaskPresentationTest`, `TaskDraft`, `TaskShotsTest` |
| 3b | **E.3** — folha de criar tarefa no formato A: linhas "Quando" e "Lembrete", `+ Notas`, `+ Mais opções` | mesma composable da fase 3 (`TaskDraftFields`), mesma passada | `TasksBehaviourTest`, `TaskShotsTest` (claro/escuro), teste de semântica das linhas |
| 4 | **B.0** — schema + migração + `HabitPlan.slots()`/`nextSlot()` | sem UI; base do resto | `HabitPlanTest` (slots, janela inclusiva, meta atingida, quiet hours, DST), `Schema6MigrationTest` (padrão novo) |
| 5 | **B.1** — editor: único/janela, intervalo, prévia, seletor só-hora | o pedido literal | `HabitTimeTest`, `HabitShotsTest` |
| 5b | **E.4** — editor de rotina: uma linha "Quando" no lugar de 5–7 cartões | mesmo padrão de folha, depois do editor de hábito | `RoutinesTest` (regra intacta), novo baseline Roborazzi |
| 6 | **B.2** — cadência: re-arme por slot, `onlyAlertOnce`, soneca por timestamp | o pedido literal | `HabitReminderFlowTest` (3 toques seguidos, para em 8/8, não toca em quiet hours, sobrevive a reboot) |
| 7 | **B.3** — meta + contador: +1 na tela e na notificação, progresso, "silenciar hoje" | é o que deixa "beber água" correto | `HabitsBehaviourTest` (+1, desfazer, concluir, pular), `HabitToolsTest` |
| 8 | **A.5** — repaginação da General + faixa "seu dia" com hábitos | exige desenho e screenshots claro/escuro | `HomeBlocksTest`, `TabletScreensTest`, Roborazzi |
| 9 | **B.8 + C** — agente (`habit_add/update/list`), modelos prontos, badge, gaveta agrupada, widget | polimento e paridade | `HabitToolsTest`, `MainThreadReadsTest` |

Fases 4–6 já entregam o pedido literal (janela + cada 2h). A fase 7 é o que faz "beber água" ficar correto.

## Fora de escopo

- Unificar hábitos e rotinas num modelo só (decisão de produto, não de tela).
- Lembretes adaptativos por localização/sensores.
- Sincronização de hábitos com o computador (hoje o comentário em `HabitTools.kt:19` diz que a lista é do telefone).
- Widget e tile entram na fase 9, não como pré-requisito do pedido.

## Não auditado

`wear/`, `wearproto/`, `watchface/`, `host/`, `tools/`, `scripts/`, o lado servidor de `remote/` e as telas geradas por `openui` (conteúdo vem do modelo, não do layout).
