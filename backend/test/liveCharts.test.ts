import test from 'node:test';
import assert from 'node:assert/strict';
import Fastify from 'fastify';
import { LiveCharts } from '../src/liveCharts.js';
import { pool } from '../src/db.js';
import compatRoutes from '../src/routes/compat.js';
import type { ChartEvent } from '../src/charts.js';

const epoch = Date.parse('2026-12-05T12:00:00Z');
const play = (id: string, now: number): ChartEvent => ({ id, owner: 'listener', created_at: new Date(now),
  doc: { reciterSlug: 'alafasy', surahId: 2, playedAtMs: now - 86_400_000 } });

test('public charts refresh without cron and coalesce reads for five seconds', async () => {
  let now = epoch, calls = 0;
  const events = [play('offline-a', now)];
  const charts = new LiveCharts(async () => { calls++; return [...events]; }, () => now);
  const first = await Promise.all([charts.get(), charts.get()]);
  assert.equal(calls, 1);
  assert.equal(first[0].topQariCounts7d.alafasy, 1);
  events.push(play('online-b', now));
  now += 4_999;
  assert.equal((await charts.get()).topQariCounts7d.alafasy, 1);
  now++;
  assert.equal((await charts.get()).topQariCounts7d.alafasy, 2);
  assert.equal(calls, 2);
});

test('failed chart reads retry and old plays expire without any new upload', async () => {
  let now = epoch, fail = true;
  const charts = new LiveCharts(async () => {
    if (fail) throw Error('offline');
    return [play('a', epoch)];
  }, () => now);
  await assert.rejects(charts.get());
  fail = false;
  assert.equal((await charts.get()).topQariCounts7d.alafasy, 1);
  now += 8 * 86_400_000;
  assert.deepEqual((await charts.get()).topQaris7d, []);
});

test('anonymous charts endpoints aggregate play events instead of reading a stale rollup', async () => {
  const original = pool.query;
  pool.query = (async (sql: string) => {
    assert.match(sql, /FROM play_events/);
    return { rows: [play('synced-offline', Date.now()), play('online', Date.now())] };
  }) as typeof pool.query;
  const app = Fastify();
  await app.register(compatRoutes, { prefix: '/v1/databases' });
  try {
    const result = await app.inject('/v1/databases/ghais/collections/charts/documents/global');
    assert.equal(result.statusCode, 200);
    assert.deepEqual(result.json().topQariCounts7d, { alafasy: 2 });
    assert.equal(result.headers['cache-control'], 'no-store');
    const window = await app.inject('/v1/databases/ghais/collections/global_charts/documents/7d');
    assert.deepEqual(window.json().entries, ['alafasy']);
    const forbidden = await app.inject({ method: 'POST', url: '/v1/databases/ghais/collections/charts/documents', payload: { data: {} } });
    assert.equal(forbidden.statusCode, 403);
  } finally { pool.query = original; await app.close(); }
});
