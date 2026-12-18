// The pairing and connect protocol follows Shizuku's manager/adb (https://github.com/RikkaApps/Shizuku, Apache-2.0,
// Copyright RikkaApps), rewritten without BouncyCastle, Conscrypt or native code: Spake2.kt replaces BoringSSL's SPAKE2,
// android.net.ssl.SSLSockets (API 29) exports the TLS keying material, and the certificate is built by hand.
package com.askmitten.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.ssl.SSLSockets
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.RSAPublicKeySpec
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

const val ADB_TAG = "mitten-adb"

// The RSA key adbd learns at pairing and checks on every later connect. Lives in no-backup storage so it never leaves the phone.
class AdbKey(ctx: Context) {
    private val private: RSAPrivateCrtKey
    private val certificate: X509Certificate

    init {
        val file = File(ctx.noBackupFilesDir, "adbkey")
        private = runCatching { KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(file.readBytes())) as RSAPrivateCrtKey }.getOrNull()
            ?: (KeyPairGenerator.getInstance("RSA").apply { initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4)) }
                .generateKeyPair().private as RSAPrivateCrtKey).also { file.writeBytes(it.encoded) }
        certificate = selfSigned()
    }

    private val public get() = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(private.modulus, private.publicExponent)) as java.security.interfaces.RSAPublicKey

    // adb's android_pubkey format: modulus words, n0inv, modulus and R^2 little-endian, exponent; base64 plus " name\0".
    fun adbPublicKey(name: String = "mitten@phone"): ByteArray {
        val n = private.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(64)
        buf.putInt(n.mod(r32).modInverse(r32).negate().toInt())
        fun words(v: BigInteger) { var t = v; repeat(64) { buf.putInt(t.mod(r32).toInt()); t = t.shiftRight(32) } }
        words(n)
        words(BigInteger.ONE.shiftLeft(2048).modPow(BigInteger.valueOf(2), n))
        buf.putInt(private.publicExponent.toInt())
        return Base64.encode(buf.array(), Base64.NO_WRAP) + " $name\u0000".toByteArray()
    }

    // Legacy (non-TLS) AUTH: PKCS#1 v1.5 signature of the 20-byte token as if it were a SHA-1 digest.
    fun signToken(token: ByteArray): ByteArray = Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
        init(Cipher.ENCRYPT_MODE, private)
        doFinal(byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14) + token)
    }

    private fun selfSigned(): X509Certificate {
        val alg = der(0x30, der(0x06, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b)), byteArrayOf(0x05, 0x00))
        val name = der(0x30, der(0x31, der(0x30, der(0x06, byteArrayOf(0x55, 0x04, 0x03)), der(0x0c, "mitten".toByteArray()))))
        val tbs = der(0x30,
            der(0xa0, der(0x02, byteArrayOf(2))),
            der(0x02, byteArrayOf(1)),
            alg, name,
            der(0x30, der(0x17, "700101000000Z".toByteArray()), der(0x18, "20991231235959Z".toByteArray())),
            name,
            public.encoded,
        )
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(private); update(tbs); sign() }
        val cert = der(0x30, tbs, alg, der(0x03, byteArrayOf(0) + sig))
        return CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream()) as X509Certificate
    }

    private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, b -> a + b }
        val n = body.size
        val len = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        }
        return byteArrayOf(tag.toByte()) + len + body
    }

    // adbd doesn't check the server certificate chain either way: trust comes from the pairing code (pair) or the stored key (connect).
    val tls: SSLContext by lazy {
        val km = object : X509ExtendedKeyManager() {
            override fun chooseClientAlias(keyType: Array<out String>, issuers: Array<out Principal>?, socket: Socket?) = if ("RSA" in keyType) "k" else null
            override fun getCertificateChain(alias: String?) = arrayOf(certificate)
            override fun getPrivateKey(alias: String?): PrivateKey = private
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf("k")
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = null
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = null
        }
        val tm = object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
        }
        SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(km), arrayOf(tm), SecureRandom()) }
    }

    fun tlsOver(socket: Socket, host: String, port: Int): SSLSocket =
        (tls.socketFactory.createSocket(socket, host, port, true) as SSLSocket).apply { startHandshake() }
}

