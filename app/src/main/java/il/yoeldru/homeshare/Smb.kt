// נכתב: 2026-12-01 22:30 (שעון ישראל)
package il.yoeldru.homeshare

import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import java.io.InputStream
import java.io.OutputStream
import java.util.Properties

/** פריט ברשימה */
data class Item(val name: String, val dir: Boolean, val size: Long, val mtime: Long, val file: SmbFile)

/** כל העבודה מול שרת ה-SMB של הראוטר */
object Smb {
    @Volatile private var cached: CIFSContext? = null
    @Volatile private var cachedKey = ""

    private fun context(conn: Conn): CIFSContext {
        val key = conn.user + "|" + conn.pass
        val c = cached
        if (c != null && key == cachedKey) return c
        val p = Properties().apply {
            // ראוטרים ישנים תומכים לפעמים רק ב-SMB1 — מאפשרים הכול, נבחרת הגרסה הגבוהה ביותר
            setProperty("jcifs.smb.client.minVersion", "SMB1")
            setProperty("jcifs.smb.client.maxVersion", "SMB311")
            setProperty("jcifs.smb.client.connTimeout", "8000")
            setProperty("jcifs.smb.client.responseTimeout", "30000")
            setProperty("jcifs.smb.client.soTimeout", "60000")
            setProperty("jcifs.resolveOrder", "DNS")
            setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
        }
        val base = BaseContext(PropertyConfiguration(p))
        val ctx = if (conn.user.isBlank()) base.withAnonymousCredentials()
        else base.withCredentials(NtlmPasswordAuthenticator(null, conn.user, conn.pass))
        cached = ctx
        cachedKey = key
        return ctx
    }

    /** אם לא הוגדר שם שיתוף — השורש הוא רשימת השיתופים של הראוטר */
    fun root(conn: Conn): SmbFile {
        val url = if (conn.share.isBlank()) "smb://${conn.host}/" else "smb://${conn.host}/${conn.share}/"
        return SmbFile(url, context(conn))
    }

    fun child(parent: SmbFile, name: String, dir: Boolean): SmbFile =
        SmbFile(parent, if (dir) "$name/" else name)

    fun list(dir: SmbFile, isShareList: Boolean): List<Item> {
        val files = dir.listFiles() ?: emptyArray()
        return files.mapNotNull { f ->
            val raw = f.name
            val isDir = raw.endsWith("/")
            val name = raw.trimEnd('/')
            if (name.isEmpty() || name.startsWith(".") || name.endsWith("$")) return@mapNotNull null
            if (name.equals("System Volume Information", true)) return@mapNotNull null
            val size = if (isDir || isShareList) 0L else runCatching { f.length() }.getOrDefault(0L)
            val mtime = if (isShareList) 0L else runCatching { f.lastModified() }.getOrDefault(0L)
            Item(name, isDir, size, mtime, f)
        }.sortedWith(compareBy<Item>({ !it.dir }, { it.name.lowercase() }))
    }

    /** שם פנוי: קובץ.jpg ← קובץ (1).jpg */
    fun uniqueChild(dir: SmbFile, name: String): SmbFile {
        var f = child(dir, name, false)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            f = child(dir, "$base ($i)$ext", false)
            if (!f.exists()) return f
            i++
        }
    }

    fun mkdir(dir: SmbFile, name: String) = child(dir, name, true).mkdir()

    fun delete(f: SmbFile) = f.delete() // מוחק תיקיות כולל התוכן

    fun rename(dir: SmbFile, item: Item, newName: String) {
        item.file.renameTo(child(dir, newName, item.dir))
    }

    fun openIn(f: SmbFile): InputStream = f.openInputStream()
    fun openOut(f: SmbFile): OutputStream = f.openOutputStream()

    /** העתקה עם דיווח התקדמות (בבתים) */
    fun copy(input: InputStream, output: OutputStream, onBytes: (Long) -> Unit) {
        val buf = ByteArray(256 * 1024)
        var total = 0L
        var last = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
            total += n
            if (total - last > 512 * 1024) { onBytes(total); last = total }
        }
        onBytes(total)
    }
}
