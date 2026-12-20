package eu.kanade.presentation.more.settings.screen

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 原生 Camera2 + ZXing 离线全屏二维码扫描弹窗（不依赖 GMS，支持电脑屏幕亮/暗底二维码）。
 */
@Composable
internal fun MiennaQrScannerDialog(
    onDismiss: () -> Unit,
    onResult: (String) -> Unit,
) {
    val context = LocalContext.current
    val controller = remember(context) {
        QrCameraController(
            context = context,
            onCodeDetected = { text -> onResult(text) },
            onFatalError = { onDismiss() },
        )
    }

    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { tv ->
                        controller.attach(tv)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            ScannerReticleOverlay(
                accentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxSize(),
            )

            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.45f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(16.dp),
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(MR.strings.action_cancel),
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScannerReticleOverlay(
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "qr-scan-line")
    val lineProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "scan-line-y",
    )

    Canvas(
        modifier = modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
    ) {
        val boxSize = (size.minDimension * 0.66f).coerceIn(220.dp.toPx(), 320.dp.toPx())
        val left = (size.width - boxSize) / 2f
        val top = (size.height - boxSize) / 2f
        val cornerRadius = 20.dp.toPx()

        // 半透明压暗背景 + 镂空取景窗
        drawRect(color = Color.Black.copy(alpha = 0.56f))
        drawRoundRect(
            color = Color.Transparent,
            topLeft = Offset(left, top),
            size = androidx.compose.ui.geometry.Size(boxSize, boxSize),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
            blendMode = BlendMode.Clear,
        )

        // 细边框
        drawRoundRect(
            color = Color.White.copy(alpha = 0.35f),
            topLeft = Offset(left, top),
            size = androidx.compose.ui.geometry.Size(boxSize, boxSize),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
            style = Stroke(width = 1.5.dp.toPx()),
        )

        // 动态扫描线
        val inset = 16.dp.toPx()
        val y = top + inset + (boxSize - inset * 2f) * lineProgress
        drawLine(
            color = accentColor.copy(alpha = 0.9f),
            start = Offset(left + inset, y),
            end = Offset(left + boxSize - inset, y),
            strokeWidth = 2.5.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

private class QrCameraController(
    private val context: Context,
    private val onCodeDetected: (String) -> Unit,
    private val onFatalError: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val detected = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val lastDecodeAt = AtomicLong(0L)

    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var textureView: TextureView? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSize: Size = Size(1280, 720)
    private var sensorOrientation: Int = 90

    private val qrReader = QRCodeReader()
    private val decodeHints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
        put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
        put(DecodeHintType.TRY_HARDER, true)
    }

    fun attach(tv: TextureView) {
        textureView = tv
        val thread = HandlerThread("MiennaQrCamera").apply { start() }
        bgThread = thread
        bgHandler = Handler(thread.looper)

        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                openCamera(width, height)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                configureTransform(width, height)
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        if (tv.isAvailable) {
            openCamera(tv.width, tv.height)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(viewWidth: Int, viewHeight: Int) {
        if (released.get()) return
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            postError()
            return
        }

        val cameraId = selectBackCameraId(manager)
        if (cameraId == null) {
            postError()
            return
        }

        val chars = manager.getCameraCharacteristics(cameraId)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val previewChoices = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        val yuvChoices = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()

        previewSize = pickBestSize(previewChoices, targetWidth = 1280, targetHeight = 720)
        val decodeSize = pickBestSize(yuvChoices, targetWidth = 960, targetHeight = 720)

        configureTransform(viewWidth, viewHeight)

        imageReader = ImageReader.newInstance(decodeSize.width, decodeSize.height, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    if (detected.get() || released.get()) return@setOnImageAvailableListener
                    val now = System.currentTimeMillis()
                    if (now - lastDecodeAt.get() < 120L) return@setOnImageAvailableListener
                    lastDecodeAt.set(now)

                    val decoded = decodeYuvImage(image.width, image.height, image.planes[0])
                    if (decoded != null && detected.compareAndSet(false, true)) {
                        mainHandler.post {
                            if (!released.get()) {
                                onCodeDetected(decoded)
                            }
                        }
                    }
                } finally {
                    image.close()
                }
            }, bgHandler)
        }

        runCatching {
            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (released.get()) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        startPreview(camera)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        cameraDevice = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        cameraDevice = null
                        postError()
                    }
                },
                bgHandler,
            )
        }.onFailure { err ->
            logcat(LogPriority.WARN, err) { "打开相机扫码失败" }
            postError()
        }
    }

    @Suppress("DEPRECATION")
    private fun startPreview(camera: CameraDevice) {
        val tv = textureView ?: return
        val st = tv.surfaceTexture ?: return
        val reader = imageReader ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val previewSurface = Surface(st)
        val readerSurface = reader.surface

        val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(previewSurface)
            addTarget(readerSurface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }

        runCatching {
            camera.createCaptureSession(
                listOf(previewSurface, readerSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (released.get()) {
                            session.close()
                            return
                        }
                        captureSession = session
                        runCatching {
                            session.setRepeatingRequest(requestBuilder.build(), null, bgHandler)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        postError()
                    }
                },
                bgHandler,
            )
        }.onFailure { err ->
            logcat(LogPriority.WARN, err) { "配置相机预览会话失败" }
            postError()
        }
    }

    private fun decodeYuvImage(width: Int, height: Int, yPlane: android.media.Image.Plane): String? {
        val buffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val yBytes = ByteArray(width * height)
        if (rowStride == width) {
            buffer.get(yBytes)
        } else {
            val row = ByteArray(rowStride)
            for (r in 0 until height) {
                val remaining = buffer.remaining()
                if (remaining < width) break
                buffer.get(row, 0, minOf(rowStride, remaining))
                System.arraycopy(row, 0, yBytes, r * width, width)
            }
        }

        val source = PlanarYUVLuminanceSource(
            yBytes,
            width,
            height,
            0,
            0,
            width,
            height,
            false,
        )
        // 先正色解码，再反色兜底（适配暗色屏幕二维码）
        return tryDecode(source) ?: tryDecode(source.invert())
    }

    private fun tryDecode(source: com.google.zxing.LuminanceSource): String? {
        return try {
            qrReader.decode(BinaryBitmap(HybridBinarizer(source)), decodeHints).text
        } catch (_: Exception) {
            null
        } finally {
            qrReader.reset()
        }
    }

    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        val tv = textureView ?: return
        if (viewWidth <= 0 || viewHeight <= 0) return

        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        // 竖屏下相机传感器多为 90/270 度，按显示方向算真实宽高
        val swap = sensorOrientation == 90 || sensorOrientation == 270
        val contentW = (if (swap) previewSize.height else previewSize.width).toFloat()
        val contentH = (if (swap) previewSize.width else previewSize.height).toFloat()

        val scaleX = viewWidth / contentW
        val scaleY = viewHeight / contentH
        val scale = maxOf(scaleX, scaleY)
        val scaledW = contentW * scale
        val scaledH = contentH * scale

        matrix.setScale(scaledW / viewWidth, scaledH / viewHeight, viewRect.centerX(), viewRect.centerY())
        mainHandler.post { tv.setTransform(matrix) }
    }

    private fun selectBackCameraId(manager: CameraManager): String? {
        val ids = runCatching { manager.cameraIdList }.getOrNull() ?: return null
        return ids.firstOrNull { id ->
            val facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            facing == CameraCharacteristics.LENS_FACING_BACK
        } ?: ids.firstOrNull()
    }

    private fun pickBestSize(choices: List<Size>, targetWidth: Int, targetHeight: Int): Size {
        if (choices.isEmpty()) return Size(targetWidth, targetHeight)
        return choices.minByOrNull { size ->
            abs(size.width - targetWidth) + abs(size.height - targetHeight)
        } ?: choices.first()
    }

    private fun postError() {
        mainHandler.post {
            if (!released.get()) onFatalError()
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        bgThread?.quitSafely()
        bgThread = null
        bgHandler = null
        textureView = null
    }
}
