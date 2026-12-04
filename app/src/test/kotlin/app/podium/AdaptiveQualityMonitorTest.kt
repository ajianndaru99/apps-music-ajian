package app.podium

import app.podium.sources.api.QualityRequest
import org.junit.Test
import kotlin.test.assertEquals

class AdaptiveQualityMonitorTest {

    @Test
    fun `targets maximum quality on healthy wifi or fast mobile data`() {
        assertEquals(
            QualityRequest.Maximum,
            selectQualityForNetwork(isConnected = true, isWifiOrEthernet = true, downstreamKbps = 25_000, recentDegradedCount = 0),
        )
        assertEquals(
            QualityRequest.Maximum,
            selectQualityForNetwork(isConnected = true, isWifiOrEthernet = false, downstreamKbps = 5_000, recentDegradedCount = 0),
        )
    }

    @Test
    fun `caps bitrate proportionally when signal bandwidth drops or stalls happen`() {
        assertEquals(
            QualityRequest.Capped(96),
            selectQualityForNetwork(isConnected = true, isWifiOrEthernet = false, downstreamKbps = 800, recentDegradedCount = 0),
        )
        assertEquals(
            QualityRequest.Capped(64),
            selectQualityForNetwork(isConnected = true, isWifiOrEthernet = false, downstreamKbps = 250, recentDegradedCount = 0),
        )
        assertEquals(
            QualityRequest.Capped(96),
            selectQualityForNetwork(isConnected = true, isWifiOrEthernet = true, downstreamKbps = 10_000, recentDegradedCount = 1),
        )
        assertEquals(
            QualityRequest.Capped(64),
            selectQualityForNetwork(isConnected = true, isWifiOrEthernet = true, downstreamKbps = 10_000, recentDegradedCount = 2),
        )
    }
}
