package com.ghais.ui.screens.home

import com.ghais.data.repository.DailyMix
import com.ghais.data.repository.EditorialPlaylist
import com.ghais.data.repository.HifzListeningPlan
import com.ghais.data.repository.QuranDataRepository
import com.ghais.data.repository.RecitationSchedule
import com.ghais.data.repository.SchedulesStore
import com.ghais.data.seed.JumpBackInItem
import com.ghais.notify.Notifier
import com.ghais.notify.NotifyChannel
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.*

class HomeBehaviorTest {
    private fun history(slug: String, surah: Int = 1) = JumpBackInItem(
        title = "Saved recitation", subtitle = "Saved voice", progress = 0.2f,
        coverUrl = "", reciterSlug = slug, surahId = surah
    )

    @Test fun unavailableHistoryDoesNotOpenAnEmptyOrUnrelatedPlayer() {
        var unavailable = false
        resumeHistoryEntry(
            history("removed-reciter-unknown-to-this-catalog"),
            openPlayer = { fail("Missing voice must not open the player") },
            openDevotion = { fail("Quran history must not open a devotional") },
            onUnavailable = { unavailable = true }
        )
        assertTrue(unavailable)
        assertNull(resolveHomeHistoryReciter(""))
    }

    @Test fun knownHistoryKeepsItsRecordingAndResolvesKnownAliases() {
        val reciter = QuranDataRepository.getReciters().first()
        assertEquals(reciter.slug, assertNotNull(resolveHomeHistoryReciter(reciter.slug)).slug)
        val mishary = assertNotNull(resolveHomeHistoryReciter("mishary"))
        val alafasy = assertNotNull(resolveHomeHistoryReciter("alafasy"))
        assertEquals(QuranDataRepository.personKeyFor(mishary), QuranDataRepository.personKeyFor(alafasy))
    }

    @Test fun todaysPlanSkipsPausedFutureAndExpiredPlans() {
        val today = 20_000L
        val active = HifzListeningPlan(id = "active", startEpochDay = today, durationDays = 3)
        val invalid = listOf(
            active.copy(id = "paused", enabled = false),
            active.copy(id = "future", startEpochDay = today + 1),
            active.copy(id = "expired", startEpochDay = today - 3)
        )
        assertNull(todaysHomePlan(invalid, today))
        assertEquals(active, todaysHomePlan(invalid + active, today))
        assertNull(todaysHomePlan(listOf(active), today + 3))
    }

    @Test fun completedPlanDoesNotHideAnotherPlansRemainingSessions() {
        val today = 20_000L
        val pending = HifzListeningPlan(id = "pending", startEpochDay = today)
        val done = pending.copy(id = "done", completedSessionsByDay = mapOf(today to pending.sessionsPerDay))
        assertEquals(pending, todaysHomePlan(listOf(done, pending), today))
        assertEquals(done, todaysHomePlan(listOf(done), today))
    }

    @Test fun newlyHeardTrackLeavesThePreferredMixWithoutChangingTopReciters() {
        val reciter = QuranDataRepository.getBrowseReciters().first {
            QuranDataRepository.getSurahsForReciter(it).size >= 30
        }
        val top = listOf(reciter.slug)
        val firstMix = DailyMix.build(top, emptySet(), daySeed = 123, count = 5)
        val heard = firstMix.first()
        val records = listOf(history(heard.reciterSlug, heard.surahId))
        val played = homeMixPlayedTracks(records)
        val nextMix = DailyMix.build(top, played, daySeed = 123, count = 5)
        assertTrue(nextMix.none { it.reciterSlug == heard.reciterSlug && it.surahId == heard.surahId })
        assertEquals(played, homeMixPlayedTracks(records.map { it.copy(positionMs = 60_000, progress = 0.8f) }))
    }

    @Test fun followedReleasesMatchAliasesButDoNotMergeDifferentRecordings() {
        val playlist = EditorialPlaylist(id = "release", title = "New", qariSlugs = listOf(" AlAfAsY "))
        assertTrue(homeReleaseMatchesFollows(playlist, setOf("mishary")))
        assertFalse(homeReleaseMatchesFollows(playlist, setOf("al-husary")))
        assertFalse(homeReleaseMatchesFollows(playlist, emptySet()))
        assertFalse(homeReleaseMatchesFollows(playlist.copy(qariSlugs = listOf("al-husary-mujawwad")), setOf("al-husary")))
    }

    @Test fun reminderUsesChosenTimeAndOnlyAcknowledgesSuccess() {
        var acknowledgements = 0
        var accepted = false
        var throwing = false
        val notifier = object : Notifier {
            override fun scheduleDaily(hour: Int, minute: Int, channel: String): Boolean {
                assertEquals(6, hour)
                assertEquals(25, minute)
                assertEquals(NotifyChannel.DEVOTION_REMINDER, channel)
                if (throwing) error("Scheduling failed")
                return accepted
            }
            override fun cancel(channel: String) {}
        }
        assertFalse(saveHomeReminder(notifier, 6, 25) { acknowledgements++ })
        throwing = true
        assertFalse(saveHomeReminder(notifier, 6, 25) { acknowledgements++ })
        assertEquals(0, acknowledgements)
        throwing = false
        accepted = true
        assertTrue(saveHomeReminder(notifier, 6, 25) { acknowledgements++ })
        assertEquals(1, acknowledgements)
    }

    @Test fun reminderAcknowledgementRequiresTheStoredScheduleToMatch() {
        val saved = RecitationSchedule(
            id = "home-test", hour = 6, minute = 25,
            reciterSlug = "mishary", fromSurah = 1, toSurah = 1, autoStart = false
        )
        val stored = Json.encodeToString(listOf(saved))
        assertTrue(SchedulesStore.matchesStoredSchedule(saved, stored))
        assertFalse(SchedulesStore.matchesStoredSchedule(saved.copy(hour = 7), stored))
        assertFalse(SchedulesStore.matchesStoredSchedule(saved.copy(id = "another"), stored))
        assertFalse(SchedulesStore.matchesStoredSchedule(saved, null))
        assertFalse(SchedulesStore.matchesStoredSchedule(saved, "corrupted storage"))
    }
}
