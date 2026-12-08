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
    fun pickBackup()
    fun pickRestore()
    fun pickDiag()
    fun shareDiagSummary()

    // settings
    fun onConnect(svc: String)
    fun onDisconnect(svc: String)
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
    val simklOn: Boolean,
    val traktBroken: Boolean,
    val simklBroken: Boolean,
    val running: Boolean,
    val starting: Boolean,
    val kind: String,
    val done: Int,
    val total: Int,
    val lastLine: String
) {
    val ready: Boolean get() = traktOn && simklOn && !traktBroken && !simklBroken
}
