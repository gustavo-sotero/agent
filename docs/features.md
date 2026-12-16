# The day on your phone: chat, Hoje, focus, inbox and habits

This page covers the features added in 0.15.77: starting over without losing what was said, the four blocks on **Hoje**, the marks around a commitment, step breakdowns, focus sessions, the day plan, the notification inbox, habits, and geofenced reminders. Each one is local to the phone unless it is paired with a computer, which keeps its own chat.

## A new conversation, with ten seconds to undo

The chat's overflow has **Nova conversa**. It clears the messages on this phone and writes nothing to memory; the answer it would have filed is not sent. A notice stays for ten seconds with **Desfazer**, which puts the same rows back, ids included, so quotes and branch links still point at the right message.

On a paired phone the chat on screen belongs to the computer, so the app asks first and sends the request to the computer. The undo is offered only when the phone did the clear itself: the computer cannot put back what it already filed away.

## Hoje, in four blocks

**Hoje** is deliberately short, in this order:

1. **Precisa de você**: questions waiting for an answer, steps blocked on something, and unread inbox items. At most five; swiping clears one, and amber is used only here.
2. **Next commitment**: the next calendar event, with the countdown when the phone knows it.
3. **To-dos**: the next three, or the timeline of today's plan when one was applied.
4. **Latest**: the last thing the agent told you.

People, goals, mini-apps and the old notifications list are not separate blocks; they live on their own screens. When there is nothing to show, the block says **Planejar meu dia** and offers the planner.

## Commitment marks: get ready, leave, start

For a meeting, the phone can ring three times: **prepare** (20 minutes before), **leave** (25 minutes before), and **start** (at the beginning). Both minutes can be changed per event where the event is edited; a value of 0 turns that mark off. The leave mark is urgent. Once it has rung and been dismissed, one **late** notice follows ten minutes later, and it is marked done when it fires so it never repeats.

The old single **prep:** wake is retired when the marks are configured: it is cancelled or deleted rather than ringing beside them. A mark whose moment already passed is not rung immediately; the next applicable one is armed instead. Countdown speech is opt-in and stays silent in quiet hours.

## A vague task becomes 3 to 7 steps

When a task is vague or looks longer than about 45 minutes, the agent calls `task_breakdown` before writing anything. It checks that there are 3 to 7 steps, that every step has a title, and that the first takes 15 minutes or less. The proposal arrives as a card with:

- **Add all**, which sends one instruction through `task_add`, in order, keeping each estimate, difficulty and prerequisite;
- **Edit**, which asks what to change before adding the final list;
- **First step only**, for starting without committing to the rest.

The breakdown itself writes nothing. The status **Próximo passo** on Tasks, and the same switch on Hoje, show only the first eligible step; a step whose prerequisite is not done reads as blocked, with the blocker named. The next step is chosen by priority, then due date (undated last), then the manual order, then id.

## Focus sessions

A session is 5 to 120 minutes, started from a task or from **Foco**. Starting a session on a task moves the task to **doing**. Pausing excludes the paused time from the elapsed minutes; the ongoing notification offers **Pausar**, **Encerrar** and **+5 min**. When the timer ends, the phone posts the three-way check-in: advanced, stuck, or partial. The answer is stored on the session; **stuck** asks the agent for one concrete next step in your language. Stopping without an outcome marks the session abandoned, and a reboot mid-session does the same with the reason recorded. No microphone is opened, and no break alarm is created.

## The day plan

`plan_day` proposes blocks between your work hours (09:00-18:00 by default), around meetings, with a 10 minute buffer and a 25 minute default estimate. Order is high, normal, low priority; then due date (undated last), manual order, and id. Blocks never overlap a meeting or leave the work window. What does not fit comes back as a structured "needs X minutes, the widest free gap is Y" line, never as a silent omission.

The proposal is only a card. **Aplicar** writes the times in one transaction and is idempotent for the date; the agent's `plan_apply` writes only the blocks it was given. A 30 minute worker, and opening the app, compare today's stored plan with a fresh proposal anchored at the plan's own first block. If the day moved, they post **O plano mudou** with an Apply action and never write by themselves. The morning summary is off by default; when switched on it posts the stored plan at the configured time (default 07:30, changeable in Settings) with no model call.

