package li.gkd.app.ui.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip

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

actual suspend fun carrierQuietSetPresetEnabled(
    packageName: String,
    enabled: Boolean,
): CarrierQuietActionResult =
    CarrierQuietActionResult(false, CarrierQuietActionError.Unsupported)

actual fun carrierQuietMarkFirstConfirmSeen() = Unit

actual suspend fun carrierQuietLookupCustom(
    packageName: String,
): CarrierQuietCustomLookup =
    CarrierQuietCustomLookup.Rejected(
        com.dustan.skipread.quiet.QuietCustomReject.Unreadable,
    )

actual suspend fun carrierQuietAddCustom(
    packageName: String,
): com.dustan.skipread.quiet.QuietCustomReject? =
    com.dustan.skipread.quiet.QuietCustomReject.Unreadable

actual suspend fun carrierQuietSetCustomEnabled(
    packageName: String,
    enabled: Boolean,
): CarrierQuietActionResult =
    CarrierQuietActionResult(false, CarrierQuietActionError.Unsupported)

actual suspend fun carrierQuietDeleteCustom(
    packageName: String,
): CarrierQuietActionResult =
    CarrierQuietActionResult(false, CarrierQuietActionError.Unsupported)

@androidx.compose.runtime.Composable
actual fun CarrierQuietAppIcon(
    packageName: String,
    label: String,
    modifier: androidx.compose.ui.Modifier,
) {
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .clip(
                androidx.compose.foundation.shape.CircleShape,
            )
            .background(
                androidx.compose.material3.MaterialTheme
                    .colorScheme.primaryContainer,
            ),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        androidx.compose.material3.Text(
            text = label.trim().take(1).ifEmpty { "?" },
            style = androidx.compose.material3.MaterialTheme
                .typography.titleMedium,
            color = androidx.compose.material3.MaterialTheme
                .colorScheme.onPrimaryContainer,
        )
    }
}
