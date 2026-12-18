package com.vishal.max

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream

object CameraHelper {

    @SuppressLint("MissingPermission")
    fun captureSilentPhoto(
        context: Context,
        useFrontCamera: Boolean = true,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onComplete(false, "Camera permission missing")
            return
        }

        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetFacing = if (useFrontCamera) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }

        val cameraId = try {
            cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == targetFacing
            } ?: cameraManager.cameraIdList.firstOrNull()
        } catch (e: Exception) {
            onComplete(false, "Camera not found: ${e.message}")
            return
        }

        if (cameraId == null) {
            onComplete(false, "No camera available")
            return
        }

        val handlerThread = HandlerThread("MaxSilentCamera").apply { start() }
        val handler = Handler(handlerThread.looper)

        val imageReader = ImageReader.newInstance(1280, 720, ImageFormat.JPEG, 1)
        var captured = false

        fun cleanup(device: CameraDevice?) {
            try {
                device?.close()
            } catch (_: Exception) {
            }
            try {
                imageReader.close()
            } catch (_: Exception) {
            }
            try {
                handlerThread.quitSafely()
            } catch (_: Exception) {
            }
        }

        var activeDevice: CameraDevice? = null

        imageReader.setOnImageAvailableListener({ reader ->
            if (captured) return@setOnImageAvailableListener
            captured = true
            val image = reader.acquireLatestImage()
            if (image != null) {
                try {
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    image.close()

                    val saved = saveImageToGallery(context, bytes)
                    cleanup(activeDevice)
                    onComplete(saved, if (saved) "Photo saved" else "Save failed")
                } catch (e: Exception) {
                    image.close()
                    cleanup(activeDevice)
                    onComplete(false, "Error: ${e.message}")
                }
            } else {
                cleanup(activeDevice)
                onComplete(false, "Empty image")
            }
        }, handler)

        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    activeDevice = camera
                    try {
                        val captureBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                            addTarget(imageReader.surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        }

                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            listOf(imageReader.surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    try {
                                        session.capture(captureBuilder.build(), null, handler)
                                    } catch (e: Exception) {
                                        cleanup(camera)
                                        onComplete(false, "Capture error: ${e.message}")
                                    }
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    cleanup(camera)
                                    onComplete(false, "Camera config failed")
                                }
                            },
                            handler
                        )
                    } catch (e: Exception) {
                        cleanup(camera)
                        onComplete(false, "Session error: ${e.message}")
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    cleanup(camera)
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    cleanup(camera)
                    onComplete(false, "Camera error: $error")
                }
            }, handler)
        } catch (e: Exception) {
            cleanup(activeDevice)
            onComplete(false, "Open error: ${e.message}")
        }
    }

    private fun saveImageToGallery(context: Context, bytes: ByteArray): Boolean {
        val filename = "HeyMax_${System.currentTimeMillis()}.jpg"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/HeyMax")
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                }
                true
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "HeyMax"
                )
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, filename)
                FileOutputStream(file).use { out ->
                    out.write(bytes)
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
