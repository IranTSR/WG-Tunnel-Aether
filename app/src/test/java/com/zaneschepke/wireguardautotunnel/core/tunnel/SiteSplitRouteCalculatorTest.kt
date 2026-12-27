package com.zaneschepke.wireguardautotunnel.core.tunnel

import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitConfig
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitEntryKind
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitEntryParser
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteSplitRouteCalculatorTest {

    @Test
    fun parseDomainAndUrlNormalization() {
        val domain = SiteSplitEntryParser.parse("Example.COM.")
        assertNotNull(domain)
        assertEquals("example.com", domain!!.normalized)
        assertEquals(SiteSplitEntryKind.DOMAIN, domain.kind)
        assertFalse(domain.isIpOrCidr)

        val url = SiteSplitEntryParser.parse("https://www.YouTube.com/watch?v=123#top")
        assertNotNull(url)
        assertEquals("www.youtube.com", url!!.normalized)
        assertEquals(SiteSplitEntryKind.DOMAIN, url.kind)

        val wildcard = SiteSplitEntryParser.parse("*.github.com")
        assertNotNull(wildcard)
        assertEquals("*.github.com", wildcard!!.normalized)
        assertEquals("github.com", wildcard.dnsHost)
    }

    @Test
    fun parseIpv4Ipv6AndCidr() {
        val v4 = SiteSplitEntryParser.parse("1.1.1.1")
        assertEquals(SiteSplitEntryKind.IPV4, v4?.kind)
        assertEquals("1.1.1.1", v4?.normalized)

        val v4Cidr = SiteSplitEntryParser.parse("192.168.1.0/24")
        assertEquals(SiteSplitEntryKind.IPV4_CIDR, v4Cidr?.kind)
        assertEquals("192.168.1.0/24", v4Cidr?.normalized)

        val v6 = SiteSplitEntryParser.parse("2606:4700:4700::1111")
        assertEquals(SiteSplitEntryKind.IPV6, v6?.kind)

        val v6Cidr = SiteSplitEntryParser.parse("2001:db8::/32")
        assertEquals(SiteSplitEntryKind.IPV6_CIDR, v6Cidr?.kind)

        assertNull(SiteSplitEntryParser.parse("999.999.999.999"))
        assertNull(SiteSplitEntryParser.parse("10.0.0.0/33"))
        assertNull(SiteSplitEntryParser.parse("not a domain!"))
        assertNull(SiteSplitEntryParser.parse(""))
    }

    @Test
    fun splitRawEntriesSupportsMixedDelimiters() {
        val tokens = SiteSplitEntryParser.splitRawEntries("example.com, 1.1.1.1; 10.0.0.0/8\nfoo.org")
        assertEquals(listOf("example.com", "1.1.1.1", "10.0.0.0/8", "foo.org"), tokens)
    }

    @Test
    fun computeIpv4VpnRoutesIncludeAndExclude() {
        val includeConfig = SiteSplitConfig(mode = SiteSplitMode.INCLUDE, entries = listOf("1.1.1.1", "10.0.0.0/24"))
        val includeRoutes =
            SiteSplitRouteCalculator.computeIpv4VpnRoutes(
                includeConfig,
                listOf("1.1.1.1/32", "10.0.0.0/24"),
            )
        assertEquals(listOf("1.1.1.1" to 32, "10.0.0.0" to 24), includeRoutes)

        val excludeConfig = SiteSplitConfig(mode = SiteSplitMode.EXCLUDE, entries = listOf("0.0.0.0/1"))
        val excludeRoutes =
            SiteSplitRouteCalculator.computeIpv4VpnRoutes(
                excludeConfig,
                listOf("0.0.0.0/1"),
            )
        assertEquals(listOf("128.0.0.0" to 1), excludeRoutes)
    }

    @Test
    fun subtractSingleIpFromFullIpv4RangeCoversEverythingExceptThatIp() {
        val full = SiteSplitRouteCalculator.parseCidr("0.0.0.0/0")!!
        val excl = SiteSplitRouteCalculator.parseCidr("8.8.8.8/32")!!
        val result = SiteSplitRouteCalculator.subtractRanges(listOf(full), listOf(excl))
        val cidrs = result.flatMap { SiteSplitRouteCalculator.rangeToCidrs(it) }

        assertTrue(cidrs.isNotEmpty())
        val total =
            result.fold(java.math.BigInteger.ZERO) { acc, r ->
                acc.add(r.end.subtract(r.start).add(java.math.BigInteger.ONE))
            }
        val expected = java.math.BigInteger.ONE.shiftLeft(32).subtract(java.math.BigInteger.ONE)
        assertEquals(expected, total)
        assertFalse(cidrs.contains("8.8.8.8/32"))
    }
}
