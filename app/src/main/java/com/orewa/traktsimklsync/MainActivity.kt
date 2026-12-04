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
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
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

/**
 * Four tabs: Sync (status and the big buttons), Log, Tools, Settings.
 * Everything is built in code (no layout files, no libraries).
 */
class MainActivity : Activity() {
    companion object {
        private const val REQ_BACKUP = 201
        private const val REQ_RESTORE = 202
        private const val REQ_DIAG = 203
        const val ACTION_SYNC_NOW = "com.orewa.traktsimklsync.SYNC_NOW"
        const val ACTION_PREVIEW = "com.orewa.traktsimklsync.PREVIEW"
        private const val STATE_TAB = "tab"
        private const val K_PRIMARY = 0
        private const val K_TONAL = 1
        private const val K_DANGER = 2
    }

    private val ui = Handler(Looper.getMainLooper())

    // palette
    private var bg = 0
    private var fg = 0
    private var muted = 0
    private var line = 0
    private var panel = 0
    private var panel2 = 0
    private var accent = 0
    private var accentFg = 0
    private var okColor = 0
    private var errColor = 0
    private var warnColor = 0
    private var logBg = 0
    private var logFg = 0
    private var ripple = 0

    private var tab = 0
    private var keysOpen = false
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

    private val pages = ArrayList<ScrollView>()
    private val tabLabels = ArrayList<TextView>()
    private val tabBars = ArrayList<View>()

    // Sync tab
    private lateinit var chipTrakt: TextView
    private lateinit var chipSimkl: TextView
    private lateinit var chipPlan: TextView
    private lateinit var heroTitle: TextView
    private lateinit var heroSub: TextView
    private lateinit var heroStatus: TextView
    private lateinit var bar: ProgressBar
    private lateinit var idleRow: LinearLayout
    private lateinit var previewBtn: Button
    private lateinit var syncBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var connectBtn: Button
    private lateinit var statRemembered: TextView
    private lateinit var statUnmatched: TextView
    private lateinit var statAdded: TextView

    // Log tab
    private lateinit var logScroll: ScrollView
    private lateinit var logView: TextView
    private lateinit var logEmpty: TextView

    // Tools tab
    private lateinit var doctorBtn: Button
    private lateinit var doctorBox: LinearLayout
    private lateinit var fixGapsBtn: Button
    private lateinit var verifyBtn: Button
    private lateinit var lastVerifyBtn: Button
    private lateinit var unmatchedBtn: Button
    private lateinit var retryBtn: Button
    private lateinit var recheckBtn: Button
    private lateinit var resetBtn: Button
    private lateinit var backupBtn: Button
    private lateinit var restoreBtn: Button

    // Settings tab
    private lateinit var trakt: AccountViews
    private lateinit var simkl: AccountViews
    private lateinit var keysToggle: TextView
    private lateinit var keysBody: LinearLayout
    private lateinit var etTraktId: EditText
    private lateinit var etTraktSecret: EditText
    private lateinit var etTraktRedirect: EditText
    private lateinit var etSimklId: EditText
    private lateinit var etDiscord: EditText

