// נכתב: 2026-12-01 22:28 (שעון ישראל)
package il.yoeldru.homeshare

import android.content.Context
import org.json.JSONObject

/** הגדרות החיבור לדיסק שבראוטר */
data class Conn(
    val host: String = "192.168.150.1",
    val share: String = "",
    val user: String = "",
    val pass: String = ""
)

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun isConfigured(c: Context) = sp(c).getBoolean("configured", false)

    fun load(c: Context): Conn {
        val s = sp(c)
        return Conn(
            s.getString("host", "192.168.150.1") ?: "192.168.150.1",
            s.getString("share", "") ?: "",
            s.getString("user", "") ?: "",
            s.getString("pass", "") ?: ""
        )
    }

    fun save(c: Context, conn: Conn) {
        sp(c).edit()
            .putString("host", conn.host.trim())
            .putString("share", conn.share.trim().trim('/', '\\'))
            .putString("user", conn.user.trim())
            .putString("pass", conn.pass)
            .putBoolean("configured", true)
            .apply()
    }

    fun toJson(conn: Conn): String = JSONObject()
        .put("app", "home-share")
        .put("host", conn.host)
        .put("share", conn.share)
        .put("user", conn.user)
        .put("pass", conn.pass)
        .toString(2)

    fun fromJson(text: String): Conn {
        val j = JSONObject(text)
        return Conn(
            j.optString("host", "192.168.150.1"),
            j.optString("share", ""),
            j.optString("user", ""),
            j.optString("pass", "")
        )
    }
}
