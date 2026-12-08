package com.orewa.traktsimklsync.net.auth

import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt

/**
 * Remembers which Trakt account and which Simkl users the saved sync memory belongs to. Connecting a different
 * account resets that memory, so plays are never skipped just because another account already had them.
 * Also notices when the same Simkl user was added twice (it would get every play twice).
 */
object AccountCheck {
    /** Returns a short note for the screen ("" when Trakt doesn't tell us who is signed in). */
    fun trakt(): String {
        val name = Trakt.accountName()
        if (name.isEmpty()) return ""
        val old = Store.traktAccountId
        Store.traktAccountId = name
        if (old.isNotEmpty() && old != name) {
            // The remembered plays belong to the old Trakt account: every Simkl account starts over.
            SimklAccounts.forgetAll()
            return " A different account ($name) was detected, so the sync memory was reset."
        }
        return " Signed in as $name."
    }

    fun simkl(acc: SimklAccount): String {
        val info = Simkl.accountInfo(acc) ?: return ""
        val old = acc.simklUserId
        acc.simklUserId = info.first
        acc.plan = info.second
        val twin = SimklAccounts.all().firstOrNull { it.id != acc.id && it.simklUserId == info.first }
        val twinNote = if (twin == null) "" else {
            " Warning: this is the same Simkl user as '${twin.label}', so both would get the same plays. " +
                "Disconnect one of them."
        }
        if (old.isNotEmpty() && old != info.first) {
            acc.files.forgetAll()
            return " A different Simkl user was detected for '${acc.label}', so its sync memory was reset.$twinNote"
        }
        val plan = if (info.second.isEmpty()) "unknown" else info.second
        return " Plan: $plan (${Simkl.dailyQuota(info.second)} requests a day).$twinNote"
    }
}
