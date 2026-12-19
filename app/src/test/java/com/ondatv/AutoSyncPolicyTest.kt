package com.ondatv

import com.ondatv.data.repo.AutoSyncPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSyncPolicyTest {

    private val hour = 3_600_000L
    private val now = 1_700_000_000_000L

    @Test
    fun neverSyncedSyncs() {
        assertTrue(AutoSyncPolicy.shouldSync(lastSyncedAt = null, guideEndMillis = null, now = now))
    }

    @Test
    fun recentSyncIsLeftAloneEvenWithThinGuide() {
        assertFalse(AutoSyncPolicy.shouldSync(now - 1 * hour, now + 40 * hour, now))
        // The min-interval guard wins even with no guide at all, so a provider
        // without EPG does not trigger a sync on every open.
        assertFalse(AutoSyncPolicy.shouldSync(now - 1 * hour, null, now))
    }

    @Test
    fun plentyOfGuideLeftDoesNotSync() {
        assertFalse(AutoSyncPolicy.shouldSync(now - 8 * hour, now + 20 * hour, now))
    }

    @Test
    fun guideRunningOutSyncs() {
        assertTrue(AutoSyncPolicy.shouldSync(now - 8 * hour, now + 2 * hour, now))
    }

    @Test
    fun noGuideRowsSyncsAfterInterval() {
        assertTrue(AutoSyncPolicy.shouldSync(now - 8 * hour, null, now))
    }

    @Test
    fun boundariesAreExclusive() {
        // Exactly MIN_INTERVAL since the last sync is no longer "too soon".
        assertTrue(AutoSyncPolicy.shouldSync(now - AutoSyncPolicy.MIN_INTERVAL_MILLIS, null, now))
        // Exactly LEAD_MILLIS of guide left is still enough.
        assertFalse(
            AutoSyncPolicy.shouldSync(now - 8 * hour, now + AutoSyncPolicy.LEAD_MILLIS, now)
        )
    }

    @Test
    fun farFutureLongProgrammeDoesNotBlockSync() {
        // A multi-day programme pushes the max end to lastSyncedAt + 93h, but
        // only the retained 48h window counts: horizon = now + 4h < lead.
        val lastSyncedAt = now - 44 * hour
        assertTrue(AutoSyncPolicy.shouldSync(lastSyncedAt, lastSyncedAt + 93 * hour, now))
    }

    @Test
    fun recentSyncWithFarFutureGuideDoesNotSync() {
        // Horizon = now + 38h, comfortably beyond the lead.
        val lastSyncedAt = now - 10 * hour
        assertFalse(AutoSyncPolicy.shouldSync(lastSyncedAt, lastSyncedAt + 93 * hour, now))
    }

    @Test
    fun clockSteppedBackIsTreatedAsStale() {
        // lastSyncedAt in the future: the clock moved back. Without this the
        // min-interval check would lock auto-sync out until it caught up.
        assertTrue(AutoSyncPolicy.shouldSync(now + 1 * hour, now + 40 * hour, now))
        assertTrue(AutoSyncPolicy.shouldSync(now + 100 * hour, null, now))
    }
}
