# Auditoria de UI/UX — sessão de 07/12/2026

> **Arquivo único desta sessão.** Reúne tudo o que foi apontado hoje: (A) o calendário, (B) os botões de ação
> dentro das respostas, (C) os outros pontos de interface e experiência encontrados na varredura e (D) os gestos
> que o app complica — colar imagem, câmera, copiar, nova conversa.
> Método: leitura do código, **nenhuma correção aplicada**. Cada afirmação tem arquivo e linha.
> Branch: `main` (0.15.83). Data: 2026-12-07.
> **Estado: implementado e fechado** — as passadas frias 2–14 e a verificação final fria de 2026-12-14 fecharam os
> 33 passos do plano `docs/plans/history/ui-ux-audit-remediation-2026-12-07.md` (botões de cartão, desfazer,
> calendário, navegação, carregamento, tipo mínimo, alvos de 48 dp, formulários sobrevivendo à rotação, tradução):
> 17 critérios de aceitação, 18 regras de negócio e 5 Review Focus re-verificados, com os testes e gates nomeados na
> spec. A verificação final fechou as últimas lacunas reais (âncora da semana após a meia-noite, `LoadingState` da
> Home e do painel duplo de Memória, falha de escrita do toque sem contar turno, repetição após `sent`, undo de
> datas/presentes de pessoa, `ErrorState` da Home, teto de 30 entradas no motor do calendário e provas que não podiam
> falhar). As capturas de `ScreensTest`/`Screens360Test`/`TabletScreensTest` e as capturas do plano foram revisadas
> imagem por imagem (resumo no laudo-16). **Não há pendências abertas:** o passo 31 fica fechado pela sua **R1
> declarada** (o campo nativo `ImageTextField` não foi construído; o fallback condicional de colar imagem está no ar e
> só um IME real pode aceitá-lo). **O ciclo de passadas frias está encerrado:** o plano só reabre com defeito
> reproduzível contra a spec; resíduos de prova e fora de escopo estão em `TODO.md`. Laudo final:
> `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-16.md` (histórico: laudo-4..15 na mesma pasta). Onde
> este arquivo e o plano divergirem sobre intenção, vale este arquivo; onde este arquivo descreve um defeito ainda
> visível, o comentário no código diz o porquê.
> Complementa `docs/ui-ux-audit.md` (partes 1–3) e `docs/ui-ux-audit-2026-11-27.md` (General, tarefas,
> hábitos e telas de criação). Nada daqueles arquivos é repetido aqui.

## O que foi pedido

Nas palavras do usuário:

1. **Calendário.** "A página de calendário é uma merda" — queria algo mais parecido com o Google Calendar ou
   com o calendário da Samsung: **nos dias, um preview do que tem naquele dia**, sem precisar entrar no dia
   para saber. Isso é UX que "deixa o aplicativo uma merda, bem falho, bem ruim".
2. **Botão de resposta.** Quando a resposta traz um botão feito para ser apertado **uma única vez**, ele pode
   ser apertado de novo; e, ao ser apertado, vira só **"enviado"**, então quem volta ao chat depois não
   lembra do que aquele botão se tratava. Tem que ficar claro que **já foi apertado** e **o que era**.
3. **Outros pontos** de interface e experiência igualmente ruins, no app como um todo.
4. **Colar imagem (segunda rodada).** Tentou colar uma imagem direto no campo de texto, como faz em qualquer
   app, e o sistema respondeu que "Agent Teste não é compatível com a ação de colar imagem aqui". Quer o gesto de
   um toque, não clipe → menu → enviar: "eu não quero ter que apertar em outro botão para depois apertar em outro
   botão". Pediu, ainda, que a mesma varredura seja feita atrás de outros casos em que o app atrapalha em vez de
   facilitar — e que **nada disso seja corrigido agora**, só registrado. Ao ler o resultado, acrescentou o outro
   lado: facilitar **não** pode encher a tela de botões; a câmera perdeu o botão próprio justamente para o input
   ficar limpo, e o que se pede é equilíbrio, não mais controles.

## Veredito em três linhas

- **Calendário:** não é uma tela de consulta, é um seletor de dia com um rodapé. O dado para o preview já
  está na mão da tela (`CalendarCell.entries`), o que falta é desenhá-lo — e três defeitos de estado fazem a
  tela mentir: a seleção fica presa em hoje ao trocar de mês, o painel de baixo não diz de que dia é, e os
  rótulos estão em inglês fixo no meio de um app traduzido.
- **Botão de uma vez:** o "uma vez" só existe na memória da composição. Ao rolar a lista, fechar e reabrir o
  chat ou reiniciar o app, o botão volta a ficar clicável e a ação roda de novo; e o rótulo é substituído por
  "Sent", então o usuário perde justamente a informação de *o que* ele já mandou.
- **Gestos:** o app tem o recurso e não tem o atalho. Colar imagem, tirar foto, copiar a resposta e começar uma
  conversa custam dois ou três toques, e o caminho que o usuário já conhece (toque longo, botão direto) ou está
  ocupado por outra função ou termina num aviso de que o app não sabe fazer. O conserto não é empilhar botões: a
  caixa é a tela mais apertada do app e foi esvaziada de propósito — o atalho tem de vir do gesto, não do pixel.

---

# Parte A — Calendário

## A.0. O que a tela é hoje

`CalendarScreen` recebe só duas coisas: `tasks` e `routines` (`Calendar.kt:69-74`), e devolve duas ações:
voltar e abrir tarefa (`Calendar.kt:59-62`). A grade é derivada de novo a cada desenho por `CalendarPlan`
(`calendar/CalendarPlan.kt:27-54`), sempre com **seis semanas** (`:30-41`), para a altura não pular entre
meses. Tocar num dia só grava `selectedText` (`Calendar.kt:147`) e o painel de baixo passa a listar aquele
dia (`:154-170`). Por desenho, é uma projeção: não há tabela de eventos e nada é editável ali
(`docs/features.md:84`).

Isso está correto como modelo. O problema é o que a tela **mostra** desse modelo.

## A.1. P1 — O dia não mostra nada do que tem nele

**Sintoma.** Cada célula mostra o número do dia e, no máximo, três bolinhas de 4 dp (`Calendar.kt:229-242`).
Não há título, não há horário, não há contagem. Para saber o que é, o usuário tem de tocar no dia e ler o
painel de baixo — exatamente o que ele descreveu como o defeito principal.

**Causa.** `DayCell` recebe o `CalendarCell` inteiro e desenha só `cell.entries.isNotEmpty()` e
`cell.entries.take(3)` (`:229-232`). O conteúdo textual (`CalendarEntry.Task.task.title`,
`CalendarEntry.Routine.trigger.name`) existe e já vem ordenado por horário (`CalendarPlan.kt:95-104`), mas
nunca é usado na célula. O preview não falta por falta de dado: falta por falta de desenho.

**Custo.** O calendário só responde "tem algo nesse dia"; nunca "o quê". Para um app cuja proposta é
responder "o que tenho hoje", é a pergunta errada.

## A.2. P1 — Três marcadores é tudo o que cabe, e não há "+N"

**Sintoma.** Um dia com cinco compromissos parece idêntico a um dia com três.

**Causa.** `cell.entries.take(3)` (`Calendar.kt:232`), sem contador de excedente e sem indicação de
prioridade. O usuário não tem como saber que há mais.

**Custo.** O preview, quando existir, precisa de uma regra de transbordo ("+2") — hoje não existe nem a
regra nem o aviso.

## A.3. P1 — Cor é o único canal, e leitor de tela não vê nada

**Sintoma.** Tarefa é uma barra `primary`, rotina é `tertiary` (`Calendar.kt:238`). Não há legenda em lugar
nenhum da tela, e as duas barras têm a mesma forma e o mesmo tamanho.

**Causa.** A distinção é só `if (it is CalendarEntry.Task)` (`:238`). As barras são `Box` sem `semantics` e
sem `contentDescription`; a célula inteira é um `Column` clicável cujo único texto é o número do dia
(`:213-228`). No TalkBack, um dia com compromissos é lido como "5" — sem data, sem contagem, sem tipo.

**Custo.** Quem não distingue as duas cores perde a informação; quem usa leitor de tela perde a tela.

## A.4. P1 — O painel do dia não diz de que dia é

**Sintoma.** Abaixo da grade há uma lista, e ela não tem título, cabeçalho nem data (`:162-170`).

**Causa.** `LazyColumn` direto com `items(shown.entries)` (`:162-168`). A única pista do dia é a célula
destacada por `selected -> cs.primaryContainer` (`:209`). Quando a célula destacada não está na tela — o caso
de A.5 —, a lista perde completamente o referente.

**Custo.** A pessoa lê a lista e não sabe se é hoje, ontem ou o dia que ela tocou antes de trocar de mês.

## A.5. P1 — Trocar de mês não move a seleção (a tela se contradiz)

**Sintoma.** Abrir o calendário e avançar um mês deixa o painel de baixo mostrando **as tarefas de hoje**,
enquanto a grade mostra o mês seguinte. Nenhuma célula fica acesa.

**Causa.** A seleção é `selectedText`, que começa nulo e cai em "hoje": `selectedText?.let { … } ?:
LocalDate.now(zone)` (`Calendar.kt:89`). Os botões de mês anterior/próximo mudam só `monthText`
(`:116-134`) e não tocam em `selectedText`; `Selected` é comparado célula a célula (`:145`), e hoje não está
na grade do mês seguinte, então nada é destacado. O mesmo acontece ao voltar um mês com um dia selecionado:
a seleção fica apontando para um dia que não está mais na tela.

**Custo.** É o defeito mais grave da tela, porque não é feiúra: é conteúdo errado apresentado como se fosse
o do contexto visível. Um usuário pode concluir que não tem nada no mês seguinte.

## A.6. P2 — O rodapé tem altura de duas tarefas

**Sintoma.** A lista do dia é espremida embaixo da grade.

**Causa.** Seis linhas de célula com `aspectRatio(0.86f)` (`:215`) mais o cabeçalho de dias (`:136`) e a
barra de navegação da tela (`:110-135`). Num aparelho de 360 dp de largura, cada célula fica com ~47 dp de
largura e ~54 dp de altura; só a grade consome ~325 dp antes do painel. O `LazyColumn` do dia fica com
`fillMaxSize()` no espaço que sobra (`:162`) — duas ou três linhas num telefone comum.

**Custo.** Mesmo quando o usuário aceita tocar no dia, vê pouco. A grade é a protagonista e o conteúdo é
nota de rodapé — a hierarquia está invertida para a tarefa que a tela deveria cumprir.

## A.7. P2 — Tarefa abre, rotina não

**Sintoma.** Tocar numa tarefa do painel abre a tarefa; tocar numa rotina não faz nada.

**Causa.** `TaskLine` tem `clickable(onClick = onOpen)` (`Calendar.kt:250`); `RoutineLine` não tem `onClick`
nenhum (`:271-283`). E `CalendarActions` nem oferece um caminho para rotina (`:59-62`).

**Custo.** Duas linhas com a mesma aparência (ícone, título, subtítulo) e comportamentos diferentes. O
usuário aprende que "tocar abre" e toca na rotina; nada acontece; ele conclui que a tela travou.

## A.8. P2 — Dia vazio é beco sem saída

**Sintoma.** Tocar num dia sem nada mostra "Nothing on this day" e uma frase (`:155-160`).

