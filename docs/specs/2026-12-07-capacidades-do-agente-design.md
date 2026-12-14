# Capacidades do agente, VPS pessoal e o que aprendemos — spec

> **Status:** proposta consolidada para revisão. **Nada implementado.**
> **Escopo:** tudo o que foi discutido nas sessões de 2026-12-06/07 — a análise do OpenBot, a comparação com os
> agentes do mercado, o desenho do servidor pessoal na VPS e o alinhamento com o sistema de casa/família.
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

### 9.2 Trilha B — VPS

F1 → F2 → F3 → F4 → F5 → F6, como no spec pessoal. F1 e F2 são o mínimo útil; F3 destrava o mundo externo; F4
substitui o monitor que hoje depende do celular; F5 só depois de F1–F4 estáveis; F6 é um item por vez.

### 9.3 Trilha C — produto

C1 "Precisa de você" (depende de A1 e do calendário/e-mail já existentes), C2 equipe visível (depende de A1),
C3 me ensina (depende de A2 para o navegador), C4 cofre (por último).

### 9.4 Ordem recomendada

1. **A1 + B1 em paralelo** — P0 melhora o dia a dia; F1 é o alicerce do servidor e não toca no APK.
2. **B2** — a primeira rotina que roda com o celular desligado é o "uau" do servidor.
3. **A2** — o navegador é onde o agente mais trabalha; diff e formulário pagam rápido.
4. **B3** — webhooks; em seguida **C1**.
5. **A3/A4**, depois **B4**, **C2**, **B5**, **A5**, **C3**, **F6**, **C4**.

Dependências: C1 precisa de A1; C2 precisa de A1; C3 precisa de A2; B2 não depende de A; B5 depende de B1–B4; C4
não depende de nada, mas é o maior risco.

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
- **Documentação:** os seis documentos do §13 consistentes entre si a cada fase.

---

## 13. Relação com os outros documentos

| Documento | O que ele é dono | O que este spec faz |
|---|---|---|
| `docs/openbot-analysis-2026-12-06.md` | Detalhe, evidência e desenho dos 23 itens | Resume, prioriza e encaixa no roadmap |
| `docs/personal-agents-gap-2026-12-07.md` | Matriz de 20 funções e as 4 apostas | Resume, ordena e liga às trilhas |
| `docs/vps-capabilities-2026-12-07.md` | Racional das capacidades da VPS | Resume e conecta ao produto |
| `docs/vps-dokploy-2026-12-07.md` | Passo a passo de deploy no Dokploy | Referencia; não repete |
| `docs/specs/2026-12-07-servidor-pessoal-vps.md` | Contrato, schema, fases F1–F6, segurança | Usa como fonte da trilha B |
| `docs/specs/2026-11-28-familia-e-contador-design.md` | Sistema de casa/contador, `fam.*`, `household.db` | Alinha (§8.1.1) e não duplica |

Regra: se este documento divergir de um específico, o específico vale e este é corrigido.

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
| 8 | Nome/domínio do serviço pessoal | `agent.` para o pessoal, `casa.` para a casa (exemplo, não obrigação) |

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
