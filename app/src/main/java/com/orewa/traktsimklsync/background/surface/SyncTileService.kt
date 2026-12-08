package com.orewa.traktsimklsync.background.surface

import com.orewa.traktsimklsync.background.service.SyncService
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: tap to sync, tap again while running to stop. Add it from the tile editor. */
class SyncTileService : TileService() {
    private val main = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { main.post { refreshTile() } }

    override fun onStartListening() {
        super.onStartListening()
        Store.init(this)
        SyncEngine.addListener(listener)
        refreshTile()
    }

    override fun onStopListening() {
        SyncEngine.removeListener(listener)
        super.onStopListening()
    }

    private fun ready(): Boolean = Store.traktConnected && SimklAccounts.anyConnected()

    private fun refreshTile() {
        val tile = qsTile ?: return
        tile.label = "Trakt Sync"
        var sub = ""
        if (!ready()) {
            tile.state = Tile.STATE_UNAVAILABLE
            sub = "Connect in the app"
        } else if (SyncEngine.running) {
            tile.state = Tile.STATE_ACTIVE
            sub = "Syncing... tap to stop"
        } else {
            tile.state = Tile.STATE_INACTIVE
            sub = if (Store.lastSync.isEmpty()) "Tap to sync" else Store.lastSync
        }
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = sub
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        Store.init(this)
        if (SyncEngine.running) {
            SyncEngine.cancel()
            return
        }
        if (!ready()) return
        try {
            SyncService.start(this, false, "sync", "Tile")
        } catch (e: Exception) {
            // If Android refuses the background service, still sync inside the app process.
            SyncEngine.start(false, "Tile")
        }
    }
}
