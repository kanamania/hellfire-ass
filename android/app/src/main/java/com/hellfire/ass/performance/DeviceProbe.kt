package com.hellfire.ass.performance

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.google.ai.edge.litertlm.Backend
import java.io.File

/** Reads device signals and the LiteRT backends this build can construct. Device speed is not claimed here. */
object DeviceProbe {
    fun signals(context: Context): DeviceSignals {
        val power = context.getSystemService(PowerManager::class.java)
        val activity = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also { activity.getMemoryInfo(it) }
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return DeviceSignals(
            thermal = power.currentThermalStatus,
            batteryPercent = percent,
            charging = plugged != 0,
            lowMemory = memory.lowMemory || activity.isLowRamDevice,
            memoryClassMb = activity.memoryClass,
            powerSave = power.isPowerSaveMode,
            foreground = false,
        )
    }

    /** Every backend the LiteRT-LM Backend class can construct. NPU additionally needs [BackendChoice.blocker] to be null. */
    fun litertBackends(): List<String> = listOf("CPU", "GPU", "NPU")

    fun backend(context: Context, name: String): Backend = when (name) {
        "GPU" -> Backend.GPU()
        "NPU" -> Backend.NPU(nativeLibraryDir = context.applicationInfo.nativeLibraryDir)
        else -> Backend.CPU()
    }

    fun fileKey(file: File): String = if (!file.isFile) "" else "${file.length()}:${file.lastModified()}"

    fun hardwareSummary(context: Context): List<Pair<String, String>> {
        val signals = runCatching { signals(context) }.getOrNull()
        return listOf(
            "CPU cores" to Runtime.getRuntime().availableProcessors().toString(),
            "ABI" to Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
            "Memory class" to "${signals?.memoryClassMb ?: "?"} MiB",
            "LiteRT backends in this build" to litertBackends().joinToString(),
            "SoC model" to (BackendChoice.deviceSoc() ?: "not reported"),
            "Language backend choice" to BackendChoice.choice(context),
            "NPU" to (BackendChoice.blocker(context)?.english ?: "usable by this build"),
            "NPU bundle" to (BackendChoice.installedBundleSoc(context)?.let { "$it (${BackendChoice.bundleFit(context) ?: "does not fit this phone"})" } ?: "none installed"),
            "GPU / NPU speed" to if (BenchmarkStore.load(context).second.isEmpty()) "NOT MEASURED until the owner runs the language backend benchmark" else "Measured by the owner: see the benchmark section",
            "whisper.cpp / ONNX / MediaPipe" to "CPU session reuse only; no accelerator switch",
        )
    }

    /** Current draw when the kernel exposes it. Many devices, including some OPPO builds, do not. */
    fun currentMicroamps(context: Context): Int? {
        val battery = context.getSystemService(BatteryManager::class.java)
        val current = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        return current.takeIf { it != Int.MIN_VALUE && it != 0 }
    }
}
