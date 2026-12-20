package app.vybra.tv

import app.vybra.tv.player.StallPolicy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StallPolicyTest {
    @Test fun `stall after eight seconds buffering or frozen`() {
        assertThat(StallPolicy.isStalled(7_999, 0)).isFalse()
        assertThat(StallPolicy.isStalled(8_000, 0)).isTrue()
        assertThat(StallPolicy.isStalled(0, 8_000)).isTrue()
    }
    @Test fun `third rebuffer within a minute triggers failover`() {
        val ts = mutableListOf<Long>()
        assertThat(StallPolicy.recordRebuffer(ts, 0)).isFalse()
        assertThat(StallPolicy.recordRebuffer(ts, 20_000)).isFalse()
        assertThat(StallPolicy.recordRebuffer(ts, 40_000)).isTrue()
    }
    @Test fun `old rebuffers expire`() {
        val ts = mutableListOf<Long>()
        StallPolicy.recordRebuffer(ts, 0)
        StallPolicy.recordRebuffer(ts, 10_000)
        assertThat(StallPolicy.recordRebuffer(ts, 100_000)).isFalse()
    }
}
