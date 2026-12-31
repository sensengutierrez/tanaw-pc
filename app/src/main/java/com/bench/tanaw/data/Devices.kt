package com.bench.tanaw.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One saved PC. [name] is editable by the user; [id] is the 9-digit PC ID. */
data class Device(
    val id: String,
    val password: String,
    val name: String,
    val added: Long = System.currentTimeMillis(),
) {
    fun prettyId(): String =
        if (id.length == 9) "${id.substring(0, 3)} ${id.substring(3, 6)} ${id.substring(6, 9)}" else id
}

/**
 * The sign-in token each PC gave this phone. The login password itself is never
 * stored. Kept in its own file so it can be left out of cloud backups.
 */
class LoginStore(context: Context) {
    private val prefs = context.getSharedPreferences("tanaw_login", Context.MODE_PRIVATE)

    fun token(pcId: String): String? = prefs.getString(pcId, null)

    fun save(pcId: String, token: String?) {
        prefs.edit().apply { if (token.isNullOrEmpty()) remove(pcId) else putString(pcId, token) }.apply()
    }
}

/** Persists the list of PCs in SharedPreferences as JSON. */
class DeviceStore(context: Context) {
    private val prefs = context.getSharedPreferences("tanaw_devices", Context.MODE_PRIVATE)
    private val logins = LoginStore(context)

    fun all(): List<Device> {
        val raw = prefs.getString("list", null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Device(o.getString("id"), o.getString("pw"), o.optString("name", o.getString("id")), o.optLong("added"))
        }.sortedByDescending { it.added }
    }

    fun save(list: List<Device>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("pw", it.password).put("name", it.name).put("added", it.added))
        }
        prefs.edit().putString("list", arr.toString()).apply()
    }

    /** Adds or updates a PC (keyed by id) and returns the new list. */
    fun upsert(device: Device): List<Device> {
        val list = all().filter { it.id != device.id }.toMutableList()
        list.add(device)
        save(list)
        return all()
    }

    fun remove(id: String): List<Device> {
        save(all().filter { it.id != id })
        logins.save(id, null)
        return all()
    }

    fun rename(id: String, name: String): List<Device> {
        save(all().map { if (it.id == id) it.copy(name = name) else it })
        return all()
    }
}

/**
 * Parses a scanned QR or a connect link into a Device.
 * Accepts: "https://relay/#c=<id>.<pw>", "tanaw://c/<id>/<pw>", or "<id>.<pw>".
 */
fun parseConnect(text: String): Pair<String, String>? {
    val s = text.trim()
    Regex("""[#&]c=([0-9]{9})\.([^&\s]+)""").find(s)?.let {
        return it.groupValues[1] to java.net.URLDecoder.decode(it.groupValues[2], "UTF-8")
    }
    Regex("""tanaw://c/([0-9]{9})/([^/\s]+)""").find(s)?.let {
        return it.groupValues[1] to java.net.URLDecoder.decode(it.groupValues[2], "UTF-8")
    }
    Regex("""^([0-9]{9})[.: ]+(\S+)$""").find(s)?.let {
        return it.groupValues[1] to it.groupValues[2]
    }
    return null
}
