package com.orewa.traktsimklsync.net.auth

import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt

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
            StateFiles.forgetAll()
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
            StateFiles.forgetAll()
            return " A different account was detected, so the sync memory was reset."
        }
        val plan = if (info.second.isEmpty()) "unknown" else info.second
        return " Plan: $plan (${Simkl.dailyQuota(info.second)} requests a day)."
    }
}
