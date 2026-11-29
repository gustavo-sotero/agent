# Auditoria de UI/UX — parte 1: tarefas, lembretes e data/hora

Escopo: `app/src/main/java/com/past9/phoneaos/ui/` (42 telas em `ui/screens/`), com foco no que o usuário
apontou: criar tarefa manualmente e configurar lembrete. Gerado a partir do código na branch
`feat/smart-insistent-reminders`. Nenhuma correção aplicada. A varredura do resto do app está na parte 2,
no fim deste arquivo.

## Resumo

As duas queixas têm a mesma causa: **a interface trata data/hora como um conjunto de atalhos opinativos,
não como um dado que o usuário controla**. O modelo de dados já suporta horário exato, som, intervalo entre
tentativas, número de tentativas e urgência — a tela não expõe nada disso. Pior: o atalho escolhido é
regravado por cima do horário real ao salvar, o que apaga horários sem avisar.

## P0 — perda de dados

### 1. Salvar uma tarefa existente reescreve o horário

- `ui/screens/Tasks.kt:383-393` (`dueId`) converte um `dueAt` de volta para um chip olhando **só a data**.
- `ui/screens/Tasks.kt:396-406` (`dueChoice`) converte o chip de novo em timestamp com hora fixa.
- `TaskSheet` (edição) chama `onSave` com `dueChoice(due)`, mesmo se o usuário não tocou nos chips.

Efeito: tarefa para amanhã 14:00 → salva como amanhã 09:00. Qualquer outro dia → próxima segunda 09:00.
Sem aviso, sem diff, sem como desfazer.

### 2. Não existe seletor de data nem de hora

- `AddTaskSheet` (`Tasks.kt:409-443`): apenas 5 chips — nenhuma / hoje / amanhã / fim de semana / próxima semana.
- `TaskSheet` (`Tasks.kt:262-380`): os mesmos 5 chips na edição.
- Nenhum `DatePicker`/`TimePicker` no módulo `ui` (busca sem resultados).

As horas são decididas pelo código e nunca aparecem: hoje = 18:00 (ou agora+2h se já passou das 18:00),
amanhã = 09:00, fim de semana = sábado 09:00, próxima semana = segunda 09:00.

### 3. O que o banco guarda e a tela nunca deixa configurar

`data/Db.kt` (`TaskRow`) já tem `reminderSound`, `reminderRepeatMin`, `reminderMaxTries`, `urgent`,
`scheduledAt`, `estimateMin`, `difficulty`, `prereq`. Nenhum código de UI escreve `reminderSound`,
`reminderRepeatMin` ou `reminderMaxTries` — são campos mortos na prática.

## P1 — ambiguidade

### 4. "gentle / normal / insistent" não dizem nada

`Tasks.kt:357-378` e `Habits.kt:396-405` usam chips com esses adjetivos crus. O comportamento real
(`triggers/ReminderEscalation.kt`) é: 1 toque / a cada 5 min até 3 vezes / a cada 2 min até 5 vezes,
teto de 6 h, e o insistent fura o Não Perturbe. Nada disso aparece na tela.

O design system já tem o padrão certo (`ui/Sheets.kt`: `ChoiceCard` com linha de descrição, usado no
editor de rotinas) — só não é usado aqui.

### 5. Lembrete oferecido quando não há horário

Os chips de lembrete aparecem mesmo com `dueAt == null`, quando não existe nada para lembrar.

### 6. Commit misto dentro da mesma folha

Escolher a intensidade do lembrete grava **na hora** (`actions.onReminder`), enquanto título, data,
estimativa, dificuldade e pré-requisito só gravam no botão Salvar. Mesma tela, duas regras, sem indicação.

### 7. Adiar tem duração fixa e invisível

- `TaskSheet`: "Later" = 60 minutos fixos.
- `Inbox.kt:167`: "Snooze" = 60 minutos fixos, sem dizer quanto tempo.

### 8. O horário 09:00 é escondido na exibição

`ui/TaskPresentation.kt:25-28` (`dueLabel`): mostra só a data quando a hora é exatamente 09:00.
Como 09:00 é justamente o padrão invisível, a lista não distingue "amanhã 09:00" de "amanhã, qualquer hora".

## P1 — texto livre no lugar de controle

| Tela | Campo | Evidência |
| --- | --- | --- |
| Rotinas | "Date and time" em ISO digitado (`2026-10-06T07:30`) | `Routines.kt:254` |
| Rotinas | Horários só em presets (06/07/08/12/18/21 etc.) | `Routines.kt:233`, `:251` |
| Rotinas | Intervalo só em presets (15/60/180/360/720/1440) | `Routines.kt:253` |
| Hábitos | "At" em `HH:mm` digitado; se falhar o parse, cai em 08:00 sem avisar | `Habits.kt:392` |
| Pessoas | Data de nascimento em linguagem natural digitada | `Person.kt:232` |
| Tarefas | "Estimate (min)" numérico livre | `Tasks.kt` (edição) |
| Tarefas | "After (a step)" pede o título de outra tarefa, digitado | `Tasks.kt` (edição) |
| Ajustes | Um campo de texto genérico para qualquer valor | `Settings.kt:366-370` |
| Confiabilidade | Horário de silêncio só em 3 presets | `Reliability.kt:139-150` |

## P2 — hierarquia e ação

