package com.orewa.traktsimklsync

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One account block (inside Settings): status line, connect/disconnect buttons, and the code box. */
class AccountViews(
    val svc: String,
    val title: String,
    val status: TextView,
    val connect: Button,
    val disconnect: Button,
    val box: LinearLayout,
    val message: TextView,
    val code: TextView,
    val actions: LinearLayout,
    val openBtn: Button,
    val copyBtn: Button
) {
    var url: String = ""
}

class MainActivity : Activity() {
    companion object {
        private const val REQ_BACKUP = 201
        private const val REQ_RESTORE = 202
        private const val REQ_DIAG = 203
    }

    private val ui = Handler(Looper.getMainLooper())

    private var bg = 0
    private var fg = 0
    private var muted = 0
    private var okColor = 0
    private var errColor = 0
    private var panel = 0
    private var accent = 0
    private var accentFg = 0
    private var logBg = 0
    private var logFg = 0

    private var settingsOpen = false
    private var startingUntil = 0L
    private var renderPending = false

    /** Redraws at most every 250 ms, so a busy sync log does not make the screen lag. */
    private val refresh: () -> Unit = {
        ui.post {
            if (!renderPending) {
                renderPending = true
                ui.postDelayed({
                    renderPending = false
                    render()
                }, 250L)
            }
        }
    }

