# TODO — Backlog do Agent

> Atualizado em 2026-12-15. Aqui está **só o que falta**. O que foi entregue e o desenho final vivem em `docs/`, `docs/plans/history/` e no arquivo de entregas `docs/todo-archive.md`.
> P0 = máximo · P1 = alto · P2 = normal · esforço S/M/L (dias de trabalho).

## Pendente do lote 3 (verificação e entrega)

- [ ] Checagens manuais de §16 do plano, em aparelho: primeira entrada vs resync de geofence; reboot com snooze futuro; hábito de um slot na virada do dia; foco obsoleto após force-stop; "show older" em 400 linhas; SSH a host lento; duas buscas de mídia em paralelo mais um cliente acima do teto.
- [ ] Commitar o lote por workstream e abrir o PR com a nota de risco do D5 (hoje tudo está na árvore de trabalho, sem commit).
- [ ] Marcar os itens em `docs/plans/reliability-batch3-2026-12-05.md` e movê-lo para `docs/plans/history/` quando o PR fechar.

## Resíduos da auditoria de UI/UX 2026-12-07 (plano encerrado em 2026-12-14)

> Plano e laudo em `docs/plans/history/`; os itens concluídos estão em `docs/todo-archive.md`. Resíduos de prova/decisão registrada, não requisitos pendentes do plano.

- [x] **Cinco telas sem ramo de falha** (Focus, Lugares, Inbox, Hábitos, Rotinas): `rememberLoaded`/`flowArrived` não capturam exceção; um `Flow` do Room emite ou não emite, e um `Failed` real pediria um envelope de coleta novo nas cinco telas. O plano nomeou erro para calendário (divergência aceita) e Home (feito).
- [x] **`planState` não é salvável**: a folha do plano fecha na rotação (o dia sobrevive em `planEpochDay`); uma proposta não é `Saveable` sem um `Saver` próprio.
- [x] **Linha de hábito na agenda abre a lista de Hábitos**, não o hábito — limite declarado pelo próprio plano.
- [x] **`RemoteAnswerTest`**: além de `claimAnswer`, a verificação final acrescentou o caminho real de `RemoteSession.answer` com RpcClient/MockWebServer; fica como resíduo só o caso de transporte falso para cada variante de conflito.
- [x] **Allowlist `pt`**: 33 linhas por chave relaxam pt-BR e pt-PT ao mesmo tempo; são valores genuinamente idênticos ao inglês (unidades, plurais, nomes de marca). A checagem estrita de inglês vale só para as duas pastas portuguesas (divergência registrada na passada 8); R7 significa "sem isenção em bloco para pt", não "nenhuma chave pt".
- [x] **~11 `FilterChip` crus** não declaram o piso de 48 dp explicitamente (o Material 3 aplica o mínimo interativo; o `ChoiceChips` do app declara).
- [x] **Capturas são artefato de imagem**: `ScreensTest`/`Screens360Test` não têm asserção semântica de layout; a revisão das capturas é humana (feita em 2026-12-14, sem pendência aberta).
- [x] **Provas de fiação que o Robolectric não sustenta**: `LoadingFirstFrameTest` liga as flags à mão, `HomeDestinationsTest` fornece as lambdas, `ShellTest` navega por conta própria, e `PlanWiringGuardTest`/`DestructiveUndoWiringTest` são guardas de fonte (grep); a fiação de ponta a ponta só um aparelho exercita.
- [x] **`ChatSearchTest` injeta `olderHidden`** em vez de exercitar a contagem que vem do store (a contagem tem teste em `ChatSearchEscapeTest`, contra Room).

## Resíduos da auditoria de autoconhecimento 2026-12-15

> Laudo somente leitura sobre `AppKnowledge.kt`, `SettingsGuide.kt` e os prompts de chat/voz/chamada. Arquitetura e cobertura de nomes estão de pé; os itens abaixo são divergências entre o que o app afirma sobre si e o que o código faz.