## The inbox

The notification inbox reads only the apps you allow, one at a time. It keeps 30 days, deduplicates by the notification's own reference, and does not copy a package name into the title. A batch of at most twenty new items is triaged every 30 minutes; items with no usable verdict stay new, and nothing becomes a task unless **Create tasks automatically** is on.

From an item you can create a task, snooze for 30 minutes (or an hour in the notification), archive, or mute the app. Muting stores the package, not the label, so later notifications from that app stop arriving. Changing an app's allowlist also stops its existing unread items from being sent to the model. The inbox is local to the phone even when the chat is paired.

## Habits

A habit has a frequency (daily, chosen weekdays, or a weekly rate), a preferred time, and an intensity. A chosen-weekday habit saved without a day is refused by both the screen and the agent's add/update tools: with no day it would never ring. The today list shows a seven-dot week and the current streak; a **partial** day is skipped rather than breaking the streak, and paused or not-applicable days are neutral. The notification offers **Feito**, **Pausar hoje**, **Não se aplica** and **Adiar 30 min**; a snooze keeps the reminder's own day, so a tap after midnight answers yesterday. The week tab draws the same seven days; each habit card there answers like the today card, with one tap (a counted habit counts up) and a long press that opens the habit. A habit that is not due today stays on the **Hoje** tab, dimmed, under **Not today**, and can still be marked, so a habit done early is never invisible.

An off habit never reaches the alarm rule. A time that already passed arms the next applicable day instead of ringing at once. The insistent channel has its own sound and vibration; the copy never blames you for a missed day.

An insistent habit can be marked **urgent**: in Let urgent through mode its reminder passes the app's quiet hours, and it is the only habit allowed a slot inside them; in Silence everything mode even that habit waits for the window to end. It can break through Do Not Disturb only with the system grant and the Total silence answer on; without that grant the reminder keeps the plain channel rather than pretending to pierce it. The switch is offered only for the insistent profile, and turning it on without the grant opens the Do Not Disturb access screen once.

## Quiet hours

Quiet hours are the app's own window, separate from Android Do Not Disturb and Total silence. Settings > Background > Reminders on time offers two modes: **Let urgent through** (the default) lets urgent reminders, wakes and insistent urgent habits pass; **Silence everything, including urgent** defers even those to the end of the window. A deferral never spends a reminder try or a habit slot. In both modes, inbox triage, routine results without a reminder and watcher notices (including broken-watcher repairs) are not posted during the window; their data stays in the inbox, chat, Activity log and watcher state, and routine or watcher reminders follow the reminder rules. A message reply while the user is in the chat is unaffected. The DND answer only matters for an insistent, urgent reminder with access, lift enabled and the filter in Total silence; the ring service restores the normal filter afterwards, and quiet mode never changes that predicate. Speech countdowns and focus speech stay silent in quiet hours. `quiet_hours` reads or sets the window and mode, and `settings_status` reports both.

## Places

Places and geofenced reminders are documented in [`places.md`](places.md). The tools enforce the 50 place and 100 trigger caps; removing a place or a trigger removes its Play services fence on the next sync, and the app removes every fence it owns before adding the current set so a deleted place cannot keep ringing. The place's name is not put into the model prompt.

## Tasks that repeat

A task can repeat on its own: **none**, **daily**, **every N days** (1 to 365), **monthly on day D** (1 to 31) and **weekdays**. A repeat needs a due date; without one the sheet keeps Save off. The next occurrence keeps the local time of day (a daily task at 09:00 stays at 09:00 across a daylight-saving change), `monthly:31` fires on 28 or 29 February and returns to 31 March, and completing early keeps the schedule while completing late skips the occurrences already missed instead of creating past dates.

Completing an occurrence marks that row `done` and inserts the next one as a new task, so the history stays whole; the undo notice deletes that insert and reopens the original row in one transaction. Occurrences share a `seriesId`. Recurrence never touches a routine: a routine still owns its own schedule. While a computer is linked the repeat controls are hidden and the tools reject them, because the desktop protocol cannot carry the field yet; the phone still serializes it, so the round-trip is ready when the desktop is.

## Lists

