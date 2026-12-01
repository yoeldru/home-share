// נכתב: 2026-12-01 22:32 (שעון ישראל)
package il.yoeldru.homeshare

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** עדכון מתוך האפליקציה מול GitHub Releases */
object Updater {
    const val REPO = "yoeldru/home-share"
    const val APK_URL = "https://github.com/$REPO/releases/latest/download/home-share.apk"
    const val ACTION_INSTALL_STATUS = "il.yoeldru.homeshare.INSTALL_STATUS"

    /** מספר הגרסה האחרונה שפורסמה (התג הוא v<מספר>), או null */
    fun latestCode(): Int? = try {
        val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 8000
        c.readTimeout = 8000
        if (c.responseCode != 200) null
        else JSONObject(c.inputStream.bufferedReader().readText())
            .optString("tag_name").removePrefix("v").toIntOrNull()
    } catch (e: Exception) { null }

    /** הורדה והתקנה. נקרא מחוט רקע */
    fun downloadAndInstall(act: Activity, progress: (Int) -> Unit) {
        val file = File(act.cacheDir, "update.apk")
        var url = URL(APK_URL)
        var c: HttpURLConnection
        var hops = 0
        while (true) {
            c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000
            c.readTimeout = 30000
            val code = c.responseCode
            if (code in 300..399 && hops < 6) {
                url = URL(url, c.getHeaderField("Location")); hops++; c.disconnect(); continue
            }
            if (code != 200) throw Exception("הורדה נכשלה ($code)")
            break
        }
        val len = c.contentLengthLong
        c.inputStream.use { input ->
            file.outputStream().use { out ->
                Smb.copy(input, out) { b -> if (len > 0) progress((b * 100 / len).toInt()) }
            }
        }
        val pi = act.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("home-share.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val intent = Intent(act, MainActivity::class.java).setAction(ACTION_INSTALL_STATUS)
            val pending = PendingIntent.getActivity(
                act, 7, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            s.commit(pending.intentSender)
        }
    }
}
