# OpenBot → Agent: o que vale trazer

> Análise de `nightly-labs/openbot` (clone em `%TEMP%\openbot`, commit `e02b18c`, 2026-12-07) contra este app.
> Foco: funções e mecanismos de backend que podem virar ferramentas/comportamentos nossos.
> Nada foi copiado; ver a seção de licença.

## 1. Veredito rápido

O OpenBot é um workspace desktop (Electron) para agentes persistentes. A arquitetura é bem diferente da nossa
(desktop/Node/CDP vs. Android/WebView/WorkManager), então **nada de código se aproveita diretamente** — o valor
está nas ideias e nos contratos de ferramenta. Os melhores achados são três:

1. **Snapshots de navegador com diff e refs estáveis** — o maior ganho de tokens e o que corrige um bug real nosso
   (refs renumerados a cada leitura podem apontar para o elemento errado).
2. **Runs silenciosas de rotina** (`routine_no_update`) — barato, e resolve o spam de notificação que hoje toda
   rotina gera.
3. **Ferramentas de formulário no navegador** (`fill`, `select`, `check`, `dialog`) — lacunas óbvias do nosso
   `browser_*`, e a base para qualquer login/checkout assistido.

## 2. Licença — leia antes de qualquer coisa

| | OpenBot | Este repo |
|---|---|---|
| Licença | **PolyForm Noncommercial 1.0.0** (source-available, não é OSI) | **MIT** |
| Uso comercial | Proibido sem licença separada | Permitido |

Copiar código, comentários ou textos do OpenBot para cá **contamina a licença MIT do projeto** e quebra a
distribuição comercial. O que é seguro: ler, entender o comportamento e **reimplementar a ideia** com código
próprio (ideias e contratos de API não são protegidos por copyright). Este documento segue essa regra; nenhum
trecho foi transcrito.

## 3. O que o OpenBot é (e por que a arquitetura difere)

`package.json` 0.85.0: "A local-first multi-agent desktop workspace for Codex, Claude, and Grok." Roda agentes
Codex/Claude Code/Grok/OpenCode/Gemini/Cursor/Cline/Kimi/Devin/Copilot/Mistral/Hermes via ACP, cada um com
workspace, conversa e fila próprios; navegador embutido controlável; mensagens entre agentes; canais
(Slack/Discord/Telegram/WhatsApp); rotinas; workflows em DAG; marketplace de plugins; companion mobile.

O que interessa para nós é `src/backend/` (~200 arquivos): catálogo de ferramentas, laço de turno, rotinas,
navegador, memória/skills e o servidor local de automação. A UI (React) e o marketplace não são transferíveis.

## 4. Como li o código

- `README.md`, `AGENTS.md`, `docs/architecture/{browser,agents,messaging,skills-and-plugins}.md`,
  `docs/{webhooks,automation}.md`.
- Catálogos: `src/backend/agent/tool-catalog.ts`, `openbot-tools.ts`, `browser-tools.ts`, `channel-tools.ts`,
  `agent/tool-catalog.ts` (lista de nomes diretos).
- Implementações-chave: `browser-snapshot-delivery.ts`, `browser-tool-input.ts`, `browser-consent.ts`,
  `browser-challenge.ts`, `browser-element-picker.ts`, `agent/finish-check.ts`, `agent/memory-review.ts`,
  `structured-output.ts`, `workflows/workflow-tools.ts`.
- Do nosso lado: `tools/*.kt` (todos os `ToolSpec`), `agent/{AgentRuntime,AgentLoop,ToolContext}.kt`,
  `browser/BrowserEngine.kt`, `triggers/{Routines,Overnight}.kt`, `automation/*`, `runtime/LocalMcpServer.kt`,
  `data/Db.kt`.

Não executei nenhum dos dois apps; a análise é estática.

## 5. Ranking

