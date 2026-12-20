package com.zaneschepke.wireguardautotunnel.aether

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.zaneschepke.wireguardautotunnel.R
import com.zaneschepke.wireguardautotunnel.domain.model.TunnelConfig
import com.zaneschepke.wireguardautotunnel.domain.repository.TunnelRepository
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Screen of the Aether WARP mode: pick a saved WireGuard/AmneziaWG config to carry the HTTP/3
 * handshake, connect, and watch the core log.
 */
class AetherActivity : AppCompatActivity(), KoinComponent {

    private val tunnelRepository: TunnelRepository by inject()

    private val bg = Color.parseColor("#07111E")
    private val surface = Color.parseColor("#0E1D31")
    private val surface2 = Color.parseColor("#16283F")
    private val outline = Color.parseColor("#2A425F")
    private val accent = Color.parseColor("#2DD4BF")
    private val textMain = Color.parseColor("#E6F1FF")
    private val textMuted = Color.parseColor("#93A9C4")
    private val onAccent = Color.parseColor("#04211D")
    private val logTextColor = Color.parseColor("#A7F3D0")

    private var tunnels: List<TunnelConfig> = emptyList()
    private var helperTunnelId: Int = -1
    private var scanIdx = 0
    private var noizeIdx = 0

    private lateinit var helperName: TextView
    private lateinit var helperSub: TextView
    private lateinit var connectButton: TextView
    private lateinit var statusText: TextView
    private lateinit var summaryText: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private var sniEdit: EditText? = null

    private var lastLogLength = -1
    private var statusSeen = ""

