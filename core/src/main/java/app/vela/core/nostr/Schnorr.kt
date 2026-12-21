package app.vela.core.nostr

import java.math.BigInteger
import java.security.MessageDigest

/**
 * BIP-340 Schnorr signatures over secp256k1, the signatures Nostr events carry. Plain Kotlin on
 * [BigInteger], so the app takes no native library for it. Points are held in Jacobian
 * coordinates, so a multiplication costs one inversion instead of one per step.
 *
 * Not constant time. The key it signs with names only the driver's road reports, and a timing
 * attack needs code running beside it on the phone.
 */
object Schnorr {
    private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    private val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val GX = BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16)
    private val GY = BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16)
    private val SEVEN = BigInteger.valueOf(7)
    private val SQRT_EXP = P.add(BigInteger.ONE).shiftRight(2)

    /** A point in Jacobian coordinates; [z] zero is the point at infinity. */
    private class Jac(val x: BigInteger, val y: BigInteger, val z: BigInteger) {
        val infinite get() = z.signum() == 0
    }

    private class Affine(val x: BigInteger, val y: BigInteger)

    private val INF = Jac(BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    private val G = Jac(GX, GY, BigInteger.ONE)

    private fun BigInteger.m(): BigInteger = mod(P)

    private fun double(p: Jac): Jac {
        if (p.infinite || p.y.signum() == 0) return INF
        val y2 = p.y.multiply(p.y).m()
        val s = p.x.multiply(y2).shiftLeft(2).m()
        val mm = p.x.multiply(p.x).multiply(BigInteger.valueOf(3)).m()
        val x3 = mm.multiply(mm).subtract(s.shiftLeft(1)).m()
        val y3 = mm.multiply(s.subtract(x3)).subtract(y2.multiply(y2).shiftLeft(3)).m()
        val z3 = p.y.multiply(p.z).shiftLeft(1).m()
        return Jac(x3, y3, z3)
    }

    private fun add(a: Jac, b: Jac): Jac {
        if (a.infinite) return b
        if (b.infinite) return a
        val z1z1 = a.z.multiply(a.z).m()
        val z2z2 = b.z.multiply(b.z).m()
        val u1 = a.x.multiply(z2z2).m()
        val u2 = b.x.multiply(z1z1).m()
        val s1 = a.y.multiply(b.z).multiply(z2z2).m()
        val s2 = b.y.multiply(a.z).multiply(z1z1).m()
        if (u1 == u2) return if (s1 == s2) double(a) else INF
        val h = u2.subtract(u1).m()
        val r = s2.subtract(s1).m()
        val h2 = h.multiply(h).m()
        val h3 = h2.multiply(h).m()
        val u1h2 = u1.multiply(h2).m()
        val x3 = r.multiply(r).subtract(h3).subtract(u1h2.shiftLeft(1)).m()
        val y3 = r.multiply(u1h2.subtract(x3)).subtract(s1.multiply(h3)).m()
        val z3 = h.multiply(a.z).multiply(b.z).m()
        return Jac(x3, y3, z3)
    }

    private fun mul(p: Jac, k: BigInteger): Jac {
        var r = INF
        for (i in k.bitLength() - 1 downTo 0) {
            r = double(r)
            if (k.testBit(i)) r = add(r, p)
        }
        return r
    }

    private fun affine(p: Jac): Affine? {
        if (p.infinite) return null
        val zi = p.z.modInverse(P)
        val zi2 = zi.multiply(zi).m()
        return Affine(p.x.multiply(zi2).m(), p.y.multiply(zi2).multiply(zi).m())
    }

    /** The point with x coordinate [x] and an even y, or null when there is none. */
    private fun liftX(x: BigInteger): Jac? {
        if (x >= P) return null
        val c = x.modPow(BigInteger.valueOf(3), P).add(SEVEN).m()
        val y = c.modPow(SQRT_EXP, P)
        if (y.multiply(y).m() != c) return null
        return Jac(x, if (y.testBit(0)) P.subtract(y) else y, BigInteger.ONE)
    }

    private fun taggedHash(tag: String, vararg parts: ByteArray): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        val t = sha.digest(tag.toByteArray(Charsets.UTF_8))
        sha.update(t); sha.update(t)
        for (p in parts) sha.update(p)
        return sha.digest()
    }

    private fun int(b: ByteArray): BigInteger = BigInteger(1, b)

    private fun bytes32(x: BigInteger): ByteArray {
        val raw = x.toByteArray()
        val out = ByteArray(32)
        val n = minOf(raw.size, 32)
        System.arraycopy(raw, raw.size - n, out, 32 - n, n)
        return out
    }

    /** The 32-byte x-only public key of [secret], or null when [secret] is not a valid key. */
    fun publicKey(secret: ByteArray): ByteArray? {
        if (secret.size != 32) return null
        val d = int(secret)
        if (d.signum() == 0 || d >= N) return null
        return bytes32(affine(mul(G, d))!!.x)
    }

    /** The unhashed 32-byte x coordinate of [secret] times the point of the x-only key [pub]:
     *  the shared secret NIP-04 and NIP-44 start from. Null when either key is not valid. */
    fun sharedX(secret: ByteArray, pub: ByteArray): ByteArray? {
        if (secret.size != 32 || pub.size != 32) return null
        val d = int(secret)
        if (d.signum() == 0 || d >= N) return null
        val pp = liftX(int(pub)) ?: return null
        return affine(mul(pp, d))?.let { bytes32(it.x) }
    }

    /** True when [secret] is a usable key: 32 bytes, not zero, below the group order. */
    fun validSecret(secret: ByteArray): Boolean = publicKey(secret) != null

    /** The 64-byte signature of [msg] by [secret], with [aux] as the 32 bytes of extra
     *  randomness BIP-340 mixes into the nonce. Null when [secret] is not a valid key. */
    fun sign(msg: ByteArray, secret: ByteArray, aux: ByteArray): ByteArray? {
        if (secret.size != 32 || aux.size != 32) return null
        val d0 = int(secret)
        if (d0.signum() == 0 || d0 >= N) return null
        val pp = affine(mul(G, d0))!!
        val d = if (pp.y.testBit(0)) N.subtract(d0) else d0
        val px = bytes32(pp.x)
        val auxHash = taggedHash("BIP0340/aux", aux)
        val db = bytes32(d)
        val t = ByteArray(32) { (db[it].toInt() xor auxHash[it].toInt()).toByte() }
        val k0 = int(taggedHash("BIP0340/nonce", t, px, msg)).mod(N)
        if (k0.signum() == 0) return null
        val rr = affine(mul(G, k0))!!
        val k = if (rr.y.testBit(0)) N.subtract(k0) else k0
        val rx = bytes32(rr.x)
        val e = int(taggedHash("BIP0340/challenge", rx, px, msg)).mod(N)
        val sig = rx + bytes32(k.add(e.multiply(d)).mod(N))
        // BIP-340 advises a check before the signature leaves: a fault would leak the key.
        return if (verify(msg, px, sig)) sig else null
    }

    /** True when [sig] is a valid BIP-340 signature of [msg] by the x-only key [pub]. */
    fun verify(msg: ByteArray, pub: ByteArray, sig: ByteArray): Boolean {
        if (pub.size != 32 || sig.size != 64) return false
        val pp = liftX(int(pub)) ?: return false
        val r = int(sig.copyOfRange(0, 32))
        val s = int(sig.copyOfRange(32, 64))
        if (r >= P || s >= N) return false
        val e = int(taggedHash("BIP0340/challenge", sig.copyOfRange(0, 32), pub, msg)).mod(N)
        val rr = affine(add(mul(G, s), mul(pp, N.subtract(e)))) ?: return false
        return !rr.y.testBit(0) && rr.x == r
    }
}