| # | Ideia | Onde está no OpenBot | Impacto | Esforço | Faixa |
|---|---|---|---|---|---|
| 1 | Run silenciosa (`routine_no_update`) | `docs/architecture/agents.md` §Quiet routine runs; `openbot-tools.ts` | Alto (UX) | S | P0 |
| 2 | `browser_fill` (N campos numa chamada) | `browser-tools.ts` `fill_fields` | Alto | S/M | P0 |
| 3 | `browser_select/check/hover/drag` | `browser-tools.ts` | Médio | S | P0 |
| 4 | `web_search` | `openbot-tools.ts` | Médio/alto | S | P0 |
| 5 | Automação: idempotência (`clientMessageId`) | `docs/automation.md` | Médio | S | P0 |
| 6 | Snapshot com diff + refs estáveis | `browser-snapshot-delivery.ts`, `browser.md` | **Muito alto** | M/L | P1 |
| 7 | `handle_dialog` (alert/confirm/prompt) | `browser-tools.ts`, `browser.md` §Page dialogs | Alto | M | P1 |
| 8 | Auto-dismiss de consentimento de cookies | `browser-consent.ts` | Médio | S/M | P1 |
| 9 | `browser_script` (lote de passos) | `browser.md` §Run many steps in one call | Alto | M | P1 |
| 10 | Finish check (verificação de fim de turno) | `agent/finish-check.ts` | Médio | M | P1 |
| 11 | Revisão de memória + sugestão de skill | `agent/memory-review.ts`, `skill-suggestion.ts` | Médio | M | P1 |
| 12 | Notas em elementos (picker) | `browser-element-picker.ts`, `browser-element-notes.ts` | Médio (UX) | M | P1 |
| 13 | Cliente MCP | `agent/mcp-gateway.ts`, `mcp-tools.ts` | Alto (extensibilidade) | L | P2 |
| 14 | Trigger de webhook por rotina | `docs/webhooks.md` | Médio | M/L | P2 |
| 15 | Cofre local + autofill | `browser-tools.ts` `submit_secret`, `fill_card` | Alto (mas sensível) | L | P2 |
| 16 | `ask_user` com formulário / `request_api_key` | `ask_ui`, `request_api_key` | Médio | M | P2 |
| 17 | CRM/pipeline | `src/backend/crm/` | Baixo/médio | M | P2 |
| 18 | Fluxos de rotina (encadear rotinas) | `agents.md` §Routine flows | Médio | M | P2 |
| 19 | Workflows em DAG (canvas) | `workflows/` | Alto, produto incerto | L | P2 |
| 20 | Canais (Slack/Discord/Telegram) | `messaging/`, `channel-*.ts` | Alto, escopo grande | L | P2 |
| 21 | Modo ensinar (usuário demonstra o fluxo) | `browser-host.ts` teach recorder | Médio (UX) | M | P2 |
| 22 | Memória em dois níveis + memória por site | `agent-memory-store.ts`, `memory-store.ts` | Alto | M | P1 |
| 23 | Predicado antes de acordar o modelo + guarda de loop | `agent/routine-check-script.ts` | Alto | S–M | P1 |

As linhas 1–5 são P0; 6–12, 22 e 23 são P1; o resto é P2.

S = até ~1 dia, M = 2–4 dias, L = semana+.

## 6. Detalhe dos candidatos

### 6.1 Run silenciosa de rotina (`routine_no_update`) — P0

**Problema nosso.** Toda rotina posta no chat e notifica, mesmo quando a resposta é "nada novo". Quem tem rotina
de checar e-mail a cada 30 min recebe spam. Já existe a válvula: `AgentRuntime.runBackground` aceita
`silentIf: ((String) -> Boolean)` (`AgentRuntime.kt:1775`, aplicado em `:1806`), mas **só `Wakes` usa**
(`triggers/Wakes.kt:127`); `Routines` chama sem `silentIf` (`triggers/Routines.kt:337`) e sempre grava
`ChatItem(kind="agent")` + `announce` (`AgentRuntime.kt:1807-1810`).

**Como o OpenBot resolve.** Uma ferramenta `routine_no_update` (ou a resposta exata `[[no-update]]`/`[SILENT]`)
marca o turno como "não há nada a dizer": a resposta vira `routine_quiet_answer`, não muda não-lido/preview, não
toca som nem notifica, mas o histórico continua completo. Teste manual nunca é silencioso.

