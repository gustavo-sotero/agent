const active = new Map<string, { controller: AbortController; startedAt: number }>();

export function startRoomRun(roomId: string): AbortController {
  const controller = new AbortController();
  active.set(roomId, { controller, startedAt: Date.now() });
  return controller;
}

export function finishRoomRun(roomId: string, controller: AbortController): void {
  const entry = active.get(roomId);
  if (entry?.controller === controller) active.delete(roomId);
}

export function abortRoomRun(roomId: string, reason = "cancelled"): boolean {
  const entry = active.get(roomId);
  if (!entry) return false;
  entry.controller.abort(new Error(reason));
  return true;
}

export function isRoomRunning(roomId: string): boolean {
  return active.has(roomId);
}

export function abortAllRoomRuns(reason = "cancelled"): number {
  let count = 0;
  for (const [, entry] of active) {
    entry.controller.abort(new Error(reason));
    count += 1;
  }
  return count;
}
