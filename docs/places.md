# Places and geofenced reminders

Places are saved positions on the phone. A trigger on a place fires when you enter or leave its
radius: a reminder, a task, or a wake for the agent.

## What it needs

- Google Play services and the `play-services-location` client. A phone without Play services
  shows "Unavailable" on the Places screen; there is no fallback (decision 15).
- Location allowed **all the time** (`ACCESS_FINE_LOCATION` and `ACCESS_BACKGROUND_LOCATION`). Without
  it Settings says so, only when a place exists, and the screen links to the app's location settings.
- No new permission is declared for the feature.

## Rules

- Radius defaults to 150 m and is clamped to 100-500 m; 50 places and 100 triggers at most.
- One fence per `(place, event)` with only that transition and `INITIAL_TRIGGER_ENTER`, so registering
  while outside never fires a false exit (B20).
- Cooldown is 30 minutes per trigger. A `task` action runs once per trigger per local day
  (`lastTaskDay`).
- A transition stamps `lastFiredAt` before acting, so a repeated broadcast cannot fire twice.
- Removing a place or a trigger deletes its rows; the next sync removes every fence this receiver
  owns and registers only the current set, so a deleted place cannot keep ringing.
- The action button on a "remind" trigger offers **Done** and **In 1 hour**; the second snoozes it
  for an hour.

## The editor

`PlaceEditor` is one sheet for adding and editing: name (80 characters), kind (home/work/custom),
radius (100-500 m, default 150), address (300) and the latitude/longitude pair. It offers three
explicit actions beside the fields: **Use my location**, **Look up the address** and **Open in a map
app**. The map is an external `geo:` `ACTION_VIEW` handoff, never an embedded SDK.

- A null fix, a denied permission, location switched off or a slow answer never closes the sheet: it
  says which of the four happened and offers Retry, Settings or typed coordinates.
- A manual address is not overwritten silently: only an explicit lookup or a located fix replaces it,
  and a failed lookup keeps the text with the reason under it.
- Cancel is always an explicit button. Save stays disabled while a field is out of range, with the
  reason on screen.

## Triggers

`TriggerSheet` lists every reminder of a place in its own keyed list, with a switch per trigger and
edit/delete per row. `TriggerEditor` covers the event (enter/exit), the action (remind/task/wake), the
text (200), the cooldown (1-1,440 minutes, default 30) and on/off. `GeofencePlan.triggerError` is the
one place those bounds live, so `geofence_add` and the sheet cannot disagree.

Deleting a place snapshots it and its triggers for ten seconds; deleting one trigger snapshots that
trigger. The undo inserts only ids that are still free and resyncs the fences. More than the cap is
refused at write time (the 50th place and the 100th trigger stay editable), and the screen explains
the limits.

## Honest fence sync

`PlaceStore` writes the row in one Room transaction and then asks `Geofences.syncNowResult`, which
awaits Play services' remove/add tasks. A saved place whose fences did not register is shown as
**saved, reminders not updated** with Retry; the row is never rolled back and a failed sync is never
reported as success. Simulation (enter or exit) always confirms the exact trigger count and actions
first, because a task or wake action is real work.

## Privacy

The list tools (`place_list`, `geofence_list`) never return a latitude, longitude or address, so no
coordinate reaches the model. The place's name is kept out of the wake reason as well: the model sees
`place`, and the notification and task use the saved name on the phone.

## Testing

`GeofencePlanTest` (pure), `GeofencesTest` and `PlacesNotifyTest` (Robolectric, with the
`handle` path called directly), `PlaceToolsTest`, `PlacesScreenTest` and the light/dark shots
`places` and `places-new`. The Places screen has a "Simulate" button that calls the same
`Geofences.handle` the receiver uses.

## Limits

- Without background location the OS will not wake the app, so fences stay registered but silent.
- Fences live in Play services; after a reboot or app update they are re-registered by `Rearm.all`.
