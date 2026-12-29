package com.arflix.tv.data.repository

import com.arflix.tv.data.api.SupabaseApi
import com.arflix.tv.data.model.MediaType
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import javax.inject.Provider

class WatchHistorySnapshotTest {

    private fun createRepository(profileId: String = "profile-1"): WatchHistoryRepository {
        val profileManager = mockk<ProfileManager>()
        every { profileManager.getProfileIdSync() } returns profileId
        return WatchHistoryRepository(
            authRepositoryProvider = Provider { mockk<AuthRepository>(relaxed = true) },
            supabaseApi = mockk<SupabaseApi>(relaxed = true),
            profileManager = profileManager,
            realtimeSyncManagerProvider = Provider { mockk<RealtimeSyncManager>(relaxed = true) }
        )
    }

    @Test
    fun olderSessionDisposeCannotOverwriteNewerNextEpisodeSession() {
        val repo = createRepository()
        val s1e5Session = repo.allocatePlaybackSessionId()
        val s2e4Session = repo.allocatePlaybackSessionId()

        repo.recordLocalPlaybackSnapshot(
            RecentPlaybackSnapshot(
                sessionId = s2e4Session,
                mediaType = MediaType.TV,
                tmdbId = 100,
                season = 2,
                episode = 4,
                positionMs = 120_000L,
                durationMs = 2_400_000L,
                progressPercent = 5,
                isWatched = false,
                updatedAtMs = 2000L
            )
        )

        // Late onDispose from S1E5 arrives with a later wall-clock timestamp
        repo.recordLocalPlaybackSnapshot(
            RecentPlaybackSnapshot(
                sessionId = s1e5Session,
                mediaType = MediaType.TV,
                tmdbId = 100,
                season = 1,
                episode = 5,
                positionMs = 2_000_000L,
                durationMs = 2_400_000L,
                progressPercent = 83,
                isWatched = false,
                updatedAtMs = 5000L
            )
        )

        val latest = repo.peekRecentPlaybackSnapshot(MediaType.TV, 100)
        assertThat(latest).isNotNull()
        assertThat(latest?.season).isEqualTo(2)
        assertThat(latest?.episode).isEqualTo(4)
        assertThat(latest?.positionMs).isEqualTo(120_000L)
    }

    @Test
    fun sameSessionUpdatesPositionAndWatchedState() {
        val repo = createRepository()
        val sessionId = repo.allocatePlaybackSessionId()

        repo.recordLocalPlaybackSnapshot(
            RecentPlaybackSnapshot(
                sessionId = sessionId,
                mediaType = MediaType.TV,
                tmdbId = 42,
                season = 1,
                episode = 5,
                positionMs = 30_000L,
                durationMs = 1_800_000L,
                progressPercent = 1,
                isWatched = false,
                updatedAtMs = 1000L
            )
        )

        repo.recordLocalPlaybackSnapshot(
            RecentPlaybackSnapshot(
                sessionId = sessionId,
                mediaType = MediaType.TV,
                tmdbId = 42,
                season = 1,
                episode = 5,
                positionMs = 1_750_000L,
                durationMs = 1_800_000L,
                progressPercent = 97,
                isWatched = true,
                nextSeason = 2,
                nextEpisode = 1,
                updatedAtMs = 2000L
            )
        )

        val latest = repo.peekRecentPlaybackSnapshot(MediaType.TV, 42)
        assertThat(latest?.isWatched).isTrue()
        assertThat(latest?.nextSeason).isEqualTo(2)
        assertThat(latest?.nextEpisode).isEqualTo(1)
    }

    @Test
    fun clearProfileCachesRemovesSnapshots() {
        val repo = createRepository()
        repo.recordLocalPlaybackSnapshot(
            RecentPlaybackSnapshot(
                sessionId = repo.allocatePlaybackSessionId(),
                mediaType = MediaType.MOVIE,
                tmdbId = 777,
                positionMs = 90_000L,
                durationMs = 7_200_000L,
                progressPercent = 1,
                isWatched = false
            )
        )
        assertThat(repo.peekRecentPlaybackSnapshot(MediaType.MOVIE, 777)).isNotNull()

        repo.clearProfileCaches()
        assertThat(repo.peekRecentPlaybackSnapshot(MediaType.MOVIE, 777)).isNull()
    }
}
