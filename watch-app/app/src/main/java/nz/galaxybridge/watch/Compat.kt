package nz.galaxybridge.watch

import android.content.Context
import android.os.Build
import android.os.Vibrator
import android.os.VibratorManager

/** The watch's vibrator. VibratorManager only exists from Android 12; the app also runs on Wear OS 3 (Android 11). */
fun Context.vibrator(): Vibrator =
    if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
    else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
