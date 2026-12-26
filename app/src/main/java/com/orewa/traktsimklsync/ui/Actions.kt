package com.orewa.traktsimklsync.ui

/** Tab positions in the bottom bar. */
const val TAB_SYNC = 0
const val TAB_DASHBOARD = 1
const val TAB_LOG = 2
const val TAB_TOOLS = 3
const val TAB_SETTINGS = 4

/** Everything the tabs can ask the screen to do. Implemented by MainActivity. */
interface Actions {
    fun selectTab(i: Int)

    /** Opens one of the dialogs in [Features], or the backup folder picker. */
    fun feature(id: String)

    // sync
    fun confirmSync()
    fun startPreview()
    fun stopSync()

    // dashboard
    fun exportHistory()
    fun clearHistory()

    // log
    fun copyLog()
    fun shareLog()

    // tools
    fun runDoctor()
    fun onVerify()
    fun showVerify()
    fun onFixGaps()
    fun showUnmatched()
    fun onRetryUnmatched()
    fun onRecheck()
    fun onReset()
    /** Reads Trakt and makes a file for Letterboxd's importer (films, watched dates). */
    fun createLetterboxd()

    /** Lets you choose where to save the last Letterboxd file. */
    fun saveLetterboxd()

    /** Makes the anime backup zip from AniList, MyAnimeList and Trakt data (after a confirmation). */
    fun onCloudBackup()

    /** Sends Trakt ratings ("ratings") or the watchlist ("watchlist") to every Simkl account (after a confirmation). */
    fun onSyncLibrary(kind: String)

    /** Opens Android's Save dialog for the last anime backup zip (Google Drive is one of the places to pick). */
    fun saveCloudBackup()
    fun pickBackup()
    fun pickRestore()

    /** Saves / loads your options (not logins) as a small file, to move to a new phone. */
    fun pickSettingsExport()
    fun pickSettingsImport()
    fun pickDiag()
    fun shareDiagSummary()

    // settings
    /** [svc] is "trakt" or a Simkl account's key (see Auth.simklKey). */
    fun onConnect(svc: String)
    fun onDisconnect(svc: String)
    fun onAddSimklAccount()
    fun onRenameSimklAccount(accountId: String)
    fun onRemoveSimklAccount(accountId: String)
    fun onOpenLink(svc: String, url: String)
    fun onCopyCode(code: String)
    fun saveKeysFromForm()
    fun saveWebhook(): Boolean
    fun sendTestReport()
    fun askNotifications()
    fun render()
}

/** What the screen shows right now (computed once per redraw). */
class ViewState(
    val traktOn: Boolean,
    /** At least one Simkl account has a login that can be used. */
    val simklOn: Boolean,
    val traktBroken: Boolean,
    /** At least one Simkl account has a saved login that can't be read any more. */
    val simklBroken: Boolean,
    /** How many Simkl accounts there are, and how many of them are connected. */
    val simklTotal: Int,
    val simklConnected: Int,
    val running: Boolean,
    val starting: Boolean,
    val kind: String,
    val done: Int,
    val total: Int,
    val lastLine: String
) {
    /** Sync can start: Trakt works and at least one Simkl account works (a broken one is reported when it runs). */
    val ready: Boolean get() = traktOn && simklOn && !traktBroken
}
