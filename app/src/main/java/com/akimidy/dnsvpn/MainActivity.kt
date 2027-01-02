package com.akimidy.dnsvpn

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.ClipData
import android.net.Uri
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
import com.akimidy.dnsvpn.account.SavedProfile
import com.akimidy.dnsvpn.account.VpnAccount
import com.akimidy.dnsvpn.config.ConfigFileCodec
import com.akimidy.dnsvpn.vpn.ConnectionHistory
import com.akimidy.dnsvpn.vpn.VpnStatus
import com.akimidy.dnsvpn.vpn.VpnTunnelService
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.concurrent.Executors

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
    private lateinit var lockedNotice: TextView
    private lateinit var connectButton: Button
    private lateinit var profilesContainer: LinearLayout
    private val lockableViews = mutableListOf<View>()
    private var selectedExpiryMillis: Long = AccountStore.NO_EXPIRY
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var pendingExport: ByteArray? = null
    private val refresh = object : Runnable {
        override fun run() {
            status.text = VpnStatus.state
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingExport = savedInstanceState?.getByteArray(STATE_PENDING_EXPORT)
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
        root.addView(label("Akimidy tunnel", 30f, Color.WHITE).apply {
            setPadding(0, 0, 0, dp(4))
        })
        root.addView(label("Route device traffic through VLESS, VMess, or Trojan over your DNS tunnel.",
            14f, Color.rgb(169, 184, 203)).apply {
            setPadding(0, 0, 0, dp(18))
        })

        val connectionCard = section("CONNECTION", "Whole-device VPN · this app is excluded")
        status = label(VpnStatus.state, 20f, Color.WHITE)
        connectionCard.addView(status)
        lockedNotice = label("", 14f, accentColor).apply {
            visibility = View.GONE
            setPadding(0, dp(12), 0, 0)
        }
        connectionCard.addView(lockedNotice)
        root.addView(connectionCard, cardParams())

        val profilesCard = section("PROFILES", "Select a saved tunnel or create another")
        profilesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        profilesCard.addView(profilesContainer)
        val newProfile = actionButton("＋  Add profile", Color.rgb(40, 61, 83))
        profilesCard.addView(newProfile, buttonParams())
        newProfile.setOnClickListener {
            AccountStore(this).select(null)
            clearEditor()
            syncLockedProfileUi()
            renderProfiles()
            status.text = "New profile"
        }
        root.addView(profilesCard, cardParams())

        val accountCard = section("ACCOUNT", "Name and DNS tunnel identity")
        nameField = edit(accountCard, "Account name", "My account")
        domainField = edit(accountCard, "DNSTT tunnel domain", "", "tunnel.yourdomain.com")
        pubkeyField = edit(accountCard, "DNSTT public key (hex)", "", "Text from /etc/dnstt/server.pub")
        lockableViews += accountCard
        root.addView(accountCard, cardParams())

        val endpointCard = section("DNSTT FORWARDING TARGET", "Must match the TCP destination configured on your DNSTT server.")
        serverAddressField = edit(endpointCard, "Target address", "127.0.0.1", "V2Ray listener, mux, or IP")
        serverPortField = edit(endpointCard, "Target port", "80", "For example: 443", InputType.TYPE_CLASS_NUMBER)
        lockableViews += endpointCard
        root.addView(endpointCard, cardParams())

        val protocolCard = section("PROTOCOL", "Credentials and WebSocket routing")
        protocolSpinner = spinner(protocolCard, "Protocol", protocols)
        idField = edit(protocolCard, "UUID or Trojan password", "", "Account credential")
        pathSpinner = spinner(protocolCard, "WebSocket path (must match server)", paths)
        hostField = edit(protocolCard, "WebSocket Host header (optional)", "", "Defaults to the tunnel domain")
        lockableViews += protocolCard
        root.addView(protocolCard, cardParams())

        val dnsCard = section("DNS TRANSPORT", "Choose how DNSTT reaches your server")
        resolversField = edit(dnsCard, "UDP resolvers (comma-separated)", "8.8.8.8:53, 1.1.1.1:53, 9.9.9.9:53")
        dnsModeSpinner = spinner(dnsCard, "DNS transport", dnsModes)
        dohField = edit(dnsCard, "DoH URL (only for DoH)", "https://dns.google/dns-query")
        dotField = edit(dnsCard, "DoT host:port (only for DoT)", "dns.google:853")
        lockableViews += dnsCard
        root.addView(dnsCard, cardParams())

        val advancedCard = section("ADVANCED", "Optional Xray transport setting")
        muxCheck = CheckBox(this).apply {
            text = "Enable Xray mux"
            setTextColor(Color.WHITE)
            isChecked = false
            buttonTintList = android.content.res.ColorStateList.valueOf(accentColor)
        }
        advancedCard.addView(muxCheck)
        lockableViews += advancedCard
        root.addView(advancedCard, cardParams())

        val paste = actionButton("Paste account JSON", accentColor)
        lockableViews += paste
        root.addView(paste, buttonParams())
        paste.setOnClickListener { importFromClipboard() }

        val importRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val importFile = actionButton("Import file / cloud", Color.rgb(40, 61, 83))
        importRow.addView(importFile, rowButtonParams())
        importFile.setOnClickListener { chooseConfigFile() }
        val importUrl = actionButton("Import cloud config", Color.rgb(40, 61, 83))
        importRow.addView(importUrl, rowButtonParams())
        importUrl.setOnClickListener { promptConfigUrl() }
        root.addView(importRow, buttonParams())

        val exportRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val exportFile = actionButton("Export file", accentColor, Color.rgb(6, 28, 30))
        lockableViews += exportFile
        exportRow.addView(exportFile, rowButtonParams())
        exportFile.setOnClickListener { beginConfigExport(cloud = false) }
        val exportCloud = actionButton("Export cloud link", accentColor, Color.rgb(6, 28, 30))
        lockableViews += exportCloud
        exportRow.addView(exportCloud, rowButtonParams())
        exportCloud.setOnClickListener { beginConfigExport(cloud = true) }
        root.addView(exportRow, buttonParams())

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val save = actionButton("Save profile", Color.rgb(40, 61, 83))
        lockableViews += save
        controls.addView(save, rowButtonParams())
        save.setOnClickListener {
            val account = readAccount()
            val error = account.validate()
            if (error != null) { showError(error); return@setOnClickListener }
            AccountStore(this).save(account)
            syncLockedProfileUi()
            renderProfiles()
            Toast.makeText(this, "Account saved", Toast.LENGTH_SHORT).show()
        }

        connectButton = actionButton("Connect", accentColor, Color.rgb(6, 28, 30))
        controls.addView(connectButton, rowButtonParams())
        connectButton.setOnClickListener {
            val store = AccountStore(this)
            val account = if (store.isLocked()) {
                if (store.isExpired()) {
                    showError("This locked configuration has expired.")
                    return@setOnClickListener
                }
                try {
                    store.load() ?: run {
                        showError("The locked configuration is missing.")
                        return@setOnClickListener
                    }
                } catch (e: Exception) {
                    showError("Could not unlock saved profile: ${e.message ?: "storage error"}")
                    return@setOnClickListener
                }
            } else {
                val entered = readAccount()
                val error = entered.validate()
                if (error != null) { showError(error); return@setOnClickListener }
                store.save(entered)
                renderProfiles()
                entered
            }
            val prepare = VpnService.prepare(this)
            if (prepare != null) startActivityForResult(prepare, 1001) else startVpn(account)
        }
        root.addView(controls, buttonParams())

        val stop = actionButton("Disconnect", Color.rgb(63, 39, 51))
        root.addView(stop, buttonParams())
        stop.setOnClickListener {
            startService(Intent(this, VpnTunnelService::class.java).setAction(VpnTunnelService.ACTION_STOP))
        }

        val utilityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val historyButton = actionButton("Connection history", Color.rgb(40, 61, 83))
        utilityRow.addView(historyButton, rowButtonParams())
        historyButton.setOnClickListener { showConnectionHistory() }
        val battery = actionButton("Battery settings", Color.rgb(40, 61, 83))
        utilityRow.addView(battery, rowButtonParams())
        battery.setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (ignored: Exception) { Toast.makeText(this, "Open battery settings manually", Toast.LENGTH_LONG).show() }
        }

        root.addView(utilityRow, buttonParams())

        try {
            val store = AccountStore(this)
            if (!store.isLocked()) store.load()?.let(::fill)
            syncLockedProfileUi()
            renderProfiles()
        } catch (e: Exception) {
            showError("Could not load saved profile: ${e.message ?: "storage error"}")
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001)
        }
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        ui.post(refresh)
        syncLockedProfileUi()
        renderProfiles()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> getSharedUri(intent)
            else -> null
        }
        if (uri != null) {
            readConfigFile(uri)
        } else if (intent?.action == Intent.ACTION_SEND) {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let(::handleConfigText)
        }
    }

    @Suppress("DEPRECATION")
    private fun getSharedUri(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra(Intent.EXTRA_STREAM)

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

    private fun clearEditor() {
        fill(VpnAccount(name = "", domain = "", pubkey = "", id = ""))
    }

    private fun renderProfiles() {
        if (!::profilesContainer.isInitialized) return
        val store = AccountStore(this)
        val selectedId = store.selectedProfile()?.id
        profilesContainer.removeAllViews()
        val profiles = store.profiles()
        if (profiles.isEmpty()) {
            profilesContainer.addView(label("No saved profiles yet.", 14f, Color.rgb(169, 184, 203)))
            return
        }
        profiles.forEach { profile ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = shape(
                    if (profile.id == selectedId) Color.rgb(36, 61, 80) else Color.rgb(10, 21, 36),
                    dp(14),
                    if (profile.id == selectedId) accentColor else Color.rgb(47, 68, 91)
                )
                setPadding(dp(14), dp(10), dp(8), dp(10))
            }
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            details.addView(label(profile.name, 16f, Color.WHITE))
            val detail = when {
                profile.locked && profile.expiresAtMillis != AccountStore.NO_EXPIRY ->
                    "Locked · expires ${DateFormat.getDateInstance().format(Date(profile.expiresAtMillis))}"
                profile.locked -> "Locked"
                else -> "Saved profile"
            }
            details.addView(label(detail, 12f, Color.rgb(155, 174, 196)).apply {
                setPadding(0, dp(4), 0, 0)
            })
            row.addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val remove = actionButton("×", Color.rgb(63, 39, 51)).apply {
                minWidth = dp(42)
                minHeight = dp(42)
                textSize = 20f
            }
            row.addView(remove)
            row.setOnClickListener { selectProfile(profile) }
            remove.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Remove profile?")
                    .setMessage("Remove “${profile.name}” from this device?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove") { _, _ ->
                        store.delete(profile.id)
                        if (selectedId == profile.id) {
                            clearEditor()
                            syncLockedProfileUi()
                        }
                        renderProfiles()
                    }
                    .show()
            }
            profilesContainer.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }
    }

    private fun selectProfile(profile: SavedProfile) {
        try {
            val store = AccountStore(this)
            store.select(profile.id)
            if (profile.locked) clearEditor() else store.load()?.let(::fill)
            syncLockedProfileUi()
            renderProfiles()
        } catch (e: Exception) {
            showConfigMessage("Could not select profile: ${e.message ?: "storage error"}")
        }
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

    private fun chooseConfigFile() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"),
            REQUEST_IMPORT_FILE
        )
    }

    private fun beginConfigExport(cloud: Boolean) {
        val store = AccountStore(this)
        val account = if (store.isLocked()) {
            try {
                store.load() ?: run {
                    showConfigMessage("The selected profile is unavailable.")
                    return
                }
            } catch (e: Exception) {
                showConfigMessage("Could not load profile: ${e.message ?: "storage error"}")
                return
            }
        } else readAccount()
        val error = account.validate()
        if (error != null) {
            showError(error)
            return
        }
        if (!store.isLocked()) {
            store.save(account)
            syncLockedProfileUi()
            renderProfiles()
        }
        val name = account.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_').take(48).ifBlank { "akimidy-tunnel" }
        promptExportOptions(name, cloud, account)
    }

    private fun promptExportOptions(fileName: String, cloud: Boolean, account: VpnAccount) {
        val outputName = editText(fileName).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setSingleLine()
        }
        val lockConfig = CheckBox(this).apply {
            text = "Lock configuration after import"
            isChecked = true
            setTextColor(Color.rgb(17, 31, 49))
        }
        val protectWithPassword = CheckBox(this).apply {
            text = "Require a password to import"
            isChecked = true
            setTextColor(Color.rgb(17, 31, 49))
        }
        val setExpiry = CheckBox(this).apply {
            text = "Set an expiry date"
            setTextColor(Color.rgb(17, 31, 49))
        }
        val expiryButton = Button(this).apply {
            text = "Choose expiry date"
            isAllCaps = false
            isEnabled = false
        }
        selectedExpiryMillis = AccountStore.NO_EXPIRY
        lockConfig.setOnCheckedChangeListener { _, checked ->
            setExpiry.isEnabled = checked
            if (!checked) {
                setExpiry.isChecked = false
                selectedExpiryMillis = AccountStore.NO_EXPIRY
            }
        }
        setExpiry.setOnCheckedChangeListener { _, checked ->
            expiryButton.isEnabled = checked
            if (!checked) {
                selectedExpiryMillis = AccountStore.NO_EXPIRY
                expiryButton.text = "Choose expiry date"
            } else if (selectedExpiryMillis == AccountStore.NO_EXPIRY) {
                showExpiryPicker(expiryButton)
            }
        }
        expiryButton.setOnClickListener { showExpiryPicker(expiryButton) }
        val password = passwordField("At least 8 characters")
        val confirmation = passwordField("Re-enter password")
        val token = passwordField("GitHub token with gist permission").apply {
            visibility = if (cloud) View.VISIBLE else View.GONE
        }
        val cloudNotice = label(
            "Creates an unlisted GitHub Gist. Anyone with its link can download the file; protect it with a password before sharing.",
            13f, Color.rgb(80, 95, 110)
        ).apply {
            visibility = if (cloud) View.VISIBLE else View.GONE
            setPadding(0, dp(4), 0, dp(8))
        }
        password.visibility = View.VISIBLE
        confirmation.visibility = View.VISIBLE
        protectWithPassword.setOnCheckedChangeListener { _, checked ->
            password.visibility = if (checked) View.VISIBLE else View.GONE
            confirmation.visibility = if (checked) View.VISIBLE else View.GONE
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(label("File name", 13f, Color.rgb(80, 95, 110)))
            addView(outputName)
            addView(lockConfig)
            addView(protectWithPassword)
            addView(setExpiry)
            addView(expiryButton)
            addView(label(
                "Locked profiles hide configuration settings. Expiry blocks future connections.",
                13f, Color.rgb(80, 95, 110)
            ).apply { setPadding(0, dp(4), 0, dp(8)) })
            addView(password)
            addView(confirmation)
            addView(cloudNotice)
            addView(token)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (cloud) "Export cloud config" else "Export profile")
            .setView(content)
            .setPositiveButton(if (cloud) "Upload" else "Save file", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val entered = password.text.toString()
                if (protectWithPassword.isChecked && entered.length < 8) {
                    password.error = "Use at least 8 characters"
                    return@setOnClickListener
                }
                if (protectWithPassword.isChecked && entered != confirmation.text.toString()) {
                    confirmation.error = "Passwords do not match"
                    return@setOnClickListener
                }
                if (cloud && token.text.isNullOrBlank()) {
                    token.error = "Enter a GitHub token with gist permission"
                    return@setOnClickListener
                }
                val key = if (protectWithPassword.isChecked) entered.toCharArray() else null
                try {
                    val expiry = if (setExpiry.isChecked) selectedExpiryMillis else AccountStore.NO_EXPIRY
                    if (setExpiry.isChecked &&
                        (expiry == AccountStore.NO_EXPIRY || expiry <= System.currentTimeMillis())) {
                        showError("Choose an expiry date in the future.")
                        return@setOnClickListener
                    }
                    val payload = JSONObject()
                        .put("format", PROFILE_FILE_FORMAT)
                        .put("version", LOCKED_PAYLOAD_VERSION)
                        .put("locked", lockConfig.isChecked)
                        .put("expiresAt", if (lockConfig.isChecked) expiry else AccountStore.NO_EXPIRY)
                        .put("account", account.toJson())
                    val bytes = if (key != null) ConfigFileCodec.encrypt(payload.toString(), key)
                        else payload.toString().toByteArray(Charsets.UTF_8)
                    val safeName = safeExportFileName(outputName.text.toString())
                    if (cloud) {
                        dialog.dismiss()
                        status.text = "Uploading profile…"
                        val gistToken = token.text.toString().trim()
                        io.execute {
                            try {
                                val link = uploadGist(bytes, safeName, gistToken)
                                ui.post { showCloudLink(link) }
                            } catch (e: Exception) {
                                ui.post { showConfigMessage("Cloud export failed: ${e.message ?: "unknown error"}") }
                            } finally {
                                bytes.fill(0)
                            }
                        }
                    } else {
                        pendingExport = bytes
                        startActivityForResult(
                            Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(PROFILE_MIME_TYPE)
                                .putExtra(Intent.EXTRA_TITLE, safeName),
                            REQUEST_EXPORT_FILE
                        )
                        dialog.dismiss()
                    }
                } catch (e: Exception) {
                    pendingExport?.fill(0)
                    pendingExport = null
                    showConfigMessage("Could not prepare configuration: ${e.message ?: "unknown error"}")
                } finally {
                    key?.fill('\u0000')
                }
            }
        }
        dialog.show()
    }

    private fun uploadGist(contents: ByteArray, fileName: String, token: String): String {
        val connection = URL(GIST_API_URL).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = NETWORK_TIMEOUT_MS
        connection.readTimeout = NETWORK_TIMEOUT_MS
        connection.doOutput = true
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        try {
            val payload = JSONObject()
                .put("description", "Akimidy tunnel profile")
                .put("public", false)
                .put("files", JSONObject().put(
                    fileName,
                    JSONObject().put("content", contents.toString(Charsets.UTF_8))
                ))
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val response = connection.responseCode
            val responseBody = (if (response in 200..299) connection.inputStream else connection.errorStream)
                ?.use { readBounded(it, MAX_CONFIG_BYTES * 2).toString(Charsets.UTF_8) }
                ?: ""
            require(response in 200..299) {
                val message = runCatching { JSONObject(responseBody).optString("message") }.getOrNull()
                "GitHub returned HTTP $response${message?.takeIf(String::isNotBlank)?.let { ": $it" } ?: ""}."
            }
            val file = JSONObject(responseBody).optJSONObject("files")?.optJSONObject(fileName)
                ?: error("GitHub created the Gist but did not return its file link.")
            return file.optString("raw_url").takeIf(String::isNotBlank)
                ?: error("GitHub did not return a download link.")
        } finally {
            connection.disconnect()
        }
    }

    private fun showCloudLink(link: String) {
        val linkField = editText(link).apply { setText(link); setTextIsSelectable(true) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Cloud config is ready")
            .setMessage("Copy or share this link. Import it from “Import cloud config”.")
            .setView(LinearLayout(this).apply {
                setPadding(dp(20), 0, dp(20), 0)
                addView(linkField)
            })
            .setPositiveButton("Copy link") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Akimidy tunnel profile", link))
                Toast.makeText(this, "Cloud link copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Share") { _, _ ->
                startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link),
                    "Share cloud config"
                ))
            }
            .setNegativeButton("Close", null)
            .create()
        dialog.show()
    }

    private fun showExpiryPicker(button: Button) {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = if (selectedExpiryMillis == AccountStore.NO_EXPIRY) {
                System.currentTimeMillis() + DEFAULT_EXPIRY_DAYS * 24L * 60L * 60L * 1000L
            } else selectedExpiryMillis
        }
        DatePickerDialog(
            this,
            { _, year, month, day ->
                val expiry = Calendar.getInstance().apply {
                    set(year, month, day, 23, 59, 59)
                    set(Calendar.MILLISECOND, 999)
                }.timeInMillis
                if (expiry <= System.currentTimeMillis()) {
                    showError("Expiry date must be in the future.")
                } else {
                    selectedExpiryMillis = expiry
                    button.text = "Expires ${DateFormat.getDateInstance().format(Date(expiry))}"
                }
            },
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH),
            calendar.get(Calendar.DAY_OF_MONTH)
        ).apply {
            datePicker.minDate = System.currentTimeMillis()
        }.show()
    }

    private fun safeExportFileName(value: String): String {
        val safe = value.trim().removeSuffix(".akvpn")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_').take(48).ifBlank { "akimidy-config" }
        return "$safe.akvpn"
    }

    private fun promptImportPassword(encryptedText: String) {
        val password = passwordField("File password")
        val dialog = AlertDialog.Builder(this)
            .setTitle("Unlock configuration")
            .setView(LinearLayout(this).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(password)
            })
            .setPositiveButton("Unlock", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val key = password.text.toString().toCharArray()
                try {
                    val clearText = ConfigFileCodec.decrypt(encryptedText, key)
                    applyImportedAccount(clearText)
                    dialog.dismiss()
                } catch (e: Exception) {
                    password.error = e.message ?: "Could not unlock this file"
                } finally {
                    key.fill('\u0000')
                }
            }
        }
        dialog.show()
    }

    private fun promptConfigUrl() {
        val urlField = editText("https://example.com/config.akvpn").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Import cloud config")
            .setView(LinearLayout(this).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(urlField)
            })
            .setPositiveButton("Download", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val link = urlField.text.toString().trim()
                if (!link.startsWith("https://", ignoreCase = true)) {
                    urlField.error = "Only HTTPS configuration links are supported"
                    return@setOnClickListener
                }
                dialog.dismiss()
                status.text = "Downloading configuration…"
                io.execute {
                    try {
                        val contents = downloadHttpsConfig(link)
                        ui.post { handleConfigText(contents) }
                    } catch (e: Exception) {
                        ui.post { showConfigMessage("Configuration download failed: ${e.message ?: "unknown error"}") }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun downloadHttpsConfig(startUrl: String): String {
        val suppliedUrl = URL(startUrl)
        if (suppliedUrl.host.equals("gist.github.com", ignoreCase = true)) {
            val gistId = suppliedUrl.path.trim('/').split('/').lastOrNull()
                ?.takeIf { it.matches(Regex("[0-9a-fA-F]+")) }
                ?: error("That GitHub Gist link is not valid.")
            val gistJson = downloadHttpsConfig("$GIST_API_URL/$gistId")
            val files = JSONObject(gistJson).optJSONObject("files")
                ?: error("The GitHub Gist contains no files.")
            val file = files.keys().asSequence().mapNotNull(files::optJSONObject).firstOrNull()
                ?: error("The GitHub Gist contains no downloadable file.")
            val rawUrl = file.optString("raw_url").takeIf(String::isNotBlank)
                ?: error("GitHub did not provide a file download link.")
            return downloadHttpsConfig(rawUrl)
        }
        var current = URL(startUrl)
        repeat(MAX_REDIRECTS + 1) { redirect ->
            require(current.protocol.equals("https", ignoreCase = true)) {
                "The link or redirect must use HTTPS."
            }
            val connection = current.openConnection() as? HttpURLConnection
                ?: error("Unsupported configuration URL.")
            connection.connectTimeout = NETWORK_TIMEOUT_MS
            connection.readTimeout = NETWORK_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            try {
                val response = connection.responseCode
                if (response in 300..399) {
                    require(redirect < MAX_REDIRECTS) { "Too many redirects." }
                    val location = connection.getHeaderField("Location")
                        ?: error("The server returned a redirect without a target.")
                    current = URL(current, location)
                    require(current.protocol.equals("https", ignoreCase = true)) {
                        "The link redirected to a non-HTTPS address."
                    }
                } else {
                    require(response in 200..299) { "Server returned HTTP $response." }
                    val length = connection.contentLengthLong
                    require(length <= MAX_CONFIG_BYTES) { "Configuration file is too large." }
                    return connection.inputStream.use { input ->
                        readBounded(input, MAX_CONFIG_BYTES).toString(Charsets.UTF_8)
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Unable to download configuration.")
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= maxBytes) { "Configuration file is too large." }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun handleConfigText(text: String) {
        if (text.isBlank()) {
            showConfigMessage("Configuration file is empty.")
        } else if (ConfigFileCodec.isEncrypted(text)) {
            promptImportPassword(text)
        } else {
            applyImportedAccount(text)
        }
    }

    private fun applyImportedAccount(text: String) {
        try {
            val source = text.trim()
            val envelope = runCatching { JSONObject(source) }.getOrNull()
            val isPayload = envelope?.has("format") == true &&
                envelope.optString("format") == PROFILE_FILE_FORMAT
            val isLegacyPayload = envelope?.has("payloadVersion") == true
            require(envelope?.has("format") != true || isPayload) {
                "Unsupported configuration file format."
            }
            val locked = if (isPayload) {
                require(envelope!!.optInt("version", -1) == LOCKED_PAYLOAD_VERSION) {
                    "Unsupported protected configuration version."
                }
                envelope.optBoolean("locked", false)
            } else if (isLegacyPayload) {
                require(envelope!!.optInt("payloadVersion", -1) == LOCKED_PAYLOAD_VERSION) {
                    "Unsupported protected configuration version."
                }
                envelope.optBoolean("locked", false)
            } else false
            val expiry = if ((isPayload || isLegacyPayload) && locked) {
                envelope!!.optLong("expiresAt", AccountStore.NO_EXPIRY)
            }
                else AccountStore.NO_EXPIRY
            require(expiry >= AccountStore.NO_EXPIRY) { "Invalid configuration expiry date." }
            if (locked && expiry != AccountStore.NO_EXPIRY && expiry <= System.currentTimeMillis()) {
                error("This locked configuration has expired.")
            }
            val accountJson = if (isPayload || isLegacyPayload) {
                envelope!!.optJSONObject("account")?.toString()
                    ?: error("Configuration file does not contain an account.")
            } else source
            val account = VpnAccount.fromJson(accountJson)
            val error = account.validate()
            if (error != null) {
                showConfigMessage(error)
            } else if (locked) {
                AccountStore(this).saveLocked(account, expiry)
                clearEditor()
                syncLockedProfileUi()
                renderProfiles()
                status.text = "Locked profile imported. Settings are hidden."
                VpnStatus.log("Locked profile imported")
                Toast.makeText(this, "Locked profile imported.", Toast.LENGTH_LONG).show()
            } else {
                AccountStore(this).add(account)
                fill(account)
                syncLockedProfileUi()
                renderProfiles()
                status.text = "Configuration imported. Connect when ready."
                VpnStatus.log("Configuration imported")
                Toast.makeText(this, "Configuration imported.", Toast.LENGTH_LONG).show()
            }

        } catch (e: Exception) {
            showConfigMessage("Invalid configuration file: ${e.message ?: "could not read account settings"}")
        }
    }

    private fun syncLockedProfileUi() {
        val store = AccountStore(this)
        val locked = store.isLocked()
        lockableViews.forEach { it.visibility = if (locked) View.GONE else View.VISIBLE }
        lockedNotice.visibility = if (locked) View.VISIBLE else View.GONE
        if (!locked) {
            connectButton.text = "Connect"
            connectButton.isEnabled = true
            connectButton.alpha = 1f
            return
        }

        connectButton.text = "Connect locked profile"
        val expired = store.isExpired()
        connectButton.isEnabled = !expired
        connectButton.alpha = if (expired) 0.5f else 1f
        val accountName = try {
            store.load()?.name ?: "Locked profile"
        } catch (_: Exception) {
            "Locked profile"
        }
        val expiry = store.expiresAtMillis()
        val expiryText = when {
            expired -> "Expired"
            expiry == AccountStore.NO_EXPIRY -> "No expiry"
            else -> "Expires ${DateFormat.getDateTimeInstance().format(Date(expiry))}"
        }
        lockedNotice.text = "$accountName  ·  Locked profile  ·  $expiryText\nConfiguration settings are hidden."
    }

    private fun showConfigMessage(message: String) {
        VpnStatus.log(message)
        status.text = message
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun passwordField(hintText: String) = editText(hintText).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun editText(hintText: String) = EditText(this).apply {
        hint = hintText
        textSize = 15f
        setTextColor(Color.rgb(17, 31, 49))
        setHintTextColor(Color.rgb(105, 117, 130))
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = shape(Color.WHITE, dp(12), Color.rgb(150, 164, 178))
    }

    private fun showError(message: String) {
        VpnStatus.log(message)
        VpnStatus.set(message, "")
    }

    private fun showConnectionHistory() {
        val entries = ConnectionHistory.entries(this)
        val content = TextView(this).apply {
            text = entries.asReversed().joinToString("\n\n").ifBlank { "No connection events recorded yet." }
            textSize = 13f
            setTextColor(Color.rgb(17, 31, 49))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            addView(content)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.55f).toInt()
            )
        }
        AlertDialog.Builder(this)
            .setTitle("Connection history")
            .setView(scroll)
            .setPositiveButton("Clear history") { _, _ ->
                try {
                    ConnectionHistory.clear(this)
                    Toast.makeText(this, "Connection history cleared", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    showConfigMessage(e.message ?: "Could not clear connection history.")
                }
            }
            .setNegativeButton("Close", null)
            .show()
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
        if (requestCode == REQUEST_IMPORT_FILE) {
            if (resultCode == RESULT_OK) {
                val uri = data?.data
                if (uri != null) readConfigFile(uri) else showConfigMessage("No file was selected.")
            }
            return
        }
        if (requestCode == REQUEST_EXPORT_FILE) {
            if (resultCode == RESULT_OK) {
                val uri = data?.data
                if (uri != null) writeConfigFile(uri) else discardPendingExport()
            } else {
                discardPendingExport()
            }
            return
        }
        if (requestCode == 1001 && resultCode == RESULT_OK) {
            try {
                AccountStore(this).load()?.let { startVpn(it) }
                    ?: showError("No account is available to start the VPN.")
            } catch (e: Exception) {
                showError("Could not load saved profile: ${e.message ?: "storage error"}")
            }
        } else if (requestCode == 1001) {
            showError("VPN permission was not granted.")
        }
    }

    private fun readConfigFile(uri: Uri) {
        status.text = "Reading configuration…"
        io.execute {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { readBounded(it, MAX_CONFIG_BYTES) }
                    ?: error("Could not open the selected file.")
                val text = bytes.toString(Charsets.UTF_8)
                ui.post { handleConfigText(text) }
            } catch (e: Exception) {
                ui.post { showConfigMessage("Could not import file: ${e.message ?: "unknown error"}") }
            }
        }
    }

    private fun writeConfigFile(uri: Uri) {
        val contents = pendingExport ?: run {
            showError("No encrypted configuration is waiting to be saved.")
            return
        }
        pendingExport = null
        io.execute {
            try {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(contents) }
                    ?: error("Could not open the selected save location.")
                ui.post {
                    status.text = "Profile file saved."
                    Toast.makeText(this, "Profile file saved", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                ui.post { showError("Could not save configuration: ${e.message ?: "unknown error"}") }
            } finally {
                contents.fill(0)
            }
        }
    }

    private fun discardPendingExport() {
        pendingExport?.fill(0)
        pendingExport = null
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

    override fun onDestroy() {
        discardPendingExport()
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingExport?.let { outState.putByteArray(STATE_PENDING_EXPORT, it) }
        super.onSaveInstanceState(outState)
    }

    companion object {
        private const val STATE_PENDING_EXPORT = "pending_encrypted_export"
        private const val LOCKED_PAYLOAD_VERSION = 1
        private const val PROFILE_FILE_FORMAT = "akimidy-tunnel-profile"
        private const val PROFILE_MIME_TYPE = "application/vnd.akimidy.tunnel-profile"
        private const val GIST_API_URL = "https://api.github.com/gists"
        private const val DEFAULT_EXPIRY_DAYS = 30
        private const val REQUEST_IMPORT_FILE = 3001
        private const val REQUEST_EXPORT_FILE = 3002
        private const val MAX_CONFIG_BYTES = 1_048_576
        private const val MAX_REDIRECTS = 5
        private const val NETWORK_TIMEOUT_MS = 15_000
    }
}
