package com.devotional.phynex.engine

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket

class RouteManager(
    private val ifDetector: NetworkInterfaceDetector,
    private val registry: DeviceRegistry
) {

    fun openBoundTcpSocket(
        context: Context?,
        targetIp: String,
        port: Int,
        timeoutMs: Int,
        preferredLocalIp: String? = null
    ): Socket {
        return ifDetector.openBoundTcpSocket(context, targetIp, port, timeoutMs, preferredLocalIp)
    }

    fun probePort(context: Context?, targetIp: String, port: Int = ProtocolConstants.FILE_PORT, timeoutMs: Int = 1100): Boolean {
        return try {
            openBoundTcpSocket(context, targetIp, port, timeoutMs).use { sock ->
                sock.soTimeout = timeoutMs
                if (port == ProtocolConstants.FILE_PORT) {
                    val out = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
                    out.write("PROBE\n")
                    out.flush()
                    val reply = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).readLine().orEmpty()
                    reply.trim().equals("READY", ignoreCase = true)
                } else {
                    true
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun selectBestReachableRoute(context: Context?, deviceId: String, port: Int = ProtocolConstants.FILE_PORT): PeerRoute? {
        val candidates = registry.getRoutesForDevice(deviceId)
        if (candidates.isEmpty()) return null

        for (c in candidates) {
            val localIf = ifDetector.findBestInterfaceForTarget(context, c.ipAddress)
            val t0 = System.nanoTime()
            val ok = probePort(context, c.ipAddress, port, 1200)
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            registry.updateRouteProbeResult(
                deviceId = deviceId,
                ipAddress = c.ipAddress,
                reachable = ok,
                latencyMs = if (ok) ms else Double.MAX_VALUE,
                localIp = localIf?.ipAddress,
                transport = localIf?.transport ?: c.transport
            )
        }
        return registry.getBestRoute(deviceId)
    }

    fun getOrderedFailoverRoutes(deviceId: String, primaryIp: String? = null): List<PeerRoute> {
        val routes = registry.getRoutesForDevice(deviceId)
        if (primaryIp.isNullOrBlank()) return routes
        val primary = routes.firstOrNull { it.ipAddress == primaryIp } ?: return routes
        return listOf(primary) + routes.filterNot { it.ipAddress == primaryIp }
    }
}
