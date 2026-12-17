import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";

export const fixturesDir = join(import.meta.dir, "..", "..", "..", "contracts", "fixtures");

export function fixtureNames(): string[] {
  return readdirSync(fixturesDir).filter((n) => n.endsWith(".json")).map((n) => n.replace(/\.json$/, "")).sort();
}

export function loadFixture<T = any>(name: string): T {
  return JSON.parse(readFileSync(join(fixturesDir, `${name}.json`), "utf8"));
}
