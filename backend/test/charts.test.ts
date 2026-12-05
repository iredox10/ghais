import test from 'node:test';
import assert from 'node:assert/strict';
import { aggregateCharts, type ChartEvent } from '../src/charts.js';

const now = Date.parse('2026-11-30T12:00:00Z');
const day = 86_400_000;
const event = (id: string, time: number, owner = 'listener', slug = 'reciter-a'): ChartEvent => ({
  id, owner, created_at: new Date(time),
  doc: { reciterSlug: slug, surahId: 1, playedAtMs: time },
});

test('a play outside the week cannot suppress a later play inside it on the same UTC day', () => {
  const before = event('before', now - 7 * day - 2 * 3_600_000);
  const inside = event('inside', now - 7 * day + 2 * 3_600_000);
  for (const events of [[before, inside], [inside, before]]) {
    const charts = aggregateCharts(events, now);
    assert.deepEqual(charts.topQaris7d, ['reciter-a']);
    assert.deepEqual(charts.topQariCounts7d, { 'reciter-a': 1 });
    assert.deepEqual(charts.topQaris30d, ['reciter-a']);
  }
});

test('weekly counts include genuine repeats and deduplicate only stable event IDs', () => {
  const charts = aggregateCharts([
    event('a1', now - day),
    event('a-repeat', now - day + 1000),
    event('a1', now - day),
    event('a2', now - 2 * day),
    event('a3', now - day, 'another-listener'),
    event('b1', now - day, 'listener', 'reciter-b'),
    event('old', now - 8 * day, 'listener', 'old-reciter'),
  ], now);
  assert.deepEqual(charts.topQaris7d, ['reciter-a', 'reciter-b']);
  assert.deepEqual(charts.topQariCounts7d, { 'reciter-a': 4, 'reciter-b': 1 });
  assert.deepEqual(aggregateCharts([], now).topQariCounts7d, {});
});
