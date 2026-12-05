import { query } from './db.js';
import { aggregateCharts, type ChartEvent } from './charts.js';

/** Short shared cache coalesces public reads; chart freshness no longer depends on cron. */
export class LiveCharts {
  private cached?: { at: number; value: ReturnType<typeof aggregateCharts> };
  private loading?: Promise<ReturnType<typeof aggregateCharts>>;
  constructor(
    private readonly load: (now: number) => Promise<ChartEvent[]>,
    private readonly now = Date.now,
    private readonly ttlMs = 5_000,
  ) {}
  async get() {
    const now = this.now();
    if (this.cached && now - this.cached.at < this.ttlMs) return this.cached.value;
    if (this.loading) return this.loading;
    this.loading = this.load(now).then(events => {
      const value = aggregateCharts(events, now);
      this.cached = { at: now, value };
      return value;
    });
    try { return await this.loading; } finally { this.loading = undefined; }
  }
}

export const liveCharts = new LiveCharts(async now => (await query<ChartEvent>(
  'SELECT id, owner, doc, created_at FROM play_events WHERE created_at > $1 AND created_at <= $2 ORDER BY created_at, id',
  [new Date(now - 30 * 86_400_000), new Date(now)],
)).rows);
