package com.zaneschepke.wireguardautotunnel.aether

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.wgtunnel.backend.model.BackendMode
import com.wgtunnel.backend.model.ProxyConfig
import com.wgtunnel.hevtunnel.TProxyService
import com.wgtunnel.parser.AmneziaConfigNormalizer
import com.zaneschepke.wireguardautotunnel.R
import com.zaneschepke.wireguardautotunnel.core.tunnel.SiteSplitResolver
import com.zaneschepke.wireguardautotunnel.core.tunnel.SiteSplitRouteCalculator
import com.zaneschepke.wireguardautotunnel.core.tunnel.TunnelProvider
import com.zaneschepke.wireguardautotunnel.domain.repository.GeneralSettingRepository
import com.zaneschepke.wireguardautotunnel.domain.repository.MonitoringSettingsRepository
import com.zaneschepke.wireguardautotunnel.domain.repository.SiteSplitTunnelRepository
import com.zaneschepke.wireguardautotunnel.domain.repository.TunnelRepository
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Runs Aether WARP (MASQUE over HTTP/3) with a saved WireGuard / AmneziaWG config as the
 * `--handshake-via` helper:
 *
 * 1. The selected config is started through the app's own userspace tunnel backend in proxy mode
 *    (netstack, no Android VpnService), exposing a local SOCKS5 listener with UDP ASSOCIATE at
 *    127.0.0.1:[HELPER_SOCKS_PORT].
 * 2. The Aether core is started with `--masque --h3 --handshake-via socks5://127.0.0.1:<port>`,
 *    so the initial HTTP/3 handshake to Cloudflare WARP leaves through that config's server
 *    (making WARP pick an exit in that config's country), and then Aether migrates the QUIC
 *    connection to the direct line at full speed while the exit stays abroad.
 * 3. A VpnService TUN captures device traffic and hev-socks5-tunnel bridges it to the Aether
 *    core's local SOCKS5 listener (127.0.0.1:[AETHER_SOCKS_PORT]).
 *
 * The app's own package is excluded from the TUN, so the Aether core and the helper's userspace
 * tunnel talk to the internet directly (no routing loop). Everything is torn down — including
 * the temporary WG/AWG userspace proxy — on disconnect or when the core exits.
 */
class AetherVpnService : VpnService(), KoinComponent {

    private val tunnelRepository: TunnelRepository by inject()
    private val generalSettingRepository: GeneralSettingRepository by inject()
    private val monitoringSettingsRepository: MonitoringSettingsRepository by inject()
    private val siteSplitTunnelRepository: SiteSplitTunnelRepository by inject()
    private val tunnelProvider: TunnelProvider by inject()

    @Volatile private var stopping = false
    private var coreProcess: Process? = null
    private var tunFd: ParcelFileDescriptor? = null
    private var worker: Thread? = null

    @Volatile private var helperTunnelId: Int? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAll("Stopped")
            stopSelf()
            return START_NOT_STICKY
        }
        if (AetherState.running) return START_STICKY
        stopping = false
        AetherState.running = true
        AetherState.status = "Starting Aether WARP…"
        AetherState.clearLog()
        startForegroundNotification()
        worker = thread(name = "aether-vpn") { runTunnel() }
        return START_STICKY
    }

    private fun runTunnel() {
        try {
            val tunnelId = AetherPrefs.helperTunnelId(this)
            val scan = AetherPrefs.scan(this)
            val noize = AetherPrefs.noize(this)
            val sni = AetherPrefs.sni(this)

            if (!Build.SUPPORTED_ABIS.contains("arm64-v8a") ||
                !Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")
            ) {
                throw IllegalStateException(
                    "Aether core is built for arm64 devices only (this device: " +
                        Build.SUPPORTED_ABIS.joinToString(),
                )
            }
            val binary = File(applicationInfo.nativeLibraryDir, "libaether.so")
            if (!binary.exists()) {
                throw IllegalStateException("Aether core binary missing: ${binary.absolutePath}")
            }

            if (tunnelId < 0) {
                throw IllegalStateException(
                    "No WireGuard/AmneziaWG config chosen as the Aether handshake helper",
                )
            }
            val tunnelConfig =
                runBlocking { tunnelRepository.getById(tunnelId) }
                    ?: throw IllegalStateException(
                        "The chosen handshake helper config no longer exists",
                    )

            val generalSettings = runBlocking { generalSettingRepository.getGeneralSettings() }
            val monitoringSettings =
                runBlocking { monitoringSettingsRepository.getMonitoringSettings() }

            // Keep AmneziaWG (version 2) fields intact, the same way normal tunnel start does.
            val runConfig = AmneziaConfigNormalizer.ensureAmneziaCompatibility(tunnelConfig.getConfig())

            AetherState.status = "Starting WG/AWG handshake helper…"
            AetherState.log("Helper config: ${tunnelConfig.name}")

            // Free the VPN interface and proxy ports from any tunnel the app had running, and
            // switch off the kill switch so the helper runs on the plain userspace proxy path
            // (the kill switch's own TUN would be revoked by our VPN interface below).
            runBlocking { tunnelProvider.stopActiveTunnels() }
            runCatching { runBlocking { tunnelProvider.disableLockDown() } }

            val proxyConfig =
                ProxyConfig(
                    socks5 =
                        ProxyConfig.Socks5(
                            host = HELPER_HOST,
                            port = HELPER_SOCKS_PORT,
                        ),
                    http = null,
                )
            val helperTunnel =
                tunnelConfig.toBackendTunnel(
                    monitoringSettings = monitoringSettings,
                    scriptsEnabled = generalSettings.tunnelScriptingEnabled,
                    generalSettings = generalSettings,
                    entry = null,
                )
            val startResult =
                runBlocking {
                    tunnelProvider.startTunnel(
                        tunnel = helperTunnel,
                        mode = BackendMode.Proxy.Standard(config = runConfig, proxyConfig = proxyConfig),
                        tunnelDnsConfig = null,
                        outerConfig = null,
                    )
                }
            if (startResult.isFailure) {
                val error = startResult.exceptionOrNull()
                throw IllegalStateException(
                    "WG/AWG handshake helper failed to start: ${error?.message ?: error}",
                )
            }
            helperTunnelId = tunnelId
            if (stopping) {
                stopAll("Stopped")
                return
            }
            AetherState.log(
                "WG/AWG handshake helper is up on socks5://$HELPER_HOST:$HELPER_SOCKS_PORT",
            )

            waitForPort(HELPER_SOCKS_PORT, 30_000, "WG/AWG handshake helper")
            if (stopping) return

            val configFile = File(filesDir, "aether.toml")
            val args =
                mutableListOf(
                    binary.absolutePath,
                    "--masque",
                    "--h3",
                    "--handshake-via",
                    "socks5://$HELPER_HOST:$HELPER_SOCKS_PORT",
                    "--bind",
                    "$AETHER_HOST:$AETHER_SOCKS_PORT",
                    "--config",
                    configFile.absolutePath,
                    "--scan",
                    scan,
                    "--noize",
                    noize,
                )
            if (sni.isNotEmpty()) {
                args += listOf("--masque-sni", sni)
            }

            AetherState.status = "Starting Aether core…"
            AetherState.log("$ " + args.joinToString(" "))
            val pb = ProcessBuilder(args).directory(filesDir).redirectErrorStream(true)
            pb.environment()["HOME"] = filesDir.absolutePath
            pb.environment()["TMPDIR"] = cacheDir.absolutePath
            pb.environment()["AETHER_NATIVE_LIB_DIR"] = applicationInfo.nativeLibraryDir
            val process = pb.start()
            coreProcess = process
            thread(name = "aether-core-log") {
                try {
                    process.inputStream.bufferedReader().forEachLine { AetherState.log(it) }
                } catch (_: Exception) {
                }
            }

            AetherState.status = "Connecting (HTTP/3 handshake via WG/AWG helper)…"
            waitForAetherSocks(process)
            if (stopping) return

            AetherState.status = "Starting VPN tunnel…"
            val siteSplitSourceId =
                if (generalSettings.isGlobalSplitTunnelEnabled) {
                    runBlocking { tunnelRepository.globalTunnelFlow.firstOrNull()?.id } ?: tunnelId
                } else {
                    tunnelId
                }
            val siteSplitConfig =
                runBlocking { siteSplitTunnelRepository.getConfig(siteSplitSourceId) }
            val vpnRoutes =
                if (siteSplitConfig.isActive) {
                    val resolved = runBlocking { SiteSplitResolver.resolve(siteSplitConfig) }
                    AetherState.log(
                        "Site split (${siteSplitConfig.mode.name}): resolved ${resolved.size} CIDRs",
                    )
                    SiteSplitRouteCalculator.computeIpv4VpnRoutes(siteSplitConfig, resolved)
                } else {
                    listOf("0.0.0.0" to 0)
                }

            val builder =
                Builder()
                    .setSession("WG Tunnel Aether")
                    .setMtu(1400)
                    .addAddress("172.19.0.1", 30)
                    .addDnsServer("1.1.1.1")
                    .addDnsServer("8.8.8.8")
            vpnRoutes.forEach { (addr, prefix) -> builder.addRoute(addr, prefix) }
            try {
                // The core and the helper run under our uid; keep our own traffic out of the TUN
                // so neither loops back into the Aether tunnel.
                builder.addDisallowedApplication(packageName)
            } catch (e: Exception) {
                AetherState.log("addDisallowedApplication failed: ${e.message}")
            }
            val tun =
                builder.establish()
                    ?: throw IllegalStateException(
                        "VPN establish() returned null. If the app cannot start its VPN service, " +
                            "allow VPN permission / background use and retry.",
                    )
            tunFd = tun

            val hevConfig = File(cacheDir, "aether-hev.yml")
            hevConfig.writeText(
                """
                tunnel:
                  name: tun0
                  mtu: 1400
                  ipv4: 172.19.0.1
                  icmp: 'reply'
                socks5:
                  port: $AETHER_SOCKS_PORT
                  address: $AETHER_HOST
                  udp: 'udp'
                  pipeline: true
                misc:
                  log-file: stderr
                  log-level: warn
                """
                    .trimIndent() + "\n",
            )
            val fd = tun.detachFd()
            tunFd = null
            var hevStarted = false
            for (attempt in 0 until 10) {
                if (TProxyService.TProxyStartService(hevConfig.absolutePath, fd)) {
                    hevStarted = true
                    break
                }
                Thread.sleep(300)
            }
            if (!hevStarted) {
                throw IllegalStateException("hev-socks5-tunnel failed to start")
            }

            AetherState.status = "Connected — Aether WARP active"
            AetherState.log(
                "VPN tunnel up; all device traffic goes to Aether SOCKS5 " +
                    "$AETHER_HOST:$AETHER_SOCKS_PORT",
            )

            // Stay alive until the core exits or the user stops us.
            val exit = process.waitFor()
            if (!stopping) {
                AetherState.log("Aether core exited with code $exit")
                stopAll("Core exited ($exit) — see log")
                stopSelf()
            }
        } catch (e: Exception) {
            if (!stopping) {
                AetherState.log("ERROR: ${e.message}")
                stopAll("Error: ${e.message}")
                stopSelf()
            }
        }
    }

    private fun waitForPort(port: Int, timeoutMs: Long, label: String) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (stopping) return
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) }
                return
            } catch (_: IOException) {
                Thread.sleep(200)
            }
        }
        throw IllegalStateException("Timed out waiting for $label on 127.0.0.1:$port")
    }

    private fun waitForAetherSocks(process: Process) {
        val deadline = System.currentTimeMillis() + 240_000
        while (System.currentTimeMillis() < deadline) {
            if (stopping) return
            if (!process.isAlive) {
                throw IllegalStateException(
                    "Aether core exited early (code ${process.exitValue()}). See log above.",
                )
            }
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", AETHER_SOCKS_PORT), 500) }
                AetherState.log("Aether SOCKS5 proxy is listening on 127.0.0.1:$AETHER_SOCKS_PORT")
                return
            } catch (_: IOException) {
                Thread.sleep(500)
            }
        }
        throw IllegalStateException(
            "Timed out waiting for Aether to connect (4 minutes). See log; try another scan profile.",
        )
    }

    @Synchronized
    private fun stopAll(status: String) {
        stopping = true
        try {
            TProxyService.TProxyStopService()
        } catch (_: Exception) {
        }
        try {
            tunFd?.close()
        } catch (_: Exception) {
        }
        tunFd = null
        coreProcess?.let { p ->
            try {
                p.destroy()
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
            } catch (_: Exception) {
            }
        }
        coreProcess = null
        val id = helperTunnelId
        helperTunnelId = null
        if (id != null) {
            try {
                runBlocking(Dispatchers.IO) { tunnelProvider.stopTunnel(id) }
                AetherState.log("WG/AWG handshake helper stopped")
            } catch (e: Exception) {
                AetherState.log("Stopping handshake helper failed: ${e.message}")
            }
        }
        AetherState.running = false
        AetherState.status = status
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    override fun onRevoke() {
        stopAll("VPN permission revoked")
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopAll("Stopped")
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val channelId = CHANNEL_ID
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Aether WARP", NotificationManager.IMPORTANCE_LOW),
        )
        val pi =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, AetherActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val notification: Notification =
            Notification.Builder(this, channelId)
                .setContentTitle("Aether WARP")
                .setContentText("MASQUE over HTTP/3 with WG/AWG handshake helper")
                .setSmallIcon(R.drawable.qs_logo)
                .setContentIntent(pi)
                .setOngoing(true)
                .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_STOP = "com.zaneschepke.wireguardautotunnel.aether.STOP"
        const val AETHER_HOST = "127.0.0.1"
        const val AETHER_SOCKS_PORT = 1819
        const val HELPER_HOST = "127.0.0.1"
        const val HELPER_SOCKS_PORT = 25350
        private const val CHANNEL_ID = "aether_warp"
        private const val NOTIFICATION_ID = 4819
    }
}
