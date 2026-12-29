package com.arflix.tv.data.repository

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PlaybackPriorityControllerTest {

    @Test
    fun overlappingPlaybackSessionsStayActiveUntilAllEnd() {
        val controller = PlaybackPriorityController()

        controller.setPlaybackActive("live_tv_screen", true)
        assertThat(controller.isPlaybackActiveNow).isTrue()
        assertThat(controller.isPlaybackActive.value).isTrue()

        controller.setPlaybackActive("player_screen", true)
        assertThat(controller.isPlaybackActiveNow).isTrue()

        controller.setPlaybackActive("live_tv_screen", false)
        assertThat(controller.isPlaybackActiveNow).isTrue()
        assertThat(controller.isPlaybackActive.value).isTrue()

        // Duplicate deactivation is idempotent
        controller.setPlaybackActive("live_tv_screen", false)
        assertThat(controller.isPlaybackActiveNow).isTrue()

        controller.setPlaybackActive("player_screen", false)
        assertThat(controller.isPlaybackActiveNow).isFalse()
        assertThat(controller.isPlaybackActive.value).isFalse()
    }

    @Test
    fun startingPlaybackCancelsAllRegisteredBackgroundActionsOnce() {
        val controller = PlaybackPriorityController()
        val firstCancelled = AtomicInteger(0)
        val secondCancelled = AtomicInteger(0)
        val unregisteredCancelled = AtomicInteger(0)

        controller.registerCancelAction { firstCancelled.incrementAndGet() }
        controller.registerCancelAction { secondCancelled.incrementAndGet() }
        val unregister = controller.registerCancelAction { unregisteredCancelled.incrementAndGet() }
        unregister()

        controller.setPlaybackActive("player_screen", true)
        assertThat(firstCancelled.get()).isEqualTo(1)
        assertThat(secondCancelled.get()).isEqualTo(1)
        assertThat(unregisteredCancelled.get()).isEqualTo(0)

        // Adding another active session should not re-fire already cancelled actions
        controller.setPlaybackActive("tv_screen", true)
        assertThat(firstCancelled.get()).isEqualTo(1)
        assertThat(secondCancelled.get()).isEqualTo(1)
    }

    @Test
    fun registeringCancelActionWhilePlaybackActiveCancelsImmediately() {
        val controller = PlaybackPriorityController()
        controller.setPlaybackActive("player_screen", true)

        val cancelled = AtomicInteger(0)
        controller.registerCancelAction { cancelled.incrementAndGet() }

        assertThat(cancelled.get()).isEqualTo(1)
    }

    @Test
    fun ensurePlaybackIdleThrowsCancellationExceptionDuringPlayback() {
        val controller = PlaybackPriorityController()
        controller.ensurePlaybackIdle()

        controller.setPlaybackActive("live_tv_screen", true)
        try {
            controller.ensurePlaybackIdle("blocked")
            fail("Expected CancellationException when playback is active")
        } catch (expected: CancellationException) {
            assertThat(expected.message).isEqualTo("blocked")
        }
    }

    @Test
    fun awaitPlaybackIdleResumesWhenLastSessionEnds() = runBlocking {
        val controller = PlaybackPriorityController()
        controller.setPlaybackActive("player_screen", true)

        val waiter = async {
            controller.awaitPlaybackIdle()
            true
        }
        delay(30L)
        assertThat(waiter.isCompleted).isFalse()

        controller.setPlaybackActive("player_screen", false)
        assertThat(waiter.await()).isTrue()
    }
}
