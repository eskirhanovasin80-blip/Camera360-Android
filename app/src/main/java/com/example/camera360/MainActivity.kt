package com.example.camera360

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.FrameLayout
import android.graphics.Color
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private lateinit var manager: CameraManager
    private lateinit var worker: Handler
    private lateinit var workerThread: HandlerThread
    private lateinit var status: TextView
    private lateinit var backPreview: TextureView
    private lateinit var frontPreview: TextureView

    private val devices = mutableMapOf<String, CameraDevice>()
    private val sessions = mutableListOf<CameraCaptureSession>()
    private var selectedPair: Pair<String, String>? = null
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = getSystemService(CAMERA_SERVICE) as CameraManager
        buildScreen()
        backPreview.surfaceTextureListener = previewListener
        frontPreview.surfaceTextureListener = previewListener

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 41)
        } else {
            updateStatus("Проверяю поддержку одновременной работы камер…")
        }
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(12, 12, 12, 12)
        }

        status = TextView(this).apply {
            text = "Camera 360 — проверка камер"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(8, 12, 8, 12)
        }
        root.addView(status, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        backPreview = TextureView(this)
        frontPreview = TextureView(this)

        root.addView(makePreviewBlock("ЗАДНЯЯ КАМЕРА", backPreview), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        root.addView(makePreviewBlock("ФРОНТАЛЬНАЯ КАМЕРА", frontPreview), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
    }

    private fun makePreviewBlock(label: String, preview: TextureView): FrameLayout {
        val frame = FrameLayout(this)
        val title = TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
            setPadding(10, 6, 10, 6)
        }
        frame.addView(preview, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        frame.addView(title, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        ))
        return frame
    }

    private val previewListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            tryStart()
        }
        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    }

    override fun onResume() {
        super.onResume()
        workerThread = HandlerThread("Camera360Thread").also { it.start() }
        worker = Handler(workerThread.looper)
        if (::backPreview.isInitialized &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            tryStart()
        }
    }

    override fun onPause() {
        closeCameras()
        if (::workerThread.isInitialized) {
            workerThread.quitSafely()
            workerThread.join()
        }
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 41 && grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            updateStatus("Разрешение получено. Проверяю камеры…")
            tryStart()
        } else {
            updateStatus("Нужно разрешить доступ к камере в настройках Android.")
        }
    }

    private fun tryStart() {
        if (started || !::worker.isInitialized) return
        if (!backPreview.isAvailable || !frontPreview.isAvailable) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) return

        val pair = findConcurrentFrontBackPair()
        if (pair == null) {
            updateStatus("Телефон не сообщил поддержку одновременной работы фронтальной и задней камер через Camera2. Две трансляции запустить не удалось.")
            return
        }

        selectedPair = pair
        started = true
        updateStatus("Поддержка найдена. Запускаю обе камеры…")
        openPreview(pair.first, backPreview)
        openPreview(pair.second, frontPreview)
    }

    private fun findConcurrentFrontBackPair(): Pair<String, String>? {
        return try {
            for (idSet in manager.concurrentCameraIds) {
                var backId: String? = null
                var frontId: String? = null
                for (id in idSet) {
                    val facing = manager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.LENS_FACING)
                    if (facing == CameraCharacteristics.LENS_FACING_BACK) backId = id
                    if (facing == CameraCharacteristics.LENS_FACING_FRONT) frontId = id
                }
                if (backId != null && frontId != null) return backId to frontId
            }
            null
        } catch (e: Exception) {
            updateStatus("Не удалось проверить возможности Camera2: ${e.message}")
            null
        }
    }

    private fun openPreview(cameraId: String, view: TextureView) {
        try {
            val texture = view.surfaceTexture ?: return
            val width = view.width.coerceAtLeast(640)
            val height = view.height.coerceAtLeast(480)
            texture.setDefaultBufferSize(width, height)
            val surface = Surface(texture)

            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    devices[cameraId] = camera
                    try {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        }
                        camera.createCaptureSession(
                            listOf(surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    sessions.add(session)
                                    try {
                                        session.setRepeatingRequest(request.build(), null, worker)
                                        if (devices.size == 2 && sessions.size == 2) {
                                            updateStatus("Обе камеры запущены одновременно. Это тест предпросмотра, не готовая 360°-склейка.")
                                        }
                                    } catch (e: Exception) {
                                        updateStatus("Ошибка запуска предпросмотра: ${e.message}")
                                    }
                                }
                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    updateStatus("Камера открылась, но Android не смог настроить видеопоток.")
                                }
                            },
                            worker
                        )
                    } catch (e: Exception) {
                        updateStatus("Ошибка настройки камеры: ${e.message}")
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    devices.remove(cameraId)
                    updateStatus("Одна из камер отключилась.")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    devices.remove(cameraId)
                    updateStatus("Android вернул ошибку камеры: $error. Возможно, устройство ограничивает параллельную работу.")
                }
            }, worker)
        } catch (e: SecurityException) {
            updateStatus("Нет разрешения на камеру.")
        } catch (e: Exception) {
            updateStatus("Не удалось открыть камеру: ${e.message}")
        }
    }

    private fun updateStatus(message: String) {
        runOnUiThread { if (::status.isInitialized) status.text = message }
    }

    private fun closeCameras() {
        started = false
        sessions.forEach { try { it.close() } catch (_: Exception) {} }
        sessions.clear()
        devices.values.forEach { try { it.close() } catch (_: Exception) {} }
        devices.clear()
    }
}
