package com.vishal.max

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlin.math.abs

class WakeWordEngine(
    private val context: Context,
    private val onWakeDetected: () -> Unit
) {

    @Volatile
    private var model: Model? = null

    @Volatile
    private var shouldListenWake = false

    @Volatile
    private var wakeThread: Thread? = null

    @Volatile
    private var muteUntilMs = 0L

    private var lastTriggerMs = 0L

    fun start() {
        shouldListenWake = true
        if (model != null) {
            resumeWakeWord()
            return
        }
        MaxService.lastDebugStatus.value = "Vosk model load ho raha hai..."
        Thread {
            try {
                val modelDir = prepareOrDownloadVoskModel()
                if (modelDir != null) {
                    model = Model(modelDir.absolutePath)
                    if (shouldListenWake) {
                        resumeWakeWord()
                    }
                } else {
                    MaxService.lastDebugStatus.value = "Vosk download fail - internet check karein"
                }
            } catch (e: Exception) {
                MaxService.lastDebugStatus.value = "Vosk error: ${e.message}"
            }
        }.start()
    }

    private fun prepareOrDownloadVoskModel(): File? {
        val destDir = File(context.filesDir, "max_vosk_model")
        val checkAm = File(destDir, "am/final.mdl")
        if (checkAm.exists()) {
            ensureUuid(destDir)
            return destDir
        }

        val assetFolder = findModelInAssets("")
        if (assetFolder != null) {
            destDir.deleteRecursively()
            copyAssetFolder(assetFolder, destDir)
            if (File(destDir, "am/final.mdl").exists()) {
                ensureUuid(destDir)
                return destDir
            }
        }

        MaxService.lastDebugStatus.value = "Offline wake-word model download ho raha hai (1 baar)..."
        val zipFile = File(context.cacheDir, "vosk_en_in.zip")
        try {
            val url = URL("https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.inputStream.use { input ->
                FileOutputStream(zipFile).use { output ->
                    input.copyTo(output)
                }
            }

            destDir.deleteRecursively()
            destDir.mkdirs()

            ZipInputStream(zipFile.inputStream()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    val slashIdx = name.indexOf('/')
                    val relPath = if (slashIdx >= 0) name.substring(slashIdx + 1) else name
                    if (relPath.isNotEmpty()) {
                        val outFile = File(destDir, relPath)
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                zis.copyTo(fos)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            zipFile.delete()
        } catch (_: Exception) {
            zipFile.delete()
            return null
        }

        if (File(destDir, "am/final.mdl").exists()) {
            ensureUuid(destDir)
            return destDir
        }
        return null
    }

    private fun ensureUuid(dir: File) {
        val uuidFile = File(dir, "uuid")
        if (!uuidFile.exists()) {
            uuidFile.writeText("max-vosk-uuid-2026")
        }
    }

    private fun findModelInAssets(path: String): String? {
        val list = context.assets.list(path) ?: return null
        if (list.contains("am") && list.contains("conf")) {
            return path
        }
        for (child in list) {
            if (child == "images" || child == "webkit") continue
            val subPath = if (path.isEmpty()) child else "$path/$child"
            val found = findModelInAssets(subPath)
            if (found != null) return found
        }
        return null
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

    fun resumeWakeWord() {
        shouldListenWake = true
        // Max ke bolne ke baad 1.3s tak speaker echo ko ignore karega
        muteUntilMs = System.currentTimeMillis() + 1300L
        val m = model ?: return
        if (wakeThread?.isAlive == true) return

        val t = Thread {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufSize = maxOf(minBuf, 1024)

            while (shouldListenWake) {
                var recorder: AudioRecord? = null
                var recognizer: Recognizer? = null
                try {
                    recorder = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize
                    )
                    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                        recorder.release()
                        Thread.sleep(250L)
                        continue
                    }

                    // Sirf do-shabdon wale "Hey Siri" variants par lock taaki video audio se false trigger na ho
                    val grammar = "[\"hey siri\", \"hey sri\", \"hey sree\", \"he siri\", \"[unk]\"]"
                    recognizer = Recognizer(m, 16000.0f, grammar)
                    recorder.startRecording()
                    MaxService.lastDebugStatus.value = "Instant Active: 'Hey Siri' sun raha hai"

                    val buffer = ShortArray(bufSize / 2)
                    var resetCounter = 0

                    while (shouldListenWake) {
                        val read = recorder.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            if (System.currentTimeMillis() < muteUntilMs) {
                                continue
                            }
                            val accepted = recognizer.acceptWaveForm(buffer, read)
                            val jsonStr = if (accepted) recognizer.result else recognizer.partialResult
                            if (isHeySiriMatched(jsonStr)) {
                                val now = System.currentTimeMillis()
                                if (now - lastTriggerMs > 2200L) {
                                    lastTriggerMs = now
                                    shouldListenWake = false
                                    onWakeDetected()
                                    break
                                }
                            }
                            resetCounter++
                            if (resetCounter > 600) {
                                resetCounter = 0
                                recognizer.reset()
                            }
                        } else {
                            Thread.sleep(20L)
                        }
                    }
                } catch (_: Exception) {
                    try {
                        Thread.sleep(250L)
                    } catch (_: InterruptedException) {
                    }
                } finally {
                    try {
                        recorder?.stop()
                    } catch (_: Exception) {
                    }
                    try {
                        recorder?.release()
                    } catch (_: Exception) {
                    }
                    try {
                        recognizer?.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        t.name = "MaxWakeWordThread"
        t.isDaemon = true
        wakeThread = t
        t.start()
    }

    fun muteWhileSpeaking() {
        shouldListenWake = false
        try {
            wakeThread?.join(250L)
        } catch (_: Exception) {
        }
        wakeThread = null
    }

    fun stop() {
        muteWhileSpeaking()
        try {
            model?.close()
        } catch (_: Exception) {
        }
        model = null
    }

    private fun isHeySiriMatched(jsonText: String?): Boolean {
        if (jsonText.isNullOrBlank()) return false
        return try {
            val obj = JSONObject(jsonText)
            val said = (obj.optString("partial", "") + " " + obj.optString("text", ""))
                .lowercase()
                .trim()
            if (said.isEmpty()) return false
            said.contains("hey siri") ||
                said.contains("hey sri") ||
                said.contains("hey sree") ||
                said.contains("he siri")
        } catch (_: Exception) {
            false
        }
    }

    suspend fun recordCommandAudio(maxDurationMs: Long = 6500L): ByteArray? = withContext(Dispatchers.IO) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, 3200)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        } catch (_: Exception) {
            return@withContext null
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return@withContext null
        }

        val pcmOut = ByteArrayOutputStream()
        val buffer = ShortArray(bufSize / 2)
        var peakAmplitude = 0
        var heardSpeech = false
        var lastSpeechMs = System.currentTimeMillis()
        val startMs = System.currentTimeMillis()

        try {
            recorder.startRecording()
            while (System.currentTimeMillis() - startMs < maxDurationMs) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    var frameMax = 0
                    for (i in 0 until read) {
                        val v = abs(buffer[i].toInt())
                        if (v > frameMax) frameMax = v
                        if (v > peakAmplitude) peakAmplitude = v
                        pcmOut.write(buffer[i].toInt() and 0xFF)
                        pcmOut.write((buffer[i].toInt() shr 8) and 0xFF)
                    }
                    val now = System.currentTimeMillis()
                    if (frameMax > 430) {
                        heardSpeech = true
                        lastSpeechMs = now
                    } else if (heardSpeech && (now - lastSpeechMs) > 750L && (now - startMs) > 1050L) {
                        break
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                recorder.stop()
            } catch (_: Exception) {
            }
            recorder.release()
        }

        if (peakAmplitude < 250 || pcmOut.size() < 2400) {
            return@withContext null
        }
        return@withContext pcmToWav(pcmOut.toByteArray(), sampleRate)
    }

    private fun pcmToWav(pcmData: ByteArray, sampleRate: Int): ByteArray {
        val totalDataLen = pcmData.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)

        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(totalDataLen)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcmData.size)

        val out = ByteArray(44 + pcmData.size)
        System.arraycopy(header.array(), 0, out, 0, 44)
        System.arraycopy(pcmData, 0, out, 44, pcmData.size)
        return out
    }
}