- `TaskSheet` termina com seis botões de peso igual (Focar 25 min, Planejar meu dia, Perguntar ao agente,
  Dividir em passos, Editar, Excluir). Nada indica qual é a ação principal — e a de planejar tem o problema
  próprio descrito na parte 2, item 13.
- `Inbox.kt:161-170`: quatro ações por item (Virar tarefa, Adiar, Arquivar, Silenciar) sem explicar a diferença
  entre arquivar e silenciar.
- `Tasks.kt:89-90`: o FAB diz "Add todo" e o resto da tela fala em "task" — vocabulário inconsistente.

## Padrões por trás dos casos

1. **Preset disfarçado de escolha**: lista de chips fazendo o papel de seletor, com valores reais escondidos.
2. **Adjetivo sem contrato**: rótulo que é opinião (gentle/normal/insistent) sem descrever o comportamento.
3. **Texto livre no lugar de controle**: ISO, `HH:mm` e números digitados à mão.
4. **Commit misto**: parte da folha salva sozinha, parte espera o botão.
5. **Dado que existe e a tela esconde**: som, repetição, tentativas, urgência.

## O que está bom (não mexer)

- `ChoiceCard` com descrição no seletor de tipo de rotina.
- Chips de dias da semana e de antecedência de aniversário (`Person.kt`).
- `AppSheet` como folha única e `SheetField` como campo padrão (`DesignTokensTest` garante).
- `TaskPresentation.kt` centralizando como uma tarefa é descrita em todas as telas.

---

# Auditoria de UI/UX — parte 2: o resto do app

Escopo: as 42 telas de `ui/screens/` mais o chassi em `ui/` (`AppUi`, `Components`, `Composer`, `ComposerPhotos`,
`ProjectSwitcher`). Cobre chat, onboarding, conexões, modelos, ajustes, telas automatizadas, notificações,
General, voz, foco, memória, perfis, pessoas, lugares, gravações, relatório, máquinas, navegador, relógio e wake
word. Gerado a partir do código, branch `feat/smart-insistent-reminders`. Nenhuma correção aplicada.

Nomenclatura: a tela que o código chama de `home` (rota `"home"`, `Home.kt`) é tratada aqui como **General**.
O app abre no chat (`NavHost(startDestination = ChatRoute)`, `MainActivity.kt:678`), então essa tela não é uma
home screen; os nomes de arquivo e de rota ficam como estão para não quebrar a busca no código. No app, o rótulo
da gaveta ainda diz "Home" (`home_tab_home`, `strings_screens.xml:67`).

## Resumo

Três raízes explicam quase tudo que aparece abaixo:

1. **O app decide e esconde a decisão.** 60 minutos de soneca, 25 de foco, 11 minutos de espera no compositor,
   900 ms de hold, 5 cartões na General, 150 dias de "NEW", 30 dias de histórico. Onde há um número, ele é fixo,
   e o usuário não vê nem muda.
2. **Toda tela é um terminal.** Erro não tem saída (nem retry, nem detalhe, nem link), estado vazio não tem ação,
   e destrutivo não tem confirmação nem desfazer. O caso estrutural: `EmptyState(title, line)` em
   `ui/Components.kt:209` não tem slot para botão — por construção, todo vazio do app é beco sem saída.
3. **A camada de texto e a de acessibilidade ficaram para depois.** Inglês fixo no Kotlin em ~30 pontos,
   controles sem nome para o TalkBack, alvos de 32–44 dp, separador `Â·` corrompido na tela General.

## P0 — o que impede concluir a tarefa

### 1. TalkBack não consegue enviar mensagem

`ui/screens/Chat.kt:1413-1434`: o botão de enviar é um `Box` com `pointerInput`, sem `clickable`, `semantics`
nem `role`. É o controle mais usado do app e ele não existe para leitor de tela. O mesmo alvo de 44 dp acumula
três significados: enviar, parar a geração e — com o campo vazio — nada.

### 2. Aprovação vinda do computador só oferece "No"

`HomeNeeds.kt:82` e `Home.kt:433` reconhecem aprovação apenas pelo prefixo `APPROVAL|` no texto. Linhas remotas
chegam com `kind == "approval"` (`remote/RemoteRows.kt:96`), caem no cartão de pergunta genérico e só têm "No".
O pedido não pode ser aprovado pelo celular. Além disso, `ApprovalSheet` (`ApprovalCard.kt:139`) existe e nunca
é usada; o cartão da General (`Home.kt:469`) só tem "Review and approve", sem recusar.

### 3. Sem chave ou assinatura, o app inteiro fica inacessível

`Onboarding.kt:135` não tem "configurar depois", e `MainActivity.kt:220` só sai do onboarding quando há
credencial. Não há como abrir a memória, as tarefas, os ajustes ou sequer ler o que é o app.

### 4. Pergunta de projeto não pode ser respondida

`ProjectChat.kt:182`: o `else` faz `Text(row.optString("text"))` e engole os kinds question, proposal, card,
report e activity. A pergunta aparece como texto morto, sem botões nem campo.

### 5. Gravações não podem ser ouvidas

`Recordings.kt:153-192`: a folha de uma gravação não tem play, pausa, seek, velocidade nem duração — o arquivo
não importa `MediaPlayer` nem `AudioTrack`. E `DictationFolder.forget(id)` (`voice/Recordings.kt:109`) nunca é
chamado: não há apagar, renomear nem compartilhar. O acervo cresce até 50 áudios / 500 notas / 600 MB e o
`prune()` de `LongDictation.kt:315` descarta sozinho, sem avisar.

