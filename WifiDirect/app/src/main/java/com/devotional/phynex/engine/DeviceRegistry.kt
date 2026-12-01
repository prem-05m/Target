package com.devotional.phynex.engine

import com.devotional.phynex.ChatActivity.DeviceType
import com.devotional.phynex.ChatActivity.PeerDevice
import java.util.concurrent.CopyOnWriteArraySet

class DeviceRegistry {

    private val lock = Any()
    private val devices = LinkedHashMap<String, PeerDevice>()
    private val routesByDevice = LinkedHashMap<String, LinkedHashMap<String, PeerRoute>>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun upsertPeerAndRoute(
        deviceId: String,
        deviceName: String,
        deviceType: DeviceType,
        remoteIp: String,
        localInterfaceIp: String,
        transport: TransportType,
        receivingFiles: Boolean,
        filePort: Int = ProtocolConstants.FILE_PORT,
        advertisedRoutes: List<RouteAdvertiseEntry> = emptyList()
    ): PeerDevice {
        val now = System.currentTimeMillis()
        val result: PeerDevice
        synchronized(lock) {
            val existing = devices[deviceId]
            if (remoteIp.isNotBlank()) {
                upsertRouteLocked(deviceId, remoteIp, localInterfaceIp, transport, filePort, now, reachable = true)
            }
            for (adv in advertisedRoutes) {
                if (adv.ipAddress.isBlank()) continue
                upsertRouteLocked(
                    deviceId = deviceId,
                    ip = adv.ipAddress,
                    localIp = localInterfaceIp,
                    transport = TransportType.fromWire(adv.transport),
                    port = filePort,
                    seenMs = now,
                    reachable = adv.ipAddress == remoteIp
                )
            }

            val best = pickBestRouteLocked(deviceId)
            val bestIp = best?.ipAddress ?: remoteIp
            val hasWifiDirectRoute = routesByDevice[deviceId]?.values?.any {
                it.transport == TransportType.WIFI_DIRECT || it.ipAddress.startsWith("192.168.49.")
            } == true

            result = if (existing == null) {
                PeerDevice(
                    deviceId = deviceId,
                    deviceName = deviceName.ifBlank { bestIp },
                    deviceType = deviceType,
                    ipAddress = bestIp,
                    isOnline = true,
                    isWifiDirect = hasWifiDirectRoute,
                    receivingFiles = if (deviceType == DeviceType.PC) true else receivingFiles,
                    lastSeenMs = now
                )
            } else {
                existing.copy(
                    deviceName = deviceName.ifBlank { existing.deviceName },
                    deviceType = deviceType,
                    ipAddress = bestIp.ifBlank { existing.ipAddress },
                    isOnline = true,
                    isWifiDirect = existing.isWifiDirect || hasWifiDirectRoute,
                    receivingFiles = if (deviceType == DeviceType.PC) true else (receivingFiles || existing.receivingFiles),
                    lastSeenMs = maxOf(existing.lastSeenMs, now)
                )
            }
            devices[deviceId] = result
        }
        notifyChanged()
        return result
    }

    fun updateRouteProbeResult(
        deviceId: String,
        ipAddress: String,
        reachable: Boolean,
        latencyMs: Double,
        estimatedMbps: Double = 0.0,
        localIp: String? = null,
        transport: TransportType? = null
    ) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val map = routesByDevice[deviceId] ?: return
            val existing = map[ipAddress] ?: return
            map[ipAddress] = existing.copy(
                lastProbedMs = now,
                isReachable = reachable,
                localInterfaceIp = if (!localIp.isNullOrBlank()) localIp else existing.localInterfaceIp,
                transport = transport ?: existing.transport,
                latencyMs = if (reachable) latencyMs else existing.latencyMs,
                estimatedThroughputMbps = if (estimatedMbps > 0.0) estimatedMbps else existing.estimatedThroughputMbps,
                failureCount = if (reachable) 0 else existing.failureCount + 1,
                consecutiveSuccesses = if (reachable) existing.consecutiveSuccesses + 1 else 0,
                lastSeenMs = if (reachable) now else existing.lastSeenMs
            )
            val best = pickBestRouteLocked(deviceId)
            val peer = devices[deviceId]
            if (best != null && peer != null) {
                devices[deviceId] = peer.copy(ipAddress = best.ipAddress)
            }
        }
        notifyChanged()
    }

    fun getRoutesForDevice(deviceId: String): List<PeerRoute> {
        synchronized(lock) {
            val map = routesByDevice[deviceId] ?: return emptyList()
            return map.values.sortedBy { scoreRoute(it) }
        }
    }

    fun getBestRoute(deviceId: String): PeerRoute? {
        synchronized(lock) {
            return pickBestRouteLocked(deviceId)
        }
    }

    fun getAllPeersSnapshot(): List<PeerDevice> {
        synchronized(lock) {
            return devices.values.toList()
        }
    }

    fun markStaleOffline(deviceTimeoutMs: Long, routeTimeoutMs: Long): Boolean {
        val now = System.currentTimeMillis()
        var changed = false
        synchronized(lock) {
            for ((id, p) in devices) {
                if (p.isOnline && now - p.lastSeenMs > deviceTimeoutMs) {
                    devices[id] = p.copy(isOnline = false, receivingFiles = false)
                    changed = true
                }
            }
            for ((_, routeMap) in routesByDevice) {
                for ((ip, r) in routeMap) {
                    if (r.isReachable && now - r.lastSeenMs > routeTimeoutMs) {
                        routeMap[ip] = r.copy(isReachable = false)
                        changed = true
                    }
                }
            }
        }
        if (changed) notifyChanged()
        return changed
    }

    private fun upsertRouteLocked(
        deviceId: String,
        ip: String,
        localIp: String,
        transport: TransportType,
        port: Int,
        seenMs: Long,
        reachable: Boolean
    ) {
        val map = routesByDevice.getOrPut(deviceId) { LinkedHashMap() }
        val existing = map[ip]
        map[ip] = if (existing == null) {
            PeerRoute(
                deviceId = deviceId,
                ipAddress = ip,
                localInterfaceIp = localIp,
                transport = transport,
                port = port,
                isReachable = reachable,
                lastSeenMs = seenMs
            )
        } else {
            existing.copy(
                localInterfaceIp = localIp.ifBlank { existing.localInterfaceIp },
                transport = if (transport != TransportType.UNKNOWN) transport else existing.transport,
                port = port,
                isReachable = reachable || existing.isReachable,
                lastSeenMs = maxOf(existing.lastSeenMs, seenMs)
            )
        }
    }

    private fun pickBestRouteLocked(deviceId: String): PeerRoute? {
        val map = routesByDevice[deviceId] ?: return null
        return map.values.minWithOrNull(
            compareBy<PeerRoute> { if (it.isReachable) 0 else 1 }
                .thenBy { scoreRoute(it) }
        )
    }

    private fun scoreRoute(r: PeerRoute): Double {
        val base = r.priority * 100.0
        val latencyPenalty = if (r.latencyMs < 10_000.0) minOf(r.latencyMs, 200.0) * 0.5 else 50.0
        val failurePenalty = r.failureCount * 150.0
        val stabilityBonus = minOf(r.consecutiveSuccesses, 10) * 2.0
        return base + latencyPenalty + failurePenalty - stabilityBonus
    }

    private fun notifyChanged() {
        for (l in listeners) l()
    }
}
