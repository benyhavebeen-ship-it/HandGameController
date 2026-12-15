package com.example.handgamecontroller

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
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
import java.util.concurrent.Executors
import kotlin.math.hypot

class HandTouchService : AccessibilityService(), LifecycleOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private var handLandmarker: HandLandmarker? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val gestureThread = HandlerThread("GestureThread").apply { start() }
    private val gestureHandler = Handler(gestureThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    // إحداثيات الشاشة المعايرة من صور التخطيط واللعب
    private val joyCenterXRatio = 0.21f
    private val joyCenterYRatio = 0.73f
    private val joyMoveStepRatio = 0.11f

    private val scopeBtnXRatio = 0.75f
    private val scopeBtnYRatio = 0.21f

    private val enterVehicleBtnXRatio = 0.92f
    private val enterVehicleBtnYRatio = 0.45f

    private val weaponMenuXRatio = 0.06f
    private val weaponMenuYRatio = 0.51f

    private val attackBtnXRatio = 0.91f
    private val attackBtnYRatio = 0.65f

    private val cameraAreaXRatio = 0.65f
    private val cameraAreaYRatio = 0.50f

    private var lastMoveTime = 0L
    private var lastTapTime = 0L
    private var lastCameraTime = 0L
    private var lastWeaponSelectTime = 0L

    private var prevRightX: Float? = null
    private var prevRightY: Float? = null
    private var weaponSelectionActive = false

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
            .setMinHandDetectionConfidence(0.4f)
            .setMinHandPresenceConfidence(0.4f)
            .setMinTrackingConfidence(0.4f)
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
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()

        val cx = w * joyCenterXRatio
        val cy = h * joyCenterYRatio
        val step = h * joyMoveStepRatio

        val indexCurled = isFingerCurled(lm, 8, 6)
        val middleCurled = isFingerCurled(lm, 12, 10)
        val pinkyCurled = isFingerCurled(lm, 20, 18)

        // ثني الخنصر: إظهار قائمة الأسلحة
        if (pinkyCurled && !indexCurled && !middleCurled && now - lastTapTime > 380) {
            lastTapTime = now
            weaponSelectionActive = true
            postTap(w * weaponMenuXRatio, h * weaponMenuYRatio, 85L)
            return
        }

        // ثني السبابة والوسطى معاً: دخول السيارة
        if (indexCurled && middleCurled && now - lastTapTime > 420) {
            lastTapTime = now
            postTap(w * enterVehicleBtnXRatio, h * enterVehicleBtnYRatio, 85L)
            return
        }

        // ثني السبابة فقط: تشغيل السكوب
        if (indexCurled && !middleCurled && now - lastTapTime > 320) {
            lastTapTime = now
            postTap(w * scopeBtnXRatio, h * scopeBtnYRatio, 85L)
            return
        }

        // الإبهام: للأعلى للمشي للأمام، وللأسفل للتراجع
        val thumbTip = lm[4]
        val thumbMcp = lm[2]
        val diffY = thumbTip.y() - thumbMcp.y()

        if (now - lastMoveTime > 85) {
            if (diffY < -0.035f) {
                lastMoveTime = now
                postSwipe(cx, cy, cx, cy - step, 85L)
            } else if (diffY > 0.035f) {
                lastMoveTime = now
                postSwipe(cx, cy, cx, cy + step, 85L)
            }
        }
    }

    private fun handleRightHand(lm: List<NormalizedLandmark>, now: Long) {
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()

        val indexCurled = isFingerCurled(lm, 8, 6)
        val palm = lm[9]

        // اختيار وتغيير السلاح بعد فتح القائمة باليد اليسرى
        if (weaponSelectionActive) {
            val targetX = (palm.x().coerceIn(0.15f, 0.85f)) * w
            val targetY = (palm.y().coerceIn(0.15f, 0.85f)) * h
            if (now - lastWeaponSelectTime > 170) {
                lastWeaponSelectTime = now
                postTap(targetX, targetY, 75L)
            }
            if (indexCurled && now - lastTapTime > 300) {
                weaponSelectionActive = false
                lastTapTime = now
                postTap(w * attackBtnXRatio, h * attackBtnYRatio, 85L)
            }
            return
        }

        // ثني السبابة في اليد اليمنى: هجوم / إطلاق نار
        if (indexCurled && now - lastTapTime > 140) {
            lastTapTime = now
            postTap(w * attackBtnXRatio, h * attackBtnYRatio, 85L)
            return
        }

        // تحريك اليد اليمنى: تحريك الكاميرا / الشاشة
        val oldX = prevRightX
        val oldY = prevRightY
        prevRightX = palm.x()
        prevRightY = palm.y()

        if (oldX != null && oldY != null && now - lastCameraTime > 65) {
            val dx = (palm.x() - oldX) * w * 1.9f
            val dy = (palm.y() - oldY) * h * 1.9f
            if (hypot(dx.toDouble(), dy.toDouble()) > 10.0) {
                lastCameraTime = now
                val startX = w * cameraAreaXRatio
                val startY = h * cameraAreaYRatio
                val endX = (startX + dx).coerceIn(w * 0.45f, w * 0.96f)
                val endY = (startY + dy).coerceIn(h * 0.12f, h * 0.88f)
                postSwipe(startX, startY, endX, endY, 70L)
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
