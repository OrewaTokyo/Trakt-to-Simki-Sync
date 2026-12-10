package com.orewa.traktsimklsync.net.google

import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.SyncError

/**
 * Google sign-in for Cloud backup. Uses Google's "TVs and Limited Input devices" device flow (a code you type on
 * google.com/device), so no redirect address or app signature has to be set up. Only the narrow drive.file scope is
 * requested: the app can see and create only the files and folders it made itself.
 */
object Google {
    const val OAUTH = "https://oauth2.googleapis.com"
    const val SCOPE = "https://www.googleapis.com/auth/drive.file"

    /** A fresh short-lived access token, made from the saved long-lived login. */
    fun accessToken(): String {
        val cid = Store.googleClientId
        val secret = Store.googleClientSecret
        if (cid.isEmpty() || secret.isEmpty()) {
            throw SyncError("Save the Google Client ID and Client secret first (Settings, Cloud backup).")
        }
        if (Store.googleUnreadable) {
            throw SyncError("The saved Google login can't be read on this phone any more. Tap Reconnect on Google Drive (Settings).")
        }
        val refresh = Store.googleRefresh
        if (refresh.isEmpty()) {
            throw SyncError("Google Drive is not connected. Tap Connect on Google Drive (Settings, Cloud backup).")
        }
        val r = Net.call(
            "POST", "$OAUTH/token",
            formBody = Net.form(
                "client_id" to cid,
                "client_secret" to secret,
                "refresh_token" to refresh,
                "grant_type" to "refresh_token"
            )
        )
        val o = r.obj()
        if (r.status == 200 && o != null && o.has("access_token")) return o.getString("access_token")
        val err = if (o != null) o.optString("error", "") else ""
        if (err == "invalid_grant") {
            throw SyncError(
                "The Google login expired or was revoked. Tap Reconnect on Google Drive. If this happens every 7 days, " +
                    "set the publishing status of your Google OAuth consent screen to 'In production'."
            )
        }
        throw SyncError("Google would not renew the login (${r.status}): ${r.body.take(150)}")
    }
}