### 6. Regras digitadas em formato de máquina, sem validação

- `MacroSheet.kt:81`: allowlist de intents em texto `action | package`; `AndroidIntents.kt:216-221` descarta a
  linha inválida em silêncio.
- `ScreenSheets.kt:278`: regras por app em `package | allow, ask ou never`; valor desconhecido cai em ASK
  (`ScreenModel.kt:127`) sem avisar.

O usuário acredita que a regra está valendo quando ela foi jogada fora.

### 7. Máquina é salva antes de ser testada

`Machines.kt:187-189` grava na hora (`MainActivity.kt:1455`) e só depois testa. Host errado fica na lista. Ao
editar e trocar senha por chave, o segredo antigo é mantido (`MainActivity.kt:1457-1458`) e a conexão falha sem
dizer por quê — o motivo real está em `status[m.id]` e o tile mostra só "can't reach" (`Machines.kt:145`).

### 8. Navegador é um beco sem saída

`Browser.kt:52-63`: sem recarregar, voltar ou avançar (`BrowserEngine.back()` existe), e página em branco não
tem saída. `lastError` e `notice` (`Browser.kt:45-86`) nunca chegam à tela. Duas saídas parecidas com efeitos
opostos: a seta fecha sem responder e "Hand back" responde "Done" (`Browser.kt:54/63`).

### 9. Voz sem saída quando o microfone é negado

`Voice.kt:148-149`: negar com "não perguntar de novo" não oferece rota para os Ajustes. `Voice.kt:226-250` não
tem "parar de falar" nem mostra a duração da chamada. `Voice.kt:160/175` esconde transcrição e última resposta
justamente quando há aprovação ou pergunta na tela.

### 10. Ações destrutivas em um toque

| Ação | Efeito | Evidência |
| --- | --- | --- |
| Desligar o switch de um app em Notificações | apaga o histórico do app na hora | `Notifications.kt:99`, `MainActivity.kt:761` |
| "Delete runtime" | apaga centenas de MB | `Settings.kt:221` |
| "Remove Composio key" | derruba todas as conexões | `Connections.kt:261` |
| "Keep one" | desconecta as cópias sem perguntar | `Connections.kt:223` |
| Desconectar conta / apagar perfil | imediato | `Connections.kt:140`, `Profiles.kt:177/272` |
| Apagar uma gravação de tela | sem confirmação (apagar todas confirma) | `ScreenRunsSheets.kt:161` |
| Remover site isolado | imediato, sem restaurar padrão | `BrowserSheet.kt:82-85` |
| "Forget" wake word | um toque | `WakeWordSheet.kt:239-240` |
| Desparear relógio | botão primário, imediato | `WatchPair.kt:173/179` |
| Esquecer memória | um toque, sem desfazer | `Memory.kt:284` |
| Dispensar helper (swipe) | mata o trabalho em curso, rótulo "Dismiss" nos dois lados | `Profile.kt:110-122` |

### 11. Foco só existe em 25 e 50

`Focus.kt:102-109`: apenas chips 25/50, embora `FocusPlan` aceite 5..120 e `MainActivity.kt:912` force 25.
Estender é sempre +5 (`Focus.kt:150`) e, no teto, o botão não faz nada. `FocusPlan.presets` (25/5, 50/10) nunca
é exibido.

### 12. Soneca e adiamento sempre na mesma duração

`HomeNeeds.kt:121-126` oferece só 1 h, 18:00 e 08:00 (horários literais); `Inbox.kt:167` adia 60 min fixos sem
dizer quanto. Já registrado na parte 1 (`TaskSheet` "Later" = 60 min).

### 13. "Plan my day" termina em um "Apply" que não diz o que faz

O botão existe em quatro lugares: folha da tarefa (`Tasks.kt:298-300`), rodapé da timeline da General
(`Home.kt:371-373`), bloco de compromisso vazio (`Home.kt:382-389`) e lista de tarefas (`MainActivity.kt:913`).
Os quatro abrem a mesma folha — `AgentSheet` sem título, cujo único cabeçalho repete o texto do botão,
"Plan my day" (`PlanProposalCard.kt:50`), seguido da data, dos blocos ("1. Tarefa 09:00–09:25"), das linhas do
que não coube e de um botão grande **Apply** (`:73-77`).

Nada na folha diz:

- de onde vêm as horas: janela de trabalho de `settings.workHours()` (padrão 09:00–18:00, `Settings.kt:229-234`),
  intervalo de `planBufferMin()` (10 min, `:240`), duração padrão de `defaultTaskMin()` (25 min, `:239`) e os
  eventos do calendário (`tools/PlanTools.kt:37-54`);
- que o Apply **escreve no banco**: `scheduledAt` em cada tarefa agendada (`PlanTools.kt:63`), apaga a programação
  das tarefas que saíram do plano (`:65-75`) e **substitui** o plano do dia (`:76`, `version = 1` fixo — reaplicar
  não guarda histórico);
- que o efeito aparece fora dali: linha "Scheduled …" na tarefa (`Tasks.kt:350`, `Home.kt:489`) e bloco de
  timeline na General (`Home.kt:272-274`);
