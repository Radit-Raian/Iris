package com.iris.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.SystemClock
import java.io.File
import java.util.concurrent.Executors

/** Appends one row every 5 seconds to metrics.csv for the project report. */
class Metrics(private val context: Context) {
    private val io = Executors.newSingleThreadExecutor()
    private var start = SystemClock.uptimeMillis()
    private var frames = 0
    private var runs = 0
    private var latencySum = 0L
    private var preprocessSum = 0L
    private var inferSum = 0L
    @Volatile var summary = "starting"
        private set

    fun detection(ms: Long, preprocessMs: Long = 0L, inferMs: Long = ms) {
        synchronized(this) {
            runs++
            latencySum += ms
            preprocessSum += preprocessMs
            inferSum += inferMs
        }
    }

    fun frame(mode: String) {
        frames++
        val now = SystemClock.uptimeMillis()
        val span = now - start
        if (span < 5000) return
        val fps = frames * 1000f / span
        val rate: Float
        val latency: Long
        val preprocess: Long
        val infer: Long
        synchronized(this) {
            rate = runs * 1000f / span
            latency = if (runs > 0) latencySum / runs else 0
            preprocess = if (runs > 0) preprocessSum / runs else 0
            infer = if (runs > 0) inferSum / runs else 0
            runs = 0; latencySum = 0; preprocessSum = 0; inferSum = 0
        }
        frames = 0; start = now
        summary = "AR %.0f FPS | AI %.1f/s | %d ms".format(fps, rate, latency)

        val timestamp = System.currentTimeMillis()
        io.execute {
            try {
                val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val state = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val temp = (state?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
                val net = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val online = net.getNetworkCapabilities(net.activeNetwork)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

                val file = File(context.getExternalFilesDir(null), "metrics.csv")
                if (!file.exists()) {
                    file.writeText("time_ms,mode,ar_fps,ai_per_s,latency_ms,preprocess_ms,infer_ms,battery_pct,temp_c,online\n")
                }
                file.appendText("$timestamp,$mode,$fps,$rate,$latency,$preprocess,$infer,$level,$temp,$online\n")
            } catch (_: Exception) {
            }
        }
    }

    fun close() {
        io.shutdown()
    }
}
