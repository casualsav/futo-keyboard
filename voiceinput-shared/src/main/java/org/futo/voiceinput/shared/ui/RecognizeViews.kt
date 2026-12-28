package org.futo.voiceinput.shared.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.futo.voiceinput.shared.R
import org.futo.voiceinput.shared.types.MagnitudeState

data class MicrophoneDeviceState(
    val bluetoothAvailable: Boolean,
    val bluetoothActive: Boolean,
    val bluetoothPreferredByUser: Boolean,
    val setBluetooth: (Boolean) -> Unit,
    val deviceName: String
)

/** Says what voice typing is doing, over the keys. Two lines, as the longest messages need them. */
@Composable
fun RowScope.VoiceStatus(text: String, onClick: () -> Unit) {
    Box(
        Modifier
            .weight(1.0f)
            .fillMaxHeight()
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            lineHeight = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun listeningText(state: MagnitudeState, device: MicrophoneDeviceState): String {
    val micName = when {
        device.bluetoothActive -> stringResource(R.string.using_bluetooth_mic, device.deviceName)
        device.bluetoothAvailable || device.bluetoothPreferredByUser ->
            stringResource(R.string.using_built_in_mic, device.deviceName)
        else -> null
    }
    val showMicName = remember { mutableStateOf(false) }
    LaunchedEffect(micName) {
        showMicName.value = micName != null
        delay(2500L)
        showMicName.value = false
    }
    if (micName != null && showMicName.value) return micName

    return stringResource(when (state) {
        MagnitudeState.NOT_TALKED_YET -> R.string.try_saying_something
        MagnitudeState.MIC_MAY_BE_BLOCKED -> R.string.no_audio_detected_is_your_microphone_blocked
        MagnitudeState.MIC_IN_USE -> R.string.microphone_in_use_by_another_app
        MagnitudeState.TALKING -> R.string.listening
    })
}

@Composable
internal fun BluetoothToggle(device: MicrophoneDeviceState) {
    Box(
        Modifier
            .width(42.dp)
            .fillMaxHeight()
            .clickable { device.setBluetooth(!device.bluetoothActive) }
            .clearAndSetSemantics {
                this.text = AnnotatedString("Use bluetooth mic")
                this.role = Role.Switch
                this.toggleableState = ToggleableState(device.bluetoothActive)
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.bluetooth),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = if (device.bluetoothActive) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface
        )
    }
}

/** As big as the action bar's mic button, which it stands in for. [onStop] is null once the mic is off. */
@Composable
internal fun MicButton(@DrawableRes icon: Int, magnitude: MutableFloatState, onStop: (() -> Unit)?) {
    val color = MaterialTheme.colorScheme.primary
    val level = animateValueChanges(magnitude.floatValue, 100)
    val listening = onStop != null
    Box(
        Modifier
            .width(42.dp)
            .fillMaxHeight()
            .drawBehind {
                if (listening) {
                    drawCircle(color.copy(alpha = 0.3f), radius = 16.dp.toPx() + 4.dp.toPx() * level)
                    drawCircle(color, radius = 16.dp.toPx())
                }
            }
            .clickable(enabled = listening) { onStop?.invoke() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = stringResource(R.string.stop_recording),
            modifier = Modifier.size(16.dp),
            tint = if (listening) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