- que não há como desfazer: o retorno é um aviso "Plan applied" que some sozinho (`MainActivity.kt:710-716`,
  `:920-926`; string `plan_applied`).

Por isso "Apply" parece não fazer nada:

1. **Sem estado vazio.** Sem tarefa aberta, a proposta vem sem blocos e a folha fica só a data e o Apply,
   habilitado, gravando um plano vazio (`PlanProposalCard.kt:54` faz `forEach` sobre a lista vazia).
2. **Sem carregamento nem erro.** A folha só é composta quando `planProposal != null` (`MainActivity.kt:705/915`);
   entre o toque e a resposta não há spinner, e uma falha em `openPlan()` (`:607-611`, sem `try/catch`) deixa
   `planSheet = true` sem folha nenhuma — o toque parece morto.
3. **Sem retorno no lugar do toque.** Aplicando a partir da folha da tarefa, a folha fecha e a tela de origem
   não muda; o único sinal é um toast transitório.

Direção: título próprio ("Seu dia, quinta 26"), uma linha com o contrato ("3 tarefas, 09:00–12:10, janela
09:00–18:00, intervalo 10 min"), o que ficou de fora e por quê, um verbo no botão ("Agendar estas 3 tarefas") e
desfazer; sem blocos, um vazio que explica o motivo em vez de um Apply que grava nada.

## P1 — ambiguidade e falta de controle

### 14. Números fixos que o usuário não vê

- `ui/Composer.kt:147`: `BOX_GIVE_UP_MS = 660_000` — a caixa desiste depois de 11 minutos.
- `ui/Composer.kt:46`: documento cortado em 30.000 caracteres; `:50`: no máximo 12 páginas.
- `Chat.kt:1196`: texto cortado em 600 caracteres, sem "ver mais".
- `Chat.kt:835`: saída de comando `takeLast(8)`, sem expandir nem copiar.
- `Chat.kt:1156`: chip "Sent to X" cortado em 240 dp.
- `Home.kt:150`: `take(5)` sem dizer que há mais. `Home.kt:153-156`: `focusNextOnly` reduz a General a um item, sem
  banner nem como desligar.
- `Notifications.kt:74`: `take(6)` sem contagem. `Notifications.kt:44` e `Settings.kt:449` dizem "a week" mas a
  retenção é de 30 dias.
- `Connections.kt:202/241`: `take(80)` e `take(150)` sem "X de Y". `Memory.kt:105`: recall cortado em 200.
  `Places.kt:73-78`: limite de 50 lugares silencioso. `Profile.kt:78`: `take(6)`.
- `ModelPicker.kt:30`: "NEW" é uma janela fixa de 150 dias comparada como string.

### 15. Dois lugares, dois comportamentos para a mesma ação

- Aprovar: um toque no cartão (`ApprovalCard.kt:174-181`), hold de 900 ms na chamada de voz (`Voice.kt:313-337`)
  e no chat (`Chat.kt:1119`). O botão maior (weight 1.4 vs 1) é o da ação irreversível.
- "Stop": três significados em `ScreenSheets.kt:340` vs `:471`, `Focus.kt:151/197`.
- "Dispensar/limpar": "Dismiss", "clear" e "Not needed" para a mesma coisa (`Home.kt:257/167`,
  `HomeNeeds.kt:147`).
- Nova conversa: `MoreVert` no chat (`Chat.kt:467`) vs `RestartAlt` + confirmação no projeto
  (`ProjectChat.kt:138`).
- Expandir: long-press nos cartões de necessidade (`Home.kt:261`) vs `MoreVert` visível no to-do.
- "Focus": o botão do cabeçalho (`Home.kt:284`) abre o timer — dois conceitos, um rótulo.

### 16. Adjetivo sem contrato, de novo

`Habits.kt:396-405` repete gentle/normal/insistent sem explicar (parte 1, item 4). `WakeWordSheet.kt:215-216`
usa "Strict/Balanced/Easy" em inglês. `ScreenSheets.kt:286` diz "Locked" sem explicar o risco.
`Connections.kt:162` diz "N apps" contando contas, não toolkits.

### 17. Erro sem saída

- `ProjectChat.kt:83/165`: falha de leitura vira texto vermelho no topo e `loaded = true` mata spinner e vazio;
  sem retry, sem detalhe.
- `ProjectChat.kt:149`: stop descarta o resultado e não chama `onFailed`.
- `ProjectChat.kt:239`: falha ao carregar fotos é silenciosa.
- `ProfileProjects.kt:51`: falha não capturada → "reading" para sempre.
- `Chat.kt:263`: tocar numa citação com `withTimeoutOrNull(1500)` e a mensagem não carregada = nada acontece.
- `Chat.kt:1136`: erro do turno é só texto, sem retry, detalhe nem dispensar.
- `Machines.kt:256` + `MachineTools.kt:32` + `Ssh.kt:63`: exceção crua em inglês.
- `ModelRoutingSheet.kt:72`: sem chave, texto morto; `:93`: erro técnico (`it.message`) e o único retry é trocar
  de provedor.
- `Connections.kt:211`: erro sem ação. `HelperRoster.kt:66`: idem.
- `WakeupsSheet.kt:56-58`: testes seguem ativos com canal fechado e erro cru em inglês.
- `WakeWordSheet.kt:124`: `onFailed = { trying = false }` ignora a mensagem.
- `SubSetup.kt:100-106`: `signingIn` sem cancelar, reabrir ou repetir.
- `ScreenRunsSheets.kt:235`: erro de "salvar como aprendido" no fim de uma folha longa; limite de 60 passos só
  no final; nomes automáticos ("text", "text2").

### 18. Texto livre onde caberia controle

| Tela | Campo | Evidência |
| --- | --- | --- |
| Macros | allowlist `action \| package` | `MacroSheet.kt:81` |
| Telas automatizadas | regras `package \| allow, ask, never` | `ScreenSheets.kt:278` |
| Máquinas | host sem validação (`isNotBlank`), duplicatas permitidas | `Machines.kt:205-208` |
| Onboarding | provedor "Other" com modelo em texto livre, sem dica | `Onboarding.kt:517` |
| Ajustes | um campo genérico para qualquer valor | `Settings.kt:366-370` |

### 19. Commit misto e validação fora de ordem

- `Onboarding.kt:480`: `saveCustom` antes de `testKey` — configuração meio-salva quando a chave é inválida.
- `Onboarding.kt:534`: lista vazia mostra `defaultModel` mas `saveModel` só roda com item; o primeiro turno sai
  no modelo errado.
- `Onboarding.kt:477`: o default silencioso é o modelo mais novo — normalmente o mais caro.
- `Onboarding.kt:135`: voltar um passo perde o que foi digitado.
- `Settings.kt:367`: folha de nome com `primaryEnabled = true`, salva vazio.
- `Machines.kt:187-189`: salva antes do teste (item 7).
- `ScreenLearnedUi.kt:79`: Save desabilitado sem motivo (slug em uso).

### 20. Onboarding conta uma história que não é a do app

`Onboarding.kt:114-119`: seis bolinhas sem texto e o passo SUB reusa o índice do passo KEY. `:243`: o nome é
obrigatório embora seja cosmético. `:474`: mínimo de 11 caracteres só como botão desabilitado, enquanto
Composio aceita >8. `:676`: o resultado da permissão de notificação é descartado.

### 21. Conexões não podem ser retomadas nem testadas

- `Connections.kt:317`: conexão pendente é só uma pill "Finish sign-in"; a linha abre as regras e no remoto o
  `onOpen` é `{}` — não retoma o OAuth.
- `Connections.kt:152`: a pendente reaparece como "Connect" e dispara um segundo OAuth.
- `Connections.kt:313`: o que a conexão faz só aparece antes de conectar.
- `Connections.kt:68-99`: nenhuma ação "Testar".
- `Connections.kt:194`: linha com chevron que não faz nada no remoto.

### 22. Ajustes e telas automatizadas sem busca nem hierarquia

`Settings.kt:181`: ~40 linhas num scroll único, sem busca. `Notifications.kt:43/92`: busca só no label, sem
estado vazio. `ScreenRunsSheets.kt:327/301`: pickers com todos os apps, sem busca. `Profiles.kt:190-206`: contas
sem busca. `People.kt:45-52`: ordem fixa, sem busca, sort nem favorito; `:86-93`: sem virtualização para
importações de até 500 nomes.

### 23. Memória sem operações

`Memory.kt:212-229`: nenhuma ação por linha nem seleção; apagar exige três toques e não existe "apagar tudo".
`:239-241`: a origem (user/agent/import) nunca aparece. `Memory.kt:146` + `remote/DataOps.kt:36-37`: títulos
duplicados, e `MemoryDao.byTitle` existe sem ser consultado.

### 24. Perfis e lugares incompletos

`Profiles.kt:52-89`: sem duplicar, importar ou exportar. `:254-265`: novo perfil sem cancelar.
`Places.kt:157-183`: só nome e raio; endereço vem sempre do GPS, sem mapa nem edição; `fix == null` fecha a
folha sem mensagem (`:108`). `Places.kt:145-147`: só o gatilho de tarefa tem switch.

### 25. Pessoas não têm contato

`People.kt:34-42` e `people/People.kt:47-57`: a pessoa não tem telefone nem e-mail, e "Call" (`Person.kt:83`)
apenas registra um log.

### 26. Wake-ups só existem para o agente

`WakeupsSheet.kt:38-67` não lista, cria nem cancela wake-ups: só as tools `wake_schedule`/`wake_list`/
`wake_cancel`. `wakeup/WakeModel.kt:11-23` tem só `ringAt`, sem recorrência nem dias.

### 27. Gravação de tela sem escolhas

`ScreenRunsSheets.kt:53`: sem resolução, qualidade ou duração (as constantes estão em `ScreenSheets.kt:332/463`;
os cortes de 400 quadros / 600 passos em `ScreenRuns.kt:103-104`; 150 MB / 40 execuções em `:38`).
`:141`: `aspectRatio(0.45f)` fixo, sem zoom, 1100 ms por passo. `:100`: não dá para apagar uma nem selecionar
várias — `totalBytes()` existe e não é usado. `:67`: a linha "learned apps" não é clicável (`onLearned` nunca
usado). `ScreenSheets.kt:381`: o teste sempre abre `com.android.settings`.

## P2 — polimento que o usuário sente

- `Settings.kt:189/195/198`: separador corrompido — a tela General imprime `Â·`.
- `Chat.kt:1454`: o nome do modelo só aparece com foco ou rascunho; `ProjectChat.kt:158`: nunca aparece.
- `Chat.kt:785`: nenhuma bolha mostra horário, apesar de `createdAt` existir.
- `Chat.kt:351` e `ProjectChat.kt:163`: sem busca no histórico (120 e 20 por página).
- `Chat.kt:700`: resposta sem long-press para copiar, compartilhar ou regerar.
- `Chat.kt:1409`: swipe para cima responde em voz — gesto invisível.
- `Chat.kt:1084`: arquivo só tem Salvar e Abrir, sem Compartilhar.
- `Chat.kt:361`: "Earlier messages" sem posição ("120 de 900") nem atalho para o início.
- `Chat.kt:1371`: tocar no corpo de um `InputChip` remove o anexo, sem desfazer.
- `Chat.kt:500/521`: quatro sugestões fixas, e tocar numa ideia envia na hora.
- `Chat.kt:851`: screenshot com `heightIn(max = 420.dp)` e Crop sem clickable — o trecho cortado fica
  inalcançável.
- `ProjectChat.kt:59`: `remember` sem chave vaza linhas entre conversas (`Mentions.merge`).
- `ProjectChat.kt:103`: delay fixo de 900/400 ms por tipo de rede.
- `Home.kt:190` e `:508/500`: `uppercase()` quebra a ordem do locale; contentDescription literal "More" e
  checkbox sem nome.
- `HomeNeeds.kt:296-298`: a folha não mostra quem pediu nem por quê.
- `LiveCallParts.kt:61-65`: `replaceFirst("Voice call", "Live voice")` e " · N hand-off(s)" quebram fora do
  inglês.
- `Voice.kt:62`: provedor "system" esconde a escolha de voz. `:143`: microfone pedido ao abrir, sem explicação.
  `:145`: back encerra a chamada sem confirmar. `:354`: linha sempre clicável que às vezes não faz nada.
- `AssistantSheet.kt:66-69`: sem como desfazer o papel de assistente. `:94`: desligar a leitura não grava
  `AssistPrefs`. `:103/143`: bloco desabilitado sem explicar.
- `ApprovalCard.kt:205-209`: `Fact` com `width(84.dp)` fixo.
- `Report.kt:22-57`: sem índice, período ou regerar; entrada única `report?path=`. `:33-34`: sempre remove a
  primeira linha. `:50`: `replace(Regex("[^A-Za-z0-9 ._-]"))` apaga acentos. `:60-63`: mesma cor para sucesso e
  erro — arquivo ilegível parece "sumiu".
- `Profile.kt:95`: stats passivos e contagem inexplicada; `:130-139`: linhas de memória sem `onClick`.
  `Profile.kt:52-57`: `PROFILE_GOALS_MAX` nunca usado.
- `Recordings.kt:70`: "min"/"s" em inglês; `:74-81`: estado "cancelled" sem texto.
- `Places.kt:150-152`: simular só "enter".
- `HelperRoster.kt:155`: tag cortada em 24 caracteres, sem contador.
- `Machines.kt:77-108`: sem histórico de comandos. `:224`: só colar bloco OPENSSH, sem importar chave do
  aparelho. `:99`: "Can't reach" sem hora nem re-testar. `:241-251`: "run without asking" liga em um toque sem
  explicar o risco.
- `WatchPair.kt:170-179/202-211`: sem "parear outro" nem estado de conexão. `:246`: câmera negada para sempre e
  nada acontece. `:237-239`: lanterna de 44 dp.
- `WakeupsSheet.kt:49`: "Reaches this phone" sem feedback.
- `MediaAppsSheet.kt:119-144`: mesmo ícone genérico para todos os players; `:136/140`: chips de 40 dp;
  `:145-146`: voltar ao automático é gesto escondido; `:86`: permissão continua "off" ao voltar dos Ajustes.
- `BrowserSheet.kt:96/200`: erros de validação em inglês cru.
- `Browser.kt:58-60`: cadeado https de 12 dp com contentDescription nulo; `:72-74`: rótulo de helper é
  `substringBefore('/')`.
- `ScreenSheets.kt:327`: cada `MotionEvent.MOVE` vira mensagem em `Channel.UNLIMITED` + RPC — o dedo continua
  mexendo, sem cancelar.

## Acessibilidade (transversal)

| Problema | Evidência |
| --- | --- |
| Enviar sem semantics: TalkBack não envia | `Chat.kt:1413-1434` |
| Alvo único com três funções (enviar/parar/nada) | `Chat.kt:1435` |
| Switch de app sem nome nem merge | `Notifications.kt:99` |
| Linha de passos clicável de ~32 dp, sem role | `Chat.kt:809` |
| Chip de projeto e X de 32 dp | `Chat.kt:1238` |
| Chips forçados a 40 dp | `Profiles.kt:216/252`, `MediaAppsSheet.kt:136/140` |
| Swatch de 44 dp sem contentDescription | `Profiles.kt:140-144` |
| Swatches sem `role`/`selected` | `Onboarding.kt:310/327` |
| Bolinhas de progresso sem semantics | `Onboarding.kt:118` |
| Textos de a11y em inglês | `ComposerPhotos.kt:75-87` |
| Cadeado de 12 dp sem descrição | `Browser.kt:58-60` |
| Checkbox e "More" sem nome | `Home.kt:500/508` |
| `uppercase()` sobre data localizada | `Home.kt:190` |

## i18n — inglês fixo no Kotlin

`Chat.kt:680/683/685/1261`, `AssistantSheet.kt:101-102/157/162/166/168`, `LiveCallParts.kt:76/82`,
`ui/Components.kt:227` (`relativeTime`: "just now", "min ago", "h ago", "d ago", usado em
`ui/ProjectSwitcher.kt:58` e `remote/MeshDevices.kt:45`), `ui/Composer.kt:168/183/188`, `ui/ComposerPhotos.kt:75-87`,
`People.kt:117` ("in N days"), `Recordings.kt:70` ("min"/"s"), `ScreenRunsSheets.kt:45/348` (unidades e o
`startsWith("Saved")`), `WakeWordSheet.kt:211/215-216`, `WakeupsSheet.kt:50/61`, `Machines.kt:256`,
`BrowserSheet.kt:96/200`, `Connections.kt:320` (enum "Failed"/"Expired").

## Padrões sistêmicos (somando às cinco da parte 1)

6. **Número mágico escondido**: 60 min, 25 min, 11 min, 900 ms, 5 cartões, 150 dias, 30 dias, 200 itens.
7. **Função que só existe para o agente**: wake-ups (`WakeupsSheet`), `ApprovalSheet`, `totalBytes()`,
   `onLearned`, `openCount`, `PROFILE_GOALS_MAX`, `DictationFolder.forget`.
8. **Destrutivo sem volta**: 11 ações na tabela do item 10.
9. **Erro sem saída**: 15 telas listadas no item 17; nenhuma tem retry + detalhe juntos.
10. **Duas regras para a mesma ação**: aprovar (toque vs hold), stop (três), dispensar (três nomes), nova
    conversa (dois ícones).
11. **Vazio sem ação**: estrutural em `EmptyState` (`Components.kt:209`).
12. **Inglês no Kotlin**: ~30 strings, incluindo mensagens de erro e descrições de acessibilidade.

## O que está bom (não mexer)

- `ui/Sheets.kt`: `AppSheet`, `SheetField`, `ChoiceCard` com linha de descrição — o padrão certo já existe.
- `TaskPresentation.kt` centralizando a descrição de tarefa em todas as telas.
- `DesignTokensTest` impedindo folha/diálogo fora do padrão.
- `Machines.kt` com o motivo do erro disponível em `status[m.id]` — só não é exibido.
- `FocusPlan` aceitando 5..120 minutos — a tela é que limita.
- `ReminderEscalation` com regras e tetos bem definidos — a tela é que não conta.

## Parte 3 — o lembrete por dentro: som, duração e insistência

Três queixas do usuário, confirmadas uma por uma no código: o toque que fura o Não Perturbe soa como
alarme, não dá para escolher quanto tempo ele toca e não dá para escolher quantas vezes ele insiste.
O ponto comum é o mesmo da parte 1: **o motor já sabe fazer tudo isso; a tela nunca pergunta.**

### O que a tela mostra hoje

Quatro chips — `No reminder / gentle / normal / insistent` (`Tasks.kt:359-364`), aplicados na hora
(`actions.onReminder`, sem passar pelo Salvar). Nada sobre som, volume, duração, intervalo, tentativas
ou DND. O usuário escolhe um adjetivo e descobre o resto quando o telefone toca.

### O que o motor faz com cada adjetivo

| Adjetivo | Repete | Intervalo | Tentativas | Som padrão | Como toca de fato |
| --- | --- | --- | --- | --- | --- |
| `gentle` | não | — | 1 | `soft` (toque de notificação) | notificação normal, com o som do canal |
| `normal` | sim | 5 min | 3 | `default` (toque de notificação) | notificação alta, com o som do canal |
| `insistent` | sim | 2 min | 5 | `default` (toque de notificação) | **canal mudo** + `ReminderRingService` tocando no **stream de alarme**, **no volume máximo**, em loop, por 3,5 s |

Evidência: `ReminderEscalation.kt:38-45` e `:117-130` (padrões por adjetivo); `Reminders.kt:472-477`
(o canal do insistente é criado com `setSound(null, null)`); `ReminderRingService.kt:103-122`
(`USAGE_ALARM` + `isLooping = true`) e `:137-150` (volume do stream de alarme vai ao máximo);
`ReminderDnd.kt:16` (`RING_MS = 3_500`).

### 1. "Tocar mesmo no Não Perturbe" não tem interruptor na tarefa

- O campo `urgent` existe no banco (`Db.kt:79`) e é o que faz o lembrete furar o silêncio, mas a folha de
  tarefa nunca o escreve: nenhuma ocorrência em `ui/screens/` fora do teste de confiabilidade
  (`Reliability.kt:114`). Só as ferramentas do agente o definem (`TaskTools.kt:53,77`;
  `ReminderTools.kt:26,56`).
- A única chave visível é **global e mora em outra tela**: `dnd_lift`, em Configurações → Confiabilidade
  (`Reliability.kt:91-99`), com os rótulos "Also ring in Total silence" / "Only where the system allows".
  Ela não diz que só vale para lembrete **insistente e urgente ao mesmo tempo** — é o que
  `ReminderDnd.shouldLift` exige (`:35-36`).
- Consequência: para uma tarefa furar o DND, o usuário precisa pedir ao agente ("ring through DND") e
  depois achar um interruptor global em outra tela. Na tarefa, nada indica que ela vai furar o silêncio.
- Pior: `urgent` é inerte fora do `insistent` (`shouldLift` e `shouldRing` exigem `INSISTENT`). Marcar
  urgente num lembrete normal não faz nada — e nenhuma tela avisa.

### 2. Todo lembrete insistente toca no canal de alarme, no volume máximo

- O canal do insistente é criado **mudo de propósito** (`Reminders.kt:476`) porque o som vem do
  `ReminderRingService`. Mas o serviço usa `AudioAttributes.USAGE_ALARM` (`ReminderRingService.kt:113`)
  e `raiseVolume` sobe o `STREAM_ALARM` ao máximo para `default` e `alarm` (`:137-150`). Só `soft` escapa.
- Ou seja: o som "padrão" de um insistente é o toque de notificação do aparelho, mas reproduzido no
  **stream de alarme, no volume máximo, em loop**. Na prática o usuário ouve um alarme — exatamente a
  confusão relatada. Se alguém (o agente) escolheu `sound=alarm`, é literalmente o toque de despertador.
- O comentário em `ReminderEscalation.kt:113-116` afirma que o insistente "se distingue por tocar, não
  por tocar com o som de alarme"; a intenção está escrita, a implementação a desmente (stream + volume
  máximo + loop).
