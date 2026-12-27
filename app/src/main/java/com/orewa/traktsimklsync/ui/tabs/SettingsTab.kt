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
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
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

/** The card of one Simkl account: its name, its own Client ID box, its login and the rename / remove links. */
class SimklCard(
    val accountId: String,
    val root: LinearLayout,
    val name: TextView,
    val views: AccountViews,
    val etClientId: EditText
) {
    /** What the Client ID box held when it was last loaded or saved: only a changed box is written back. */
    var snapClientId: String = ""
}

/** Accounts (Trakt and any number of Simkl accounts), API keys, sync options, the Discord report and the About card. */
class SettingsTab(private val kit: UiKit, private val act: Actions) {
    val view: ScrollView

    val trakt: AccountViews
    private val keysToggle: TextView
    private val keysBody: LinearLayout
    private val etTraktId: EditText
    private val etTraktSecret: EditText
    private val etTraktRedirect: EditText
    private val etDiscord: EditText
    private val etAniUser: EditText
    private val etAniToken: EditText
    private val etMalUser: EditText
    private val etMalId: EditText
    private val simklList: LinearLayout
    private val cards = LinkedHashMap<String, SimklCard>()
    private var cardsSignature = "-"
    var keysOpen: Boolean = false

    // What the Trakt key boxes held when they were last loaded or saved: only changed boxes are written back.
    private var snapTraktId = ""
    private var snapTraktSecret = ""
    private var snapTraktRedirect = ""

    // The same for the anime backup boxes.
    private var snapAniUser = ""
    private var snapAniToken = ""
    private var snapMalUser = ""
    private var snapMalId = ""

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

