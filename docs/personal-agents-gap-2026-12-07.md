# Agentes pessoais de mercado × nosso app — o que cabe

> Comparativo Dots (OpenAI), Grok Bot (xAI), Muse (Meta), Gemini Task (Google) e Claude Duet (Anthropic),
> recebido em 2026-12-07, confrontado com o código deste repo. Complementa `docs/openbot-analysis-2026-12-06.md`
> (mecanismos que valem portar do OpenBot).

## 1. Antes da tabela: o que a comparação realmente mede

As colunas "24 horas por dia" e "computador próprio na nuvem" descrevem a mesma coisa: um servidor sempre ligado
que o usuário aluga. Nosso app é o oposto por desenho — roda **no celular do usuário**, com os dados no aparelho, e
usa o **computador pareado** (`remote/`, `host/agent-host.mjs`, `machines/` por SSH) quando precisa de algo maior.
Isso é uma escolha de posicionamento (privacidade, custo zero de servidor, contas que já estão no telefone), não uma
lacuna a preencher. Onde a tabela diz "nuvem", nosso equivalente honesto é "seu aparelho + seu PC".

Também vale desconfiar dos 🟢: muita coisa é "cria o evento no Meet", não "participa da reunião"; "manda mensagem no
Slack", não "vive no Slack". A comparação abaixo é de **capacidade funcional**, não de profundidade.

## 2. Matriz