- Não existe volume do lembrete, nem opção "respeitar o volume atual do aparelho". É sempre máximo,
  exceto no `soft`.

### 3. A duração do toque é fixa em 3,5 s

- `ReminderDnd.RING_MS = 3_500` (`:16`); `ringMs(rule)` só verifica se é insistente (`:41`);
  `RING_CAP_MS = 120_000` é apenas uma guarda.
- Não há campo no banco, parâmetro nas ferramentas nem ajuste: a duração é idêntica para "beber água" e
  para "tomar remédio". O comentário justifica os 3,5 s como "duas passadas do tom", mas quem decide é o
  código, não o usuário.

### 4. Quantas vezes insiste é fixo por adjetivo

- `defaultTries` = 1 / 3 / 5 e `defaultRepeat` = 0 / 5 / 2 min (`ReminderEscalation.kt:122-130`).
- O banco e as ferramentas já suportam ajuste fino: `reminderMaxTries` 1..10, `reminderRepeatMin` 1..60,
  `reminderSound` `default|soft|alarm` (`ReminderEscalation.kt:18-21,44-45,58-64`; `TaskTools.kt:82-84`;
  `ReminderTools.kt:52-56`). A tela nunca escreve nenhum dos três — a única leitura é `Tasks.kt:367`.
- Consequência: "quantas vezes o agente insiste" só se responde escrevendo um prompt para o agente.