    private fun head(a: AccountViews, name: TextView): LinearLayout {
        val head = kit.horizontal()
        head.gravity = Gravity.CENTER_VERTICAL
        val names = kit.vertical()
        names.addView(name)
        names.addView(a.status)
        head.addView(names, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(a.connect)
        head.addView(a.disconnect, kit.wrap(8))
        return head
    }

    private fun link(label: String, onClick: () -> Unit): TextView {
        val t = kit.text(label, 14f, kit.pal.accent, true)
        t.setPadding(0, kit.dp(10), kit.dp(18), kit.dp(4))
        t.setOnClickListener { onClick() }
        return t
    }

    init {
        val pal = kit.pal
        val (sv, body) = kit.page()
        view = sv
        body.addView(kit.pageTitle("Settings"))

        // ---- Trakt ----
        body.addView(kit.sectionLabel("Trakt"))
        val traktCard = kit.card()
        trakt = accountBlock(Auth.TRAKT, "Trakt")
        traktCard.addView(head(trakt, kit.text("Trakt", 16f, pal.fg, true)))
        traktCard.addView(trakt.box, kit.lp(10, 0))
        traktCard.addView(kit.btn("One-tap sign in (browser)", Kind.TONAL) { act.feature("oneTap") }, kit.lp(10, 0))
        kit.addDivider(traktCard, 16, 0)
        keysToggle = kit.text("", 14f, pal.accent, true)
        keysToggle.setPadding(0, kit.dp(14), 0, kit.dp(4))
        keysToggle.setOnClickListener {
            keysOpen = !keysOpen
            act.render()
        }
        traktCard.addView(keysToggle)
        keysBody = kit.vertical()
        etTraktId = kit.edit("Trakt Client ID", false, 7001)
        etTraktSecret = kit.edit("Trakt Client Secret (optional - leave empty if none)", true, 7002)
        etTraktRedirect = kit.edit("Trakt redirect URI (optional)", false, 7006)
        keysBody.addView(etTraktId)
        keysBody.addView(etTraktSecret)
        keysBody.addView(etTraktRedirect)
        keysBody.addView(kit.btn("Save keys", Kind.PRIMARY) {
            act.saveKeysFromForm()
            kit.toast("Saved.")
        }, kit.lp(10, 0))
        traktCard.addView(keysBody)
        body.addView(traktCard, kit.lp(0, 12))

        // ---- Simkl accounts ----
        body.addView(kit.sectionLabel("Simkl accounts"))
        body.addView(
            kit.text(
                "Add one Simkl account for each person or profile that should get your Trakt history. " +
                    "Each account needs its own Simkl API key (Client ID): register one app per account at " +
                    "simkl.com/settings/developer. Tap Sync once and every connected account is updated from Trakt.",
                13f, pal.muted, false
            ),
            kit.lp(0, 10)
        )
        simklList = kit.vertical()
        body.addView(simklList, kit.lp(0, 0))
        body.addView(kit.btn("Add Simkl account", Kind.TONAL) { act.onAddSimklAccount() }, kit.lp(2, 12))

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
                "Send to all Simkl accounts at the same time",
                "Faster with more than one Simkl account: each account has its own Simkl limits, so they don't slow each other down. Turn off to send one account after the other.",
                Store.parallelAccounts
            ) { Store.parallelAccounts = it }
        )
        kit.addDivider(options, 0, 0)
        options.addView(
            kit.switchRow(
                "Also send ratings after every sync",
                "Your Trakt ratings (1-10) go to every Simkl account after a good sync. Only new or changed ratings are sent.",
                Store.syncRatingsWithSync
            ) { Store.syncRatingsWithSync = it }
        )
        kit.addDivider(options, 0, 0)
        options.addView(
            kit.switchRow(
                "Also send the watchlist after every sync",
                "Your Trakt watchlist goes to every Simkl account as Plan to watch. Only new titles are sent.",
                Store.syncWatchlistWithSync
            ) { Store.syncWatchlistWithSync = it }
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
            kit.switchRow("Auto-sync about once a day", "Runs after your first sync. One cheap Trakt check; Simkl is only contacted when there is something new. Every account that finished its first sync is updated.", Store.autoSync) {
                Store.autoSync = it
                AutoSync.apply(kit.ctx, true)
                if (it) act.askNotifications()
            }
        )
        kit.addDivider(options, 0, 12)
        options.addView(kit.text("Auto-sync every", 15f, pal.fg, false))
        val every = listOf("6 hours", "12 hours", "24 hours")
        val everySel = if (Store.autoIntervalHours == 6) 0 else if (Store.autoIntervalHours == 12) 1 else 2
        options.addView(
            kit.segmented(every, everySel) {
                Store.autoIntervalHours = if (it == 0) 6 else if (it == 1) 12 else 24
                AutoSync.apply(kit.ctx, true)
            }.view,
            kit.lp(8, 0)
        )
        kit.addDivider(options, 12, 0)
        options.addView(
            kit.switchRow("Auto-sync on Wi-Fi only", "", Store.autoWifiOnly) {
                Store.autoWifiOnly = it
                AutoSync.apply(kit.ctx, true)
            }
        )
        kit.addDivider(options, 0, 0)
        options.addView(
            kit.switchRow("Auto-sync only while charging", "Saves battery; the sync waits until the phone is plugged in.", Store.autoCharging) {
                Store.autoCharging = it
                AutoSync.apply(kit.ctx, true)
            }
        )
        kit.addDivider(options, 0, 0)
        options.addView(
            kit.switchRow("Quiet auto-sync", "No notification after an auto-sync that found nothing new. Problems are always shown.", Store.autoQuietNoChange) {
                Store.autoQuietNoChange = it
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

        // ---- anime backup ----
        kit.addDivider(options, 0, 0)
        options.addView(
            kit.switchRow("Send dropped shows with each sync", "Shows dropped on Trakt become Dropped on Simkl.", Store.syncDroppedWithSync) {
                Store.syncDroppedWithSync = it
            }
        )

        body.addView(kit.sectionLabel("Safety and app"))
        val safety = kit.card()
        safety.addView(kit.cardTitle("Automatic backup"))
        safety.addView(
            kit.cardText(
                if (Store.backupFolder.isEmpty()) "Choose a folder; the newest 5 backups are kept there."
                else "Folder chosen. The newest 5 backups are kept there."
            )
        )
        val periods = listOf(0, 1, 7)
        safety.addView(
            kit.segmented(listOf("Off", "Daily", "Weekly"), periods.indexOf(Store.backupEveryDays).coerceAtLeast(0)) {
                Store.backupEveryDays = periods[it]
            }.view
        )
        safety.addView(
            kit.rowOf(
                kit.btn("Choose folder", Kind.TONAL) { act.feature("backupFolder") },
                kit.btn("Back up now", Kind.TONAL) { act.feature("backupNow") }
            ),
            kit.lp(8, 0)
        )
        kit.addDivider(safety, 8, 0)
        safety.addView(
            kit.switchRow("Warn when a login stops working", "Checked daily while auto-sync is on.", Store.loginWarnings) {
                Store.loginWarnings = it
            }
        )
        kit.addDivider(safety, 0, 0)
        safety.addView(
            kit.switchRow("New episodes today", "One notification a day for your shows that air today.", Store.episodeAlerts) {
                Store.episodeAlerts = it
                if (it) act.feature("askNotifications")
            }
        )
        kit.addDivider(safety, 0, 0)
        safety.addView(
            kit.switchRow("Tell me about new versions", "Looks at this app's GitHub releases once a day.", Store.updateCheck) {
                Store.updateCheck = it
            }
        )
        safety.addView(kit.btn("Check for update now", Kind.TONAL) { act.feature("update") }, kit.lp(0, 8))
        kit.addDivider(safety, 0, 0)
        safety.addView(
            kit.switchRow("AMOLED black", "Pure black when the phone is in dark mode.", Store.amoled) {
                Store.amoled = it
                (kit.ctx as? android.app.Activity)?.recreate()
            }
        )
        kit.addDivider(safety, 0, 0)
        safety.addView(
            kit.switchRow("App lock", "Ask for your screen lock to open the app.", Store.appLock) {
                val km = kit.ctx.getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
                if (it && !km.isDeviceSecure) kit.toast("Set a screen lock on the phone first.")
                Store.appLock = it && km.isDeviceSecure
                (kit.ctx as? android.app.Activity)?.recreate()
            }
        )
        body.addView(safety, kit.lp(0, 12))

        body.addView(kit.sectionLabel("Anime backup"))
        body.addView(
            kit.text(
                "Makes one .zip with your AniList, MyAnimeList and Trakt data (Tools > Anime backup). You save it to Google Drive, " +
                    "or anywhere else, with Android's file picker, so there is nothing to sign in to.",
                13f, pal.muted, false
            ),
            kit.lp(0, 10)
        )
        val sources = kit.card()
        sources.addView(kit.cardTitle("What to back up"))
        sources.addView(kit.cardText("A service you leave empty is skipped."))
        sources.addView(
            kit.switchRow(
                "Trakt",
                "Watched lists, ratings, watchlist, collection, favorites, full history and custom lists. Read-only; uses your Trakt login.",
                Store.backupTrakt
            ) { Store.backupTrakt = it }
        )
        kit.addDivider(sources, 4, 8)
        etAniUser = kit.edit("AniList username", false, 7012)
        etAniToken = kit.edit("AniList access token (optional: adds private entries)", true, 7013)
        etMalUser = kit.edit("MyAnimeList username (the list must be public)", false, 7014)
        etMalId = kit.edit("MyAnimeList Client ID", false, 7015)
        sources.addView(etAniUser)
        sources.addView(etAniToken)
        sources.addView(etMalUser)
        sources.addView(etMalId)
        sources.addView(
            kit.btn("Save", Kind.PRIMARY) {
                act.saveKeysFromForm()
                kit.toast("Saved.")
            },
            kit.lp(10, 0)
        )
        body.addView(sources, kit.lp(0, 12))

        // ---- discord ----
        body.addView(kit.sectionLabel("Discord report"))
        val discord = kit.card()
        discord.addView(kit.cardText("Get a report after every sync that found something (or failed), with one line per Simkl account. Create a webhook in Discord (channel settings > Integrations > Webhooks) and paste its URL."))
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
                    "Logins, keys and the webhook are encrypted on this phone. The anime backup only reads AniList, MyAnimeList and Trakt, and only writes the one zip you choose to save. " +
                    "Simkl limits: 1 write per second; free accounts get 500 requests a day (each account has its own allowance)."
            )
        )
        body.addView(about, kit.lp(0, 0))

