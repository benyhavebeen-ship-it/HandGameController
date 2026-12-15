package com.example.handgamecontroller

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var swapHandsBtn: Button
    private var overlayView: View? = null

    private val calibrationKeys = listOf(
        "joy" to "1/6: المس مكان عصا المشي (يسار)",
        "scope" to "2/6: المس مكان زر السكوب",
        "vehicle" to "3/6: المس مكان زر دخول السيارة",
        "weapon" to "4/6: المس مكان فتح قائمة الأسلحة",
        "attack" to "5/6: المس مكان زر الهجوم/الضرب",
        "cam" to "6/6: المس منتصف منطقة تحريك الكاميرا (يمين)"
    )

    private val requestPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        updateStatus()
        if (granted && !isAccessibilityServiceEnabled()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("hand_ctrl_prefs", Context.MODE_PRIVATE)
        var swapHands = prefs.getBoolean("swap_left_right_hands", false)

        statusText = TextView(this).apply {
            textSize = 15f
            setPadding(0, 0, 0, 28)
        }

        val cameraBtn = Button(this).apply {
            text = "1. منح إذن الكاميرا"
            setOnClickListener { requestPermission.launch(Manifest.permission.CAMERA) }
        }

        val accessibilityBtn = Button(this).apply {
            text = "2. فتح إعدادات إمكانية الوصول"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }

        val calibrateBtn = Button(this).apply {
            text = "3. معايرة الأزرار باللمس تلقائياً (6 لمسات)"
            setOnClickListener { startTouchCalibration() }
        }

        swapHandsBtn = Button(this).apply {
            text = getSwapText(swapHands)
            setOnClickListener {
                swapHands = !swapHands
                prefs.edit().putBoolean("swap_left_right_hands", swapHands).apply()
                text = getSwapText(swapHands)
            }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 140, 48, 48)
            addView(statusText)
            addView(cameraBtn)
            addView(accessibilityBtn)
            addView(calibrateBtn)
            addView(swapHandsBtn)
        }

        setContentView(layout)
        updateStatus()
    }

    private fun startTouchCalibration() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "فعّل الإذن (Display over other apps) أولاً", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            return
        }

        removeOverlay()
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val prefs = getSharedPreferences("hand_ctrl_prefs", Context.MODE_PRIVATE)
        var stepIndex = 0

        val prompt = TextView(this).apply {
            text = calibrationKeys[stepIndex].second
            textSize = 18f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#CC111111"))
            setPadding(32, 24, 32, 24)
            gravity = Gravity.CENTER
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#55000000"))
            addView(prompt)
        }

        container.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                val w = resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
                val h = resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(1f)
                val keyPrefix = calibrationKeys[stepIndex].first

                prefs.edit()
                    .putFloat("${keyPrefix}_x", (event.rawX / w).coerceIn(0.02f, 0.98f))
                    .putFloat("${keyPrefix}_y", (event.rawY / h).coerceIn(0.02f, 0.98f))
                    .apply()

                stepIndex++
                if (stepIndex < calibrationKeys.size) {
                    prompt.text = calibrationKeys[stepIndex].second
                } else {
                    removeOverlay()
                    Toast.makeText(this, "تم حفظ جميع الأزرار تلقائياً ✅", Toast.LENGTH_SHORT).show()
                    updateStatus()
                }
            }
            true
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        wm.addView(container, params)
        overlayView = container
    }

    private fun removeOverlay() {
        overlayView?.let {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            runCatching { wm.removeView(it) }
            overlayView = null
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    private fun getSwapText(swapped: Boolean): String =
        if (swapped) "تبديل اليدين: مفعّل (معكوس)" else "تبديل اليدين: متوقف (عادي)"

    private fun updateStatus() {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val serviceEnabled = isAccessibilityServiceEnabled()
        val overlayEnabled = Settings.canDrawOverlays(this)
        val p = getSharedPreferences("hand_ctrl_prefs", Context.MODE_PRIVATE)
        val calibrated = p.contains("joy_x") && p.contains("attack_x")

        statusText.text = buildString {
            appendLine("الكاميرا: ${if (hasCamera) "✅" else "❌"} | الخدمة: ${if (serviceEnabled) "✅" else "❌"}")
            appendLine("الإذن فوق التطبيقات: ${if (overlayEnabled) "✅" else "❌"}")
            append("معايرة الأزرار: ${if (calibrated) "محفوظة ✅" else "افتراضية (اضغط 3 للمعايرة)"}")
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val target = "$packageName/${HandTouchService::class.java.name}"
        return enabledServices.split(':').any { it.equals(target, ignoreCase = true) }
    }
}
