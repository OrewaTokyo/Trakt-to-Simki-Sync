package com.orewa.traktsimklsync.ui.tabs

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.orewa.traktsimklsync.background.job.AutoSync
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.auth.Auth
import com.orewa.traktsimklsync.ui.Actions
import com.orewa.traktsimklsync.ui.kit.Kind
import com.orewa.traktsimklsync.ui.kit.UiKit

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
    val actions: LinearLayout
) {
    var url: String = ""
}

/** Accounts, API keys, sync options, the Discord report and the About card. */
class SettingsTab(private val kit: UiKit, private val act: Actions) {
    val view: ScrollView

    val trakt: AccountViews
    val simkl: AccountViews
    private val keysToggle: TextView
    private val keysBody: LinearLayout
    private val etTraktId: EditText
    private val etTraktSecret: EditText
    private val etTraktRedirect: EditText
    private val etSimklId: EditText
    private val etDiscord: EditText
    var keysOpen: Boolean = false

    // What the key boxes held when they were last loaded or saved: only changed boxes are written back.
    private var snapTraktId = ""
    private var snapTraktSecret = ""
    private var snapTraktRedirect = ""
    private var snapSimklId = ""

    private fun accountBlock(svc: String, title: String): AccountViews {
        val pal = kit.pal
        val status = kit.text("", 13f, pal.muted, false)
        val connect = kit.btn("Connect", Kind.PRIMARY) { act.onConnect(svc) }
        val disconnect = kit.btn("Disconnect", Kind.TONAL) { act.onDisconnect(svc) }

        val box = kit.vertical()
        box.background = kit.rounded(pal.panel2, 14)
        box.setPadding(kit.dp(14), kit.dp(12), kit.dp(14), kit.dp(12))
        val message = kit.text("", 13f, pal.muted, false)
        val code = kit.text("", 28f, pal.fg, true)
        code.typeface = Typeface.MONOSPACE
        code.setTextIsSelectable(true)
        code.setPadding(0, kit.dp(4), 0, kit.dp(4))
        val actions = kit.horizontal()
        val views = AccountViews(svc, title, status, connect, disconnect, box, message, code, actions)
        val openBtn = kit.btn("Open link", Kind.PRIMARY) { act.onOpenLink(svc, views.url) }
        val copyBtn = kit.btn("Copy code", Kind.TONAL) { act.onCopyCode(code.text.toString()) }
        actions.addView(openBtn, kit.weight(0))
        actions.addView(copyBtn, kit.weight(8))
        box.addView(message)
        box.addView(code)
        box.addView(actions)
        box.visibility = View.GONE
        return views
    }

