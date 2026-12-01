package com.chatnotebook.app.data.sync

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec

/**
 * 固定 secp256r1 曲线的最小实现。
 * JCA 支持由标量构造私钥，却无法从私钥反推公钥；助记词恢复需要这一步，因此在此实现
 * Jacobian 坐标的标量乘。只支持这一条曲线，不做通用椭圆曲线运算。
 */
internal object Secp256r1 {
    private val p = BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16)
    private val a = p.subtract(BigInteger.valueOf(3))
    private val n = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
    private val gx = BigInteger("6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296", 16)
    private val gy = BigInteger("4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5", 16)
    private val three = BigInteger.valueOf(3)
    private val infinity = Jacobian(BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    fun isValidScalar(value: BigInteger): Boolean = value.signum() > 0 && value < n

    fun publicPoint(scalar: BigInteger): ECPoint {
        require(isValidScalar(scalar)) { "私钥标量无效" }
        return toAffine(multiply(Jacobian(gx, gy, BigInteger.ONE), scalar))
    }

    fun keyPair(entropy: ByteArray): KeyPair {
        val scalar = BigInteger(1, entropy)
        require(isValidScalar(scalar)) { "助记词无法用于本应用" }
        val parameters = parameters()
        val factory = KeyFactory.getInstance("EC")
        val privateKey = factory.generatePrivate(ECPrivateKeySpec(scalar, parameters))
        val publicKey = factory.generatePublic(ECPublicKeySpec(publicPoint(scalar), parameters))
        return KeyPair(publicKey, privateKey)
    }

    fun parameters(): ECParameterSpec =
        AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }

    private data class Jacobian(val x: BigInteger, val y: BigInteger, val z: BigInteger) {
        val isInfinity: Boolean get() = z.signum() == 0
    }

    private fun double(point: Jacobian): Jacobian {
        if (point.isInfinity || point.y.signum() == 0) return infinity
        val y2 = point.y.multiply(point.y).mod(p)
        val s = point.x.multiply(y2).shiftLeft(2).mod(p)
        val z2 = point.z.multiply(point.z).mod(p)
        val z4 = z2.multiply(z2).mod(p)
        val m = point.x.multiply(point.x).multiply(three).add(a.multiply(z4)).mod(p)
        val x3 = m.multiply(m).subtract(s.shiftLeft(1)).mod(p)
        val y3 = m.multiply(s.subtract(x3)).subtract(y2.multiply(y2).shiftLeft(3)).mod(p)
        val z3 = point.y.multiply(point.z).shiftLeft(1).mod(p)
        return Jacobian(x3, y3, z3)
    }

    private fun add(first: Jacobian, second: Jacobian): Jacobian {
        if (first.isInfinity) return second
        if (second.isInfinity) return first
        val z1z1 = first.z.multiply(first.z).mod(p)
        val z2z2 = second.z.multiply(second.z).mod(p)
        val u1 = first.x.multiply(z2z2).mod(p)
        val u2 = second.x.multiply(z1z1).mod(p)
        val s1 = first.y.multiply(z2z2).multiply(second.z).mod(p)
        val s2 = second.y.multiply(z1z1).multiply(first.z).mod(p)
        if (u1 == u2) {
            return if (s1 == s2) double(first) else infinity
        }
        val h = u2.subtract(u1).mod(p)
        val r = s2.subtract(s1).mod(p)
        val h2 = h.multiply(h).mod(p)
        val h3 = h2.multiply(h).mod(p)
        val u1h2 = u1.multiply(h2).mod(p)
        val x3 = r.multiply(r).subtract(h3).subtract(u1h2.shiftLeft(1)).mod(p)
        val y3 = r.multiply(u1h2.subtract(x3)).subtract(s1.multiply(h3)).mod(p)
        val z3 = h.multiply(first.z).multiply(second.z).mod(p)
        return Jacobian(x3, y3, z3)
    }

    private fun multiply(point: Jacobian, scalar: BigInteger): Jacobian {
        var result = infinity
        var addend = point
        for (bit in 0 until scalar.bitLength()) {
            if (scalar.testBit(bit)) result = add(result, addend)
            addend = double(addend)
        }
        return result
    }

    private fun toAffine(point: Jacobian): ECPoint {
        check(!point.isInfinity) { "私钥标量无效" }
        val zInv = point.z.modInverse(p)
        val zInv2 = zInv.multiply(zInv).mod(p)
        val x = point.x.multiply(zInv2).mod(p)
        val y = point.y.multiply(zInv2).multiply(zInv).mod(p)
        return ECPoint(x, y)
    }
}
