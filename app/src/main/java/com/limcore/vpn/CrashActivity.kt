package com.limcore.vpn

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.AppTelemetry
import java.io.File
import kotlin.system.exitProcess

/**
 * Shows why the app crashed, with the stack trace to copy or share. Runs in its own ":crash"
 * process (where [LimCoreApp] sets nothing up), so it opens even when the app fails on start.
 */
class CrashActivity : Activity() {

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyUp(keyCode, event)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val report = intent.getStringExtra(EXTRA_REPORT) ?: CrashReporter.file(this).takeIf { it.exists() }?.readText().orEmpty()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            setText(report)
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }
        fun button(label: Int, onClick: () -> Unit) = Button(this).apply {
            setText(label)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                button(R.string.crash_copy) {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LimCore crash", report))
                    Toast.makeText(this@CrashActivity, R.string.crash_copied, Toast.LENGTH_SHORT).show()
                },
            )
            addView(
                button(R.string.crash_share) {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                    startActivity(Intent.createChooser(send, null))
                },
            )
            addView(
                button(R.string.crash_send) {
                    isEnabled = false
                    val settings = AppSettings(this@CrashActivity)
                    Thread {
                        // Straight to the server: the core isn't running in this process.
                        AppTelemetry(this@CrashActivity, settings).reportCrash(report, userChose = true)
                        CrashReporter.pending(this@CrashActivity).delete()
                        runOnUiThread { Toast.makeText(this@CrashActivity, R.string.crash_sent, Toast.LENGTH_SHORT).show() }
                    }.start()
                },
            )
            addView(button(R.string.crash_close) { finishAndRemoveTask() })
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                setPadding(pad, pad, pad, pad)
                addView(TextView(this@CrashActivity).apply { setText(R.string.crash_title); textSize = 18f })
                addView(TextView(this@CrashActivity).apply { setText(R.string.crash_hint); setPadding(0, pad / 2, 0, pad / 2) })
                addView(ScrollView(this@CrashActivity).apply { addView(text) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                addView(buttons)
            },
        )
    }

    companion object {
        const val EXTRA_REPORT = "report"
    }
}

/** Catches crashes: the report goes to filesDir/crash.txt and [CrashActivity] shows it. */
object CrashReporter {

    fun file(context: Context) = File(context.filesDir, "crash.txt")

    /** A crash not yet sent or declined: offered on the next start (see LimCoreApp.handleCrash). */
    fun pending(context: Context) = File(context.filesDir, "crash-pending.txt")

    /** True in the ":crash" process, where the app itself must not start. */
    fun isCrashProcess(): Boolean = runCatching {
        File("/proc/self/cmdline").readText().trimEnd('\u0000').endsWith(":crash")
    }.getOrDefault(false)

    fun install(context: Context) {
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val report = buildString {
                    appendLine("LimCore ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.DISPLAY}")
                    appendLine("Thread: ${thread.name}")
                    appendLine()
                    append(error.stackTraceToString())
                }
                file(context).writeText(report)
                pending(context).writeText(report)
                context.startActivity(
                    Intent(context, CrashActivity::class.java)
                        .putExtra(CrashActivity.EXTRA_REPORT, report)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
            }
            // Not the system's handler: it reports the crash and can take the crash screen down too.
            // In the background (service, tile) the screen can't open; the report waits in crash.txt.
            Process.killProcess(Process.myPid())
            exitProcess(10)
        }
    }
}
