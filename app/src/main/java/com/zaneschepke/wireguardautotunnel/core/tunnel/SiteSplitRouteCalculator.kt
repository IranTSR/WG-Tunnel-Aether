package com.zaneschepke.wireguardautotunnel.core.tunnel

import com.wgtunnel.parser.Config
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitConfig
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitEntryKind
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitEntryParser
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitMode
import java.math.BigInteger
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Pure IPv4/IPv6 CIDR arithmetic and config rewriting for site/IP split tunneling.
 */
object SiteSplitRouteCalculator {

    private const val IPV4_BITS = 32
    private const val IPV6_BITS = 128

    private val IPV4_MAX = BigInteger.ONE.shiftLeft(IPV4_BITS).subtract(BigInteger.ONE)
    private val IPV6_MAX = BigInteger.ONE.shiftLeft(IPV6_BITS).subtract(BigInteger.ONE)

    data class CidrRange(
        val start: BigInteger,
        val end: BigInteger,
        val bits: Int,
    ) {
        val isIpv4: Boolean
            get() = bits == IPV4_BITS
    }

    /**
     * Applies [siteSplit] using the already-resolved [resolvedCidrs] to every peer in [baseConfig].
     *
     * - [SiteSplitMode.ALL] or empty entries returns [baseConfig] unchanged.
     * - [SiteSplitMode.INCLUDE] routes only the resolved CIDRs through the tunnel.
     * - [SiteSplitMode.EXCLUDE] subtracts the resolved CIDRs from each peer's effective AllowedIPs.
     */
    fun applyToConfig(
        baseConfig: Config,
        siteSplit: SiteSplitConfig,
        resolvedCidrs: List<String>,
    ): Config {
        if (!siteSplit.isActive || resolvedCidrs.isEmpty()) return baseConfig

        val (targetV4, targetV6) = partitionRanges(resolvedCidrs)
        if (targetV4.isEmpty() && targetV6.isEmpty()) return baseConfig

        val updatedPeers =
            baseConfig.peers.map { peer ->
                val rawAllowed =
                    if (!peer.disallowedIPs.isNullOrBlank()) {
                        peer.effectiveAllowedIPs
                    } else {
                        peer.allowedIPs ?: "0.0.0.0/0, ::/0"
                    }
                val baseEntries =
                    rawAllowed.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val (baseV4, baseV6) = partitionRanges(baseEntries)

                val (resultV4, resultV6) =
                    when (siteSplit.mode) {
                        SiteSplitMode.ALL -> baseV4 to baseV6
                        SiteSplitMode.INCLUDE -> {
                            // Restrict AllowedIPs to the user-specified targets only.
                            targetV4 to targetV6
                        }
                        SiteSplitMode.EXCLUDE -> {
                            subtractRanges(baseV4, targetV4) to subtractRanges(baseV6, targetV6)
                        }
                    }

                val cidrs =
                    resultV4.flatMap { rangeToCidrs(it) } + resultV6.flatMap { rangeToCidrs(it) }

                if (cidrs.isEmpty()) {
                    peer
                } else {
                    peer.copy(
                        allowedIPs = cidrs.joinToString(", "),
                        disallowedIPs = null,
                    )
                }
            }

        return baseConfig.copy(peers = updatedPeers)
    }

    /**
     * Computes IPv4 `(address, prefixLength)` routes suitable for Android `VpnService.Builder.addRoute`.
     */
    fun computeIpv4VpnRoutes(
        siteSplit: SiteSplitConfig,
        resolvedCidrs: List<String>,
    ): List<Pair<String, Int>> {
        if (!siteSplit.isActive || resolvedCidrs.isEmpty()) {
            return listOf("0.0.0.0" to 0)
        }
        val (targetV4, _) = partitionRanges(resolvedCidrs)
        val resultRanges =
            when (siteSplit.mode) {
                SiteSplitMode.ALL -> listOf(CidrRange(BigInteger.ZERO, IPV4_MAX, IPV4_BITS))
                SiteSplitMode.INCLUDE -> mergeRanges(targetV4)
                SiteSplitMode.EXCLUDE -> {
                    if (targetV4.isEmpty()) {
                        listOf(CidrRange(BigInteger.ZERO, IPV4_MAX, IPV4_BITS))
                    } else {
                        subtractRanges(
                            listOf(CidrRange(BigInteger.ZERO, IPV4_MAX, IPV4_BITS)),
                            targetV4,
                        )
                    }
                }
            }
        if (resultRanges.isEmpty()) {
            return listOf("0.0.0.0" to 0)
        }
        return resultRanges
            .flatMap { rangeToCidrs(it) }
            .map { cidr ->
                val (addr, prefix) = cidr.split('/')
                addr to prefix.toInt()
            }
    }

