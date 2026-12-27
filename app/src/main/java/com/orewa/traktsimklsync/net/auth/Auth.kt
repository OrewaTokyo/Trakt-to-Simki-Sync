package com.orewa.traktsimklsync.net.auth

import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt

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

/**
 * Device-code logins for Trakt and for each Simkl account. Runs on a background thread; the screen watches the
 * states. A login is named by a key: "trakt", or "simkl:<account id>" (see [simklKey]), so several Simkl
 * accounts can be signed in one after another, each with its own Client ID.
 */
object Auth {
    const val TRAKT = "trakt"

    const val REDIRECT = "traktsimklsync://trakt"

    /** The page to open for browser sign-in. The verifier stays on the phone until Trakt sends the code back. */
    fun browserSignInUrl(): String {
        val verifier = Pkce.random()
        val state = Pkce.random()
        Store.pkceVerifier = verifier
        Store.pkceState = state
        counter(TRAKT).incrementAndGet()
        states.remove(TRAKT)
        return Trakt.AUTH + "/oauth/authorize?response_type=code&client_id=" + Net.enc(Store.traktClientId) +
            "&redirect_uri=" + Net.enc(REDIRECT) + "&state=" + state +
            "&code_challenge=" + Pkce.challenge(verifier) + "&code_challenge_method=S256"
    }

    /** [code] and [state] come from the redirect. Anything that was not asked for here is ignored. */
    fun finishBrowserSignIn(code: String?, state: String?) {
        val verifier = Store.pkceVerifier
        if (verifier.isEmpty() || state == null || state != Store.pkceState) return
        Store.pkceVerifier = ""
        Store.pkceState = ""
        val gen = counter(TRAKT).incrementAndGet()
        if (code.isNullOrEmpty()) {
            set(TRAKT, gen, AuthState("error", "Sign-in was cancelled on Trakt."))
            return
        }
        set(TRAKT, gen, AuthState("starting", "Finishing the sign-in..."))
        Thread {
            try {
                val body = JSONObject().put("grant_type", "authorization_code").put("code", code)
                    .put("client_id", Store.traktClientId).put("redirect_uri", REDIRECT).put("code_verifier", verifier)
                val p = Net.call("POST", Trakt.AUTH + "/oauth/token", Trakt.headers(), json = body)
                val o = p.obj()
                if (p.status == 200 && o != null && o.has("access_token")) {
                    Trakt.saveTokens(o)
                    Store.traktTokenRedirect = REDIRECT
                    val note = try {
                        AccountCheck.trakt()
                    } catch (e: Exception) {
                        ""
                    }
                    set(TRAKT, gen, AuthState("done", "Trakt connected.$note"))
                } else {
                    val m = Trakt.problem(p.status)
                        ?: "Trakt did not accept the sign-in (${p.status}). Check that $REDIRECT is a redirect URI of your app."
                    set(TRAKT, gen, AuthState("error", m))
                }
            } catch (e: Exception) {
                set(TRAKT, gen, AuthState("error", e.message ?: e.toString()))
            }
        }.start()
    }

    fun simklKey(accountId: String): String = "simkl:$accountId"

    private fun accountOf(svc: String): SimklAccount? =
        if (svc.startsWith("simkl:")) SimklAccounts.get(svc.removePrefix("simkl:")) else null

    private val states = ConcurrentHashMap<String, AuthState>()
    private val gens = ConcurrentHashMap<String, AtomicInteger>()

    private fun counter(svc: String): AtomicInteger = gens.getOrPut(svc) { AtomicInteger() }

    @Volatile
    var onChange: (() -> Unit)? = null

    fun state(svc: String): AuthState? = states[svc]

    private fun set(svc: String, gen: Int, st: AuthState) {
        if (counter(svc).get() != gen) return
        states[svc] = st
        onChange?.invoke()
    }

    /** Returns an error message, or null when the login started. */
    fun start(svc: String): String? {
        val acc = accountOf(svc)
        val name: String
        if (svc == TRAKT) {
            if (Store.traktClientId.isEmpty()) return "Save your Trakt Client ID first."
            name = "Trakt"
        } else {
            if (acc == null) return "That Simkl account does not exist any more."
            if (acc.clientId.isEmpty()) return "Save the Client ID of '${acc.label}' first."
            name = "Simkl"
        }
        val gen = counter(svc).incrementAndGet()
        states[svc] = AuthState("starting", "Contacting $name...")
        onChange?.invoke()
        Thread {
            try {
                if (svc == TRAKT) {
                    runTrakt(gen)
                } else if (acc != null) {
                    runSimkl(svc, acc, gen)
                }
            } catch (e: Exception) {
                set(svc, gen, AuthState("error", e.message ?: e.toString()))
            }
        }.start()
        return null
    }

