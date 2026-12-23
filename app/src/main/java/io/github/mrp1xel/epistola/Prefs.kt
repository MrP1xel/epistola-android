// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** Réglages, observables par l'interface. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private inner class Pref<T>(val key: String, initial: T, val write: android.content.SharedPreferences.Editor.(String, T) -> Unit) {
        private var state by mutableStateOf(initial)
        operator fun getValue(o: Any?, p: kotlin.reflect.KProperty<*>): T = state
        operator fun setValue(o: Any?, p: kotlin.reflect.KProperty<*>, v: T) { state = v; sp.edit().apply { write(key, v) }.apply() }
    }
    private fun bool(k: String, d: Boolean) = Pref(k, sp.getBoolean(k, d)) { a, v -> putBoolean(a, v) }
    private fun str(k: String) = Pref(k, sp.getString(k, "")!!) { a, v -> putString(a, v) }
    private fun int(k: String, d: Int) = Pref(k, sp.getInt(k, d)) { a, v -> putInt(a, v) }

    var theme by str("interface-theme")
    var fontFamily by str("custom-font-family")
    var fontSize by int("custom-font-size", 0)
    var folderWidth by int("folder-list-pane-width", 260)
    var listWidth by int("conversation-list-pane-width", 380)
    /** Compte choisi sur un téléphone : 0 pour tous, -1 tant que rien n'est choisi. */
    var phoneAccount by int("phone-account-id", -1)
    var logos by bool("load-sender-logos", true)
    var remoteImages by bool("load-remote-images", false)
    var embedMedia by bool("embed-media", true)
    var embedAutoload by bool("embed-media-autoload", true)
    var notifications by bool("notifications", true)

    val smartMailboxes = mutableStateOf(readSmart())
    private fun readSmart(): List<SmartMailbox> {
        val s = sp.getString("smart-mailboxes", null) ?: return listOf(SmartMailbox("Non lus", "is:unread"), SmartMailbox("Suivis", "is:starred"))
        val a = JSONArray(s)
        return (0 until a.length()).map { a.getJSONArray(it).run { SmartMailbox(getString(0), getString(1)) } }
    }
    fun saveSmart(l: List<SmartMailbox>) {
        smartMailboxes.value = l
        sp.edit().putString("smart-mailboxes", JSONArray(l.map { JSONArray(listOf(it.name, it.query)) }).toString()).apply()
    }

    /** Expéditeurs dont les emails ne restent jamais dans Spam. */
    var accepted by mutableStateOf(sp.getStringSet("accepted-senders", null).orEmpty().toSet()); private set
    fun accept(address: String, on: Boolean) {
        val a = addressKey(address) ?: return
        accepted = if (on) accepted + a else accepted - a
        sp.edit().putStringSet("accepted-senders", accepted).apply()
    }

    val colors = mutableStateMapOf<String, String>().apply {
        val o = JSONObject(sp.getString("folder-colors", "{}")!!); o.keys().forEach { put(it, o.getString(it)) }
    }
    fun setColor(key: String, color: String?) {
        if (color == null) colors.remove(key) else colors[key] = color
        sp.edit().putString("folder-colors", JSONObject(colors.toMap()).toString()).apply()
    }
}
