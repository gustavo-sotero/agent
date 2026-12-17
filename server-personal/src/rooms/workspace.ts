import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import type { Database } from "bun:sqlite";
import type { Config } from "../shared/config";
import { HttpError } from "../shared/http";
import { resolveConfined, validateSafeId, isWithinDir } from "../security/paths";
import { sha256Hex, newId } from "../shared/ids";
import { Audit } from "../observability/audit";
import type { Metrics } from "../observability/metrics";
import { getFileRow } from "../files/store";
import { sha256Bytes } from "../files/hash";

export function roomsRoot(dataDir: string): string {
  return join(dataDir, "rooms");
}

export function safeRoomId(value: string, label = "roomId"): string {
  try {
    return validateSafeId(value, label);
  } catch {
    throw new HttpError(422, "validation_error", `${label} is invalid`);
  }
}

export function roomRoot(dataDir: string, roomId: string): string {
  const id = safeRoomId(roomId);
  const path = resolveConfined(roomsRoot(dataDir), id);
  if (!isWithinDir(dataDir, path)) throw new HttpError(422, "validation_error", "room path escapes DATA_DIR");
  return path;
}

export function roomWorkspaceDir(dataDir: string, roomId: string, agentId: string): string {
  const id = safeRoomId(roomId, "roomId");
  const agent = safeRoomId(agentId, "agentId");
  const path = resolveConfined(roomRoot(dataDir, id), agent);
  if (!isWithinDir(dataDir, path)) throw new HttpError(422, "validation_error", "workspace path escapes DATA_DIR");
  return path;
}

export function roomSharedDir(dataDir: string, roomId: string): string {
  const path = resolveConfined(roomRoot(dataDir, roomId), "shared");
  if (!isWithinDir(dataDir, path)) throw new HttpError(422, "validation_error", "shared path escapes DATA_DIR");
  return path;
}

export function ensureRoomWorkspace(dataDir: string, roomId: string, agentId?: string): { roomDir: string; sharedDir: string; agentDir?: string } {
  const roomDir = roomRoot(dataDir, roomId);
  const sharedDir = roomSharedDir(dataDir, roomId);
  mkdirSync(sharedDir, { recursive: true, mode: 0o700 });
  if (agentId) {
    const agentDir = roomWorkspaceDir(dataDir, roomId, agentId);
    mkdirSync(agentDir, { recursive: true, mode: 0o700 });
    return { roomDir, sharedDir, agentDir };
  }
  return { roomDir, sharedDir };
}

export function resolveWorkspaceFile(dataDir: string, roomId: string, agentIdOrShared: string, relPath: string): string {
  const base =
    agentIdOrShared === "shared" ? roomSharedDir(dataDir, roomId) : roomWorkspaceDir(dataDir, roomId, agentIdOrShared);
  if (typeof relPath !== "string" || relPath.trim() === "" || relPath.includes("\0")) {
    throw new HttpError(422, "validation_error", "path is required");
  }
  // Reject absolute paths and any traversal segment explicitly before confinement.
  if (relPath.startsWith("/") || relPath.startsWith("\\") || /^[A-Za-z]:/.test(relPath)) {
    throw new HttpError(422, "path_escape", "absolute workspace paths are not allowed");
  }
  if (relPath.split(/[\\/]+/).some((seg) => seg === "..")) {
    throw new HttpError(422, "path_escape", "path traversal is not allowed");
  }
  try {
    const target = resolveConfined(base, relPath);
    if (!isWithinDir(base, target)) throw new Error("escape");
    return target;
  } catch {
    throw new HttpError(422, "path_escape", "workspace path escapes the room/agent directory");
  }
}

export function writeWorkspaceFile(
  dataDir: string,
  roomId: string,
  agentIdOrShared: string,
  relPath: string,
  data: Uint8Array | string,
): { path: string; bytes: number; sha256: string } {
  ensureRoomWorkspace(dataDir, roomId, agentIdOrShared === "shared" ? undefined : agentIdOrShared);
  const target = resolveWorkspaceFile(dataDir, roomId, agentIdOrShared, relPath);
  mkdirSync(dirname(target), { recursive: true, mode: 0o700 });
  const buf = typeof data === "string" ? Buffer.from(data, "utf8") : Buffer.from(data);
  writeFileSync(target, buf, { mode: 0o600 });
  return { path: relPath, bytes: buf.byteLength, sha256: sha256Bytes(buf) };
}

export function readWorkspaceFile(dataDir: string, roomId: string, agentIdOrShared: string, relPath: string): Buffer | null {
  const target = resolveWorkspaceFile(dataDir, roomId, agentIdOrShared, relPath);
  if (!existsSync(target)) return null;
  return readFileSync(target);
}

export interface RoomSharedFileView {
  id: string;
  roomId: string;
  path: string;
  name: string;
  agentId: string | null;
  fileId: string | null;
  libraryItemId: string | null;
  sha256: string;
  sizeBytes: number;
  createdAt: string;
}

function sharedFileView(row: any): RoomSharedFileView {
  return {
    id: row.id,
    roomId: row.room_id,
    path: row.path,
    name: row.name,
    agentId: row.agent_id ?? null,
    fileId: row.file_id ?? null,
    libraryItemId: row.library_item_id ?? null,
    sha256: row.sha256,
    sizeBytes: Number(row.size_bytes ?? 0),
    createdAt: row.created_at,
  };
}

