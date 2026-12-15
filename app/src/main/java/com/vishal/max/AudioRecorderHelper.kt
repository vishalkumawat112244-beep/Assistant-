package com.vishal.max

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

@SuppressLint("MissingPermission")
fun recordSingleUtteranceWav(maxDurationMs: Long = 6500L): ByteArray? {
    val sampleRate = 16000
    val channelConfig = AudioFormat.CHANNEL_IN_MONO
    val audioFormat = AudioFormat.ENCODING_PCM_16BIT
    val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
    if (minBuf <= 0) return null

    val recorder = try {
        AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            channelConfig,
            audioFormat,
            minBuf * 2
        )
    } catch (_: Exception) {
        return null
    }

    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
        recorder.release()
        return null
    }

    val pcmStream = ByteArrayOutputStream()
    val buffer = ShortArray(minBuf / 2)
    var heardSpeech = false
    var silenceMs = 0L
    val startTime = System.currentTimeMillis()

    try {
        recorder.startRecording()
        while (System.currentTimeMillis() - startTime < maxDurationMs) {
            val readCount = recorder.read(buffer, 0, buffer.size)
            if (readCount <= 0) continue

            var sumSq = 0.0
            val byteBuf = ByteBuffer.allocate(readCount * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until readCount) {
                val s = buffer[i]
                sumSq += (s * s).toDouble()
                byteBuf.putShort(s)
            }
            pcmStream.write(byteBuf.array())

            val rms = sqrt(sumSq / readCount)
            val chunkMs = (readCount * 1000L) / sampleRate
            if (rms > 550.0) {
                heardSpeech = true
                silenceMs = 0L
            } else if (heardSpeech) {
                silenceMs += chunkMs
                if (silenceMs >= 1100L) break
            }
        }
    } catch (_: Exception) {
        return null
    } finally {
        try {
            recorder.stop()
        } catch (_: Exception) {
        }
        recorder.release()
    }

    val pcmBytes = pcmStream.toByteArray()
    if (!heardSpeech || pcmBytes.size < 3200) return null
    return wrapPcmAsWav(pcmBytes, sampleRate, 1, 16)
}

private fun wrapPcmAsWav(pcmData: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
    val totalDataLen = pcmData.size + 36
    val byteRate = sampleRate * channels * bitsPerSample / 8
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)

    header.put("RIFF".toByteArray(Charsets.US_ASCII))
    header.putInt(totalDataLen)
    header.put("WAVE".toByteArray(Charsets.US_ASCII))
    header.put("fmt ".toByteArray(Charsets.US_ASCII))
    header.putInt(16)
    header.putShort(1)
    header.putShort(channels.toShort())
    header.putInt(sampleRate)
    header.putInt(byteRate)
    header.putShort((channels * bitsPerSample / 8).toShort())
    header.putShort(bitsPerSample.toShort())
    header.put("data".toByteArray(Charsets.US_ASCII))
    header.putInt(pcmData.size)

    val out = ByteArray(44 + pcmData.size)
    System.arraycopy(header.array(), 0, out, 0, 44)
    System.arraycopy(pcmData, 0, out, 44, pcmData.size)
    return out
}
