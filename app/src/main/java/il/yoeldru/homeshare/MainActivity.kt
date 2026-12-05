// נכתב: 2026-12-01 22:40 (שעון ישראל)
package il.yoeldru.homeshare

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var conn: Conn
    private val stack = ArrayList<Pair<String, jcifs.smb.SmbFile>>() // (שם לתצוגה, תיקייה)
    private var items: List<Item> = emptyList()
    private val selected = LinkedHashSet<String>()
    private val pendingShares = ArrayList<Uri>()
    private val pendingTexts = ArrayList<String>() // קישורים/טקסט ששותפו לאפליקציה
    private var busy = false
    private var updateCode: Int? = null

    private lateinit var crumbs: TextView
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var tools: LinearLayout
    private lateinit var selBar: LinearLayout
    private lateinit var selCount: TextView
    private lateinit var btnRename: TextView
    private lateinit var shareBanner: LinearLayout
    private lateinit var shareText: TextView
    private lateinit var progressBox: LinearLayout
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnUpdate: TextView

    private val GREEN = Color.parseColor("#1F6F5C")
    private val YELLOW = Color.parseColor("#FFE45C")

    companion object {
        const val REQ_UPLOAD = 11
        const val REQ_EXPORT = 12
        const val REQ_IMPORT = 13
    }

    // ---------------- מחזור חיים ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = GREEN
        setContentView(buildUi())
        conn = Prefs.load(this)
        handleIntent(intent)
        if (!Prefs.isConfigured(this)) showSettings(first = true) else openRoot()
        checkUpdate(silent = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleIntent(i: Intent?) {
        when (i?.action) {
            Intent.ACTION_SEND -> {
                val u = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                val t = i.getStringExtra(Intent.EXTRA_TEXT)
                when {
                    u != null -> pendingShares.add(u)
                    !t.isNullOrBlank() -> pendingTexts.add(t)
                    else -> toast("לא התקבל תוכן לשמירה")
                }
            }
            Intent.ACTION_SEND_MULTIPLE ->
                i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { pendingShares.addAll(it) }
            Updater.ACTION_INSTALL_STATUS -> {
                when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        if (confirm != null) startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    PackageInstaller.STATUS_SUCCESS -> toast("העדכון הותקן ✅")
                    else -> toast("ההתקנה לא הושלמה: " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""))
                }
            }
        }
        updateBanner()
    }

    // ---------------- רענון אוטומטי — נוסף 2026-12-06 01:50 ----------------
    // כל 5 שניות בודקים אם התיקייה השתנתה (קובץ נמחק/נוסף במכשיר אחר) ומעדכנים את הרשימה

    private var polling = false
    private val poller = object : Runnable {
        override fun run() { pollOnce(); ui.postDelayed(this, 5000) }
    }

    override fun onResume() {
        super.onResume()
        ui.removeCallbacks(poller); ui.postDelayed(poller, 5000)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(poller)
    }

    private fun sig(l: List<Item>) = l.joinToString("|") { x -> "${x.name}:${x.size}:${x.mtime}" }

    private fun pollOnce() {
        if (busy || polling || stack.isEmpty()) return
        val dir = stack.last().second
        val depth = stack.size
        val shareList = isShareList()
        polling = true
        io.execute {
            val res = try { Smb.list(dir, shareList) } catch (e: Exception) { null }
            ui.post {
                polling = false
                if (res != null && !busy && stack.size == depth && stack.lastOrNull()?.second === dir && sig(res) != sig(items)) {
                    items = res
                    selected.retainAll(res.map { x -> x.name }.toSet())
                    render()
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            selected.isNotEmpty() -> { selected.clear(); render() }
            stack.size > 1 -> { stack.removeAt(stack.size - 1); load() }
            else -> super.onBackPressed()
        }
    }

    // ---------------- בניית המסך ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int = 12, stroke: Int = 0, strokeColor: Int = Color.BLACK) =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
            if (stroke > 0) setStroke(dp(stroke), strokeColor)
        }

    private fun button(text: String, primary: Boolean = false, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 15f
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setTextColor(if (primary) Color.WHITE else Color.parseColor("#1D2622"))
            background = if (primary) rounded(GREEN) else rounded(Color.WHITE, stroke = 1, strokeColor = Color.parseColor("#D5DDD9"))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = dp(8) }
        }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.parseColor("#F4F6F5"))
        }

        // סרגל עליון
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(GREEN)
            setPadding(dp(14), dp(10), dp(8), dp(10))
        }
        top.addView(TextView(this).apply {
            text = "📁 תיקייה משותפת"; textSize = 20f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        fun topBtn(t: String, click: () -> Unit) = TextView(this).apply {
            text = t; textSize = 18f; setTextColor(Color.WHITE)
            setPadding(dp(10), dp(6), dp(10), dp(6)); setOnClickListener { click() }
        }
        btnUpdate = TextView(this).apply {
            text = "🔴 עדכון"; textSize = 14f; setTextColor(Color.WHITE); visibility = View.GONE
            background = rounded(Color.parseColor("#C0392B"), 14)
            setPadding(dp(10), dp(5), dp(10), dp(5)); setOnClickListener { askUpdate() }
        }
        top.addView(btnUpdate)
        top.addView(topBtn("📤") { shareApp() })
        top.addView(topBtn("⟳") { load() })
        top.addView(topBtn("⚙️") { showSettings(first = false) })
        root.addView(top)

        crumbs = TextView(this).apply {
            textSize = 15f; setTextColor(Color.parseColor("#1D2622")); setBackgroundColor(Color.WHITE)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { if (stack.size > 1) { stack.removeAt(stack.size - 1); load() } }
        }
        root.addView(crumbs)

        // באנר קבצים ששותפו לאפליקציה
        shareBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = rounded(YELLOW, 12, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(12), dp(10), dp(12), 0) }
        }
        shareText = TextView(this).apply { textSize = 15f; setTextColor(Color.BLACK) }
        shareBanner.addView(shareText)
        val sbRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        sbRow.addView(button("⬆️ העלה לכאן", true) { uploadPendingHere() })
        sbRow.addView(button("ביטול") { pendingShares.clear(); pendingTexts.clear(); updateBanner() })
        shareBanner.addView(sbRow)
        root.addView(shareBanner)

        // כפתורי פעולה
        tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(10), dp(12), dp(6)) }
        tools.addView(button("⬆️ העלאת קבצים", true) { pickUpload() })
        tools.addView(button("🔗 הדבקת קישור") { pasteLink() })
        tools.addView(button("➕ תיקייה חדשה") { newFolder() })
        tools.addView(button("☑️ הכול") { selectAll() })
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tools) })

        // רשימה
        val listBox = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        list = ListView(this).apply {
            divider = null; dividerHeight = 0; setPadding(dp(10), dp(4), dp(10), dp(10)); clipToPadding = false
            adapter = Adapter()
            setOnItemClickListener { _, _, pos, _ -> onItemClick(items[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> toggle(items[pos].name); true }
        }
        empty = TextView(this).apply {
            text = ""; textSize = 16f; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#6B7772"))
            setPadding(dp(30), dp(60), dp(30), dp(30))
        }
        listBox.addView(list); listBox.addView(empty)
        list.emptyView = empty
        root.addView(listBox)

        // התקדמות
        progressBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; setBackgroundColor(Color.WHITE)
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }
        progressText = TextView(this).apply { textSize = 14f; setTextColor(Color.parseColor("#1D2622")) }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        progressBox.addView(progressText); progressBox.addView(progressBar)
        root.addView(progressBox)

        // סרגל בחירה
        selBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setBackgroundColor(Color.WHITE); setPadding(dp(12), dp(10), dp(12), dp(12))
        }
        selCount = TextView(this).apply {
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        selBar.addView(selCount)
        selBar.addView(button("⬇️ הורדה", true) { downloadSelected() })
        btnRename = button("✏️") { renameSelected() }
        selBar.addView(btnRename)
        selBar.addView(button("🗑️") { deleteSelected() })
        selBar.addView(button("✕") { selected.clear(); render() })
        root.addView(selBar)
        return root
    }

    // ---------------- רשימה ----------------

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
            val it = items[p]
            val sel = selected.contains(it.name)
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = if (sel) rounded(YELLOW, 12, 1) else rounded(Color.WHITE, 12)
            }
            row.addView(TextView(this@MainActivity).apply {
                text = if (sel) "✅" else icon(it); textSize = 26f
                setPadding(0, 0, 0, 0); minWidth = dp(44); gravity = Gravity.CENTER
            })
            val txt = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(10), 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            txt.addView(TextView(this@MainActivity).apply {
                text = it.name; textSize = 16f; setTextColor(Color.parseColor("#1D2622")); maxLines = 2
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG_RTL
            })
            val sub = when {
                isShareList() -> "שיתוף בראוטר"
                it.dir -> "תיקייה" + (if (it.mtime > 0) " · " + date(it.mtime) else "")
                else -> "⁨" + size(it.size) + "⁩ · " + date(it.mtime)
            }
            txt.addView(TextView(this@MainActivity).apply {
                text = sub; textSize = 13f; setTextColor(Color.parseColor("#6B7772"))
            })
            row.addView(txt)
            val wrap = LinearLayout(this@MainActivity).apply {
                setPadding(0, dp(3), 0, dp(3)); addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            return wrap
        }
    }

    private fun icon(it: Item): String {
        if (it.dir) return if (isShareList()) "💾" else "📁"
        val e = it.name.substringAfterLast('.', "").lowercase()
        return when (e) {
            "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp" -> "🖼️"
            "mp4", "mov", "mkv", "avi", "webm", "3gp" -> "🎬"
            "mp3", "m4a", "wav", "ogg", "aac", "flac", "opus" -> "🎵"
            "pdf" -> "📕"
            "doc", "docx", "odt", "rtf" -> "📘"
            "xls", "xlsx", "csv", "ods" -> "📗"
            "ppt", "pptx" -> "📙"
            "zip", "rar", "7z" -> "🗜️"
            "apk" -> "🤖"
            else -> "📄"
        }
    }

    private fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB")
        var v = b.toDouble(); var i = -1
        do { v /= 1024; i++ } while (v >= 1024 && i < 3)
        return String.format(Locale.US, if (v < 10) "%.1f %s" else "%.0f %s", v, u[i])
    }

    private fun date(ms: Long) = SimpleDateFormat("d.M.yyyy HH:mm", Locale.US).format(Date(ms))

    private fun isShareList() = conn.share.isBlank() && stack.size == 1

    private fun render() {
        crumbs.text = if (stack.isEmpty()) "" else
            "🏠 " + stack.drop(1).joinToString(" › ") { it.first }.ifEmpty { "ראשי" } +
                    (if (stack.size > 1) "    ↩ חזרה" else "")
        empty.text = if (busy) "טוען…" else if (isShareList()) "לא נמצאו שיתופים בראוטר.\nבדקו שהדיסק מחובר ושהשיתוף (Samba) מופעל."
        else "התיקייה ריקה.\nלחצו \"העלאת קבצים\", או שתפו לכאן קבצים מכל אפליקציה."
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        selBar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        selCount.text = "${selected.size} נבחרו"
        btnRename.visibility = if (selected.size == 1) View.VISIBLE else View.GONE
        tools.visibility = if (isShareList()) View.GONE else View.VISIBLE
        updateBanner()
    }

    private fun updateBanner() {
        if (!::shareBanner.isInitialized) return
        val files = pendingShares.size; val texts = pendingTexts.size
        shareBanner.visibility = if (files + texts == 0) View.GONE else View.VISIBLE
        val what = listOfNotNull(
            if (files > 0) "$files קבצים" else null,
            if (texts > 0) "$texts קישורים/טקסטים" else null
        ).joinToString(" ו-")
        shareText.text = "📥 $what מחכים לשמירה.\nהיכנסו לתיקייה הרצויה ולחצו \"העלה לכאן\"."
    }

    private fun onItemClick(it: Item) {
        if (selected.isNotEmpty()) { toggle(it.name); return }
        if (it.dir) { stack.add(it.name to it.file); load() } else openFile(it)
    }

    private fun toggle(name: String) {
        if (isShareList()) return
        if (!selected.remove(name)) selected.add(name)
        render()
    }

    private fun selectAll() {
        if (selected.size == items.size) selected.clear() else items.forEach { selected.add(it.name) }
        render()
    }

    // ---------------- רשת ----------------

    // נכתב/תוקן: 2026-12-01 23:20 — יצירת החיבור עברה לחוט רקע (NetworkOnMainThreadException)
    private fun openRoot() {
        stack.clear(); items = emptyList(); selected.clear()
        busy = true; render()
        val c = conn
        io.execute {
            try {
                val root = Smb.root(c)
                ui.post { busy = false; stack.clear(); stack.add("ראשי" to root); load() }
            } catch (e: Exception) {
                ui.post { busy = false; render(); showError(e) }
            }
        }
    }

    private fun load() {
        if (stack.isEmpty()) { openRoot(); return }
        val dir = stack.last().second
        val shareList = isShareList()
        busy = true; selected.clear(); items = emptyList(); render()
        io.execute {
            try {
                val res = Smb.list(dir, shareList)
                ui.post { busy = false; items = res; render() }
            } catch (e: Exception) {
                ui.post { busy = false; render(); showError(e) }
            }
        }
    }

    private fun showError(e: Exception) {
        AlertDialog.Builder(this)
            .setTitle("אין חיבור לדיסק שבראוטר")
            .setMessage("ודאו שהטלפון מחובר לוויפי של הבית, שהדיסק מחובר לראוטר ושהגדרות החיבור נכונות.\n\nפרטים: ${e.message ?: e.javaClass.simpleName}")
            .setPositiveButton("נסו שוב") { _, _ -> load() }
            .setNeutralButton("הגדרות") { _, _ -> showSettings(false) }
            .setNegativeButton("סגירה", null)
            .show()
    }

    /** מריץ משימה ברקע עם פס התקדמות */
    private fun task(title: String, work: ((String, Int) -> Unit) -> String?) {
        if (busy) { toast("פעולה אחרת עדיין רצה"); return }
        busy = true
        progressBox.visibility = View.VISIBLE; progressText.text = title; progressBar.progress = 0
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        io.execute {
            val msg = try {
                work { t, pct -> ui.post { progressText.text = t; progressBar.progress = pct } }
            } catch (e: Exception) { "שגיאה: ${e.message ?: e.javaClass.simpleName}" }
            ui.post {
                busy = false; progressBox.visibility = View.GONE
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (msg != null) toast(msg)
                load()
            }
        }
    }

    // ---------------- העלאה ----------------

    private fun pickUpload() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, REQ_UPLOAD)
    }

    private fun uploadPendingHere() {
        if (stack.isEmpty() || isShareList()) { toast("קודם היכנסו לתיקייה"); return }
        val uris = ArrayList(pendingShares)
        val texts = pendingTexts.map { it to "" }
        pendingShares.clear(); pendingTexts.clear(); updateBanner()
        upload(uris, texts)
    }

    private fun displayName(u: Uri): Pair<String, Long> {
        var name = "קובץ_" + System.currentTimeMillis()
        var len = -1L
        try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) len = c.getLong(1)
                }
            }
        } catch (_: Exception) { }
        name = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        return name to len
    }

    private fun upload(uris: List<Uri>, texts: List<Pair<String, String>> = emptyList()) {
        if (uris.isEmpty() && texts.isEmpty()) return
        val dir = stack.last().second
        task("מעלה…") { report ->
            var ok = 0; var fail = 0
            uris.forEachIndexed { idx, u ->
                val (name, len) = displayName(u)
                try {
                    val target = Smb.uniqueChild(dir, name)
                    contentResolver.openInputStream(u)!!.use { input ->
                        Smb.openOut(target).use { out ->
                            Smb.copy(input, out) { b ->
                                val pct = if (len > 0) (b * 100 / len).toInt() else 0
                                report("מעלה ${idx + 1}/${uris.size}: $name (${size(b)})", pct)
                            }
                        }
                    }
                    ok++
                } catch (e: Exception) { fail++ }
            }
            texts.forEach { (text, customName) ->
                try {
                    val (name, bytes) = textFile(text, customName)
                    report("שומר: $name", 100)
                    Smb.openOut(Smb.uniqueChild(dir, name)).use { it.write(bytes) }
                    ok++
                } catch (e: Exception) { fail++ }
            }
            if (fail == 0) "✅ נשמרו $ok פריטים" else "נשמרו $ok, נכשלו $fail"
        }
    }

    // ---------------- פתיחה והורדה ----------------

    // ---------------- קישורים וטקסט — נוסף 2026-12-06 01:35 ----------------

    private val urlRegex = Regex("https?://\\S+")

    /** קישור בודד ← קובץ .url (נפתח בלחיצה כפולה בווינדוס); כל טקסט אחר ← .txt */
    private fun textFile(text: String, customName: String): Pair<String, ByteArray> {
        val t = text.trim()
        val url = urlRegex.find(t)?.value
        val stamp = SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).format(Date())
        val clean = customName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").trimStart('.')
        return if (url != null && t == url) {
            val host = runCatching { Uri.parse(url).host?.removePrefix("www.") }.getOrNull() ?: "קישור"
            val name = if (clean.isNotEmpty()) "$clean.url" else "קישור - $host - $stamp.url"
            name to "[InternetShortcut]\r\nURL=$url\r\n".toByteArray()
        } else {
            val name = if (clean.isNotEmpty()) "$clean.txt" else "טקסט - $stamp.txt"
            name to ("\uFEFF" + t.replace("\r\n", "\n").replace("\n", "\r\n")).toByteArray()
        }
    }

    private fun pasteLink() {
        if (stack.isEmpty() || isShareList()) { toast("קודם היכנסו לתיקייה"); return }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        box.addView(TextView(this).apply { text = "הדביקו קישור או טקסט:"; textSize = 13f })
        val body = EditText(this).apply {
            hint = "הדבק קישור"; minLines = 3; maxLines = 8; gravity = Gravity.TOP or Gravity.START
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        box.addView(body)
        box.addView(TextView(this).apply { text = "שם הקובץ (לא חובה):"; textSize = 13f; setPadding(0, dp(10), 0, 0) })
        val nameEt = EditText(this).apply { setSingleLine(); hint = "למשל: מתכון עוגה" }
        box.addView(nameEt)
        AlertDialog.Builder(this).setTitle("🔗 שמירת קישור בתיקייה")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("שמירה") { _, _ ->
                val text = body.text.toString()
                if (text.isBlank()) toast("אין מה לשמור") else upload(emptyList(), listOf(text to nameEt.text.toString()))
            }
            .setNegativeButton("ביטול", null).show()
    }

    private fun copyText(s: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("קישור", s))
        toast("הועתק ✅")
    }

    /** קובץ .url / .txt נפתח בתוך האפליקציה: פתיחת הקישור או העתקה */
    private fun showTextFile(item: Item) {
        task("פותח ${item.name}…") { _ ->
            val raw = Smb.openIn(item.file).use { s -> s.readBytes() }.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            val isUrlFile = item.name.endsWith(".url", true)
            val url = if (isUrlFile) Regex("(?m)^URL=(.+)$").find(raw)?.groupValues?.get(1)?.trim()
                      else urlRegex.find(raw)?.value
            val shown = if (isUrlFile && url != null) url else raw
            ui.post {
                val tv = TextView(this).apply {
                    text = shown; textSize = 16f; setTextIsSelectable(true)
                    setPadding(dp(22), dp(10), dp(22), dp(6))
                    textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
                }
                val b = AlertDialog.Builder(this).setTitle(item.name)
                    .setView(ScrollView(this).apply { addView(tv) })
                    .setNeutralButton("העתקה") { _, _ -> copyText(url ?: shown) }
                    .setNegativeButton("סגירה", null)
                if (url != null) b.setPositiveButton("🔗 פתיחה") { _, _ ->
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    catch (e: Exception) { toast("לא ניתן לפתוח את הקישור") }
                }
                b.show()
            }
            null
        }
    }

    private fun openFile(it: Item) {
        val ext = it.name.substringAfterLast('.', "").lowercase()
        if ((ext == "url" || ext == "txt") && it.size < 300_000) { showTextFile(it); return }
        task("פותח ${it.name}…") { report ->
            val dir = File(cacheDir, "open").apply { mkdirs() }
            dir.listFiles()?.forEach { f -> if (System.currentTimeMillis() - f.lastModified() > 3600_000) f.delete() }
            val local = File(dir, it.name)
            Smb.openIn(it.file).use { input ->
                local.outputStream().use { out ->
                    Smb.copy(input, out) { b -> report("פותח ${it.name} (${size(b)})", if (it.size > 0) (b * 100 / it.size).toInt() else 0) }
                }
            }
            val uri = Uri.Builder().scheme("content").authority("$packageName.open").appendPath(it.name).build()
            ui.post {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, OpenProvider.mimeOf(it.name))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try { startActivity(view) } catch (e: ActivityNotFoundException) {
                    toast("אין בטלפון אפליקציה שפותחת קובץ כזה — אפשר להוריד אותו")
                }
            }
            null
        }
    }

    private fun downloadSelected() {
        val chosen = items.filter { selected.contains(it.name) }
        if (chosen.isEmpty()) return
        task("מוריד…") { report ->
            var count = 0
            fun saveFile(f: jcifs.smb.SmbFile, name: String, sub: String, len: Long) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, OpenProvider.mimeOf(name))
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/תיקייה משותפת" + sub)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw Exception("לא ניתן לשמור בהורדות")
                Smb.openIn(f).use { input ->
                    contentResolver.openOutputStream(uri)!!.use { out ->
                        Smb.copy(input, out) { b -> report("מוריד: $name (${size(b)})", if (len > 0) (b * 100 / len).toInt() else 0) }
                    }
                }
                values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                count++
            }
            fun walk(item: Item, sub: String) {
                if (item.dir) Smb.list(item.file, false).forEach { walk(it, "$sub/${item.name}") }
                else saveFile(item.file, item.name, sub, item.size)
            }
            chosen.forEach { walk(it, "") }
            "✅ $count קבצים נשמרו בהורדות › תיקייה משותפת"
        }
    }

    // ---------------- עריכה ----------------

    private fun input(title: String, initial: String, ok: String, cb: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(initial); setSingleLine(); textDirection = View.TEXT_DIRECTION_FIRST_STRONG_RTL
            val dot = initial.lastIndexOf('.')
            setSelection(0, if (dot > 0) dot else initial.length)
        }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton(ok) { _, _ ->
                val v = et.text.toString().trim()
                if (v.isEmpty() || v.startsWith(".") || v.contains(Regex("[\\\\/:*?\"<>|]"))) toast("שם לא חוקי") else cb(v)
            }
            .setNegativeButton("ביטול", null).show()
        et.requestFocus()
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun newFolder() {
        val dir = stack.lastOrNull()?.second ?: return
        input("תיקייה חדשה", "", "יצירה") { name ->
            task("יוצר תיקייה…") { _ -> Smb.mkdir(dir, name); null }
        }
    }

    private fun renameSelected() {
        val target = items.firstOrNull { x -> selected.contains(x.name) } ?: return
        val dir = stack.last().second
        input("שינוי שם", target.name, "שמירה") { name ->
            if (name != target.name) task("משנה שם…") { _ -> Smb.rename(dir, target, name); null }
        }
    }

    private fun deleteSelected() {
        val chosen = items.filter { selected.contains(it.name) }
        AlertDialog.Builder(this)
            .setTitle("מחיקה")
            .setMessage("למחוק ${chosen.size} פריטים מהדיסק שבראוטר?\nאין סל מחזור — המחיקה סופית.")
            .setPositiveButton("מחיקה") { _, _ ->
                task("מוחק…") { report ->
                    chosen.forEachIndexed { i, it -> report("מוחק ${it.name}", (i * 100 / chosen.size)); Smb.delete(it.file) }
                    "נמחק"
                }
            }
            .setNegativeButton("ביטול", null).show()
    }

    // ---------------- הגדרות ----------------

    private fun showSettings(first: Boolean) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        fun field(label: String, value: String, hint: String, pass: Boolean = false): EditText {
            box.addView(TextView(this).apply { text = label; textSize = 13f; setPadding(0, dp(8), 0, 0) })
            return EditText(this).apply {
                setText(value); this.hint = hint; setSingleLine()
                inputType = if (pass) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
                box.addView(this)
            }
        }
        val host = field("כתובת הראוטר", conn.host, "192.168.150.1")
        val share = field("שם השיתוף (אפשר להשאיר ריק ולבחור מהרשימה)", conn.share, "למשל: usb1_1")
        val user = field("שם משתמש (ריק = אורח)", conn.user, "")
        val pass = field("סיסמה", conn.pass, "", pass = true)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, 0) }
        row.addView(button("💾 ייצוא הגדרות") { exportSettings() })
        row.addView(button("📂 ייבוא הגדרות") { importSettings() })
        box.addView(row)
        box.addView(TextView(this).apply {
            text = "גרסה ${BuildConfig.VERSION_NAME} · בדיקת עדכונים"; textSize = 13f
            setTextColor(GREEN); setPadding(0, dp(14), 0, dp(6)); setOnClickListener { checkUpdate(silent = false) }
        })
        val d = AlertDialog.Builder(this)
            .setTitle(if (first) "ברוכים הבאים — חיבור לדיסק שבראוטר" else "הגדרות")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("שמירה וחיבור") { _, _ ->
                conn = Conn(host.text.toString().trim().ifEmpty { "192.168.150.1" }, share.text.toString().trim().trim('/', '\\'),
                    user.text.toString().trim(), pass.text.toString())
                Prefs.save(this, conn); openRoot()
            }
            .setNegativeButton("ביטול") { _, _ -> if (first) { Prefs.save(this, conn); openRoot() } }
            .create()
        d.show()
    }

    private fun exportSettings() {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "הגדרות-תיקייה-משותפת.json")
        }
        startActivityForResult(i, REQ_EXPORT)
    }

    private fun importSettings() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
        startActivityForResult(i, REQ_IMPORT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_UPLOAD -> {
                val uris = ArrayList<Uri>()
                data.clipData?.let { c -> for (k in 0 until c.itemCount) uris.add(c.getItemAt(k).uri) }
                if (uris.isEmpty()) data.data?.let { uris.add(it) }
                upload(uris)
            }
            REQ_EXPORT -> data.data?.let { u ->
                try {
                    contentResolver.openOutputStream(u)!!.use { it.write(Prefs.toJson(Prefs.load(this)).toByteArray()) }
                    toast("ההגדרות נשמרו ✅ (כולל הסיסמה — שמרו את הקובץ בצד)")
                } catch (e: Exception) { toast("שמירה נכשלה") }
            }
            REQ_IMPORT -> data.data?.let { u ->
                try {
                    val text = contentResolver.openInputStream(u)!!.use { it.bufferedReader().readText() }
                    conn = Prefs.fromJson(text); Prefs.save(this, conn)
                    toast("ההגדרות יובאו ✅"); openRoot()
                } catch (e: Exception) { toast("זה לא קובץ הגדרות תקין") }
            }
        }
    }

    // ---------------- שיתוף ועדכון ----------------

    private fun shareApp() {
        val msg = "📁 אפליקציית התיקייה המשותפת של הבית\n" +
                "להורדה והתקנה:\n${Updater.APK_URL}\n\n" +
                "אחרי ההתקנה: ⚙️ ← כתובת הראוטר 192.168.150.1 (או ייבוא קובץ הגדרות)"
        val base = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg)
        try { startActivity(Intent(base).setPackage("com.whatsapp")) }
        catch (e: ActivityNotFoundException) { startActivity(Intent.createChooser(base, "שיתוף האפליקציה")) }
    }

    private fun checkUpdate(silent: Boolean) {
        Thread {
            val latest = Updater.latestCode()
            ui.post {
                if (latest != null && latest > BuildConfig.VERSION_CODE) {
                    updateCode = latest; btnUpdate.visibility = View.VISIBLE
                    if (!silent || !getSharedPreferences("upd", MODE_PRIVATE).getBoolean("asked_$latest", false)) {
                        getSharedPreferences("upd", MODE_PRIVATE).edit().putBoolean("asked_$latest", true).apply()
                        askUpdate()
                    }
                } else if (!silent) toast(if (latest == null) "לא ניתן לבדוק עדכונים (אין אינטרנט?)" else "יש לכם את הגרסה האחרונה ✅")
            }
        }.start()
    }

    private fun askUpdate() {
        AlertDialog.Builder(this).setTitle("🔴 גרסה חדשה זמינה")
            .setMessage("להוריד ולהתקין את הגרסה החדשה עכשיו?")
            .setPositiveButton("עדכון") { _, _ -> doUpdate() }
            .setNegativeButton("אחר כך", null).show()
    }

    private fun doUpdate() {
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this).setTitle("נדרש אישור חד-פעמי")
                .setMessage("כדי שהאפליקציה תוכל לעדכן את עצמה, אשרו \"התרה ממקור זה\" במסך שייפתח, וחזרו לכאן.")
                .setPositiveButton("פתיחת ההגדרה") { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }.setNegativeButton("ביטול", null).show()
            return
        }
        task("מוריד עדכון…") { report ->
            Updater.downloadAndInstall(this) { pct -> report("מוריד עדכון… $pct%", pct) }
            null
        }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

}
