package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals

class PresetLabelTest {

    @Test
    fun callSignBeatsFrequency() {
        assertEquals("KQED", station(name = "88.5 KQED", frequency = 88.5, callSign = "KQED").presetLabel())
        assertEquals("WNYC", station(name = "WNYC-FM", frequency = 93.9, callSign = "WNYC-FM").presetLabel())
    }

    @Test
    fun firstWordIfThreeOrFourLetters() {
        assertEquals("BBC", station("BBC Radio 1").presetLabel())
        assertEquals("NHK", station("NHK 82.5FM").presetLabel())
        assertEquals("KQED", station("88.5 KQED").presetLabel())
    }

    @Test
    fun longerNamesTakeFourLetters() {
        assertEquals("Radi", station("Radio Eins").presetLabel())
        assertEquals("Flux", station("FluxFM").presetLabel())
        assertEquals("Capi", station("Capital FM").presetLabel())
    }

    @Test
    fun skipsTheAndFm() {
        assertEquals("Beat", station("The Beat").presetLabel())
        assertEquals("Cool", station("Cool FM").presetLabel())
    }

    @Test
    fun skipsMhzAfterFrequency() {
        assertEquals("Capi", station("95.8 MHz Capital FM").presetLabel())
        assertEquals("KQED", station("88.5MHz KQED").presetLabel())
    }

    @Test
    fun keepsAlphanumericBrands() {
        assertEquals("FM10", station("FM104").presetLabel())
        assertEquals("Q102", station("Q102").presetLabel())
        assertEquals("C103", station("C103 West").presetLabel())
    }

    @Test
    fun frequencyWhenNameHasNoLetters() {
        assertEquals("95.8", station(name = "95.8", frequency = 95.8).presetLabel())
    }

    @Test
    fun frequencyCaption() {
        assertEquals("88.5", station(name = "KQED", frequency = 88.5, callSign = "KQED").presetFrequencyLabel())
        assertEquals(null, station("BBC Radio 1").presetFrequencyLabel())
    }

    @Test
    fun emDashWhenEmpty() {
        assertEquals("—", station(name = "  ").presetLabel())
    }

    private fun station(
        name: String,
        frequency: Double? = null,
        callSign: String? = null,
    ) = Station("u", name, "https://x.example/live", frequency = frequency, callSign = callSign)
}
