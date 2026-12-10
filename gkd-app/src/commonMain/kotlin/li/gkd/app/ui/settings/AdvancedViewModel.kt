package li.gkd.app.ui.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.ui.page.BackupDialog
import li.gkd.app.ui.state.BaseViewModel

class AdvancedViewModel : BaseViewModel() {
    val backupDialog: StateFlow<BackupDialog?>
        field = MutableStateFlow(null)

    fun setBackupDialog(value: BackupDialog?) {
        backupDialog.value = value
    }
}