**Listas** keeps simple checklists apart from tasks: no due date, no reminder, no owner. Create a list, add items, tick them (the row strikes through in place and keeps its position), reorder with move up/down, delete an item or the list. Positions stay sparse, so deleting never renumbers the rest. The agent reaches the same rows with `list_add`, `list_check` and `list_items`; those three tools are phone-only, and lists live on the phone even when a computer is linked.

## Capture

One capture destination, reachable three ways: a **home-screen widget** (one button), the launcher's static **Capture** shortcut, and the capture button on Hoje, which can dictate its title on the device with no model. All three open the same add-task sheet with what they carried, and saving creates a task with `owner=user`, `reminder=none` and `source=capture`. The intent carries its text and an optional due time, is consumed once, and is stripped and reset to `MAIN` before it is stored, so a rotation or a task recreation cannot reopen the sheet or duplicate the task. A capture whose title and due date already match an open task of yours is refused with **Already captured**.

A picture on the clipboard can be attached from the composer's paperclip: the **Paste image** row appears only when the clipboard actually holds an image, and the file is copied into the app's uploads folder at once, because the clipboard's read grant ends with the clipboard itself. The paperclip takes a tap (the menu, photo first) and a long press (the camera). The system's own paste-the-image gesture in the text field is **not** wired: the field is Compose's, which advertises no `image/*` to the keyboard, so pasting from the keyboard's clipboard strip answers "not supported" while the paperclip works. That is accepted friction, recorded with its cause, not a defect waiting for a report.

## Calendar

**Calendário** draws a compact month (starting on the week start chosen for habits) or a week, from the data that already exists: a task appears on its due date, and a habit on each day it expects a check-in. Each day of the grid carries a count, so a day with five things says five without a tap; below it, a continuous agenda groups the days that have content (the selected day first, then the next ones, capped at 30 entries over 14 days) under a date header. Tapping a day moves the agenda to it; the month can be swiped, and **Jump to a date** reaches a month that the arrows would take a year of taps to find. Rou­tines are not on the calendar: a routine is a job the agent runs, not a commitment you plan around. It is a view, not a store: nothing is materialised, and no event can be edited there. A habit row opens the Habits screen (the calendar has no editor of its own for it); a task row opens its task, and an empty day offers a new task or a plan for that day.

## Buttons on a card

A button the agent draws is tapped **once**. The tap is written into the message before the turn is queued, so scrolling away, rotating, or killing the app does not make it tappable again; the button keeps the label the user read, adds a short sent note with the time, and the conversation gains one dim **You chose: …** line where the tap happened. A failed turn puts the button back with "tap to retry" and leaves no line claiming it worked, and a tap left `sending` past fifty minutes reads as failed, so a crash mid-turn cannot park a dead button. A link button (`@OpenUrl`) never latches: opening a link is navigation the user may repeat. A button on a question card is never latched either, and an answer that arrives after its question stopped waiting writes nothing, says so once, and leaves the card unanswered. A card opened on its own (not in a chat) keeps its tap state for the life of the sheet only: it has no message to record against.

## Approvals

**Aprovações** collects every approval and question that is still waiting, with a count in the drawer. A decision made while the turn is still alive goes through the same answer path the chat uses, and the notification for that question disappears with it. A row whose turn died with the process is shown as **Expired** and can only be cleared; approving it would execute nothing. A row that came from a linked computer stays decidable. The risk badge (**Likely runs a command**, **spends money**, **sends something**, **deletes something**) is derived from the details or an explicit `risk` key and is a label, not a permission check.

## Copy, share and notifications

Text leaving the app — the copy button, the share sheet and the reply notification — goes through one Markdown-to-plain function: bold/italic/code markers, heading hashes, link targets and table pipes are removed, list markers and code content are kept, and only the app's own synthetic blocks (attached document, shared-with-you, assistant sheet, image markers) are trimmed. The machine terminal's own copy stays raw on purpose. A failed turn's error card can be dismissed for good: the row keeps its meta and stays in history, and a cold open no longer redraws it.


## Knowing the app and its settings