### O que já existe e a tela não usa

| Campo | Faixa suportada | Quem escreve hoje |
| --- | --- | --- |
| `reminderSound` | `default` / `soft` / `alarm` | só ferramentas do agente |
| `reminderRepeatMin` | 1..60 min | só ferramentas do agente |
| `reminderMaxTries` | 1..10 | só ferramentas do agente |
| `urgent` | true/false | só ferramentas + teste de confiabilidade |
| duração do toque | — | **não existe em lugar nenhum** (constante) |

### 5. O único teste toca o pior caso

`Reliability.kt:106-120` cria uma tarefa para daqui a 15 s com `INSISTENT` e `urgent = true` — sempre o
caso mais agressivo, ignorando o que a tarefa ou o usuário configurou. Não existe "ouvir este lembrete"
a partir da tarefa: o usuário não consegue pré-escutar som, volume ou duração antes de salvar.

### 6. Nada mostra o que vai acontecer

- Antes de salvar: os chips não dizem "toca 3,5 s, 5 vezes, a cada 2 min, furando o DND".
- Depois: só a linha "tentativa N de M · próximo …" (`Tasks.kt:365-371`), e apenas com o lembrete já ativo.
- A única descrição fiel do comportamento está no prompt do modelo (`AgentRuntime.kt:557`), em inglês,
  escrita para o agente — não para o usuário.

