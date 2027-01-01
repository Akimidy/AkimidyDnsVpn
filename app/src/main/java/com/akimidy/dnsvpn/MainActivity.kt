sed -n '1,260p' app/src/main/java/com/akimidy/dnsvpn/MainActivity.kt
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
import android.view.ViewGroup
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
            status.text = if (VpnStatus.resolver.isBlank()) st else "$st\nResolver: ${VpnStatus.resolver}"
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 24, 28, 24)
        }
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(TextView(this).apply { text = "Akimidy DNS VPN"; textSize = 26f })
        status = TextView(this).apply { text = VpnStatus.state; textSize = 16f }
        root.addView(status)
        logView = TextView(this).apply { text = "Log"; textSize = 12f }
        root.addView(logView)

        val paste = Button(this).apply { text = "Paste account JSON from clipboard" }
        root.addView(paste)
        paste.setOnClickListener { importFromClipboard() }

        nameField = edit(root, "Account name", "My account")
        domainField = edit(root, "Server address (DNSTT domain)", "", "tunnel.yourdomain.com")
        
        serverAddressField = edit(root, "Server Address", "127.0.0.1", "127.0.0.1")
        serverPortField = edit(root, "Server Port", "80", "80")
        pubkeyField = edit(root, "DNSTT public key (hex)", "", "text from /etc/dnstt/server.pub")
        protocolSpinner = spinner(root, "Protocol", protocols)
        idField = edit(root, "UUID or Trojan password", "", "account UUID")
        pathSpinner = spinner(root, "WebSocket path (must match the protocol)", paths)
        hostField = edit(root, "WebSocket Host header (optional)", "")
        resolversField = edit(root, "UDP resolvers (comma-separated)", "8.8.8.8:53, 1.1.1.1:53, 9.9.9.9:53")
        dnsModeSpinner = spinner(root, "DNS transport", dnsModes)
        dohField = edit(root, "DoH URL (only if DoH)", "https://dns.google/dns-query")
        dotField = edit(root, "DoT host:port (only if DoT)", "dns.google:853")
        muxCheck = CheckBox(this).apply { text = "Enable Xray mux"; isChecked = false }
        root.addView(muxCheck)

        val save = Button(this).apply { text = "Save account" }
        root.addView(save)
        save.setOnClickListener {
            val account = readAccount()
            val error = account.validate()
            if (error != null) { status.text = error; return@setOnClickListener }
            AccountStore(this).save(account)
            Toast.makeText(this, "Account saved", Toast.LENGTH_SHORT).show()
        }

        val start = Button(this).apply { text = "Connect" }
        root.addView(start)
        start.setOnClickListener {
            val account = readAccount()
            val error = account.validate()
            if (error != null) { status.text = error; return@setOnClickListener }
            AccountStore(this).save(account)
            val prepare = VpnService.prepare(this)
            if (prepare != null) startActivityForResult(prepare, 1001) else startVpn(account)
        }

        val stop = Button(this).apply { text = "Disconnect" }
        root.addView(stop)
        stop.setOnClickListener {
            startService(Intent(this, VpnTunnelService::class.java).setAction(VpnTunnelService.ACTION_STOP))
        }

        val battery = Button(this).apply { text = "Battery settings (allow background use)" }
        root.addView(battery)
        battery.setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (ignored: Exception) { Toast.makeText(this, "Open battery settings manually", Toast.LENGTH_LONG).show() }
        }

        val logButton = Button(this).apply { text = "Show log" }
        root.addView(logButton)
        logButton.setOnClickListener { showLog() }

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
            setPadding(24, 16, 24, 16)
            setTextIsSelectable(true)
        }
        val box = ScrollView(this).apply { addView(view) }
        AlertDialog.Builder(this)
            .setTitle("Log")
            .setView(box)
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("log", VpnStatus.logText()))
                Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun readAccount() = VpnAccount(
        name = nameField.text.toString().trim().ifBlank { "My account" },
                serverAddress = serverAddressField.text.toString().trim().ifBlank { "127.0.0.1" },
        serverPort = serverPortField.text.toString().trim().toIntOrNull() ?: 80,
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
        status.text = "Starting..."
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001 && resultCode == RESULT_OK) {
            AccountStore(this).load()?.let { startVpn(it) }
        } else if (requestCode == 1001) {
            status.text = "VPN permission was not granted."
        }
    }

    private fun edit(root: LinearLayout, label: String, value: String, hint: String = ""): EditText {
        root.addView(TextView(this).apply { text = label; textSize = 14f })
        val field = EditText(this).apply {
            setText(value)
            this.hint = hint
            minLines = 1
            maxLines = 3
        }
        root.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return field
    }

    private fun spinner(root: LinearLayout, label: String, values: List<String>): Spinner {
        root.addView(TextView(this).apply { text = label; textSize = 14f })
        val s = Spinner(this)
        s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, values)
        root.addView(s)
        return s
    }
}
