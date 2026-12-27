package de.nicola.sprechklart

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.annotation.TargetApi
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

@TargetApi(33)
class FloatingDictation : AccessibilityService() {
    companion object {
        internal var connected: FloatingDictation? = null
            private set
    }

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val windows by lazy { getSystemService(WindowManager::class.java) }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private var button: ImageButton? = null
    private var recording: Recording? = null
    private var processing = false
    private var generation = 0
    private var receiverRegistered = false

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                cancel()
                button?.visibility = View.INVISIBLE
            } else if (!keyguard.isKeyguardLocked) button?.visibility = View.VISIBLE
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = this
        if (!receiverRegistered) {
            registerReceiver(screen, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }, Context.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            // Invalidate pending audio even if an app reuses an editor.
            cancel()
        }
        override fun onFinishInput() { cancel() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { cancel() }

    internal fun showButton() {
        if (button != null) return
        val size = (52 * resources.displayMetrics.density).roundToInt()
        val params = WindowManager.LayoutParams(size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = windows.currentWindowMetrics.bounds.width() - size
            y = windows.currentWindowMetrics.bounds.height() / 3
        }
        val mic = ImageButton(this).apply {
            setPadding(size / 4, size / 4, size / 4, size / 4)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            elevation = 4 * resources.displayMetrics.density
            setOnClickListener {
                try { toggle() } catch (e: Exception) {
                    cancel()
                    inform(e.message ?: "Diktat konnte nicht gestartet werden.")
                }
            }
        }
        allowDragging(mic, params)
        windows.addView(mic, params)
        button = mic
        if (keyguard.isKeyguardLocked) mic.visibility = View.INVISIBLE
        paint()
    }

    private fun allowDragging(mic: ImageButton, params: WindowManager.LayoutParams) {
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var moved = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        mic.setOnTouchListener { _, event ->
            val dx = (event.rawX - downX).roundToInt()
            val dy = (event.rawY - downY).roundToInt()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    originX = params.x
                    originY = params.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved) {
                        val bounds = windows.currentWindowMetrics.bounds
                        params.x = (originX + dx).coerceIn(0, (bounds.width() - mic.width).coerceAtLeast(0))
                        params.y = (originY + dy).coerceIn(0, (bounds.height() - mic.height).coerceAtLeast(0))
                        windows.updateViewLayout(mic, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) mic.performClick()
            }
            true
        }
    }

    private fun paint() {
        val active = recording != null
        button?.apply {
            contentDescription = when {
                active -> "Diktat stoppen"
                processing -> "Sprechklar erkennt Text"
                else -> "Sprechklar Diktat starten"
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(when {
                    active -> Color.rgb(174, 45, 54)
                    processing -> Color.DKGRAY
                    else -> Color.rgb(24, 91, 94)
                })
            }
            setImageResource(when {
                active -> android.R.drawable.ic_media_pause
                processing -> android.R.drawable.ic_popup_sync
                else -> android.R.drawable.ic_btn_speak_now
            })
        }
    }

    private fun validEditor(): Boolean = !keyguard.isKeyguardLocked &&
        !FieldPolicy.isPassword(inputMethod?.currentInputEditorInfo?.inputType) &&
        inputMethod?.currentInputConnection != null

    private fun toggle() {
        if (processing) return
        if (!validEditor()) {
            cancel()
            inform("Bitte zuerst ein normales Textfeld antippen.")
            return
        }
        val active = recording
        if (active == null) {
            lateinit var next: Recording
            next = Recording { ui.post { if (recording === next) button?.performClick() } }
            next.start()
            recording = next
            paint()
            return
        }
        recording = null
        val samples = active.stop()
        val token = generation
        processing = true
        paint()
        worker.execute {
            try {
                val text = Engine.transcribe(applicationContext, samples)
                ui.post {
                    if (generation == token && validEditor() && button != null) {
                        if (text.isBlank()) inform("Keine Sprache erkannt.")
                        else inputMethod?.currentInputConnection?.commitText(text, 1, null)
                    }
                }
            } catch (e: Exception) {
                ui.post { if (generation == token) inform(e.message ?: "Spracherkennung fehlgeschlagen.") }
            } finally {
                samples.fill(0f)
                ui.post { processing = false; paint() }
            }
        }
    }

    private fun cancel() {
        generation++
        val active = recording
        recording = null
        try { active?.stop(discard = true) } catch (_: Exception) {}
        paint()
    }

    internal fun hideButton() {
        cancel()
        button?.let { windows.removeViewImmediate(it) }
        button = null
    }

    private fun inform(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        hideButton()
        if (connected === this) connected = null
        stopService(Intent(this, FloatingSession::class.java))
        if (receiverRegistered) unregisterReceiver(screen)
        worker.shutdown()
        super.onDestroy()
    }
}