    private val handler = Handler(Looper.getMainLooper())

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                launchService()
            } else {
                Toast.makeText(this, "VPN permission is needed to connect", Toast.LENGTH_LONG).show()
            }
        }

    private val ticker =
        object : Runnable {
            override fun run() {
                refreshState()
                val log = AetherState.snapshot()
                if (log.length != lastLogLength) {
                    lastLogLength = log.length
                    logView.text = log
                    logScroll.post {
                        val child = logScroll.getChildAt(0) ?: return@post
                        logScroll.scrollTo(0, (child.height - logScroll.height).coerceAtLeast(0))
                    }
                }
                handler.postDelayed(this, 500)
            }
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, color: Int = textMain, bold: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fill)
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun card(content: LinearLayout): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 20, outline)
            setPadding(dp(16), dp(14), dp(16), dp(16))
            layoutParams =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                    .apply { topMargin = dp(14) }
            addView(content)
        }

    private fun sectionTitle(title: String, sub: String) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 15f, textMain, bold = true))
            addView(text(sub, 12f, textMuted).apply { setPadding(0, dp(3), 0, 0) })
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        helperTunnelId = AetherPrefs.helperTunnelId(this)
        scanIdx = AetherPrefs.SCAN_PROFILES.indexOf(AetherPrefs.scan(this)).coerceAtLeast(0)
        noizeIdx = AetherPrefs.NOIZE_PROFILES.indexOf(AetherPrefs.noize(this)).coerceAtLeast(0)

        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(22), dp(18), dp(24))
            }

        // ---- Header ----
        root.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("Aether WARP", 26f, textMain, bold = true))
                addView(
                    text(
                        "MASQUE HTTP/3 — initial handshake via a WireGuard / AmneziaWG config, " +
                            "then direct at full speed",
                        12.5f,
                        textMuted,
                    )
                        .apply { setPadding(0, dp(4), 0, 0) },
                )
                addView(
                    text(
                        "دست‌دهی اولیهٔ WARP از طریق کانفیگ انتخابی وایرگارد/آمنزیا انجام می‌شود " +
                            "و خروجی WARP در کشور آن کانفیگ می‌ماند؛ سپس ترافیک مستقیم می‌شود.",
                        11.5f,
                        textMuted,
                    )
                        .apply { setPadding(0, dp(2), 0, 0) },
                )
            },
        )

        // ---- Handshake helper config ----
        val helperRow =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(surface2, 16, outline)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener { showHelperPicker() }
                addView(
                    LinearLayout(this@AetherActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams =
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        helperName = text("Choose a config…", 16f, textMain, bold = true)
                        helperSub = text("", 12f, textMuted).apply { setPadding(0, dp(3), 0, 0) }
                        addView(helperName)
                        addView(helperSub)
                    },
                )
                addView(text("›", 26f, accent, bold = true))
            }
        root.addView(
            card(
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(
                        sectionTitle(
                            "Handshake helper (WireGuard / AmneziaWG)",
                            "The HTTP/3 handshake exits through this saved config",
                        ),
                    )
                    addView(helperRow.apply { setPadding(0, dp(12), 0, dp(12)) })
                    addView(
                        text(
                            "Tap to pick a saved config. Aether runs `--masque --h3 --handshake-via " +
                                "socks5://127.0.0.1:${AetherVpnService.HELPER_SOCKS_PORT}`: the " +
                                "userspace WG/AWG tunnel (no VPN) carries only the initial " +
                                "handshake, so WARP assigns an exit in that config's country, then " +
                                "Aether migrates to your direct line.",
                            11.5f,
                            textMuted,
                        ),
                    )
                },
            ),
        )

        // ---- Options ----
        val sniField =
            EditText(this).apply {
                hint = "auto"
                setText(AetherPrefs.sni(this@AetherActivity))
                inputType = InputType.TYPE_CLASS_TEXT
                isSingleLine = true
                setTextColor(textMain)
                setHintTextColor(textMuted)
                textSize = 13f
                background = rounded(surface2, 12, outline)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
        sniEdit = sniField
        root.addView(
            card(
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(sectionTitle("Core options", "Scan profile, obfuscation and SNI"))
                    addView(
                        text("Scan profile", 12.5f, textMuted, bold = true)
                            .apply { setPadding(0, dp(12), 0, dp(4)) },
                    )
                    addView(
                        spinner(
                            AetherPrefs.SCAN_PROFILES,
                            scanIdx,
                        ) { i ->
                            scanIdx = i
                            AetherPrefs.setScan(this@AetherActivity, AetherPrefs.SCAN_PROFILES[i])
                        },
                    )
                    addView(
                        text("Obfuscation (noize)", 12.5f, textMuted, bold = true)
                            .apply { setPadding(0, dp(10), 0, dp(4)) },
                    )
                    addView(
                        spinner(
                            AetherPrefs.NOIZE_PROFILES,
                            noizeIdx,
                        ) { i ->
                            noizeIdx = i
                            AetherPrefs.setNoize(
                                this@AetherActivity,
                                AetherPrefs.NOIZE_PROFILES[i],
                            )
                        },
                    )
                    addView(
                        text("MASQUE SNI (blank = auto)", 12.5f, textMuted, bold = true)
                            .apply { setPadding(0, dp(10), 0, dp(4)) },
                    )
                    addView(sniField)
                },
            ),
        )

        // ---- Connect ----
        connectButton =
            text("CONNECT", 16f, onAccent, bold = true).apply {
                gravity = Gravity.CENTER
                background = rounded(accent, 18)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                isClickable = true
                isFocusable = true
                letterSpacing = 0.08f
                setOnClickListener { onConnectClicked() }
            }
        root.addView(
            connectButton.apply {
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                        .apply { topMargin = dp(18) }
            },
        )
        statusText =
            text("Stopped", 16f, textMain, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            }
        root.addView(statusText)
        summaryText =
            text("", 12f, textMuted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            }
        root.addView(summaryText)

        // ---- Log ----
        logView =
            TextView(this).apply {
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(logTextColor)
                setTextIsSelectable(true)
                isFocusable = false
                isFocusableInTouchMode = false
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
        logScroll =
            ScrollView(this).apply {
                addView(logView)
                isFocusable = false
                isFocusableInTouchMode = false
                background = rounded(Color.parseColor("#040A13"), 14, outline)
                layoutParams =
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240))
            }
        root.addView(
            card(
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(sectionTitle("Core log", "Live output of the Aether core and helper"))
                    addView(logScroll.apply { setPadding(0, dp(10), 0, 0) })
                },
            ),
        )

        root.addView(
            text("Aether core v2.5.0  •  AGPL-3.0  •  arm64 only", 11f, textMuted).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(14), 0, 0)
            },
        )

        setContentView(
            ScrollView(this).apply {
                setBackgroundColor(bg)
                fitsSystemWindows = true
                addView(root)
            },
        )

        lifecycleScope.launch {
            tunnelRepository.userTunnelsFlow.collect { list ->
                tunnels = list
                updateHelperRow()
            }
        }
        updateHelperRow()
        refreshState()
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    private fun spinner(labels: List<String>, selected: Int, onPick: (Int) -> Unit): Spinner =
        Spinner(this).apply {
            adapter =
                ArrayAdapter(
                    this@AetherActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    labels,
                )
            setSelection(selected.coerceIn(0, labels.size - 1))
            background = rounded(surface2, 12, outline)
            onItemSelectedListener =
                object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(
                        parent: AdapterView<*>?,
                        view: View?,
                        position: Int,
                        id: Long,
                    ) {
                        onPick(position)
                    }

                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                }
        }

    private fun helperTunnel(): TunnelConfig? = tunnels.firstOrNull { it.id == helperTunnelId }

    private fun updateHelperRow() {
        val helper = helperTunnel()
        if (helper != null) {
            helperName.text = helper.name
            val endpoint =
                runCatching { helper.getConfig().peers.firstOrNull()?.endpoint }.getOrNull()
            helperSub.text = endpoint?.let { "Endpoint: $it" } ?: "WireGuard / AmneziaWG config"
        } else {
            helperName.text =
                if (tunnels.isEmpty()) "No configs saved yet" else "Choose a config…"
            helperSub.text =
                if (tunnels.isEmpty()) {
                    "Import a WireGuard / AmneziaWG config in WG Tunnel first"
                } else {
                    "Tap to pick the handshake helper"
                }
        }
        updateSummary()
    }

    private fun updateSummary() {
        val helper = helperTunnel()
        summaryText.text =
            buildString {
                append("HTTP/3 handshake via ")
                append(helper?.name ?: "—")
                append("  •  scan ")
                append(AetherPrefs.SCAN_PROFILES[scanIdx])
                append("  •  noize ")
                append(AetherPrefs.NOIZE_PROFILES[noizeIdx])
            }
    }

    private fun showHelperPicker() {
        if (tunnels.isEmpty()) {
            Toast.makeText(
                    this,
                    "No saved WireGuard / AmneziaWG configs yet. Import one in WG Tunnel first.",
                    Toast.LENGTH_LONG,
                )
                .show()
            return
        }
        val labels =
            tunnels.map { t ->
                val endpoint = runCatching { t.getConfig().peers.firstOrNull()?.endpoint }.getOrNull()
                if (endpoint.isNullOrBlank()) t.name else "${t.name}  —  $endpoint"
            }
        val checked =
            tunnels.indexOfFirst { it.id == helperTunnelId }.takeIf { it >= 0 } ?: -1
        AlertDialog.Builder(this)
            .setTitle("Handshake helper config")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                val picked = tunnels[which]
                helperTunnelId = picked.id
                AetherPrefs.setHelperTunnelId(this, picked.id)
                updateHelperRow()
                dialog.dismiss()
                if (AetherState.running) {
                    Toast.makeText(
                            this,
                            "Restart the connection to apply the new helper config",
                            Toast.LENGTH_SHORT,
                        )
                        .show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun onConnectClicked() {
        if (AetherState.running) {
            startService(Intent(this, AetherVpnService::class.java).setAction(AetherVpnService.ACTION_STOP))
            return
        }
        if (helperTunnel() == null) {
            Toast.makeText(this, "Pick a WireGuard / AmneziaWG config for the handshake first", Toast.LENGTH_LONG)
                .show()
            showHelperPicker()
            return
        }
        AetherPrefs.setSni(this, sniEdit?.text?.toString().orEmpty())
        updateSummary()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            vpnPermissionLauncher.launch(prepare)
        } else {
            launchService()
        }
    }

    private fun launchService() {
        ContextCompat.startForegroundService(this, Intent(this, AetherVpnService::class.java))
        refreshState()
    }

    private fun refreshState() {
        val running = AetherState.running
        val status = AetherState.status
        if (status != statusSeen) {
            statusSeen = status
            statusText.text = status
        }
        val label = if (running) "DISCONNECT" else "CONNECT"
        if (connectButton.text.toString() != label) {
            connectButton.text = label
            connectButton.background =
                rounded(if (running) Color.parseColor("#FB7185") else accent, 18)
        }
    }
}
