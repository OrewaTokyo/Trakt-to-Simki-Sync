package com.orewa.traktsimklsync

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What the login box on screen should show. state: starting | pending | done | error */
class AuthState(
    val state: String,
    val message: String,
    val code: String? = null,
    val url: String? = null
)

/** Device-code logins for Trakt and Simkl. Runs on a background thread; the screen watches [states]. */
object Auth {
    private val states = ConcurrentHashMap<String, AuthState>()
    private val gens = mapOf("trakt" to AtomicInteger(), "simkl" to AtomicInteger())

    @Volatile
    var onChange: (() -> Unit)? = null

    fun state(svc: String): AuthState? = states[svc]

    private fun set(svc: String, gen: Int, st: AuthState) {
        if (gens.getValue(svc).get() != gen) return
        states[svc] = st
        onChange?.invoke()
    }

    /** Returns an error message, or null when the login started. */
    fun start(svc: String): String? {
        val ready = if (svc == "trakt") Store.traktClientId.isNotEmpty() else Store.simklClientId.isNotEmpty()
        if (!ready) return "Save your Client ID first."
        val gen = gens.getValue(svc).incrementAndGet()
        states[svc] = AuthState("starting", "Contacting " + (if (svc == "trakt") "Trakt" else "Simkl") + "...")
        onChange?.invoke()
        Thread {
            try {
                if (svc == "trakt") runTrakt(gen) else runSimkl(gen)
            } catch (e: Exception) {
                set(svc, gen, AuthState("error", e.message ?: e.toString()))
            }
        }.start()
        return null
    }

    fun disconnect(svc: String) {
        gens.getValue(svc).incrementAndGet()
        states.remove(svc)
        if (svc == "trakt") Store.clearTrakt() else Store.clearSimkl()
        onChange?.invoke()
    }

    private fun runTrakt(gen: Int) {
        val cid = Store.traktClientId
        val first = Net.call(
            "POST", Trakt.AUTH + "/oauth/device/code", Trakt.headers(),
            json = JSONObject().put("client_id", cid)
        )
        val d = first.obj()
        if (first.status != 200 || d == null) {
            set("trakt", gen, AuthState("error", "Trakt refused the Client ID (${first.status}). Check it."))
            return
        }
        val deviceCode = d.getString("device_code")
        val deadline = System.currentTimeMillis() + d.optLong("expires_in", 600L) * 1000L
        var interval = d.optLong("interval", 5L)
        set(
            "trakt", gen,
            AuthState(
                "pending", "Open the link, sign in to Trakt and enter the code.",
                d.getString("user_code"), d.optString("verification_url", "https://trakt.tv/activate")
            )
        )
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(interval * 1000L)
            if (gens.getValue("trakt").get() != gen) return
            val body = JSONObject()
            body.put("code", deviceCode)
            body.put("client_id", cid)
            val p = Net.call("POST", Trakt.AUTH + "/oauth/device/token", Trakt.headers(), json = Trakt.withOptionalSecret(body))
            val o = p.obj()
            if (p.status == 200 && o != null && o.has("access_token")) {
                Trakt.saveTokens(o)
                val note = try {
                    AccountCheck.trakt()
                } catch (e: Exception) {
                    ""
                }
                set("trakt", gen, AuthState("done", "Trakt connected.$note"))
                return
            }
            if (p.status == 400) continue
            if (p.status == 429) {
                interval += 1L
                continue
            }
            val msg = when (p.status) {
                404 -> "Trakt didn't recognise the code or the Client ID."
                409 -> "That code was already used. Tap Connect again."
                410 -> "The code expired. Tap Connect again."
                418 -> "Access was denied on Trakt."
                else -> "Trakt error ${p.status}: ${p.body.take(150)}"
            }
            set("trakt", gen, AuthState("error", msg))
            return
        }
        set("trakt", gen, AuthState("error", "The code expired. Tap Connect again."))
    }

    private fun runSimkl(gen: Int) {
        val cid = Store.simklClientId
        val first = Net.call(
            "POST", Simkl.BASE + "/oauth2/device",
            formBody = Net.form("client_id" to cid, "scope" to "media:read media:write")
        )
        if (first.status == 401) {
            set(
                "simkl", gen,
                AuthState(
                    "error",
                    "This Simkl app isn't an OAuth 2.0 (AUTH V2) app. Register a new one at simkl.com/settings/developer and use its Client ID."
                )
            )
            return
        }
        val d = first.obj()
        if (first.status != 200 || d == null) {
            set("simkl", gen, AuthState("error", "Simkl refused the Client ID (${first.status}): ${first.body.take(150)}"))
            return
        }
        val deviceCode = d.getString("device_code")
        val link = if (d.isNull("verification_uri_complete")) d.optString("verification_uri", "https://simkl.com/pin") else d.getString("verification_uri_complete")
        val deadline = System.currentTimeMillis() + minOf(d.optLong("expires_in", 900L), 900L) * 1000L
        var interval = d.optLong("interval", 5L)
        set(
            "simkl", gen,
            AuthState("pending", "Open the link, sign in to Simkl and tap Allow.", d.getString("user_code"), link)
        )
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(interval * 1000L)
            if (gens.getValue("simkl").get() != gen) return
            val p = Net.call(
                "POST", Simkl.BASE + "/oauth2/token",
                formBody = Net.form(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "client_id" to cid,
                    "device_code" to deviceCode
                )
            )
            val o = p.obj()
            if (p.status == 200 && o != null && o.has("access_token")) {
                Simkl.saveTokens(o)
                val scope = o.optString("scope", "")
                if (!scope.contains("media:write")) {
                    set(
                        "simkl", gen,
                        AuthState("error", "Connected, but Simkl only granted '$scope'. Writing history needs media:write. Connect again.")
                    )
                } else {
                    val note = try {
                        AccountCheck.simkl()
                    } catch (e: Exception) {
                        ""
                    }
                    set("simkl", gen, AuthState("done", "Simkl connected.$note"))
                }
                return
            }
            val err = if (o != null && !o.isNull("error")) o.getString("error") else ""
            if (err == "authorization_pending") continue
            if (err == "slow_down") {
                interval += 5L
                continue
            }
            if (err == "expired_token") break
            set("simkl", gen, AuthState("error", "Simkl error ${p.status}: ${p.body.take(150)}"))
            return
        }
        set("simkl", gen, AuthState("error", "The code expired. Tap Connect again."))
    }
}

/**
 * Remembers which Trakt / Simkl account the saved sync memory belongs to. Connecting a different account
 * resets that memory, so plays are never skipped just because another account already had them.
 */
object AccountCheck {
    /** Returns a short note for the screen ("" when Trakt doesn't tell us who is signed in). */
    fun trakt(): String {
        val name = Trakt.accountName()
        if (name.isEmpty()) return ""
        val old = Store.traktAccountId
        Store.traktAccountId = name
        if (old.isNotEmpty() && old != name) {
            Store.forgetSynced()
            return " A different account ($name) was detected, so the sync memory was reset."
        }
        return " Signed in as $name."
    }

    fun simkl(): String {
        val info = Simkl.accountInfo() ?: return ""
        val old = Store.simklAccountId
        Store.simklAccountId = info.first
        Store.simklPlan = info.second
        if (old.isNotEmpty() && old != info.first) {
            Store.forgetSynced()
            return " A different account was detected, so the sync memory was reset."
        }
        val plan = if (info.second.isEmpty()) "unknown" else info.second
        return " Plan: $plan (${Simkl.dailyQuota(info.second)} requests a day)."
    }
}