**Encaixe.** `RoutineQuiet` (novo, em `triggers/` ou `agent/`): marcador + `isQuiet(out)`. Em
`routineTools()` (`AgentRuntime.kt:448`) incluir `RoutineNoUpdateTool`; no `ToolContext` (`AgentLoop.kt:20`) um
`stopRequested` que o laço honra no fim da chamada; em `Routines.worker` passar
`silentIf = RoutineQuiet::isQuiet`. Instrução curta no prompt de rotina: "se não houver nada que o usuário precise
saber, chame `routine_no_update` e pare".

**Risco.** Rotina que falha em silêncio. Mitigação: falhas continuam notificando (`notifyFailure` já é separado) e
`lastResult` no trigger continua registrando o texto.

### 6.2 `browser_fill` — P0

**Problema nosso.** `browser_type` preenche um campo por chamada, com eventos de tecla por caractere
(`BrowserEngine.type`, ~`:672`). Um formulário de 6 campos = 6 turnos de modelo.

**Como o OpenBot resolve.** `fill_fields` recebe 1–16 campos de uma leitura fresca, aplica todos, recusa
`password`/OTP/cartão, não dá submit, devolve índices confirmados/incertos e parcialidade.

**Encaixe.** `BrowserEngine.fill(fields)` usando o mesmo setter nativo do `type` (dispara `input`/`change`), e
`BrowserFillTool` em `tools/BrowserTools.kt`. Schema: `fields: [{ref, value}]`, `submit: false` (sempre). Validar
`type=password` e `autocomplete` de pagamento/OTP no JS e recusar com mensagem clara. Limite de 16 campos/16 KiB.

**Risco.** Preencher campo errado por ref velho — resolvido junto com 6.6 (refs estáveis).

### 6.3 `browser_select`, `browser_check`, `browser_hover`, `browser_drag` — P0

Lacunas diretas: hoje só dá para clicar/digitar/rolar. `select_option` (value/label/índice), `set_checked`
(checkbox/radio), `hover` (menus) e `drag` (sliders/kanban) são ~20 linhas de JS cada no `BrowserEngine` e um
`ToolSpec` por comando. Também habilitam `browser_fill` para `<select>`.

### 6.4 `web_search` — P0

Temos `web_fetch` e o navegador, mas nenhuma busca. Um `web_search(query, count)` com provedor configurável
(Brave/Google CSE quando houver chave; fallback DuckDuckGo HTML via `web_fetch`) evita abrir o navegador só para
procurar e melhora pesquisa. Devolver título/URL/trecho, nunca HTML cru.

### 6.5 Automação: idempotência — P0

Nosso `AutomationServer` (`automation/`) já tem `GET /v1/routines`, `POST /v1/routines/run`, `POST /v1/instruction`,
`GET /v1/runs/{id}`. Falta o que o OpenBot chama de `clientMessageId`: repetir a mesma chamada (retry de rede,
Tasker reenviando) hoje dispara duas execuções. Adicionar `clientMessageId` opcional com cache de 24 h devolvendo o
mesmo `runId` é pequeno e elimina duplicata. Rotas `pending/answer` ficam para depois: nosso design é
deliberadamente não interativo (aprovações são recusadas) e mudar isso é decisão de produto.

### 6.6 Snapshot com diff + refs estáveis — P1 (o mais importante)

**Problema nosso.** `BrowserEngine.snapshot()` (`:615`) devolve a página inteira (até 14k chars de texto) a cada
leitura. Em um fluxo de 10 ações, o agente relê a mesma página 10 vezes. Pior: `SNAPSHOT_JS` (`:725`) renumera
`n++` na ordem do DOM a cada chamada e reescreve `data-agent-ref`, então **um ref lido antes pode apontar para
outro elemento depois** — cliques errados silenciosos.

**Como o OpenBot resolve.** O snapshot é um documento com revisão: cada elemento mantém o ref enquanto a linha não
muda; a próxima leitura envia só `since/unchanged/added/changed/removed` (+ diff de texto por palavra, teto de 600
mudanças); snapshot completo só em navegação/troca de documento/compactação ou quando o diff não compensa. O
próprio projeto mediu leitura repetida caindo de ~5,1 KB para ~0,6 KB (mediana) e um fluxo de ~346 KB para ~90 KB.

