package com.example.handgamecontroller

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var swapHandsBtn: Button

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
            textSize = 16f
            setPadding(0, 0, 0, 32)
        }

        val cameraBtn = Button(this).apply {
            text = "1. منح إذن الكاميرا"
            setOnClickListener {
                requestPermission.launch(Manifest.permission.CAMERA)
            }
        }

        val accessibilityBtn = Button(this).apply {
            text = "2. فتح إعدادات إمكانية الوصول (HandTouchService)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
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
            setPadding(48, 160, 48, 48)
            addView(statusText)
            addView(cameraBtn)
            addView(accessibilityBtn)
            addView(swapHandsBtn)
        }

        setContentView(layout)
        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun getSwapText(swapped: Boolean): String {
        return if (swapped) {
            "تبديل اليدين: مفعّل (معكوس)"
        } else {
            "تبديل اليدين: متوقف (عادي)"
        }
    }

    private fun updateStatus() {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        val serviceEnabled = isAccessibilityServiceEnabled()

        statusText.text = buildString {
            appendLine("حالة الكاميرا: ${if (hasCamera) "ممنوحة ✅" else "غير ممنوحة ❌"}")
            append("حالة خدمة التحكم: ${if (serviceEnabled) "مفعّلة ✅" else "غير مفعّلة ❌"}")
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
