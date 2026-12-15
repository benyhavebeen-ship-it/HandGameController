package com.example.handgamecontroller

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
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
import kotlin.math.abs
import kotlin.math.hypot

class HandTouchService : AccessibilityService(), LifecycleOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private var handLandmarker: HandLandmarker? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    // إعدادات سريعة لتبديل اليدين إذا كانت الكاميرا الأمامية تعكس الاتجاه
    private val swapLeftRightHands = false

    // إحداثيات الشاشة (كنسب من العرض والارتفاع - عدّلها حسب أزرار لعبتك)
    private var joyCenterXRatio = 0.18f
    private var joyCenterYRatio = 0.75f
    private var joyMoveOffsetRatio = 0.10f

    private var scopeBtnXRatio = 0.88f
    private var scopeBtnYRatio = 0.30f

    private var enterVehicleBtnXRatio = 0.88f
    private var enterVehicleBtnYRatio = 0.50f

    private var weaponMenuXRatio = 0.50f
    private var weaponMenuYRatio = 0.50f

    private var attackBtnXRatio = 0.85f
    private var attackBtnYRatio = 0.72f

    private var cameraAreaXRatio = 0.72f
    private var cameraAreaYRatio = 0.45f

    // متغيرات لضبط سرعة الإرسال ومنع التكرار المزعج
    private var lastActionTime = 0L
    private var lastRightHandX: Float? = null
    private var lastRightHandY: Float? = null
    private var weaponSelectionActive = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        setupHandLandmarker()
        startCamera()
    }

    private fun setupHandLandmarker() {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath("hand_landmarker.task")
            .build()

        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(2)
            .setResultListener { result, _ ->
                val allLandmarks = result.landmarks()
                val allHandedness = result.handednesses()
                if (allLandmarks.isEmpty()) return@setResultListener

                var leftHand: List<NormalizedLandmark>? = null
                var rightHand: List<NormalizedLandmark>? = null

                for (i in allLandmarks.indices) {
                    val label = allHandedness.getOrNull(i)?.firstOrNull()?.categoryName() ?: ""
                    val isLeftLabel = label.equals("Left", ignoreCase = true)
                    val effectiveLeft = if (swapLeftRightHands) !isLeftLabel else isLeftLabel

                    if (effectiveLeft) {
                        leftHand = allLandmarks[i]
                    } else {
                        rightHand = allLandmarks[i]
                    }
                }

                // احتياطي إذا لم يظهر تصنيف اليد بوضوح
                if (leftHand == null && rightHand == null && allLandmarks.size == 1) {
                    val wristX = allLandmarks[0][0].x()
                    if (wristX < 0.5f) leftHand = allLandmarks[0] else rightHand = allLandmarks[0]
                }

                val now = System.currentTimeMillis()
                leftHand?.let { handleLeftHand(it, now) }
                rightHand?.let { handleRightHand(it, now) }
            }
            .build()

        handLandmarker = HandLandmarker.createFromOptions(this, options)
    }

    private fun handleLeftHand(lm: List<NormalizedLandmark>, now: Long) {
        val indexCurled = isFingerCurled(lm, tipIdx = 8, pipIdx = 6)
        val middleCurled = isFingerCurled(lm, tipIdx = 12, pipIdx = 10)
        val pinkyCurled = isFingerCurled(lm, tipIdx = 20, pipIdx = 18)

        val thumbTip = lm[4]
        val thumbIp = lm[3]
        val thumbMcp = lm[2]
        val thumbVerticalDiff = thumbTip.y() - thumbMcp.y()

        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()
        val cx = w * joyCenterXRatio
        val cy = h * joyCenterYRatio
        val offset = h * joyMoveOffsetRatio

        // 1. ثني الخنصر: إظهار قائمة الأسلحة وتفعيل اختيار السلاح باليد اليمنى
        if (pinkyCurled && !indexCurled && !middleCurled && now - lastActionTime > 500) {
            lastActionTime = now
            weaponSelectionActive = true
            mainHandler.post {
                performTouch(w * weaponMenuXRatio, h * weaponMenuYRatio)
            }
            return
        }

        // 2. ثني السبابة والوسطى معاً: دخول المركبة
        if (indexCurled && middleCurled && now - lastActionTime > 550) {
            lastActionTime = now
            mainHandler.post {
                performTouch(w * enterVehicleBtnXRatio, h * enterVehicleBtnYRatio)
            }
            return
        }

        // 3. ثني السبابة فقط: تشغيل السكوب
        if (indexCurled && !middleCurled && now - lastActionTime > 450) {
            lastActionTime = now
            mainHandler.post {
                performTouch(w * scopeBtnXRatio, h * scopeBtnYRatio)
            }
            return
        }

        // 4. حركة الإبهام: للأعلى للمشي للأمام، وللأسفل للتراجع
        val thumbExtended = abs(thumbTip.x() - thumbIp.x()) > 0.03f || abs(thumbTip.y() - thumbIp.y()) > 0.03f
        if (thumbExtended && now - lastActionTime > 140) {
            if (thumbVerticalDiff < -0.045f) {
                lastActionTime = now
                mainHandler.post {
                    performSwipe(cx, cy, cx, cy - offset, 150L)
                }
            } else if (thumbVerticalDiff > 0.045f) {
                lastActionTime = now
                mainHandler.post {
                    performSwipe(cx, cy, cx, cy + offset, 150L)
                }
            }
        }
    }

    private fun handleRightHand(lm: List<NormalizedLandmark>, now: Long) {
        val indexCurled = isFingerCurled(lm, tipIdx = 8, pipIdx = 6)
        val palm = lm[9] // مركز قريب من راحة اليد/الوسطى

        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()

        // إذا كانت قائمة الأسلحة مفعلة، تحريك اليد اليمنى يساعد في اختيار/تغيير السلاح
        if (weaponSelectionActive) {
            val targetX = (palm.x().coerceIn(0.15f, 0.85f)) * w
            val targetY = (palm.y().coerceIn(0.15f, 0.85f)) * h
            if (now - lastActionTime > 220) {
                lastActionTime = now
                mainHandler.post {
                    performTouch(targetX, targetY)
                }
            }
            // ثني السبابة في اليد اليمنى لتأكيد/إنهاء اختيار السلاح أو الهجوم
            if (indexCurled && now - lastActionTime > 400) {
                weaponSelectionActive = false
                lastActionTime = now
                mainHandler.post {
                    performTouch(w * attackBtnXRatio, h * attackBtnYRatio)
                }
            }
            return
        }

        // ثني السبابة في اليد اليمنى: هجوم / استخدام
        if (indexCurled && now - lastActionTime > 220) {
            lastActionTime = now
            mainHandler.post {
                performTouch(w * attackBtnXRatio, h * attackBtnYRatio)
            }
            return
        }

        // تحريك اليد اليمنى: تحريك الكاميرا/الشاشة
        val prevX = lastRightHandX
        val prevY = lastRightHandY
        lastRightHandX = palm.x()
        lastRightHandY = palm.y()

        if (prevX != null && prevY != null && now - lastActionTime > 110) {
            val dx = (palm.x() - prevX) * w * 1.4f
            val dy = (palm.y() - prevY) * h * 1.4f
            if (hypot(dx.toDouble(), dy.toDouble()) > 18.0) {
                lastActionTime = now
                val startX = w * cameraAreaXRatio
                val startY = h * cameraAreaYRatio
                val endX = (startX + dx).coerceIn(w * 0.5f, w * 0.96f)
                val endY = (startY + dy).coerceIn(h * 0.12f, h * 0.88f)
                mainHandler.post {
                    performSwipe(startX, startY, endX, endY, 120L)
                }
            }
        }
    }

    private fun isFingerCurled(lm: List<NormalizedLandmark>, tipIdx: Int, pipIdx: Int): Boolean {
        val wrist = lm[0]
        val tip = lm[tipIdx]
        val pip = lm[pipIdx]
        val tipDist = hypot((tip.x() - wrist.x()).toDouble(), (tip.y() - wrist.y()).toDouble())
        val pipDist = hypot((pip.x() - wrist.x()).toDouble(), (pip.y() - wrist.y()).toDouble())
        return tipDist < pipDist * 0.95
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val analysis = ImageAnalysis.Builder()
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

    private fun performTouch(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun performSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        cameraExecutor.shutdown()
        handLandmarker?.close()
    }
}
