package com.deeper1deep.instantreplay.util

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.PowerManager

/** One-line description of device conditions that commonly end a screen capture, for the diagnostics log. */
object DeviceSnapshot {
    fun describe(c: Context): String = runCatching {
        val pm = c.getSystemService(PowerManager::class.java)
        val am = c.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val thermal = if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus.toString() else "n/a"
        val free = Environment.getDataDirectory().usableSpace / (1024 * 1024)
        "screenOn=${pm.isInteractive} powerSave=${pm.isPowerSaveMode} idle=${pm.isDeviceIdleMode} thermal=$thermal " +
            "lowMem=${mi.lowMemory} availMem=${mi.availMem / (1024 * 1024)}MB freeStorage=${free}MB"
    }.getOrElse { "snapshot unavailable" }
}
