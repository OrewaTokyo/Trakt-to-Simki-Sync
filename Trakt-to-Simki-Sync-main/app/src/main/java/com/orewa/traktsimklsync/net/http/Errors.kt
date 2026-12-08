package com.orewa.traktsimklsync.net.http

/** A problem we can explain to the user in one line. [transient] means "try again soon" (e.g. no internet). */
class SyncError(message: String, val transient: Boolean = false) : Exception(message)

/** The user (or Android) asked the running sync to stop. Progress made so far is already saved. */
class StopRequested : Exception("Stopped")