**Causa.** `EmptyState` sem ação (`:156-160`). Não há "criar tarefa neste dia", "planejar este dia" nem
"trazer uma rotina". `CalendarActions` só tem `onBack` e `onOpenTask` (`:59-62`).

**Custo.** O momento em que o usuário mais quer agir (o dia está livre, quero colocar algo) é o único em que
a tela não oferece nada.

## A.9. P1 — Os rótulos da tela estão em inglês fixo

**Sintoma.** Num app em português, a tela mostra **"Calendar"**, **"Month"**, **"Week"**, **"Today"**,
**"Nothing on this day"** — mas o subtítulo do mês aparece traduzido ("dezembro de 2026"), porque vem de
`DateText.monthTitle` (`Calendar.kt:92-94`, `system/DateText.kt:46-47`). Metade da tela numa língua, metade
na outra.

**Causa.** As oito strings de calendário estão marcadas `translatable="false"` e com o texto em inglês:
`app/src/main/res/values/strings_screens.xml:135-142`. O `scripts/check-translations.py` aceita (é o
propósito da marcação), então nada acusa.

**Custo.** É o defeito mais visível para qualquer usuário não anglófono e o mais fácil de confirmar: a
mesma tela mistura dois idiomas na mesma dobra.

## A.10. P2 — Só dá para andar de mês em mês

**Sintoma.** Para chegar a dezembro do ano que vem, são doze toques na seta; não há gesto de arrastar, não há
seletor de mês/ano, não há "ir para data".

**Causa.** A navegação é só `monthText = month.minusMonths(1)`/`plusMonths(1)` (`:116-134`). O padrão da
plataforma (swipe horizontal entre meses) não existe, e não há `DatePicker` para salto.

**Custo.** A tela é de consulta, mas consultar longe custa caro. Também quebra o reflexo de swipe que o
usuário traz do calendário do sistema.

## A.11. P2 — "Hoje" congela no instante em que a tela abriu

**Sintoma.** O app aberto durante a virada do dia continua marcando o dia anterior como hoje, e as bolinhas
não se movem.

**Causa.** `val now = remember { System.currentTimeMillis() }` (`Calendar.kt:77`) é usado para montar as
células (`:85-88`), enquanto `today` é recalculado a cada recomposição (`:90`). Depois da meia-noite, o anel
de "hoje" (`:219`) e os dados da grade usam relógios diferentes.

**Custo.** Baixo na prática, mas é uma inconsistência interna que aparece em teste de virada de dia e em
aparelho que fica aberto no suporte/carregador.

## A.12. Direção recomendada (não implementada)

Três caminhos, do mais barato ao mais fiel ao que foi pedido:

1. **Preview textual na própria célula (semana) e no painel (mês).** Na visão de semana, cada célula tem
   largura suficiente para uma ou duas linhas de título; no mês, a célula tem ~47 dp e texto ali é ilegível —
   então o preview tem de ser **fora** da célula.
2. **Painel com cabeçalho de data + agenda rolável.** O painel de baixo ganha `Sexta, 5 de dezembro` e passa a
   listar **o dia selecionado e os seguintes** (agenda contínua), não só um dia. Resolve A.1, A.4 e A.6 de uma
   vez: o usuário vê o que vem sem tocar em nada, e o toque na grade só reposiciona a agenda.
3. **Grade como seletor, agenda como tela.** Junta o melhor dos dois: um "mês" compacto (sem dots, com
   contagem por dia) e uma lista agrupada por dia abaixo, no estilo do Google Calendar de telefone.

Em qualquer das três, os itens de A.3 (semântica), A.5 (sincronia), A.9 (idioma) e A.7/A.8 (ações por linha e
por dia vazio) precisam entrar junto — sem eles, o preview melhora a aparência e mantém a tela mentindo.

---

# Parte B — Botões de ação dentro das respostas

## B.0. Como funciona hoje

O agente desenha UI em OpenUI Lang; um `Button(...)` com `Action([@ToAssistant("…")])` é um botão que manda
uma mensagem em segundo plano (`ui/openui/OpenUiView.kt:419-440`). O caminho é `LocalOpenUiAct` → `ChatActions.onAct`
(`ui/screens/Chat.kt:98`) → `AgentRuntime.sendQuiet` (`agent/AgentRuntime.kt:672-673`), que chama `send(...,
quiet = true)`. No `admit`, mensagem quiet **não grava bolha do usuário** e o texto chega ao modelo como
"[The user tapped a button on a card you drew…]" (`AgentRuntime.kt:831-836`).

O "uma vez" é este trecho:

```kotlin
// The tap leaves no message in the chat, so the button itself says it went.
var sent by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
…
val (bg, fg) = if (sent) cs.surfaceContainerHighest to cs.onSurfaceVariant else bg0 to fg0
Surface(onClick = { run(); if (tellsAgent) sent = true }, enabled = !sent, …) {
    …
    Text(if (sent) stringResource(R.string.openui_sent) else label, …)
}
```
`ui/openui/OpenUiView.kt:424-437`

## B.1. P1 — O rótulo é substituído por "Sent": some o "o que era"

**Sintoma.** Depois do toque, o botão mostra um check e a palavra **"Sent"** (`OpenUiView.kt:436-437`,
`strings_chat.xml:199`). O texto original — "Enviar a fatura de março para a Lerato", "Reservar a visita" —
desaparece.

**Causa.** `Text(if (sent) stringResource(R.string.openui_sent) else label, …)` (`:437`). Não há subtítulo,
não há "enviado: <rótulo>", não há histórico na conversa (ver B.3).

**Custo.** É exatamente o que o usuário descreveu: ao voltar ao chat, o botão não conta mais o que ele fez.
Pior: como o texto da ação era a única descrição do que aconteceu (a mensagem não fica no chat), o registro
some por completo.

## B.2. P1 — O "uma vez" mora na composição, não no dado

**Sintoma.** O botão volta a ficar clicável — e a ação roda outra vez — quando o item sai da janela da lista
(rolar para longe e voltar), quando o chat é fechado e reaberto, e quando o app reinicia.

**Causa.** `sent` é `remember { mutableStateOf(false) }` (`:425`): estado local do composable, sem chave, sem
`rememberSaveable`, sem gravação no item. A conversa é reconstruída do Room a cada abertura
(`Chat.kt:467-480`, `items(rows, key = …)`), e `OpenUiBlock` é re-parseado da fonte guardada
(`:98-102`). Nada em `meta` do item registra o toque — diferente do cartão de pergunta, que grava
`meta.answer` (`Chat.kt:1485, 1493-1499`).

**Custo.** Um botão "Enviar e-mail" pode enviar duas vezes; um "Aprovar" pode aprovar duas vezes; um
"Comprar" pode comprar duas vezes. É o defeito que o usuário relatou como "acaba quebrando a experiência por
aquele botão poder ser apertado mais de uma vez", e é o mais caro dos três.

## B.3. P1 — A ação não deixa rastro na conversa

**Sintoma.** Toca-se no botão, ele vira "Sent" e… nada. Nenhuma mensagem sua, nenhuma linha "você escolheu X".
Só a próxima resposta do agente, se e quando ela vier.

**Causa.** `quiet = true` remove a bolha do usuário de propósito (`AgentRuntime.kt:831`, `:836`), e o
comentário em `OpenUiView.kt:424` assume que "o botão é o registro". Só que o botão é o registro **transitório**
(B.2).

**Custo.** Se o turno falhar, se o app morrer, se a resposta demorar, o usuário não tem como saber o que
mandou nem quando. E não consegue reenviar com consciência: ou repete às cegas, ou desiste.

## B.4. P2 — A proteção existe só em alguns botões

**Sintoma.** Botões de `Buttons`/`Button` ficam desabilitados após um toque; linhas de lista e chips de
continuação, não.

**Causa.** `ActionButton` tem o guarda (`OpenUiView.kt:434`), mas `ListRow` chama `run` a cada toque sem
estado (`:479-482`) e `FollowUpBlock` idem (`:145-152`).

**Custo.** O mesmo gesto tem regras diferentes conforme o componente que o agente escolheu desenhar. Numa
lista de "escolha uma opção", cada toque enfileira mais um turno.

## B.5. P2 — "Sent" aparece antes de qualquer confirmação

**Sintoma.** O botão afirma que enviou no instante do toque, mesmo que a mensagem seja recusada (sem
conexão, turno morto, provedor fora do ar).

**Causa.** `Surface(onClick = { run(); if (tellsAgent) sent = true })` (`:434`): `run` não devolve nada e
`onAct` é `(String) -> Unit` (`Chat.kt:98`), sem estado de "enviando/falhou". O caminho de erro existe no
composer (`Chat.kt:448-450`), não no botão.

**Custo.** "Sent" pode ser mentira. Numa ação com efeito externo (mandar dinheiro, enviar e-mail), é a pior
mentira possível.

## B.6. P2 — No cartão aberto, o botão fecha o cartão e salta para o chat

**Sintoma.** Dentro da folha de um cartão, tocar num botão fecha o cartão e leva para o chat, sem confirmação
no lugar.

**Causa.** `onAct = { card, text -> openCard = null; g.runtime.sendQuiet(…); nav.openChat() }`
(`MainActivity.kt:2127`). O cartão não muda; se reaberto, o botão está clicável de novo.

**Custo.** O usuário perde o contexto justamente quando agiu, e o cartão continua parecendo "não feito".

## B.7. O padrão certo já existe no app

O cartão de pergunta faz o que o usuário pediu: ao responder, mantém **a pergunta** e acrescenta o rótulo
**"YOU ANSWERED"** com a resposta escolhida como chip (`Chat.kt:1487-1499`, strings `chat_you_answered`
e `chat_answered` em `strings_chat.xml:59-62`); e o estado vive no dado (`meta.answer`), então sobrevive a
fechar e reabrir. O botão de OpenUI deveria seguir o mesmo contrato, não um `remember`.

## B.8. Direção recomendada (não implementada)

1. **Persistir o toque no item**, como o cartão de pergunta faz: uma chave no `meta` da mensagem (ex.:
   `acted: ["<rótulo>"]`), escrita no toque e lida no desenho. É o que transforma "uma vez" em garantia em
   vez de impressão.
2. **Não apagar o rótulo.** Depois do toque: check + rótulo original + uma linha secundária "Enviado há 2 min"
   (ou "Enviando…" / "Falhou, tentar de novo"), no mesmo lugar. O usuário continua sabendo o que era.
