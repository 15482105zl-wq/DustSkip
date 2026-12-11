package li.gkd.app.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.store.AppStore

/** 快捷磁贴：开/关规则匹配，和跳广告页顶栏的闪电开关同一入口。 */
class MatchTileService : TileService() {
    private val serviceScope = MainScope()
    private var listeningJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listeningJob?.cancel()
        listeningJob = serviceScope.launch {
            SettingsRepository.settings.map { it.enableMatch }.collect { enabled ->
                qsTile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                qsTile.updateTile()
            }
        }
    }

    override fun onClick() {
        super.onClick()
        AppStore.toggleEnableMatch()
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
