import type { Database } from "bun:sqlite";
import { HttpError } from "../shared/http";
import { newId } from "../shared/ids";
import { Audit } from "../observability/audit";

export interface PageRecord {
  id: string;
  userId: string;
  title: string;
  markdown: string;
  createdAt: string;
  updatedAt: string;
}

export function escapeHtml(value: unknown): string {
  return String(value ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

/**
 * Minimal markdown renderer that escapes all HTML first and only emits safe formatting tags.
 * Raw HTML in markdown is always displayed as escaped text.
 */
export function renderSafeMarkdown(markdown: string): string {
  const lines = String(markdown ?? "").replace(/\r\n/g, "\n").split("\n");
  const out: string[] = [];
  let paragraph: string[] = [];
  const inline = (text: string): string => {
    let safe = escapeHtml(text);
    safe = safe.replace(/`([^`]+)`/g, "<code>$1</code>");
    safe = safe.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
    safe = safe.replace(/(^|\s)\*([^*\s][^*]*)\*/g, "$1<em>$2</em>");
    return safe;
  };
  const flushParagraph = () => {
    if (paragraph.length === 0) return;
    out.push(`<p>${paragraph.map(inline).join("<br>")}</p>`);
    paragraph = [];
  };
  for (const line of lines) {
    const heading = /^(#{1,6})\s+(.*)$/.exec(line);
    if (heading) {
      flushParagraph();
      const level = heading[1].length;
      out.push(`<h${level}>${inline(heading[2])}</h${level}>`);
      continue;
    }
    if (line.trim() === "") {
      flushParagraph();
      continue;
    }
    paragraph.push(line);
  }
  flushParagraph();
  return out.join("\n");
}

function mapPage(row: any): PageRecord {
  return {
    id: row.id,
    userId: row.user_id,
    title: row.title,
    markdown: row.markdown,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function createPage(
  db: Database,
  userId: string,
  input: { title?: unknown; markdown?: unknown },
  now: Date = new Date(),
): PageRecord {
  const title = typeof input.title === "string" ? input.title.trim().slice(0, 256) : "";
  if (!title) throw new HttpError(422, "validation_error", "title is required");
  if (typeof input.markdown !== "string") throw new HttpError(422, "validation_error", "markdown is required");
  if (input.markdown.length > 2_000_000) throw new HttpError(413, "payload_too_large", "markdown is too large");
  const id = newId("page");
  const ts = now.toISOString();
  db.query("INSERT INTO pages (id, user_id, title, markdown, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)").run(
    id,
    userId,
    title,
    input.markdown,
    ts,
    ts,
  );
  Audit.record(db, { userId, event: "page.created", target: id, meta: { titleLength: title.length } }, now);
  return mapPage(db.query("SELECT * FROM pages WHERE id = ?").get(id));
}

export function listPages(db: Database, userId: string): PageRecord[] {
  return (db.query("SELECT * FROM pages WHERE user_id = ? ORDER BY created_at DESC, id DESC").all(userId) as any[]).map(mapPage);
}

export function getPage(db: Database, userId: string, id: string): PageRecord | null {
  const row = db.query("SELECT * FROM pages WHERE id = ? AND user_id = ?").get(id, userId) as any;
  return row ? mapPage(row) : null;
}

export function deletePage(db: Database, userId: string, id: string, now: Date = new Date()): boolean {
  const found = getPage(db, userId, id);
  if (!found) return false;
  db.query("DELETE FROM pages WHERE id = ? AND user_id = ?").run(id, userId);
  Audit.record(db, { userId, event: "page.deleted", target: id, meta: {} }, now);
  return true;
}