**Encaixe.** Sem CDP: tudo em JS + Kotlin.
1. No `SNAPSHOT_JS`, ler `data-agent-ref` existente antes de atribuir; guardar o próximo número em
   `window.__agentRefNext` (por documento). Ref passa a ser estável de verdade.
2. `SnapshotStore` no `BrowserEngine`: último snapshot por URL+documento (detectar troca via `performance.timeOrigin`
   ou um id injetado), mapa ref→descritor para reportar removidos.
3. `diff(prev, next)` em Kotlin: listas `unchanged/added/changed/removed`; para `changed`, diff de texto por palavra.
4. Fallback para completo quando URL mudou, diff ficou maior que ~60% do completo, ou o modelo pedir `full: true`.
5. Orçamento fixo por snapshot (o OpenBot usa 200 elementos acionáveis, 20k chars de texto, 10k nós varridos e
   128 KiB serializados) e **texto da viewport primeiro** — no celular isso é o que garante que a primeira tela
   sobreviva ao corte.
6. Revalidar o ref antes de agir: comparar role/nome/tag/texto visível com o descritor guardado e falhar com
   "ref obsoleto" em vez de clicar no elemento errado.

**Risco.** Complexidade de estado (documento novo, iframe, shadow DOM). Mitigação: `full: true` sempre disponível e
teste de regressão com fixtures de HTML.

### 6.7 `handle_dialog` — P1

**Problema nosso.** Não implementamos `onJsAlert`/`onJsConfirm`/`onJsPrompt` (só `onShowFileChooser`). O agente não
vê nem responde `confirm()`; o comportamento fica a cargo do WebView e o turno pode travar.

**Como o OpenBot resolve.** Diálogo aberto pelo agente vira um evento com id/tipo/mensagem; `handle_dialog` aceita ou
recusa (e responde `prompt`). Diálogo da própria página em aba do agente é auto-OK e o texto aparece como aviso no
snapshot seguinte. Enquanto o diálogo está aberto, outras ferramentas na aba são recusadas.

**Encaixe.** `WebChromeClient.onJsAlert/onJsConfirm/onJsPrompt` no `BrowserEngine`: enfileira `PendingDialog`,
responde ao JS só quando `browser_dialog` chegar; timeout curto (ex. 30 s) com auto-dismiss para não travar a
página; `browser_dialog` em `BrowserTools.kt`. Cuidado: o callback do WebView bloqueia a thread de JS — nunca
esperar sem timeout.

### 6.8 Auto-dismiss de consentimento de cookies — P1

`SiteHealth` detecta bloqueio/captcha depois do fato, mas não fecha banner de consentimento — que costuma cobrir o
conteúdo e poluir o snapshot. O OpenBot injeta um observador de 15 s que clica no "rejeitar" de OneTrust, Cookiebot,
Didomi, Complianz, Osano, Iubenda, com regex multilíngue de rótulo. Portar como script de boot em toda navegação
(flag por site, default ligado para abas do agente, desligado em handoff para o usuário). Só clicar em rejeitar,
nunca em aceitar.

### 6.9 `browser_script` (lote de passos) — P1

**Problema nosso.** Navegar + preencher + clicar = 3–6 turnos de modelo, cada um com um snapshot.

**Como o OpenBot resolve.** `run_script` recebe uma lista de passos com helpers (`navigate`, `click`, `type`,
`press`, `selectOption`, `setChecked`, `waitFor`, `evaluate`), executa tudo e devolve **um** snapshot final.

**Encaixe.** Não precisa executar JS arbitrário: `BrowserScriptTool` recebe `steps: [{action, ...}]` e chama os
métodos Kotlin existentes do `BrowserEngine` em sequência, com `waitFor` entre eles, parando no primeiro erro e
devolvendo o snapshot uma vez. Mais seguro que `eval` e reutiliza o que já existe. Limite de passos (ex. 20) e
`browser_script` fora de `browser_eval` (que continua para JS cru).

### 6.10 Finish check — P1