object Adb {
    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    // Wireless debugging's pairing: TLS 1.3, SPAKE2 keyed by the 6-digit code plus exported TLS keying material,
    // then each side sends its public key in a 8192-byte PeerInfo sealed with AES-128-GCM. Throws on a wrong code.
    fun pair(key: AdbKey, port: Int, code: String, host: String = "127.0.0.1") {
        val t0 = android.os.SystemClock.elapsedRealtime()
        Socket().use { raw ->
            raw.connect(InetSocketAddress(host, port), 5000)
            raw.tcpNoDelay = true
            val tls = key.tlsOver(raw, host, port)
            val t1 = android.os.SystemClock.elapsedRealtime()
            val input = DataInputStream(tls.inputStream)
            val out = tls.outputStream
            val material = checkNotNull(SSLSockets.exportKeyingMaterial(tls, "adb-label\u0000", null, 64)) { "no TLS keying material" }
            val spake = Spake2(code.toByteArray() + material, "adb pair client\u0000".toByteArray(), "adb pair server\u0000".toByteArray(), alice = true)
            fun send(type: Int, payload: ByteArray) {
                out.write(ByteBuffer.allocate(6 + payload.size).put(1.toByte()).put(type.toByte()).putInt(payload.size).put(payload).array())
                out.flush()
            }
            fun receive(type: Int): ByteArray {
                val version = input.readByte().toInt()
                val t = input.readByte().toInt()
                val size = input.readInt()
                check(version == 1 && t == type && size in 1..16384) { "bad pairing header $version/$t/$size" }
                return ByteArray(size).also(input::readFully)
            }
            send(0, spake.message)
            val secret = spake.process(receive(0))
            val t2 = android.os.SystemClock.elapsedRealtime()
            val aes = SecretKeySpec(hkdf(secret, "adb pairing_auth aes-128-gcm key".toByteArray(), 16), "AES")
            fun gcm(mode: Int, seq: Long, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
                val nonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(seq).array()
                init(mode, aes, GCMParameterSpec(128, nonce))
                doFinal(data)
            }
            val peer = ByteArray(8192)
            key.adbPublicKey().copyInto(peer, 1)
            send(1, gcm(Cipher.ENCRYPT_MODE, 0, peer))
            val theirs = runCatching { gcm(Cipher.DECRYPT_MODE, 0, receive(1)) }
                .getOrElse { throw IllegalStateException("wrong pairing code", it) }
            check(theirs.size == 8192) { "bad peer info size ${theirs.size}" }
            Log.i(ADB_TAG, "pair tls=${t1 - t0}ms spake=${t2 - t1}ms peer=${android.os.SystemClock.elapsedRealtime() - t2}ms")
        }
    }

    private fun hkdf(ikm: ByteArray, info: ByteArray, len: Int): ByteArray {
        val prk = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(ByteArray(32), "HmacSHA256")); doFinal(ikm) }
        return Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(prk, "HmacSHA256")); update(info); update(1.toByte()); doFinal() }.copyOf(len)
    }

    // Finds this phone's own adbd service of one type over mDNS. Null after the timeout. Right after adbd restarts, mDNS can
    // still resolve the old port first (seen at boot on Android 14), so a caller that was refused passes it in skip and asks again.
    fun discover(ctx: Context, type: String, timeoutMs: Long, skip: Set<Int> = emptySet()): Int? {
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val found = LinkedBlockingQueue<Int>()
        val local = NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.mapNotNull { it.hostAddress }.toSet()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, error: Int) { Log.w(ADB_TAG, "resolve $type failed $error") }
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        @Suppress("DEPRECATION") val host = info.host?.hostAddress
                        Log.i(ADB_TAG, "mdns $type ${info.serviceName} $host:${info.port}")
                        if (host in local && info.port !in skip) found.offer(info.port)
                    }
                })
            }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, error: Int) { Log.w(ADB_TAG, "discovery $t failed $error") }
            override fun onStopDiscoveryFailed(t: String, error: Int) {}
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        return try { found.poll(timeoutMs, TimeUnit.MILLISECONDS) } finally { runCatching { nsd.stopServiceDiscovery(listener) } }
    }
}

// One adb transport to this phone's adbd: CNXN, then STLS (wireless debugging) or AUTH (adb tcpip), then shell streams.
class AdbConnection(private val key: AdbKey, private val port: Int, private val host: String = "127.0.0.1") : Closeable {
    private val raw = Socket()
    private lateinit var input: DataInputStream
    private lateinit var out: OutputStream
    private var nextId = 1

    fun connect(): AdbConnection {
        raw.connect(InetSocketAddress(host, port), 5000)
        raw.tcpNoDelay = true
        input = DataInputStream(raw.getInputStream())
        out = raw.getOutputStream()
        write(CNXN, VERSION, MAXDATA, "host::\u0000".toByteArray())
        var m = read()
        if (m.cmd == STLS) {
            write(STLS, STLS_VERSION, 0)
            val tls = key.tlsOver(raw, host, port)
            input = DataInputStream(tls.inputStream)
            out = tls.outputStream
            m = read()
        } else if (m.cmd == AUTH) {
            write(AUTH, 2, 0, key.signToken(m.data))
            m = read()
            if (m.cmd == AUTH) {
                write(AUTH, 3, 0, key.adbPublicKey())
                m = read()
            }
        }
        check(m.cmd == CNXN) { "adbd refused the connection (${m.cmd.toString(16)})" }
        return this
    }

    // Runs one command through adbd's shell service and returns what it printed.
    fun shell(command: String): String {
        val local = nextId++
        write(OPEN, local, 0, "shell:$command\u0000".toByteArray())
        val output = ByteArrayOutputStream()
        while (true) {
            val m = read()
            when (m.cmd) {
                OKAY -> {}
                WRTE -> { output.write(m.data); write(OKAY, local, m.arg0) }
                CLSE -> { write(CLSE, local, m.arg0); return output.toString() }
                else -> error("unexpected ${m.cmd.toString(16)}")
            }
        }
    }

    private class Message(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun write(cmd: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xff }).putInt(cmd.inv()).put(data)
        out.write(b.array())
        out.flush()
    }

    private fun read(): Message {
        val h = ByteArray(24).also(input::readFully)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int
        check(len in 0..(1 shl 20)) { "bad adb length $len" }
        return Message(cmd, a0, a1, ByteArray(len).also(input::readFully))
    }

    override fun close() { runCatching { raw.close() } }

    companion object {
        const val CNXN = 0x4e584e43
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val CLSE = 0x45534c43
        const val WRTE = 0x45545257
        const val STLS = 0x534c5453
        const val VERSION = 0x01000000
        const val STLS_VERSION = 0x01000000
        const val MAXDATA = 4096
    }
}
