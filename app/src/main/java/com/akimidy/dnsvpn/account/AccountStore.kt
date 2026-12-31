package com.akimidy.dnsvpn.account

import android.content.Context

class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("vpn_accounts", Context.MODE_PRIVATE)

    fun save(account: VpnAccount) {
        prefs.edit().putString("active_account", account.toJson().toString()).apply()
    }

    fun load(): VpnAccount? = runCatching {
        prefs.getString("active_account", null)?.let { VpnAccount.fromJson(it) }
    }.getOrNull()
}
