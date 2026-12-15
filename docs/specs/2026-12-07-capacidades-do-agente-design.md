# Capacidades do agente, VPS pessoal e o que aprendemos — spec

> **Status:** proposta consolidada para revisão. **Nada implementado.**
> **Escopo:** tudo o que foi discutido nas sessões de 2026-12-06/07 — a análise do OpenBot, a comparação com os
> agentes do mercado, o desenho do servidor pessoal na VPS e o alinhamento com o sistema de casa/família.
> **Revisão 2 (2026-12-15):** incorpora as 10 capacidades de presença e servidor pessoal analisadas em
> 2026-12-15 (identidade postal, navegador remoto com takeover, cofre de ação, hub OAuth/MCP, salas de projeto,
> sentinelas de tópico, biblioteca indexada, guardião de recibos/assinaturas, briefing de reuniões e política de
> autonomia). O **escopo do app** e a pré-implementação reutilizável ficam aqui; o **contrato e a implementação
> real** no servidor ficam em `docs/specs/2026-12-07-servidor-pessoal-vps.md` (§17 e fases F7–F12).
> **Fora de escopo:** implementar qualquer coisa; redefinir o sistema de casa (canônico em
> `docs/specs/2026-11-28-familia-e-contador-design.md`).
> **Regra da sessão:** análise e documentação; código, serviço ou artefato executável só com pedido explícito.

Este documento é o **guarda-chuva**. O detalhe de cada frente continua nos documentos específicos, listados no §13.
Onde houver conflito, vale o documento específico; aqui ficam as decisões conjuntas, a ordem e o que não fazer.

---

## 1. Contexto

### 1.1 O que o app é hoje

Um agente Android (`com.past9.phoneaos`) que navega com o próprio WebView, mantém memória em wiki, roda rotinas e
follow-ups, responde em cards, conversa por voz e organiza o dia: tarefas, lembretes, hábitos, foco, plano do dia,
inbox de notificações e lugares com geofence. Também entrega trabalho a máquinas por SSH e a um computador pareado,
e tem um app de relógio que só retransmite para o telefone. O telefone é o cérebro pessoal; não existe servidor
nosso.

### 1.2 As três entradas novas desta sessão

1. **OpenBot** (`nightly-labs/openbot`) — um workspace desktop multiagente, com 23 mecanismos que valem reaproveitar
   como ideia. Análise completa em `docs/openbot-analysis-2026-12-06.md`.
2. **Agentes do mercado** — Dots, Grok Bot, Muse, Gemini Task e Claude Duet. Quase tudo o que eles vendem já existe
   aqui em alguma forma; o que falta é produto e visibilidade. Matriz em `docs/personal-agents-gap-2026-12-07.md`.
3. **VPS pessoal** — um servidor do próprio usuário, com Docker e Dokploy, que resolve o que o celular não consegue:
   estar sempre ligado, ter URL pública, rodar trabalho pesado e acordar o telefone. Desenho em
   `docs/specs/2026-12-07-servidor-pessoal-vps.md`.

### 1.3 Posicionamento

Os concorrentes vendem **um servidor sempre ligado com os seus logins**. Nós vendemos **o seu celular, as suas
contas, os seus arquivos e o seu computador** — e, agora, **o seu servidor**, sem conta compartilhada e sem
serviço nosso no meio. A VPS não muda o posicionamento: ela o completa.

---

## 2. Decisões consolidadas

| # | Decisão | Escolha |
|---|---|---|
| D1 | Como trabalhar | Análise/documentação primeiro; nada de código, serviço ou pasta de implementação sem pedido explícito |
| D2 | Onde mora o cérebro pessoal | No celular, como hoje; a VPS não o substitui por padrão |
| D3 | Papel da VPS | Sincronização + braços e relógio + campainha; cérebro 24h é opcional e opt-in |
| D4 | Runtime do servidor | **Bun + TypeScript**, APIs nativas (`Bun.serve`, `bun:sqlite`, `Bun.password`, `Bun.CryptoHasher`, `Bun.spawn`, `Bun.sleep`, `bun test`), zero dependências |
| D5 | Banco | **SQLite** (WAL) agora, com camada de repositório; Postgres só se houver dezenas de usuários, HA ou acesso externo |
| D6 | Onde cada rotina roda | **Híbrido por rotina**: `phone`, `server` ou `auto`; padrão `phone` |
| D7 | Push | **FCM opcional**, só campainha sem conteúdo, só para o serviço pessoal; o chat da casa continua sem push (D11 da família) |
| D8 | Trabalho pesado | Container separado (`agent-host`), sem porta pública |
| D9 | Duas pessoas agora | **Contas isoladas**; compartilhamento só quando o sistema de casa existir |
| D10 | Onde fica o código | `server/` é da casa (spec da família); o serviço pessoal fica em `server-personal/` |
| D11 | Autoridade do dado | Uma autoridade por dado; sem replicação bidirecional; o serviço pessoal nunca lê `household.db` e a casa nunca lê `agent.db` |
| D12 | OpenBot | Só ideias e contratos; **nunca copiar código** — PolyForm Noncommercial 1.0.0 contra MIT deste repo |
| D13 | Prioridade do OpenBot | P0 primeiro, P1 depois, P2 só com demanda |
| D14 | Prioridade de produto | Precisa de você → equipe visível → me ensina → cofre/checkout |
| D15 | O que não se constrói | Ponte de WhatsApp na VPS, proxy aberto, multi-inquilino, servidor compartilhado nosso |
| D16 | Segredos | Nunca em código, log ou transcript; Keystore/0600; token opaco guardado só como hash |
| D17 | Migrações | Explícitas, sem `fallbackToDestructiveMigration`; fixtures de conformidade onde há duas implementações |
| D18 | Fases do servidor | **Fase A** sem mexer no app (resultados como `handoff`); **Fase B** com entidade de comando + push |
| D19 | Rotina `server` com modelo | Chave de provedor dedicada no servidor (0600, limite diário); modo só script/HTTP é a alternativa |
| D20 | Offline e controle | Toda capacidade do servidor tem desligamento e equivalente local; o app continua funcionando sem VPS |
| D21 | Observabilidade | Logs JSON, `/metrics`, `audit` e `usage` desde a primeira fase |
| D22 | Pontos em aberto | Ficam listados no §14; nada fechado por suposição silenciosa |
| D23 | Presença e identidade | A VPS pode dar ao agente endereço próprio, navegador persistente e arquivo, sempre opt-in; o celular continua cérebro padrão e raiz de confiança (D2/D3) |
| D24 | Identidade postal | `agente@seudominio` com aliases; só endereço verificado do dono instrui; mensagem de terceiro é dado não confiável; saída por política/aprovação |
| D25 | Política de autonomia | Regra de permitir/perguntar/negar, teto de gasto e freio de mão avaliados fora do modelo (no servidor quando a ação é do servidor; no app quando local); o modelo nunca aprova a si mesmo; padrão negar |
| D26 | Navegador remoto e cofre de ação | Navegador remoto é backend opcional do `BrowserEngine`; segredo entra por formulário privado no celular/TOTP e nunca aparece no prompt, transcript, card ou log; sessão de site é cifrada e revogável |
| D27 | Dono dos dados novos | Servidor é dono de e-mail, biblioteca/índice, sessões de navegador, estado de sentinelas, recibos/assinaturas/obrigações, salas, transcrições e segredos cifrados; app continua dono de tarefas, memória pessoal, política (fonte) e aprovações; troca só por handoff/comando, sem replicação bidirecional |
| D28 | Pré-implementação do app | Cada capacidade nova tem escopo, tools, telas, dados e fallback local definidos no §6.1; o app funciona sem VPS (feature desligada/oculta) e atualiza `AppKnowledge`/`SettingsGuide` no mesmo commit da tool/tela nova |