    fun disconnect(svc: String) {
        counter(svc).incrementAndGet()
        states.remove(svc)
        if (svc == TRAKT) {
            Store.clearTrakt()
        } else {
            accountOf(svc)?.clearTokens()
        }
        onChange?.invoke()
    }

    /** Forgets the on-screen state of a login (used when a Simkl account is removed). */
    fun drop(svc: String) {
        counter(svc).incrementAndGet()
        states.remove(svc)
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
            set(TRAKT, gen, AuthState("error", Trakt.problem(first.status) ?: "Trakt refused the Client ID (${first.status}). Check it."))
            return
        }
        val deviceCode = d.getString("device_code")
        val deadline = System.currentTimeMillis() + d.optLong("expires_in", 600L) * 1000L
        var interval = d.optLong("interval", 5L)
        set(
            TRAKT, gen,
            AuthState(
                "pending", "Open the link, sign in to Trakt and enter the code.",
                d.getString("user_code"), d.optString("verification_url", "https://auth.trakt.tv/activate")
            )
        )
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(interval * 1000L)
            if (counter(TRAKT).get() != gen) return
            val body = JSONObject()
            body.put("code", deviceCode)
            body.put("client_id", cid)
            val p = try {
                Net.call("POST", Trakt.AUTH + "/oauth/device/token", Trakt.headers(), json = Trakt.withOptionalSecret(body))
            } catch (e: SyncError) {
                if (e.transient) continue else throw e
            }
            val o = p.obj()
            if (p.status == 200 && o != null && o.has("access_token")) {
                Trakt.saveTokens(o)
                Store.traktTokenRedirect = ""
                val note = try {
                    AccountCheck.trakt()
                } catch (e: Exception) {
                    ""
                }
                set(TRAKT, gen, AuthState("done", "Trakt connected.$note"))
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
            set(TRAKT, gen, AuthState("error", msg))
            return
        }
        set(TRAKT, gen, AuthState("error", "The code expired. Tap Connect again."))
    }

    private fun runSimkl(svc: String, acc: SimklAccount, gen: Int) {
        val cid = acc.clientId
        val first = Net.call(
            "POST", Simkl.BASE + "/oauth2/device",
            formBody = Net.form("client_id" to cid, "scope" to "media:read media:write")
        )
        if (first.status == 401) {
            set(
                svc, gen,
                AuthState(
                    "error",
                    "This Simkl app isn't an OAuth 2.0 (AUTH V2) app. Register a new one at simkl.com/settings/developer and use its Client ID."
                )
            )
            return
        }
        val d = first.obj()
        if (first.status != 200 || d == null) {
            set(svc, gen, AuthState("error", "Simkl refused the Client ID (${first.status}): ${first.body.take(150)}"))
            return
        }
        val deviceCode = d.getString("device_code")
        val link = if (d.isNull("verification_uri_complete")) d.optString("verification_uri", "https://simkl.com/pin") else d.getString("verification_uri_complete")
        val deadline = System.currentTimeMillis() + minOf(d.optLong("expires_in", 900L), 900L) * 1000L
        var interval = d.optLong("interval", 5L)
        set(
            svc, gen,
            AuthState("pending", "Open the link, sign in to Simkl and tap Allow.", d.getString("user_code"), link)
        )
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(interval * 1000L)
            if (counter(svc).get() != gen) return
            val p = try {
                Net.call(
                    "POST", Simkl.BASE + "/oauth2/token",
                    formBody = Net.form(
                        "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                        "client_id" to cid,
                        "device_code" to deviceCode
                    )
                )
            } catch (e: SyncError) {
                if (e.transient) continue else throw e
            }
            val o = p.obj()
            if (p.status == 200 && o != null && o.has("access_token")) {
                Simkl.saveTokens(acc, o)
                val scope = o.optString("scope", "")
                // Only complain when Simkl names scopes and media:write is missing (some answers leave the field out).
                if (scope.isNotEmpty() && !scope.contains("media:write")) {
                    set(
                        svc, gen,
                        AuthState("error", "Connected, but Simkl only granted '$scope'. Writing history needs media:write. Connect again.")
                    )
                } else {
                    val note = try {
                        AccountCheck.simkl(acc)
                    } catch (e: Exception) {
                        ""
                    }
                    set(svc, gen, AuthState("done", "Simkl connected.$note"))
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
            set(svc, gen, AuthState("error", "Simkl error ${p.status}: ${p.body.take(150)}"))
            return
        }
        set(svc, gen, AuthState("error", "The code expired. Tap Connect again."))
    }
}