**P0 — resposta errada ou enganosa hoje:**

- [x] **`inbox_mute` contradiz a regra de Settings:** `AgentRuntime.kt:609` diz que só `work_hours`, `commitment_defaults` e `quiet_hours` mudam configuração, mas `InboxMuteTool` grava `setInboxMuted` (`InboxTools.kt`); `SettingsGuide.kt:96` e `docs/features.md:109` tratam Inbox como UI-only. Alinhar prompt, guia, docs e capacidade.
- [x] **`settings_status` incompleto e errado em assinatura:** o spec promete "live configuration" (`SettingsStatusTool.kt:22-24`), mas faltam spoken alerts, morning summary/horário, week start, next-only, voz/TTS, assistente padrão, watch, runtime, auto-task/muted/allowed, automation running/webhook, media apps e estado "stopped" da tela (`Settings.kt:317-441`); em `SUBSCRIPTION` reporta `s.model`/`s.helperModel` em vez de `s.subModel`/`s.subHelperModel` (`SettingsStatusTool.kt:35-36` vs `Settings.kt:319-322`); devolve rotas mesmo sem API key. Completar ou reduzir a promessa.
- [x] **`quiet_hours` fora da lista de tools da capacidade `settings`:** `AppKnowledge.kt:50` lista só open_settings/settings_status/work_hours/commitment_defaults, embora o texto (`:51`) e o prompt a incluam; passa pela allowlist (`:99`), não pela capacidade.
- [x] **Rótulos do guia em inglês vs UI localizada:** `SettingsGuide.kt:3-7` é canônico em inglês e `open_settings` devolve título localizado + detalhes em inglês (`OpenSettingsTool.kt:35-37`); nomes como "API key" não batem com a UI pt-BR. Também não cita a busca de Settings (`Settings.kt:512-520`).

**P1 — cobertura e instrução:**

- [x] **Justificativas da allowlist divergem do prompt real:** `notification_act` (`AppKnowledge.kt:87`) e `receive_file` (`:100`) afirmam que os bullets os nomeiam, mas `AgentRuntime.kt:613/627` não nomeiam; `screen_` (`:105`) diz que o bullet de telas nomeia a feature, mas `AppKnowledge.kt:48` não; `webapp_` (`:117`) só aparece no ramo helper/routine (`AgentRuntime.kt:601`); `play_media`/`media_control` (`:97`) só em voz, apesar de o principal receber mídia (`AgentRuntime.kt:508`); `android_`, `macrodroid_run`, `selfcheck_ping`, `phone_logs`, `app_share` e `app_` não entram no bloco de capacidades. Sincronizar justificativa ou promover a capacidade/bullet.
- [x] **`open_settings` diz "Opened" para seção condicional ausente:** Routing só existe com API key e Runtime só com assinatura/instalado (`Settings.kt:304-328`); `settingsSectionIndex` devolve `null` (`Settings.kt:895-899`), mas o tool responde sucesso sempre (`OpenSettingsTool.kt:36-37`). Verificar visibilidade antes de responder; ajustar o comentário "takes them to the row" (`OpenSettingsTool.kt:18-20`), que só rola até o cabeçalho.
- [x] **Lista de telas parcial:** `AppKnowledge.kt:48` omite Chat (`AppUi.kt:128, 282`) e superfícies como Report, Recordings, Mini-apps/project chats e chamada (`AppUi.kt:137-147, 175`). Completar ou declarar a parcialidade.
- [x] **VOICE/CALL são prosa fixa:** `AppKnowledge.kt:132-139` não deriva das capacidades, apesar do comentário em `:4-5`; `VoiceKnowledgeTest` só confere frases-chave. Gerar a partir das capacidades ou amarrar o teste ao texto delas.

**P2 — guia e testes:**

