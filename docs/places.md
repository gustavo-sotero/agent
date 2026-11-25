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
  (`lastTaskDay`); its switch is off until you turn it on.
- A transition stamps `lastFiredAt` before acting, so a repeated broadcast cannot fire twice.
- Removing a place removes its triggers and its fences.

## Privacy

The list tools (`place_list`, `geofence_list`) never return a latitude, longitude or address, so no
coordinate reaches the model. Addresses are only shown on the phone screen.

## Testing

`GeofencePlanTest` (pure), `GeofencesTest` and `PlacesNotifyTest` (Robolectric, with the
`handle` path called directly), `PlaceToolsTest`, `PlacesScreenTest` and the light/dark shots
`places` and `places-new`. The Places screen has a "Simulate" button that calls the same
`Geofences.handle` the receiver uses.

## Limits

- Without background location the OS will not wake the app, so fences stay registered but silent.
- Fences live in Play services; after a reboot or app update they are re-registered by `Rearm.all`.