        reloadKeys()
        etDiscord.setText(Store.discordWebhook)
        keysOpen = Store.traktClientId.isEmpty()
        rebuildCards()
    }

    // ---- Simkl account cards ----

    private fun signature(): String = SimklAccounts.all().joinToString("|") { it.id + ":" + it.label }

    /** Builds one card per Simkl account. Called when accounts were added, removed or renamed. */
    private fun rebuildCards() {
        val pal = kit.pal
        // Keep what was typed in a Client ID box but not saved yet.
        val typed = HashMap<String, String>()
        for ((id, c) in cards) typed[id] = c.etClientId.text.toString()
        val old = HashMap<String, SimklCard>(cards)
        simklList.removeAllViews()
        cards.clear()
        val all = SimklAccounts.all()
        if (all.isEmpty()) {
            val empty = kit.card()
            empty.addView(kit.cardTitle("No Simkl account yet"))
            empty.addView(kit.cardText("Tap Add Simkl account, paste that account's Client ID, then Connect."))
            simklList.addView(empty, kit.lp(0, 10))
        }
        for (acc in all) {
            val card = kit.card()
            val views = accountBlock(Auth.simklKey(acc.id), acc.label)
            val name = kit.text(acc.label, 16f, pal.fg, true)
            card.addView(head(views, name))
            val et = kit.edit("Simkl Client ID (API key of this account)", false, View.generateViewId())
            card.addView(et, kit.lp(10, 0))
            card.addView(views.box, kit.lp(10, 0))
            val links = kit.horizontal()
            links.addView(link("Rename") { act.onRenameSimklAccount(acc.id) })
            links.addView(link("Filters") { act.feature("filters:" + acc.id) })
            links.addView(link("Remove") { act.onRemoveSimklAccount(acc.id) })
            card.addView(links)
            simklList.addView(card, kit.lp(0, 10))
            val sc = SimklCard(acc.id, card, name, views, et)
            sc.snapClientId = acc.clientId
            val t = typed[acc.id]
            et.setText(if (t != null && old.containsKey(acc.id)) t else acc.clientId)
            cards[acc.id] = sc
        }
        cardsSignature = signature()
    }

    /** Puts the saved values into the key boxes (also after a Restore). */
    fun reloadKeys() {
        snapTraktId = Store.traktClientId
        snapTraktSecret = Store.traktClientSecret
        snapTraktRedirect = Store.traktRedirect
        etTraktId.setText(snapTraktId)
        etTraktSecret.setText(snapTraktSecret)
        etTraktRedirect.setText(snapTraktRedirect)
        snapAniUser = Store.anilistUser
        snapAniToken = Store.anilistToken
        snapMalUser = Store.malUser
        snapMalId = Store.malClientId
        etAniUser.setText(snapAniUser)
        etAniToken.setText(snapAniToken)
        etMalUser.setText(snapMalUser)
        etMalId.setText(snapMalId)
        // The Simkl boxes are rebuilt from the saved Client IDs (anything typed but not saved is dropped).
        cards.clear()
        rebuildCards()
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
        val aUser = etAniUser.text.toString().trim()
        val aToken = etAniToken.text.toString().trim()
        val mUser = etMalUser.text.toString().trim()
        val mId = etMalId.text.toString().trim()
        if (aUser != snapAniUser) {
            Store.anilistUser = aUser
            snapAniUser = aUser
        }
        if (aToken != snapAniToken) {
            Store.anilistToken = aToken
            snapAniToken = aToken
        }
        if (mUser != snapMalUser) {
            Store.malUser = mUser
            snapMalUser = mUser
        }
        if (mId != snapMalId) {
            Store.malClientId = mId
            snapMalId = mId
        }
        for ((id, c) in cards) {
            val acc: SimklAccount = SimklAccounts.get(id) ?: continue
            val sId = c.etClientId.text.toString().trim()
            if (sId != c.snapClientId) {
                if (c.snapClientId.isNotEmpty() && acc.connected) {
                    acc.clearTokens()
                    notes.add("The Client ID of '${acc.label}' changed, so it was signed out. Connect it again.")
                }
                acc.clientId = sId
                c.snapClientId = sId
            }
        }
        return notes.joinToString(" ")
    }

    fun webhookText(): String = etDiscord.text.toString().trim()

    fun render(traktOn: Boolean, traktBroken: Boolean) {
        if (signature() != cardsSignature) rebuildCards()
        renderAccount(trakt, traktOn, traktBroken, Store.traktAccountId)
        for ((id, c) in cards) {
            val acc = SimklAccounts.get(id) ?: continue
            val who = if (acc.plan.isEmpty()) "" else acc.plan + " plan"
            renderAccount(c.views, acc.connected, acc.unreadable, who)
        }
        keysToggle.text = if (keysOpen) "Trakt API keys  \u25B4" else "Trakt API keys  \u25BE"
        keysBody.visibility = if (keysOpen) View.VISIBLE else View.GONE
    }

    private fun renderAccount(a: AccountViews, connected: Boolean, broken: Boolean, who: String) {
        val pal = kit.pal
        a.status.text = if (broken) {
            "The saved login can't be read any more. Tap Reconnect."
        } else if (connected) {
            if (who.isEmpty()) "Connected" else if (a.svc == Auth.TRAKT) "Connected as $who" else "Connected - $who"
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
