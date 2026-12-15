package com.vishal.max

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

class WakeWordEngine(
    private val context: Context,
    private val onWakeDetected: () -> Unit
) {

    @Volatile
    private var isRunning = false

    @Volatile
    private var isPaused = false

    private var workerThread: Thread? = null
    private var voskModel: Model? = null

    fun start() {
        if (isRunning) {
            isPaused = false
            return
        }
        isRunning = true
        isPaused = false

        workerThread = Thread {
            try {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    MaxService.lastDebugStatus.value = "Mic Permission missing"
                    isRunning = false
                    return@Thread
                }

                MaxService.lastDebugStatus.value = "Hey Siri model load ho raha hai..."
                val modelDir = ensureVoskModelReady()
                if (modelDir == null || !isRunning) {
                    MaxService.lastDebugStatus.value = "Wake model download failed - Net check karein"
                    isRunning = false
                    return@Thread
                }

                if (voskModel == null) {
                    voskModel = Model(modelDir.absolutePath)
                }

                val sampleRate = 16000
                val grammar = "[\"hey siri\", \"hei siri\", \"hey sri\", \"siri\", \"[unk]\"]"
                val recognizer = Recognizer(voskModel, sampleRate.toFloat(), grammar)

                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                var recorder: AudioRecord? = null
                val buffer = ShortArray(minBuf / 2)
                var lastTriggerTime = 0L

                MaxService.lastDebugStatus.value = "Instant Active: 'Hey Siri' sun raha hai"

                while (isRunning) {
                    if (isPaused) {
                        if (recorder != null) {
                            try {
                                recorder.stop()
                                recorder.release()
                            } catch (_: Exception) {
                            }
                            recorder = null
                        }
                        Thread.sleep(180L)
                        continue
                    }

                    if (recorder == null) {
                        try {
                            val ar = AudioRecord(
                                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                                sampleRate,
                                AudioFormat.CHANNEL_IN_MONO,
                                AudioFormat.ENCODING_PCM_16BIT,
                                minBuf * 2
                            )
                            if (ar.state == AudioRecord.STATE_INITIALIZED) {
                                ar.startRecording()
                                recorder = ar
                            } else {
                                ar.release()
                                Thread.sleep(500L)
                                continue
                            }
                        } catch (_: Exception) {
                            Thread.sleep(500L)
                            continue
                        }
                    }

                    val read = try {
                        recorder.read(buffer, 0, buffer.size)
                    } catch (_: Exception) {
                        -1
                    }

                    if (read > 0) {
                        val isFinal = recognizer.acceptWaveForm(buffer, read)
                        val jsonStr = if (isFinal) recognizer.result else recognizer.partialResult
                        val heard = extractText(jsonStr)

                        if (isWakePhrase(heard)) {
                            val now = System.currentTimeMillis()
                            if (now - lastTriggerTime > 2200L) {
                                lastTriggerTime = now
                                recognizer.reset()
                                isPaused = true
                                try {
                                    recorder.stop()
                                    recorder.release()
                                } catch (_: Exception) {
                                }
                                recorder = null
                                onWakeDetected()
                            }
                        }
                    } else {
                        Thread.sleep(40L)
                    }
                }

                try {
                    recorder?.stop()
                    recorder?.release()
                } catch (_: Exception) {
                }
                try {
                    recognizer.close()
                } catch (_: Exception) {
                }
            } catch (e: Exception) {
                MaxService.lastDebugStatus.value = "Wake Error: ${e.message}"
            } finally {
                isRunning = false
            }
        }.apply {
            name = "MaxWakeWordThread"
            isDaemon = true
            start()
        }
    }

    fun pause() {
        isPaused = true
    }

    fun resume() {
        if (!isRunning) {
            start()
        } else {
            isPaused = false
            MaxService.lastDebugStatus.value = "Instant Active: 'Hey Siri' sun raha hai"
        }
    }

    fun stop() {
        isRunning = false
        isPaused = false
        try {
            workerThread?.interrupt()
        } catch (_: Exception) {
        }
        workerThread = null
    }

    private fun extractText(jsonStr: String): String {
        return try {
            val obj = JSONObject(jsonStr)
            (obj.optString("text", "").ifEmpty { obj.optString("partial", "") })
                .lowercase()
                .trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun isWakePhrase(text: String): Boolean {
        if (text.isBlank()) return false
        return text.contains("hey siri") ||
            text.contains("hei siri") ||
            text.contains("hey sri") ||
            text.contains("a siri") ||
            text == "siri"
    }

    private fun ensureVoskModelReady(): File? {
        val targetDir = File(context.filesDir, "vosk-model-small-en-us-0.15")
        val checkFile = File(targetDir, "conf/mfcc.conf")
        if (checkFile.exists()) return targetDir

        // 1. Pehle check karein agar assets mein model pehle se maujood ho
        try {
            val assetList = context.assets.list("") ?: emptyArray()
            val modelAssetName = assetList.firstOrNull { it.startsWith("model") || it.startsWith("vosk") }
            if (modelAssetName != null) {
                copyAssetFolder(modelAssetName, targetDir)
                if (File(targetDir, "conf/mfcc.conf").exists()) return targetDir
            }
        } catch (_: Exception) {
        }

        // 2. Agar assets mein nahi hai, toh automatic internet se download aur unzip karein (~40MB)
        val zipFile = File(context.cacheDir, "vosk_small_en.zip")
        val downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"

        return try {
            MaxService.lastDebugStatus.value = "Downloading 'Hey Siri' voice engine (1 baar)..."
            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 60000
                instanceFollowRedirects = true
            }
            conn.connect()
            if (conn.responseCode !in 200..299) return null

            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(zipFile).use { output ->
                    val data = ByteArray(8192)
                    var count: Int
                    while (input.read(data).also { count = it } != -1) {
                        if (!isRunning) return null
                        output.write(data, 0, count)
                    }
                }
            }

            MaxService.lastDebugStatus.value = "Extracting 'Hey Siri' voice engine..."
            ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(context.filesDir, entry.name)
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            zis.copyTo(fos)
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            zipFile.delete()

            if (File(targetDir, "conf/mfcc.conf").exists()) targetDir else null
        } catch (_: Exception) {
            null
        }
    }

    private fun copyAssetFolder(assetPath: String, destDir: File) {
        val list = context.assets.list(assetPath) ?: return
        if (list.isEmpty()) {
            destDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                FileOutputStream(destDir).use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            destDir.mkdirs()
            for (child in list) {
                copyAssetFolder("$assetPath/$child", File(destDir, child))
            }
        }
    }
}