    private lateinit var scroll: ScrollView
    private lateinit var syncBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var dry: CheckBox
    private lateinit var hint: TextView
    private lateinit var bar: ProgressBar
    private lateinit var barText: TextView
    private lateinit var summary: TextView
    private lateinit var logView: TextView
    private lateinit var settingsHeader: TextView
    private lateinit var settingsBody: LinearLayout
    private lateinit var etTraktId: EditText
    private lateinit var etTraktSecret: EditText
    private lateinit var etTraktRedirect: EditText
    private lateinit var etSimklId: EditText
    private lateinit var etDiscord: EditText
    private lateinit var trakt: AccountViews
    private lateinit var simkl: AccountViews
    private lateinit var anime: CheckBox
    private lateinit var autoCb: CheckBox
    private lateinit var wifiCb: CheckBox
    private lateinit var idleCb: CheckBox
    private lateinit var recheckBtn: Button
    private lateinit var retryBtn: Button
    private lateinit var unmatchedBtn: Button
    private lateinit var resetBtn: Button
    private lateinit var rescueCb: CheckBox
    private lateinit var verifyBtn: Button
    private lateinit var lastVerifyBtn: Button
    private lateinit var backupBtn: Button
    private lateinit var restoreBtn: Button

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun pick(light: String, dark: String): Int = Color.parseColor(if (isNight()) dark else light)

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(radiusDp).toFloat()
        return d
    }

    private fun lp(top: Int): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        p.topMargin = dp(top)
        return p
    }

    private fun addTo(parent: LinearLayout, v: View, top: Int) {
        parent.addView(v, lp(top))
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = sp
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD)
        return t
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = rounded(panel, 14)
        c.setPadding(dp(16), dp(16), dp(16), dp(16))
        return c
    }

    private fun edit(hint: String, secret: Boolean, id: Int): EditText {
        val e = EditText(this)
        e.id = id
        e.hint = hint
        e.setTextColor(fg)
        e.setHintTextColor(muted)
        e.inputType = if (secret) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        return e
    }

    private fun button(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.setOnClickListener { onClick() }
        return b
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun sectionTitle(s: String): TextView {
        val t = text(s, 16f, fg, true)
        t.setPadding(0, dp(18), 0, dp(4))
        return t
    }

    private fun accountBlock(svc: String, title: String): AccountViews {
        val status = text(title, 16f, fg, true)
        val connect = button("Connect") { onConnect(svc) }
        val disconnect = button("Disconnect") { onDisconnect(svc) }

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(4), dp(8), dp(4), dp(8))
        val message = text("", 14f, muted, false)
        val code = text("", 28f, fg, true)
        code.typeface = Typeface.MONOSPACE
        code.setTextIsSelectable(true)
        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        val openBtn = button("Open link") { onOpenLink(svc) }
        val copyBtn = button("Copy code") { onCopyCode(svc) }
        actions.addView(openBtn)
        actions.addView(copyBtn)
        box.addView(message)
        box.addView(code)
        box.addView(actions)
        box.visibility = View.GONE

        return AccountViews(svc, title, status, connect, disconnect, box, message, code, actions, openBtn, copyBtn)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Diag.init(this)
        AutoSync.apply(this)

        bg = pick("#F6F5F2", "#121211")
        fg = pick("#1C1B19", "#ECE9E1")
        muted = pick("#6B6860", "#9B978C")
        okColor = pick("#1B7A3D", "#5DC984")
        errColor = pick("#B3261E", "#FF8A80")
        panel = pick("#FFFFFF", "#1E1D1B")
        accent = pick("#1F4FD8", "#7DA2FF")
        accentFg = pick("#FFFFFF", "#10131C")
        logBg = pick("#201F1C", "#0B0B0A")
        logFg = pick("#E8E5DC", "#D9D6CC")

        settingsOpen = Store.traktAccess.isEmpty() || Store.simklAccess.isEmpty()

        scroll = ScrollView(this)
        scroll.setBackgroundColor(bg)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(28), dp(18), dp(40))
        scroll.addView(root)

        root.addView(text("Trakt to Simkl", 28f, fg, true))
        addTo(root, text("Copies your Trakt watch history to Simkl with the original dates and times. Read-only on Trakt: it never changes your Trakt account.", 14f, muted, false), 4)

        // ---- Sync card (the main screen) ----
        val syncCard = card()
        syncBtn = Button(this)
        syncBtn.isAllCaps = false
        syncBtn.textSize = 18f
        syncBtn.setTypeface(Typeface.DEFAULT_BOLD)
        syncBtn.setTextColor(accentFg)
        syncBtn.background = rounded(accent, 12)
        syncBtn.setOnClickListener { onSync() }
        syncCard.addView(syncBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))

        stopBtn = button("Stop sync") { SyncEngine.cancel() }
        addTo(syncCard, stopBtn, 8)

        dry = CheckBox(this)
        dry.id = 7004
        dry.text = "Preview only (change nothing)"
        dry.setTextColor(fg)
        dry.isChecked = true
        dry.setOnCheckedChangeListener { _, _ -> render() }
        addTo(syncCard, dry, 8)

        hint = text("Connect Trakt and Simkl in Settings at the bottom to start.", 14f, errColor, false)
        addTo(syncCard, hint, 4)

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.isIndeterminate = false
        bar.max = 100
        addTo(syncCard, bar, 8)
        barText = text("", 13f, muted, false)
        addTo(syncCard, barText, 2)

        summary = text("", 14f, muted, false)
        addTo(syncCard, summary, 8)
        addTo(root, syncCard, 18)

        // ---- Log ----
        logView = text("Ready.", 12f, logFg, false)
        logView.typeface = Typeface.MONOSPACE
        logView.background = rounded(logBg, 12)
        logView.setPadding(dp(12), dp(12), dp(12), dp(12))
        logView.minHeight = dp(140)
        logView.setTextIsSelectable(true)
        val savedLog = Store.loadLastLog()
        if (savedLog.isNotEmpty() && SyncEngine.text().isEmpty()) logView.text = savedLog
        addTo(root, logView, 14)

        val logRow = LinearLayout(this)
        logRow.orientation = LinearLayout.HORIZONTAL
        logRow.addView(button("Copy log") { copyLog() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        logRow.addView(button("Share log") { shareLog() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addTo(root, logRow, 4)

        addTo(root, text("A real sync keeps running if you leave the app (you will see a notification with a Stop button). If it is interrupted, the next sync carries on where it stopped.", 12f, muted, false), 8)

        // ---- Settings (at the bottom): keys, accounts, options, Discord ----
        settingsHeader = text("", 17f, fg, true)
        settingsHeader.background = rounded(panel, 14)
        settingsHeader.setPadding(dp(16), dp(16), dp(16), dp(16))
        settingsHeader.setOnClickListener {
            settingsOpen = !settingsOpen
            render()
        }
        addTo(root, settingsHeader, 28)

        settingsBody = card()

        settingsBody.addView(sectionTitle("API keys"))
        etTraktId = edit("Trakt Client ID", false, 7001)
        etTraktSecret = edit("Trakt Client Secret (optional - leave empty if none)", true, 7002)
        etTraktRedirect = edit("Trakt redirect URI (optional)", false, 7006)
        etSimklId = edit("Simkl Client ID", false, 7003)
        etTraktId.setText(Store.traktClientId)
        etTraktSecret.setText(Store.traktClientSecret)
        etTraktRedirect.setText(Store.traktRedirect)
        etSimklId.setText(Store.simklClientId)
        settingsBody.addView(etTraktId)
        settingsBody.addView(etTraktSecret)
        settingsBody.addView(etTraktRedirect)
        settingsBody.addView(etSimklId)
        settingsBody.addView(button("Save keys") {
            saveKeys()
            toast("Saved.")
        })

        settingsBody.addView(sectionTitle("Accounts"))
        trakt = accountBlock("trakt", "Trakt")
        simkl = accountBlock("simkl", "Simkl")
        for (a in listOf(trakt, simkl)) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.addView(a.status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(a.connect)
            row.addView(a.disconnect)
            settingsBody.addView(row)
            settingsBody.addView(a.box)
        }

        settingsBody.addView(sectionTitle("Options"))
        anime = CheckBox(this)
        anime.id = 7005
        anime.text = "Anime: use TVDB season numbers"
        anime.setTextColor(fg)
        anime.isChecked = Store.useTvdbAnime
        anime.setOnCheckedChangeListener { _, checked -> Store.useTvdbAnime = checked }
        settingsBody.addView(anime)

        rescueCb = CheckBox(this)
        rescueCb.id = 7011
        rescueCb.text = "Retry unmatched anime with the other season numbering"
        rescueCb.setTextColor(fg)
        rescueCb.isChecked = Store.rescueAnime
        rescueCb.setOnCheckedChangeListener { _, checked -> Store.rescueAnime = checked }
        settingsBody.addView(rescueCb)

        autoCb = CheckBox(this)
        autoCb.id = 7008
        autoCb.text = "Auto-sync about once a day (after your first sync)"
        autoCb.setTextColor(fg)
        autoCb.isChecked = Store.autoSync
        autoCb.setOnCheckedChangeListener { _, checked ->
            Store.autoSync = checked
            AutoSync.apply(this, true)
            if (checked) askNotifications()
        }
        settingsBody.addView(autoCb)

        wifiCb = CheckBox(this)
        wifiCb.id = 7010
        wifiCb.text = "Auto-sync on Wi-Fi only"
        wifiCb.setTextColor(fg)
        wifiCb.isChecked = Store.autoWifiOnly
        wifiCb.setOnCheckedChangeListener { _, checked ->
            Store.autoWifiOnly = checked
            AutoSync.apply(this, true)
        }
        settingsBody.addView(wifiCb)

        unmatchedBtn = button("Unmatched titles") { showUnmatched() }
        settingsBody.addView(unmatchedBtn)
        retryBtn = button("Retry unmatched plays") { onRetryUnmatched() }
        settingsBody.addView(retryBtn)
        recheckBtn = button("Re-read full Trakt history") { onRecheck() }
        settingsBody.addView(recheckBtn)
        resetBtn = button("Forget what was synced") { onReset() }
        settingsBody.addView(resetBtn)

        settingsBody.addView(sectionTitle("Tools"))
        verifyBtn = button("Verify (Trakt vs Simkl)") { onVerify() }
        settingsBody.addView(verifyBtn)
        lastVerifyBtn = button("Last verify result") { showVerify() }
        settingsBody.addView(lastVerifyBtn)
        val backupRow = LinearLayout(this)
        backupRow.orientation = LinearLayout.HORIZONTAL
        backupBtn = button("Save backup") {
            pickSave("trakt-simkl-backup-" + stampName(false) + ".json", "application/json", REQ_BACKUP)
        }
        restoreBtn = button("Restore backup") { pickOpen(REQ_RESTORE) }
        backupRow.addView(backupBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        backupRow.addView(restoreBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        settingsBody.addView(backupRow)

        settingsBody.addView(sectionTitle("Diagnostics"))
        settingsBody.addView(
            text(
                "Records what the app does: an event log with every request's timing, a performance table with one row per run, " +
                    "crashes, and why Android closed the app. After a few days, save the file and send it for analysis. " +
                    "It has no tokens, keys or webhook, but it does list titles Simkl could not match.",
                12f, muted, false
            )
        )
        val diagRow = LinearLayout(this)
        diagRow.orientation = LinearLayout.HORIZONTAL
        diagRow.addView(
            button("Save diagnostics file") { pickSave("trakt-simkl-diagnostics-" + stampName(true) + ".zip", "application/zip", REQ_DIAG) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        diagRow.addView(
            button("Share summary") { shareText("Trakt to Simkl diagnostics summary", Diag.reportText()) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        settingsBody.addView(diagRow)

        settingsBody.addView(sectionTitle("Discord report"))
        settingsBody.addView(
            text("Paste a Discord webhook URL (channel settings > Integrations > Webhooks) to get a report after every sync.", 12f, muted, false)
        )
        etDiscord = edit("Discord webhook URL", true, 7007)
        etDiscord.setText(Store.discordWebhook)
        settingsBody.addView(etDiscord)
        val discordRow = LinearLayout(this)
        discordRow.orientation = LinearLayout.HORIZONTAL
        discordRow.addView(button("Save webhook") { saveWebhook() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        discordRow.addView(button("Send test") { sendTestReport() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        settingsBody.addView(discordRow)
        idleCb = CheckBox(this)
        idleCb.id = 7009
        idleCb.text = "Also report when nothing is new"
        idleCb.setTextColor(fg)
        idleCb.isChecked = Store.discordOnIdle
        idleCb.setOnCheckedChangeListener { _, checked -> Store.discordOnIdle = checked }
        settingsBody.addView(idleCb)

        settingsBody.addView(
            text(
                "Sync cache: the first sync reads your whole Trakt history and remembers it. Later syncs only ask Trakt for plays since the last sync. " +
                    "Simkl limits: 1 write per second, and free accounts get 500 requests a day (about 1 request per 300 plays). " +
                    "Keys, tokens and the webhook are stored encrypted on this phone.",
                12f, muted, false
            )
        )
        val build = try {
            val info = packageManager.getPackageInfo(packageName, 0)
            "Version " + info.versionName + " (build " + info.versionCode + ")"
        } catch (e: Exception) {
            "Version unknown"
        }
        settingsBody.addView(text(build, 12f, muted, false))
        addTo(root, settingsBody, 8)

        setContentView(scroll)
        render()
    }

    override fun onResume() {
        super.onResume()
        Auth.onChange = refresh
        SyncEngine.addListener(refresh)
        render()
    }

    override fun onPause() {
        super.onPause()
        Auth.onChange = null
        SyncEngine.removeListener(refresh)
    }

    private fun saveKeys() {
        Store.traktClientId = etTraktId.text.toString().trim()
        Store.traktClientSecret = etTraktSecret.text.toString().trim()
        Store.traktRedirect = etTraktRedirect.text.toString().trim()
        Store.simklClientId = etSimklId.text.toString().trim()
    }

    /** Returns false (and saves nothing) if the text is not a Discord webhook URL. Empty turns reports off. */
    private fun saveWebhook(): Boolean {
        val v = etDiscord.text.toString().trim()
        if (v.isNotEmpty() && !Discord.isValid(v)) {
            toast("That is not a Discord webhook URL. It should look like https://discord.com/api/webhooks/123/abc")
            return false
        }
        Store.discordWebhook = v
        toast(if (v.isEmpty()) "Discord reports are off." else "Webhook saved.")
        return true
    }

    private fun sendTestReport() {
        if (!saveWebhook()) return
        if (!Discord.configured()) {
            toast("Paste a webhook URL first.")
            return
        }
        Thread {
            val err = Discord.sendTest()
            runOnUiThread {
                toast(if (err == null) "Test message sent." else "Could not send: $err")
            }
        }.start()
    }

    private fun account(svc: String): AccountViews = if (svc == "trakt") trakt else simkl

    private fun confirm(message: String, yes: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 71)
        }
    }

    private fun copyText(label: String, body: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, body))
        toast("Copied.")
    }

    private fun shareText(subject: String, body: String) {
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_SUBJECT, subject)
        i.putExtra(Intent.EXTRA_TEXT, body)
        try {
            startActivity(Intent.createChooser(i, "Share"))
        } catch (e: ActivityNotFoundException) {
            toast("Nothing to share with.")
        }
    }

    private fun copyLog() {
        val t = SyncEngine.text()
        if (t.isEmpty()) toast("The log is empty.") else copyText("Sync log", t)
    }

    private fun shareLog() {
        val t = SyncEngine.text()
        if (t.isEmpty()) toast("The log is empty.") else shareText("Trakt to Simkl sync log", t)
    }

    private fun showUnmatched() {
        val m = Store.loadUnmatchedTitles()
        if (m.isEmpty()) {
            toast("No unmatched titles.")
            return
        }
        val sb = StringBuilder()
        for (e in m.entries.sortedByDescending { it.value }) {
            sb.append("\u2022 ").append(e.key).append(" - ").append(e.value).append(" plays\n")
        }
        val body = sb.toString().trim()
        AlertDialog.Builder(this)
            .setTitle("Simkl could not match")
            .setMessage(body)
            .setPositiveButton("Share") { _, _ -> shareText("Unmatched titles", body) }
            .setNeutralButton("Copy") { _, _ -> copyText("Unmatched titles", body) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun stampName(withTime: Boolean): String =
        SimpleDateFormat(if (withTime) "yyyyMMdd-HHmm" else "yyyyMMdd", Locale.US).format(Date())

    private fun pickSave(name: String, mime: String, code: Int) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = mime
        i.putExtra(Intent.EXTRA_TITLE, name)
        try {
            startActivityForResult(i, code)
        } catch (e: ActivityNotFoundException) {
            toast("No file picker found.")
        }
    }

    private fun pickOpen(code: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        try {
            startActivityForResult(i, code)
        } catch (e: ActivityNotFoundException) {
            toast("No file picker found.")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        val uri = data.data ?: return
        if (requestCode == REQ_BACKUP) {
            writeTo(uri, "Backup saved.") { Backup.export().toByteArray(Charsets.UTF_8) }
        } else if (requestCode == REQ_DIAG) {
            writeTo(uri, "Diagnostics file saved.") { Diag.buildZip() }
        } else if (requestCode == REQ_RESTORE) {
            readBackup(uri)
        }
    }

    /** Builds the bytes and writes them to the chosen file, off the main thread. */
    private fun writeTo(uri: Uri, okMsg: String, produce: () -> ByteArray) {
        Thread {
            val err = try {
                val bytes = produce()
                val os = contentResolver.openOutputStream(uri)
                if (os == null) {
                    "Could not open the file."
                } else {
                    os.use { it.write(bytes) }
                    ""
                }
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            runOnUiThread { toast(if (err.isEmpty()) okMsg else "Failed: $err") }
        }.start()
    }

    private fun readBackup(uri: Uri) {
        Thread {
            try {
                val stream = contentResolver.openInputStream(uri) ?: throw SyncError("Could not open the file.")
                val text = stream.use { String(it.readBytes(), Charsets.UTF_8) }
                val s = Backup.parse(text)
                runOnUiThread { confirmRestore(s) }
            } catch (e: Exception) {
                runOnUiThread { toast("Could not read the backup: " + (e.message ?: e.toString())) }
            }
        }.start()
    }

    private fun confirmRestore(s: Backup.Summary) {
        if (SyncEngine.running) {
            toast("Wait for the running sync to finish first.")
            return
        }
        val diff = Backup.mismatch(s)
        val warn = if (diff.isEmpty()) "" else "\n\nWarning: this backup is from a different $diff account."
        confirm(
            "Restore the backup from " + s.exportedAt + "?\n" + s.plays + " plays remembered, " + s.unmatched +
                " unmatched. This replaces the current sync memory (keys and logins are not touched)." + warn,
            "Restore"
        ) {
            Backup.apply(s)
            toast("Backup restored.")
            render()
        }
    }

    private fun onVerify() {
        confirm(
            "Compare your Trakt watched lists with Simkl? It reads two lists from Trakt and checks your titles on Simkl in " +
                "batches of 100 (a few dozen requests; free accounts get 500 a day). Nothing is changed.",
            "Verify"
        ) {
            saveKeys()
            val started = SyncEngine.startVerify { r -> ui.post { toast(r.message) } }
            if (!started) toast("Something is already running.")
            render()
        }
    }

    private fun showVerify() {
        val body = Store.loadVerify()
        if (body.isEmpty()) {
            toast("No verify result yet.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Last verify result")
            .setMessage(body)
            .setPositiveButton("Share") { _, _ -> shareText("Trakt vs Simkl verify", body) }
            .setNeutralButton("Copy") { _, _ -> copyText("Verify result", body) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun onConnect(svc: String) {
        saveKeys()
        val err = Auth.start(svc)
        if (err != null) toast(err)
    }

    private fun onDisconnect(svc: String) {
        confirm("Disconnect " + account(svc).title + "?", "Disconnect") { Auth.disconnect(svc) }
    }

    private fun onOpenLink(svc: String) {
        val url = account(svc).url
        if (!url.startsWith("https://")) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast("No browser found.")
        }
    }

    private fun onCopyCode(svc: String) {
        copyText("code", account(svc).code.text.toString())
    }

    private fun onSync() {
        if (dry.isChecked) {
            startSync(true)
            return
        }
        confirm("Send your Trakt history to Simkl now?", "Sync") { startSync(false) }
    }

    private fun startSync(preview: Boolean) {
        saveKeys()
        if (preview) {
            SyncEngine.start(true, "Preview")
        } else {
            askNotifications()
            startingUntil = System.currentTimeMillis() + 4000L
            try {
                SyncService.start(this, false)
            } catch (e: Exception) {
                // If Android refuses the background service, still sync (it just stops if you leave the app).
                toast("Could not start the background service; syncing inside the app instead.")
                SyncEngine.start(false, "Manual")
            }
            ui.postDelayed({ render() }, 4200L)
        }
        render()
    }

    private fun onRecheck() {
        confirm("Next sync will read your full Trakt history again (plays already sent are skipped).", "OK") {
            Store.resetCursor()
            render()
        }
    }

    private fun onRetryUnmatched() {
        confirm("Try the plays Simkl could not match again on the next sync? This re-reads your full Trakt history.", "Retry") {
            Store.clearUnmatched()
            render()
        }
    }

    private fun onReset() {
        confirm(
            "Forget which plays were already synced? The next sync sends everything again; Simkl skips plays it already has.",
            "Forget"
        ) {
            Store.forgetSynced()
            render()
        }
    }

    private fun render() {
        val traktOn = Store.traktAccess.isNotEmpty()
        val simklOn = Store.simklAccess.isNotEmpty()
        renderAccount(trakt, traktOn)
        renderAccount(simkl, simklOn)

        val running = SyncEngine.running
        val starting = !running && System.currentTimeMillis() < startingUntil
        val ready = traktOn && simklOn
        syncBtn.isEnabled = !running && !starting && ready
        syncBtn.alpha = if (syncBtn.isEnabled) 1f else 0.45f
        syncBtn.text = if (running || starting) "Working..." else if (dry.isChecked) "Preview sync" else "Sync now"
        stopBtn.visibility = if (running) View.VISIBLE else View.GONE
        hint.visibility = if (ready) View.GONE else View.VISIBLE

        val total = SyncEngine.progressTotal
        if (running && total > 0) {
            bar.visibility = View.VISIBLE
            barText.visibility = View.VISIBLE
            bar.max = total
            bar.progress = SyncEngine.progressDone
            barText.text = "Batch " + SyncEngine.progressDone + " of " + total
        } else {
            bar.visibility = View.GONE
            barText.visibility = View.GONE
        }

        if (running) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        summary.text = if (Store.lastSync.isEmpty()) {
            "Never synced yet."
        } else {
            "Last sync " + Store.lastSync + ": " + Store.lastMovies + " movies, " + Store.lastEpisodes +
                " episodes added. " + Store.syncedCount + " plays remembered."
        }

        val t = SyncEngine.text()
        if (t.isNotEmpty() && logView.text.toString() != t) {
            logView.text = t
            if (running) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }

        settingsHeader.text = if (settingsOpen) "Settings   \u25B4" else "Settings   \u25BE"
        settingsBody.visibility = if (settingsOpen) View.VISIBLE else View.GONE
        recheckBtn.isEnabled = !running
        resetBtn.isEnabled = !running
        retryBtn.text = "Retry unmatched plays (" + Store.unmatchedCount + ")"
        retryBtn.isEnabled = !running && Store.unmatchedCount > 0L
        unmatchedBtn.text = "Unmatched titles (" + Store.unmatchedTitleCount + ")"
        unmatchedBtn.isEnabled = Store.unmatchedTitleCount > 0L
        verifyBtn.isEnabled = !running && ready
        lastVerifyBtn.isEnabled = Store.hasVerify
        backupBtn.isEnabled = !running
        restoreBtn.isEnabled = !running
    }

    private fun renderAccount(a: AccountViews, connected: Boolean) {
        a.status.text = a.title + (if (connected) ": connected" else ": not connected")
        a.status.setTextColor(if (connected) okColor else fg)
        a.connect.text = if (connected) "Reconnect" else "Connect"
        a.disconnect.visibility = if (connected) View.VISIBLE else View.GONE
        val st = Auth.state(a.svc)
        if (st == null) {
            a.box.visibility = View.GONE
            return
        }
        a.box.visibility = View.VISIBLE
        a.message.text = st.message
        a.message.setTextColor(
            if (st.state == "error") errColor else if (st.state == "done") okColor else muted
        )
        val pending = st.state == "pending"
        a.code.text = if (pending) (st.code ?: "") else ""
        a.code.visibility = if (pending) View.VISIBLE else View.GONE
        a.actions.visibility = if (pending) View.VISIBLE else View.GONE
        a.url = st.url ?: ""
    }
}
