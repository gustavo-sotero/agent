export type Labels = Record<string, string | number>;

interface MetricEntry {
  name: string;
  type: "counter" | "gauge";
  help: string;
  samples: Map<string, { labels: Labels; value: number }>;
}

function labelKey(labels: Labels): string {
  return Object.keys(labels)
    .sort()
    .map((k) => `${k}=${JSON.stringify(String(labels[k]))}`)
    .join(",");
}

function escapeLabelValue(v: string): string {
  return v.replace(/\\/g, "\\\\").replace(/"/g, '\\"').replace(/\n/g, "\\n");
}

function formatLabels(labels: Labels): string {
  const keys = Object.keys(labels).sort();
  if (keys.length === 0) return "";
  return "{" + keys.map((k) => `${k}="${escapeLabelValue(String(labels[k]))}"`).join(",") + "}";
}

function metricName(name: string): string {
  return name.replace(/[^a-zA-Z0-9_:]/g, "_");
}

export class Metrics {
  private entries = new Map<string, MetricEntry>();

  private ensure(name: string, type: "counter" | "gauge", help?: string): MetricEntry {
    const n = metricName(name);
    let entry = this.entries.get(n);
    if (!entry) {
      entry = { name: n, type, help: help ?? n.replace(/_/g, " "), samples: new Map() };
      this.entries.set(n, entry);
    }
    return entry;
  }

  inc(name: string, labels: Labels = {}, value = 1): void {
    const entry = this.ensure(name, "counter");
    const key = labelKey(labels);
    const existing = entry.samples.get(key);
    if (existing) existing.value += value;
    else entry.samples.set(key, { labels: { ...labels }, value });
  }

  setGauge(name: string, value: number, labels: Labels = {}): void {
    const entry = this.ensure(name, "gauge");
    entry.samples.set(labelKey(labels), { labels: { ...labels }, value });
  }

  render(): string {
    const lines: string[] = [];
    for (const name of [...this.entries.keys()].sort()) {
      const entry = this.entries.get(name)!;
      lines.push(`# HELP ${name} ${entry.help}`);
      lines.push(`# TYPE ${name} ${entry.type}`);
      for (const sample of [...entry.samples.values()].sort((a, b) => labelKey(a.labels).localeCompare(labelKey(b.labels)))) {
        const value = Number.isInteger(sample.value) ? String(sample.value) : String(sample.value);
        lines.push(`${name}${formatLabels(sample.labels)} ${value}`);
      }
    }
    return lines.join("\n") + (lines.length ? "\n" : "");
  }

  reset(): void {
    this.entries.clear();
  }
}

export const metrics = new Metrics();