export async function registerSharedFile(
  db: Database,
  config: Config,
  userId: string,
  roomId: string,
  input: { name?: unknown; data?: Uint8Array | string; fileId?: unknown; libraryItemId?: unknown; agentId?: unknown; path?: unknown; title?: unknown },
  opts: { now?: Date; metrics?: Metrics; processLibrary?: boolean } = {},
): Promise<RoomSharedFileView> {
  const now = opts.now ?? new Date();
  const room = db.query("SELECT * FROM rooms WHERE id = ? AND user_id = ?").get(roomId, userId) as any;
  if (!room) throw new HttpError(404, "room_not_found", "Room not found");
  const safeNameRaw = typeof input.name === "string" ? input.name.trim() : typeof input.title === "string" ? input.title.trim() : "shared-file.bin";
  const name = (safeNameRaw.replace(/^[._]+/, "").replace(/[\\/]+/g, "_").slice(0, 128) || "shared-file.bin");
  const relPath = typeof input.path === "string" && input.path.trim() ? input.path.trim() : name;
  const target = resolveWorkspaceFile(config.dataDir, roomId, "shared", relPath);
  let data: Uint8Array | null = null;
  let sha256: string;
  let sizeBytes = 0;
  let preExistingLibraryItemId: string | null = null;
  let preExistingFileId: string | null = null;
  if (input.data !== undefined) {
    data = typeof input.data === "string" ? Buffer.from(input.data, "utf8") : Buffer.from(input.data);
    sha256 = sha256Bytes(data);
    sizeBytes = data.byteLength;
  } else if (typeof input.fileId === "string" && input.fileId.trim()) {
    const row = getFileRow(db, userId, input.fileId.trim());
    if (!row) throw new HttpError(404, "file_not_found", "File not found");
    preExistingFileId = row.id;
    sha256 = row.sha256 ?? "";
    sizeBytes = Number(row.size_bytes ?? 0);
  } else if (typeof input.libraryItemId === "string" && input.libraryItemId.trim()) {
    const item = db.query("SELECT * FROM library_items WHERE id = ? AND user_id = ? AND deleted_at IS NULL").get(input.libraryItemId.trim(), userId) as any;
    if (!item) throw new HttpError(404, "library_item_not_found", "Library item not found");
    preExistingLibraryItemId = item.id;
    preExistingFileId = item.file_id ?? null;
    sha256 = item.sha256;
    sizeBytes = Number(item.size_bytes ?? 0);
  } else {
    throw new HttpError(422, "validation_error", "Provide file data, fileId or libraryItemId");
  }

  let libraryItemId = preExistingLibraryItemId;
  let fileId = preExistingFileId;
  if (!libraryItemId) {
    const { createLibraryItem } = await import("../library/items");
    let libraryInput: any;
    if (data) {
      libraryInput = { title: typeof input.title === "string" ? input.title : name, origin: "upload", mime: "application/octet-stream", data };
    } else if (fileId) {
      const row = getFileRow(db, userId, fileId);
      libraryInput = { title: name, origin: "upload", mime: row?.mime ?? "application/octet-stream", fileId };
    }
    const created = await createLibraryItem(db, config, userId, libraryInput, {
      now,
      metrics: opts.metrics,
      process: opts.processLibrary !== false,
    });
    libraryItemId = created.item.id;
    fileId = created.item.fileId ?? fileId;
    sha256 = created.item.sha256 || sha256;
    sizeBytes = created.item.sizeBytes || sizeBytes;
  }
  if (data) {
    writeWorkspaceFile(config.dataDir, roomId, "shared", relPath, data);
  } else if (fileId) {
    const row = getFileRow(db, userId, fileId);
    if (row) {
      try {
        const { readFileContent } = await import("../files/store");
        const content = readFileContent(db, userId, fileId, config.dataDir);
        if (content) mkdirSync(dirname(target), { recursive: true, mode: 0o700 }), writeFileSync(target, content.data, { mode: 0o600 });
      } catch {
        // content copy optional if blob missing
      }
    }
  }
  const existing = db.query("SELECT * FROM room_shared_files WHERE room_id = ? AND path = ?").get(roomId, relPath) as any;
  if (existing) {
    db.query("UPDATE room_shared_files SET name = ?, file_id = ?, library_item_id = ?, sha256 = ?, size_bytes = ?, agent_id = ? WHERE id = ?").run(
      name,
      fileId,
      libraryItemId,
      sha256,
      sizeBytes,
      typeof input.agentId === "string" ? input.agentId : null,
      existing.id,
    );
    return sharedFileView(db.query("SELECT * FROM room_shared_files WHERE id = ?").get(existing.id));
  }
  const id = newId("rsf");
  const ts = now.toISOString();
  db.query(
    `INSERT INTO room_shared_files (id, room_id, user_id, agent_id, path, name, file_id, library_item_id, sha256, size_bytes, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  ).run(id, roomId, userId, typeof input.agentId === "string" ? input.agentId : null, relPath, name, fileId, libraryItemId, sha256, sizeBytes, ts);
  Audit.record(
    db,
    { userId, event: "room.shared_file_registered", target: id, meta: { roomId, sha256Prefix: sha256.slice(0, 12), sizeBytes } },
    now,
  );
  opts.metrics?.inc("room_shared_files_total");
  return sharedFileView(db.query("SELECT * FROM room_shared_files WHERE id = ?").get(id));
}

export function listSharedFiles(db: Database, userId: string, roomId: string): RoomSharedFileView[] {
  const room = db.query("SELECT id FROM rooms WHERE id = ? AND user_id = ?").get(roomId, userId);
  if (!room) throw new HttpError(404, "room_not_found", "Room not found");
  return (db.query("SELECT * FROM room_shared_files WHERE room_id = ? AND user_id = ? ORDER BY created_at ASC").all(roomId, userId) as any[]).map(sharedFileView);
}
