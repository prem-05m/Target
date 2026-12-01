package com.devotional.phynex.engine

import com.devotional.phynex.ChatActivity.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HybridEngineTest {

    @Test
    fun deviceRegistryPreservesMultipleRoutesAndSelectsHighestPriority() {
        val reg = DeviceRegistry()
        reg.upsertPeerAndRoute(
            deviceId = "PC-001",
            deviceName = "Workstation",
            deviceType = DeviceType.PC,
            remoteIp = "192.168.1.35",
            localInterfaceIp = "192.168.1.10",
            transport = TransportType.SAME_WIFI_LAN,
            receivingFiles = true
        )
        reg.upsertPeerAndRoute(
            deviceId = "PC-001",
            deviceName = "Workstation",
            deviceType = DeviceType.PC,
            remoteIp = "192.168.1.20",
            localInterfaceIp = "192.168.1.5",
            transport = TransportType.ETHERNET,
            receivingFiles = true
        )
        reg.upsertPeerAndRoute(
            deviceId = "PC-001",
            deviceName = "Workstation",
            deviceType = DeviceType.PC,
            remoteIp = "192.168.49.1",
            localInterfaceIp = "192.168.49.12",
            transport = TransportType.WIFI_DIRECT,
            receivingFiles = true
        )

        val routes = reg.getRoutesForDevice("PC-001")
        assertEquals(3, routes.size)
        assertEquals("192.168.1.20", reg.getBestRoute("PC-001")?.ipAddress)
        assertEquals(TransportType.ETHERNET, reg.getBestRoute("PC-001")?.transport)
    }

    @Test
    fun routeFailoverPromotesSecondaryWhenPrimaryFails() {
        val reg = DeviceRegistry()
        reg.upsertPeerAndRoute("PC-002", "PC2", DeviceType.PC, "10.0.0.2", "10.0.0.1", TransportType.ETHERNET, true)
        reg.upsertPeerAndRoute("PC-002", "PC2", DeviceType.PC, "192.168.1.50", "192.168.1.10", TransportType.SAME_WIFI_LAN, true)

        reg.updateRouteProbeResult("PC-002", "10.0.0.2", reachable = false, latencyMs = Double.MAX_VALUE)
        reg.updateRouteProbeResult("PC-002", "192.168.1.50", reachable = true, latencyMs = 2.5)

        val best = reg.getBestRoute("PC-002")
        assertNotNull(best)
        assertEquals("192.168.1.50", best?.ipAddress)
    }

    @Test
    fun pathTraversalIsRejectedAndValidRelativePathsPreserved() {
        val root = Files.createTempDirectory("target_sec_test").toFile()
        try {
            val valid = SecurityManager.resolveSafeSubPath(root, "Photos/2026/img.jpg", "img.jpg")
            assertTrue(valid.canonicalPath.startsWith(root.canonicalPath))
            assertTrue(valid.path.endsWith("Photos${File.separator}2026${File.separator}img.jpg"))

            val sanitized = SecurityManager.resolveSafeSubPath(root, "../../evil/secret.txt", "secret.txt")
            assertTrue(sanitized.canonicalPath.startsWith(root.canonicalPath))
            assertFalse(sanitized.path.contains(".."))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sha256AndPartialSha256MatchExpectedValues() {
        val tmp = Files.createTempFile("target_sha", ".bin").toFile()
        try {
            val bytes = ByteArray(1024 * 64) { (it % 251).toByte() }
            tmp.writeBytes(bytes)
            val full1 = SecurityManager.computeFileSha256(tmp)
            val full2 = SecurityManager.computePartialSha256(tmp, bytes.size.toLong())
            assertEquals(full1, full2)
            assertEquals(64, full1.length)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun transportWireNamesMatchCSharpEnum() {
        assertEquals(TransportType.ETHERNET, TransportType.fromWire("Ethernet"))
        assertEquals(TransportType.WIFI_DIRECT, TransportType.fromWire("WifiDirect"))
        assertEquals(TransportType.SAME_WIFI_LAN, TransportType.fromWire("SameWifiLan"))
        assertEquals(TransportType.PHONE_HOTSPOT, TransportType.fromWire("PhoneHotspot"))
        assertEquals(TransportType.USB_RNDIS, TransportType.fromWire("UsbRndis"))
    }

    @Test
    fun bandwidthControllerCapsRespectIsolationAndModes() {
        val bc = BandwidthController(NetworkInterfaceDetector())
        assertEquals(0.0, bc.getEffectiveCapMbps(TransferPolicyMode.MAXIMUM_SPEED, isolated = false, TransportType.SAME_WIFI_LAN), 0.01)
        assertEquals(0.0, bc.getEffectiveCapMbps(TransferPolicyMode.INTERNET_SAFE, isolated = true, TransportType.WIFI_DIRECT), 0.01)
        assertEquals(80.0, bc.getEffectiveCapMbps(TransferPolicyMode.BALANCED, isolated = false, TransportType.SAME_WIFI_LAN), 0.01)
        bc.customInternetSafeCapMbps = 15.0
        assertEquals(15.0, bc.getEffectiveCapMbps(TransferPolicyMode.INTERNET_SAFE, isolated = false, TransportType.SAME_WIFI_LAN), 0.01)
    }

    @Test
    fun tailscaleIpDetectionHandlesCgnatRangeProperly() {
        assertTrue(NetworkInterfaceDetector.isTailscaleIp("100.102.57.97"))
        assertTrue(NetworkInterfaceDetector.isTailscaleIp("100.64.0.1"))
        assertTrue(NetworkInterfaceDetector.isTailscaleIp("100.127.255.254"))
        assertFalse(NetworkInterfaceDetector.isTailscaleIp("100.63.255.254"))
        assertFalse(NetworkInterfaceDetector.isTailscaleIp("100.128.0.1"))
        assertFalse(NetworkInterfaceDetector.isTailscaleIp("192.168.1.25"))
        assertFalse(NetworkInterfaceDetector.isTailscaleIp(""))
        assertFalse(NetworkInterfaceDetector.isTailscaleIp(null))
    }

    @Test
    fun subnetMaskWorksAcrossOemHotspots() {
        assertTrue(NetworkInterfaceDetector.isInSameSubnet("192.168.43.1", "192.168.43.88", 24))
        assertTrue(NetworkInterfaceDetector.isInSameSubnet("192.168.107.129", "192.168.107.200", 25))
        assertFalse(NetworkInterfaceDetector.isInSameSubnet("192.168.107.129", "192.168.107.50", 25))
        assertFalse(NetworkInterfaceDetector.isInSameSubnet("192.168.1.50", "192.168.43.1", 24))
    }
}