---

## 3. O que já existe (inventário honesto)

| Área | Já existe | Onde | Lacuna |
|---|---|---|---|
| Laço do agente | Loop provider-neutral, helpers, escalonamento para o usuário, orçamento de passos | `agent/AgentRuntime.kt`, `AgentLoop.kt`, `EscalationGate.kt` | Verificação de fim de turno; duplicação de trabalho |
| Ferramentas | ~90 tools (memória, tarefas, hábitos, foco, plano, inbox, pessoas, lugares, telefone, tela, navegador, arquivos, apps) | `tools/` | Formulário de navegador, busca web, cofre, MCP cliente |
| Navegador | WebView próprio, perfis, adaptação mobile/desktop, catálogo de sites, rede/console, upload, handoff | `browser/BrowserEngine.kt`, `SiteAdapt.kt` | Snapshot incremental, refs estáveis, diálogos, select/check/hover/drag, consentimento |
| Memória | Páginas em wiki, busca, links, skills | `MemoryTools.kt`, `data/Db.kt` | Dois níveis (essential/searchable), memória por site, revisão automática |
| Rotinas | Relógio, intervalo, e-mail, notificação, watcher, card, noturno, wakes; ledger por slot | `triggers/Routines.kt`, `Wakes.kt`, `Watchers.kt` | Run silenciosa, predicado antes do modelo, guarda de loop, fluxo entre rotinas |
| Dia | Tarefas, metas, hábitos, foco, plano, inbox, lugares, pessoas, listas | packages `tasks/`, `habits/`, `focus/`, `plan/`, `inbox/`, `places/`, `people/` | Auditoria proativa entre dados |
| Cards e miniapps | OpenUI nativo, script Node sem modelo, miniapps servidas pelo computador | `cards/`, `miniapps/` | Página hospedada na VPS |
| Computador pareado | Pareamento com pin, RPC, mídia, handoff de jobs | `remote/`, `handoff/` | Serviço de sync 24h (hoje só cliente) |
| Automação | HTTP loopback com token, broadcasts, MacroDroid/Tasker | `automation/` | Idempotência por chave; eventos públicos |
| Tela | Skills aprendidas pelo próprio agente, replay, gravação | `screen/ScreenSkills.kt`, `ScreenRecording.kt` | Aprender observando o **usuário** |
| MCP | Servidor local que expõe nossas tools ao motor de assinatura | `runtime/LocalMcpServer.kt` | Cliente para servidores externos |
| Cofre | Metade do cofre do computador, com biometria | `vaultgate/` | Cofre local + autofill |
| Relógio | Relay completo para o telefone | `wear/` | Independência quando o telefone está off |
| Calendário | Só planejamento (`CalendarPlan.kt`) | `calendar/` | Cliente nativo; hoje vem por Composio |
| Apps conectados | Catálogo Composio amplo (Gmail, Calendar, Drive, Slack, GitHub, Stripe…) | `tools/AppCatalog.kt` | — |

---

## 4. Lacunas do OpenBot (23 itens)

Detalhe, evidência e desenho de cada um em `docs/openbot-analysis-2026-12-06.md`. Aqui ficam o nome, o porquê e a
onda.

### 4.1 P0 — ganhos rápidos

| # | Capacidade | Por que | Esforço |
|---|---|---|---|
| 1 | `routine_no_update` + run silenciosa | Rotina sem novidade não deve notificar; o `silentIf` já existe e só os wakes usam | S |
| 2 | `browser_fill` | Preencher 1–16 campos numa chamada, recusando senha/OTP/cartão | S–M |
| 3 | `browser_select` / `check` / `hover` / `drag` | Fechar as lacunas de formulário do navegador | S |
| 4 | `web_search` | Busca dedicada, sem abrir o navegador só para procurar | S |
| 5 | `clientMessageId` na API de automação | Retry de rede/Tasker não pode rodar duas vezes | S |

### 4.2 P1 — mudanças estruturais

| # | Capacidade | Por que | Esforço |
|---|---|---|---|
| 6 | Snapshot com diff + refs estáveis | Corta tokens e impede clique no elemento errado (refs são renumerados hoje) | M–L |
| 7 | `handle_dialog` | O agente não vê `alert`/`confirm`/`prompt` | M |
| 8 | Auto-dismiss de consentimento | Banner de cookie cobre o conteúdo e polui o snapshot | S–M |
| 9 | `browser_script` | Vários passos numa chamada, um snapshot no fim | M |
| 10 | Finish check | Verificar se o pedido foi cumprido antes de encerrar | M |
| 11 | Revisão de memória + sugestão de skill | Aprender com o dia sem salvar lixo | M |
| 12 | Notas em elementos (picker) | O usuário aponta "é este botão" com seletor e texto | M |
| 22 | Memória em dois níveis + por site | Bloco essential com teto de 8 KB; fatos do site atual | M |
| 23 | Predicado antes do modelo + guarda de loop | Não acordar a IA sem novidade; não reagir ao próprio efeito | S–M |

