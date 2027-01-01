package li.gkd.app.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.shape.CircleShape
import androidx.core.graphics.drawable.toBitmap
import com.dustan.skipread.quiet.CarrierQuietController
import com.dustan.skipread.quiet.QuietCustomReject
import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.app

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

actual suspend fun carrierQuietSetPresetEnabled(
    packageName: String,
    enabled: Boolean,
): CarrierQuietActionResult =
    CarrierQuietController.setPresetEnabled(packageName, enabled)

actual fun carrierQuietMarkFirstConfirmSeen() =
    CarrierQuietController.markFirstConfirmSeen()

actual suspend fun carrierQuietLookupCustom(
    packageName: String,
): CarrierQuietCustomLookup =
    CarrierQuietController.lookupCustom(packageName)

actual suspend fun carrierQuietAddCustom(
    packageName: String,
): QuietCustomReject? = CarrierQuietController.addCustom(packageName)

actual suspend fun carrierQuietSetCustomEnabled(
    packageName: String,
    enabled: Boolean,
): CarrierQuietActionResult =
    CarrierQuietController.setCustomEnabled(packageName, enabled)

actual suspend fun carrierQuietDeleteCustom(
    packageName: String,
): CarrierQuietActionResult =
    CarrierQuietController.deleteCustom(packageName)

/** The component's real app icon; initial-letter circle when the
 *  icon cannot be read (uninstalled rows, odd drawables). */
@Composable
actual fun CarrierQuietAppIcon(
    packageName: String,
    label: String,
    modifier: Modifier,
) {
    val bitmap = remember(packageName) {
        runCatching {
            app.packageManager
                .getApplicationIcon(packageName)
                .toBitmap(96, 96)
                .asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = modifier.clip(CircleShape),
        )
    } else {
        Box(
            modifier = modifier
                .clip(CircleShape)
                .background(
                    MaterialTheme.colorScheme.primaryContainer,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label.trim().take(1).ifEmpty { "?" },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