    // ---------------------------------------------------------------- helpers

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun pick(light: String, dark: String): Int = Color.parseColor(if (isNight()) dark else light)

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(radiusDp).toFloat()
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeColor)
        return d
    }

    private fun lp(top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        p.topMargin = dp(top)
        p.bottomMargin = dp(bottom)
        return p
    }

    private fun weight(leftMargin: Int): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        p.leftMargin = dp(leftMargin)
        return p
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = sp
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD)
        return t
    }

    private fun enable(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.4f
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /** A rounded panel. */
    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = rounded(panel, 16, line, 1)
        c.setPadding(dp(16), dp(16), dp(16), dp(16))
        return c
    }

    private fun sectionLabel(s: String): TextView {
        val t = text(s.uppercase(), 11f, muted, true)
        t.letterSpacing = 0.1f
        t.setPadding(dp(4), dp(10), 0, dp(6))
        return t
    }

    private fun cardTitle(s: String): TextView = text(s, 16f, fg, true)

    private fun cardText(s: String): TextView {
        val t = text(s, 13f, muted, false)
        t.setPadding(0, dp(2), 0, dp(10))
        return t
    }

    private fun divider(): View {
        val v = View(this)
        v.setBackgroundColor(line)
        return v
    }

    /** A thin line with margins (a bare View would measure 0 high). */
    private fun addDivider(parent: LinearLayout, top: Int, bottom: Int) {
        val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        p.topMargin = dp(top)
        p.bottomMargin = dp(bottom)
        parent.addView(divider(), p)
    }

    private fun btn(label: String, kind: Int, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = 14f
        b.setTypeface(Typeface.DEFAULT_BOLD)
        b.minWidth = 0
        b.minHeight = 0
        b.minimumWidth = 0
        b.minimumHeight = 0
        b.setPadding(dp(14), dp(11), dp(14), dp(11))
        val base: GradientDrawable
        if (kind == K_PRIMARY) {
            base = rounded(accent, 12)
            b.setTextColor(accentFg)
        } else if (kind == K_DANGER) {
            base = rounded(Color.TRANSPARENT, 12, errColor, 1)
            b.setTextColor(errColor)
        } else {
            base = rounded(panel2, 12)
            b.setTextColor(fg)
        }
        b.background = RippleDrawable(ColorStateList.valueOf(ripple), base, null)
        b.stateListAnimator = null
        b.setOnClickListener { onClick() }
        return b
    }

    /** Buttons side by side, equal width. */
    private fun rowOf(vararg views: View): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        var first = true
        for (v in views) {
            r.addView(v, weight(if (first) 0 else 8))
            first = false
        }
        return r
    }

    private fun edit(hint: String, secret: Boolean, id: Int): EditText {
        val e = EditText(this)
        e.id = id
        e.hint = hint
        e.textSize = 14f
        e.setTextColor(fg)
        e.setHintTextColor(muted)
        e.inputType = if (secret) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        return e
    }

    private fun switchRow(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, dp(8), 0, dp(8))
        val sw = Switch(this)
        sw.text = label
        sw.textSize = 15f
        sw.setTextColor(fg)
        sw.isChecked = checked
        sw.setOnCheckedChangeListener { _, c -> onChange(c) }
        box.addView(sw)
        if (hint.isNotEmpty()) {
            val h = text(hint, 12f, muted, false)
            h.setPadding(0, dp(2), dp(56), 0)
            box.addView(h)
        }
        return box
    }

    private fun chip(): TextView {
        val t = text("", 12f, muted, true)
        t.setPadding(dp(10), dp(5), dp(10), dp(5))
        return t
    }

    private fun setChip(t: TextView, label: String, color: Int) {
        t.text = label
        t.setTextColor(color)
        t.background = rounded((color and 0x00FFFFFF) or 0x26000000, 20)
    }

    private fun stat(value: TextView, label: String): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = rounded(panel, 14, line, 1)
        box.setPadding(dp(12), dp(12), dp(12), dp(12))
        value.textSize = 20f
        value.setTypeface(Typeface.DEFAULT_BOLD)
        value.setTextColor(fg)
        box.addView(value)
        box.addView(text(label, 11f, muted, false))
        return box
    }

    private fun newPage(): LinearLayout {
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(16), dp(20), dp(16), dp(28))
        val sv = ScrollView(this)
        sv.isFillViewport = false
        sv.addView(body)
        pages.add(sv)
        return body
    }

    // ------------------------------------------------------------- building

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Diag.init(this)
        AutoSync.apply(this)

        bg = pick("#F4F3EF", "#0F0F10")
        fg = pick("#1A1A1A", "#EDEDED")
        muted = pick("#6F6C65", "#9A9AA2")
        line = pick("#E2DFD7", "#2B2B30")
        panel = pick("#FFFFFF", "#1A1A1C")
        panel2 = pick("#ECEAE4", "#2A2A2F")
        accent = pick("#3750E6", "#92A5FF")
        accentFg = pick("#FFFFFF", "#0E1022")
        okColor = pick("#17803D", "#5FD38D")
        errColor = pick("#C62828", "#FF8A80")
        warnColor = pick("#B26A00", "#FFC857")
        logBg = pick("#16161C", "#0A0A0C")
        logFg = pick("#E6E6EA", "#D6D6DC")
        ripple = if (isNight()) 0x33FFFFFF else 0x22000000

        window.statusBarColor = bg
        window.navigationBarColor = panel
        if (!isNight() && Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }

        val ready = Store.traktAccess.isNotEmpty() && Store.simklAccess.isNotEmpty()
        keysOpen = Store.traktClientId.isEmpty() || Store.simklClientId.isEmpty()
        tab = if (savedInstanceState != null) savedInstanceState.getInt(STATE_TAB, 0) else (if (ready) 0 else 3)

        buildSyncTab()
        buildLogTab()
        buildToolsTab()
        buildSettingsTab()

        val content = FrameLayout(this)
        for (p in pages) {
            content.addView(p, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        val nav = LinearLayout(this)
        nav.orientation = LinearLayout.HORIZONTAL
        nav.setBackgroundColor(panel)
        val names = listOf("Sync", "Log", "Tools", "Settings")
        for (i in names.indices) {
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.gravity = Gravity.CENTER_HORIZONTAL
            val indicator = View(this)
            item.addView(indicator, LinearLayout.LayoutParams(dp(32), dp(3)))
            val label = text(names[i], 12f, muted, true)
            label.gravity = Gravity.CENTER
            label.setPadding(0, dp(9), 0, dp(11))
            item.addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            item.setOnClickListener { selectTab(i) }
            tabBars.add(indicator)
            tabLabels.add(label)
            nav.addView(item, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(bg)
        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(divider(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
        root.addView(nav, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)

        selectTab(tab)
        render()
        if (savedInstanceState == null) handleIntent(intent)
    }

    private fun buildSyncTab() {
        val body = newPage()
        body.addView(text("Trakt to Simkl", 26f, fg, true))
        body.addView(text("Watch history sync. Read-only on Trakt.", 13f, muted, false))

        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        chipTrakt = chip()
        chipSimkl = chip()
        chipPlan = chip()
        chips.addView(chipTrakt)
        val gap1 = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        gap1.leftMargin = dp(8)
        chips.addView(chipSimkl, gap1)
        val gap2 = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        gap2.leftMargin = dp(8)
        chips.addView(chipPlan, gap2)
        body.addView(chips, lp(14, 0))

        val hero = card()
        heroTitle = text("", 22f, fg, true)
        heroSub = text("", 14f, muted, false)
        heroSub.setPadding(0, dp(4), 0, 0)
        heroStatus = text("", 12f, muted, false)
        heroStatus.typeface = Typeface.MONOSPACE
        heroStatus.setPadding(0, dp(10), 0, 0)
        hero.addView(heroTitle)
        hero.addView(heroSub)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.isIndeterminate = false
        bar.max = 100
        bar.progressTintList = ColorStateList.valueOf(accent)
        hero.addView(bar, lp(12, 0))
        hero.addView(heroStatus)

        previewBtn = btn("Preview", K_TONAL) { startSync(true) }
        syncBtn = btn("Sync now", K_PRIMARY) { onSync() }
        idleRow = rowOf(previewBtn, syncBtn)
        hero.addView(idleRow, lp(16, 0))
        stopBtn = btn("Stop", K_DANGER) { SyncEngine.cancel() }
        hero.addView(stopBtn, lp(16, 0))
        connectBtn = btn("Open Settings", K_PRIMARY) { selectTab(3) }
        hero.addView(connectBtn, lp(16, 0))
        body.addView(hero, lp(16, 12))

        statRemembered = text("0", 20f, fg, true)
        statUnmatched = text("0", 20f, fg, true)
        statAdded = text("0", 20f, fg, true)
        body.addView(
            rowOf(stat(statRemembered, "Plays remembered"), stat(statUnmatched, "Unmatched titles"), stat(statAdded, "Added last sync")),
            lp(0, 0)
        )

        body.addView(
            text(
                "A real sync keeps running if you leave the app (a notification shows progress, with a Stop button). If it is interrupted, the next sync carries on where it stopped.",
                12f, muted, false
            ),
            lp(16, 0)
        )
    }

    private fun buildLogTab() {
        val body = newPage()
        logScroll = pages[pages.size - 1]
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val title = text("Activity log", 22f, fg, true)
        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(btn("Copy", K_TONAL) { copyLog() })
        val shareBtn = btn("Share", K_TONAL) { shareLog() }
        val sp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        sp.leftMargin = dp(8)
        header.addView(shareBtn, sp)
        body.addView(header)

        val logCard = LinearLayout(this)
        logCard.orientation = LinearLayout.VERTICAL
        logCard.background = rounded(logBg, 14)
        logCard.setPadding(dp(14), dp(14), dp(14), dp(14))
        logView = text("", 12f, logFg, false)
        logView.typeface = Typeface.MONOSPACE
        logView.setTextIsSelectable(true)
        logEmpty = text("Nothing yet. Run a preview or a sync and the details appear here.", 13f, logFg, false)
        val saved = Store.loadLastLog()
        if (saved.isNotEmpty() && SyncEngine.text().isEmpty()) logView.text = saved
        logCard.addView(logEmpty)
        logCard.addView(logView)
        body.addView(logCard, lp(14, 0))
    }

    private fun buildToolsTab() {
        val body = newPage()
        body.addView(text("Tools", 26f, fg, true))

        body.addView(sectionLabel("Health"))
        val doctor = card()
        doctor.addView(cardTitle("Doctor"))
        doctor.addView(
            cardText("Checks your logins, keys, permissions, battery limits and the daily job, and offers a one-tap fix for each problem. Uses 2 small requests.")
        )
        doctorBtn = btn("Run checks", K_PRIMARY) { runDoctor() }
        doctor.addView(doctorBtn)
        doctorBox = LinearLayout(this)
        doctorBox.orientation = LinearLayout.VERTICAL
        doctor.addView(doctorBox, lp(8, 0))
        body.addView(doctor, lp(0, 12))

        body.addView(sectionLabel("Check"))
        val verify = card()
        verify.addView(cardTitle("Verify"))
        verify.addView(cardText("Compares what Trakt says you watched with what Simkl has, and lists the gaps. About a few dozen Simkl requests. Changes nothing."))
        verifyBtn = btn("Run verify", K_PRIMARY) { onVerify() }
        lastVerifyBtn = btn("Last result", K_TONAL) { showVerify() }
        verify.addView(rowOf(verifyBtn, lastVerifyBtn))
        fixGapsBtn = btn("Fix gaps", K_TONAL) { onFixGaps() }
        verify.addView(fixGapsBtn, lp(8, 0))
        body.addView(verify, lp(0, 12))

        body.addView(sectionLabel("Titles"))
        val unmatched = card()
        unmatched.addView(cardTitle("Unmatched titles"))
        unmatched.addView(cardText("Titles Simkl could not match. They are not re-sent on every sync."))
        unmatchedBtn = btn("View list", K_TONAL) { showUnmatched() }
        retryBtn = btn("Retry them", K_TONAL) { onRetryUnmatched() }
        unmatched.addView(rowOf(unmatchedBtn, retryBtn))
        body.addView(unmatched, lp(0, 12))

        body.addView(sectionLabel("Memory"))
        val memory = card()
        memory.addView(cardTitle("Sync memory"))
        memory.addView(cardText("The app remembers what it sent and how far it read, so later syncs only read what is new."))
        recheckBtn = btn("Re-read full history", K_TONAL) { onRecheck() }
        resetBtn = btn("Forget all", K_DANGER) { onReset() }
        memory.addView(rowOf(recheckBtn, resetBtn))
        addDivider(memory, 14, 14)
        memory.addView(cardTitle("Backup"))
        memory.addView(cardText("Save the memory to a file before reinstalling. No logins or keys are included."))
        backupBtn = btn("Save backup", K_TONAL) {
            pickSave("trakt-simkl-backup-" + stampName(false) + ".json", "application/json", REQ_BACKUP)
        }
        restoreBtn = btn("Restore backup", K_TONAL) { pickOpen(REQ_RESTORE) }
        memory.addView(rowOf(backupBtn, restoreBtn))
        body.addView(memory, lp(0, 12))

        body.addView(sectionLabel("Support"))
        val diag = card()
        diag.addView(cardTitle("Diagnostics"))
        diag.addView(
            cardText(
                "An event log with every request's timing, a performance table, crashes, and why Android closed the app. " +
                    "After a few days, save the file and send it for analysis. No tokens, keys or webhook are in it; titles Simkl could not match are."
            )
        )
        diag.addView(
            rowOf(
                btn("Save file", K_PRIMARY) { pickSave("trakt-simkl-diagnostics-" + stampName(true) + ".zip", "application/zip", REQ_DIAG) },
                btn("Share summary", K_TONAL) { shareText("Trakt to Simkl diagnostics summary", Diag.reportText()) }
            )
        )
        body.addView(diag, lp(0, 0))
    }

    private fun accountBlock(svc: String, title: String): AccountViews {
        val status = text("", 13f, muted, false)
        val connect = btn("Connect", K_PRIMARY) { onConnect(svc) }
        val disconnect = btn("Disconnect", K_TONAL) { onDisconnect(svc) }

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = rounded(panel2, 12)
        box.setPadding(dp(14), dp(12), dp(14), dp(12))
        val message = text("", 13f, muted, false)
        val code = text("", 28f, fg, true)
        code.typeface = Typeface.MONOSPACE
        code.setTextIsSelectable(true)
        code.setPadding(0, dp(4), 0, dp(4))
        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        val openBtn = btn("Open link", K_PRIMARY) { onOpenLink(svc) }
        val copyBtn = btn("Copy code", K_TONAL) { onCopyCode(svc) }
        actions.addView(openBtn, weight(0))
        actions.addView(copyBtn, weight(8))
        box.addView(message)
        box.addView(code)
        box.addView(actions)
        box.visibility = View.GONE

        return AccountViews(svc, title, status, connect, disconnect, box, message, code, actions, openBtn, copyBtn)
    }

    private fun buildSettingsTab() {
        val body = newPage()
        body.addView(text("Settings", 26f, fg, true))

        // ---- accounts ----
        body.addView(sectionLabel("Accounts"))
        val accounts = card()
        trakt = accountBlock("trakt", "Trakt")
        simkl = accountBlock("simkl", "Simkl")
        var firstAccount = true
        for (a in listOf(trakt, simkl)) {
            if (!firstAccount) addDivider(accounts, 12, 12)
            firstAccount = false
            val head = LinearLayout(this)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = Gravity.CENTER_VERTICAL
            val names = LinearLayout(this)
            names.orientation = LinearLayout.VERTICAL
            names.addView(text(a.title, 16f, fg, true))
            names.addView(a.status)
            head.addView(names, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(a.connect)
            val dp8 = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            dp8.leftMargin = dp(8)
            head.addView(a.disconnect, dp8)
            accounts.addView(head)
            accounts.addView(a.box, lp(10, 0))
        }

        addDivider(accounts, 14, 0)
        keysToggle = text("", 14f, accent, true)
        keysToggle.setPadding(0, dp(14), 0, dp(4))
        keysToggle.setOnClickListener {
            keysOpen = !keysOpen
            render()
        }
        accounts.addView(keysToggle)
        keysBody = LinearLayout(this)
        keysBody.orientation = LinearLayout.VERTICAL
        etTraktId = edit("Trakt Client ID", false, 7001)
        etTraktSecret = edit("Trakt Client Secret (optional - leave empty if none)", true, 7002)
        etTraktRedirect = edit("Trakt redirect URI (optional)", false, 7006)
        etSimklId = edit("Simkl Client ID", false, 7003)
        etTraktId.setText(Store.traktClientId)
        etTraktSecret.setText(Store.traktClientSecret)
        etTraktRedirect.setText(Store.traktRedirect)
        etSimklId.setText(Store.simklClientId)
        keysBody.addView(etTraktId)
        keysBody.addView(etTraktSecret)
        keysBody.addView(etTraktRedirect)
        keysBody.addView(etSimklId)
        keysBody.addView(btn("Save keys", K_PRIMARY) {
            saveKeys()
            toast("Saved.")
        }, lp(10, 0))
        accounts.addView(keysBody)
        body.addView(accounts, lp(0, 12))

        // ---- sync options ----
        body.addView(sectionLabel("Sync options"))
        val options = card()
        options.addView(
            switchRow("Anime: use TVDB season numbers", "Trakt numbers anime like TVDB does. Turn off if episodes land on the wrong numbers.", Store.useTvdbAnime) {
                Store.useTvdbAnime = it
            }
        )
        addDivider(options, 0, 0)
        options.addView(
            switchRow("Retry unmatched titles", "If Simkl can't match a title, try other forms Simkl accepts (Trakt's episode ids, other season numbering, no specials, anime movies). Check one on Simkl afterwards.", Store.rescueAnime) {
                Store.rescueAnime = it
            }
        )
        addDivider(options, 0, 0)
        options.addView(
            switchRow("Auto-sync about once a day", "Runs after your first sync. One cheap Trakt check; Simkl is only contacted when there is something new.", Store.autoSync) {
                Store.autoSync = it
                AutoSync.apply(this, true)
                if (it) askNotifications()
            }
        )
        addDivider(options, 0, 0)
        options.addView(
            switchRow("Auto-sync on Wi-Fi only", "", Store.autoWifiOnly) {
                Store.autoWifiOnly = it
                AutoSync.apply(this, true)
            }
        )
        body.addView(options, lp(0, 12))

        // ---- discord ----
        body.addView(sectionLabel("Discord report"))
        val discord = card()
        discord.addView(cardText("Get a report after every sync. Create a webhook in Discord (channel settings > Integrations > Webhooks) and paste its URL."))
        etDiscord = edit("Discord webhook URL", true, 7007)
        etDiscord.setText(Store.discordWebhook)
        discord.addView(etDiscord)
        discord.addView(
            rowOf(
                btn("Save webhook", K_PRIMARY) { saveWebhook() },
                btn("Send test", K_TONAL) { sendTestReport() }
            ),
            lp(10, 0)
        )
        discord.addView(
            switchRow("Also report when nothing is new", "", Store.discordOnIdle) { Store.discordOnIdle = it }
        )
        body.addView(discord, lp(0, 12))

        // ---- about ----
        body.addView(sectionLabel("About"))
        val about = card()
        val build = try {
            val info = packageManager.getPackageInfo(packageName, 0)
            "Version " + info.versionName + " (build " + info.versionCode + ")"
        } catch (e: Exception) {
            "Version unknown"
        }
        about.addView(cardTitle(build))
        about.addView(
            cardText(
                "Trakt is read-only: the app only reads your history and never changes your Trakt account. " +
                    "Logins, keys and the webhook are encrypted on this phone. " +
                    "Simkl limits: 1 write per second; free accounts get 500 requests a day."
            )
        )
        body.addView(about, lp(0, 0))
    }

    private fun selectTab(i: Int) {
        tab = i
        for (k in pages.indices) {
            pages[k].visibility = if (k == i) View.VISIBLE else View.GONE
            tabLabels[k].setTextColor(if (k == i) accent else muted)
            tabBars[k].setBackgroundColor(if (k == i) accent else Color.TRANSPARENT)
        }
        if (i == 1) logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tab)
    }

    override fun onBackPressed() {
        if (tab != 0) selectTab(0) else super.onBackPressed()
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

    // -------------------------------------------------------------- actions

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
        val t = SyncEngine.text().ifEmpty { Store.loadLastLog() }
        if (t.isEmpty()) toast("The log is empty.") else copyText("Sync log", t)
    }

    private fun shareLog() {
        val t = SyncEngine.text().ifEmpty { Store.loadLastLog() }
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
            selectTab(1)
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

    /** Home-screen shortcuts ("Sync now" / "Preview") arrive here. */
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val action = i.action
        if (action != ACTION_SYNC_NOW && action != ACTION_PREVIEW) return
        i.action = null
        if (Store.traktAccess.isEmpty() || Store.simklAccess.isEmpty()) {
            toast("Connect Trakt and Simkl first.")
            selectTab(3)
            return
        }
        if (SyncEngine.running) {
            toast("A sync is already running.")
            return
        }
        startSync(action == ACTION_PREVIEW)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (e2: Exception) {
                toast("Open Android Settings > Battery and allow unrestricted use for this app.")
            }
        }
    }

    private fun doctorActions(): DoctorActions = DoctorActions(
        openKeys = {
            keysOpen = true
            selectTab(3)
            render()
        },
        reconnect = { svc ->
            selectTab(3)
            onConnect(svc)
        },
        askNotifications = { askNotifications() },
        openBatterySettings = { openBatterySettings() },
        rescheduleJob = {
            AutoSync.apply(this, true)
            toast("Auto-sync rescheduled.")
            runDoctor()
        },
        sendDiscordTest = { sendTestReport() },
        saveDiagnostics = {
            pickSave("trakt-simkl-diagnostics-" + stampName(true) + ".zip", "application/zip", REQ_DIAG)
        }
    )

    private fun runDoctor() {
        saveKeys()
        doctorBox.removeAllViews()
        doctorBox.addView(text("Checking...", 13f, muted, false), lp(8, 0))
        enable(doctorBtn, false)
        Thread {
            val checks = try {
                Doctor.run(this, doctorActions())
            } catch (e: Exception) {
                listOf(Check("Doctor", Check.BAD, "The check itself failed: " + (e.message ?: e.toString())))
            }
            runOnUiThread {
                showChecks(checks)
                enable(doctorBtn, !SyncEngine.running)
            }
        }.start()
    }

    private fun showChecks(list: List<Check>) {
        doctorBox.removeAllViews()
        var first = true
        for (c in list) {
            val color = if (c.level == Check.OK) {
                okColor
            } else if (c.level == Check.WARN) {
                warnColor
            } else if (c.level == Check.BAD) {
                errColor
            } else {
                muted
            }
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            val dot = text("\u25CF", 14f, color, true)
            dot.setPadding(0, dp(2), dp(10), 0)
            row.addView(dot)
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.addView(text(c.title, 14f, fg, true))
            col.addView(text(c.detail, 13f, muted, false))
            val fix = c.fix
            if (fix != null) {
                val label = if (c.fixLabel.isEmpty()) "Fix" else c.fixLabel
                val b = btn(label, K_TONAL) { fix() }
                val bp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                bp.topMargin = dp(6)
                col.addView(b, bp)
            }
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            doctorBox.addView(row, lp(if (first) 8 else 12, 0))
            first = false
        }
    }

    private fun onFixGaps() {
        val n = Store.gapCount
        confirm(
            "Re-send the $n title(s) Verify found gaps in? This reads your full Trakt history once (about 15 Trakt requests) " +
                "and sends only those titles to Simkl.",
            "Fix gaps"
        ) {
            saveKeys()
            askNotifications()
            startingUntil = System.currentTimeMillis() + 4000L
            try {
                SyncService.start(this, false, "repair", "Repair")
            } catch (e: Exception) {
                toast("Could not start the background service; repairing inside the app instead.")
                SyncEngine.startRepair()
            }
            ui.postDelayed({ render() }, 4200L)
            selectTab(1)
            render()
        }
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

    // --------------------------------------------------------------- render

    private fun render() {
        val traktOn = Store.traktAccess.isNotEmpty()
        val simklOn = Store.simklAccess.isNotEmpty()
        val ready = traktOn && simklOn
        val running = SyncEngine.running
        val starting = !running && System.currentTimeMillis() < startingUntil
        val total = SyncEngine.progressTotal
        val kind = SyncEngine.runKind

        // chips
        setChip(chipTrakt, "\u25CF Trakt", if (traktOn) okColor else muted)
        setChip(chipSimkl, "\u25CF Simkl", if (simklOn) okColor else muted)
        val plan = Store.simklPlan
        if (simklOn && plan.isNotEmpty()) {
            setChip(chipPlan, plan.uppercase(), accent)
            chipPlan.visibility = View.VISIBLE
        } else {
            chipPlan.visibility = View.GONE
        }

        // hero
        heroTitle.text = if (!ready) {
            "Connect your accounts"
        } else if (running && kind == "verify") {
            "Verifying..."
        } else if (running && kind == "repair") {
            "Repairing..."
        } else if (running && kind == "preview") {
            "Previewing..."
        } else if (running) {
            "Syncing..."
        } else if (starting) {
            "Starting..."
        } else if (Store.lastSync.isEmpty()) {
            "Ready for your first sync"
        } else {
            "Ready to sync"
        }
        heroSub.text = if (!ready) {
            "Open Settings to connect Trakt and Simkl."
        } else if (running) {
            if (total > 0) "Batch " + SyncEngine.progressDone + " of " + total else "Working..."
        } else if (Store.lastSync.isEmpty()) {
            "Tap Sync now to copy your Trakt history to Simkl."
        } else {
            "Last sync " + Store.lastSync + "  -  " + Store.lastMovies + " movies, " + Store.lastEpisodes + " episodes added"
        }
        val last = SyncEngine.lastLine()
        heroStatus.text = if (last.length > 110) last.substring(0, 107) + "..." else last
        heroStatus.visibility = if (last.isEmpty() || !running) View.GONE else View.VISIBLE

        if (running && total > 0) {
            bar.visibility = View.VISIBLE
            bar.max = total
            bar.progress = SyncEngine.progressDone
        } else {
            bar.visibility = View.GONE
        }

        idleRow.visibility = if (ready && !running) View.VISIBLE else View.GONE
        stopBtn.visibility = if (running) View.VISIBLE else View.GONE
        connectBtn.visibility = if (ready) View.GONE else View.VISIBLE
        enable(syncBtn, !starting)
        enable(previewBtn, !starting)

        if (running) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        // stats
        statRemembered.text = Store.syncedCount.toString()
        statUnmatched.text = Store.unmatchedTitleCount.toString()
        statAdded.text = (Store.lastMovies + Store.lastEpisodes).toString()

        // log tab
        val t = SyncEngine.text()
        if (t.isNotEmpty() && logView.text.toString() != t) {
            logView.text = t
            if (running && tab == 1) logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
        logEmpty.visibility = if (logView.text.isEmpty()) View.VISIBLE else View.GONE

        // tools tab
        enable(doctorBtn, !running)
        fixGapsBtn.text = if (Store.gapCount > 0L) "Fix gaps (" + Store.gapCount + ")" else "Fix gaps"
        enable(fixGapsBtn, !running && ready && Store.gapCount > 0L)
        enable(verifyBtn, !running && ready)
        enable(lastVerifyBtn, Store.hasVerify)
        enable(unmatchedBtn, Store.unmatchedTitleCount > 0L)
        enable(retryBtn, !running && Store.unmatchedCount > 0L)
        enable(recheckBtn, !running)
        enable(resetBtn, !running)
        enable(backupBtn, !running)
        enable(restoreBtn, !running)

        // settings tab
        renderAccount(trakt, traktOn)
        renderAccount(simkl, simklOn)
        keysToggle.text = if (keysOpen) "API keys  \u25B4" else "API keys  \u25BE"
        keysBody.visibility = if (keysOpen) View.VISIBLE else View.GONE
    }

    private fun renderAccount(a: AccountViews, connected: Boolean) {
        val who = if (a.svc == "trakt") Store.traktAccountId else Store.simklPlan
        a.status.text = if (connected) {
            if (who.isEmpty()) "Connected" else if (a.svc == "trakt") "Connected as $who" else "Connected - $who plan"
        } else {
            "Not connected"
        }
        a.status.setTextColor(if (connected) okColor else muted)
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
