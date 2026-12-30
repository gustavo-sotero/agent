import { expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, statSync, writeFileSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb } from "../src/db/Db";
import { migrationsDir, runMigrations } from "../src/db/migrate";
import {
  BACKUP_MAGIC,
  createBackup,
  decryptBackup,
  decryptBackupFileToFile,
  encryptBackupFileFromPath,
  parseArchive,
} from "../src/observability/backup";
import { restoreBackup } from "../src/observability/restore";

const KEY = "streaming-backup-key-0123456789";

function listNested(dir: string, prefix = ""): string[] {
  if (!existsSync(dir)) return [];
  const out: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const rel = prefix ? `${prefix}/${entry.name}` : entry.name;
    if (entry.isDirectory()) out.push(...listNested(join(dir, entry.name), rel));
    else out.push(rel);
  }
  return out;
}

test("streaming backup/restore round-trips multi-MB files with tiny forced buffers in the compatible format", () => {
  const dir = mkdtempSync(join(tmpdir(), "backup-stream-"));
  const dbPath = join(dir, "data.db");
  const db = openDb(dbPath);
  try {
    runMigrations(db, { dir: migrationsDir, dbPath });
    db.query("INSERT INTO users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)").run(
      "u1",
      "stream@example.test",
      "$argon2id$fake",
      "2026-12-16T09:00:00Z",
    );
    const largeFile = randomBytes(6 * 1024 * 1024 + 137);
    const meetingFile = randomBytes(2 * 1024 * 1024 + 71);
    mkdirSync(join(dir, "files", "u1", "item"), { recursive: true });
    writeFileSync(join(dir, "files", "u1", "item", "blob.bin"), largeFile);
    mkdirSync(join(dir, "rooms", "room-1", "media"), { recursive: true });
    writeFileSync(join(dir, "rooms", "room-1", "media", "meeting.bin"), meetingFile);

    const now = new Date("2026-12-16T10:00:00Z");
    // 32 KiB buffers force hundreds of streaming iterations over multi-MB inputs.
    const result = createBackup(db, { dataDir: dir, key: KEY, now, chunkSize: 32 * 1024 });
    expect(result.ok).toBe(true);
    expect(result.filesCount).toBe(2);
    expect(statSync(result.path).size).toBe(result.sizeBytes);
    const backupDir = join(dir, "backups");
    const leftovers = readdirSync(backupDir).filter((n) => n.endsWith(".tmp"));
    expect(leftovers).toEqual([]);

    const raw = readFileSync(result.path);
    expect(raw.subarray(0, BACKUP_MAGIC.length).equals(BACKUP_MAGIC)).toBe(true);
    // Legacy in-memory reader still understands the streamed archive.
    const archive = parseArchive(decryptBackup(raw, KEY));
    const entries = archive.manifest.files
      .map((f) => ({ path: f.path, size: f.size, root: f.root }))
      .sort((a, b) => a.path.localeCompare(b.path));
    expect(entries).toEqual([
      { path: "rooms/room-1/media/meeting.bin", size: meetingFile.length, root: "rooms" },
      { path: "u1/item/blob.bin", size: largeFile.length, root: undefined },
    ]);

    // Restore with an even smaller buffer and verify atomic temp files are gone.
    const restoredDir = join(dir, "restored");
    const restored = restoreBackup(result.path, {
      key: KEY,
      targetDir: restoredDir,
      now: new Date("2026-12-16T10:05:00Z"),
      chunkSize: 16 * 1024,
    });
    expect(restored.ok).toBe(true);
    expect(restored.filesRestored).toBe(2);
    expect(readFileSync(join(restored.restoredFilesDir, "u1", "item", "blob.bin")).equals(largeFile)).toBe(true);
    expect(readFileSync(join(restoredDir, "rooms", "room-1", "media", "meeting.bin")).equals(meetingFile)).toBe(true);
    expect(listNested(restoredDir).some((p) => p.endsWith(".tmp"))).toBe(false);

    // Restore fails closed if the streamed payload is corrupted.
    const corrupt = Buffer.from(readFileSync(result.path));
    corrupt[Math.floor(corrupt.length / 2)] ^= 0x5a;
    const corruptPath = join(dir, "corrupt-stream.enc");
    writeFileSync(corruptPath, corrupt);
    expect(() =>
      restoreBackup(corruptPath, { key: KEY, targetDir: join(dir, "corrupt-out"), chunkSize: 16 * 1024 }),
    ).toThrow(/decrypt|corrupt/i);
    expect(existsSync(join(dir, "corrupt-out", "data.db"))).toBe(false);
  } finally {
    db.close();
  }
});

test("encryptBackupFileFromPath/decryptBackupFileToFile stream files larger than the chunk size atomically", () => {
  const dir = mkdtempSync(join(tmpdir(), "backup-stream-file-"));
  const source = join(dir, "source.db");
  const output = join(dir, "source.db.bak.enc");
  const decrypted = join(dir, "decrypted.db");
  const payload = randomBytes(3 * 1024 * 1024 + 19);
  writeFileSync(source, payload);
  const size = encryptBackupFileFromPath(source, output, KEY, { chunkSize: 8 * 1024 });
  expect(size).toBe(payload.length + BACKUP_MAGIC.length + 12 + 16);
  expect(decryptBackup(readFileSync(output), KEY).equals(payload)).toBe(true);
  const outBytes = decryptBackupFileToFile(output, decrypted, KEY, { chunkSize: 8 * 1024 });
  expect(outBytes).toBe(payload.length);
  expect(readFileSync(decrypted).equals(payload)).toBe(true);
  expect(readdirSync(dir).filter((n) => n.endsWith(".tmp"))).toEqual([]);
});
