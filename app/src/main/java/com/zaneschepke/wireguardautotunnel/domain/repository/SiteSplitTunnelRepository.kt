package com.zaneschepke.wireguardautotunnel.domain.repository

import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitConfig
import kotlinx.coroutines.flow.Flow

interface SiteSplitTunnelRepository {
    val configsFlow: Flow<Map<Int, SiteSplitConfig>>

    fun configFlow(tunnelId: Int): Flow<SiteSplitConfig>

    suspend fun getConfig(tunnelId: Int): SiteSplitConfig

    suspend fun saveConfig(tunnelId: Int, config: SiteSplitConfig)

    suspend fun deleteConfig(tunnelId: Int)
}