### 4.3 P2 — apostas maiores

| # | Capacidade | Por que | Esforço |
|---|---|---|---|
| 13 | Cliente MCP | Integrações sem escrever tool | L |
| 14 | Gatilho de webhook no app | Complementa o gateway da VPS | M–L |
| 15 | Cofre local + autofill | Senhas/cartões no celular, com biometria | L |
| 16 | `ask_user` com formulário / `request_api_key` | Perguntas com campo, não só botão | M |
| 17 | CRM/pipeline | Empresa/negócio/estágio sobre `people/` | M |
| 18 | Fluxo entre rotinas | Saída de uma rotina vira entrada de outra | M |
| 19 | Workflows em DAG | Pipeline visual com condição/aprovação | L |
| 20 | Canais/mailbox | Conversa compartilhada e mensagem entre agentes | L |
| 21 | Modo ensinar | Usuário demonstra uma vez; vira ferramenta | M |

---

## 5. Lacunas de mercado (4 apostas)

Detalhe em `docs/personal-agents-gap-2026-12-07.md`.

### 5.1 Precisa de você (auditoria proativa)

**O que é.** Uma revisão periódica que cruza tarefas, calendário, plano, e-mail, pessoas e hábitos e mostra no
máximo **3 coisas que precisam do usuário** — atraso, conflito, cobrança, thread sem resposta, pessoa sumida, hábito
furado. Regras em código primeiro; uma passada de modelo só ranqueia e escreve. Card na Home com ação.

**Peças que já existem.** `Overnight`, `Proactive` (wake = momento + motivo + job + check barato), `Replanner`,
cards, `Wakes`, inbox.

**Risco.** Virar ruído. Regra: no máximo 3 itens, cada um com por que apareceu e uma ação; silêncio é sucesso.

**Esforço.** M.

### 5.2 Equipe de agentes visível

**O que é.** Transformar `delegate`/`agent_pin` em agentes com nome, papel, instruções, escopo de memória, modelo e
avatar, visíveis numa tela. O usuário vê quem existe, o que sabe e o que está fazendo.

**Peças que já existem.** `delegate`, `agent_pin`, `ProfileCreate`, `EscalationGate`, pins em arquivo.

**Esforço.** M (mais UI e prompt do que engine).

### 5.3 Me ensina (aprender observando)

**O que é.** O usuário faz a tarefa uma vez; o app grava toques, texto, apps abertos e transforma em ferramenta
reutilizável com aprovação. Versão barata no navegador: gravar página + clique e mandar como texto.

**Peças que já existem.** `ScreenSkills` (replay com seletor por resource/texto/vizinho, `{input}`, `expect`,
`returns`, `read_only`), `ScreenRecording`.

**Falta.** Gravar a ação do **usuário** (Accessibility/Shizuku) e converter em skill.

**Esforço.** M na tela; S–M no navegador.

### 5.4 Cofre local + checkout assistido

**O que é.** Cofrear senhas e cartões no celular (Keystore + biometria), preencher com aprovação por origem e
primeiro uso por site; checkout assistido com `request_approval`.

**Peças que já existem.** Navegador, `request_approval`, PayPal; `vaultgate` é só o cofre do computador.

**Risco.** Alto. Fase própria, depois de tudo o mais.

**Esforço.** L.

### 5.5 Descartados (e por quê)

| Ideia | Por que não |
|---|---|
| Computador na nuvem como produto | O computador pareado já cobre; a VPS é opcional e do usuário |
| Óculos inteligentes | Fora do nosso alcance de hardware |
| Participar de reunião por vídeo | Composio cria/acha a reunião; entrar como bot é outro produto |
| Ligação telefônica (PSTN) | A voz ao vivo no WhatsApp já cobre o caso real; SIP fica para depois |
| Bot nativo de Slack/Teams | Composio lê e posta; bot próprio é manutenção e revisão de app |
| Integração nativa com Google | Composio cobre Gmail/Calendar/Drive/Docs/Sheets/Tasks |
| "Empresa virtual" de 10 agentes | 3–4 agentes focados rendem mais que 10 genéricos |
| Ponte de WhatsApp na VPS | Risco de banimento e de ToS; não vale |
| ntfy como push | Exige outro app no celular (ou distribuidor UnifiedPush); foi retirado |

---

## 6. VPS pessoal — capacidades

O contrato, o schema e as fases estão em `docs/specs/2026-12-07-servidor-pessoal-vps.md`. Resumo:

| Capacidade | Papel | Fase | Por que importa |
|---|---|---|---|
| Auth, dispositivos, sync, fila | Sincronização | F1 | O app já fala esse protocolo; hoje não há serviço |
| Agendador + jobs + handoff | Relógio e braços | F2 | Rotina roda com o celular desligado; resultado chega ao abrir |
| Webhooks assinados | Braços | F3 | GitHub, Stripe, Composio, Zapier, formulário → rotina |
| Monitores + Playwright | Braços | F4 | Preço/estoque em site com JS, sem drenar bateria |
| FCM + comandos | Campainha | F5 | Acorda o celular para rotina `phone` (Fase B) |
| Arquivos, páginas, e-mail, cofre | Braços | F6 | Um por vez, cada um com spec curta |
| Backup, métricas, auditoria | Operação | contínuo | Restore testado e custo visível |

**O que a VPS resolve que hoje é meia-boca:** o serviço de sync que o app espera não existe; o Agent Host só é
alcançável por SSH; o relógio do Android depende de Doze e de o app estar vivo; webhook não existe; monitor de
preço depende do celular acordado.

**O que ela não resolve:** sensores do celular (tela, apps, câmera, localização), latência do dia a dia e o
julgamento pessoal — por isso o cérebro continua no telefone por padrão.

### 6.1 Capacidades novas (revisão 2) — escopo fechado no app