### Consequências

- A diferença entre `normal` e `insistent` é um adjetivo; o usuário não tem como saber que um vira alarme
  no volume máximo e o outro não.
- Não dá para dosar nada: som, volume, duração, intervalo, tentativas, DND.
- O comportamento só é descoberto quando o telefone toca — no pior momento possível.
- Para ajustar qualquer coisa, é preciso conversar com o agente; a tela nunca oferece.

### Direção (não implementada)

Um bloco "Lembrete" com um resumo em uma linha do que vai acontecer e um "Ajustar" que abre: som
(`default`/`soft`/`alarm`), duração (3,5 s / 10 s / 20 s / "até eu abrir"), tentativas (1..10), intervalo
(2/5/10/15 min) e "furar o silencioso" com o efeito explícito ("toca mesmo em Não Perturbe e silêncio
total"). Tudo isso já é suportado pelo motor, exceto a duração — que exige um campo novo e é o único
trabalho de dados da lista.

---

> **Parte 4 movida.** General, criação de tarefa, navegação e hábitos agora ficam num arquivo próprio desta sessão: `docs/ui-ux-audit-2026-11-27.md`.

## Não auditado

`wear/`, `wearproto/`, `watchface/`, `host/`, `tools/`, `scripts/`, o lado servidor de `remote/` e as telas
geradas por `openui` (conteúdo vem do modelo, não do layout).
