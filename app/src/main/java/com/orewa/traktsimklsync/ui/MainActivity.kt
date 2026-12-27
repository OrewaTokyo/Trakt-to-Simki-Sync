package com.orewa.traktsimklsync.ui

import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.app.KeyguardManager
import android.os.SystemClock
import com.orewa.traktsimklsync.background.job.MaintenanceJob
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.orewa.traktsimklsync.R
import com.orewa.traktsimklsync.background.job.AutoSync
import com.orewa.traktsimklsync.background.service.SyncService
import com.orewa.traktsimklsync.core.cloudbackup.BackupPlan
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.data.store.TitleRules
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.core.retry.UnmatchedMeta
import com.orewa.traktsimklsync.data.backup.Backup
import com.orewa.traktsimklsync.data.backup.SettingsExport
import com.orewa.traktsimklsync.data.export.CloudBackupExport
import com.orewa.traktsimklsync.data.export.LetterboxdExport
import com.orewa.traktsimklsync.data.store.RunLog
import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.Usage
import com.orewa.traktsimklsync.net.auth.Auth
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.report.diag.Diag
import com.orewa.traktsimklsync.report.discord.Discord
import com.orewa.traktsimklsync.report.doctor.Check
import com.orewa.traktsimklsync.report.doctor.Doctor
import com.orewa.traktsimklsync.report.doctor.DoctorActions
import com.orewa.traktsimklsync.ui.kit.UiKit
import com.orewa.traktsimklsync.ui.tabs.DashboardTab
import com.orewa.traktsimklsync.ui.tabs.LogTab
import com.orewa.traktsimklsync.ui.tabs.SettingsTab
import com.orewa.traktsimklsync.ui.tabs.SyncTab
import com.orewa.traktsimklsync.ui.tabs.ToolsTab
import com.orewa.traktsimklsync.ui.theme.Palette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The only screen. Four tabs (Sync, Log, Tools, Settings) built in code; each tab is its own class in ui/tabs.
 * This class owns the navigation, the redraw loop and everything the buttons do.
 */
class MainActivity : Activity(), Actions {
    companion object {
        private const val REQ_BACKUP = 201
        private const val REQ_RESTORE = 202
        private const val REQ_DIAG = 203
        private const val REQ_CSV = 204
        private const val REQ_LETTERBOXD = 205
        private const val REQ_CLOUD = 206
        private const val REQ_FOLDER = 220
        private const val REQ_UNLOCK = 221
        private const val RELOCK_MS = 30000L

        // Kept for the whole process, so turning the phone does not ask again.
        private var unlocked = false
        private var leftAt = 0L
        private const val REQ_SETTINGS_EXPORT = 207
        private const val REQ_SETTINGS_IMPORT = 208
        const val ACTION_SYNC_NOW = "com.orewa.traktsimklsync.SYNC_NOW"
        const val ACTION_PREVIEW = "com.orewa.traktsimklsync.PREVIEW"
        private const val STATE_TAB = "tab"
    }

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var pal: Palette
    private lateinit var kit: UiKit

    private lateinit var syncTab: SyncTab
    private lateinit var dashboardTab: DashboardTab
    private lateinit var logTab: LogTab
    private lateinit var toolsTab: ToolsTab
    private lateinit var settingsTab: SettingsTab

    private val pages = ArrayList<View>()
    private val navIcons = ArrayList<ImageView>()
    private val navLabels = ArrayList<TextView>()
    private val navPills = ArrayList<View>()

    private var tab = 0
    private var startingUntil = 0L

    /** A Letterboxd file was asked for and the dialog that offers to save it has not been shown yet. */
    private var pendingLetterboxd = false

    /** An anime backup was asked for and the dialog that offers to save it has not been shown yet. */
    private var pendingCloudBackup = false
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

    // ------------------------------------------------------------- building

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Diag.init(this)
        AutoSync.apply(this)

        pal = Palette.of(this)
        kit = UiKit(this, pal)

        window.statusBarColor = pal.bg
        window.navigationBarColor = pal.panel
        if (!pal.night && Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }

        val ready = Store.traktConnected && SimklAccounts.anyConnected()
        tab = if (savedInstanceState != null) savedInstanceState.getInt(STATE_TAB, 0) else (if (ready) TAB_SYNC else TAB_SETTINGS)