3. **Deixar uma linha na conversa.** Uma linha discreta e não editável ("Você escolheu: Enviar a fatura de
   março") resolve B.3 sem poluir: dá contexto ao voltar dias depois e é o que o cartão de pergunta já faz ao
   contrário (mostra "você respondeu").
4. **Um só guarda para todos os componentes** (B.4): linha de lista e chip de continuação passam pelo mesmo
   estado do botão.
5. **Estado de envio real** (B.5): "Enviando" até o turno ser aceito, "Falhou" com toque para repetir, e só
   então "Enviado".

---

# Parte C — Outros pontos

Varredura do restante da interface, em duas frentes: o **chat** (a superfície onde o app é usado o tempo
todo) e as **telas e navegação**. O que já está em A ou B não se repete aqui, só se cita quando o mesmo
defeito aparece de outra forma.

## C.1. Chat — Ações que podem ser executadas duas vezes (além de B.2)

**Os cartões de proposta de passos não têm estado nenhum.** "Add all", "Edit" e "First only" reenviam a
instrução inteira a cada toque (`ui/cards/StepProposalCard.kt:88,93-94` → `Chat.kt:539-541`); num toque
duplo, o agente é instruído a `task_add` os mesmos passos duas vezes.

**E pior: esses mesmos botões limpam o que você tinha preparado.** Eles enviam pelo `ChatActions.onSend`
antigo, cuja lambda faz `attachments.clear(); docs.clear()` depois do `runtime.send`
(`MainActivity.kt:1232-1235`). Tocar em "Add all" apaga silenciosamente as fotos e documentos já anexados
no composer.

**O cartão de pergunta grava a resposta a cada toque, mas o turno só fecha uma vez.** `meta.answer` é escrito
em todo toque (`AgentRuntime.kt:1126-1127`), enquanto `pending.remove` conclui uma única vez (`:1153`). Dois
toques rápidos deixam o chat mostrando a opção B enquanto o agente recebeu a A (`Chat.kt:1487-1491`).

**Botões de resposta não dão retorno nenhum até o banco responder.** `tellsAgent` é falso enquanto se
responde (`OpenUiView.kt:422-423`), então não há "enviado" nem desabilitação imediata: num turno lento, o
usuário toca de novo — e alimenta o item anterior.

*Custo:* ações com efeito externo (adicionar tarefas, responder) podem rodar duas vezes, divergir do que está
na tela, e ainda apagar trabalho que o usuário tinha no composer.

## C.2. Chat — Rótulos que viram estado, e estados que mentem

**"Opened sign-in".** Tocar em "Connect" só grava a resposta (`AgentRuntime.kt:1126-1127`); abrir o
navegador é um turno posterior do agente. Mesmo assim o cartão recolhido passa a afirmar "Opened sign-in"
para sempre (`Chat.kt:1539-1540`, `strings_chat.xml:60`). Se aquele turno falhar, a afirmação fica.

**"Saved".** O botão "Save" do cartão de arquivo vira "Saved" e o flag é `remember` (`Chat.kt:1640-1642`):
ao reabrir o chat, volta a "Save", sem registro de que o arquivo já foi salvo. É o mesmo defeito de B.1/B.2,
noutro componente.

**Stop e Send são o mesmo botão.** Enquanto o agente trabalha, se o usuário digitou qualquer coisa, o Stop
desaparece (exige caixa vazia) e sobra só Send (`Chat.kt:1979-1987,2024,2078`). Não há como parar o turno
em andamento pelo composer.

*Custo:* a tela afirma coisas que não aconteceram e esconde a única saída de uma situação (parar) justamente
quando o usuário quer interagir.

## C.3. Chat — Botões que parecem uma coisa e fazem outra

**Rótulo de navegação que manda texto.** Um botão "Open"/"Details" é só tonalmente diferente; a menos que a
ação seja `@OpenUrl`, ele envia texto ao agente e não abre nada (`OpenUiView.kt:431,457`).

**Link que falha em silêncio.** `runCatching { uri.openUri(url) }` sem ramo de erro (`:457`): sem navegador
ou app para o link, nada acontece — nem mensagem, nem aviso.

**Rótulo de ação em linha não clicável.** `ListRow` desenha `actionLabel` ("View", "Open") mesmo quando não
há ação; a superfície fica `enabled = clickable` (`:480-482,500`) — um convite permanentemente morto.

**A saída para o navegador depende de uma string em inglês.** O caso é comparado literalmente com
`o == "Open browser"` (`Chat.kt:1490`). Quando casa, navega e deixa a pergunta sem resposta e sem mudança
visual; qualquer outra redação vira resposta enviada ao agente.

**No chat do computador, o que o telefone não modela vira texto morto.** Tipos de linha desconhecidos são
impressos como "Unsupported <kind>" (`ui/screens/ProjectChat.kt:318`) — um cartão acionável se transforma em
texto sem ação.

*Custo:* o usuário aprende que botão nem sempre faz o que diz; cada ocorrência custa uma tentativa e a
confiança na superfície inteira.

## C.4. Chat — Perda de contexto em editar, regerar e excluir

- **"Save" na edição apaga respostas.** Salvar uma mensagem exclui todas as respostas entre ela e a próxima
  mensagem do usuário e refaz o turno, sem aviso de que a resposta abaixo será destruída
  (`Chat.kt:661` → `MainActivity.kt:1282` → `AgentRuntime.kt:759-763`).
- **Edição vazia dá erro falso.** Salvar sem mudar nada devolve `false` e a folha diz "Wait for the current
  turn to finish first." (`Chat.kt:664-683`, `AgentRuntime.kt:752`, `strings_more.xml:1349`).
- **"Regenerate" e "Send again" apagam antes de refazer**, a um toque de menu, sem confirmação e sem cópia
  da resposta antiga (`Chat.kt:591,621`, `AgentRuntime.kt:720-722,759-761`).
- **O Desfazer da exclusão é um slot único.** Vive no `AppNotice`, que guarda um aviso só; qualquer outro
  aviso nos 10 s seguintes (por exemplo o "Copiado" de `MainActivity.kt:1255`) o substitui e o turno excluído
  não pode mais ser restaurado (`MainActivity.kt:1295-1297`, `ui/Sheets.kt:239-249`).
- **As duas folhas têm o mesmo título.** A de resposta e a da própria mensagem usam o mesmo "Response
  actions" (`Chat.kt:595-596` vs `627-628`), então a folha aberta nunca diz sobre qual mensagem age.
- **"Quote" não cita de verdade.** Prefixa um bloco `>` no rascunho; a mensagem enviada não carrega
  `replyTo`, então a resposta não fica ligada ao trecho e nenhuma barra de citação é desenhada
  (`MainActivity.kt:1284-1289`, `Chat.kt:164-173`).
- **Rotação perde posição e fecha folhas.** Posição de leitura e folhas abertas são `remember` puro
  (`baseline`, `phase`, `markerId`, `pinnedStart`, `responseFor`, `userFor`, `editFor`) e só
  `dismissedErrors` é `rememberSaveable` (`Chat.kt:293-312`, `:311`); girar a tela reexecuta o
  posicionamento inicial, volta para o mais novo/não lido e fecha a folha aberta.
- **"Regenerate" some sem explicação** para toda resposta que não seja a última da linha principal (e em
  qualquer chat vinculado a computador, `MainActivity.kt:1266`): o menu só tem menos linhas
  (`Chat.kt:587`).
- **No chat do computador não há ações por mensagem**: sem hora, sem toque longo, sem copiar/compartilhar
  (`ProjectChat.kt:298-320`), então uma resposta de projeto não pode ser copiada nem reperguntada do
  telefone.

*Custo:* o histórico é a memória do app; aqui ele pode ser apagado, trocado ou inacessível com um toque, e a
tela não avisa antes nem deixa voltar atrás.

## C.5. Chat — Rolagem e histórico: becos sem saída

- **"Show older messages" não mostra as mensagens que carrega.** Sobe a janela carregada em 400 linhas, mas
  o que é desenhado continua `latest(total, 120)` a menos que esteja fixado
  (`Chat.kt:472-474`, `MainActivity.kt:263-265,1216`, `Chat.kt:313-322`); o único efeito visível é o botão
  desaparecer e surgir uma linha "History".
- **"Earlier messages" troca a página inteira e reinicia no topo.** Substitui as 120 linhas por
  `[start-120, start)`, sem chave em comum com a página anterior; a lista não tem âncora e recomeça na
  mensagem mais antiga da página nova (`Chat.kt:494-497`) — é preciso rolar 120 linhas para continuar a
  leitura na ordem.
- **A pílula "N new messages" limpa a contagem sem mostrar nada.** Rola para `rows.size`, o fim da página
  fixada, não para a mensagem mais nova, e em seguida marca todos os ids como vistos (`Chat.kt:574-576`).
- **A busca só varre o que está carregado.** No máximo 400 linhas e só `user/agent/report`
  (`Chat.kt:423`, `ui/ChatWindow.kt:79-84`, `MainActivity.kt:263-265`); histórico mais antigo responde "No
  matches" (`:770`) sem forma de ampliar. No chat do computador, idem: filtra só as linhas já paginadas
  (`ProjectChat.kt:76-83,203`).
- **"Answered for you" é linha fixa, inclusive vazia.** Aparece no topo de todo chat vinculado e abre uma
  folha cujo único conteúdo é o estado vazio (`Chat.kt:476`, `ui/screens/AnsweredForYou.kt:63,73`).
- **A linha "trabalhando" não tem tempo nem cancelar** (`Chat.kt:570,1837-1843`); o único stop é o botão do
  composer, que vira Send quando há texto (C.2).

*Custo:* a pessoa tenta ir ao passado e o app responde com um gesto que parece ter funcionado (botão some,
contador zera) mas não levou a lugar nenhum — e não há como saber que a busca é parcial.

## C.6. Chat — Falhas que não chegam ao usuário

- **A falha de envio do chat principal fica só dentro do composer.** O chat não passa `onFailed`
  (`MainActivity.kt:1199-1205`), então um envio que falha (até 11 minutos depois) aparece apenas naquele
  composer (`ui/Composer.kt:302-311,260,298`, `:1945-1951`); se o usuário saiu do chat, não há aviso, badge
  nem notificação.
- **No chat do computador, o erro entra como item da lista** (`ProjectChat.kt:270-292`): num chat longo ele
  cai acima da janela (o usuário está no fim), rola para fora e some, sem aviso.
- **Resposta recusada volta como cartão inalterado.** Um erro aparece no topo da lista e a linha é recarregada
  (`ProjectChat.kt:167-175`), então o cartão tocado pode reaparecer igual, sem sinal local de que a recusa
  aconteceu.
- **Ditado que falhou ao refinar** diz "Sent as heard", com Retry só em inglês, num botão de 32 dp, depois de
  a mensagem já ter ido (`Chat.kt:1130-1141`).

*Custo:* o app aceita o comando, o turno falha e o usuário não fica sabendo — a pior combinação numa
interface que age em nome dele.

## C.7. Chat — Alvos de toque pequenos e gestos escondidos

- **O menu de uma mensagem do usuário só existe num ícone de 40 dp** ("more"); a bolha está dentro de um
  `SelectionContainer` (`Chat.kt:1046,1063,1054`), então toque longo seleciona texto em vez de abrir ações.
- **Alturas abaixo do mínimo que o próprio app usa em outros lugares** (48 dp em `ui/Components.kt:260`):
  linha de branch ~32 dp (`Chat.kt:1430-1436`), Retry do ditado 32 dp (`:1137`), "Open project chat" e
  "Reply" 44 dp (`:1757-1758`), chips de citação ~30 dp (`OpenUiView.kt:620-621`), chips de continuação
  ~40 dp (`:147-149`), botões de `StepProposalCard` 40 dp (`StepProposalCard.kt:88,93-94`).
- **A resposta por voz é um gesto sem pista.** Só é alcançável arrastando o Send para cima além de 56 dp,
  confirmado apenas por háptica e pela troca do ícone (`Chat.kt:2017-2043,2019,2071`); um toque que deriva
  para cima vira pedido de resposta falada sem intenção.
- **`ReplyQuote` parece estático e é alvo de salto**: sem chevron, rótulo ou ripple (`Chat.kt:1181-1196`).

*Custo:* em uso de uma mão, no ônibus, os controles que importam são os menores da tela; e os dois gestos
mais poderosos (voz e citação) não se anunciam.

## C.8. Navegação — o app esconde o que sabe fazer

**As telas não se alcançam de onde se está.** O app abre no chat e o shell não tem barra de abas
(`MainActivity.kt:972`, `ui/AppUi.kt:169-173`): Home e todo o dia ficam atrás do menu sanduíche — dois toques
no mínimo, e nunca se cai na superfície do dia ao abrir.

**Places não está no menu.** Não aparece em `TopLevelRoutes` nem no conteúdo do drawer (`AppUi.kt:115`,
`:264-283`); o único caminho é Settings → uma linha (`MainActivity.kt:1942`). A configuração de geofence
está enterrada como ajuste.

**Focus também não.** Só é alcançável pelo menu de overflow da Home, por uma folha de tarefa ou pela
notificação (`Home.kt:343-347`, `Tasks.kt:338`); quem procura o cronômetro não tem rota direta.

**Activity está no menu, mas desenha uma seta de voltar.** O `SubScreen` dela é montado com
`topLevel = false` (`ui/screens/ActivityScreen.kt:66`, `AppUi.kt:115`, `ui/Components.kt:267`): o botão do
drawer some e o Back volta para o chat.

**A aba atual some do menu.** `topLevelOf` não mapeia Inbox, People, Places e Notifications
(`AppUi.kt:129-131`, `:300`), então nenhuma linha do drawer fica acesa nessas telas.

**Dois cartões da Home levam para o lugar errado.** O bloco "Working on <goal>" abre o **Profile**
(`Home.kt:247`, `MainActivity.kt:979`), não a meta; o cartão do próximo compromisso abre a **lista de
tarefas** (`Home.kt:495`, `MainActivity.kt:995`), não o evento nem o calendário.

**A recuperação de pilha vazia recria o grafo.** O `NavHost` inteiro está dentro de `key(epoch)`
(`MainActivity.kt:964-971`); recuperar uma pilha vazia descarta o estado de todas as telas junto.

*Custo:* o usuário não forma um mapa do app: funções inteiras existem e não são encontráveis, e há cartões
que prometem um destino e entregam outro.

## C.9. Ações destrutivas sem confirmação — e cada tela com uma regra

- **Hábito concluído: um toque desfaz e apaga o check-in do dia**, sem confirmação e sem aviso nenhum
  (`Habits.kt:270-277` → `MainActivity.kt:1472-1477`).
- **Arquivar hábito não confirma e não tem desfazer** (`Habits.kt:378-381`, `MainActivity.kt:1484-1488`): o
  hábito e o lembrete saem da lista sem caminho de volta.
- **Places:** o ícone de excluir apaga o lugar e todos os triggers na hora (`Places.kt:170`), e o de trigger
  apaga o trigger na hora (`:377`); só resta o aviso de 10 s (`MainActivity.kt:1141`, `:1166`).
- **Item de lista:** `deleteItem` direto, sem confirmação e sem desfazer (`Lists.kt:232-235`,
  `MainActivity.kt:1439`); um toque na folha de overflow apaga o que foi digitado.
- **Tarefa e lista confirmam, mas não têm desfazer** (`Tasks.kt:243-254`, `Lists.kt:137-148`); **rotina tem
  desfazer e não confirma** (`Routines.kt:212`).
- **O "Forget" de memória local roda na hora** (`Memory.kt:461-466`): a folha de confirmação só aparece para
  computador vinculado; no caso padrão, o código existe e é pulado.

*Custo:* a mesma ação (apagar algo) tem quatro contratos diferentes, e os dois mais usados (hábito e item de
lista) são os que apagam sem rede de proteção.

## C.10. Listas que misturam e escondem a ação principal

- **"All" na Inbox mistura novo, adiado e feito**, e o cartão não tem marcador de estado além da linha de
  adiado (`Inbox.kt:84-89`, `:180-238`): não dá para distinguir o que terminou do que espera.
- **O histórico de concluídas aparece embaixo de todos os filtros** de tarefas (`Tasks.kt:205-216`): nenhum
  filtro isola seu conjunto e as concluídas dominam a tela.
- **O único "adicionar tarefa" da Home está abaixo da dobra** (`Home.kt:379-383`, `:438`): vem depois do
  cabeçalho, do cartão do agente, da faixa de meta, da lista em execução, dos cartões, do compromisso…
- **Places vazio é uma frase solta** e o adicionar é um ícone de barra superior, desabilitado enquanto a
  checagem de capacidade roda (`Places.kt:131-132`, `:103`).
- **A aba Today de hábitos só lista o que vale hoje** (`Habits.kt:108-111`, `:193`): um hábito fora do dia
  não pode ser marcado sem trocar para a aba Week.

*Custo:* a pessoa olha a lista e não sabe o que está pendente; e quando quer agir, o botão não está onde a
lista deveria levá-la.

## C.11. Estados de carregamento que afirmam coisas falsas

Este é o grupo mais perigoso, porque não é feiúra: é o app dizendo "está vazio/indisponível" quando ainda
não leu.

- **Focus:** enquanto a leitura é `null`, a tela recebe `FocusUi(null, emptyList())` e mostra o formulário de
  "começar um bloco" e "nada hoje" (`MainActivity.kt:1021`, `Focus.kt:232-235`). O usuário vê um dia vazio
  falso e pode iniciar um segundo bloco sobre um que já está rodando.
- **Places:** o placeholder é `PlaceEnvironment(loading = true)` com tudo falso e a tela **nunca lê
  `loading`** (`MainActivity.kt:1106-1108`, `Places.kt:121-128`): afirma que Play Services e localização em
  segundo plano estão indisponíveis e desabilita Add enquanto carrega.
- **Memória:** `rememberLoadedOrNull` devolve null antes da primeira leitura e `WikiPageScreen(page = null)`
  desenha "página não encontrada, pode ter sido apagada" (`MainActivity.kt:1649`, `Memory.kt:425`): toda
  página pisca uma mensagem de exclusão ao abrir.
- **Inbox, hábitos e rotinas nascem com lista vazia** e não têm parâmetro de carregamento: o primeiro quadro
  diz "inbox vazia" / "No habits yet" / caixa vazia (`MainActivity.kt:1077`, `:304`, `Inbox.kt:123-131`,
  `Habits.kt:152-176`, `Routines.kt:79`).
- **Hábitos, depois de responder tudo:** `dueToday` fica vazio e a tela imprime "Not today" (`Habits.kt:183-191`)
  — um dia cumprido lê como um dia vazio.
- **Home/calendário:** a leitura está em `runCatching { … }.getOrElse { emptyList() }`
  (`MainActivity.kt:2393-2395`, `Home.kt:484-490`): falha de permissão vira "Nothing on the calendar" com
  botão "Plan my day" — o app afirma que o dia está livre quando não conseguiu ler a agenda.

*Custo:* são mentiras curtas (uma fração de segundo) e mentiras longas (até o usuário sair da tela) com a
mesma aparência; a de Places e a de Focus induzem ação errada, e a do calendário esconde uma falha real.

## C.12. Formulários — rotação apaga o rascunho, e há validação que deixa passar

- **Rotação fecha a folha e descarta o que foi digitado** em rotinas (`Routines.kt:72`, `:188-198` — nome,
  prompt e horário), hábitos (`Habits.kt:101-104`), lugares/triggers/simulador (`Places.kt:91-94`) e páginas
  de memória (`Memory.kt:184`, `:481-484` — título, corpo, tags, tipo). Tudo é `remember`, nada é
  `rememberSaveable` nem vive no `ViewModel`.
- **Hábito semanal pode ser salvo sem dia escolhido:** `primaryEnabled` só checa título, hora e janela
  (`Habits.kt:485`, `:517-534`); `applies()` então não casa com data nenhuma (`habits/HabitPlan.kt:31-33`) e
  o hábito nasce morto — nunca vence, nunca lembra.
- **Minutos fora da faixa no Focus só desabilitam Start** (`Focus.kt:97-102`, `:143-152`), sem mensagem de
  faixa, ao contrário dos editores de hábito e lugar.
- **Título em branco desabilita Save sem explicar** (`Habits.kt:485`); os editores de tarefa mostram o
  motivo.

*Custo:* girar o telefone (ou a tela apagar) é comum; perder um formulário inteiro por isso faz a pessoa
desistir de criar. E o hábito sem dia é um cadastro que parece ter dado certo e nunca funciona.

## C.13. O mesmo gesto significa coisas diferentes conforme a tela

- **Concluir:** toque em qualquer lugar do cartão num hábito (`Habits.kt:266-278`), toque no checkbox numa
  tarefa ou item de lista (`Home.kt:632-636`, `Lists.kt:196`).
- **O cartão de hábito muda de significado por aba:** em Today marca feito; em Week abre o detalhe
  (`Habits.kt:270-278` vs `:305`), sem mudança de afordância.
- **Adicionar** é FAB (`Tasks.kt:128`, `Memory.kt:232-233`, `Routines.kt:78`), ícone de barra superior
  (`Habits.kt:134`, `Lists.kt:83-85`, `Places.kt:103`) ou botão no corpo (`Home.kt:380`).
- **Filtrar** é `ToggleButton` (`Tasks.kt:132`), `ChoiceChips` (`Habits.kt:143-150`, `Inbox.kt:102-113`),
  linha de `FilterChip` (`Memory.kt:248-253`, `ActivityScreen.kt:73-79`) ou `TextButton` (`Calendar.kt:112`).
- **Estado vazio** tem quatro desenhos: `EmptyState` com forma e ação (`Tasks.kt:183`, `Habits.kt:156-176`,
  `Lists.kt:94-103`, `Routines.kt:79`) e `Text` solto (`Inbox.kt:123-131`, `Focus.kt:232-235`,
  `Places.kt:131-132`, `Home.kt:319`/`358`).
- **Retorno de escrita:** concluir hábito reporta por `AppNotice`, desfazer é silencioso (`Habits.kt:270-277`).

*Custo:* o usuário reaprende o mesmo controle em cada tela; a inconsistência custa toques e erros, e é o que
faz o app parecer "um monte de telas" em vez de um produto.

## C.14. Acessibilidade, tamanho de toque e idioma nas telas

- **Texto abaixo do piso de leitura:** `Eyebrow` é 11 sp e é usado em rótulos de seção e metadados
  (`ui/theme/Theme.kt:67`, `Components.kt:175`, `Home.kt:227`, `Memory.kt:399-400`, `Routines.kt:121`);
  cabeçalhos de dia da semana usam `labelSmall`, 11 sp (`Calendar.kt:188`, `Habits.kt:343`).
- **Cor como único canal, de novo:** a grade semanal de hábitos codifica feito/parcial/respondido/vazio como
  quatro fundos em caixas de 22 dp, sem semântica e sem legenda (`Habits.kt:330-349`); no calendário é o
  mesmo problema de A.3.
- **Ação ambígua no leitor de tela:** o cartão de hábito usa `combinedClickable` sem `onClickLabel`/
  `onLongClickLabel` (`Habits.kt:266-278`, `Components.kt:216-229`): o TalkBack diz "toque duas vezes para
  ativar" sem dizer se marca ou abre.
- **Alvos abaixo de 48 dp** (o próprio app usa 48 em `Components.kt:260`): círculos de dia da semana ~42 dp
  (`Routines.kt:274-282`), células do calendário ~44 dp (`Calendar.kt:213-221`), `FilterChip` de 32 dp
  (`Habits.kt:522-532`, `ActivityScreen.kt:74-78`), `TextButton` de 40 dp (`Calendar.kt:112`,
  `Tasks.kt:356-359`).
- **Inglês fixo no meio de telas traduzidas** (além de A.9): "Refining", "Sent as heard" e "Retry" dentro do
  chat (`Chat.kt:1133,1136,1138`); `"${agentName} recommends: …"` no cartão de aprovação
  (`ApprovalCard.kt:330`); "under a minute" na linha de motivo do helper (`ui/Helpers.kt:91`,
  `ui/HelperLive.kt:163-166`). O caso grande — telas inteiras — está em C.15.

*Custo:* quem usa fonte grande, leitor de tela ou não lê inglês encontra barreiras em quase toda tela — e são
barreiras que o app já sabe evitar em outros lugares.

## C.15. Idioma — duas falhas diferentes, com consertos diferentes

O usuário descreveu como "muitas, muitas páginas sem tradução nenhuma". No código são **duas** causas
distintas, e é por isso que uma aparece em Approvals/Lists/Calendar e a outra no formulário de hábito:
numa, a chave foi declarada intraduzível; na outra, a chave existe em português com o texto em inglês.

### C.15.1. A tela inteira declarada intraduzível (110 strings)

`app/src/main/res/values/strings_screens.xml:159-176` — as 11 chaves de Approvals estão marcadas
`translatable="false"`, com o texto em inglês. São exatamente as frases que o usuário viu:

| chave | valor |
| --- | --- |
| `approvals_title` | Approvals |
| `approvals_waiting` | (contador "zero waiting") |
| `approvals_empty` | Nothing is waiting on you. |
| `approvals_empty_line` | Anything the agent needs to ask will land here. |

E o nome chega ao menu lateral por `ui/AppUi.kt:266`: `Item(Icons.Rounded.Security,
stringResource(R.string.approvals_title), …)`. O Android **não procura** tradução para uma chave
`translatable="false"` em nenhum dos ~55 locales — não é tradução faltando, é tradução proibida por
declaração.

O total no repositório é **110 strings** nessa condição:

| grupo | chaves | onde |
| --- | ---: | --- |
| tasks (explain/state/repeat/priority/schedule, repetição, prazo) | 37 | `values/strings_screens.xml` |
| watch | 35 | `values/strings_watch.xml` |
| lists | 12 | `values/strings_screens.xml` |
| approvals | 11 | `values/strings_screens.xml:159-176` |
| calendar | 8 | `values/strings_screens.xml:135-142` (ver A.9) |
| capture | 3 | `values/strings_screens.xml` |
| composer (paste) | 3 | `values/strings_screens.xml` |
| ui | 1 | `values/strings.xml` |

Só em `strings_screens.xml` são **75**. Na prática: Approvals, Lists, Calendar e a folha de detalhe de
tarefa são inglês fixo em qualquer idioma.

### C.15.2. A chave existe em pt-BR, mas com o texto em inglês (124 chaves)

Comparando `values/` com `values-pt-rBR/` **por nome, em todos os arquivos**, há **124 chaves cujo valor
português é idêntico ao inglês**. Não é chave faltando: o `stringResource` resolve, só devolve inglês.

| grupo | chaves |
| --- | ---: |
| habits | 22 |
| places | 18 |
| inbox | 17 |
| settings | 8 |
| ui | 8 |
| chat | 7 |
| person | 5 |
| home | 4 |
| rec | 4 |
| paypal | 3 |
| routines | 3 |
| habit | 2 |
| notif | 2 |
| plan | 2 |
| shell | 2 |

É exatamente o formulário de hábito que o usuário citou: `habits_frequency` = "How often", `habits_days` =
"Days", `habits_per_week` = "Times", `habits_reminder` = "Reminder", `habits_off` = "Off" — mais
`habits_title/sub/done_today/archive/edit/history/new/not_today/…`. `Habits.kt` usa `stringResource` em todo
lugar (não há texto fixo no Compose), então o formulário só está em inglês porque o valor em `values-pt-rBR`
é o inglês. O mesmo vale para Places (18), Inbox (17) e as ações do chat (`chat_delete/quote/resend/
turn_deleted`).

### C.15.3. O portão de tradução não pega nenhuma das duas

`scripts/check-translations.py` **ignora** `translatable="false"` por projeto (docstring, linha 9) e a
heurística de "sobrou inglês" não reconhece rótulos curtos como "Days" ou "Off". Rodando
`python scripts/check-translations.py --only values-pt-rBR` → **"0 problema(s)"**; idem `values-pt-rPT`.
O script é rigoroso com chave faltando e placeholder, mas é cego justamente para o que o usuário vê na tela.

*Custo:* o app se apresenta em inglês nas telas centrais de um usuário que escolheu português, e o gate
verde dá a impressão de que a tradução está em dia. As duas causas pedem consertos diferentes: uma é
remover a marcação (e traduzir ~75 strings de tela), a outra é traduzir 124 valores já existentes — e o
portão precisa aprender a olhar as duas.

## C.16. Drawer — o último item cai fora da tela e nada rola

O usuário relatou que o menu lateral "não sobe nem desce" e que Adjustments/Settings ficou fora do alcance.
Confirmado: `AppDrawerContent` é um `Column` com `padding` e **nenhum** `verticalScroll` ou `LazyColumn`
(`ui/AppUi.kt:244-245`), hospedado por `ModalDrawerSheet` em `AppUi.kt:219` — que também não adiciona
rolagem.

A conta fecha contra o usuário:

| parte | altura |
| --- | ---: |
| 13 itens × 56 dp (`Item`, `AppUi.kt:302`) | 728 dp |
| cabeçalho (avatar 44 dp + paddings) | ~100 dp |
| dois "eyebrows" de seção | ~64 dp |
| divisor | ~25 dp |
| padding do `Column` (20 dp × 2) | 40 dp |
| **total** | **~930 dp** |

Num telefone o viewport útil fica em ~640–800 dp. As últimas linhas — **connections, o divisor e Settings**
(`AppUi.kt:283`) — caem fora, e como o `Column` não rola, não há como alcançá-las. O menu cresceu ao ganhar
Approvals, Lists, Calendar e Habits, mas continuou sendo uma coluna de altura fixa.

*Custo:* em telefone, **Settings fica inalcançável pelo caminho normal** — inclusive as opções que servem
para corrigir outras coisas deste relatório. É o defeito mais direto de todos: um item existe, aparece na
lista de código e não pode ser tocado.

---

# Parte D — Facilitação: onde o app pede dois toques para um gesto

Esta parte nasceu de uma tentativa de uso, não de uma varredura. O usuário tentou **colar uma imagem direto no
campo de texto** — o gesto que ele já tem no dedo — e recebeu do sistema: *"Agent Teste não é compatível com a
ação de colar imagem aqui"*. O recurso existe e funciona, mas por outro caminho, três toques adiante.

Nas palavras dele:

> "Eu quero que seja possível só colar a imagem no input. Porque isso é o facilitador. Eu não quero ter que
> apertar em outro botão para depois apertar em outro botão. … do jeito que você está fazendo, na verdade, não
> facilita. … busque por mais comportamentos como esse que não facilitam o trabalho do usuário, só complicam
> mais."

E, depois de ver a primeira versão desta parte, o limite:

> "a gente também não pode fazer com que a facilitação polua toda a nossa tela… A parada da câmera que perdeu o
> botão próprio foi em prol de o input ficar mais clean. Não ficar todo cheio de informação. … A gente tem que
> encontrar o equilíbrio."

O princípio, então, não é "ter o recurso": é **o recurso caber no gesto que o usuário já faz**. Mas há um
segundo princípio, que o próprio usuário cobrou depois de ler a primeira versão desta parte: **facilitar não é
enfileirar botões**. O botão da câmera saiu do composer justamente para a caixa ficar limpa — e essa troca foi
certa. Abaixo, o que custa hoje e o que o mesmo trabalho custaria no gesto natural.

| ação | hoje | gesto natural |
| --- | ---: | --- |
| colar imagem do clipboard | 3 toques (clipe → "Paste image" → Send) | 1 (toque longo → Colar) |
| foto da galeria | 4 (clipe → Foto → escolher → Send) | 1 (Compartilhar da galeria) |
| câmera | 4 (clipe → Câmera → disparo → Send) | 3 (toque longo no clipe → disparo → Send) |
| copiar a resposta | 2 (⋯ → Copiar) | 1 (toque longo → Copiar) |
| nova conversa | 3 (⋯ → Nova conversa → "Main chat") | 2 (item do menu, sem folha) |
| regenerar resposta antiga | impossível | 1 |
| trocar o modelo com a caixa vazia | 3 + teclado (campo → chip → modelo) | 1 |

A última linha da tabela aparece por completude, não como meta: chegar a "1 toque" ali custaria um controle fixo
na caixa, e esse preço é pior que o atrito (D.7). As demais linhas são alcançáveis sem gastar tela — é o que
D.0.1 e D.9 mostram.

## D.0. Como funciona hoje

A caixa é um `BasicTextField` do Compose (`ui/screens/Chat.kt:2000`) e **toda** entrada que não é texto passa por
uma única porta: o clipe 📎 abre uma `ChoiceSheet` com até cinco destinos — colar, foto, câmera, documento,
gravações (`Chat.kt:1884-1890`). O clipboard é lido **no toque do clipe**, nunca durante a digitação
(`Chat.kt:1861-1862`, `:1971-1977`), para não disparar o aviso do Android 10+ a cada leitura. A folha fecha o
teclado e limpa o foco ao abrir (`Chat.kt:1877-1882`), então anexar sempre custa também um toque de volta no
campo para continuar escrevendo.

## D.0.1. O orçamento de tela: facilitação que não polui

O composer é a tela mais apertada do app e a que mais precisa de ar. Cada controle fixo que nasce ali encarece
todos os outros: o campo perde largura, o texto do rascunho fica espremido, e a fileira de ícones vira uma
segunda navegação. Foi por isso que a câmera perdeu o botão próprio (`Chat.kt:1859-1860`) — decisão boa, e esta
parte **não** a desfaz.

Daí a regra que vale para todas as direções abaixo: **nenhuma delas pode aumentar o número de controles fixos da
caixa**. A ordem de preferência é:

| nível | o que é | custo em tela |
| --- | --- | --- |
| 1 | **absorver o gesto que já existe** (toque longo, gesto do sistema, duplo toque) | zero |
| 2 | **reordenar, condicionar ou remover** o que já está lá | zero (ou menos) |
| 3 | **elemento temporário** que só existe quando há conteúdo para ele | zero parado |
| 4 | **controle fixo novo** | não fazer: é o que a Parte D existe para evitar |

Boa parte do que está abaixo é nível 1 ou 2 — inclusive os dois casos que mais parecem pedir um botão. Onde a
única saída for nível 4, o item está marcado como **não vale o preço** em vez de virar recomendação.

## D.1. P1 — Colar imagem: o sistema oferece o gesto e o app recusa

**Sintoma.** Com uma imagem no clipboard, tocar no campo e pedir "Colar" (gaveta do One UI ou toque longo →
Colar) devolve o aviso do sistema de que o app não é compatível. Não há nenhuma pista na tela de que existe outra
forma — a linha "Paste image" só nasce **depois** de abrir o clipe, e só quando há imagem (`Chat.kt:1885`).

**Causa.** O campo declara apenas texto: é um `BasicTextField` (`Chat.kt:2000`), que não anuncia `image/*` ao
`InputConnection`, então o sistema não oferece a colagem — e responde no lugar do app. A decisão que criou isso
está registrada: D24 em `docs/plans/history/tasks-lists-capture-approvals-2026-12-04.md:140` escolheu "no
text-field interception" para evitar ler o clipboard durante a digitação. A proibição do *polling* virou
proibição do *gesto*: o recurso foi implementado atrás do clipe e o caminho do sistema ficou fechado.

**Custo.** Três toques para um gesto de um; e, pior que o custo, um **beco sem saída**: o gesto que o usuário já
tem no dedo termina num aviso dizendo que o app não sabe fazer o que ele sabe fazer. O caminho alternativo é
invisível até ser descoberto por acaso. O contraste interno é grande: **entrar** com uma imagem de outro app é um
toque, porque o `ShareActivity` declara `ACTION_SEND` para `image/*` (`AndroidManifest.xml`,
`share/ShareLogic.kt:55`) — o app aceita a imagem vindo de fora e recusa a mesma imagem vindo do clipboard.

## D.2. P1 — A câmera tinha botão e virou item de menu

**Sintoma.** Tirar uma foto exige: clipe → "Câmera" → disparo → Send. Quatro toques, com uma folha no meio.

**Causa.** O próprio código guarda o registro da mudança: *"the camera used to have its own button here"*
(`Chat.kt:1859-1860`); hoje a câmera é a terceira linha da folha de anexo (`Chat.kt:1887`), quarta quando há
imagem no clipboard. O botão direto foi sacrificado **de propósito**: em troca, o composer perdeu um ícone e
ganhou ar. A troca foi boa. O que faltou foi o atalho **sem** o botão — a câmera saiu da tela e não foi para
nenhum gesto.

**Custo.** Fotografar um recibo, um quadro, uma etiqueta é o caso de uso mais comum de anexo em campo — e é o
único que perdeu o acesso direto. Quem usava o botão agora procura por ele e não encontra; quem nunca usou não
descobre que existe. A resposta **não** é devolver o botão (D.0.1): é achar o gesto que o substitua sem gastar
pixel.

## D.3. P1 — Copiar, citar e regerar moram atrás do "⋯" de cada bolha

**Sintoma.** A ação mais banal do chat — copiar a resposta — são dois toques: mirar um ícone de 40 dp ao lado da
bolha (`Chat.kt:1046`, `:1063`, `:1173`) e escolher "Copiar" na folha (`Chat.kt:585-591` para a resposta,
`:611-630` para a mensagem do usuário).

**Causa.** O toque longo já está tomado pela seleção de texto: as bolhas vivem dentro de um `SelectionContainer`
(`Chat.kt:1054`). Como o gesto universal de copiar foi gasto na seleção, a cópia do bloco inteiro foi para um
menu. O tamanho do alvo já está em C.7; o que entra aqui é o **custo de descoberta**: a ação mais previsível do
app é a mais escondida.

**Custo.** O usuário seleciona um trecho com o dedo (gesto que ele conhece) e descobre que, para levar a resposta
inteira, precisa de outro caminho. Duas gramáticas para a mesma intenção.

## D.4. P2 — Regerar existe só para a última resposta, e nada explica por quê

**Sintoma.** O "⋯" de uma resposta antiga oferece copiar e compartilhar, mas não "Regenerar". Na última resposta,
oferece.

**Causa.** A ação é condicionada a `answered.id == items.lastOrNull(::isMainAnswer)?.id` e a um prompt extraível
(`Chat.kt:587`); fora disso, simplesmente não é construída (`:588-592`). O motivo real — regerar reescreve o
turno, e um turno do meio levaria junto o que veio depois — não aparece em lugar nenhum.

**Custo.** A ausência parece defeito, não regra. O usuário conclui que o app só regenera às vezes.

## D.5. P1 — Nova conversa em três toques, escondida no menu de overflow

**Sintoma.** Começar uma conversa: ⋯ no cabeçalho (`Chat.kt:850-863`) → "New conversation" → uma folha com
"Main chat" e os projetos → tocar em "Main chat".

**Causa.** O item virou entrada de menu quando os projetos entraram na mesma folha: `onNewConversation` só liga um
estado (`MainActivity.kt:1248`), que abre a escolha (`:1304` → `ui/screens/ProfileProjects.kt:225-238`). A folha
existe para desambiguar *onde* a conversa nasce — mas a resposta para 90% dos casos é a primeira linha, e ela
custa o mesmo que a exceção.

**Custo.** A ação mais frequente de um app de chat é começar outro chat. Três toques, um deles num ícone que não
anuncia nada, e uma folha no meio para confirmar o óbvio.

## D.6. P2 — Cinco destinos numa folha só, com o mais comum em segundo

**Sintoma.** O clipe abre uma folha de cinco linhas (colar, foto, câmera, documento, gravações) e **foto** — o
destino mais usado — não é o primeiro: quando há imagem no clipboard, "Paste image" empurra tudo para baixo.

**Causa.** Todas as entradas foram empilhadas numa `ChoiceSheet` (`Chat.kt:1884-1890`) em vez de o botão fazer a
coisa mais provável (abrir a galeria) e a folha ficar para o resto — padrão que o próprio app já usa noutros
lugares (o "⋯" da Inbox mostra a ação primária fora do menu, `ui/screens/Inbox.kt:225-236`).

**Custo.** Todo anexo começa com uma leitura de menu. O caminho mais curto (foto) tem o mesmo peso visual dos
raros (gravações).

## D.7. P2 — Trocar o modelo exige falar primeiro (e talvez não valha conserto)

**Sintoma.** Com a caixa vazia, o chip do modelo não existe. Para trocar, é preciso tocar no campo (o teclado
sobe), tocar no chip, escolher — e depois fechar o teclado.

**Causa.** `showModel = onModel != null && modelLabel.isNotBlank() && (focused || draft.isNotEmpty())`
(`Chat.kt:2087`): a caixa ociosa esconde o controle para ficar limpa.

**Custo.** A configuração que mais muda o comportamento da resposta está atrás de três toques e de um teclado que
o usuário não queria abrir. Nada na tela sugere que o modelo é escolhível.

**O preço.** Este é o caso em que a facilitação mais tentadora é a errada: deixar o chip sempre visível devolve
ao composer um controle fixo — exatamente o que a câmera pagou para tirar de lá (D.0.1). A troca é ruim em
proporção: ganha-se um atalho raro e perde-se a linha em toda mensagem escrita. Fica registrado como atrito
**conhecido e aceito** até aparecer uma saída de nível 1 ou 2; se não aparecer, o certo é não mexer.

## D.8. O que já está no lugar certo (não mexer)

Para não nivelar tudo por cima: concluir tarefa é **um** toque (`ui/screens/Tasks.kt:260-262`); começar foco é
**um** toque num preset (`ui/screens/Focus.kt:93-147`); listas têm campo inline para o próximo item
(`ui/screens/Lists.kt:174-184`); a Inbox mostra a ação primária fora do menu (`ui/screens/Inbox.kt:225-236`);
Places põe o "+" no cabeçalho e explica no corpo por que ele está desabilitado (`ui/screens/Places.kt:102-106`).
Esses cinco são o padrão a repetir — o resto desta parte é o que ficou fora dele.

## D.9. Direção recomendada (não implementada)

Cada item vem com o nível de D.0.1 — porque a resposta certa, aqui, muitas vezes é menos tela, não mais.

1. **O campo aceita o que o sistema oferece (D.1) — nível 1, zero pixel.** Declarar suporte a `image/*` no campo
   (`InputConnectionCompat.commitContent`, ou campo nativo embrulhado) faz o toque longo e a gaveta do teclado
   funcionarem sem nenhum controle novo na tela. O preço é noutro lugar: perde-se parte do controle de IME/caret
   que o `BasicTextField` dá hoje.
2. **Chip que só existe quando há imagem (D.1) — nível 3.** Um "Colar imagem" ao lado da caixa, visível apenas
   enquanto o clipboard tem imagem e a caixa está focada. `ClipboardManager.addPrimaryClipChangedListener` avisa
   a mudança **sem ler o conteúdo**; a leitura acontece só no toque, então o aviso do Android 10+ não dispara por
   digitar. Zero pixel na caixa ociosa — mas é um controle a mais quando aparece, e por isso vem depois do item 1.
3. **O clipe faz o mais provável; o toque longo faz o resto (D.2, D.6) — nível 1/2.** Toque no clipe abre a
   folha com **foto em primeiro** (zero pixel, só ordem), e o **toque longo** vai direto à câmera — o atalho que
   ela perdeu, recuperado no gesto. A variante mais agressiva é o toque abrir a galeria e o toque longo abrir a
   folha: ganha um toque na foto, mas esconde colar e documento atrás de um gesto que ninguém vê. Fica como
   escolha, não como recomendação.
4. **Toque longo copia; ⋯ faz o resto (D.3) — nível 1.** Copiar a bolha inteira no toque longo, com "Selecionar
   texto" como item do menu. Inverte a prioridade atual sem tirar a seleção e sem desenhar nada.
5. **Nova conversa em dois toques, sem ícone novo (D.5) — nível 2.** O menu já tem "New conversation": ele
   passa a criar a conversa principal direto, e a folha de projetos vira um segundo item do mesmo menu ("Project
   chat…"). Sai um toque, não entra botão. Um ícone no cabeçalho seria nível 4 num cabeçalho que já tem quatro.
6. **Explicar o que não existe (D.4) — nível 2.** "Regenerar" desabilitado, com o motivo ("só a última
   resposta"), na folha que já existe. O chip de modelo (D.7) fica como está: o conserto custaria nível 4 e não
   paga.

Nada disso foi implementado: esta parte é diagnóstico, como o resto do relatório.

## D.10. O que não fazer

A lista negra, para a próxima pessoa que ler isto e achar que facilitar é acrescentar:

- **um ícone por ação** no composer (câmera, colar, microfone, modelo, arquivo…): é o caminho de volta para a
  barra de ferramentas que o app já removeu;
- **fileira de chips permanente** acima ou abaixo da caixa: come um terço da altura útil do chat e transforma a
  composição num formulário;
- **botão "colar"** visível mesmo sem imagem no clipboard: ensina um controle morto e gasta um alvo;
- **cabeçalho com mais um ícone** para nova conversa: o cabeçalho já tem quatro, e a ação cabe no menu que já
  está lá;
- **duplicar o clipe** (um para foto, um para câmera, um para documento): dobra a superfície para não resolver o
  gesto.

O ganho desta parte vem de **absorver gesto, reordenar e condicionar** — as três coisas que não ocupam pixel. Se
a correção de um item exigir um controle fixo novo, o item está errado, não a tela.

---

# Parte E — Ordem sugerida (não implementada)

A ordem abaixo é por **dano**, não por esforço: primeiro o que executa duas vezes ou apaga dado, depois o que
mente sobre o estado, depois o que esconde função, e por fim o polimento. Cada bloco é independente o
bastante para virar um lote próprio.

## Onda 1 — Parar o dano (P0)

1. **Botão de ação:** persistir o toque no `meta` do item, manter o rótulo e mostrar "Enviado há X" (B.1,
   B.2, B.8.1–B.8.2); estender o mesmo guarda a `ListRow`, `FollowUpBlock` e `StepProposalCard` (B.4, C.1).
2. **Cartão de pergunta:** travar o segundo toque e só gravar `meta.answer` quando o turno for aceito (C.1).
3. **Ações destrutivas:** confirmação **e** desfazer em hábito (concluído/arquivar), item de lista, lugar e
   trigger; desfazer em tarefa e lista; confirmação no "Forget" local (C.9). O aviso de desfazer precisa
   deixar de ser slot único (C.4).
4. **Editar/regerar:** avisar que a resposta abaixo será apagada, e não apagar antes de o novo turno ser
   aceito (C.4).
5. **Composer:** "Add all" não pode limpar anexos (C.1); Stop precisa existir mesmo com texto digitado (C.2).
6. **Drawer rolável, com Settings alcançável** (C.16). É o conserto mais barato do relatório e destrava o
   acesso aos ajustes no telefone — inclusive aos que corrigem outros itens desta lista.

## Onda 2 — Parar de mentir (P0/P1)

7. **Calendário, o bug primeiro:** seleção acompanha o mês (A.5) — é o menor conserto e o de maior efeito.
8. **Estados de carregamento:** Focus, Places, Memória, Inbox, hábitos, rotinas e o calendário da Home
   precisam distinguir "carregando" de "vazio" e de "falhou" (C.11). O caso do calendário da Home é o mais
   grave: falha de leitura vira "dia livre".
9. **Falha de envio:** avisar fora do composer (C.6); erro do chat do computador precisa ser visível no
   ponto de ação (C.6).
10. **Afirmações falsas:** "Opened sign-in", "Saved" e "Sent" só depois de confirmação real (B.5, C.2).
11. **Tradução:** remover `translatable="false"` das 110 e traduzir os 124 valores que estão em inglês no
    pt-BR (C.15); e ensinar o portão `check-translations.py` a acusar as duas coisas — hoje ele passa com
    zero problemas enquanto Approvals, Lists e o formulário de hábito estão em inglês.

## Onda 3 — O calendário que foi pedido (P1)

12. **Preview:** agenda com cabeçalho de data e dias seguintes no painel, com a grade como seletor (A.1, A.4,
    A.6, A.12); preview textual na visão de semana (A.12.1); regra de transbordo "+N" (A.2).
13. **Semântica e idioma:** `contentDescription` por dia e por entrada (A.3); as oito strings do calendário
    entram na correção de C.15.
14. **Ações por linha e por dia vazio:** rotina abre (A.7); dia vazio oferece criar/planejar (A.8); swipe
    entre meses e salto de data (A.10).

## Onda 4 — Deixar o app encontrável (P1)

15. **Navegação:** Places e Focus no drawer, Activity como top-level, `topLevelOf` completo (C.8); corrigir os
    dois cartões da Home que levam ao destino errado (C.8); não recriar o grafo na recuperação (C.8). Com o
    drawer já rolável (item 6), acrescentar linhas aqui deixa de esconder Settings.
16. **Listas:** separar estado na Inbox, não anexar concluídas a todo filtro, subir o "adicionar" da Home
    (C.10).
17. **Histórico do chat:** "show older" precisa mostrar o que carrega, "earlier" precisa ancorar, a pílula
    precisa ir à mensagem nova, a busca precisa dizer que é parcial (C.5).

## Onda 5 — Polimento consistente (P2)

18. **Padrões:** um só gesto para concluir, um só lugar para adicionar, um só desenho de vazio, um só controle
    de filtro, um só contrato de exclusão (C.13).
19. **Formulários:** `rememberSaveable`/estado elevado para sobreviver à rotação; validação do hábito semanal;
    mensagem no Save desabilitado (C.12).
20. **Acessibilidade e idioma:** 11 sp → 12 sp, alvos de 48 dp, semântica nas grades de cor, strings
    hardcoded (C.14, C.15).

**Facilitação (Parte D).** Os achados D.1–D.7 não são dano nem mentira: são atrito. Entram depois das ondas
acima, com uma exceção — **D.1 (colar imagem)**, que o usuário tratou como bloqueio e não como polimento. É o
conserto de maior efeito por linha de código do relatório: devolve ao campo um gesto que o usuário já faz, em vez
de ensinar um caminho novo. Vale para a parte inteira o orçamento de D.0.1: **nenhum item pode aumentar os
controles fixos da caixa**, e D.7 fica de fora até aparecer uma saída que não custe tela.

> **Registro histórico.** Esta seção descreve o que a segunda passada encontrou em 2026-12-07; os itens abaixo
> foram resolvidos nas passadas seguintes (o `handoff.md` existe desde então, `FormRotationTest` foi criado e as 54
> pastas de locale estão completas). O estado atual está no topo deste arquivo e no
> `docs/plans/history/ui-ux-audit-remediation-2026-12-07.laudo-16.md`.

## Segunda passada — auditoria fria (2026-12-07, sessão separada)

> **Como esta passada foi feita.** Sessão nova, sem o contexto de quem implementou e **sem handoff** (`docs/plans/ui-ux-audit-remediation-2026-12-07.handoff.md` não existe). A árvore está cronicamente suja (417 modificados, 206 não rastreados), então a base usada foi **o conjunto de arquivos com mtime de 2026-12-07** (314 arquivos) sobre `HEAD = 39ad9ea`, e não um `BASE` de git. Tudo abaixo foi re-derivado do plano e do código; nenhum "está pronto" foi aceito.
>
> **Validação.** `:app:testDebugUnitTest` com as 48 classes que o plano nomeia → verde; `scripts/check-translations.py --quiet` → 54 locales, 0 problemas; `tools/translation-fill.py --check` → 0 chaves faltando em 54 pastas.

**Veredito: conforme no que foi decidido, com quatro registros em vez de lacunas silenciosas.** Passos 1–27, 29, 30, 32 e 33 verificados contra o código, **25 e 33 implementados nesta passada** com testes. O que não está no app está assim por decisão escrita: **31** fechado pelo próprio R1 (fallback no ar, atrito registrado), **28** com o gesto e o lugar de adicionar prontos e só a revisão humana das imagens pendente, e os testes de **23** e **26** com o enunciado corrigido, porque como escritos afirmariam algo falso.

> **Atualização da mesma sessão.** Depois da primeira leitura desta passada, os passos **25** (histórico e busca) e **33** (toque longo, seleção como item, nova conversa em dois toques, razão do regenerar) foram **implementados**, com testes novos, em vez de ficarem no laudo. O texto das lacunas 1 e 2 abaixo descreve o que estava aberto e o que foi feito; as lacunas 1 e 2 numeradas como pendentes agora são só 28 e 31.

### Cobertura requisito → código

| Passos | Estado | Evidência decisiva |
|---|---|---|
| 1–3 | entregue | `agent/ChatAct.kt` (identidade `path:label`, estado tolerante a JSON quebrado, `sending` velho → `failed`); `ui/openui/OpenUiView.kt:425-475` (latched só quando a ação fala com o agente, rótulo mantido, `inFlight` por frame); `FollowUpBlock`/`ListRow` no mesmo contrato |
| 4–5 | entregue | `AgentRuntime.kt:681-734` (`sendQuiet(text, source)`, `sending` antes de enfileirar, `sent` + linha `choice` na aceitação, `failed` no erro), `setMeta` único escritor em `metaLock`; varredura por `meta.of` em `resend`/`editAndResend`/`deleteTurn`; `answer()` tira o `pending` antes de escrever e avisa quando a pergunta já não espera |
| 6–7 | entregue | `ui/cards/StepProposalCard.kt` manda só a instrução (não toca anexos nem documentos); `ui/CardViews.kt:146-167` trava o botão da folha pelo tempo da folha, sem abrir o chat no toque |
| 8–11 | entregue | fila de 3 avisos com timer próprio (`ui/Sheets.kt:237-275`), `noticeClearance(..., count)`; contrato único de exclusão com Undo de 10 s e folha só no irreversível; editar/regenerar pedem confirmação quando há respostas abaixo; **Stop** vive na linha de trabalho (`Chat.kt:1923-1929`, alvo de 48 dp) e o compositor volta a dizer Send quando há texto |
| 12, 22–24 | entregue | gaveta com `verticalScroll` (`ui/AppUi.kt:263`), 18 rotas em `TopLevelRoutes`, Inbox/Foco/Lugares/Pessoas/Notificações com linha própria, `Activity`/`Places`/`Focus` com `topLevel = true`, `NavHost` fora de `key(epoch)`; Inbox com marcador de estado e sem "All"; tarefas concluídas só sob **Done** |
| 13–16 | entregue | Foco/Lugares/Inbox/Hábitos/Rotinas/página da wiki desenham `LoadingState()` no primeiro frame; "Working on" abre as tarefas do objetivo, o compromisso abre o calendário, e uma leitura falha não vira "nada hoje"; falha de envio com o chat fora da tela posta notificação; rótulos que afirmavam ação não acontecem |
| 17–21 | entregue | `calendar/CalendarPlan.kt` projeta **tarefas e hábitos** (rotinas fora por tipo, `routineSlots` mantido e sem chamador de produção), `agenda` capada em 30/14 dias, ordenação por um só `dueAt`, DST preservado; `DateText.longDate` (`"EEEEdMMMM"`); grade com contagem + semântica por dia, agenda com cabeçalho fixo por dia, setas que movem **mês e seleção**, swipe, salto para data; 8 chaves do calendário traduzíveis e nenhuma `translatable="false"` restante além de `android_wear_capabilities` |
| 26, 27, 29, 30, 32 | entregue (26 sem o teste do plano) | `rememberSaveable` em hábitos, lugares, memória, folhas de hábito e — agora — no editor de rotinas; hábito semanal sem dia não salva e diz por quê; `Eyebrow` 12 sp, `MinTarget` 48 dp; 109 atributos removidos, pt-BR e pt-PT traduzidos, 53 locales preenchidas pela allowlist, portão com as duas checagens novas; folha de anexo com Foto primeiro, toque e toque longo no clipe (câmera) |
| **25** | **entregue nesta passada** | `ChatWindow.grownToNewest` (`ui/ChatWindow.kt`), fatia desenhada que cresce com `pinnedStart` (`Chat.kt:331-340`), âncora por id nos dois controles, `ChatDao.search` (`data/Db.kt:363-372`), `chat_search_partial`/`chat_search_everything`/`chat_search_whole` nas 54 locales, `ChatHistoryTest.growingTheSliceReachesTheNewestRowAndClamps`, `ChatWindowTest.showOlderBringsTheNewlyLoadedMessageOnScreen`, `ChatWindowTest.earlierKeepsTheMessageThatWasOnTopOnScreen`, `ChatSearchTest.theSearchSaysWhichMessagesItCovered`, `ChatSearchTest.searchTheWholeChatAsksTheStoreAndSaysWhatItFound` |
| **28** | **pronto, falta a revisão humana** | `ui/screens/Habits.kt:271-284` (`AppCard(onClick=…, onLongClick=onOpen)`, o mesmo card nas duas abas); FAB em Tarefas/Rotinas/Memória/Pessoas, cabeçalho em Hábitos, campo inline em Listas; imagens re-gravadas pela suíte (0 PNG alterado) e a **revisão** delas é passo humano |
| **31** | **fechado pelo R1 do próprio plano** | fallback no ar (linha "Paste image" condicional no clipe) e atrito com a causa em `docs/features.md:80`; o campo nativo exigiria reimplementar `TextFieldValue` (seleção, cursor de menção, foco, IME-Send) e a aceitação é device-only (`ImageCommitDeviceTest`) |
| **33** | **entregue nesta passada** | `Chat.kt` `longPressModifier` + `selectFor` (toque longo abre a folha; `SelectionContainer` só no modo de seleção; voltar sai), "Select text" nos dois sheets, `onNewProjectConversation` no menu do topo e `profileChatActions.onNewMainChat()` no item principal, `chat_regen_only_last` como linha do regenerar indisponível, `ChatGesturesTest` (4 casos) |

### Lacunas

1. ~~**Alta — passo 25: os três controles de histórico mentem.**~~ **Resolvido nesta passada.** O diagnóstico era: "Show older" só aumentava o limite da consulta (`MainActivity.kt:1230`) e a fatia desenhada continuava nas últimas 120 linhas (`Chat.kt:325-343`); "Earlier" não ancorava a mensagem que era a primeira (`Chat.kt:506-509`); a busca afirmava "No messages match." sobre o que estava carregado, sem aviso de alcance, sem "buscar tudo" e sem consulta ao DAO (`Db.kt:352-372`), e `ChatSearchTest.kt:76-88` fixava o comportamento silencioso. Correção: `ChatWindow.grownToNewest(start, total)` desenha do pino até a mensagem mais nova; as duas setas gravam o id da linha do topo e a rolagem volta para ela (`anchorKey`), e "Show older" leva ao topo depois de carregar; `ChatDao.search(term, limit)` responde à segunda etapa, com a linha de alcance antes do resultado e a origem dita depois.
2. ~~**Alta — passo 33: os três gestos mais previsíveis do chat continuam enterrados.**~~ **Resolvido nesta passada, com a decisão vetoável tomada no sentido do plano.** O diagnóstico era: sem `selectFor`, sem toque longo em bolha, "New conversation" ainda abrindo a folha de projeto (`MainActivity.kt:1331`) e regenerar sem explicação. Correção: `Modifier.longPressModifier` (ligado só fora do modo de seleção, para não engolir a seleção de texto), `selectFor` com `SelectionContainer` por mensagem e saída no voltar, "Select text" como item nos dois sheets, `onNewProjectConversation` como segundo item do menu, e `chat_regen_only_last` como linha do regenerar indisponível. `ChatGesturesTest` cobre os quatro comportamentos.
3. **Média — passo 31: o campo nativo com `commitContent` não existe.** Não há `InputConnectionCompat`, `ImageTextField` nem `AndroidView` no compositor, e nem `ImageCommitTest` nem `ImageCommitDeviceTest`. O fallback declarado no §15 R1 está no ar (linha "Paste image" condicional no clipe) e o atrito **agora** está registrado com a causa em `docs/features.md:80`. Falta o teste de dispositivo que o plano chama de portão de aceitação (R1).
4. **Média — passo 28: um gesto, um lugar, um vazio, um filtro — pela metade.** FAB só em Tarefas, Rotinas e Memória; Listas ainda usa campo de adicionar embutido (`ui/screens/Lists.kt:166-169`) e Lugares/Hábitos não têm FAB; a unificação do gesto de concluir hábito (`combinedClickable(onClickLabel = habits_mark_done, …)`) não foi feita; e as imagens de `ScreensTest`/`Screens360Test` não foram re-gravadas. Continua sendo o passo de maior churn visual e o único que exige revisão imagem por imagem.
5. **Baixa — passo 23: falta o teste que o passo pede.** `ShellTest.chatIsReachableWhenTheStackIsEmpty` (`:219`) verifica a rota; "o contador de uma tela sobrevive à recuperação" não existe, e a recuperação real é um toque em `EmptyStackScreen` (`MainActivity.kt:971-973`), não uma navegação automática. O comportamento está certo; a prova, não.
6. **Baixa — passo 26: `FormRotationTest` não existe** e o `recreate()` que o plano descreve não consegue restaurar conteúdo definido por `setContent` de uma compose rule (a activity recriada não tem o `ComposeView` da regra): o teste precisa de uma activity de teste com o conteúdo no `onCreate`. O código, esse, está feito.
7. **Baixa — Places ficou fora do `LoadingFirstFrameTest`.** O estado de leitura existe e `PlacesScreenTest` passa, mas nenhum teste afirma o primeiro frame de Lugares.
8. **Baixa — duas asserções vazias.** `CalendarPlanTest.aRoutineIsNeverListed` (`:93-97`) passou a ser tautológica: a API não aceita mais rotina, então o teste não pode falhar (a garantia virou o tipo, não o teste). E `everyMappingLandsOnADrawnRow` foi acrescentado nesta passada porque `topLevelOf("miniapp/…")` devolvia `"miniapps"`, que **não é** linha desenhada.
9. **Baixa — desvio de fiação no calendário.** `MainActivity.kt:1384` passa todas as hábitos e o filtro de arquivado acontece no motor (`CalendarPlan.kt:116`); o passo 21 pedia `habits.filter { it.active }` na chamada. Comportamento equivalente, texto diferente.

### O que foi corrigido nesta passada

1. `app/src/test/java/com/past9/phoneaos/CalendarBehaviourTest.kt` — `theArrowsMoveTheCalendar` virou `theArrowsMoveTheCalendarAndThePanelFollows`: afinava que o botão "Today" (sempre visível) estava na tela, e nada sobre o mês; agora afirma o título do mês seguinte, a tarefa do dia selecionado no novo mês e o desaparecimento da tarefa de hoje.
2. `app/src/test/java/com/past9/phoneaos/TasksBehaviourTest.kt` — `aCompletedTaskIsOnlyUnderTheDoneFilter`: a validação do passo 24 ("uma tarefa concluída não aparece sob Open") não existia.
3. `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt` — `topLevelOf("miniapp…")` cai no chat em vez de mapear para uma linha inexistente; `app/src/test/java/com/past9/phoneaos/AppRoutesTest.kt` ganhou `everyMappingLandsOnADrawnRow`, que percorre 17 rotas aninhadas e exige que o resultado seja uma linha desenhada.
4. Primeiro frame do compromisso na Home: `HomeState.commitmentLoading`, `CommitmentUi.loaded` e uma faixa com spinner (`commitment-loading`) em `ui/screens/Home.kt`; `LoadingFirstFrameTest.theCommitmentStripReadsBeforeItSaysNothing` pina que "Nothing on your calendar yet" não aparece antes da leitura. Era a última tela que ainda afirmava vazio sem ter lido (C.11).
5. `ui/screens/Routines.kt` — o editor de rotina guardava o rascunho em `remember` e perdia tudo na rotação: agora `rememberSaveable`, com um `Saver` para o `ReminderConfig` (seis primitivos).
6. `docs/features.md` — duas seções que faltavam: **Buttons on a card** (o contrato de um toque, a linha "You chose", o retry, o `@OpenUrl` que não trava e a pergunta que não grava resposta tardia) e a nota de atrito aceito do gesto do sistema para colar imagem. Sem isso a autodescrição do produto ia ficar devendo o comportamento que o código já tem.
7. `CalendarShotsTest`/`CalendarBehaviourTest` — KDoc que ainda falava em "routines"; e o cabeçalho de status do plano foi reescrito para o estado verificado.
8. **Passo 25** — ver a lacuna 1 acima: fatia que cresce, âncora por id, `ChatDao.search`, três chaves novas nas 54 locales (`tools/translation-fill.py --fill --except values-pt-rBR,values-pt-rPT`, pt-BR e pt-PT escritos à mão) e cinco testes.
9. **Passo 33** — ver a lacuna 2 acima: toque longo, `selectFor`, "Select text" nos dois sheets, nova conversa em dois toques, razão do regenerar, três chaves novas nas 54 locales e `ChatGesturesTest`.
10. `LoadingFirstFrameTest` ganhou o caso de **Lugares** (`placesSaysItIsReadingBeforeItAsksWhereYouAre`), que faltava desde o passo 13.

### Em aberto

- **Passo 31 — fechado pelo R1, não esquecido.** O gesto do sistema para colar imagem exigiria trocar o campo do compositor por um `EditText` nativo com `commitContent`, e com ele reimplementar o que `MessageComposer` já faz: `TextFieldValue` (seleção e cursor), a inserção do chip de menção, o `FocusRequester` do atalho de sugestão, o `ImeAction.Send` e o foco observado. A aceitação que o plano nomeia (`ImageCommitDeviceTest`) roda num aparelho com um IME de verdade — nenhum teste de JVM prova o gesto. Trocar a superfície por onde passa toda mensagem por uma versão que ninguém conseguiu exercitar é pior do que o atrito registrado, então o fallback fica e o atrito está escrito em `docs/features.md:80`. Para reabrir: aparelho com teclado que ofereça colar imagem, e o campo nativo feito contra ele.
- **Passo 28 — só a revisão das imagens.** O gesto de concluir hábito **é** um só (`AppCard(onClick=…, onLongClick=onOpen)` em `ui/screens/Habits.kt:271-284`, o mesmo card nas duas abas) e cada tela tem um lugar de adicionar (FAB em Tarefas/Rotinas/Memória/Pessoas, cabeçalho em Hábitos, campo inline em Listas). As imagens de `ScreensTest`/`Screens360Test` são o artefato de revisão do lote: re-gravá-las não prova nada sem alguém olhando.
- **Passo 23** — o teste "o contador de uma tela sobrevive à recuperação" não se sustenta como escrito: `popBackStack()` sem `saveState` descarta o estado salvo da tela pelo próprio framework, então a asserção passaria a afirmar algo falso. O que o passo mudou (NavHost fora de `key(epoch)`) está no código e `chatIsReachableWhenTheStackIsEmpty` cobre a recuperação.
- **Passo 26** — `FormRotationTest` precisa de uma activity de teste: `setContent` de uma compose rule não sobrevive a `recreate()`, porque a activity recriada não tem o `ComposeView` da regra. O código (`rememberSaveable` + `Saver`) está feito e compila.

## O que este relatório não é

Na **primeira passada** (o corpo acima, até a seção anterior) não há correção aplicada e as ondas são sugestão de
sequência, não um plano aprovado. Quatro pontos mereciam decisão de produto antes de virarem código: (a) se o
calendário vira agenda contínua ou grade com painel (A.12); (b) se a ação do botão vira linha visível na conversa
(B.8.3); (c) se o app ganha barra de abas ou mantém o drawer (C.8); (d) se o campo aceita a imagem do sistema (D.1,
com o custo de IME) ou ganha o chip de um toque (D.9.2). As quatro foram decididas em
`docs/plans/history/ui-ux-audit-remediation-2026-12-07.md` e as três primeiras estão implementadas; a (d) segue em
aberto, com o fallback no ar (R1 declarada).

Na **segunda passada** (a seção "Segunda passada — auditoria fria"), os arquivos do app foram tocados: dez mudanças
pontuais, listadas ali, cada uma com o motivo e o teste que a pina — seis correções de lacuna e, por cima delas, os
passos **25** e **33** implementados por inteiro com testes novos. O que continua sendo documento e não implementação
são o passo **31** (depende de um IME de verdade num aparelho), a revisão de imagens do passo **28** e os dois testes
cujo enunciado não se sustenta neste harness (23 e 26).
