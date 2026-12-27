package com.orewa.traktsimklsync.net.auth

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.ui.MainActivity

/** Receives traktsimklsync://trakt from the browser, hands the code on and returns to the app. */
class AuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val uri = intent?.data
        if (uri != null && uri.isHierarchical) {
            Auth.finishBrowserSignIn(uri.getQueryParameter("code"), uri.getQueryParameter("state"))
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
