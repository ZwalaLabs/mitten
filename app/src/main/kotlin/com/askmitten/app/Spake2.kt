package com.askmitten.app

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

// SPAKE2 over edwards25519, byte-compatible with BoringSSL's crypto/curve25519/spake25519.cc (Apache-2.0,
// Copyright 2016 The BoringSSL Authors), which adbd's pairing uses. Plain BigInteger affine maths: three scalar
// multiplications per pairing, so speed and constant time don't matter here.
class Spake2(password: ByteArray, private val myName: ByteArray, private val theirName: ByteArray, private val alice: Boolean, random: SecureRandom = SecureRandom()) {
    private val privateKey: BigInteger
    private val passwordScalar: BigInteger
    private val passwordHash = sha512(password)
    val message: ByteArray

    init {
        privateKey = le(ByteArray(64).also(random::nextBytes)).mod(L).shiftLeft(3)
        var s = le(passwordHash).mod(L)
        // BoringSSL's "password scalar hack": add l, 2l, 4l so the scalar is a multiple of eight; both sides must match it.
        for (bit in 0..2) if (s.testBit(bit)) s += L.shiftLeft(bit)
        passwordScalar = s
        message = encode(add(mul(B, privateKey), mul(if (alice) M else N, passwordScalar)))
    }

    fun process(theirs: ByteArray): ByteArray {
        require(theirs.size == 32)
        val q = decode(theirs) ?: throw IllegalArgumentException("peer point not on the curve")
        val mask = mul(if (alice) N else M, passwordScalar)
        val shared = encode(mul(add(q, Point(P - mask.x, mask.y)), privateKey))
        val sha = MessageDigest.getInstance("SHA-512")
        fun put(b: ByteArray) {
            var l = b.size.toLong()
            sha.update(ByteArray(8) { (l and 0xff).toByte().also { l = l shr 8 } })
            sha.update(b)
        }
        if (alice) { put(myName); put(theirName); put(message); put(theirs) } else { put(theirName); put(myName); put(theirs); put(message) }
        put(shared)
        put(passwordHash)
        return sha.digest()
    }

    class Point(x: BigInteger, y: BigInteger) {
        val x: BigInteger = x.mod(P)
        val y: BigInteger = y.mod(P)
    }

    companion object {
        val P: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        val L: BigInteger = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
        private val D = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
        private val SQRT_M1 = BigInteger.valueOf(2).modPow((P - BigInteger.ONE) / BigInteger.valueOf(4), P)
        private val B = Point(recoverX(BigInteger.valueOf(4) * BigInteger.valueOf(5).modInverse(P) % P, false)!!, BigInteger.valueOf(4) * BigInteger.valueOf(5).modInverse(P))
        val M = decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))!!
        val N = decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))!!

        fun add(a: Point, b: Point): Point {
            val t = D * a.x * b.x * a.y * b.y % P
            val x = (a.x * b.y + a.y * b.x) * (BigInteger.ONE + t).modInverse(P)
            val y = (a.y * b.y + a.x * b.x) * (BigInteger.ONE - t).mod(P).modInverse(P)
            return Point(x, y)
        }

        fun mul(p: Point, k: BigInteger): Point {
            var r = Point(BigInteger.ZERO, BigInteger.ONE)
            for (i in k.bitLength() - 1 downTo 0) {
                r = add(r, r)
                if (k.testBit(i)) r = add(r, p)
            }
            return r
        }

        fun encode(p: Point): ByteArray {
            val out = ByteArray(32)
            val y = p.y.toByteArray().reversedArray()
            y.copyInto(out, 0, 0, minOf(32, y.size))
            if (p.x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
            return out
        }

        fun decode(s: ByteArray): Point? {
            val y = le(s.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }).mod(P)
            return recoverX(y, s[31].toInt() and 0x80 != 0)?.let { Point(it, y) }
        }

        private fun recoverX(y: BigInteger, odd: Boolean): BigInteger? {
            val yy = y * y % P
            val xx = (yy - BigInteger.ONE) * (D * yy + BigInteger.ONE).modInverse(P) % P
            var x = xx.mod(P).modPow((P + BigInteger.valueOf(3)) / BigInteger.valueOf(8), P)
            if ((x * x - xx).mod(P).signum() != 0) x = x * SQRT_M1 % P
            if ((x * x - xx).mod(P).signum() != 0) return null
            return if (x.testBit(0) != odd) (P - x).mod(P) else x
        }

        private fun le(b: ByteArray) = BigInteger(1, b.reversedArray())
        private fun sha512(b: ByteArray) = MessageDigest.getInstance("SHA-512").digest(b)
        private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
