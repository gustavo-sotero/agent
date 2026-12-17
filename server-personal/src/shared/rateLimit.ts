export interface RateLimitResult {
  allowed: boolean;
  retryAfterSec: number;
  remaining: number;
}

interface Bucket {
  count: number;
  resetAt: number;
}

export class RateLimiter {
  private buckets = new Map<string, Bucket>();

  constructor(private limit: number, private windowMs: number) {}

  hit(key: string, nowMs: number = Date.now()): RateLimitResult {
    // Opportunistic cleanup so the in-memory map stays bounded.
    if (this.buckets.size > 1000) {
      for (const [k, b] of this.buckets) if (b.resetAt <= nowMs) this.buckets.delete(k);
    }
    let bucket = this.buckets.get(key);
    if (!bucket || bucket.resetAt <= nowMs) {
      bucket = { count: 0, resetAt: nowMs + this.windowMs };
      this.buckets.set(key, bucket);
    }
    bucket.count += 1;
    const retryAfterSec = Math.max(1, Math.ceil((bucket.resetAt - nowMs) / 1000));
    if (bucket.count > this.limit) {
      return { allowed: false, retryAfterSec, remaining: 0 };
    }
    return { allowed: true, retryAfterSec, remaining: this.limit - bucket.count };
  }

  reset(): void {
    this.buckets.clear();
  }
}
