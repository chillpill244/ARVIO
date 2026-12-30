package com.arflix.tv.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.arflix.tv.data.repository.PlaybackPriorityController
import com.arflix.tv.data.repository.simkl.SimklAuthManager
import com.arflix.tv.data.repository.simkl.SimklSyncService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Background worker for syncing Simkl watched state, watchlist, and Continue Watching.
 * Defers immediately while video playback is active to prioritize playback.
 */
class SimklSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SimklSyncWorkerEntryPoint {
        fun simklAuthManager(): SimklAuthManager
        fun simklSyncService(): SimklSyncService
        fun playbackPriorityController(): PlaybackPriorityController
    }

    private val deps: SimklSyncWorkerEntryPoint by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext,
            SimklSyncWorkerEntryPoint::class.java
        )
    }

    companion object {
        const val TAG = "SimklSyncWorker"
        const val WORK_NAME = "simkl_sync_worker"
        const val WORK_NAME_ON_OPEN = "simkl_sync_on_open"
        const val SYNC_INTERVAL_HOURS = 6L
        const val INPUT_SYNC_MODE = "sync_mode"
        const val SYNC_MODE_FULL = "full"
        const val SYNC_MODE_INCREMENTAL = "incremental"
    }

    override suspend fun doWork(): Result {
        if (!deps.simklAuthManager().isConnected()) {
            return Result.success()
        }
        if (deps.playbackPriorityController().isPlaybackActiveNow) {
            return Result.success()
        }

        val syncMode = inputData.getString(INPUT_SYNC_MODE) ?: SYNC_MODE_INCREMENTAL
        return try {
            val ok = deps.simklSyncService().syncIfNeeded(force = syncMode == SYNC_MODE_FULL)
            if (ok) Result.success() else if (runAttemptCount < 3) Result.retry() else Result.failure()
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