        syncTab = SyncTab(kit, this)
        dashboardTab = DashboardTab(kit, this)
        logTab = LogTab(kit, this)
        toolsTab = ToolsTab(kit, this)
        settingsTab = SettingsTab(kit, this)
        pages.add(syncTab.view)
        pages.add(dashboardTab.view)
        pages.add(logTab.view)
        pages.add(toolsTab.view)
        pages.add(settingsTab.view)

        val content = FrameLayout(this)
        for (p in pages) {
            content.addView(p, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        val nav = LinearLayout(this)
        nav.orientation = LinearLayout.HORIZONTAL
        nav.setBackgroundColor(pal.panel)
        val names = listOf("Sync", "Dashboard", "Log", "Tools", "Settings")
        val icons = listOf(R.drawable.ic_nav_sync, R.drawable.ic_nav_dashboard, R.drawable.ic_nav_log, R.drawable.ic_nav_tools, R.drawable.ic_nav_settings)
        for (i in names.indices) {
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.gravity = Gravity.CENTER_HORIZONTAL
            item.setPadding(0, kit.dp(8), 0, kit.dp(8))
            item.contentDescription = names[i]

            val pill = FrameLayout(this)
            val icon = ImageView(this)
            icon.setImageResource(icons[i])
            pill.addView(icon, FrameLayout.LayoutParams(kit.dp(24), kit.dp(24), Gravity.CENTER))
            item.addView(pill, LinearLayout.LayoutParams(kit.dp(56), kit.dp(32)))
            val label = kit.text(names[i], 12f, pal.muted, true)
            label.gravity = Gravity.CENTER
            label.setPadding(0, kit.dp(2), 0, 0)
            item.addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            item.setOnClickListener { selectTab(i) }
            navIcons.add(icon)
            navLabels.add(label)
            navPills.add(pill)
            nav.addView(item, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(pal.bg)
        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(kit.thinLine(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, kit.dp(1)))
        root.addView(nav, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (Build.VERSION.SDK_INT >= 35) {
            // Apps that target Android 15 are drawn edge-to-edge: keep the content clear of the status bar, the gesture
            // bar and the keyboard (the bottom bar keeps its colour behind the gesture bar).
            root.setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                val keyboard = ime.bottom > bars.bottom
                root.setPadding(bars.left, bars.top, bars.right, if (keyboard) ime.bottom else 0)
                nav.setPadding(0, 0, 0, if (keyboard) 0 else bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        rootView = root
        prompting = savedInstanceState?.getBoolean("prompting") ?: false
        MaintenanceJob.schedule(this)
        if (Store.appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        selectTab(tab)
        render()
        if (savedInstanceState == null) handleIntent(intent)
    }

    private var backCallback: Any? = null

    /** Android 13+ back handling: only claimed while there is a tab to go back from. */
    private fun updateBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val current = backCallback as OnBackInvokedCallback?
        if (tab != TAB_SYNC && current == null) {
            val callback = OnBackInvokedCallback { selectTab(TAB_SYNC) }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            backCallback = callback
        } else if (tab == TAB_SYNC && current != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(current)
            backCallback = null
        }
    }

    override fun selectTab(i: Int) {
        tab = i
        updateBack()
        for (k in pages.indices) {
            val on = k == i
            pages[k].visibility = if (on) View.VISIBLE else View.GONE
            navLabels[k].setTextColor(if (on) pal.accent else pal.muted)
            navIcons[k].setColorFilter(if (on) pal.accent else pal.muted)
            navPills[k].background = if (on) kit.rounded((pal.accent and 0x00FFFFFF) or 0x26000000, 16) else null
        }
        if (i == TAB_DASHBOARD) dashboardTab.render(true)
        if (i == TAB_LOG) {
            logTab.render()
            logTab.scrollToEnd()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("prompting", prompting)
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tab)
    }

    override fun onBackPressed() {
        if (tab != TAB_SYNC) selectTab(TAB_SYNC) else super.onBackPressed()
    }

    override fun feature(id: String) {
        if (id == "askNotifications") {
            askNotifications()
        } else if (id == "backupFolder") {
            try {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER)
            } catch (e: Exception) {
                toast("This phone has no folder picker.")
            }
        } else {
            Features(this, kit).open(id)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!Store.appLock) return
        if (prompting) {
            rootView?.visibility = View.INVISIBLE
            return
        }
        val away = leftAt > 0L && SystemClock.elapsedRealtime() - leftAt > RELOCK_MS
        if (unlocked && !away) return
        unlocked = false
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        @Suppress("DEPRECATION")
        val ask = km.createConfirmDeviceCredentialIntent("Trakt to Simkl", "Unlock to open the app")
        if (ask == null) {
            unlocked = true // the phone has no screen lock any more
            return
        }
        rootView?.visibility = View.INVISIBLE
        prompting = true
        startActivityForResult(ask, REQ_UNLOCK)
    }

    override fun onStop() {
        if (unlocked && !isChangingConfigurations) leftAt = SystemClock.elapsedRealtime()
        super.onStop()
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

    // -------------------------------------------------------------- helpers

    private var rootView: View? = null
    private var prompting = false

    private fun toast(msg: String) = kit.toast(msg)

    /** True (with a message) while a job runs: changing accounts or sync memory then would corrupt it. */
    internal fun busy(): Boolean {
        if (SyncEngine.running) toast("Wait for the running job to finish first.")
        return SyncEngine.running
    }

    private fun confirm(message: String, yes: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun askNotifications() {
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

    private fun stampName(withTime: Boolean): String =
        SimpleDateFormat(if (withTime) "yyyyMMdd-HHmm" else "yyyyMMdd", Locale.US).format(Date())

    // -------------------------------------------------------------- keys

    override fun saveKeysFromForm() {
        val note = settingsTab.saveKeys()
        if (note.isNotEmpty()) toast(note)
    }

    /** Returns false (and saves nothing) if the text is not a Discord webhook URL. Empty turns reports off. */
    override fun saveWebhook(): Boolean {
        val v = settingsTab.webhookText()
        if (v.isNotEmpty() && !Discord.isValid(v)) {
            toast("That is not a Discord webhook URL. It should look like https://discord.com/api/webhooks/123/abc")
            return false
        }
        try {
            Store.discordWebhook = v
        } catch (e: SyncError) {
            toast(e.message ?: "Could not save the webhook.")
            return false
        }
        toast(if (v.isEmpty()) "Discord reports are off." else "Webhook saved.")
        return true
    }

    override fun sendTestReport() {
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

    // -------------------------------------------------------------- accounts

    override fun onConnect(svc: String) {
        if (busy()) return
        saveKeysFromForm()
        val err = Auth.start(svc)
        if (err != null) toast(err)
    }

    /** The name to show for a login key: "Trakt", or the Simkl account's own name. */
    private fun nameOf(svc: String): String =
        if (svc == Auth.TRAKT) {
            "Trakt"
        } else {
            SimklAccounts.get(svc.removePrefix("simkl:"))?.label ?: "Simkl"
        }

    override fun onDisconnect(svc: String) {
        confirm("Disconnect " + nameOf(svc) + "?", "Disconnect") { if (!busy()) Auth.disconnect(svc) }
    }

    override fun onAddSimklAccount() {
        saveKeysFromForm()
        val acc = SimklAccounts.add()
        toast("Added '" + acc.label + "'. Paste its Client ID, save, then tap Connect.")
        render()
    }

    override fun onRenameSimklAccount(accountId: String) {
        val acc = SimklAccounts.get(accountId) ?: return
        val input = EditText(this)
        input.setText(acc.label)
        input.setSelection(input.text.length)
        input.setSingleLine(true)
        AlertDialog.Builder(this)
            .setTitle("Name of this Simkl account")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val v = input.text.toString().trim()
                if (v.isEmpty()) {
                    toast("The name can't be empty.")
                } else {
                    saveKeysFromForm()
                    acc.label = v
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onRemoveSimklAccount(accountId: String) {
        val acc = SimklAccounts.get(accountId) ?: return
        if (SyncEngine.running) {
            toast("Wait for the running sync to finish first.")
            return
        }
        confirm(
            "Remove '" + acc.label + "'? Its login and sync memory on this phone are deleted. " +
                "Your Simkl account and its history on Simkl are not touched.",
            "Remove"
        ) {
            saveKeysFromForm()
            Auth.drop(Auth.simklKey(accountId))
            SimklAccounts.remove(accountId)
            render()
        }
    }

    override fun onOpenLink(svc: String, url: String) {
        if (!url.startsWith("https://")) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast("No browser found.")
        }
    }

    override fun onCopyCode(code: String) = copyText("code", code)

    // -------------------------------------------------------------- sync

    override fun confirmSync() {
        val n = SimklAccounts.usable().size
        val where = if (n > 1) "all $n connected Simkl accounts" else "Simkl"
        confirm("Send your Trakt history to $where now?", "Sync") { startSync(false) }
    }

    override fun startPreview() = startSync(true)

    override fun stopSync() = SyncEngine.cancel()

    internal fun startSync(preview: Boolean) {
        saveKeysFromForm()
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

    /** Home-screen shortcuts ("Sync now" / "Preview") arrive here. A real sync is confirmed first, so another app cannot start one silently. */
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val action = i.action
        if (action != ACTION_SYNC_NOW && action != ACTION_PREVIEW) return
        i.action = null
        if (!Store.traktConnected || !SimklAccounts.anyConnected()) {
            toast("Connect Trakt and a Simkl account first.")
            selectTab(TAB_SETTINGS)
            return
        }
        if (SyncEngine.running) {
            toast("A sync is already running.")
            return
        }
        if (action == ACTION_PREVIEW) startSync(true) else confirmSync()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    // -------------------------------------------------------------- dashboard

    override fun exportHistory() {
        if (RunLog.load().isEmpty()) {
            toast("No history to export yet.")
            return
        }
        pickSave("trakt-simkl-history-" + stampName(false) + ".csv", "text/csv", REQ_CSV)
    }

    override fun clearHistory() {
        confirm("Clear the run history and the daily request counters? Your sync memory is not touched.", "Clear") {
            RunLog.clear()
            Usage.clear()
            dashboardTab.render(true)
        }
    }

    // -------------------------------------------------------------- log

    private fun logText(): String = SyncEngine.text().ifEmpty { StateFiles.loadLastLog() }

    override fun copyLog() {
        val t = logText()
        if (t.isEmpty()) toast("The log is empty.") else copyText("Sync log", t)
    }

    override fun shareLog() {
        val t = logText()
        if (t.isEmpty()) toast("The log is empty.") else shareText("Trakt to Simkl sync log", t)
    }

    // -------------------------------------------------------------- tools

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
            settingsTab.keysOpen = true
            selectTab(TAB_SETTINGS)
            render()
        },
        reconnect = { svc ->
            selectTab(TAB_SETTINGS)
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
        saveDiagnostics = { pickDiag() }
    )

    override fun runDoctor() {
        saveKeysFromForm()
        toolsTab.showChecking()
        Thread {
            val checks = try {
                Doctor.run(this, doctorActions())
            } catch (e: Exception) {
                listOf(Check("Doctor", Check.BAD, "The check itself failed: " + (e.message ?: e.toString())))
            }
            runOnUiThread {
                toolsTab.showChecks(checks)
                toolsTab.setDoctorEnabled(!SyncEngine.running)
            }
        }.start()
    }

    override fun onVerify() {
        confirm(
            "Compare your Trakt watched lists with Simkl? It reads two lists from Trakt and checks your titles on Simkl in " +
                "batches of 100 (a few dozen requests; free accounts get 500 a day). Nothing is changed.",
            "Verify"
        ) {
            saveKeysFromForm()
            val started = SyncEngine.startVerify { r -> ui.post { toast(r.message) } }
            if (!started) toast("Something is already running.")
            selectTab(TAB_LOG)
            render()
        }
    }

    /** Texts of every account that has one, each under the account's name when there are several. */
    private fun perAccountText(load: (com.orewa.traktsimklsync.data.accounts.SimklAccount) -> String): String {
        val all = SimklAccounts.all()
        val sb = StringBuilder()
        for (a in all) {
            val t = load(a)
            if (t.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append("\n\n")
            if (all.size > 1) sb.append("== ").append(a.label).append(" ==\n")
            sb.append(t)
        }
        return sb.toString()
    }

    override fun showVerify() {
        val body = perAccountText { it.files.loadVerify() }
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

    override fun onFixGaps() {
        feature("fixGaps")
    }

    internal fun runRepair() {
        saveKeysFromForm()
        askNotifications()
        startingUntil = System.currentTimeMillis() + 4000L
        try {
            SyncService.start(this, false, "repair", "Repair")
        } catch (e: Exception) {
            toast("Could not start the background service; repairing inside the app instead.")
            SyncEngine.startRepair()
        }
        ui.postDelayed({ render() }, 4200L)
        selectTab(TAB_LOG)
        render()
    }

    /** A title Simkl could not match, with the key the sync uses for it (so it can be matched by hand or ignored). */
    private class UnmatchedRow(val acc: SimklAccount, val key: String, val label: String, val plays: Int)

    override fun showUnmatched() {
        val all = SimklAccounts.all()
        val rows = ArrayList<UnmatchedRow>()
        val plain = StringBuilder()
        var count = 0
        var waiting = 0
        for (a in all) {
            val m = a.files.loadUnmatchedTitles()
            if (m.isEmpty()) continue
            count += m.size
            waiting += a.files.loadUnmatchedMeta().size
            if (plain.isNotEmpty()) plain.append("\n")
            if (all.size > 1) plain.append("== ").append(a.label).append(" ==\n")
            val keyOf = HashMap<String, String>()
            for ((k, l) in a.files.loadUnmatchedKeys()) keyOf[l] = k
            for (e in m.entries.sortedByDescending { it.value }) {
                plain.append("\u2022 ").append(e.key).append(" - ").append(e.value).append(" plays\n")
                val k = keyOf[e.key]
                if (k != null) rows.add(UnmatchedRow(a, k, e.key, e.value))
            }
        }
        if (count == 0) {
            if (TitleRules.matchList().isNotEmpty() || TitleRules.ignoredList().isNotEmpty()) showTitleRules() else toast("No unmatched titles.")
            return
        }
        val body = plain.toString().trim()
        val b = AlertDialog.Builder(this).setTitle("Simkl could not match ($count)")
        if (rows.isNotEmpty()) {
            val items = rows.map { it.label + " - " + it.plays + " plays" + (if (all.size > 1) "  (" + it.acc.label + ")" else "") }.toTypedArray()
            b.setItems(items) { _, i -> chooseTitleAction(rows[i]) }
        } else {
            b.setMessage(
                body + "\n\nTo match a title by hand or ignore it, tap Retry them now and sync once: the titles that still fail become tappable here." +
                    (if (waiting > 0) "\n\n$waiting title(s) are waiting before their next automatic try." else "")
            )
        }
        b.setPositiveButton("Rules") { _, _ -> showTitleRules() }
            .setNeutralButton("Copy") { _, _ -> copyText("Unmatched titles", body) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun chooseTitleAction(row: UnmatchedRow) {
        AlertDialog.Builder(this)
            .setTitle(row.label)
            .setItems(arrayOf("Match to a Simkl title...", "Ignore this title (never send it)")) { _, which ->
                if (which == 0) searchDialog(row) else ignoreTitle(row)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun ignoreTitle(row: UnmatchedRow) {
        if (busy()) return
        TitleRules.ignore(row.key, row.label)
        for (a in SimklAccounts.all()) {
            val titles = a.files.loadUnmatchedTitles()
            if (titles.remove(row.label) != null) a.files.saveUnmatchedTitles(titles)
            val keys = a.files.loadUnmatchedKeys()
            if (keys.remove(row.key) != null) a.files.saveUnmatchedKeys(keys)
            val meta = a.files.loadUnmatchedMeta()
            if (meta.remove(row.key) != null) a.files.saveUnmatchedMeta(meta)
        }
        toast("Ignored: " + row.label)
        render()
    }

    private fun searchDialog(row: UnmatchedRow) {
        val input = EditText(this)
        input.setText(row.label.replace(Regex("\\s*\\(\\d{4}\\)\\s*\$"), ""))
        input.setSelection(input.text.length)
        AlertDialog.Builder(this)
            .setTitle("Search Simkl")
            .setMessage("Check the name, then search Simkl's catalog.")
            .setView(input)
            .setPositiveButton("Search") { _, _ -> runSearch(row, input.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runSearch(row: UnmatchedRow, query: String) {
        if (query.isEmpty()) return
        toast("Searching Simkl...")
        Thread {
            val hits = try {
                Simkl.search(row.acc, query, row.key.startsWith("movie:"))
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread { showHits(row, hits) }
        }.start()
    }

    private fun showHits(row: UnmatchedRow, hits: List<Simkl.SearchHit>) {
        if (hits.isEmpty()) {
            toast("Nothing found. Try a shorter name.")
            searchDialog(row)
            return
        }
        val items = hits.map { it.title + (if (it.year > 0) " (" + it.year + ")" else "") + "  -  " + it.kind + "  -  Simkl " + it.simkl }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pick the right title")
            .setItems(items) { _, i -> applyMatch(row, hits[i]) }
            .setNegativeButton("Back") { _, _ -> searchDialog(row) }
            .show()
    }

    private fun applyMatch(row: UnmatchedRow, hit: Simkl.SearchHit) {
        if (busy()) return
        TitleRules.setMatch(row.key, hit.simkl, row.label)
        // Make the title due for a retry at the next sync, which re-reads the full Trakt history once.
        for (a in SimklAccounts.all()) {
            val meta = a.files.loadUnmatchedMeta()
            if (meta.containsKey(row.key)) {
                meta[row.key] = UnmatchedMeta(0L, 1)
                a.files.saveUnmatchedMeta(meta)
            }
        }
        SimklAccounts.resetAllCursors()
        toast("Saved. The next sync sends it with that Simkl id.")
        render()
    }

    /** The titles you matched by hand and the ones you ignore; tap one to undo it. */
    private fun showTitleRules() {
        val matches = TitleRules.matchList()
        val ignored = TitleRules.ignoredList()
        if (matches.isEmpty() && ignored.isEmpty()) {
            toast("No matched or ignored titles yet. Tap a title in the unmatched list to add one.")
            return
        }
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        for ((k, m) in matches) {
            labels.add("Matched: " + m.label + "  ->  Simkl " + m.simkl + "   (tap to remove)")
            actions.add {
                TitleRules.removeMatch(k)
                toast("Match removed.")
            }
        }
        for ((k, l) in ignored) {
            labels.add("Ignored: " + l + "   (tap to send it again)")
            actions.add {
                if (!busy()) {
                    TitleRules.unignore(k)
                    // Without a retry record its old plays would stay held back for ever.
                    for (a in SimklAccounts.all()) {
                        val meta = a.files.loadUnmatchedMeta()
                        meta[k] = UnmatchedMeta(0L, 1)
                        a.files.saveUnmatchedMeta(meta)
                    }
                    SimklAccounts.resetAllCursors()
                    toast("It will be sent again at the next sync.")
                }
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Your title rules")
            .setItems(labels.toTypedArray()) { _, i ->
                actions[i]()
                render()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onSyncLibrary(kind: String) {
        val what = if (kind == "ratings") "ratings" else "watchlist"
        confirm(
            "Send your Trakt $what to every connected Simkl account?\n\nTrakt is only read. Only titles Simkl does not have yet" +
                (if (kind == "ratings") " (or whose rating changed)" else "") + " are sent.",
            "Send"
        ) {
            askNotifications()
            startingUntil = System.currentTimeMillis() + 4000L
            try {
                SyncService.start(this, false, kind, kind)
            } catch (e: Exception) {
                toast("Could not start the background service; sending inside the app instead.")
                SyncEngine.startLibrary(kind)
            }
            ui.postDelayed({ render() }, 4200L)
            selectTab(TAB_LOG)
            render()
        }
    }

    override fun onRecheck() {
        confirm("Next sync will read your full Trakt history again (plays already sent are skipped). This applies to every Simkl account.", "OK") {
            if (!busy()) SimklAccounts.resetAllCursors()
            render()
        }
    }

    override fun onRetryUnmatched() {
        confirm("Try the plays Simkl could not match again on the next sync? This re-reads your full Trakt history, for every Simkl account.", "Retry") {
            if (!busy()) SimklAccounts.clearAllUnmatched()
            render()
        }
    }

    override fun onReset() {
        confirm(
            "Forget which plays were already synced, for every Simkl account? The next sync sends everything again; Simkl skips plays it already has.",
            "Forget"
        ) {
            if (!busy()) SimklAccounts.forgetAll()
            render()
        }
    }

    // -------------------------------------------------------------- files

    override fun pickBackup() = pickSave("trakt-simkl-backup-" + stampName(false) + ".json", "application/json", REQ_BACKUP)

    override fun pickDiag() = pickSave("trakt-simkl-diagnostics-" + stampName(true) + ".zip", "application/zip", REQ_DIAG)

    override fun pickRestore() = pickOpen(REQ_RESTORE)

    override fun pickSettingsExport() =
        pickSave("trakt-simkl-settings-" + stampName(false) + ".json", "application/json", REQ_SETTINGS_EXPORT)

    override fun pickSettingsImport() = pickOpen(REQ_SETTINGS_IMPORT)

    override fun createLetterboxd() {
        if (!Store.traktConnected) {
            toast("Connect Trakt first.")
            return
        }
        val zone = java.util.TimeZone.getDefault().id
        confirm(
            "Read your full Trakt history (about 15 read-only Trakt requests) and make a file for Letterboxd?\n\n" +
                "Each film gets the day you watched it in this phone's time zone ($zone). Letterboxd only keeps the date, not the time of day. " +
                "TV episodes are left out because Letterboxd only has films.",
            "Create file"
        ) {
            saveKeysFromForm()
            askNotifications()
            pendingLetterboxd = true
            startingUntil = System.currentTimeMillis() + 4000L
            try {
                SyncService.start(this, false, "letterboxd", "Letterboxd")
            } catch (e: Exception) {
                toast("Could not start the background service; working inside the app instead.")
                SyncEngine.startLetterboxd()
            }
            ui.postDelayed({ render() }, 4200L)
            selectTab(TAB_LOG)
            render()
        }
    }

    override fun onCloudBackup() {
        saveKeysFromForm()
        val why = BackupPlan.problem()
        if (why != null) {
            toast(why)
            selectTab(TAB_SETTINGS)
            return
        }
        val names = BackupPlan.services().joinToString(", ")
        confirm(
            "Make a backup of $names now?\n\n" +
                "Each service is only read (nothing is changed on it). Everything goes into one .zip file; when it is ready you " +
                "choose where to save it, for example Google Drive. A big history can take a few minutes; you can leave the app, " +
                "and Stop is on the Sync tab.",
            "Back up"
        ) {
            askNotifications()
            pendingCloudBackup = true
            startingUntil = System.currentTimeMillis() + 4000L
            try {
                SyncService.start(this, false, "cloudbackup", "Anime backup")
            } catch (e: Exception) {
                toast("Could not start the background service; backing up inside the app instead.")
                SyncEngine.startCloudBackup()
            }
            ui.postDelayed({ render() }, 4200L)
            selectTab(TAB_LOG)
            render()
        }
    }

    override fun saveCloudBackup() {
        if (!CloudBackupExport.exists()) {
            toast("Make the backup first.")
            return
        }
        pickSave(CloudBackupExport.fileName(stampName(false)), CloudBackupExport.mime(), REQ_CLOUD)
    }

    /** After the backup was made: say what is in it and offer to save it (in the picker, choose Drive to put it there). */
    private fun checkCloudBackupDone(running: Boolean) {
        if (!pendingCloudBackup || running || System.currentTimeMillis() < startingUntil) return
        pendingCloudBackup = false
        if (SyncEngine.runKind != "cloudbackup" || !CloudBackupExport.exists()) return
        AlertDialog.Builder(this)
            .setTitle("Anime backup ready")
            .setMessage(
                CloudBackupExport.summary() + "\n\n" +
                    "Tap Save, then pick where it goes. To put it in Google Drive, choose Drive in the list on the left " +
                    "(or the three-line menu) and pick a folder. The file stays in the app until you make the next backup."
            )
            .setPositiveButton("Save") { _, _ -> saveCloudBackup() }
            .setNegativeButton("Later", null)
            .show()
    }

    override fun saveLetterboxd() {
        if (!LetterboxdExport.exists()) {
            toast("Create the file first.")
            return
        }
        pickSave(LetterboxdExport.fileName(stampName(false)), LetterboxdExport.mime(), REQ_LETTERBOXD)
    }

    /** After the file was made: say what is in it and how to import it, and offer to save it. */
    private fun checkLetterboxdDone(running: Boolean) {
        if (!pendingLetterboxd || running || System.currentTimeMillis() < startingUntil) return
        pendingLetterboxd = false
        if (SyncEngine.runKind != "letterboxd" || !LetterboxdExport.exists()) return
        val steps = if (LetterboxdExport.isZip()) {
            "Save it, unzip it, then upload each file at letterboxd.com/import one after another."
        } else {
            "Save it, then upload it at letterboxd.com/import."
        }
        AlertDialog.Builder(this)
            .setTitle("Letterboxd file ready")
            .setMessage(
                LetterboxdExport.summary() + "\n\n" + steps +
                    " Check the importer's summary before you confirm: there is no undo there, and a film already in your diary on a different date " +
                    "is added as a new entry."
            )
            .setPositiveButton("Save file") { _, _ -> saveLetterboxd() }
            .setNegativeButton("Later", null)
            .show()
    }

    override fun shareDiagSummary() {
        Thread {
            val t = Diag.reportText()
            runOnUiThread { shareText("Trakt to Simkl diagnostics summary", t) }
        }.start()
    }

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
        if (requestCode == REQ_UNLOCK) {
            prompting = false
            if (resultCode == RESULT_OK) {
                unlocked = true
                leftAt = 0L
                rootView?.visibility = View.VISIBLE
            } else {
                finish()
            }
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        val uri = data.data ?: return
        if (requestCode == REQ_FOLDER) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                Store.backupFolder = uri.toString()
                if (Store.backupEveryDays == 0) Store.backupEveryDays = 1
                recreate()
            } catch (e: Exception) {
                toast("That folder can't be used.")
            }
            return
        }
        if (requestCode == REQ_BACKUP) {
            writeTo(uri, "Backup saved.") { Backup.export().toByteArray(Charsets.UTF_8) }
        } else if (requestCode == REQ_CSV) {
            writeTo(uri, "History saved.") { RunLog.toCsv(RunLog.load()).toByteArray(Charsets.UTF_8) }
        } else if (requestCode == REQ_LETTERBOXD) {
            writeTo(uri, "Letterboxd file saved. Upload it at letterboxd.com/import.") { LetterboxdExport.bytes() }
        } else if (requestCode == REQ_CLOUD) {
            copyFileTo(uri, "Anime backup saved.", CloudBackupExport.zip())
        } else if (requestCode == REQ_DIAG) {
            writeTo(uri, "Diagnostics file saved.") { Diag.buildZip() }
        } else if (requestCode == REQ_RESTORE) {
            readBackup(uri)
        } else if (requestCode == REQ_SETTINGS_EXPORT) {
            writeTo(uri, "Settings saved.") { SettingsExport.export().toByteArray(Charsets.UTF_8) }
        } else if (requestCode == REQ_SETTINGS_IMPORT) {
            readSettings(uri)
        }
    }

    /** Copies a file on this phone to the chosen file in pieces (a big backup is never read into memory), off the main thread. */
    private fun copyFileTo(uri: Uri, okMsg: String, source: java.io.File) {
        Thread {
            val err = try {
                val os = contentResolver.openOutputStream(uri)
                if (os == null) {
                    "Could not open the file."
                } else {
                    os.use { out -> source.inputStream().use { it.copyTo(out) } }
                    ""
                }
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            runOnUiThread { toast(if (err.isEmpty()) okMsg else "Failed: $err") }
        }.start()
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

    private fun readSettings(uri: Uri) {
        Thread {
            try {
                val stream = contentResolver.openInputStream(uri) ?: throw SyncError("Could not open the file.")
                val text = stream.use { String(it.readBytes(), Charsets.UTF_8) }
                val n = SettingsExport.apply(text)
                runOnUiThread {
                    toast("Loaded $n setting(s) and title rule(s).")
                    com.orewa.traktsimklsync.background.job.AutoSync.apply(this, true)
                    recreate()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Could not load the settings: " + (e.message ?: e.toString())) }
            }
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
        val accs = if (s.accountCount > 1) " for " + s.accountCount + " Simkl accounts" else ""
        confirm(
            "Restore the backup from " + s.exportedAt + "?\n" + s.plays + " plays remembered, " + s.unmatched +
                " unmatched" + accs + ". This replaces the current sync memory of the matching accounts (logins are not touched; " +
                "an account that is not on this phone yet is added and needs to be connected)." + warn,
            "Restore"
        ) {
            if (!busy()) {
                Backup.apply(s)
                AutoSync.apply(this, true)
                settingsTab.reloadKeys()
                toast("Backup restored.")
                render()
            }
        }
    }

    // -------------------------------------------------------------- render

    override fun render() {
        val running = SyncEngine.running
        checkLetterboxdDone(running)
        checkCloudBackupDone(running)
        val s = ViewState(
            traktOn = Store.traktConnected,
            simklOn = SimklAccounts.anyUsable(),
            traktBroken = Store.traktUnreadable,
            simklBroken = SimklAccounts.anyBroken(),
            simklTotal = SimklAccounts.all().size,
            simklConnected = SimklAccounts.connected().size,
            running = running,
            starting = !running && System.currentTimeMillis() < startingUntil,
            kind = SyncEngine.runKind,
            done = SyncEngine.progressDone,
            total = SyncEngine.progressTotal,
            lastLine = SyncEngine.lastLine()
        )
        if (running) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        syncTab.render(s)
        if (tab == TAB_LOG) logTab.render()
        if (tab == TAB_DASHBOARD) dashboardTab.render()
        toolsTab.render(running, s.ready, s.traktOn && !s.traktBroken)
        settingsTab.render(s.traktOn, s.traktBroken)
    }
}
