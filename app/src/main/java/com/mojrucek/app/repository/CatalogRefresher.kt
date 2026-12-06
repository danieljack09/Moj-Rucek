package com.mojrucek.app.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one door to the server's catalog (recipes and ingredients). Two rules keep it correct:
 *  - Only one refresh runs at a time (two at once could both add the same new recipe, which would then be there twice).
 *  - An automatic refresh (coming back to the app) is skipped when one just ran or one is running; a refresh the user asked for
 *    always runs, after waiting for one that is already under way.
 *
 * [sync] is the real download (CatalogSyncRepository.sync); [clock] and [minGapMs] exist so the rules can be tested.
 */
class CatalogRefresher(
    private val sync: suspend (full: Boolean) -> SyncResult,
    private val clock: () -> Long = System::currentTimeMillis,
    private val minGapMs: Long = MIN_GAP_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private val lock = Mutex()
    @Volatile private var lastStartedAt = -1L

    /**
     * The user asked: runs for sure, waiting its turn if a refresh is already going.
     * [full] asks the server for the whole catalog instead of only what changed; the button in Settings uses it, so a
     * catalog that got out of step with the remembered marker can be put right without clearing the app's data.
     */
    suspend fun refreshNow(full: Boolean = false): SyncResult = lock.withLock { runLocked(full) }

    /** Automatic: null when a refresh is running or one started less than the minimum gap ago. */
    suspend fun refreshIfDue(): SyncResult? {
        if (!lock.tryLock()) return null
        try {
            val last = lastStartedAt
            if (last >= 0 && clock() - last < minGapMs) return null
            return runLocked(full = false)
        } finally {
            lock.unlock()
        }
    }

    /** Fire and forget, for places with no screen to wait on (returning to the app, the account sync button). */
    fun refreshInBackground(manual: Boolean = false) {
        scope.launch { if (manual) refreshNow(full = true) else refreshIfDue() }
    }

    private suspend fun runLocked(full: Boolean): SyncResult {
        lastStartedAt = clock()
        return sync(full)
    }

    companion object {
        /** About as often as a person could notice; more would only cost battery and data. */
        const val MIN_GAP_MS = 30_000L
    }
}
