package com.ghais.ui.screens.reciters.today

import com.ghais.data.repository.ChartsRepository.ChartsSnapshot
import com.ghais.data.repository.QuranDataRepository
import com.ghais.domain.model.Reciter

/** One podium/shelf entry per person, combining counts published under known aliases. */
internal fun weeklyChartEntries(snapshot: ChartsSnapshot?, catalog: List<Reciter>): List<HeardEntry> {
    if (snapshot == null) return emptyList()
    val byPerson = catalog.associateBy { QuranDataRepository.personKeyFor(it) }
    val entries = linkedMapOf<String, HeardEntry>()
    for (slug in snapshot.topQaris7d.distinct()) {
        val person = QuranDataRepository.personKeyForSlug(slug)
        val reciter = byPerson[person] ?: continue
        val count = snapshot.topQariCounts7d[slug]?.takeIf { it >= 0 }
        val previous = entries[person]
        val total = if (previous == null) count else {
            val old = previous.plays
            if (old == null || count == null) null
            else if (Long.MAX_VALUE - old < count) Long.MAX_VALUE else old + count
        }
        entries[person] = HeardEntry(reciter.slug, reciter.nameEn, total)
    }
    return entries.values.sortedByDescending { it.plays ?: -1 }
}