**Problema nosso.** O turno acaba quando o modelo para de chamar ferramenta. `SelfCheck.kt` é só um ping de
conectividade no boot; não há verificação de que o pedido foi cumprido.

**Como o OpenBot resolve.** Chamada separada e barata antes de encerrar: veredito `done|continue|user|blocked|waiting`
+ o que falta, com limite de 30 s e ~6 mensagens de contexto.

**Encaixe.** `FinishCheck` opcional em `AgentLoop`/`AgentRuntime`, acionado só em rotinas e turnos longos (ex. > 6
tool calls), com prompt curto e resposta JSON. Em modo assinatura isso consome cota — deixar configurável e
desligado por padrão no chat.

### 6.11 Revisão de memória + sugestão de skill — P1

Já temos o passe noturno (`Overnight.kt`) que salva memória e escreve o brief. O OpenBot faz revisão em background a
cada 20 turnos (ou 15 min ocioso) e **propõe** memórias e skills novas, com guarda de revisão. Encaixe: estender o
prompt do `Overnight` para devolver também `skills: [{name, description, body, evidence}]`, gravar como rascunho e
mostrar um card "3 skills sugeridas — revisar" usando `skill_save` depois do aceite. Não salvar skill sem aprovação.

Complemento barato: manter no system prompt um **índice de skills** (nome + 200 chars da descrição, teto de ~6k
chars) e uma tool `skill_read(name)` que carrega o corpo só quando casa — hoje o agente não sabe que a skill existe
sem chamar `skill_find`. É o modo "instructions" do OpenBot (`agent/developer-instructions.ts:726`).

### 6.12 Notas em elementos (picker) — P1

Hoje o usuário aponta para a tela (`browser_show_user`/`browser_handoff`), mas não consegue dizer "é este botão,
mas está errado". O OpenBot deixa o usuário clicar no elemento e escrever uma nota; a nota vira um chip que o
agente recebe com seletor CSS, texto e trecho de HTML. No nosso caso: modo "comentar" no `browser_show_user` com
overlay no WebView, captura de `outerHTML`/seletor, e envio como mensagem anexada. Bom para depurar automação.

### 6.13 Cliente MCP — P2

`runtime/LocalMcpServer.kt` é um **servidor** MCP (expõe nossas tools ao motor de assinatura). O OpenBot tem o lado
**cliente**: cadastra servidores, injeta por provedor, mascara headers/env e guarda OAuth. Isso abriria centenas de
integrações sem escrever tool. No Android: servidores HTTP/SSE nativos e stdio via Node do runtime pack; allowlist
de tools e aprovação por servidor. É a maior aposta de extensibilidade.

Detalhes que valem copiar do desenho: uma tabela só com colunas separadas (`args`/`env`/`headers` como JSON e
`envPassthrough` só com nomes); probe com `initialize` + `tools/list` paginado, teto de 10k tools e detecção de
`$ref` recursivo (`hasSchemaLoop`) para não mandar schema quebrado ao modelo; **segredo nunca vai ao modelo** —
token OAuth fica no Keystore e o runtime recebe URL de um proxy loopback + bearer curto; e um conjunto de
"segredos entregues" para mascarar logs e texto do modelo (máscara `•••`, com `holdBack` do tamanho do maior
segredo para o streaming não vazar pedaço).

### 6.14 Trigger de webhook — P2

Rotina com URL própria + segredo e HMAC (padrão Standard Webhooks), filtros por tipo de evento e JSON Pointer,
dedupe por delivery id, limite de corpo. Sem servidor público, o endpoint só alcança a LAN; o caminho realista é o
`host/agent-host.mjs` (ou Tailscale) receber e encaminhar para o `AutomationServer`. Implementar a verificação e o
dedupe é a parte que importa.

### 6.15 Cofre local + autofill — P2

Hoje `vaultgate/` é só a metade do cofre do **computador** (TTL, nonce, biometria). O OpenBot tem cofre próprio:
`list_logins`, `list_vault_items`, `save_vault_item`, `request_vault_item` (o usuário digita, o agente nunca vê),
`submit_secret` (uma autorização = um preenchimento na origem mostrada) e `fill_card`. No Android a versão certa é
maior que o navegador: um `AutofillService` do sistema, com Keystore + biometria, e o WebView como um dos clientes.
Esforço alto e superfície de segurança séria; só com desenho dedicado.

