package com.makriq.iris.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.makriq.iris.protocol.node.NodeConnectionUri
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight zero-GMS QR code scanner using Android Camera2 + ZXing core.
 * Scans `iris://node?...` connection codes printed by `iris-node access add`.
 */
@Composable
fun QrScannerDialog(
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var cameraError by remember { mutableStateOf<String?>(null) }
    var invalidHint by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            val controller = remember {
                QrCameraController(
                    onCodeDetected = { raw ->
                        if (NodeConnectionUri.parse(raw) != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onScanned(raw)
                            true
                        } else {
                            invalidHint = true
                            false
                        }
                    },
                    onError = { msg -> cameraError = msg },
                )
            }

            DisposableEffect(Unit) {
                onDispose { controller.close() }
            }

            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { tv ->
                        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                controller.start(ctx, st)
                            }

                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                controller.close()
                                return true
                            }

                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Viewfinder frame overlay
            val accent = MaterialTheme.colorScheme.primary
            Canvas(modifier = Modifier.fillMaxSize()) {
                val frameSide = minOf(size.width, size.height) * 0.68f
                val left = (size.width - frameSide) / 2f
                val top = (size.height - frameSide) / 2f
                val corner = 26.dp.toPx()
                val stroke = 4.dp.toPx()

                // Soft dimmed border around scan area
                drawRect(Color.Black.copy(alpha = 0.52f), Offset.Zero, Size(size.width, top))
                drawRect(Color.Black.copy(alpha = 0.52f), Offset(0f, top + frameSide), Size(size.width, size.height - top - frameSide))
                drawRect(Color.Black.copy(alpha = 0.52f), Offset(0f, top), Size(left, frameSide))
                drawRect(Color.Black.copy(alpha = 0.52f), Offset(left + frameSide, top), Size(size.width - left - frameSide, frameSide))

                drawRoundRect(
                    color = accent,
                    topLeft = Offset(left, top),
                    size = Size(frameSide, frameSide),
                    cornerRadius = CornerRadius(corner, corner),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onDismiss,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.6f),
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Закрыть сканер")
                }
                Spacer(Modifier.size(12.dp))
                Text(
                    text = "Сканирование QR-кода",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color.Black.copy(alpha = 0.68f),
                ) {
                    Text(
                        text = when {
                            cameraError != null -> cameraError!!
                            invalidHint -> "Это не ссылка Iris Node. Отсканируйте QR из iris-node access add."
                            else -> "Наведите камеру на QR-код подключения из терминала Iris Node"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (cameraError != null || invalidHint) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            Color.White
                        },
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

private class QrCameraController(
    private val onCodeDetected: (String) -> Boolean,
    private val onError: (String) -> Unit,
) {
    private val delivered = AtomicBoolean(false)
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var lastDecodeMs = 0L

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }

    @SuppressLint("MissingPermission")
    fun start(context: Context, surfaceTexture: SurfaceTexture) {
        close()
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: run {
            onError("Камера недоступна")
            return
        }
        val camId = runCatching {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
        }.getOrNull() ?: run {
            onError("Камера не найдена")
            return
        }

        val bgThread = HandlerThread("IrisQrScanner").apply { start() }
        val bgHandler = Handler(bgThread.looper)
        thread = bgThread
        handler = bgHandler

        surfaceTexture.setDefaultBufferSize(1280, 720)
        val surface = Surface(surfaceTexture)
        previewSurface = surface

        val ir = ImageReader.newInstance(960, 720, ImageFormat.YUV_420_888, 2)
        imageReader = ir
        ir.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (delivered.get()) return@setOnImageAvailableListener
                val now = System.currentTimeMillis()
                if (now - lastDecodeMs < 140L) return@setOnImageAvailableListener
                lastDecodeMs = now

                val yPlane = img.planes[0]
                val buf = yPlane.buffer
                val yBytes = ByteArray(buf.remaining())
                buf.get(yBytes)
                val rowStride = yPlane.rowStride
                val w = img.width
                val h = img.height
                val packed = if (rowStride == w) {
                    yBytes
                } else {
                    ByteArray(w * h).also { dst ->
                        for (row in 0 until h) {
                            System.arraycopy(yBytes, row * rowStride, dst, row * w, w)
                        }
                    }
                }
                val source = PlanarYUVLuminanceSource(packed, w, h, 0, 0, w, h, false)
                val decoded = runCatching {
                    reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))?.text
                }.getOrNull()
                reader.reset()
                if (!decoded.isNullOrBlank()) {
                    if (onCodeDetected(decoded)) {
                        delivered.set(true)
                    }
                }
            } finally {
                img.close()
            }
        }, bgHandler)

        runCatching {
            manager.openCamera(
                camId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        runCatching {
                            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(surface)
                                addTarget(ir.surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(
                                listOf(surface, ir.surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(s: CameraCaptureSession) {
                                        session = s
                                        runCatching { s.setRepeatingRequest(req.build(), null, bgHandler) }
                                    }

                                    override fun onConfigureFailed(s: CameraCaptureSession) {
                                        onError("Не удалось запустить камеру")
                                    }
                                },
                                bgHandler,
                            )
                        }.onFailure { onError("Ошибка настройки камеры") }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        onError("Не удалось открыть камеру ($error)")
                    }
                },
                bgHandler,
            )
        }.onFailure {
            onError("Нет доступа к камере")
        }
    }

    fun close() {
        runCatching { session?.close() }
        session = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { previewSurface?.release() }
        previewSurface = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
    }
}