What the app can do lives in one catalogue, `agent/AppKnowledge.kt`, rather than a prompt copied by hand: each capability names its tools, and the main agent, live voice and phone calls append the block for their surface. `agent/SettingsGuide.kt` owns the Settings map, its 13 sections and one note per row. Adding, renaming or removing a tool, capability, drawer screen, Settings section or row updates those sources and the prompts in the same change; `PromptCoverageTest` and `SettingsGuideTest` fail otherwise. Screens that have no tool — the day surface, capture, approvals, explain, the app's calendar — are named there too, so the agent can send the user to them without pretending to operate them. The app's **Calendário** is a view of tasks by due date and habits by chosen day, with no routines; the phone's calendar is the other one, and it holds meetings and arms the get-ready, leave and start marks.

The Settings map is in the prompt as generated text: for each section, its title, what it changes and its row labels. Labels may be localized in the app; `open_settings(section)` checks whether the section is visible in the current mode (Routing needs an API key; Runtime needs a subscription or an installed runtime), opens Settings at that section's header when visible, and returns the localized title and row labels plus the stable key and effect; a hidden section is reported as not opened. `settings_status` returns the live non-secret configuration: power mode, provider, active model and helper model (subscription models in subscription mode), subscription kind, routes only in API-key mode, identity, work hours, prep/travel minutes, spoken alerts, morning summary and time, next-only mode, habit week start, wake word, background screen and its state, quiet hours and mode, after-meeting transcript setting, voice/TTS and live settings, default assistant, watch pairing, runtime installation, inbox retention/auto-task/muted/allowed apps, chat retention, automation state (never tokens, webhook ids or tokenised URLs), media apps, browser profiles, isolated origins and screen state - so a diagnosis is never a guess.

Only four settings change from a tool: `work_hours` sets the day planner's window, `commitment_defaults` sets the default get-ready and travel minutes (per-event overrides stay), `quiet_hours` sets the app's quiet window and urgent mode, and `inbox_mute` stops an app's notifications from reaching the inbox. Inbox auto-task, retention and allowed apps remain UI-only. Everything else is UI-only: key, provider, model, helpers, subscription, routing, runtime install or delete, voice, default assistant, watch, wake word, week start, spoken alerts, morning summary, battery, inbox's other rows, places, automation listeners, macro allowlist, media apps, background screen, browser origins, pairing, recordings, clear chat and reset. The agent says where each one lives, opens the section when that helps (never claiming a hidden section was opened), uses the app's localized row labels, and never claims to have changed one it has no tool for.

## Editar, responder e ver o que ele fez sozinho

Tocar em **...** numa mensagem sua agora oferece **Editar**: o texto volta no campo, a mensagem mantém o mesmo lugar e a mesma hora, as respostas antigas saem e uma nova é escrita no mesmo espaço. Anexos e imagens ficam como estavam; texto vazio ou sem mudança não dispara nada.

Um **toque longo** em qualquer mensagem abre o que se pode fazer com ela (copiar primeiro), e **Selecionar texto** passou a ser um item dessa folha: a seleção de texto deixou de ser o gesto do toque longo e virou um modo de uma mensagem só, do qual o botão voltar sai. **Nova conversa**, no menu do topo, começa a conversa principal direto; **Conversa de projeto…** é o segundo item, e a folha de projeto não fica mais na frente de toda conversa nova. Regenerar, quando não pode, diz por quê em vez de sumir.

A busca do histórico diz o que cobriu: a primeira passada lê só as mensagens já carregadas, e **Pesquisar na conversa inteira** consulta o banco, pega as correspondências **mais novas** e avisa quando o banco tem mais do que mostrou; a lista aparece com a origem dita. **Mais antigas** e **Anteriores** crescem a fatia desenhada em vez de só mexer num contador, e a mensagem que estava no topo continua na tela.

Quando o agente termina uma resposta com o app fechado, a notificação ganha **Responder**. O texto digitado ali vira uma mensagem sua e o turno roda sem abrir o app; perguntas com opções continuam respondidas pelos botões, sem campo de texto.

**Atividade**, no menu, reúne uma linha por execução de rotina, watcher, triagem da caixa e resumo da noite, agrupada por dia e filtrável. Ela sobrevive à limpeza do chat. Em **Ajustes → Segundo plano**, **Trabalho preso** mostra foco esquecido, snooze vencido, rotina parada e helper órfão, cada um com **Consertar**.