Três regras do desenho que valem independentemente do esforço: (a) casar site por **domínio registrável** (via
`getDomain`, para `a.github.io` não preencher em `b.github.io`), não por substring; (b) nunca devolver o segredo ao
modelo — só metadados e uma operação de preenchimento; (c) recusar autofill em origem onde o próprio agente já
injetou script (`agentScriptedOrigin`) e exigir aprovação no primeiro cartão por site.

### 6.16 `ask_user` com formulário / `request_api_key` — P2

Nosso `ask_user` é pergunta + 2–4 botões (`tools/CoreTools.kt:25`). O `ask_ui` do OpenBot aceita campos (texto,
escolha, data), e `request_api_key` pede a chave num cartão seguro sem passar pelo modelo. Encaixe: estender o
`ask_user` com `fields[]` (texto/segredo/data) renderizado pelo compositor, e um caminho de chave que grava direto
no `EncryptedSharedPreferences` — nunca no transcript.

### 6.17 CRM/pipeline — P2

`people/` já tem pessoas, datas, presentes e timeline; não tem empresa/negócio/estágio. Se o produto for nessa
direção, o modelo do OpenBot (contatos ↔ empresas ↔ deals ↔ fontes) é um bom desenho, mas é feature de produto, não
de infraestrutura.

### 6.18 Fluxos de rotina — P2

Nosso `routines` é WHEN + prompt único. O OpenBot encadeia a saída de uma rotina na entrada de outra (links, espera
por todas as entradas, pula se todas falharem, stop cancela handoffs). Um `routine_flow` mínimo (rotina A → rotina
B com `{{output}}`) entrega 80% do valor sem o canvas de DAG.

### 6.19 Workflows em DAG — P2

Canvas com nós agent/model/condition/approval/output, respostas tipadas (`name: type`), substituição `{{name}}`,
condições sem chamada de modelo, loops, retries e versões. Poderoso, mas é um produto inteiro e a UI mobile não é o
lugar natural. Só se houver demanda explícita.

### 6.20 Canais e mensageria entre agentes — P2

**O que o OpenBot tem.** `messaging/` é a ponte com Slack/Discord/Telegram/WhatsApp (adapters externos); o
agent-to-agent de verdade está em `mailbox-store.ts` + `channel-*.ts`: uma mensagem imutável que vira N
entregas (uma por destinatário, com status/fila/turno), canais com histórico compartilhado, dono único da
tarefa, Stop/Resume/Reassign/Archive, e um contrato de pergunta/resposta (`expectsReply`, `replyToMessageId`,
resultado com id determinístico).

**Nosso estado.** `delegate` + `EscalationGate` + `helper_push/steer/stop` cobrem o núcleo (helpers não falam
com o usuário). Falta mailbox, canais e integrações sociais.

**O que vale mesmo sem canais** (padrões de infra, não features de UI):
- **Mensagem ≠ entrega**: uma linha append-only de conteúdo + uma linha mutável por destinatário (status, turno,
  erro, ordem). É o que torna fan-out para telefone/desktop/relógio uma escrita só, com retry independente.
- **Chave de idempotência em todo enfileiramento**, persistida como `chave → id da mensagem`, gerada de
  `(tool, turno, callId)`. Cobre toque duplo, retry do relógio e reenvio do provedor.
- **Contrato pergunta/resposta**: `expectsReply` + `replyToMessageId` + id de resultado determinístico
  (`request:<taskId>:<revision>:<state>`) + um reconciliador que devolve o resultado depois de um crash.
- **Tarefa = thread + dono único**, dependências e recursos declarados (`browser`, `workspace:<path>`) para
  serializar duas rotinas que disputam o mesmo WebView/pasta.
- **Guardas "só pessoa"**: rotina/agente não adiciona membro, não muda instruções e não cancela run
  (`channel-management.ts`). Um agente que cria rotinas não pode deixar a rotina ampliar os próprios poderes.
- **Leitura por cursor monotônico** (`through_sequence`) em vez de flag de não-lido por mensagem.
- **Tombstones** de mensagem apagada, para replay/importação não ressuscitar.

