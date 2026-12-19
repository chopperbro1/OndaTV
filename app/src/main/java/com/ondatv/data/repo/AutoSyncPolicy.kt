package com.ondatv.data.repo

/**
 * Decides when the app should refresh the guide by itself.
 *
 * The stored guide is only as good as the last sync: the provider's XMLTV
 * extends a limited time ahead, and the sync keeps [now - 6h, now + 48h] at
 * sync time. Without a periodic refresh the guide grid silently empties a day
 * or so after the previous sync, so the app refreshes once the remaining
 * coverage runs thin. Coverage is counted only up to the retained window
 * (lastSyncedAt + [GUIDE_HORIZON_MILLIS]), not the latest programme end.
 */
object AutoSyncPolicy {
    /** Refresh once less than this much guide coverage remains from now. */
    const val LEAD_MILLIS: Long = 6 * 60 * 60 * 1000L

    /** Never auto-sync more often than this. A provider with no EPG at all
     *  would otherwise trigger a full catalogue sync on every app open. */
    const val MIN_INTERVAL_MILLIS: Long = 6 * 60 * 60 * 1000L

    /** Matches SyncManager's retained guide window (RETAIN_FUTURE_MILLIS).
     *  Programmes starting inside the window can END well past it (multi-day
     *  programmes); those ends must not count as coverage, or the max-end
     *  check stays blocked for days after typical channels' guide expires. */
    const val GUIDE_HORIZON_MILLIS: Long = 48 * 60 * 60 * 1000L

    fun shouldSync(lastSyncedAt: Long?, guideEndMillis: Long?, now: Long): Boolean {
        if (lastSyncedAt == null) return true
        // A sync "in the future" means the clock stepped back (a TV box that
        // booted before NTP, or a manual change): treat it as stale rather
        // than locking auto-sync out until the clock catches up.
        if (now < lastSyncedAt) return true
        if (now - lastSyncedAt < MIN_INTERVAL_MILLIS) return false
        val effectiveGuideEnd = guideEndMillis?.coerceAtMost(lastSyncedAt + GUIDE_HORIZON_MILLIS)
        return effectiveGuideEnd == null || effectiveGuideEnd - now < LEAD_MILLIS
    }
}
