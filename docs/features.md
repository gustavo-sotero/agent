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

The proposal is only a card. **Aplicar** writes the times in one transaction and is idempotent for the date; the agent's `plan_apply` writes only the blocks it was given. A 30 minute worker, and opening the app, compare today's stored plan with a fresh proposal anchored at the plan's own first block. If the day moved, they post **O plano mudou** with an Apply action and never write by themselves. The morning summary is off by default; when switched on it posts the stored plan with no model call.

## The inbox

The notification inbox reads only the apps you allow, one at a time. It keeps 30 days, deduplicates by the notification's own reference, and does not copy a package name into the title. A batch of at most twenty new items is triaged every 30 minutes; items with no usable verdict stay new, and nothing becomes a task unless **Create tasks automatically** is on.

From an item you can create a task, snooze for 30 minutes (or an hour in the notification), archive, or mute the app. Muting stores the package, not the label, so later notifications from that app stop arriving. Changing an app's allowlist also stops its existing unread items from being sent to the model. The inbox is local to the phone even when the chat is paired.

## Habits

A habit has a frequency (daily, chosen weekdays, or a weekly rate), a preferred time, and an intensity. The today list shows a seven-dot week and the current streak; a **partial** day is skipped rather than breaking the streak, and paused or not-applicable days are neutral. The notification offers **Feito**, **Pausar hoje**, **Não se aplica** and **Adiar 30 min**; a snooze keeps the reminder's own day, so a tap after midnight answers yesterday.

An off habit never reaches the alarm rule. A time that already passed arms the next applicable day instead of ringing at once. The insistent channel has its own sound and vibration; the copy never blames you for a missed day.

An insistent habit can be marked **urgent**: its reminder then breaks through Do Not Disturb and quiet hours, and it is the only habit allowed a slot inside them. The switch is offered only for the insistent profile, and turning it on without the system grant opens the Do Not Disturb access screen once; without that grant the reminder keeps the plain channel rather than pretending to pierce it.

## Places

Places and geofenced reminders are documented in [`places.md`](places.md). The tools enforce the 50 place and 100 trigger caps; removing a place or a trigger removes its Play services fence on the next sync, and the app removes every fence it owns before adding the current set so a deleted place cannot keep ringing. The place's name is not put into the model prompt.