| # | Funcionalidade | Nosso estado | Evidência no repo | Veredito |
|---|---|---|---|---|
| 1 | Trabalhar 24h | **Parcial** | `triggers/Routines.kt`, `system/WorkService`, `Overnight.kt`, `Wakes` (WorkManager + alarmes) | Manter. Doze/bateria impõem limites; o pareado cobre o pesado |
| 2 | Computador na nuvem | **Não (por desenho)** | `remote/`, `host/agent-host.mjs`, `machines/` | Não perseguir. "Seu PC", não uma VM |
| 3 | Memória e personalização | **Sim, forte** | `tools/MemoryTools.kt` (wiki + links), `Overnight` | Manter; evoluir para dois níveis (doc OpenBot #22) |
| 4 | Tomar iniciativa sozinho | **Parcial** | `Wakes` (razão + check barato), `Proactive.kt`, `Replanner.kt`, `Overnight` | **Investir**: falta auditoria entre dados (aposta 1) |
| 5 | Tarefas recorrentes | **Sim, forte** | rotinas `at/daily/weekly/interval/email/notification/watch/card/nightly` | Manter |
| 6 | Navegar e interagir com sites | **Sim, forte** | `browser/BrowserEngine.kt` + `site_probe` + `browser_network/console/eval` | Manter; diff de snapshot (doc OpenBot #6) |
| 7 | E-mail e agenda | **Sim, via Composio** | `AppCatalog` (gmail, googlecalendar, outlook), `inbox_*`, morning brief | Manter; aprofundar triagem |
| 8 | Documentos e planilhas | **Sim** | `run_code` (Node, CSV/HTML/SVG/PDF) + Composio (Docs/Sheets/Drive) | Manter |
| 9 | Monitorar preços/ofertas | **Sim, e barato** | `Watchers.kt` (script Node sem modelo), `cards/CardScripts.kt` | Manter; é diferencial nosso |
| 10 | Compras e reservas | **Parcial** | browser + `request_approval` + `vault_confirm` (cofre do PC) + PayPal | **Investir depois**: cofre local + preencher cartão (aposta 4) |
| 11 | Acessar seu computador | **Sim** | `remote/`, `handoff/`, `machines/` (SSH) | Manter; é vantagem sobre Grok/Muse/Duet |
| 12 | Criar equipe de agentes | **Sim, mas invisível** | `delegate`, `agent_pin/unpin`, `agents_pinned`, `ProfileCreate`, `EscalationGate` | **Investir**: produto, não mecanismo (aposta 3) |
| 13 | Aprender observando você | **Parcial** | `ScreenSkillSave` aprende da execução **do agente**; `ScreenRecording` grava a tela | **Investir**: gravar a execução **do usuário** (aposta 2) |
| 14 | Programar e criar sistemas | **Sim, forte** | `run_code`, `webapp_save` (tools por site), `miniapps`, cards | Manter |
| 15 | Conversar por voz | **Sim, forte** | `voice_note`, ditado, wake word, `place_whatsapp_call` (voz ao vivo) | Manter |
| 16 | WhatsApp direto | **Sim, via navegador** | WhatsApp Web no browser próprio + chamadas | Manter; frágil por natureza, mas local |
| 17 | Videoconferências | **Parcial (criar/achar)** | Composio: googlemeet, zoom | **Pular** participação; criar/achar basta |
| 18 | Óculos inteligentes | **Não** | `wear/` (relógio) | **Pular**: hardware; o pulso já é nosso wearable |
| 19 | Slack e Teams | **Parcial (postar/ler)** | Composio: slack, microsoft_teams | Depois, se houver demanda; bot nativo é produto |
| 20 | Google nativo | **Parcial (via Composio)** | OAuth gerenciado pelo Composio | Manter; integração de OS não compensa |

## 3. As quatro apostas que valem

### 3.1 "O que precisa de você" — iniciativa que encontra problemas (Claude Duet)

**Por que.** É o único ⭐ do Duet e o que a tabela chama de "identificar problemas sem você pedir". Temos os dados
(tarefas, metas, hábitos, plano do dia, inbox, pessoas, lugares, notificações, e-mail) e os gatilhos (rotinas,
wakes), mas nada que **cruze** esses dados e devolva "olha isto".

**O que construir.** Uma varredura diária + ao abrir o app, em duas camadas:
1. **Regras em código** (sem modelo, barato): tarefa atrasada ou bloqueada há N dias; conflito de agenda e tempo de
   deslocamento; plano do dia furado (`Replanner` já detecta); conta/assinatura vencendo (e-mail); conversa
   importante sem resposta; pessoa que sumiu; hábito perdido; compromisso sem preparo.
2. **Uma passada de modelo** para ranquear no máximo 3 itens e escrever uma linha acionável em cada um.

**Formato.** Card "Precisa de você" na Home, cada item com um botão (ver, adiar, resolver). Nunca vira mensagem de
chat não pedida.

**Reuso.** `Overnight` (passe noturno), `Replanner`, `cards/`, `Wakes`, `inbox_*`. **Esforço M.** Guardas: teto de 3
itens/dia, silêncio em quiet hours, snooze.

### 3.2 Ensinar por demonstração (Grok Bot)

**Por que.** O outro ⭐ do Grok. Já temos o mais difícil: o motor de replay de tela (`ScreenSkills`: seletor por
recurso/texto/vizinhança, `{input}` templating, `expect`, `returns`, aprovação do usuário) e a gravação
(`ScreenRecording`: passos + screenshots, 150 MiB/40 runs). Falta gravar **o usuário**, não o agente.

**O que construir.** Modo "Me ensina": o usuário executa a tarefa uma vez; capturamos toques, texto e aberturas de
app (Accessibility/Shizuku) com screenshots; ao parar, convertemos para passos `ScreenSkills`, trocamos literais por
inputs e o agente nomeia/descreve; o usuário aprova e vira `app_<app>_<tool>`.

**Versão barata.** No navegador próprio: modo "gravar" que registra página + clique (role/name) e manda isso como
texto para o agente transformar em rotina (é o teach mode do OpenBot, doc anterior #21).

**Riscos.** Permissões, telas sensíveis (blocklist já existe), replay frágil. **Esforço M** (tela) / **S–M** (browser).

### 3.3 Equipe de agentes visível (Grok Bot)

**Por que.** Temos a mecânica e ela está escondida: `delegate` cria helpers, `agent_pin` persiste um agente com
conhecimento e histórico, `ProfileCreate` dá escopo de contas, `EscalationGate` impede helper de falar direto com o
usuário. Falta o produto.

**O que construir.** Tela "Agentes": nome, papel, instruções próprias, escopo de memória, modelo, avatar, liga/desliga;
delegação a partir do chat principal; um log de equipe com resultados. Reusar `PinnedAgents`, `profiles`, `delegate`.

**Cuidados.** Teto de agentes, custo por agente, e não deixar um agente ampliar os próprios poderes (regra "só
pessoa" do OpenBot). **Esforço M**, majoritariamente UI + prompt.

### 3.4 Compras e reservas assistidas (Muse)

**Por que.** O ⭐ do Muse é ser um secretário no WhatsApp que compra e reserva. Temos navegador, aprovação explícita
e PayPal, mas não temos cofre local de cartão/senha — dependemos do cofre do computador.

**O que construir, em fases.** 1) preencher endereço/contato e navegar até o checkout com aprovação; 2) cofre local
(Keystore + biometria) com `fill_card`/`submit_secret` e aprovação no primeiro uso por site; 3) recibos salvos e
acompanhamento de pedido como card.

**Riscos.** Alto. Fazer só depois de 3.1–3.3. Referência de desenho: doc OpenBot #15. **Esforço L.**

## 4. O que não vale perseguir

| Item | Por quê |
|---|---|
| Computador na nuvem | Produto de hospedagem, não de agente. Nosso par é "seu PC" (`remote/`, SSH) |
| Óculos inteligentes | Hardware. Já temos pulso (`wear/`) e o celular no bolso |
| Participar de videoconferência | Áudio/vídeo em reunião é frágil, invasivo e cheio de caso de borda. Criar/achar reunião (Composio) resolve o pedido real |
| Telefonar para empresas (PSTN) | Regional e sensível. Nossa versão já existe: voz ao vivo no WhatsApp (`place_whatsapp_call`) |
| Bot nativo em Slack/Teams | Composio já lê e posta. Bot de workspace é outro produto, com OAuth e administração |
| Integração "nativa" com Google | Composio cobre Gmail/Agenda/Drive/Docs/Sheets. Integração de OS não muda a tarefa |
| Criar "empresa virtual" de 10 agentes | O valor está em 3–4 agentes com papel claro; mais que isso é custo e confusão |

## 5. Posicionamento em uma linha

Eles vendem **um servidor sempre ligado com seus logins**. Nós vendemos **o seu telefone, suas contas, seus
arquivos e o seu computador** — sem servidor, sem conta nova, com aprovação humana nas ações que importam. O que
precisamos não é de mais capacidade (já temos quase toda a tabela); é **visibilidade**: mostrar a equipe, mostrar o
que o agente aprendeu, e mostrar o que ele encontrou sozinho.

## 6. Ordem sugerida

1. **"Precisa de você"** — reusa o que existe, impacto percebido imediato.
2. **Equipe visível** — transforma capacidade escondida em produto.
3. **Me ensina (browser, depois tela)** — diferenciação real, reusa o motor de replay.
4. **Cofre + checkout assistido** — só com desenho de segurança dedicado.
