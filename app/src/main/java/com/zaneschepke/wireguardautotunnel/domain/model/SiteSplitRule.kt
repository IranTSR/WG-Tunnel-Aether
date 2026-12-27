package com.zaneschepke.wireguardautotunnel.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class SiteSplitMode {
    ALL,
    INCLUDE,
    EXCLUDE,
}

@Serializable
data class SiteSplitConfig(
    val mode: SiteSplitMode = SiteSplitMode.ALL,
    val entries: List<String> = emptyList(),
) {
    val isActive: Boolean
        get() = mode != SiteSplitMode.ALL && entries.isNotEmpty()
}

enum class SiteSplitEntryKind {
    IPV4,
    IPV4_CIDR,
    IPV6,
    IPV6_CIDR,
    DOMAIN,
}

data class ParsedSiteSplitEntry(
    val normalized: String,
    val kind: SiteSplitEntryKind,
) {
    val isIpOrCidr: Boolean
        get() = kind != SiteSplitEntryKind.DOMAIN

    /** Hostname suitable for DNS lookup (strips optional leading `*.`). */
    val dnsHost: String
        get() = normalized.removePrefix("*.")
}

object SiteSplitEntryParser {

    private val domainRegex =
        Regex(
            """^(\*\.)?([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9-]{2,63}$""",
            RegexOption.IGNORE_CASE,
        )

    private val ipv4Regex =
        Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    /**
     * Parses a raw user input (domain, URL, IPv4, IPv6, or CIDR) into a normalized entry.
     * Returns null when the input is blank or invalid.
     */
    fun parse(raw: String): ParsedSiteSplitEntry? {
        var value = raw.trim()
        if (value.isEmpty()) return null

        // Strip scheme if the user pasted a full URL
        val schemeIdx = value.indexOf("://")
        if (schemeIdx >= 0) {
            value = value.substring(schemeIdx + 3)
        }
        // Strip path, query, fragment
        value = value.substringBefore('/').takeIf { !raw.contains('/') || schemeIdx >= 0 || isUrlPath(raw) }
            ?: value
        value = value.substringBefore('?').substringBefore('#').trim()
        if (value.isEmpty()) return null

        // Bracketed IPv6 with optional port: [2001:db8::1]:443
        if (value.startsWith("[")) {
            val closeBracket = value.indexOf(']')
            if (closeBracket > 1) {
                value = value.substring(1, closeBracket)
            }
        }

        // Check CIDR (contains '/')
        if (value.contains('/')) {
            val parts = value.split('/')
            if (parts.size != 2) return null
            val addr = parts[0].trim()
            val prefix = parts[1].toIntOrNull() ?: return null
            return when {
                isValidIpv4(addr) && prefix in 0..32 ->
                    ParsedSiteSplitEntry("$addr/$prefix", SiteSplitEntryKind.IPV4_CIDR)
                isValidIpv6(addr) && prefix in 0..128 ->
                    ParsedSiteSplitEntry("${addr.lowercase()}/$prefix", SiteSplitEntryKind.IPV6_CIDR)
                else -> null
            }
        }

        // Plain IPv6 (contains multiple colons)
        if (value.count { it == ':' } >= 2) {
            return if (isValidIpv6(value)) {
                ParsedSiteSplitEntry(value.lowercase(), SiteSplitEntryKind.IPV6)
            } else {
                null
            }
        }

        // Strip port for host:port or ipv4:port
        if (value.contains(':')) {
            val hostPart = value.substringBefore(':')
            val portPart = value.substringAfter(':')
            if (portPart.toIntOrNull() == null) return null
            value = hostPart
        }

        // Strip trailing dot from FQDN
        value = value.trimEnd('.').lowercase()
        if (value.isEmpty()) return null

        if (isValidIpv4(value)) {
            return ParsedSiteSplitEntry(value, SiteSplitEntryKind.IPV4)
        }

        if (domainRegex.matches(value)) {
            return ParsedSiteSplitEntry(value, SiteSplitEntryKind.DOMAIN)
        }

        return null
    }

    /**
     * Splits a multi-entry string (comma, semicolon, whitespace, or newline separated).
     */
    fun splitRawEntries(raw: String): List<String> =
        raw.split(Regex("""[\s,;]+""")).map { it.trim() }.filter { it.isNotEmpty() }

    private fun isUrlPath(raw: String): Boolean {
        val afterSlash = raw.substringAfter('/', "")
        // If what follows '/' is purely digits (0..128), treat it as a CIDR prefix, not a URL path
        return afterSlash.isNotEmpty() && afterSlash.toIntOrNull() == null
    }

    internal fun isValidIpv4(value: String): Boolean {
        val match = ipv4Regex.matchEntire(value) ?: return false
        return match.groupValues.drop(1).all { octet ->
            val n = octet.toIntOrNull() ?: return false
            n in 0..255
        }
    }

    internal fun isValidIpv6(value: String): Boolean {
        if (value.isEmpty() || !value.contains(':')) return false
        if (value.any { !it.isDigit() && it.lowercaseChar() !in 'a'..'f' && it != ':' && it != '.' }) {
            return false
        }
        // Reject more than one '::'
        val doubleColons = Regex("::").findAll(value).count()
        if (doubleColons > 1) return false

        val halves = value.split("::")
        val leftGroups = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
        val rightGroups =
            if (halves.size == 2 && halves[1].isNotEmpty()) halves[1].split(':') else emptyList()

        // Optional trailing IPv4-mapped form in last group
        var ipv4TailGroups = 0
        val lastGroup = rightGroups.lastOrNull() ?: leftGroups.lastOrNull()
        if (lastGroup != null && lastGroup.contains('.')) {
            if (!isValidIpv4(lastGroup)) return false
            ipv4TailGroups = 1
        }

        fun checkGroups(groups: List<String>, skipLast: Boolean): Boolean {
            val toCheck = if (skipLast && groups.isNotEmpty()) groups.dropLast(1) else groups
            return toCheck.all { g -> g.length in 1..4 }
        }

        val leftOk = checkGroups(leftGroups, skipLast = ipv4TailGroups == 1 && rightGroups.isEmpty())
        val rightOk = checkGroups(rightGroups, skipLast = ipv4TailGroups == 1 && rightGroups.isNotEmpty())
        if (!leftOk || !rightOk) return false

        val totalGroups = leftGroups.size + rightGroups.size + ipv4TailGroups
        return if (doubleColons == 1) totalGroups < 8 else totalGroups == 8
    }
}
