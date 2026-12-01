package com.devotional.phynex.engine

import android.content.Context
import com.google.gson.reflect.TypeToken
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class SecurityManager(context: Context, localDeviceId: String) {

    private val securityDir = File(context.applicationContext.filesDir, "security").apply { mkdirs() }
    private val keyStoreFile = File(securityDir, "target_device_cert.p12")
    private val trustedPeersFile = File(securityDir, "trusted_peers.json")
    private val storePassword = "target-p2p-local-ks".toCharArray()
    private val keyAlias = "target_device"

    private val lock = Any()
    private val trustedPeers = LinkedHashMap<String, TrustedPeerRecord>()
    private val localKeyStore: KeyStore
    val localCertificate: X509Certificate
    val localFingerprintSha256: String

    init {
        localKeyStore = loadOrCreateKeyStore(localDeviceId)
        localCertificate = localKeyStore.getCertificate(keyAlias) as X509Certificate
        localFingerprintSha256 = computeCertFingerprint(localCertificate)
        loadTrustedPeers()
    }

    private fun loadOrCreateKeyStore(deviceId: String): KeyStore {
        val ks = KeyStore.getInstance("PKCS12")
        if (keyStoreFile.exists()) {
            try {
                FileInputStream(keyStoreFile).use { fis ->
                    ks.load(fis, storePassword)
                }
                val cert = ks.getCertificate(keyAlias) as? X509Certificate
                if (cert != null && cert.notAfter.after(Date(System.currentTimeMillis() + 30L * 86_400_000L))) {
                    return ks
                }
            } catch (_: Exception) {
            }
        }

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val pair = kpg.generateKeyPair()

        val notBefore = Date(System.currentTimeMillis() - 86_400_000L)
        val notAfter = Date(System.currentTimeMillis() + 10L * 365L * 86_400_000L)
        val certDer = SelfSignedX509Builder.build(
            subjectCn = "TARGET-${sanitizeFileName(deviceId)}",
            publicKeyEncoded = pair.public.encoded,
            privateKey = pair.private,
            notBefore = notBefore,
            notAfter = notAfter
        )
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        cert.verify(pair.public)

        ks.load(null, storePassword)
        ks.setKeyEntry(keyAlias, pair.private, storePassword, arrayOf(cert))
        FileOutputStream(keyStoreFile).use { fos ->
            ks.store(fos, storePassword)
        }
        return ks
    }

    fun getTrustedPeer(deviceId: String): TrustedPeerRecord? {
        if (deviceId.isBlank()) return null
        synchronized(lock) {
            return trustedPeers[deviceId]
        }
    }

    fun getAllTrustedPeers(): List<TrustedPeerRecord> {
        synchronized(lock) {
            return trustedPeers.values.toList()
        }
    }

    fun isPeerPaired(deviceId: String): Boolean {
        val rec = getTrustedPeer(deviceId) ?: return false
        return rec.requireTls && rec.fingerprintSha256.isNotBlank()
    }

    fun trustOrUpdatePeer(
        deviceId: String,
        deviceName: String,
        deviceType: String,
        fingerprintSha256: String,
        sharedSecretHex: String? = null
    ) {
        if (deviceId.isBlank()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val prev = trustedPeers[deviceId]
            trustedPeers[deviceId] = TrustedPeerRecord(
                deviceId = deviceId,
                deviceName = deviceName.ifBlank { prev?.deviceName.orEmpty() },
                deviceType = deviceType.ifBlank { prev?.deviceType ?: "PC" },
                fingerprintSha256 = fingerprintSha256.trim().lowercase().ifBlank { prev?.fingerprintSha256.orEmpty() },
                sharedSecretHex = sharedSecretHex?.trim()?.lowercase()?.ifBlank { prev?.sharedSecretHex.orEmpty() }
                    ?: prev?.sharedSecretHex.orEmpty(),
                requireTls = true,
                pairedAtUtcMs = prev?.pairedAtUtcMs ?: now,
                lastAuthenticatedUtcMs = now
            )
            saveTrustedPeersLocked()
        }
    }

    fun revokeTrustedPeer(deviceId: String) {
        synchronized(lock) {
            if (trustedPeers.remove(deviceId) != null) {
                saveTrustedPeersLocked()
            }
        }
    }

    fun upgradeClientSocketToTls(
        rawSocket: Socket,
        host: String,
        port: Int,
        expectedPeerDeviceId: String?,
        expectedFingerprint: String?,
        authTimeoutMs: Int = 5000
    ): SSLSocket {
        val pinned = expectedFingerprint?.trim()?.lowercase()?.ifBlank { null }
            ?: expectedPeerDeviceId?.let { getTrustedPeer(it)?.fingerprintSha256?.ifBlank { null } }

        val ctx = createSslContext(pinned)
        val sslSocket = ctx.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
        sslSocket.useClientMode = true
        sslSocket.soTimeout = authTimeoutMs
        sslSocket.startHandshake()

        if (!pinned.isNullOrBlank()) {
            val peerCerts = sslSocket.session.peerCertificates
            val serverCert = peerCerts.firstOrNull() as? X509Certificate
                ?: throw SecurityException("Peer presented no TLS certificate")
            val actualFp = computeCertFingerprint(serverCert)
            if (!constantTimeEquals(actualFp, pinned)) {
                sslSocket.close()
                throw SecurityException("Peer TLS fingerprint mismatch")
            }
        }
        return sslSocket
    }

    fun upgradeServerSocketToTls(
        rawSocket: Socket,
        claimedPeerDeviceId: String?,
        authTimeoutMs: Int = 5000
    ): SSLSocket {
        val trusted = claimedPeerDeviceId?.let { getTrustedPeer(it) }
        val pinned = trusted?.fingerprintSha256?.ifBlank { null }
        val ctx = createSslContext(pinned)
        val sslSocket = ctx.socketFactory.createSocket(
            rawSocket,
            rawSocket.inetAddress?.hostAddress ?: "peer",
            rawSocket.port,
            true
        ) as SSLSocket
        sslSocket.useClientMode = false
        sslSocket.needClientAuth = !pinned.isNullOrBlank()
        sslSocket.soTimeout = authTimeoutMs
        sslSocket.startHandshake()
        return sslSocket
    }

    private fun createSslContext(pinnedFingerprint: String?): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(localKeyStore, storePassword)

        val trustAllOrPinned = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (!pinnedFingerprint.isNullOrBlank()) {
                    val cert = chain?.firstOrNull() ?: throw SecurityException("Missing client cert")
                    if (!constantTimeEquals(computeCertFingerprint(cert), pinnedFingerprint)) {
                        throw SecurityException("Client cert fingerprint mismatch")
                    }
                }
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (!pinnedFingerprint.isNullOrBlank()) {
                    val cert = chain?.firstOrNull() ?: throw SecurityException("Missing server cert")
                    if (!constantTimeEquals(computeCertFingerprint(cert), pinnedFingerprint)) {
                        throw SecurityException("Server cert fingerprint mismatch")
                    }
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })

        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, trustAllOrPinned, SecureRandom())
        }
    }

    private fun loadTrustedPeers() {
        try {
            if (!trustedPeersFile.exists()) return
            val json = trustedPeersFile.readText(Charsets.UTF_8)
            val type = object : TypeToken<List<TrustedPeerRecord>>() {}.type
            val list: List<TrustedPeerRecord> = ProtocolConstants.gson.fromJson(json, type) ?: emptyList()
            synchronized(lock) {
                trustedPeers.clear()
                for (item in list) {
                    if (item.deviceId.isNotBlank()) trustedPeers[item.deviceId] = item
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveTrustedPeersLocked() {
        try {
            trustedPeersFile.writeText(ProtocolConstants.gson.toJson(trustedPeers.values.toList()), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    companion object {
        fun computeCertFingerprint(cert: X509Certificate): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun generateSecureNonceHex(numBytes: Int = 16): String {
            val bytes = ByteArray(numBytes)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun computeHmacSha256Hex(secret: String, message: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }

        fun computeFileSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(ProtocolConstants.BUFFER_256_KB)
            FileInputStream(file).use { fis ->
                var n: Int
                while (fis.read(buf).also { n = it } != -1) {
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun computePartialSha256(file: File, maxBytes: Long): String {
            if (maxBytes <= 0L || !file.exists()) return ""
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(ProtocolConstants.BUFFER_256_KB)
            var remaining = maxBytes
            FileInputStream(file).use { fis ->
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = fis.read(buf, 0, toRead)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    remaining -= n
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun sanitizeFileName(raw: String): String {
            val leaf = raw.replace('\\', '/').substringAfterLast('/').trim()
            if (leaf.isBlank() || leaf == "." || leaf == "..") {
                return "received_${System.currentTimeMillis()}"
            }
            return leaf.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
        }

        fun resolveSafeSubPath(rootDir: File, relativePath: String?, fallbackFileName: String): File {
            val rootCanonical = rootDir.canonicalPath.let {
                if (it.endsWith(File.separator)) it else it + File.separator
            }
            if (relativePath.isNullOrBlank()) {
                return File(rootDir, sanitizeFileName(fallbackFileName))
            }
            val segments = relativePath.replace('\\', '/').split('/')
                .filter { it.isNotBlank() && it != "." && it != ".." }
                .map { sanitizeFileName(it) }
            if (segments.isEmpty()) {
                return File(rootDir, sanitizeFileName(fallbackFileName))
            }
            var cur = rootDir
            for (seg in segments) cur = File(cur, seg)
            if (!cur.canonicalPath.startsWith(rootCanonical)) {
                throw SecurityException("Rejected path traversal attempt: $relativePath")
            }
            return cur
        }

        fun constantTimeEquals(a: String, b: String): Boolean {
            if (a.length != b.length) return false
            var diff = 0
            for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
            return diff == 0
        }
    }
}

private object SelfSignedX509Builder {

    fun build(
        subjectCn: String,
        publicKeyEncoded: ByteArray,
        privateKey: java.security.PrivateKey,
        notBefore: Date,
        notAfter: Date
    ): ByteArray {
        val version = derTagged(0, derInteger(BigInteger.valueOf(2))) // v3 = 2
        val serialBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        serialBytes[0] = (serialBytes[0].toInt() and 0x7F).toByte()
        if (serialBytes[0].toInt() == 0) serialBytes[0] = 1
        val serial = derInteger(BigInteger(1, serialBytes))

        val sigAlgId = derSequence(
            derOid("1.2.840.113549.1.1.11"), // sha256WithRSAEncryption
            byteArrayOf(0x05, 0x00) // NULL
        )

        val name = derSequence(
            derSet(
                derSequence(
                    derOid("2.5.4.3"), // CN
                    derUtf8String(subjectCn)
                )
            )
        )

        val validity = derSequence(
            derUtcTime(notBefore),
            derUtcTime(notAfter)
        )

        val tbs = derSequence(
            version,
            serial,
            sigAlgId,
            name,
            validity,
            name,
            publicKeyEncoded
        )

        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(tbs)
        }.sign()

        val sigBitString = derBitString(sig)
        return derSequence(tbs, sigAlgId, sigBitString)
    }

    private fun derSequence(vararg parts: ByteArray): ByteArray = derWrap(0x30, concat(*parts))
    private fun derSet(vararg parts: ByteArray): ByteArray = derWrap(0x31, concat(*parts))
    private fun derTagged(tagNo: Int, inner: ByteArray): ByteArray = derWrap(0xA0 or tagNo, inner)
    private fun derUtf8String(value: String): ByteArray = derWrap(0x0C, value.toByteArray(Charsets.UTF_8))
    private fun derInteger(value: BigInteger): ByteArray = derWrap(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray {
        val content = ByteArray(bytes.size + 1)
        content[0] = 0
        System.arraycopy(bytes, 0, content, 1, bytes.size)
        return derWrap(0x03, content)
    }

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derWrap(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun derOid(oid: String): ByteArray {
        val parts = oid.split('.').map { it.toInt() }
        val out = ByteArrayOutputStream()
        out.write(parts[0] * 40 + parts[1])
        for (i in 2 until parts.size) {
            var v = parts[i]
            val stack = ArrayList<Int>()
            stack.add(v and 0x7F)
            v = v ushr 7
            while (v > 0) {
                stack.add((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            for (j in stack.indices.reversed()) out.write(stack[j])
        }
        return derWrap(0x06, out.toByteArray())
    }

    private fun derWrap(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (a in arrays) out.write(a)
        return out.toByteArray()
    }
}
