package net.nateshome.thermal.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.nateshome.thermal.nativebridge.NativeThermalBridge
import net.nateshome.thermal.root.RootController
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MsxCameraController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var isBound = false
    private var activeLowLight = false
    private var rotatedYBuf = ByteArray(640 * 480)
    private var lastTorchLevel = 0f

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun updateState(
        lifecycleOwner: LifecycleOwner?,
        msxActive: Boolean,
        lowLightBoost: Boolean,
        torchLevel: Float,
        preferRootSoftTorch: Boolean
    ) {
        if (!msxActive || !hasCameraPermission() || lifecycleOwner == null) {
            unbind()
            applyTorch(torchLevel, preferRootSoftTorch)
            return
        }

        if (!isBound || activeLowLight != lowLightBoost) {
            activeLowLight = lowLightBoost
            bindAnalysis(lifecycleOwner, lowLightBoost, torchLevel, preferRootSoftTorch)
        } else {
            applyTorch(torchLevel, preferRootSoftTorch)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindAnalysis(
        lifecycleOwner: LifecycleOwner,
        lowLightBoost: Boolean,
        torchLevel: Float,
        preferRootSoftTorch: Boolean
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val resSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val builder = ImageAnalysis.Builder()
                    .setResolutionSelector(resSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)

                Camera2Interop.Extender(builder).apply {
                    if (lowLightBoost) {
                        setCaptureRequestOption(
                            CaptureRequest.NOISE_REDUCTION_MODE,
                            CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                        )
                        setCaptureRequestOption(
                            CaptureRequest.EDGE_MODE,
                            CaptureRequest.EDGE_MODE_HIGH_QUALITY
                        )
                    } else {
                        setCaptureRequestOption(
                            CaptureRequest.NOISE_REDUCTION_MODE,
                            CaptureRequest.NOISE_REDUCTION_MODE_FAST
                        )
                    }
                }

                val analysis = builder.build()
                analysis.setAnalyzer(executor) { image ->
                    processYPlane(image)
                    image.close()
                }

                val cam = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
                boundCamera = cam
                isBound = true

                // Apply exposure lift when Low-Light MSX Boost is toggled
                val expRange = cam.cameraInfo.exposureState.exposureCompensationRange
                val targetEv = if (lowLightBoost) (expRange.upper / 2).coerceAtLeast(0) else 0
                cam.cameraControl.setExposureCompensationIndex(targetEv)

                applyTorch(torchLevel, preferRootSoftTorch)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun processYPlane(image: ImageProxy) {
        if (!NativeThermalBridge.isLoaded) return
        val yPlane = image.planes.firstOrNull() ?: return
        val srcW = image.width
        val srcH = image.height
        val rot = image.imageInfo.rotationDegrees

        val dstW = if (rot == 90 || rot == 270) srcH else srcW
        val dstH = if (rot == 90 || rot == 270) srcW else srcH
        val needed = dstW * dstH
        if (rotatedYBuf.size < needed) {
            rotatedYBuf = ByteArray(needed)
        }

        val buf = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride

        for (y in 0 until srcH) {
            val rowBase = y * rowStride
            for (x in 0 until srcW) {
                val lum = buf.get(rowBase + x * pixelStride)
                val (dx, dy) = when (rot) {
                    90 -> (srcH - 1 - y) to x
                    180 -> (srcW - 1 - x) to (srcH - 1 - y)
                    270 -> y to (srcW - 1 - x)
                    else -> x to y
                }
                rotatedYBuf[dy * dstW + dx] = lum
            }
        }
        NativeThermalBridge.nativeSubmitVisibleLuma(rotatedYBuf, dstW, dstH)
    }

    private fun findRearCameraIdWithFlash(): String? {
        val cm = cameraManager ?: return null
        return runCatching {
            cm.cameraIdList.firstOrNull { id ->
                val ch = cm.getCameraCharacteristics(id)
                val facing = ch.get(CameraCharacteristics.LENS_FACING)
                val hasFlash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                facing == CameraCharacteristics.LENS_FACING_BACK && hasFlash
            }
        }.getOrNull()
    }

    fun applyTorch(level01: Float, preferRootSoftTorch: Boolean) {
        val clamped = level01.coerceIn(0f, 1f)
        lastTorchLevel = clamped
        val cam = boundCamera

        if (clamped <= 0.005f) {
            cam?.cameraControl?.enableTorch(false)
            runCatching {
                findRearCameraIdWithFlash()?.let { cameraManager?.setTorchMode(it, false) }
            }
            if (preferRootSoftTorch) {
                scope.launch(Dispatchers.IO) { RootController.setRootSoftTorch(0f) }
            }
            return
        }

        if (preferRootSoftTorch) {
            scope.launch(Dispatchers.IO) {
                val rootOk = RootController.setRootSoftTorch(clamped)
                if (!rootOk) {
                    applyStandardTorch(cam, clamped)
                }
            }
        } else {
            applyStandardTorch(cam, clamped)
        }
    }

    private fun applyStandardTorch(cam: Camera?, level01: Float) {
        if (cam != null) {
            cam.cameraControl.enableTorch(true)
            return
        }
        val cm = cameraManager ?: return
        val id = findRearCameraIdWithFlash() ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val ch = cm.getCameraCharacteristics(id)
                val maxLvl = ch.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
                if (maxLvl > 1) {
                    val step = (level01 * maxLvl).roundToInt().coerceIn(1, maxLvl)
                    cm.turnOnTorchWithStrengthLevel(id, step)
                    return@runCatching
                }
            }
            cm.setTorchMode(id, true)
        }
    }

    fun unbind() {
        isBound = false
        boundCamera?.cameraControl?.enableTorch(false)
        boundCamera = null
        runCatching { cameraProvider?.unbindAll() }
    }

    fun release() {
        unbind()
        applyTorch(0f, preferRootSoftTorch = true)
        executor.shutdown()
    }
}
