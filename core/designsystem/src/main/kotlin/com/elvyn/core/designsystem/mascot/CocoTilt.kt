package com.elvyn.core.designsystem.mascot

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.first

/** Where Coco is turned to, from -1 to 1 each way. [now] is read only while drawing, so nothing is composed again. */
internal class CocoTilt {
    var now by mutableStateOf(Offset.Zero)
    var sensed by mutableStateOf(Offset.Zero)
    var dragged by mutableStateOf(Offset.Zero)

    val goal: Offset
        get() = (sensed + dragged).let { Offset(it.x.coerceIn(-1f, 1f), it.y.coerceIn(-1f, 1f)) }
}

/**
 * Follows the tilt of the phone while [active], and only while the app is in front. It reads the motion sensor twenty
 * times a second, which needs no permission. A phone without the sensor still has the finger.
 */
@Composable
internal fun rememberCocoTilt(active: Boolean): CocoTilt {
    val tilt = remember { CocoTilt() }
    val context = LocalContext.current
    val view = LocalView.current
    val inFront = LocalWindowInfo.current.isWindowFocused

    DisposableEffect(active && inFront, context, view) {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (!active || !inFront || sensor == null) {
            tilt.sensed = Offset.Zero
            return@DisposableEffect onDispose {}
        }
        val sense = TiltSense()
        val listener = object : SensorEventListener {
            private var last = 0L

            override fun onSensorChanged(event: SensorEvent) {
                val seconds = if (last == 0L) 0f else (event.timestamp - last) / 1e9f
                last = event.timestamp
                val (x, y) = event.values
                val z = event.values[2]
                val next = when (view.display?.rotation) {
                    Surface.ROTATION_90 -> sense.tilt(-y, x, z, seconds)
                    Surface.ROTATION_180 -> sense.tilt(-x, -y, z, seconds)
                    Surface.ROTATION_270 -> sense.tilt(y, -x, z, seconds)
                    else -> sense.tilt(x, y, z, seconds)
                }
                // A phone on a table trembles a little. That must not keep the screen drawing.
                if (!TiltSense.near(next, tilt.sensed, 0.02f)) tilt.sensed = next
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, sensor, READ_EVERY_MICROS)
        onDispose {
            sensors.unregisterListener(listener)
            tilt.sensed = Offset.Zero
        }
    }

    LaunchedEffect(active) {
        if (!active) {
            tilt.dragged = Offset.Zero
            tilt.now = Offset.Zero
            return@LaunchedEffect
        }
        while (true) {
            snapshotFlow { TiltSense.near(tilt.now, tilt.goal, 0.002f) }.first { !it }
            var last = withFrameNanos { it }
            while (!TiltSense.near(tilt.now, tilt.goal, 0.002f)) {
                withFrameNanos { time ->
                    tilt.now = TiltSense.follow(tilt.now, tilt.goal, (time - last) / 1e9f)
                    last = time
                }
            }
        }
    }
    return tilt
}

/** A finger on Coco turns the head too. It takes nothing away from the list below it, which still scrolls. */
internal fun Modifier.turnsWithFinger(tilt: CocoTilt, active: Boolean): Modifier = if (!active) this else pointerInput(tilt) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false).let { tilt.dragged = towards(it.position, size.width, size.height) }
        do {
            val event = awaitPointerEvent()
            val finger = event.changes.firstOrNull { it.pressed }
            if (finger != null) tilt.dragged = towards(finger.position, size.width, size.height)
        } while (finger != null)
        tilt.dragged = Offset.Zero
    }
}

private fun towards(at: Offset, width: Int, height: Int): Offset = Offset(
    (at.x / width.coerceAtLeast(1) * 2f - 1f).coerceIn(-1f, 1f),
    (at.y / height.coerceAtLeast(1) * 2f - 1f).coerceIn(-1f, 1f),
)

private const val READ_EVERY_MICROS = 50_000
