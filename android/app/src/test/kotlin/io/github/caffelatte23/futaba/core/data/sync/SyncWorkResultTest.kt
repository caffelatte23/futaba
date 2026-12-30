package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SyncWorkResultTest {
    @Test
    fun sentEverythingIsDone() =
        assertThat(syncWorkResult(ok = true, signedIn = true, stopped = false)).isEqualTo(SyncWorkResult.Done)

    @Test
    fun noSessionIsDone() =
        assertThat(syncWorkResult(ok = false, signedIn = false, stopped = false)).isEqualTo(SyncWorkResult.Done)

    @Test
    fun permanentErrorIsDone() =
        assertThat(syncWorkResult(ok = false, signedIn = true, stopped = true)).isEqualTo(SyncWorkResult.Done)

    @Test
    fun temporaryFailureRetries() =
        assertThat(syncWorkResult(ok = false, signedIn = true, stopped = false)).isEqualTo(SyncWorkResult.Retry)
}
