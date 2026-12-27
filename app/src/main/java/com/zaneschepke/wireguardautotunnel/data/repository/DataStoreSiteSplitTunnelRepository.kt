package com.zaneschepke.wireguardautotunnel.data.repository

import co.touchlab.kermit.Logger
import com.zaneschepke.wireguardautotunnel.data.DataStoreManager
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitConfig
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitMode
import com.zaneschepke.wireguardautotunnel.domain.repository.SiteSplitTunnelRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

private val log = Logger.withTag("SiteSplitTunnelRepository")

class DataStoreSiteSplitTunnelRepository(
    private val dataStoreManager: DataStoreManager,
) : SiteSplitTunnelRepository {

    private val json = Json { ignoreUnknownKeys = true }

    override val configsFlow: Flow<Map<Int, SiteSplitConfig>> =
        dataStoreManager.getFromStoreFlow(DataStoreManager.siteSplitTunnelConfigs).map { raw ->
            decodeMap(raw)
        }

    override fun configFlow(tunnelId: Int): Flow<SiteSplitConfig> =
        configsFlow.map { map -> map[tunnelId] ?: SiteSplitConfig() }

    override suspend fun getConfig(tunnelId: Int): SiteSplitConfig =
        configsFlow.first()[tunnelId] ?: SiteSplitConfig()

    override suspend fun saveConfig(tunnelId: Int, config: SiteSplitConfig) {
        val current = decodeMap(dataStoreManager.getFromStore(DataStoreManager.siteSplitTunnelConfigs))
        val updated = current.toMutableMap()
        if (config.mode == SiteSplitMode.ALL && config.entries.isEmpty()) {
            updated.remove(tunnelId)
        } else {
            updated[tunnelId] = config.copy(entries = config.entries.distinct())
        }
        persistMap(updated)
    }

    override suspend fun deleteConfig(tunnelId: Int) {
        val current = decodeMap(dataStoreManager.getFromStore(DataStoreManager.siteSplitTunnelConfigs))
        if (tunnelId !in current) return
        val updated = current.toMutableMap().apply { remove(tunnelId) }
        persistMap(updated)
    }

    private fun decodeMap(raw: String?): Map<Int, SiteSplitConfig> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, SiteSplitConfig>>(raw)
                .mapNotNull { (key, value) -> key.toIntOrNull()?.let { it to value } }
                .toMap()
        }
            .onFailure { log.e(it) { "Failed to decode site split tunnel configs" } }
            .getOrDefault(emptyMap())
    }

    private suspend fun persistMap(map: Map<Int, SiteSplitConfig>) {
        val stringKeyed = map.mapKeys { (id, _) -> id.toString() }
        val encoded = json.encodeToString(stringKeyed)
        dataStoreManager.saveToDataStore(DataStoreManager.siteSplitTunnelConfigs, encoded)
    }
}
