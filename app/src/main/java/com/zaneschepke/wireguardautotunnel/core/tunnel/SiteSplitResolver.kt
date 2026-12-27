package com.zaneschepke.wireguardautotunnel.core.tunnel

import co.touchlab.kermit.Logger
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitConfig
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitEntryKind
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitEntryParser
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

private val log = Logger.withTag("SiteSplitResolver")

/**
 * Resolves a [SiteSplitConfig]'s entries (explicit IPs/CIDRs and domain names) into a flat list
 * of CIDR strings suitable for [SiteSplitRouteCalculator].
 */
object SiteSplitResolver {

    suspend fun resolve(config: SiteSplitConfig): List<String> {
        if (!config.isActive) return emptyList()
        return withContext(Dispatchers.IO) {
            val parsedEntries = config.entries.mapNotNull { SiteSplitEntryParser.parse(it) }
            val staticCidrs = mutableListOf<String>()
            val hostsToResolve = mutableSetOf<String>()

            for (entry in parsedEntries) {
                when (entry.kind) {
                    SiteSplitEntryKind.IPV4 -> staticCidrs.add("${entry.normalized}/32")
                    SiteSplitEntryKind.IPV6 -> staticCidrs.add("${entry.normalized}/128")
                    SiteSplitEntryKind.IPV4_CIDR,
                    SiteSplitEntryKind.IPV6_CIDR -> staticCidrs.add(entry.normalized)
                    SiteSplitEntryKind.DOMAIN -> hostsToResolve.add(entry.dnsHost)
                }
            }

            val resolvedFromDns =
                coroutineScope {
                    hostsToResolve
                        .map { host ->
                            async {
                                runCatching {
                                    InetAddress.getAllByName(host).mapNotNull { addr ->
                                        when (addr) {
                                            is Inet4Address -> "${addr.hostAddress}/32"
                                            is Inet6Address -> "${addr.hostAddress}/128"
                                            else -> null
                                        }
                                    }
                                }
                                    .onFailure {
                                        log.w { "Failed to resolve site split domain '$host': ${it.message}" }
                                    }
                                    .getOrDefault(emptyList())
                            }
                        }
                        .awaitAll()
                        .flatten()
                }

            val all = (staticCidrs + resolvedFromDns).distinct()
            log.i {
                "Resolved ${config.entries.size} site split entries (${hostsToResolve.size} domains) -> ${all.size} CIDRs"
            }
            all
        }
    }
}
