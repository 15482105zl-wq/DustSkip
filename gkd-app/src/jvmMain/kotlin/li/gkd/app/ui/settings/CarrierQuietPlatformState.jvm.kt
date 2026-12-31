package li.gkd.app.ui.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val unsupportedSnapshot =
    MutableStateFlow(CarrierQuietUiSnapshot(supported = false))

actual fun carrierQuietStateFlow(): StateFlow<CarrierQuietUiSnapshot> =
    unsupportedSnapshot

actual fun carrierQuietRefreshInstalled() = Unit

actual suspend fun carrierQuietRefreshInstalledAwait() = Unit

actual suspend fun carrierQuietTurnOn(): CarrierQuietActionResult =
    CarrierQuietActionResult(false, CarrierQuietActionError.Unsupported)

actual suspend fun carrierQuietRerun(): CarrierQuietActionResult =
    CarrierQuietActionResult(false, CarrierQuietActionError.Unsupported)

actual suspend fun carrierQuietTurnOff(): CarrierQuietActionResult =
    CarrierQuietActionResult(false, CarrierQuietActionError.Unsupported)

actual suspend fun carrierQuietCheck(): CarrierQuietActionResult =
    CarrierQuietActionResult(false, CarrierQuietActionError.Unsupported)

actual suspend fun carrierQuietChainOff(): CarrierQuietActionResult =
    CarrierQuietActionResult(false, CarrierQuietActionError.Unsupported)

actual fun carrierQuietMarkFirstConfirmSeen() = Unit
