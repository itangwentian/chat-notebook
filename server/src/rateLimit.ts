import { ApiError } from './errors';

export interface LimitResult {
  allowed: boolean;
  retryAfterSeconds: number;
}

/** 滑动窗口请求计数限流器（单进程内存实现，适配单实例部署）。 */
export class SlidingWindowLimiter {
  private readonly hits = new Map<string, number[]>();

  constructor(
    private readonly limit: number,
    private readonly windowMs: number,
    private readonly maxEntries = 20_000,
  ) {}

  consume(key: string, now: number): LimitResult {
    const cutoff = now - this.windowMs;
    const history = (this.hits.get(key) ?? []).filter((time) => time > cutoff);
    if (history.length >= this.limit) {
      this.hits.set(key, history);
      const oldest = history[0] ?? now;
      return {
        allowed: false,
        retryAfterSeconds: Math.max(1, Math.ceil((oldest + this.windowMs - now) / 1000)),
      };
    }
    history.push(now);
    this.hits.set(key, history);
    this.sweep(now);
    return { allowed: true, retryAfterSeconds: 0 };
  }

  reset(key: string): void {
    this.hits.delete(key);
  }

  private sweep(now: number): void {
    if (this.hits.size <= this.maxEntries) return;
    const cutoff = now - this.windowMs;
    for (const [key, history] of this.hits) {
      if (history.every((time) => time <= cutoff)) this.hits.delete(key);
    }
  }
}

/** 写入字节速率限流器。 */
export class ByteRateLimiter {
  private readonly entries = new Map<string, Array<{ at: number; bytes: number }>>();

  constructor(
    private readonly limitBytes: number,
    private readonly windowMs: number,
  ) {}

  consume(key: string, bytes: number, now: number): LimitResult {
    const cutoff = now - this.windowMs;
    const history = (this.entries.get(key) ?? []).filter((entry) => entry.at > cutoff);
    const used = history.reduce((sum, entry) => sum + entry.bytes, 0);
    if (used + bytes > this.limitBytes) {
      this.entries.set(key, history);
      const retryAfterSeconds = history.length > 0 ? Math.max(1, Math.ceil((history[0]!.at + this.windowMs - now) / 1000)) : 60;
      return { allowed: false, retryAfterSeconds };
    }
    history.push({ at: now, bytes });
    this.entries.set(key, history);
    return { allowed: true, retryAfterSeconds: 0 };
  }
}

export function enforceLimit(result: LimitResult, message = '请求过于频繁，请稍后再试'): void {
  if (!result.allowed) {
    throw new ApiError(429, 'rate_limited', message, { retryAfterSeconds: result.retryAfterSeconds });
  }
}