package com.ghais.ui.screens.reciters.today

import com.ghais.data.repository.ChartsRepository.ChartsSnapshot
import com.ghais.domain.model.Reciter
import com.ghais.ui.screens.reciters.resolveShelfReciters
import kotlin.test.*

class WeeklyChartEntriesTest {
    private val sudais = Reciter("abdulrahman-al-sudais", "Sudais", "")
    private val mishary = Reciter("mishary", "Mishary", "")
    private val catalog = listOf(sudais, mishary)

    @Test fun aliasRanksMergeCountsAndDoNotProduceDuplicateGridKeys() {
        val entries = weeklyChartEntries(ChartsSnapshot(
            topQaris7d = listOf("mishary", "al-sudais", "abdulrahman-al-sudais", "al-sudais"),
            topQariCounts7d = mapOf("mishary" to 12, "al-sudais" to 8, "abdulrahman-al-sudais" to 7)
        ), catalog)
        assertEquals(listOf(sudais.slug, mishary.slug), entries.map { it.slug })
        assertEquals(listOf(15L, 12L), entries.map { it.plays })
        val shelf = resolveShelfReciters(entries.map { it.slug }, catalog)
        assertEquals(shelf.size, shelf.map { it.catalogKey() }.toSet().size)
    }

    @Test fun shelfRejectsDuplicateAndAliasedInputsFromAnyCaller() {
        val shelf = resolveShelfReciters(listOf("al-sudais", sudais.slug, sudais.slug, "missing", " ALAFASY "), catalog)
        assertEquals(listOf(sudais, mishary), shelf)
    }

    @Test fun legacyRankingsKeepUnknownCountsRatherThanInventingLocalPlays() {
        val entries = weeklyChartEntries(ChartsSnapshot(
            topQaris7d = listOf("alafasy", "al-sudais", sudais.slug, "missing")
        ), catalog)
        assertEquals(listOf(mishary.slug, sudais.slug), entries.map { it.slug })
        assertTrue(entries.all { it.plays == null })
        assertTrue(weeklyChartEntries(null, catalog).isEmpty())
    }

    @Test fun incompleteAliasCountsStayUnknownAndLargeTotalsDoNotOverflow() {
        val slugs = listOf("al-sudais", sudais.slug)
        val incomplete = weeklyChartEntries(ChartsSnapshot(
            topQaris7d = slugs, topQariCounts7d = mapOf("al-sudais" to 7)
        ), catalog)
        assertNull(incomplete.single().plays)
        val huge = weeklyChartEntries(ChartsSnapshot(
            topQaris7d = slugs, topQariCounts7d = mapOf("al-sudais" to Long.MAX_VALUE, sudais.slug to 7)
        ), catalog)
        assertEquals(Long.MAX_VALUE, huge.single().plays)
    }
}
