/** Count qualifying play events once by stable event ID, including genuine replays. */
export type ChartEvent = { id: string; owner: string | null; doc: Record<string, unknown>; created_at: Date };
export function aggregateCharts(events: ChartEvent[], now: number) {
  const day = 86_400_000;
  const today = Math.floor(now / day) * day;
  const seen = new Set<string>();
  const week = new Map<string, number>();
  const month = new Map<string, number>();
  const yesterday = new Map<string, number>();
  const add = (counts: Map<string, number>, slug: string) => counts.set(slug, (counts.get(slug) ?? 0) + 1);
  for (const event of events) {
    if (seen.has(event.id)) continue;
    seen.add(event.id);
    const slug = event.doc.reciterSlug;
    const surah = event.doc.surahId;
    // Recent uploads can contain plays recorded while offline. Prefer the
    // recorded time when plausible, with a small device clock-skew allowance.
    const uploadedAt = event.created_at.getTime();
    const recordedAt = event.doc.playedAtMs;
    const time = typeof recordedAt === 'number' && Number.isFinite(recordedAt) && recordedAt > 0 && recordedAt <= uploadedAt + 300_000
      ? recordedAt : uploadedAt;
    if (typeof slug !== 'string' || !slug || typeof surah !== 'number' || !Number.isInteger(surah) || surah < 1 || surah > 114 || !Number.isFinite(time) || time <= now - 30 * day || time > now) continue;
    add(month, slug);
    if (time >= now - 7 * day) add(week, slug);
    if (time >= today - day && time < today) add(yesterday, slug);
  }
  const top = (counts: Map<string, number>) => [...counts].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0])).slice(0, 20).map(([slug]) => slug);
  const total7 = [...week.values()].reduce((a, b) => a + b, 0);
  const total30 = [...month.values()].reduce((a, b) => a + b, 0);
  const trending = !total7 || !total30 ? top(week) : [...week].map(([slug, count]) => ({ slug, velocity: count / total7 - (month.get(slug) ?? 0) / total30 }))
    .sort((a, b) => b.velocity - a.velocity || a.slug.localeCompare(b.slug)).slice(0, 20).map(x => x.slug);
  const topQaris7d = top(week);
  const topQariCounts7d = Object.fromEntries(topQaris7d.map(slug => [slug, week.get(slug)!]));
  return { topQaris7d, topQariCounts7d, topQaris30d: top(month), topQarisYesterday: top(yesterday), trending, generatedAt: new Date(now).toISOString() };
}
