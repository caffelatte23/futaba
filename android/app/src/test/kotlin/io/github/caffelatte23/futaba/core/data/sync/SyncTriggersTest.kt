package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncTriggersTest {
    private class Rig(
        scope: TestScope,
        var pending: Boolean = false,
    ) {
        val writes = MutableSharedFlow<Unit>()
        val foreground = MutableStateFlow(false)
        val online = MutableStateFlow(true)
        var requests = 0
        var scheduled = 0

        init {
            SyncTriggers(
                scope = scope.backgroundScope,
                writes = writes,
                foreground = foreground,
                online = online,
                hasPending = { pending },
                request = { requests++ },
                scheduleWork = { scheduled++ },
            ).start()
            scope.runCurrent()
        }
    }

    @Test
    fun burstOfWritesSendsOnce() =
        runTest {
            val rig = Rig(this)
            repeat(5) {
                rig.writes.emit(Unit)
                advanceTimeBy(300)
            }
            assertThat(rig.requests).isEqualTo(0)
            advanceTimeBy(1_001)
            assertThat(rig.requests).isEqualTo(1)
        }

    @Test
    fun foregroundTriggersSync() =
        runTest {
            val rig = Rig(this)
            rig.foreground.value = true
            runCurrent()
            assertThat(rig.requests).isEqualTo(1)
        }

    @Test
    fun reconnectTriggersSync() =
        runTest {
            val rig = Rig(this)
            rig.online.value = false
            runCurrent()
            val before = rig.requests
            rig.online.value = true
            runCurrent()
            assertThat(rig.requests).isEqualTo(before + 1)
        }

    @Test
    fun leavingWithEmptyOutboxSchedulesNothing() =
        runTest {
            val rig = Rig(this)
            rig.foreground.value = true
            runCurrent()
            rig.foreground.value = false
            runCurrent()
            assertThat(rig.scheduled).isEqualTo(0)
            rig.pending = true
            rig.foreground.value = true
            runCurrent()
            rig.foreground.value = false
            runCurrent()
            assertThat(rig.scheduled).isEqualTo(1)
        }

    @Test
    fun nothingRunsWithoutATrigger() =
        runTest {
            val rig = Rig(this)
            assertThat(rig.requests).isEqualTo(0)
            advanceTimeBy(24 * 60 * 60 * 1_000L)
            advanceUntilIdle()
            assertThat(rig.requests).isEqualTo(0)
            assertThat(rig.scheduled).isEqualTo(0)
        }

    @Test
    fun startingInBackgroundWithPendingSchedulesNothing() =
        runTest {
            val rig = Rig(this, pending = true)
            assertThat(rig.scheduled).isEqualTo(0)
            assertThat(rig.requests).isEqualTo(0)
        }
}
