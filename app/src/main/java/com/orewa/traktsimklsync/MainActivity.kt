package com.orewa.traktsimklsync

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** One account block: status line, connect/disconnect buttons, and the code box. */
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
    private val ui = Handler(Looper.getMainLooper())

    private var bg = 0
    private var fg = 0
    private var muted = 0
    private var okColor = 0
    private var errColor = 0
    private var logBg = 0
    private var logFg = 0

    private lateinit var scroll: ScrollView
    private lateinit var etTraktId: EditText
    private lateinit var etTraktSecret: EditText
    private lateinit var etTraktRedirect: EditText
    private lateinit var etSimklId: EditText
    private lateinit var trakt: AccountViews
    private lateinit var simkl: AccountViews
    private lateinit var dry: CheckBox
    private lateinit var anime: CheckBox
    private lateinit var syncBtn: Button
    private lateinit var resetBtn: Button
    private lateinit var summary: TextView
    private lateinit var logView: TextView

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun pick(light: String, dark: String): Int = Color.parseColor(if (isNight()) dark else light)

    private fun text(s: String, sp: Float, color: Int, bold: Boolean): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = sp
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD)
        return t
    }

    private fun heading(s: String): TextView {
        val t = text(s, 18f, fg, true)
        t.setPadding(0, dp(26), 0, dp(6))
        return t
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

    private fun accountBlock(svc: String, title: String): AccountViews {
        val status = text(title, 16f, fg, true)
        val connect = button("Connect $title") { onConnect(svc) }
        val disconnect = button("Disconnect") { onDisconnect(svc) }

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(12), dp(10), dp(12), dp(10))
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

        val v = AccountViews(svc, title, status, connect, disconnect, box, message, code, actions, openBtn, copyBtn)
        return v
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)

        bg = pick("#F6F5F2", "#171715")
        fg = pick("#1C1B19", "#ECE9E1")
        muted = pick("#6B6860", "#9B978C")
        okColor = pick("#1B7A3D", "#5DC984")
        errColor = pick("#B3261E", "#FF8A80")
        logBg = pick("#201F1C", "#0F0F0E")
        logFg = pick("#E8E5DC", "#D9D6CC")

        scroll = ScrollView(this)
        scroll.setBackgroundColor(bg)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(28), dp(20), dp(40))
        scroll.addView(root)

        root.addView(text("Trakt to Simkl", 26f, fg, true))
        root.addView(text("Copies your Trakt watch history to Simkl with the original dates and times.", 14f, muted, false))

        root.addView(heading("API keys"))
        etTraktId = edit("Trakt Client ID", false, 7001)
        etTraktSecret = edit("Trakt Client Secret (optional - leave empty if none)", true, 7002)
        etTraktRedirect = edit("Trakt redirect URI (optional)", false, 7006)
        etSimklId = edit("Simkl Client ID", false, 7003)
        etTraktId.setText(Store.traktClientId)
        etTraktSecret.setText(Store.traktClientSecret)
        etTraktRedirect.setText(Store.traktRedirect)
        etSimklId.setText(Store.simklClientId)
        root.addView(etTraktId)
        root.addView(etTraktSecret)
        root.addView(etTraktRedirect)
        root.addView(etSimklId)
        root.addView(button("Save keys") {
            saveKeys()
            toast("Saved.")
        })

        root.addView(heading("Accounts"))
        trakt = accountBlock("trakt", "Trakt")
        simkl = accountBlock("simkl", "Simkl")
        for (a in listOf(trakt, simkl)) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.addView(a.status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(a.connect)
            row.addView(a.disconnect)
            root.addView(row)
            root.addView(a.box)
        }

        root.addView(heading("Sync"))
        root.addView(text("Read-only on Trakt: this app can only read your watch history. It never adds, edits or deletes anything on your Trakt account.", 13f, muted, false))
        dry = CheckBox(this)
        dry.id = 7004
        dry.text = "Preview only (change nothing)"
        dry.setTextColor(fg)
        dry.isChecked = true
        dry.setOnCheckedChangeListener { _, _ -> render() }
        root.addView(dry)

        anime = CheckBox(this)
        anime.id = 7005
        anime.text = "Anime: use TVDB season numbers"
        anime.setTextColor(fg)
        anime.isChecked = Store.useTvdbAnime
        anime.setOnCheckedChangeListener { _, checked -> Store.useTvdbAnime = checked }
        root.addView(anime)

        syncBtn = button("Preview sync") { onSync() }
        root.addView(syncBtn)
        summary = text("", 14f, muted, false)
        summary.setPadding(0, dp(8), 0, dp(8))
        root.addView(summary)

        logView = text("Ready.", 12f, logFg, false)
        logView.typeface = Typeface.MONOSPACE
        logView.setBackgroundColor(logBg)
        logView.setPadding(dp(12), dp(12), dp(12), dp(12))
        logView.minHeight = dp(140)
        logView.setTextIsSelectable(true)
        root.addView(logView)

        resetBtn = button("Forget what was synced") { onReset() }
        root.addView(resetBtn)
        root.addView(text("Keep the app open until it says Done. If it is interrupted, the next sync carries on where it stopped.", 12f, muted, false))

        setContentView(scroll)
        render()
    }

    override fun onResume() {
        super.onResume()
        val refresh: () -> Unit = { ui.post { render() } }
        Auth.onChange = refresh
        SyncEngine.onChange = refresh
        render()
    }

    override fun onPause() {
        super.onPause()
        Auth.onChange = null
        SyncEngine.onChange = null
    }

    private fun saveKeys() {
        Store.traktClientId = etTraktId.text.toString().trim()
        Store.traktClientSecret = etTraktSecret.text.toString().trim()
        Store.traktRedirect = etTraktRedirect.text.toString().trim()
        Store.simklClientId = etSimklId.text.toString().trim()
    }

    private fun account(svc: String): AccountViews = if (svc == "trakt") trakt else simkl

    private fun onConnect(svc: String) {
        saveKeys()
        val err = Auth.start(svc)
        if (err != null) toast(err)
    }

    private fun onDisconnect(svc: String) {
        AlertDialog.Builder(this)
            .setMessage("Disconnect " + account(svc).title + "?")
            .setPositiveButton("Disconnect") { _, _ -> Auth.disconnect(svc) }
            .setNegativeButton("Cancel", null)
            .show()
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
        val code = account(svc).code.text.toString()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("code", code))
        toast("Code copied.")
    }

    private fun onSync() {
        val preview = dry.isChecked
        if (preview) {
            startSync(true)
            return
        }
        AlertDialog.Builder(this)
            .setMessage("Send your Trakt history to Simkl now?")
            .setPositiveButton("Sync") { _, _ -> startSync(false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startSync(preview: Boolean) {
        saveKeys()
        SyncEngine.start(preview)
        render()
    }

    private fun onReset() {
        AlertDialog.Builder(this)
            .setMessage("Forget which plays were already synced? The next sync sends everything again; Simkl skips plays it already has.")
            .setPositiveButton("Forget") { _, _ ->
                Store.forgetSynced()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun render() {
        val traktOn = Store.traktAccess.isNotEmpty()
        val simklOn = Store.simklAccess.isNotEmpty()
        renderAccount(trakt, traktOn)
        renderAccount(simkl, simklOn)

        val running = SyncEngine.running
        syncBtn.isEnabled = !running && traktOn && simklOn
        syncBtn.text = if (running) "Working..." else if (dry.isChecked) "Preview sync" else "Sync now"
        resetBtn.isEnabled = !running
        if (running) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        summary.text = if (Store.lastSync.isEmpty()) {
            "Never synced yet."
        } else {
            "Last sync " + Store.lastSync + ": " + Store.lastMovies + " movies, " + Store.lastEpisodes +
                " episodes added. " + Store.syncedCount + " plays tracked."
        }

        val t = SyncEngine.text()
        if (t.isNotEmpty() && logView.text.toString() != t) {
            logView.text = t
            if (running) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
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