**Não vale portar:** adapters Slack/Discord/WhatsApp, DMs humano↔humano e o canvas de canais. Escopo grande,
sem caso de uso nosso hoje. Se aparecer, começar pelo mailbox (mensagem/entrega + idempotência) antes dos canais.

### 6.22 Memória em dois níveis + memória por site — P1

**Problema nosso.** A memória é uma tabela plana (`memories`) com `memory_save` / `memory_search` / `memory_get` /
`memory_update`; nada entra no prompt sozinho e nada é específico de um site. O agente precisa lembrar de buscar, e
fatos de site ("esse site só funciona no modo desktop", "o login é por código") se perdem no meio dos fatos gerais.

**Como o OpenBot resolve** (`agent-memory-store.ts`, `memory-store.ts`).
- Duas camadas por memória: **essential** (injetada em todo prompt) e **searchable** (só via busca), com teto duro
  de **8 KB** para o bloco essential; promover além disso falha com erro `budget` em vez de crescer sem limite.
- O bloco entra no system prompt como `<agent_memories count="N">` com `id/text/origin/site` em JSON, e existe um
  bloco de **diff** quando a memória muda no meio da conversa.
- Coluna `site` normalizada no host + domínio pai (`a.b.example.com` → `a.b.example.com`, `b.example.com`,
  `example.com`); `forHost` injeta no máximo 5 memórias do site atual.
- Escrita com `revision` esperada e `user_controlled` (linha criada pelo usuário é imutável para o agente);
  dedupe por texto normalizado; `updatedAt` monotônico (+1 ms em empate) para concorrência otimista.
- Mutações de memória feitas por tool são **staged e só commitadas no fim de um turno bem-sucedido**.

**Encaixe no nosso app.** Schema novo da `memories`: `essential INTEGER`, `site TEXT NULL`, `revision INTEGER`,
`user_controlled INTEGER`. O `systemPrompt()` monta o bloco essential com teto de 8 KB e, quando há navegador
aberto, injeta as memórias do host atual (5 no máximo). `memory_save` ganha `essential: bool` e grava `site` a
partir da URL ativa; `memory_search` continua igual (Room `LIKE` serve, FTS4 é upgrade opcional). O commit no fim
do turno pode aproveitar o ponto onde o `AgentRuntime` já grava o `ChatItem`. Migração Room: versão 8.

**Impacto.** Alto para um agente de celular: prompt menor e mais útil, menos "esqueci que você prefere X", e
conhecimento de site que sobrevive entre sessões. Esforço M.

### 6.23 Predicado antes de acordar o modelo + guardas de loop — P1

**Problema nosso.** Toda rotina agendada acorda o modelo, mesmo quando não há nada novo (nenhum e-mail, nenhum
arquivo mudou). E um gatilho externo pode ser disparado pela própria ação do agente (e-mail enviado por ele,
arquivo que ele escreveu), criando laço.

**Como o OpenBot resolve.**
- **Check script** (`agent/routine-check-script.ts`): antes de enfileirar o run, roda um script de até 60 s (pasta
  `scripts/`, path confinado, só env allowlist, stdout ≤64 KiB). A última linha não vazia, em JSON, decide:
  `{"wakeAgent": false}` pula o run sem acordar o modelo; qualquer falha é fail-open (acorda). O skip vira run
  `succeeded` sem entrega, não erro.
- **Guardas de loop** (`workflows.ts`): `selfCaused` — o evento foi causado por uma ação do próprio agente dentro de
  1 h; `chainTooLong` — 3 runs de bot em 10 min interrompem a corrente.

**Encaixe.** (a) Campo `check` na `TriggerRow` (SQL/prompt curto ou um `run_code` restrito) avaliado no
`Routines.kt` antes de `runBackground`; `false` → registra `AgentLog` "skipped" e não notifica. (b) Para loop: já
ignoramos nossas próprias notificações (`system/NotificationReader.kt:46` compara `packageName`), mas e-mail
(Composio) e arquivos não têm guarda — gravar "o que este run causou" (destinatário/arquivo) e pular o próximo
gatilho que casar com isso dentro de uma janela curta.