    init {
        val pal = kit.pal
        val (sv, body) = kit.page()
        view = sv
        body.addView(kit.pageTitle("Settings"))

        // ---- accounts ----
        body.addView(kit.sectionLabel("Accounts"))
        val accounts = kit.card()
        trakt = accountBlock("trakt", "Trakt")
        simkl = accountBlock("simkl", "Simkl")
        var firstAccount = true
        for (a in listOf(trakt, simkl)) {
            if (!firstAccount) kit.addDivider(accounts, 14, 14)
            firstAccount = false
            val head = kit.horizontal()
            head.gravity = Gravity.CENTER_VERTICAL
            val names = kit.vertical()
            names.addView(kit.text(a.title, 16f, pal.fg, true))
            names.addView(a.status)
            head.addView(names, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(a.connect)
            head.addView(a.disconnect, kit.wrap(8))
            accounts.addView(head)
            accounts.addView(a.box, kit.lp(10, 0))
        }

        kit.addDivider(accounts, 16, 0)
        keysToggle = kit.text("", 14f, pal.accent, true)
        keysToggle.setPadding(0, kit.dp(14), 0, kit.dp(4))
        keysToggle.setOnClickListener {
            keysOpen = !keysOpen
            act.render()
        }
        accounts.addView(keysToggle)
        keysBody = kit.vertical()
        etTraktId = kit.edit("Trakt Client ID", false, 7001)
        etTraktSecret = kit.edit("Trakt Client Secret (optional - leave empty if none)", true, 7002)
        etTraktRedirect = kit.edit("Trakt redirect URI (optional)", false, 7006)
        etSimklId = kit.edit("Simkl Client ID", false, 7003)
        keysBody.addView(etTraktId)
        keysBody.addView(etTraktSecret)
        keysBody.addView(etTraktRedirect)
        keysBody.addView(etSimklId)
        keysBody.addView(kit.btn("Save keys", Kind.PRIMARY) {
            act.saveKeysFromForm()
            kit.toast("Saved.")
        }, kit.lp(10, 0))
        accounts.addView(keysBody)
        body.addView(accounts, kit.lp(0, 12))

        // ---- sync options ----
        body.addView(kit.sectionLabel("Sync options"))
        val options = kit.card()
        options.addView(
            kit.switchRow("Anime: use TVDB season numbers", "Trakt numbers anime like TVDB does. Turn off if episodes land on the wrong numbers.", Store.useTvdbAnime) {
                Store.useTvdbAnime = it
            }
        )
        kit.addDivider(options, 0, 0)
        options.addView(
            kit.switchRow(
                "Retry unmatched titles",
                "If Simkl can't match a title, try other forms Simkl accepts (Trakt's episode ids, other season numbering, no specials, Simkl's anime list, one id at a time, title and year). Check one on Simkl afterwards.",
                Store.rescueAnime
            ) { Store.rescueAnime = it }
        )
        kit.addDivider(options, 0, 0)
        options.addView(
            kit.switchRow("Auto-sync about once a day", "Runs after your first sync. One cheap Trakt check; Simkl is only contacted when there is something new.", Store.autoSync) {
                Store.autoSync = it
                AutoSync.apply(kit.ctx, true)
                if (it) act.askNotifications()
            }
        )
        kit.addDivider(options, 0, 0)
        options.addView(
            kit.switchRow("Auto-sync on Wi-Fi only", "", Store.autoWifiOnly) {
                Store.autoWifiOnly = it
                AutoSync.apply(kit.ctx, true)
            }
        )
        kit.addDivider(options, 0, 12)
        options.addView(kit.text("Deep check", 15f, pal.fg, false))
        val deepHint = kit.text(
            "Re-reads your whole Trakt history now and then to catch plays added on Trakt with an old date. It is the heaviest step, so you can make it rarer.",
            12f, pal.muted, false
        )
        deepHint.setPadding(0, kit.dp(2), 0, kit.dp(10))
        options.addView(deepHint)
        val deepIndex = when (Store.deepCheckDays) {
            30 -> 1
            0 -> 2
            else -> 0
        }
        options.addView(
            kit.segmented(listOf("Weekly", "Monthly", "Only on request"), deepIndex) {
                Store.deepCheckDays = when (it) {
                    1 -> 30
                    2 -> 0
                    else -> 7
                }
            }.view
        )
        body.addView(options, kit.lp(0, 12))

        // ---- discord ----
        body.addView(kit.sectionLabel("Discord report"))
        val discord = kit.card()
        discord.addView(kit.cardText("Get a report after every sync that found something (or failed). Create a webhook in Discord (channel settings > Integrations > Webhooks) and paste its URL."))
        etDiscord = kit.edit("Discord webhook URL", true, 7007)
        discord.addView(etDiscord)
        discord.addView(
            kit.rowOf(
                kit.btn("Save webhook", Kind.PRIMARY) { act.saveWebhook() },
                kit.btn("Send test", Kind.TONAL) { act.sendTestReport() }
            ),
            kit.lp(10, 0)
        )
        discord.addView(
            kit.switchRow("Also report when nothing is new", "", Store.discordOnIdle) { Store.discordOnIdle = it }
        )
        body.addView(discord, kit.lp(0, 12))

        // ---- about ----
        body.addView(kit.sectionLabel("About"))
        val about = kit.card()
        val build = try {
            val info = kit.ctx.packageManager.getPackageInfo(kit.ctx.packageName, 0)
            "Version " + info.versionName + " (build " + info.versionCode + ")"
        } catch (e: Exception) {
            "Version unknown"
        }
        about.addView(kit.cardTitle(build))
        about.addView(
            kit.cardText(
                "Trakt is read-only: the app only reads your history and never changes your Trakt account. " +
                    "Logins, keys and the webhook are encrypted on this phone. " +
                    "Simkl limits: 1 write per second; free accounts get 500 requests a day."
            )
        )
        body.addView(about, kit.lp(0, 0))

        reloadKeys()
        etDiscord.setText(Store.discordWebhook)
        keysOpen = Store.traktClientId.isEmpty() || Store.simklClientId.isEmpty()
    }

    /** Puts the saved values into the key boxes (also after a Restore). */
    fun reloadKeys() {
        snapTraktId = Store.traktClientId
        snapTraktSecret = Store.traktClientSecret
        snapTraktRedirect = Store.traktRedirect
        snapSimklId = Store.simklClientId
        etTraktId.setText(snapTraktId)
        etTraktSecret.setText(snapTraktSecret)
        etTraktRedirect.setText(snapTraktRedirect)
        etSimklId.setText(snapSimklId)
    }

    /**
     * Writes back only the boxes you changed. Changing a Client ID signs that service out (the old login
     * belongs to the old ID). Returns a note to show, or "" when nothing needs saying.
     */
    fun saveKeys(): String {
        val notes = ArrayList<String>()
        val tId = etTraktId.text.toString().trim()
        val tSecret = etTraktSecret.text.toString().trim()
        val tRedirect = etTraktRedirect.text.toString().trim()
        val sId = etSimklId.text.toString().trim()
        if (tId != snapTraktId) {
            if (snapTraktId.isNotEmpty() && Store.traktConnected) {
                Store.clearTrakt()
                notes.add("Trakt Client ID changed, so Trakt was signed out. Connect it again.")
            }
            Store.traktClientId = tId
            snapTraktId = tId
        }
        if (tSecret != snapTraktSecret) {
            Store.traktClientSecret = tSecret
            snapTraktSecret = tSecret
        }
        if (tRedirect != snapTraktRedirect) {
            Store.traktRedirect = tRedirect
            snapTraktRedirect = tRedirect
        }
        if (sId != snapSimklId) {
            if (snapSimklId.isNotEmpty() && Store.simklConnected) {
                Store.clearSimkl()
                notes.add("Simkl Client ID changed, so Simkl was signed out. Connect it again.")
            }
            Store.simklClientId = sId
            snapSimklId = sId
        }
        return notes.joinToString(" ")
    }

    fun webhookText(): String = etDiscord.text.toString().trim()

    fun render(traktOn: Boolean, simklOn: Boolean, traktBroken: Boolean, simklBroken: Boolean) {
        renderAccount(trakt, traktOn, traktBroken)
        renderAccount(simkl, simklOn, simklBroken)
        keysToggle.text = if (keysOpen) "API keys  \u25B4" else "API keys  \u25BE"
        keysBody.visibility = if (keysOpen) View.VISIBLE else View.GONE
    }

    private fun renderAccount(a: AccountViews, connected: Boolean, broken: Boolean) {
        val pal = kit.pal
        val who = if (a.svc == "trakt") Store.traktAccountId else Store.simklPlan
        a.status.text = if (broken) {
            "The saved login can't be read any more. Tap Reconnect."
        } else if (connected) {
            if (who.isEmpty()) "Connected" else if (a.svc == "trakt") "Connected as $who" else "Connected - $who plan"
        } else {
            "Not connected"
        }
        a.status.setTextColor(if (broken) pal.err else if (connected) pal.ok else pal.muted)
        a.connect.text = if (connected) "Reconnect" else "Connect"
        a.disconnect.visibility = if (connected) View.VISIBLE else View.GONE
        val st = Auth.state(a.svc)
        if (st == null) {
            a.box.visibility = View.GONE
            return
        }
        a.box.visibility = View.VISIBLE
        a.message.text = st.message
        a.message.setTextColor(if (st.state == "error") pal.err else if (st.state == "done") pal.ok else pal.muted)
        val pending = st.state == "pending"
        a.code.text = if (pending) (st.code ?: "") else ""
        a.code.visibility = if (pending) View.VISIBLE else View.GONE
        a.actions.visibility = if (pending) View.VISIBLE else View.GONE
        a.url = st.url ?: ""
    }
}
