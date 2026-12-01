package com.devotional.phynex.engine

import android.content.Context

data class BandwidthStrategyReport(
    val mode: TransferPolicyMode,
    val isIsolatedFromInternet: Boolean,
    val effectiveCapMbps: Double,
    val recommendedBufferBytes: Int,
    val explanation: String
)

class BandwidthController(private val ifDetector: NetworkInterfaceDetector) {

    @Volatile
    var mode: TransferPolicyMode = TransferPolicyMode.MAXIMUM_SPEED

    @Volatile
    var customInternetSafeCapMbps: Double = 12.0
        set(value) {
            field = value.coerceIn(1.0, 500.0)
        }

    private val paceLock = Any()
    private var windowStartNs: Long = System.nanoTime()
    private var windowBytes: Long = 0L

    fun getEffectiveStrategy(context: Context?, localIp: String?, transport: TransportType): BandwidthStrategyReport {
        val curMode = mode
        val isolated = transport == TransportType.WIFI_DIRECT ||
            transport == TransportType.PHONE_HOTSPOT ||
            ifDetector.isTransferIsolatedFromInternet(context, localIp)
        val cap = getEffectiveCapMbps(curMode, isolated, transport)
        val bufferSize = when (curMode) {
            TransferPolicyMode.MAXIMUM_SPEED -> ProtocolConstants.BUFFER_1_MB
            TransferPolicyMode.BALANCED -> if (isolated) ProtocolConstants.BUFFER_1_MB else ProtocolConstants.BUFFER_512_KB
            TransferPolicyMode.INTERNET_SAFE -> if (isolated) ProtocolConstants.BUFFER_512_KB else ProtocolConstants.BUFFER_256_KB
        }
        val msg = if (isolated) {
            "Dedicated interface (${transport.wireName}) isolated from active internet interface."
        } else {
            when (curMode) {
                TransferPolicyMode.MAXIMUM_SPEED -> "Shared interface: Maximum Speed mode."
                TransferPolicyMode.BALANCED -> "Shared interface: Balanced pacing (~${cap.toInt()} Mbps soft cap)."
                TransferPolicyMode.INTERNET_SAFE -> "Shared interface: Internet-Safe pacing (~${String.format("%.1f", cap)} Mbps cap). Note: shared Wi-Fi radio airtime cannot guarantee zero internet impact."
            }
        }
        return BandwidthStrategyReport(curMode, isolated, cap, bufferSize, msg)
    }

    fun getEffectiveCapMbps(mode: TransferPolicyMode, isolated: Boolean, transport: TransportType): Double {
        if (isolated || mode == TransferPolicyMode.MAXIMUM_SPEED) return 0.0
        return when (mode) {
            TransferPolicyMode.BALANCED -> if (transport == TransportType.ETHERNET) 350.0 else 80.0
            TransferPolicyMode.INTERNET_SAFE -> customInternetSafeCapMbps
            TransferPolicyMode.MAXIMUM_SPEED -> 0.0
        }
    }

    fun throttleIfNeeded(context: Context?, bytesJustProcessed: Int, localIp: String?, transport: TransportType) {
        val curMode = mode
        if (curMode == TransferPolicyMode.MAXIMUM_SPEED) return
        if (transport == TransportType.WIFI_DIRECT ||
            transport == TransportType.PHONE_HOTSPOT ||
            ifDetector.isTransferIsolatedFromInternet(context, localIp)
        ) {
            return
        }

        val capMbps = getEffectiveCapMbps(curMode, false, transport)
        if (capMbps <= 0.0) return

        val maxBytesPerSec = capMbps * 1_000_000.0 / 8.0
        var sleepMs = 0L

        synchronized(paceLock) {
            val now = System.nanoTime()
            val elapsedSec = (now - windowStartNs) / 1_000_000_000.0
            if (elapsedSec >= 0.25) {
                windowStartNs = now
                windowBytes = bytesJustProcessed.toLong()
                return
            }
            windowBytes += bytesJustProcessed
            val expectedSec = windowBytes / maxBytesPerSec
            if (expectedSec > elapsedSec) {
                sleepMs = ((expectedSec - elapsedSec) * 1000.0).toLong().coerceIn(1L, 200L)
            }
        }

        if (sleepMs > 0L) {
            try {
                Thread.sleep(sleepMs)
            } catch (_: InterruptedException) {
            }
        }
    }
}
