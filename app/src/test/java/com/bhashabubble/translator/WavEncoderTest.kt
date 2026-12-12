package com.bhashabubble.translator

import com.bhashabubble.translator.audio.WavEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WavEncoderTest {

    @Test
    fun pcmToWavWritesValidRiffHeader() {
        val pcm = ShortArray(1600) { index -> ((index % 40) * 120).toShort() }
        val wav = WavEncoder.pcmToWav(pcm)

        assertEquals(44 + pcm.size * 2, wav.size)
        assertEquals("RIFF", String(wav.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(wav.copyOfRange(8, 12), Charsets.US_ASCII))
        assertEquals("data", String(wav.copyOfRange(36, 40), Charsets.US_ASCII))
    }

    @Test
    fun detectsDrmSilenceAndSpeechRms() {
        val silent = ShortArray(800) { 0 }
        val speech = ShortArray(800) { 1200 }

        assertTrue(WavEncoder.isCompletelySilent(silent, silent.size))
        assertFalse(WavEncoder.isCompletelySilent(speech, speech.size))
        assertTrue(WavEncoder.calculateRms(speech, speech.size) > 1000.0)
    }
}
