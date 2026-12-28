package com.limcore.vpn

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.AppTelemetry
import com.limcore.vpn.data.ThemeMode
import com.limcore.vpn.telemetry.Delivery
import com.limcore.vpn.telemetry.Scrubber
import java.io.File
import kotlin.system.exitProcess

/**
 * Shows why the app crashed, with the stack trace to copy or share. Runs in its own ":crash"
 * process (where [LimCoreApp] sets nothing up), so it opens even when the app fails on start.
 */
class CrashActivity : Activity() {
    private lateinit var submission: Submission

    override fun onRetainNonConfigurationInstance(): Any = submission

    override fun onDestroy() {
        submission.render = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyUp(keyCode, event)

    override fun attachBaseContext(newBase: Context) {
        // The crash process doesn't initialize the regular application singleton.
        super.attachBaseContext(runCatching {
            val settings = AppSettings(newBase)
            val context = newBase.withLanguageTag(settings.language.value.tag)
            val config = Configuration(context.resources.configuration)
            val night = when (settings.theme.value) {
                ThemeMode.DARK -> Configuration.UI_MODE_NIGHT_YES
                ThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
                ThemeMode.SYSTEM -> config.uiMode and Configuration.UI_MODE_NIGHT_MASK
            }
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            context.createConfigurationContext(config)
        }.getOrDefault(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The report was already written before starting this process. A large
        // stack trace must never travel through the activity's Intent.
        submission = lastNonConfigurationInstance as? Submission ?: Submission(
            runCatching { CrashReporter.file(this).readText() }.getOrDefault(""),
        )
        val report = submission.report
        val shareText = runCatching { Scrubber.scrub(report.take(64 * 1024)) }.getOrDefault("")
        // This screen also has to work when Compose or app initialization failed.
        val config = resources.configuration
        val dark = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
        val pad = dp(20)
        val ink = getColor(R.color.crash_text)
        val muted = getColor(R.color.crash_secondary)
        val paper = getColor(R.color.background)
        val panel = getColor(R.color.crash_panel)
        fun rounded(fill: Int) = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(16).toFloat()
        }
        fun button(label: Int, onClick: () -> Unit) = Button(this).apply {
            val primary = label == R.string.crash_close
            setText(label)
            isAllCaps = false
            textSize = 16f
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = 0f
            stateListAnimator = null
            setTextColor(if (primary) paper else ink)
            background = RippleDrawable(
                ColorStateList.valueOf(if (dark == primary) 0x28000000 else 0x28ffffff),
                rounded(if (primary) ink else panel), null,
            )
            isEnabled = primary || shareText.isNotBlank()
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        val copy = button(R.string.crash_copy) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LimCore crash", shareText))
            Toast.makeText(this, R.string.crash_copied, Toast.LENGTH_SHORT).show()
        }
        val share = button(R.string.crash_share) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText)
            startActivity(Intent.createChooser(send, null))
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (config.screenWidthDp >= 360 && config.fontScale <= 1.15f) {
                addView(LinearLayout(this@CrashActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        topMargin = dp(10)
                        marginEnd = dp(5)
                    })
                    addView(share, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        topMargin = dp(10)
                        marginStart = dp(5)
                    })
                })
            } else {
                addView(copy)
                addView(share)
            }
            if (BuildConfig.OFFICIAL) {
                val send = button(R.string.crash_send) { submission.start(applicationContext) }
                val status = TextView(this@CrashActivity).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    setTextColor(ink)
                    textSize = 15f
                    setPadding(0, pad / 2, 0, pad / 2)
                }
                addView(send)
                addView(status)
                submission.render = {
                    val result = submission.result
                    send.isEnabled = shareText.isNotBlank() && !submission.busy && (result == null || result == Delivery.FAILED)
                    send.setTextColor(if (send.isEnabled) ink else muted)
                    send.setText(when {
                        submission.busy -> R.string.crash_sending
                        result == Delivery.FAILED -> R.string.update_retry
                        else -> R.string.crash_send
                    })
                    status.visibility = if (result == null) View.GONE else View.VISIBLE
                    result?.let { status.setText(it.messageResource()) }
                }
                submission.render?.invoke()
            }
            addView(button(R.string.crash_close) { finishAndRemoveTask() })
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@CrashActivity).apply {
                setText(R.string.crash_title)
                setTextColor(ink)
                typeface = Typeface.DEFAULT_BOLD
                textSize = 23f
            })
            addView(TextView(this@CrashActivity).apply {
                setText(R.string.crash_hint)
                setTextColor(muted)
                textSize = 16f
                setPadding(0, dp(8), 0, dp(6))
            })
            addView(buttons)
            addView(TextView(this@CrashActivity).apply {
                text = shareText.ifBlank { getString(R.string.crash_no_report) }
                setTextColor(ink)
                typeface = Typeface.MONOSPACE
                textSize = 13f
                setTextIsSelectable(true)
                setLineSpacing(0f, 1.15f)
                setPadding(0, pad, 0, pad)
            })
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(body)
        })
    }

    // Retain the operation across a rotation, without retaining its old window or copying
    // the stack into savedInstanceState. All state changes and callbacks run on the UI thread.
    private class Submission(val report: String) {
        var render: (() -> Unit)? = null
        var busy = false
            private set
        var result: Delivery? = null
            private set

        fun start(context: Context) {
            if (busy || (result != null && result != Delivery.FAILED)) return
            busy = true
            result = null
            render?.invoke()
            Thread {
                val delivery = runCatching {
                    AppTelemetry(context, AppSettings(context)).reportCrash(report, userChose = true)
                }.getOrDefault(Delivery.FAILED)
                if (delivery == Delivery.SENT || delivery == Delivery.QUEUED) CrashReporter.clearPending(context, report)
                Handler(Looper.getMainLooper()).post {
                    busy = false
                    result = delivery
                    render?.invoke()
                }
            }.start()
        }
    }
}

internal fun Delivery.messageResource() = when (this) {
    Delivery.SENT -> R.string.crash_sent
    Delivery.QUEUED -> R.string.crash_queued
    Delivery.FAILED -> R.string.crash_failed
    Delivery.DISABLED -> R.string.logs_disabled
}

/** Catches crashes: the report goes to filesDir/crash.txt and [CrashActivity] shows it. */
object CrashReporter {

    fun file(context: Context) = File(context.filesDir, "crash.txt")

    /** A crash not yet sent or declined: offered on the next start (see LimCoreApp.handleCrash). */
    fun pending(context: Context) = File(context.filesDir, "crash-pending.txt")

    /** A later crash may have arrived while this one was being sent. */
    fun clearPending(context: Context, report: String) {
        val file = pending(context)
        runCatching { if (file.readText() == report) file.delete() }
    }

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
                    append(Scrubber.scrubCredentials(error.stackTraceToString()))
                }
                file(context).writeText(report)
                pending(context).writeText(report)
                context.startActivity(
                    Intent(context, CrashActivity::class.java)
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
