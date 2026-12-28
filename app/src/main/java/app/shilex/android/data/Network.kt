package app.shilex.android.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

enum class NetworkQuality {
    Good,
    Poor,
    Offline,
}

data class NetworkStatus(
    val quality: NetworkQuality,
    val downstreamKbps: Int = 0,
    val upstreamKbps: Int = 0,
    val validated: Boolean = true,
) {
    val isOffline: Boolean get() = quality == NetworkQuality.Offline
    val isPoorOrOffline: Boolean get() = quality != NetworkQuality.Good
}

/** Rate-limits subtle audio cues so poor/no-network alerts inform the user without spamming. */
class NetworkCueScheduler(
    private val autoCooldownMs: Long = AUTO_COOLDOWN_MS,
    private val userActionCooldownMs: Long = USER_ACTION_COOLDOWN_MS,
    private val minFlapGapMs: Long = MIN_FLAP_GAP_MS,
) {
    private var lastCueAtMs = 0L
    private var lastSignaledQuality: NetworkQuality? = null

    @Synchronized
    fun shouldPlay(quality: NetworkQuality, nowMs: Long, fromUserAction: Boolean = false): Boolean {
        if (quality == NetworkQuality.Good) {
            lastSignaledQuality = NetworkQuality.Good
            return false
        }
        val elapsed = if (lastCueAtMs == 0L) Long.MAX_VALUE else (nowMs - lastCueAtMs).coerceAtLeast(0L)
        if (lastSignaledQuality != quality) {
            if (elapsed < minFlapGapMs) return false
            lastSignaledQuality = quality
            lastCueAtMs = nowMs
            return true
        }
        val cooldown = if (fromUserAction) userActionCooldownMs else autoCooldownMs
        if (elapsed >= cooldown) {
            lastCueAtMs = nowMs
            return true
        }
        return false
    }

    @Synchronized
    fun reset() {
        lastCueAtMs = 0L
        lastSignaledQuality = null
    }

    companion object {
        const val AUTO_COOLDOWN_MS = 18_000L
        const val USER_ACTION_COOLDOWN_MS = 5_000L
        const val MIN_FLAP_GAP_MS = 1_500L
    }
}

/**
 * Synchronized tracker for default network transitions. Prevents false reconnect storms caused
 * by repeated capability ticks, non-active network drops, or dual-SIM/Wi-Fi roaming races.
 */
class NetworkSwitchTracker(initialNetworkId: String? = null) {
    private var currentId: String? = initialNetworkId

    @Synchronized
    fun onAvailable(networkId: String): Boolean {
        val prev = currentId
        currentId = networkId
        return prev != null && prev != networkId
    }

    @Synchronized
    fun onCapabilitiesChanged(networkId: String): Boolean {
        val prev = currentId
        currentId = networkId
        return prev != null && prev != networkId
    }

    /** Returns true only when the lost network was the currently tracked active network. */
    @Synchronized
    fun onLost(networkId: String): Boolean {
        val matchesActive = currentId == null || currentId == networkId
        if (currentId == networkId) currentId = null
        return matchesActive
    }
}

/** Inspects live network reachability and link quality for Gemini and web features. */
object Network {
    private const val POOR_DOWNSTREAM_KBPS = 250
    private const val POOR_UPSTREAM_KBPS = 90

    fun classify(
        hasInternet: Boolean,
        validated: Boolean,
        notSuspended: Boolean = true,
        downstreamKbps: Int = 0,
        upstreamKbps: Int = 0,
    ): NetworkQuality = when {
        !hasInternet || !notSuspended -> NetworkQuality.Offline
        !validated -> NetworkQuality.Poor
        downstreamKbps in 1..POOR_DOWNSTREAM_KBPS || upstreamKbps in 1..POOR_UPSTREAM_KBPS -> NetworkQuality.Poor
        else -> NetworkQuality.Good
    }

    fun assess(context: Context): NetworkStatus = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
            ?: return NetworkStatus(NetworkQuality.Good)
        val active = cm.activeNetwork
            ?: return NetworkStatus(NetworkQuality.Offline, validated = false)
        val caps = cm.getNetworkCapabilities(active)
            ?: return NetworkStatus(NetworkQuality.Offline, validated = false)
        statusFromCapabilities(caps)
    }.getOrDefault(NetworkStatus(NetworkQuality.Good))

    fun statusFromCapabilities(caps: NetworkCapabilities): NetworkStatus {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val notSuspended = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        } else {
            true
        }
        val down = caps.linkDownstreamBandwidthKbps.coerceAtLeast(0)
        val up = caps.linkUpstreamBandwidthKbps.coerceAtLeast(0)
        return NetworkStatus(
            quality = classify(
                hasInternet = hasInternet,
                validated = validated,
                notSuspended = notSuspended,
                downstreamKbps = down,
                upstreamKbps = up,
            ),
            downstreamKbps = down,
            upstreamKbps = up,
            validated = validated,
        )
    }

    fun online(context: Context): Boolean = !assess(context).isOffline

    fun isPoorOrOffline(context: Context): Boolean = assess(context).isPoorOrOffline

    /**
     * Watches default network transitions so active sessions notice drops and recoveries
     * immediately without polling. Returns a cleanup lambda.
     */
    fun watch(context: Context, onChanged: (NetworkStatus) -> Unit): () -> Unit =
        watchDefaultNetwork(context) { status, _ -> onChanged(status) }

    /**
     * Same as [watch], and also passes `networkSwitched = true` when the active default
     * transport changes (e.g. Wi-Fi ↔ 4G/5G handover), letting live WebSockets reconnect cleanly.
     */
    fun watchDefaultNetwork(
        context: Context,
        onChanged: (NetworkStatus, networkSwitched: Boolean) -> Unit,
    ): () -> Unit {
        val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
            ?: return {}
        val tracker = NetworkSwitchTracker(runCatching { cm.activeNetwork?.toString() }.getOrNull())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                val switched = tracker.onAvailable(network.toString())
                onChanged(assess(context), switched)
            }

            override fun onLost(network: android.net.Network) {
                // Ignore drops from secondary/already-replaced networks during Wi-Fi <-> cellular handovers.
                if (!tracker.onLost(network.toString())) return
                onChanged(assess(context), false)
            }

            override fun onCapabilitiesChanged(network: android.net.Network, caps: NetworkCapabilities) {
                val switched = tracker.onCapabilitiesChanged(network.toString())
                onChanged(statusFromCapabilities(caps), switched)
            }
        }
        val registered = runCatching {
            cm.registerDefaultNetworkCallback(callback)
        }.isSuccess
        if (!registered) return {}
        return {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }

    /** Said when a request needs Gemini and there is no internet. */
    const val OFFLINE_REPLY =
        "There's no internet, so I can only do phone things now: the time, torch, volume, music, alarms and timers."
}