Cada capacidade abaixo tem **escopo do app fechado** (tools, telas, dados, aceite e fallback local). "Pré-implementação"
é o que já existe no app e será reaproveitado; a implementação real no app entra na Trilha A6/A7 (§9.1) e a
implementação no servidor está na spec da VPS (§17, fases F7–F12). Nenhuma ferramenta/tela abaixo existe ainda.

#### 6.1.1 Identidade postal e presença em threads
- **Tools (app):** `mail_identity_get`, `mail_identity_set`, `mail_thread_list`, `mail_thread_get`, `mail_reply_draft`,
  além de `mail_send`/`mail_inbox` já propostos no §15.1. Enviar/responder é sempre um rascunho que passa por política/aprovação.
- **UI/Settings:** tela em Settings → Servidor → Identidade postal (endereço, aliases por contexto, donos verificados,
  limite diário, ligar/desligar); cards de rascunho/aprovação fora do chat; lista de threads com o agente.
- **Pré-implementação:** motor de e-mail Composio, `request_approval`, `people/`, `inbox/` e `cards/` atuais.
- **Regras:** só endereço verificado do dono dá ordem; texto de terceiro é marcado como dado externo; anexo vira
  `library_save` (#7); linha de divulgação de assistente; tarefa/memória extraídas continuam no `agent.db` (D27).
- **Aceite do app:** identidade configurada e lida de volta; rascunho → aprovação → envio; mensagem de terceiro não
  dispara instrução; com VPS ausente a seção aparece desabilitada e o e-mail atual continua.
- **Contrato VPS:** §17.2 (F8).

#### 6.1.2 Navegador remoto persistente com "assumir o controle"
- **Tools (app):** `browser_open(where: phone|server)`, `browser_session_list`, `browser_session_forget`,
  `browser_takeover_start`, `browser_takeover_stop`; o resto do contrato de snapshot/script/diff do `BrowserEngine` vale
  nos dois backends.
- **UI/Settings:** sheet "computador do agente" com stream de tela e entrada (modo leitura por padrão; badge de controle
  humano no takeover); Settings → Navegador remoto (ligar/desligar, sessões por site, esquecer).
- **Pré-implementação:** `browser/BrowserEngine.kt`, perfis e adaptação de site atuais; WebView segue o backend padrão.
- **Regras:** segredo digitado só pelo cofre de ação (#3), nunca pelo chat; takeover exige aprovação; resultado vira
  mídia/handoff e pode alimentar a biblioteca; site quebrado sugere revisão de skill.
- **Aceite do app:** abrir sessão no servidor, ver frames, assumir e devolver o controle; sessão sobrevive a reinício do
  app; "esquecer" revoga no servidor; sem VPS cai no WebView.
- **Contrato VPS:** §17.5 (F9).

#### 6.1.3 Cofre de ação
- **Tools (app):** `vault_item_list` (só metadados), `vault_fill` (inicia pedido de preenchimento; não recebe o segredo
  como argumento), `vault_totp` (pedido; o código nasce no celular), `vault_payment_request` (quando houver emissor).
- **UI/Settings:** `SecureInputSheet` com biometria, consentimento por origem no primeiro uso, card de aprovação de
  compra separado do modelo, lista de itens sem valor e revogação por item.
- **Pré-implementação:** protocolo/biometria do `vaultgate/`, `request_approval`, PayPal atual e a aposta 5.4.
- **Regras:** o segredo nunca passa por prompt, transcript, card, log ou ferramenta; servidor guarda cifra; compra
  sempre aprova com valor/comerciante; sem parceiro de cartão virtual, só formulário privado + TOTP.
- **Aceite do app:** segredo digitado no celular chega ao campo do navegador remoto sem aparecer em lugar nenhum;
  primeiro uso por site pede consentimento; revogar item funciona; modo só-celular continua disponível.
- **Contrato VPS:** §17.10 (F12).

#### 6.1.4 Hub de conexões e MCP na VPS
- **Tools (app):** `connection_list`, `connection_begin` (abre URL OAuth), `connection_revoke`, `mcp_client_add`,
  `mcp_client_remove`, `mcp_client_list`, `mcp_token_create`, `mcp_token_revoke`, `mcp_token_list`.
- **UI/Settings:** Settings → Servidor → Conexões (contas OAuth, status, revogar) e Clientes MCP (tokens por escopo,
  último uso, revogar); Activity mostra pedidos externos e aprovações.
- **Pré-implementação:** `tools/AppCatalog.kt`/Composio, `runtime/LocalMcpServer.kt`, `automation/` e a fila de comandos.
- **Regras:** entrada somente leitura por padrão; escrita externa vira `command`/aprovação; token de cliente só com
  escopo e hash; ferramentas de sistema/cofre nunca entram no catálogo remoto.
- **Aceite do app:** concluir um OAuth pelo link; cliente MCP externo lista ferramentas permitidas e lê memória;
  escrita enfileira aprovação; revogar token corta acesso em <1 min; MCP local atual continua.
- **Contrato VPS:** §17.6 (F9).

#### 6.1.5 Salas de projeto com equipe persistente
- **Tools (app):** `room_create`, `room_list`, `room_get`, `room_agent_add`, `room_agent_update`, `room_message_send`,
  `room_task_assign`, `room_pause`, `room_resume`, `room_cancel`; reaproveitam `delegate`, `agent_pin`, `ProfileCreate`,
  `EscalationGate`.
- **UI/Settings:** Activity → Salas (agentes, papéis, passos, custo, pausar/cancelar/perguntar); teto rígido de 3–4
  agentes; aprovação para ampliar escopo/custo; arquivos da sala aparecem na biblioteca.
- **Pré-implementação:** `delegate`, `agent_pin`, pins em arquivo, `EscalationGate` e `ProfileCreate`.
- **Regras:** especialista não fala direto com o usuário; agente não amplia os próprios poderes; memória separada por
  sala/agente; cérebro padrão continua no celular.
- **Aceite do app:** criar sala com 3 agentes; líder delega e revisa; especialista não fala com o usuário; arquivo
  compartilhado aparece; pausar interrompe; sem VPS, `delegate` atual continua.
- **Contrato VPS:** §17.9 (F11).

#### 6.1.6 Sentinelas de tópico com dossiê incremental
- **Tools (app):** `watch_topic_create`, `watch_topic_list`, `watch_topic_pause`, `watch_topic_delete`,
  `watch_topic_evidence`; `watcher_save` atual continua para o caso script.
- **UI/Settings:** tela de acompanhamento com fontes, linha do tempo, diff e citações; cards e digest; orçamento,
  frequência e quiet hours por sentinela.
- **Pré-implementação:** `triggers/Watchers.kt`, `Wakes.kt`, `cards/`, `needs_you` e `Overnight`.
- **Regras:** somente leitura; só acorda modelo com mudança relevante; citação/fonte obrigatória; "esquecer tópico"
  apaga estado e snapshots; sem bypass de captcha/paywall.
- **Aceite do app:** criar sentinela com 3 fontes; ruído não notifica; mudança relevante chega com evidência; pausar e
  apagar funcionam; sem VPS, watcher local continua.
- **Contrato VPS:** §17.7 (F10).

#### 6.1.7 Biblioteca pessoal indexada e arquivista
- **Tools (app):** `library_save`, `library_search`, `library_get`, `library_share`, `library_delete`; itens aparecem
  como cards com trecho/fonte; vínculo com memória, `people/` e salas.
- **UI/Settings:** "Guardar no agente" no share sheet e câmera; busca por texto e semântica; tela de uso, retenção e
  expurgo por origem; links privados com prazo/revogação.
- **Pré-implementação:** `run_code`/arquivos atuais, memória wiki, `media_*`, `link_share` proposto.
- **Regras:** arquivo e índice são do servidor (D27); app guarda referência/cache; conteúdo sensível cifrado/retenção
  curta; nunca logar conteúdo; apagar remove derivados de OCR/índice.
- **Aceite do app:** salvar PDF/imagem/áudio do celular; OCR/indexação assíncrona; busca acha trecho; compartilhar com
  prazo e revogar; apagar; fila offline; sem VPS, memória/arquivos atuais.
- **Contrato VPS:** §17.3 (F8).

#### 6.1.8 Guardião de recibos, assinaturas e obrigações
- **Tools (app):** `receipt_list`, `receipt_get`, `subscription_list`, `subscription_update`, `obligation_list`,
  `obligation_ack`, `obligation_snooze`.
- **UI/Settings:** cards "Renovações do mês"/"O que precisa de você"; lista de assinaturas e obrigações com fonte;
  confirmação de extração duvidosa; cancelar/contestar só por aprovação e navegador remoto.
- **Pré-implementação:** `needs_you`, `triggers/` (lembretes), `mail_*` (#6.1.1), biblioteca (#6.1.7), `request_approval`.
- **Regras:** sem conexão bancária; leitura por padrão; extração sempre com fonte/confiança; nenhum lançamento silencioso;
  dados financeiros cifrados e com retenção própria.
- **Aceite do app:** encaminhar recibo → campos com fonte; ambíguo pergunta; previsão mensal; vencimento vira lembrete;
  cancelar só com aprovação; sem VPS, cadastro manual de recibo/assinatura.
- **Contrato VPS:** §17.4 (F8).

#### 6.1.9 Briefing e pós-briefing de reuniões e conversas
- **Tools (app):** `meeting_brief_prepare`, `meeting_notes_upload`, `meeting_get`, `meeting_followup_draft`; entrada por
  calendário/Composio e share sheet (áudio/notas); sem bot entrando em chamada.
- **UI/Settings:** card de preparo antes do evento (pessoas, threads, documentos, tarefas abertas, achados de sentinelas);
  ata pesquisável depois; sugestões de tarefas/memória (não cria em silêncio); consentimento, indicador e retenção.
- **Pré-implementação:** `calendar/CalendarPlan`, Composio, `people/`, `tasks/`, memória, `media_*` e fila de jobs.
- **Regras:** só processa áudio/notas fornecidos pelo usuário com consentimento; transcrição/ata fica no servidor com TTL
  curto; follow-up só rascunho; redigir tópico sensível antes do modelo; nunca entrar em chamada de vídeo.
- **Aceite do app:** evento gera card com citações; áudio enviado volta com transcrição/decisões; tarefas sugeridas e não
  silenciosas; apagar transcrição; sem VPS, transcrição curta local.
- **Contrato VPS:** §17.8 (F10).

#### 6.1.10 Política de autonomia, aprovações assíncronas e freio de mão
- **Tools (app):** `policy_get`, `policy_set`, `approval_list`, `approval_respond`, `agent_pause`, `agent_resume`,
  `activity_report`.
- **UI/Settings:** Settings → Autonomia e segurança (permitir/perguntar/negar por ferramenta/ação, tetos de dinheiro/
  tokens/mensagens/jobs, quiet hours, prazo e padrão da aprovação, pausa global/por agente/rotina); cards de aprovação e
  link assinado de uso único; Activity com ações/custos/saídas; biometria para alto risco.
- **Pré-implementação:** `request_approval`, `EscalationGate`, `automation/`, `Routines.kt`, `AgentLog`, comandos Fase B.
- **Regras:** a regra nasce no app e é espelhada na VPS (D25); o modelo nunca aprova a si mesmo; padrão negar; aprovação
  não carrega segredo; o servidor aplica a política independentemente do prompt; ações locais respeitam a política local
  offline.
- **Aceite do app:** prompt malicioso não fura regra; aprovação expirada nega; link funciona uma vez; pausa global para
  fila/jobs/monitores/saída; relatório lista ações e custos; `request_approval` atual continua sem VPS.
- **Contrato VPS:** §17.1 (F7).

O mapa de tabelas, endpoints, jobs e aceite de cada uma está na spec da VPS, §17; a ordem de execução é F1 → F2 → F7 →
F3/F4 → F8 → F9 → F10 → F11 → F12 (com F5/F6 conforme necessidade).

---

## 7. Arquitetura alvo

```
                        ┌──────────────────────────────┐
                        │  VPS do usuário (Dokploy)    │
                        │                              │
  celular ── WSS/TLS ──▶│  agent-server (Bun, 443)     │
  (agent.db, cérebro)   │   auth · sync · fila · cron  │
        ▲               │   webhooks · métricas        │
        │ long-poll     │        │                     │
        │               │        ▼                     │
        │               │  agent-host (interno)        │
        │               │   jobs · Playwright · mídia  │
        │               └──────────────────────────────┘
        │
        │ pareado (opcional)          ┌────────────────────────┐
        └──────── computador ────────▶│  server/ (casa)        │
                                     │  spec da família       │
                                     │  household.db · fam.*  │
                                     └────────────────────────┘
```

- **O celular sempre inicia a conexão.** Nenhuma porta aberta no telefone; funciona atrás de CGNAT.
- **Só o `agent-server` é público.** `agent-host` e o navegador headless ficam na rede interna.
- **Autoridade por dado.** O `agent.db` é do cérebro pessoal; o servidor guarda fila, agenda, webhooks, arquivos e
  resultados. O turno pessoal chega à casa só por `house_*` → `fam.*` (D12/D30 da família).
- **Dois serviços, um VPS.** `server/` (casa) e `server-personal/` (pessoal), containers, dados, segredos e domínios
  separados; falha compartilhada, backup independente (família §8.1.1).
- **Uma árvore de código por serviço.** `app/` continua Kotlin; `host/` continua Node (compatibilidade com
  `machine_host_setup`); `server/` e `server-personal/` são Bun.

### 7.1 Fluxos principais

1. **Rotina `phone`** — agenda local (como hoje), resultado no chat.
2. **Rotina `server`** — `agent-server` dispara no slot, roda job em `agent-host`, grava o resultado como `handoff`;
   o app puxa ao abrir (Fase A) ou recebe FCM (Fase B).
3. **Rotina `auto`** — o servidor tenta; se o job precisa de tela/app/localização, emite comando para o celular
   (Fase B) ou espera o próximo contato.
4. **Webhook** — POST assinado → verificação + dedupe → job/rotina → resultado como `handoff`.
5. **Monitor** — script/HTTP/Playwright no servidor, estado persistido, só acorda o modelo quando `fire: true`.
6. **Casa** — chat familiar e contador continuam no `server/`, sem relação com os fluxos acima além do `house_*`.

**Fluxos da revisão 2 (detalhe na spec da VPS, §17):**

7. **Identidade postal** — e-mail do dono ou de terceiro → ingress (provedor/adaptador) → thread + job → política →
   rascunho/aprovação → envio; anexo vira item da biblioteca.
8. **Navegador remoto** — app abre sessão no servidor → stream WSS; takeover humano quando o site pede; resultado vira
   handoff/biblioteca; o WebView local continua o caminho padrão.
9. **Sentinelas, biblioteca e guardião** — scheduler/upload → job sem modelo (ou `agent` só quando `fire`) → dossiê/
   card; recibo vira assinatura/obrigação/renovação no ledger do servidor.
10. **Política e salas** — toda ação de servidor/comando/webhook/saída passa antes pelo gate de política/aprovação (F7);
    salas de projeto rodam no `agent-host` com orçamento, workspace e supervisão do app (F11).

---

## 8. Segurança e privacidade

| Risco | Regra |
|---|---|
| VPS exposta | Só 443; `agent-server` atrás do Traefik; `agent-host` sem porta; sem CORS |
| Roubo de token | Token opaco de 32 bytes, guardado só como SHA-256, revogável por dispositivo |
| Senha | `Bun.password` (argon2id); registro fechado após a primeira conta; convite de 10 min |
| Webhook forjado | HMAC Standard Webhooks, janela de 5 min, dedupe por delivery id, corpo limitado |
| SSRF em job/monitor | Allowlist de esquema/host, bloqueio de IP privado, timeout, kill tree |
| Job fugindo do sandbox | Container sem porta, usuário não-root, sem docker socket, limites de CPU/memória |
| Segredo em log | Redação de header/env e de valores registrados; nunca devolver segredo ao modelo |
| Backup perdido | Backup diário (7) + semanal (4), cifrado, fora da VPS; teste de restore |
| Confusão com a casa | `server/` e `server-personal/` separados; nenhum dos dois lê o banco do outro |
| Dependência de Google | FCM é opcional; sem ele o resultado chega ao abrir o app (Fase A) |
| E-mail forjado/phishing | SPF/DKIM/DMARC no subdomínio; só dono verificado instrui; corpo de terceiro é dado; saída por política; limite de envio |
| Sessão de site roubada | Perfis/cookies cifrados por site, expiração por inatividade, apagar por site, sem porta pública no host |
| Segredo vazado no transcript | Formulário privado/TOTP no celular; segredo nunca vai ao modelo, card ou log; servidor guarda cifra |
| Abuso do hub OAuth/MCP | Token por cliente com hash, escopo mínimo, allowlist de ferramentas, rate limit, auditoria e revogação |
| Furo no freio de mão | Política avaliada fora do modelo, padrão negar, aprovação de uso único com prazo, kill switch, teste de bypass |
| Biblioteca/recibos/reuniões sensíveis | Cifra em repouso, retenção curta configurável, consentimento de gravação, redação antes do modelo e expurgo de derivados |
| Sala de projeto sem limite | Teto de 3–4 agentes, orçamento/tempo máximos, kill switch por sala, agente não amplia o próprio escopo |

---

## 9. Roadmap

### 9.1 Trilha A — app (sem VPS)

| Marco | Entrega | Aceite |
|---|---|---|
| A1 | P0 do OpenBot (itens 1–5) | Rotina silenciosa; formulário completo; busca; automação idempotente |
| A2 | P1 de navegador e memória (6–9, 12, 22, 23) | Fluxo de 10 ações sem reler a página; refs não trocam; banner de cookie some; rotina não acorda sem novidade |
| A3 | P1 de aprendizado e verificação (10, 11) | Revisão noturna sugere skill; turno longo se auto-verifica |
| A4 | Mercado (5.1 e 5.2) | Card "Precisa de você" com até 3 itens; tela de equipe |
| A5 | Mercado (5.3) e P2 sob demanda | Skill aprendida do usuário; MCP/cofre conforme apetite |
| A6 | App da revisão 2 — contratos e fallbacks (§6.1): política, identidade postal, biblioteca, sentinelas e guardião | Cada tool/tela/seção com dados, aprovação e fallback local; AppKnowledge/SettingsGuide atualizados; funciona sem VPS |
| A7 | App da revisão 2 — navegador remoto/takeover, hub OAuth/MCP, briefing de reuniões, salas e cofre de ação | Stream/takeover no celular, tokens e escopos, cards de briefing/salas, formulário privado biométrico; aceite de cada §6.1 |

### 9.2 Trilha B — VPS

F1 → F2 → **F7** → F3 → F4 → **F8** → **F9** → **F10** → **F11** → **F12**, com F5/F6 conforme necessidade, como
no spec pessoal (§14). F7 (política/aprovações/freio) vem antes de qualquer ação externa desassistida; F8 entrega
identidade postal, biblioteca e guardião; F9 navegador remoto e hub OAuth/MCP; F10 sentinelas e briefing; F11 salas
de projeto; F12 cofre de ação. F6 continua a fundação (arquivos, páginas, e-mail base, cofre cifrado).

### 9.3 Trilha C — produto

C1 "Precisa de você" (depende de A1 e do calendário/e-mail já existentes), C2 equipe visível (depende de A1),
C3 me ensina (depende de A2 para o navegador), C4 cofre (por último), **C5 presença e servidor pessoal** (itens
4.1–4.10, escopo do app em §6.1 e fases F7–F12 na VPS).

### 9.4 Ordem recomendada

1. **A1 + B1 em paralelo** — P0 melhora o dia a dia; F1 é o alicerce do servidor e não toca no APK.
2. **B2** — a primeira rotina que roda com o celular desligado é o "uau" do servidor.
3. **A2 + B7 (freio de mão)** — o navegador é onde o agente mais trabalha; a política fora do modelo é pré-requisito
   para qualquer ação externa desassistida (envio de e-mail, compra, agente de projeto).
4. **B3 → A6 → B8** — webhooks; contratos do app e servidor de identidade postal, biblioteca e guardião.
5. **A3/A4 → B4 → B9/B10** — memória/verificação; depois navegador remoto, hub OAuth/MCP, sentinelas e briefing.
6. **C1/C2, B5, A5/A7, B11, C3, F6/C4, B12** — produto, salas de projeto, aprendizado e, por último, cofre de ação.

Dependências: C1 precisa de A1; C2 precisa de A1; C3 precisa de A2; B2 não depende de A; B5 depende de B1–B4;
C5/F8–F12 dependem de D25–D27 e F7; B9/F9 depende de F4/F6; B11/F11 depende de F2/F7; B12/F12 depende de
F6/F7/F9 e não é pré-requisito de nada, mas é o maior risco.

---

## 10. O que não fazer

| Não fazer | Por quê |
|---|---|
| Mover o cérebro para a VPS por padrão | Perde tela, apps, câmera, localização e aumenta a latência; privacidade pior |
| Copiar código do OpenBot | PolyForm Noncommercial 1.0.0 contra MIT; só ideias |
| Ponte de WhatsApp na VPS | ToS e risco de banimento |
| Proxy aberto / navegador sem sandbox | SSRF e abuso; allowlist e container |
| Servidor compartilhado nosso | Quebra o "seu servidor, suas regras" e o modelo MIT |
| Token ou URL fixos no BuildConfig | Sem lock-in; configuração é runtime e revogável |
| Push para o chat da casa | D11 da família continua valendo; alarme local |
| Migração destrutiva | Perda de dados; migração explícita + teste de upgrade |
| Um container para os dois serviços | Um comprometimento derruba os dois; separar dados e segredos |
| "Empresa virtual" de 10 agentes | Ruído; 3–4 agentes focados |

---

## 11. Riscos

| Risco | Impacto | Mitigação |
|---|---|---|
| VPS comprometida | Alto | Superfície mínima, tokens hasheados, secrets 0600, auditoria, backup fora |
| Custo/abuso de jobs | Médio | Limites por job, cota diária, kill tree, métricas |
| Chave de provedor no servidor | Alto | Chave dedicada, limite diário, 0600, rotação; modo só script/HTTP |
| Dependência de FCM | Médio | Opcional; sem ele, resultado ao abrir (Fase A) |
| Rotina `server` sem julgamento | Médio | `auto` e predicado; modelo só quando necessário |
| Dois specs divergirem | Médio | §13 e §8.1.1 da família; documento específico vence |
| Doze/bateria no celular | Médio | Híbrido; servidor assume o que é 24h |
| Escopo crescer demais | Alto | Ondas e critérios de aceite; P2 só com demanda |
| Restore nunca testado | Alto | Teste de restore faz parte do aceite de F1/F2 |

---

## 12. Critérios de sucesso

- **Confiabilidade:** rotina `server` executa no slot em ≥99% dos dias, com resultado visível ao abrir o app.
- **Latência:** webhook → job → resultado em <60 s para jobs simples; FCM <5 s quando ligado.
- **Bateria:** nenhuma regressão mensurável no consumo diário do app com a VPS ligada.
- **Ruído:** "Precisa de você" com ≤3 itens e taxa de ação do usuário >30%.
- **Segurança:** zero segredo em log/transcript; restore testado; revogação de dispositivo em <1 min.
- **Foco:** nenhuma feature P2 entra antes de A1+B2 estarem estáveis.
- **Presença e autonomia:** nenhuma saída externa sem política; aprovação expirada nunca executa; kill switch em <5 s.
- **Segredos:** zero segredo em transcript/log/card; restore do cofre cifrado testado.
- **Biblioteca e sentinelas:** busca responde com fonte; sentinela só acorda com mudança relevante; retenção e expurgo testados.
- **Documentação:** os seis documentos do §13 consistentes entre si a cada fase.

---

## 13. Relação com os outros documentos

| Documento | O que ele é dono | O que este spec faz |
|---|---|---|
| `docs/openbot-analysis-2026-12-06.md` | Detalhe, evidência e desenho dos 23 itens | Resume, prioriza e encaixa no roadmap |
| `docs/personal-agents-gap-2026-12-07.md` | Matriz de 20 funções e as 4 apostas | Resume, ordena e liga às trilhas |
| `docs/vps-capabilities-2026-12-07.md` | Racional das capacidades da VPS | Resume e conecta ao produto |
| `docs/vps-dokploy-2026-12-07.md` | Passo a passo de deploy no Dokploy | Referencia; não repete |
| `docs/specs/2026-12-07-servidor-pessoal-vps.md` | Contrato, schema, fases F1–F12, segurança | Usa como fonte da trilha B e do contrato de implementação da revisão 2 (§17) |
| `docs/specs/2026-11-28-familia-e-contador-design.md` | Sistema de casa/contador, `fam.*`, `household.db` | Alinha (§8.1.1) e não duplica |

Regra: se este documento divergir de um específico, o específico vale e este é corrigido. As 10 capacidades da
revisão 2 estão incorporadas a este documento (§6.1/§7/§8/§9/§14/§15) e à spec da VPS (§4/§5/§9/§11–§17); não há
terceira spec.

---

## 14. Pontos abertos (para decidir)

| # | Ponto | Recomendação |
|---|---|---|
| 1 | `server-personal/` no mesmo repo ou repo separado | Mesmo repo por enquanto: um deploy, separação por container e diretório |
| 2 | Rotina `server` com modelo | Chave dedicada com limite diário; script/HTTP puro como modo alternativo |
| 3 | FCM agora ou depois | Depois de F1–F4; o valor de F2 não depende de push |
| 4 | Começar por A1 ou B1 | Em paralelo: A1 no app, B1 no servidor |
| 5 | Escopo do "Precisa de você" | Começar por tarefas atrasadas, conflito de agenda e e-mail sem resposta |
| 6 | `web_search` | Provedor com chave quando houver; fallback DuckDuckGo via `web_fetch` |
| 7 | Cofre | Fase própria, depois de B4 e C2; nunca antes de A2 |
| 8 | Nome/domínio do serviço pessoal | `agent.` para o pessoal, `casa.` para a casa; e-mail em subdomínio dedicado (`mail.`/`agente.`) para não misturar com a caixa pessoal (exemplo, não obrigação) |
| 9 | Ingresso/saída de e-mail do agente | Subdomínio com SPF/DKIM/DMARC; ingresso por provedor (webhook assinado) ou MTA isolado no compose; saída por relay do provedor; nada de MTA aberto no `agent-server` |
| 10 | Emissor do cartão de uso único | Não há parceiro definido; sem emissor, a F12 entrega só formulário privado + TOTP/passkey e a compra continua manual |
| 11 | Whisper/embeddings no servidor | Modelo local pequeno no `agent-host` quando couber nos limites; fallback API com chave D19 e limite diário |
| 12 | Esquema de política e escopos MCP | JSON mínimo: permitir/perguntar/negar + orçamento + quiet hours; escopos `read:*`/`write:*`/`run:*`; fechado no aceite da F7 |

---

## 15. Anexos

### 15.1 Ferramentas propostas (nomes)

**App, OpenBot P0/P1:** `routine_no_update`, `browser_fill`, `browser_select`, `browser_check`, `browser_hover`,
`browser_drag`, `browser_dialog`, `browser_script`, `web_search`, `skill_read`; `memory_save` ganha `essential` e
`site`.

**App, VPS:** `server_status`, `server_job_run`, `server_job_list`, `server_job_logs`, `webhook_create`,
`webhook_list`, `webhook_rotate`, `page_publish`, `link_share`, `mail_send`, `mail_inbox`, `device_list`,
`device_send`, `backup_now`, `backup_restore`, `usage_report`.

**App, produto:** `needs_you`, `agent_team_list`, `agent_team_update`, `teach_start`, `teach_stop`,
`vault_item_list`, `vault_fill`.

**App, revisão 2 (§6.1):** `mail_identity_get`, `mail_identity_set`, `mail_thread_list`, `mail_thread_get`,
`mail_reply_draft`, `mail_send`, `mail_inbox`; `browser_open`, `browser_session_list`, `browser_session_forget`,
`browser_takeover_start`, `browser_takeover_stop`; `vault_item_list`, `vault_fill`, `vault_totp`,
`vault_payment_request`; `connection_list`, `connection_begin`, `connection_revoke`, `mcp_client_add`,
`mcp_client_remove`, `mcp_client_list`, `mcp_token_create`, `mcp_token_revoke`, `mcp_token_list`; `room_create`,
`room_list`, `room_get`, `room_agent_add`, `room_agent_update`, `room_message_send`, `room_task_assign`, `room_pause`,
`room_resume`, `room_cancel`; `watch_topic_create`, `watch_topic_list`, `watch_topic_pause`, `watch_topic_delete`,
`watch_topic_evidence`; `library_save`, `library_search`, `library_get`, `library_share`, `library_delete`;
`receipt_list`, `receipt_get`, `subscription_list`, `subscription_update`, `obligation_list`, `obligation_ack`,
`obligation_snooze`; `meeting_brief_prepare`, `meeting_notes_upload`, `meeting_get`, `meeting_followup_draft`;
`policy_get`, `policy_set`, `approval_list`, `approval_respond`, `agent_pause`, `agent_resume`, `activity_report`.

Nenhuma dessas ferramentas existe hoje; os nomes são proposta.

### 15.2 Glossário

- **Cérebro pessoal** — o agente no celular, com `agent.db`.
- **Computador pareado** — máquina do usuário que roda o agente via `remote/`; opcional.
- **Serviço pessoal** — `agent-server` na VPS do usuário; sync, relógio, braços, campainha.
- **Serviço da casa** — `server/` com `household.db` e `fam.*`; spec da família.
- **Handoff** — resultado de job entregue ao app como mudança de sync.
- **Fase A / Fase B** — servidor sem mudança no APK / com entidade de comando e push.
- **Watcher** — script sem modelo que só acorda a IA quando `fire: true`.

### 15.3 Histórico

- **Revisão 1 — 2026-12-07** — consolidação da sessão (OpenBot + mercado + VPS + alinhamento com a família).
  Nada implementado.
- **Revisão 2 — 2026-12-15** — incorpora as 10 capacidades de presença e servidor pessoal analisadas em
  2026-12-15 (identidade postal, navegador remoto com takeover, cofre de ação, hub OAuth/MCP, salas de projeto,
  sentinelas de tópico, biblioteca indexada, guardião de recibos/assinaturas, briefing de reuniões e política de
  autonomia); escopo do app em §6.1, contrato e fases F7–F12 na spec do servidor pessoal (§17). Nada implementado.
