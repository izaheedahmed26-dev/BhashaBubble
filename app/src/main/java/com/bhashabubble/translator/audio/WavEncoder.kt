package com.bhashabubble.translator.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

object WavEncoder {

    const val SAMPLE_RATE = 16_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16

    fun pcmToWav(pcmData: ShortArray, sampleCount: Int = pcmData.size): ByteArray {
        val safeCount = sampleCount.coerceIn(0, pcmData.size)
        val pcmByteSize = safeCount * 2
        val totalDataLen = pcmByteSize + 36
        val byteRate = SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8

        val out = ByteArrayOutputStream(44 + pcmByteSize)

        // RIFF header
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(intToLittleEndian(totalDataLen))
        out.write("WAVE".toByteArray(Charsets.US_ASCII))

        // fmt sub-chunk
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        out.write(intToLittleEndian(16)) // PCM subchunk size
        out.write(shortToLittleEndian(1)) // AudioFormat = 1 (PCM)
        out.write(shortToLittleEndian(CHANNELS.toShort()))
        out.write(intToLittleEndian(SAMPLE_RATE))
        out.write(intToLittleEndian(byteRate))
        out.write(shortToLittleEndian((CHANNELS * BITS_PER_SAMPLE / 8).toShort()))
        out.write(shortToLittleEndian(BITS_PER_SAMPLE.toShort()))

        // data sub-chunk
        out.write("data".toByteArray(Charsets.US_ASCII))
        out.write(intToLittleEndian(pcmByteSize))

        val pcmBytes = ByteArray(pcmByteSize)
        val buffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until safeCount) {
            buffer.putShort(pcmData[i])
        }
        out.write(pcmBytes)

        return out.toByteArray()
    }

    fun calculateRms(pcmData: ShortArray, sampleCount: Int): Double {
        if (sampleCount <= 0) return 0.0
        var sumSquares = 0.0
        for (i in 0 until sampleCount) {
            val sample = pcmData[i].toDouble()
            sumSquares += sample * sample
        }
        return sqrt(sumSquares / sampleCount)
    }

    fun isCompletelySilent(pcmData: ShortArray, sampleCount: Int): Boolean {
        for (i in 0 until sampleCount) {
            if (abs(pcmData[i].toInt()) > 2) return false
        }
        return true
    }

    private fun intToLittleEndian(value: Int): ByteArray {
        return byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte()
        )
    }

    private fun shortToLittleEndian(value: Short): ByteArray {
        val v = value.toInt()
        return byteArrayOf(
            (v and 0xFF).toByte(),
            ((v shr 8) and 0xFF).toByte()
        )
    }
}
