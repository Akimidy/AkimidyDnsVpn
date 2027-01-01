package com.akimidy.dnsvpn

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.akimidy.dnsvpn.account.AccountStore
import com.akimidy.dnsvpn.account.VpnAccount
import com.akimidy.dnsvpn.vpn.VpnStatus
import com.akimidy.dnsvpn.vpn.VpnTunnelService

class MainActivity : Activity() {
    private val backgroundColor = Color.rgb(7, 15, 29)
    private val cardColor = Color.rgb(17, 31, 49)
    private val accentColor = Color.rgb(87, 220, 191)
    private val protocols = listOf("vless", "vmess", "trojan")
    private val paths = listOf("/vless", "/vmess", "/trojan")
    private val dnsModes = listOf("udp", "doh", "dot")

    private lateinit var nameField: EditText
    private lateinit var domainField: EditText
    private lateinit var serverAddressField: EditText
    private lateinit var serverPortField: EditText
    private lateinit var pubkeyField: EditText
    private lateinit var protocolSpinner: Spinner
    private lateinit var idField: EditText
    private lateinit var pathSpinner: Spinner
    private lateinit var hostField: EditText
    private lateinit var resolversField: EditText
    private lateinit var dnsModeSpinner: Spinner
    private lateinit var dohField: EditText
    private lateinit var dotField: EditText
    private lateinit var muxCheck: CheckBox
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private val ui = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            val st = VpnStatus.state
            status.text = if (VpnStatus.resolver.isBlank()) st else "$st  ·  ${VpnStatus.resolver}"
            logView.text = VpnStatus.logText().lineSequence().toList().takeLast(5)
                .joinToString("\n").ifBlank { "Waiting for connection activity…" }
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(36))
            background = shape(backgroundColor, 0)
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        scroll.addView(root)
        setContentView(scroll)

        root.addView(label("SECURE TUNNEL  /  V2RAY OVER DNS", 12f, accentColor).apply {
            setPadding(0, 0, 0, dp(8))
        })
        root.addView(label("Akimidy VPN", 30f, Color.WHITE).apply {
            setPadding(0, 0, 0, dp(4))
        })
        root.addView(label("Route device traffic through VLESS, VMess, or Trojan over your DNS tunnel.",
            14f, Color.rgb(169, 184, 203)).apply {
            setPadding(0, 0, 0, dp(18))
        })

        val connectionCard = section("CONNECTION", "Whole-device VPN · this app is excluded")
        status = label(VpnStatus.state, 20f, Color.WHITE)
        connectionCard.addView(status)
        root.addView(connectionCard, cardParams())

        val logCard = section("LIVE LOG", "Latest tunnel and health-check events")
        logView = label("Waiting for connection activity…", 12f, Color.rgb(190, 207, 224)).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        logCard.addView(logView)
        root.addView(logCard, cardParams())

        val accountCard = section("ACCOUNT", "Name and DNS tunnel identity")
        nameField = edit(accountCard, "Account name", "My account")
        domainField = edit(accountCard, "DNSTT tunnel domain", "", "tunnel.yourdomain.com")
        pubkeyField = edit(accountCard, "DNSTT public key (hex)", "", "Text from /etc/dnstt/server.pub")
        root.addView(accountCard, cardParams())

        val endpointCard = section("DNSTT FORWARDING TARGET", "Must match the TCP destination configured on your DNSTT server.")
        serverAddressField = edit(endpointCard, "Target address", "127.0.0.1", "V2Ray listener, mux, or IP")
        serverPortField = edit(endpointCard, "Target port", "80", "For example: 443", InputType.TYPE_CLASS_NUMBER)
        root.addView(endpointCard, cardParams())

        val protocolCard = section("PROTOCOL", "Credentials and WebSocket routing")
        protocolSpinner = spinner(protocolCard, "Protocol", protocols)
        idField = edit(protocolCard, "UUID or Trojan password", "", "Account credential")
        pathSpinner = spinner(protocolCard, "WebSocket path (must match server)", paths)
        hostField = edit(protocolCard, "WebSocket Host header (optional)", "", "Defaults to the tunnel domain")
        root.addView(protocolCard, cardParams())

        val dnsCard = section("DNS TRANSPORT", "Choose how DNSTT reaches your server")
        resolversField = edit(dnsCard, "UDP resolvers (comma-separated)", "8.8.8.8:53, 1.1.1.1:53, 9.9.9.9:53")
        dnsModeSpinner = spinner(dnsCard, "DNS transport", dnsModes)
        dohField = edit(dnsCard, "DoH URL (only for DoH)", "https://dns.google/dns-query")
        dotField = edit(dnsCard, "DoT host:port (only for DoT)", "dns.google:853")
        root.addView(dnsCard, cardParams())

        val advancedCard = section("ADVANCED", "Optional Xray transport setting")
        muxCheck = CheckBox(this).apply {
            text = "Enable Xray mux"
            setTextColor(Color.WHITE)
            isChecked = false
            buttonTintList = android.content.res.ColorStateList.valueOf(accentColor)
        }
        advancedCard.addView(muxCheck)
        root.addView(advancedCard, cardParams())

        val paste = actionButton("Paste account JSON", accentColor)
        root.addView(paste, buttonParams())
        paste.setOnClickListener { importFromClipboard() }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val save = actionButton("Save account", Color.rgb(40, 61, 83))
        controls.addView(save, rowButtonParams())
        save.setOnClickListener {
            val account = readAccount()
            val error = account.validate()
            if (error != null) { showError(error); return@setOnClickListener }
            AccountStore(this).save(account)
            Toast.makeText(this, "Account saved", Toast.LENGTH_SHORT).show()
        }

        val start = actionButton("Connect", accentColor, Color.rgb(6, 28, 30))
        controls.addView(start, rowButtonParams())
        start.setOnClickListener {
            val account = readAccount()
            val error = account.validate()
            if (error != null) { showError(error); return@setOnClickListener }
            AccountStore(this).save(account)
            val prepare = VpnService.prepare(this)
            if (prepare != null) startActivityForResult(prepare, 1001) else startVpn(account)
        }
        root.addView(controls, buttonParams())

        val stop = actionButton("Disconnect", Color.rgb(63, 39, 51))
        root.addView(stop, buttonParams())
        stop.setOnClickListener {
            startService(Intent(this, VpnTunnelService::class.java).setAction(VpnTunnelService.ACTION_STOP))
        }

        val utilityRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val battery = actionButton("Battery settings", Color.rgb(40, 61, 83))
        utilityRow.addView(battery, rowButtonParams())
        battery.setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (ignored: Exception) { Toast.makeText(this, "Open battery settings manually", Toast.LENGTH_LONG).show() }
        }

        val logButton = actionButton("Full log", Color.rgb(40, 61, 83))
        utilityRow.addView(logButton, rowButtonParams())
        logButton.setOnClickListener { showLog() }
        root.addView(utilityRow, buttonParams())

        AccountStore(this).load()?.let { fill(it) }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001)
        }
    }

    override fun onResume() {
        super.onResume()
        ui.post(refresh)
    }

    override fun onPause() {
        ui.removeCallbacks(refresh)
        super.onPause()
    }

    private fun fill(a: VpnAccount) {
        nameField.setText(a.name); domainField.setText(a.domain); pubkeyField.setText(a.pubkey)
        serverAddressField.setText(a.serverAddress); serverPortField.setText(a.serverPort.toString())
        idField.setText(a.id); hostField.setText(a.host)
        resolversField.setText(a.resolvers.joinToString(", "))
        dohField.setText(a.dohUrl); dotField.setText(a.dotHost); muxCheck.isChecked = a.muxEnabled
        protocolSpinner.setSelection(protocols.indexOf(a.protocol).coerceAtLeast(0))
        pathSpinner.setSelection(paths.indexOf(a.path).coerceAtLeast(0))
        dnsModeSpinner.setSelection(dnsModes.indexOf(a.dnsMode).coerceAtLeast(0))
    }

    private fun importFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) { status.text = "Clipboard is empty."; return }
        try {
            val account = VpnAccount.fromJson(text.trim())
            fill(account)
            status.text = account.validate() ?: "Imported. Press Save account, then Connect."
        } catch (e: Exception) {
            status.text = "That text is not a valid account JSON."
        }
    }

    private fun showLog() {
        val view = TextView(this).apply {
            text = VpnStatus.logText().ifBlank { "No log yet." }
            textSize = 11f
            setTextColor(Color.rgb(17, 31, 49))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextIsSelectable(true)
        }
        val box = ScrollView(this).apply { addView(view) }
        val logRefresh = object : Runnable {
            override fun run() {
                view.text = VpnStatus.logText().ifBlank { "No log yet." }
                ui.postDelayed(this, 1000)
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Log")
            .setView(box)
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("log", VpnStatus.logText()))
                Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .create()
        dialog.setOnDismissListener { ui.removeCallbacks(logRefresh) }
        dialog.show()
        ui.post(logRefresh)
    }

    private fun showError(message: String) {
        VpnStatus.log(message)
        VpnStatus.set(message, "")
    }

    private fun readAccount() = VpnAccount(
        name = nameField.text.toString().trim().ifBlank { "My account" },
        serverAddress = serverAddressField.text.toString().trim(),
        serverPort = serverPortField.text.toString().trim().toIntOrNull() ?: -1,
        domain = domainField.text.toString().trim(),
        pubkey = pubkeyField.text.toString().trim(),
        resolvers = resolversField.text.toString().split(",").map { it.trim() }.filter { it.isNotBlank() },
        protocol = protocolSpinner.selectedItem.toString(),
        id = idField.text.toString().trim(),
        path = pathSpinner.selectedItem.toString(),
        host = hostField.text.toString().trim(),
        dnsMode = dnsModeSpinner.selectedItem.toString(),
        dohUrl = dohField.text.toString().trim(),
        dotHost = dotField.text.toString().trim(),
        muxEnabled = muxCheck.isChecked
    )

    private fun startVpn(account: VpnAccount) {
        val intent = Intent(this, VpnTunnelService::class.java)
            .setAction(VpnTunnelService.ACTION_START)
            .putExtra(VpnTunnelService.EXTRA_ACCOUNT_JSON, account.toJson().toString())
        startForegroundService(intent)
        VpnStatus.set("Starting...", "")
        status.text = "Starting..."
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001 && resultCode == RESULT_OK) {
            AccountStore(this).load()?.let { startVpn(it) }
        } else if (requestCode == 1001) {
            showError("VPN permission was not granted.")
        }
    }

    private fun edit(
        root: LinearLayout,
        label: String,
        value: String,
        hint: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT
    ): EditText {
        root.addView(label(label, 13f, Color.rgb(195, 209, 224)).apply {
            setPadding(0, dp(10), 0, dp(3))
        })
        val field = EditText(this).apply {
            setText(value)
            this.hint = hint
            this.inputType = inputType
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(126, 145, 167))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minLines = 1
            maxLines = if (inputType == InputType.TYPE_CLASS_TEXT) 3 else 1
            background = shape(Color.rgb(10, 21, 36), dp(12), Color.rgb(47, 68, 91))
        }
        root.addView(field, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) })
        return field
    }

    private fun spinner(root: LinearLayout, label: String, values: List<String>): Spinner {
        root.addView(label(label, 13f, Color.rgb(195, 209, 224)).apply {
            setPadding(0, dp(10), 0, dp(3))
        })
        val s = Spinner(this).apply {
            background = shape(Color.rgb(10, 21, 36), dp(12), Color.rgb(47, 68, 91))
            setPadding(dp(8), 0, dp(8), 0)
            adapter = object : ArrayAdapter<String>(
                this@MainActivity, android.R.layout.simple_spinner_item, values
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    (super.getView(position, convertView, parent) as TextView).apply {
                        setTextColor(Color.WHITE)
                        textSize = 15f
                    }

                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                    (super.getDropDownView(position, convertView, parent) as TextView).apply {
                        setTextColor(Color.rgb(17, 31, 49))
                    }
            }.apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        root.addView(s, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { bottomMargin = dp(4) })
        return s
    }

    private fun section(title: String, subtitle: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(cardColor, dp(18))
            setPadding(dp(16), dp(14), dp(16), dp(16))
            addView(label(title, 12f, accentColor).apply {
                letterSpacing = 0.08f
            })
            addView(label(subtitle, 13f, Color.rgb(155, 174, 196)).apply {
                setPadding(0, dp(4), 0, dp(8))
            })
        }

    private fun label(text: String, size: Float, color: Int) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        includeFontPadding = false
    }

    private fun actionButton(text: String, color: Int, textColor: Int = Color.WHITE) =
        Button(this).apply {
            this.text = text
            this.textSize = 13f
            isAllCaps = false
            setTextColor(textColor)
            background = shape(color, dp(14))
            minHeight = dp(48)
            stateListAnimator = null
        }

    private fun shape(color: Int, radius: Int, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
            stroke?.let { setStroke(dp(1), it) }
        }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(12) }

    private fun buttonParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(5); bottomMargin = dp(5) }

    private fun rowButtonParams() = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
    ).apply { marginEnd = dp(6) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