**Impacto.** Economia direta de cota e bateria, e remove a classe de bug "a rotina responde ao próprio e-mail".
Esforço S–M.

## 7. O que já temos (não portar)

| OpenBot | Nosso equivalente |
|---|---|
| `dashboard`, `html_preview`, `html_render` | cards OpenUI (`cards/CardTools.kt`, `CardScripts.kt`) |
| `start_task`/`message_task`/`close_task`, `list_agents` | `delegate`, `helper_push/steer/stop`, `helpers_status` |
| Attention queue / approvals | `EscalationGate`, `escalation_triage`, inbox/notificações |
| Automation API local | `automation/AutomationServer.kt` (já loopback + token) |
| `request_takeover` | `browser_handoff`, `browser_show_user` |
| `capture_screen` | `screen_look`, `capture/` |
| `read_video` | `media_frames` + `media_transcribe` |
| `read_image` (visão) | imagens já entram no turno; OCR em `tools/Ocr.kt` |
| `request_location` | `location_get`, `phone_location` |
| `await_event`/waits | `Wakes` + `wake_schedule` (já com `silentIf`) |
| `pin_message`, `react_to_user_message` | chat próprio; baixo valor |
| `search_memories`, `remember`, `forget_memory` | `memory_search/get/save/update` |
| `structured-output.ts`, `leading-thought.ts` | internos; no máximo um utilitário `Json.extractObject` para `Overnight`/cards |
| `duplication-gate` | `AgentLoop` já tem `repeatLimit = 6` |
| `publish_site`, `list_sites`, `organize_library`, marketplace | sem produto correspondente (sem servidor público) |
| `user-browsing-log` | não se aplica: nunca tocamos no Chrome do usuário |
| Tabs/sessões do navegador | nosso `BrowserEngine` é um WebView único; só faz sentido se houver abas |

## 8. Roadmap sugerido

**Onda 1 — dias 1–3 (P0)**
1. `routine_no_update` + `silentIf` nas rotinas.
2. `browser_fill`, `browser_select`, `browser_check`, `browser_hover`.
3. `web_search`.
4. `clientMessageId` no `AutomationServer`.

**Onda 2 — semana (P1)**
5. Refs estáveis + diff de snapshot (com testes de fixtures).
6. `handle_dialog` com timeout.
7. Auto-dismiss de consentimento.
8. `browser_script` reaproveitando as ações Kotlin.
9. Memória em dois níveis + memória por site (migração Room 8).
10. Predicado de rotina (pular sem acordar o modelo) + guarda de loop.

**Onda 3 — depois**
10. Finish check opcional.
11. Revisão de memória/skills no `Overnight` + índice de skills no prompt.
12. Picker de notas.
13. Avaliar MCP client, webhook, cofre.

## 9. Apêndice — inventário comparado (só nomes)

**OpenBot `openbot_browser`:** open, list_tabs, status, snapshot, submit_secret, list_logins, list_vault_items,
save_vault_item, request_vault_item, delete_vault_item, fill_card, request_link_payment, request_near_payment,
request_takeover, navigate, click, type, fill_fields, press, hover, scroll, select_option, set_checked, drag,
upload_files, wait_for, evaluate, set_environment, recording_start/stop, act, screenshot, run_script, handle_dialog,
close_tab.

**Nosso `browser_*`:** open, read, look, click, type, press_key, scroll, wait_for, back, console, network, eval,
upload, handoff, show_user, call_voice.

**Delta direto:** fill, select, check, hover, drag, dialog, script, consent (implícito), vault/login/card.

**OpenBot `openbot` (não-browser):** list/create/update/delete/test routines, webhook routines, agents
(create/read/update/delete/interrupt), channels, sections, sites, library, dashboard, html preview/render, capture,
web_search, read_image/video, remember/forget, ask_user/ask_ui, request_api_key, api keys, settings, feedback,
message reactions/pins.

**Nosso:** routines CRUD, delegate/helpers, memória, skills, cards, tasks, habits, focus, plan, inbox, people,
places, phone/screen/browser, automação, wakes, web_fetch, run_code.
