package com.example.handgamecontroller

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import android.util.Size
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

class HandTouchService : AccessibilityService(), LifecycleOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private var handLandmarker: HandLandmarker? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val gestureThread = HandlerThread("GestureDispatchThread").apply { start() }
    private val gestureHandler = Handler(gestureThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lastMoveTime = 0L
    private var lastTapTime = 0L
    private var lastCameraTime = 0L

    private var prevRightX: Float? = null
    private var prevRightY: Float? = null
    private var weaponMode = false
    private var lastWeaponTapTime = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        setupHandLandmarker()
        mainHandler.post { startCamera() }
    }

    private fun prefs() = getSharedPreferences("hand_ctrl_prefs", Context.MODE_PRIVATE)

    private fun setupHandLandmarker() {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath("hand_landmarker.task")
            .build()

        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.45f)
            .setMinHandPresenceConfidence(0.45f)
            .setMinTrackingConfidence(0.45f)
            .setResultListener { result, _ ->
                val allLandmarks = result.landmarks()
                if (allLandmarks.isEmpty()) {
                    prevRightX = null
                    prevRightY = null
                    return@setResultListener
                }

                val swapHands = prefs().getBoolean("swap_left_right_hands", false)
                val handednesses = result.handednesses()

                var leftHand: List<NormalizedLandmark>? = null
                var rightHand: List<NormalizedLandmark>? = null

                for (i in allLandmarks.indices) {
                    val cat = handednesses.getOrNull(i)?.firstOrNull()?.categoryName() ?: ""
                    val isLeft = cat.equals("Left", ignoreCase = true)
                    val effectiveLeft = if (swapHands) !isLeft else isLeft

                    if (effectiveLeft) leftHand = allLandmarks[i]
                    else rightHand = allLandmarks[i]
                }

                if (leftHand == null && rightHand == null && allLandmarks.size == 1) {
                    if (allLandmarks[0][0].x() < 0.5f) leftHand = allLandmarks[0]
                    else rightHand = allLandmarks[0]
                }

                val now = System.currentTimeMillis()
                leftHand?.let { handleLeftHand(it, now) }
                rightHand?.let { handleRightHand(it, now) } ?: run {
                    prevRightX = null
                    prevRightY = null
                }
            }
            .build()

        handLandmarker = HandLandmarker.createFromOptions(this, options)
    }

    private fun handleLeftHand(lm: List<NormalizedLandmark>, now: Long) {
        val p = prefs()
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()

        val joyX = p.getFloat("joy_x", 0.18f) * w
        val joyY = p.getFloat("joy_y", 0.75f) * h
        val joyStep = h * 0.11f

        val indexCurled = isFingerCurled(lm, 8, 6)
        val middleCurled = isFingerCurled(lm, 12, 10)
        val pinkyCurled = isFingerCurled(lm, 20, 18)

        // 1. ثني الخنصر: إظهار قائمة الأسلحة
        if (pinkyCurled && !indexCurled && !middleCurled && now - lastTapTime > 420) {
            lastTapTime = now
            weaponMode = true
            val wx = p.getFloat("weapon_x", 0.50f) * w
            val wy = p.getFloat("weapon_y", 0.50f) * h
            postTap(wx, wy, 90L)
            return
        }

        // 2. ثني السبابة والوسطى معاً: دخول السيارة
        if (indexCurled && middleCurled && now - lastTapTime > 450) {
            lastTapTime = now
            val vx = p.getFloat("vehicle_x", 0.88f) * w
            val vy = p.getFloat("vehicle_y", 0.50f) * h
            postTap(vx, vy, 90L)
            return
        }

        // 3. ثني السبابة فقط: تشغيل السكوب
        if (indexCurled && !middleCurled && now - lastTapTime > 350) {
            lastTapTime = now
            val sx = p.getFloat("scope_x", 0.88f) * w
            val sy = p.getFloat("scope_y", 0.30f) * h
            postTap(sx, sy, 90L)
            return
        }

        // 4. الإبهام: للأعلى للمشي للأمام، وللأسفل للتراجع
        val thumbTip = lm[4]
        val thumbMcp = lm[2]
        val diffY = thumbTip.y() - thumbMcp.y()

        if (now - lastMoveTime > 95) {
            if (diffY < -0.038f) {
                lastMoveTime = now
                postSwipe(joyX, joyY, joyX, joyY - joyStep, 95L)
            } else if (diffY > 0.038f) {
                lastMoveTime = now
                postSwipe(joyX, joyY, joyX, joyY + joyStep, 95L)
            }
        }
    }

    private fun handleRightHand(lm: List<NormalizedLandmark>, now: Long) {
        val p = prefs()
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()

        val indexCurled = isFingerCurled(lm, 8, 6)
        val palm = lm[9]

        // وضع اختيار السلاح بعد فتح القائمة باليد اليسرى
        if (weaponMode) {
            val targetX = (palm.x().coerceIn(0.15f, 0.85f)) * w
            val targetY = (palm.y().coerceIn(0.15f, 0.85f)) * h
            if (now - lastWeaponTapTime > 180) {
                lastWeaponTapTime = now
                postTap(targetX, targetY, 80L)
            }
            if (indexCurled && now - lastTapTime > 320) {
                weaponMode = false
                lastTapTime = now
                val ax = p.getFloat("attack_x", 0.85f) * w
                val ay = p.getFloat("attack_y", 0.72f) * h
                postTap(ax, ay, 95L)
            }
            return
        }

        // ثني السبابة في اليد اليمنى: هجوم / ضرب
        if (indexCurled && now - lastTapTime > 160) {
            lastTapTime = now
            val ax = p.getFloat("attack_x", 0.85f) * w
            val ay = p.getFloat("attack_y", 0.72f) * h
            postTap(ax, ay, 95L)
            return
        }

        // تحريك اليد اليمنى: تحريك الشاشة / الكاميرا بسرعة وسلاسة
        val oldX = prevRightX
        val oldY = prevRightY
        prevRightX = palm.x()
        prevRightY = palm.y()

        if (oldX != null && oldY != null && now - lastCameraTime > 75) {
            val dx = (palm.x() - oldX) * w * 1.8f
            val dy = (palm.y() - oldY) * h * 1.8f
            if (hypot(dx.toDouble(), dy.toDouble()) > 12.0) {
                lastCameraTime = now
                val camCenterX = p.getFloat("cam_x", 0.72f) * w
                val camCenterY = p.getFloat("cam_y", 0.45f) * h
                val endX = (camCenterX + dx).coerceIn(w * 0.45f, w * 0.96f)
                val endY = (camCenterY + dy).coerceIn(h * 0.10f, h * 0.90f)
                postSwipe(camCenterX, camCenterY, endX, endY, 80L)
            }
        }
    }

    private fun isFingerCurled(lm: List<NormalizedLandmark>, tipIdx: Int, pipIdx: Int): Boolean {
        val wrist = lm[0]
        val tip = lm[tipIdx]
        val pip = lm[pipIdx]
        val tipDist = hypot((tip.x() - wrist.x()).toDouble(), (tip.y() - wrist.y()).toDouble())
        val pipDist = hypot((pip.x() - wrist.x()).toDouble(), (pip.y() - wrist.y()).toDouble())
        return tipDist < pipDist * 0.96
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val resolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                )
                .build()

            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()

            analysis.setAnalyzer(cameraExecutor) { imageProxy: ImageProxy ->
                val bitmap = imageProxy.toBitmap()
                val mpImage = BitmapImageBuilder(bitmap).build()
                handLandmarker?.detectAsync(mpImage, System.currentTimeMillis())
                imageProxy.close()
            }

            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun postTap(x: Float, y: Float, durationMs: Long) {
        gestureHandler.post {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
    }

    private fun postSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
        gestureHandler.post {
            val path = Path().apply {
                moveTo(startX, startY)
                lineTo(endX, endY)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        cameraExecutor.shutdown()
        gestureThread.quitSafely()
        handLandmarker?.close()
    }
}