    fun parseCidr(raw: String): CidrRange? {
        val trimmed = raw.trim()
        val parsed = SiteSplitEntryParser.parse(trimmed) ?: return null
        if (!parsed.isIpOrCidr) return null

        val parts = parsed.normalized.split('/')
        val addrStr = parts[0]
        val bits =
            when (parsed.kind) {
                SiteSplitEntryKind.IPV4,
                SiteSplitEntryKind.IPV4_CIDR -> IPV4_BITS
                SiteSplitEntryKind.IPV6,
                SiteSplitEntryKind.IPV6_CIDR -> IPV6_BITS
                SiteSplitEntryKind.DOMAIN -> return null
            }
        val prefix = if (parts.size == 2) parts[1].toInt() else bits
        val inet = runCatching { InetAddress.getByName(addrStr) }.getOrNull() ?: return null
        val bytes = inet.address
        if ((bits == IPV4_BITS && inet !is Inet4Address) || (bits == IPV6_BITS && inet !is Inet6Address)) {
            return null
        }

        val value = BigInteger(1, bytes)
        val maxVal = if (bits == IPV4_BITS) IPV4_MAX else IPV6_MAX
        val hostBits = bits - prefix
        val blockSize = BigInteger.ONE.shiftLeft(hostBits)
        val mask = maxVal.xor(blockSize.subtract(BigInteger.ONE))
        val start = value.and(mask)
        val end = start.add(blockSize).subtract(BigInteger.ONE)
        return CidrRange(start, end, bits)
    }

    fun partitionRanges(entries: List<String>): Pair<List<CidrRange>, List<CidrRange>> {
        val v4 = mutableListOf<CidrRange>()
        val v6 = mutableListOf<CidrRange>()
        for (entry in entries) {
            val range = parseCidr(entry) ?: continue
            if (range.isIpv4) v4.add(range) else v6.add(range)
        }
        return mergeRanges(v4) to mergeRanges(v6)
    }

    fun mergeRanges(ranges: List<CidrRange>): List<CidrRange> {
        if (ranges.size <= 1) return ranges
        val sorted = ranges.sortedWith(compareBy({ it.start }, { it.end }))
        val result = mutableListOf<CidrRange>()
        var current = sorted[0]
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            if (next.start <= current.end.add(BigInteger.ONE)) {
                if (next.end > current.end) {
                    current = current.copy(end = next.end)
                }
            } else {
                result.add(current)
                current = next
            }
        }
        result.add(current)
        return result
    }

    fun subtractRanges(base: List<CidrRange>, exclude: List<CidrRange>): List<CidrRange> {
        val mergedBase = mergeRanges(base)
        val mergedExclude = mergeRanges(exclude)
        if (mergedBase.isEmpty() || mergedExclude.isEmpty()) return mergedBase

        val result = mutableListOf<CidrRange>()
        for (b in mergedBase) {
            var curStart = b.start
            for (ex in mergedExclude) {
                if (ex.end < curStart) continue
                if (ex.start > b.end) break
                if (ex.start > curStart) {
                    result.add(CidrRange(curStart, ex.start.subtract(BigInteger.ONE), b.bits))
                }
                curStart = ex.end.add(BigInteger.ONE)
                if (curStart > b.end) break
            }
            if (curStart <= b.end) {
                result.add(CidrRange(curStart, b.end, b.bits))
            }
        }
        return result
    }

    fun rangeToCidrs(range: CidrRange): List<String> {
        val cidrs = mutableListOf<String>()
        var current = range.start
        val bits = range.bits
        while (current <= range.end) {
            var maxSizePrefix = 0
            for (p in bits downTo 0) {
                val hostBits = bits - p
                val blockSize = BigInteger.ONE.shiftLeft(hostBits)
                // current must be aligned to blockSize AND block must fit in [current, range.end]
                val aligned =
                    hostBits == 0 || current.lowestSetBit >= hostBits || current == BigInteger.ZERO
                if (aligned && current.add(blockSize).subtract(BigInteger.ONE) <= range.end) {
                    maxSizePrefix = p
                } else {
                    break
                }
            }
            val addrText = formatAddress(current, bits)
            cidrs.add("$addrText/$maxSizePrefix")
            val step = BigInteger.ONE.shiftLeft(bits - maxSizePrefix)
            current = current.add(step)
        }
        return cidrs
    }

    private fun formatAddress(value: BigInteger, bits: Int): String {
        val byteLen = bits / 8
        val raw = value.toByteArray()
        val padded = ByteArray(byteLen)
        val srcStart = (raw.size - byteLen).coerceAtLeast(0)
        val copyLen = (raw.size - srcStart).coerceAtMost(byteLen)
        System.arraycopy(raw, srcStart, padded, byteLen - copyLen, copyLen)
        return InetAddress.getByAddress(padded).hostAddress ?: error("Failed to format IP address")
    }
}
