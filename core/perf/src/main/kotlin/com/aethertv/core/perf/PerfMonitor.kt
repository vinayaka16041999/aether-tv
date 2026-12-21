package com.aethertv.core.perf

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log

/** Lightweight startup and memory telemetry helper for real-device benchmarking. */
object PerfMonitor {
    private const val TAG = "AetherPerf"
    private val appInitMs = SystemClock.elapsedRealtime()
    @Volatile
    var firstHomeFrameMs: Long = -1L
        private set

    fun markFirstHomeFrame() {
        if (firstHomeFrameMs < 0L) {
            firstHomeFrameMs = SystemClock.elapsedRealtime() - appInitMs
            Log.i(TAG, "Cold start to first Home frame: ${firstHomeFrameMs}ms")
        }
    }

    data class MemorySnapshot(
        val totalPssMb: Float,
        val dalvikPssMb: Float,
        val nativePssMb: Float,
        val startupMs: Long
    )

    fun captureMemorySnapshot(): MemorySnapshot {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        return MemorySnapshot(
            totalPssMb = mi.totalPss / 1024f,
            dalvikPssMb = mi.dalvikPss / 1024f,
            nativePssMb = mi.nativePss / 1024f,
            startupMs = firstHomeFrameMs
        )
    }

    fun pid(): Int = Process.myPid()
}