- [x] **`power-subscription` no guia só cita ChatGPT/Claude** (`SettingsGuide.kt:51`), omitindo OpenCode e Antigravity (`data/Settings.kt`, enum `SubKind`).
- [x] **Testes garantem cadastro, não verdade:** `PromptCoverageTest`/`SettingsGuideTest`/`AppKnowledgeTest`/`VoiceKnowledgeTest` não confrontam descrições com o código; prefixos `_` da allowlist pulam staleness. Adicionar testes de verdade (settings_status ↔ linhas de Settings, mutadores ↔ regra das três tools, SubKind do guia).
- [x] **Helpers e rotinas sem mapa:** só `main` recebe `AppKnowledge.block` e `SettingsGuide.block` (`AgentRuntime.kt:604-611`); avaliar um resumo ou garantir que o handoff ao principal cubra dúvidas de Settings/telas.

## Botões de resposta do `ask_user` (relatório 2026-12-15)

> Levantamento somente leitura; nada implementado. Hoje `AskCard` (`ui/openui/AskCard.kt`) só desenha botões sem estado; o runtime ignora o segundo toque via `pending.remove` e mostra `question_no_longer_waiting` (`AgentRuntime.kt:1275-1295`), e o card respondido colapsa num `StatusChip` (`Chat.kt:1711-1727`). Superfícies fora do app (notificação, relógio, computador pareado) só carregam uma opção string.

- [x] **Escolha única com estado de UI**: toque marca a opção (destaque + check) e desabilita as outras na hora; estado de envio durante a gravação; falha reverte e permite tentar de novo; depois de respondida, manter as opções visíveis com a escolhida marcada e as demais desabilitadas (sem colapsar em chip); semântica `selected`/`disabled` para acessibilidade. Atualizar `AskNoTest.aTappedButtonStaysTappable` e os testes de UI.
- [x] **Múltipla escolha com opção customizada e Enviar**: estender `ask_user`/`meta` com modo single/multiple (padrão single) e flag de custom; card com caixas de seleção, campo "Outra…" e botão Enviar habilitado só com seleção válida (custom vazio não conta); estado enviando/travado e resultado legível para o modelo (`A, B e Outra: …`); representação retrocompatível com `meta.answer` string antigo. Decidir se o `No` injetado por `AskOptions.withNo` continua em múltipla escolha.
- [x] **Card nativo em vez de OpenUI**: o OpenUI não tem `disabled`, `selected`, checkbox/radio, input nem submit (`OpenUiView.kt:432-485`, `OpenUiLang.kt`); transformar o card de pergunta em composable nativo com estado, mantendo OpenUI para cards genéricos, e fiar todos os call sites (`QuestionCard` em Chat/Home/AssistSheet/LiveSheet/ProjectChat/Voice).
- [x] **Fallback nas outras superfícies**: notificação hoje tem até 3 ações de toque único (`system/Phone.kt:54-59`), relógio e computador pareado esperam uma string (`wear/WatchRelay.kt:130-135`, `remote/CommandQuestions.kt:19-43`, `RemoteSession.kt:1271-1278`). Para múltipla escolha, abrir o card no celular (ou evoluir protocolo/compatibilidade) e cobrir com testes.
- [x] **Decisões de produto**: escolha única responde no primeiro toque (recomendado) ou exige Enviar? `No` automático em múltipla escolha? Card respondido fica expandido inclusive no histórico? Múltipla+custom só no celular no início? Limite de opções sobe de 4?

## Ideias adiadas (sem compromisso)


## Follow-ups do upstream (2026-11-29)

- [x] `.gitattributes` com `* text=auto eol=lf` + `git add --renormalize .` único.
- [x] Workflow semanal `upstream-drift` rodando `tools/upstream-sync.sh status` e abrindo issue quando `behind > 0`.
- [x] Decidir sobre `tools/hooks/pre-commit` e `.gitleaks.toml` (hoje são só arquivos, sem `core.hooksPath`).
