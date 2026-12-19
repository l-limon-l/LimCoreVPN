package com.limcore.vpn

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window

/** Activity lifetime counters only. No frame history, network access or persistent storage. */
internal class FrameReport {
    private var worker: HandlerThread? = null
    private var count = 0L
    private var over32 = 0L
    private var over100 = 0L
    private var droppedSamples = 0L
    private var worst = 0L
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        record(metrics.getMetric(FrameMetrics.TOTAL_DURATION), dropped)
    }

    @Synchronized private fun record(ns: Long, dropped: Int) {
        droppedSamples += dropped
        if (ns < 0) return
        count++
        if (ns > 32_000_000) over32++
        if (ns > 100_000_000) over100++
        worst = maxOf(worst, ns)
    }

    fun start(window: Window) {
        val thread = HandlerThread("LimCore frames").apply { start() }
        worker = thread
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
    }

    fun stop(window: Window) {
        window.removeOnFrameMetricsAvailableListener(listener)
        worker?.quitSafely()
        worker = null
    }

    @Synchronized fun summary(servers: Int, subscriptions: Int): String {
        val runtime = Runtime.getRuntime()
        val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1048576
        return "LimCore ${BuildConfig.VERSION_NAME}, Android API ${android.os.Build.VERSION.SDK_INT}\n" +
            "frames=$count over32ms=$over32 over100ms=$over100 maxMs=${worst / 1_000_000} droppedSamples=$droppedSamples\n" +
            "servers=$servers subscriptions=$subscriptions javaHeapMiB=$heap"
    }
}
