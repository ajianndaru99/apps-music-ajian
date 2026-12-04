package app.podium

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.podium.core.common.Clock
import app.podium.sources.api.QualityRequest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Monitors live network link conditions and recent stream stalls/failures so online playback
 * targets the highest bitrate by default on healthy Wi-Fi/4G/5G while automatically stepping down
 * to fast-loading lower bitrates when cellular/Wi-Fi signal degrades.
 */
class AdaptiveQualityMonitor(
    context: Context,
    private val clock: Clock = Clock.System,
) {
    private val appContext = context.applicationContext
    private val degradedCount = AtomicInteger(0)
    private val degradedUntilMs = AtomicLong(0L)

    /** Records a stream network timeout or stall; clears automatically once recovery window passes. */
    fun recordNetworkDegraded() {
        degradedCount.updateAndGet { (it + 1).coerceAtMost(MAX_DEGRADED_STEPS) }
        degradedUntilMs.set(clock.nowMillis() + DEGRADED_WINDOW_MS)
    }

    /** Resets failure backoff after a clean stream load or manual network change. */
    fun recordStreamHealthy() {
        degradedCount.set(0)
        degradedUntilMs.set(0L)
    }

    fun currentQuality(): QualityRequest {
        val now = clock.nowMillis()
        if (now > degradedUntilMs.get() && degradedCount.get() > 0) {
            degradedCount.set(0)
        }
        val snapshot = readNetworkSnapshot()
        return selectQualityForNetwork(
            isConnected = snapshot.isConnected,
            isWifiOrEthernet = snapshot.isWifiOrEthernet,
            downstreamKbps = snapshot.downstreamKbps,
            recentDegradedCount = degradedCount.get(),
        )
    }

    private data class NetworkSnapshot(
        val isConnected: Boolean,
        val isWifiOrEthernet: Boolean,
        val downstreamKbps: Int,
    )

    private fun readNetworkSnapshot(): NetworkSnapshot = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching NetworkSnapshot(isConnected = true, isWifiOrEthernet = true, downstreamKbps = 0)
        val network = cm.activeNetwork
            ?: return@runCatching NetworkSnapshot(isConnected = false, isWifiOrEthernet = false, downstreamKbps = 0)
        val caps = cm.getNetworkCapabilities(network)
            ?: return@runCatching NetworkSnapshot(isConnected = false, isWifiOrEthernet = false, downstreamKbps = 0)
        val connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val unmetered = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val downstream = runCatching { caps.linkDownstreamBandwidthKbps }.getOrDefault(0)
        NetworkSnapshot(isConnected = connected, isWifiOrEthernet = unmetered, downstreamKbps = downstream)
    }.getOrElse {
        NetworkSnapshot(isConnected = true, isWifiOrEthernet = true, downstreamKbps = 0)
    }

    companion object {
        private const val DEGRADED_WINDOW_MS = 90_000L
        private const val MAX_DEGRADED_STEPS = 2
        private const val HIGH_QUALITY_MIN_KBPS = 1_500
        private const val MEDIUM_QUALITY_MIN_KBPS = 400
    }
}

internal fun selectQualityForNetwork(
    isConnected: Boolean,
    isWifiOrEthernet: Boolean,
    downstreamKbps: Int,
    recentDegradedCount: Int,
): QualityRequest {
    if (!isConnected) return QualityRequest.Capped(64)
    if (recentDegradedCount >= 2) return QualityRequest.Capped(64)

    val signalQuality = when {
        // Healthy Wi-Fi/Ethernet (including unknown link speed 0) targets highest fidelity.
        isWifiOrEthernet && (downstreamKbps <= 0 || downstreamKbps >= 1_500) -> QualityRequest.Maximum
        // Strong 4G/5G cellular targets highest fidelity.
        downstreamKbps >= 1_500 -> QualityRequest.Maximum
        // Unknown cellular link capacity on older OEMs: keep balanced speed & quality unless degraded.
        downstreamKbps <= 0 -> QualityRequest.Maximum
        // Weak 3G / congested 4G.
        downstreamKbps >= 400 -> QualityRequest.Capped(96)
        // Very weak 2G / throttled connection.
        else -> QualityRequest.Capped(64)
    }

    if (recentDegradedCount == 1) {
        return when (signalQuality) {
            QualityRequest.Maximum -> QualityRequest.Capped(96)
            is QualityRequest.Capped -> QualityRequest.Capped(minOf(signalQuality.maxKbps, 64))
        }
    }
    return signalQuality
}
