package li.gkd.app.ui.settings

import com.dustan.skipread.quiet.CarrierQuietController
import kotlinx.coroutines.flow.StateFlow

actual fun carrierQuietStateFlow(): StateFlow<CarrierQuietUiSnapshot> =
    CarrierQuietController.snapshot

actual fun carrierQuietRefreshInstalled() =
    CarrierQuietController.refreshInstalled(keepReport = true)

actual suspend fun carrierQuietRefreshInstalledAwait() =
    CarrierQuietController.refreshInstalledAwait(keepReport = true)

actual suspend fun carrierQuietTurnOn(): CarrierQuietActionResult =
    CarrierQuietController.turnOn()

actual suspend fun carrierQuietRerun(): CarrierQuietActionResult =
    CarrierQuietController.rerun()

actual suspend fun carrierQuietTurnOff(): CarrierQuietActionResult =
    CarrierQuietController.turnOff()

actual suspend fun carrierQuietCheck(): CarrierQuietActionResult =
    CarrierQuietController.check()

actual suspend fun carrierQuietChainOff(): CarrierQuietActionResult =
    CarrierQuietController.chainOff()

actual fun carrierQuietMarkFirstConfirmSeen() =
    CarrierQuietController.markFirstConfirmSeen()
