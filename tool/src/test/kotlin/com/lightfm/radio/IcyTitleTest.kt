package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IcyTitleTest {

    @Test
    fun blankIsMissing() {
        assertNull(displayIcyTitle(null))
        assertNull(displayIcyTitle(""))
        assertNull(displayIcyTitle("   "))
    }

    @Test
    fun plainTrackPassesThrough() {
        assertEquals("The Beatles - Help!", displayIcyTitle("The Beatles - Help!"))
    }

    @Test
    fun itunesTrackIdAloneIsDropped() {
        assertNull(displayIcyTitle("""iTunesTrackId="0""""))
        assertNull(displayIcyTitle("""itunesTrackId='0';"""))
    }

    @Test
    fun itunesFieldsAreStrippedOffARealTitle() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("""The Beatles - Help! iTunesTrackId="0""""),
        )
    }

    @Test
    fun shoutcastMetadataBlockUsesStreamTitle() {
        assertEquals(
            "Artist - Track",
            displayIcyTitle("StreamTitle='Artist - Track';StreamUrl='http://example/x';"),
        )
    }

    @Test
    fun tritonTextFieldWinsOverJunkKeys() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle(
                """text="The Beatles - Help!" song_spot="M" MediaBaseId="0" itunesTrackId="0"""",
            ),
        )
    }

    @Test
    fun artistAndTitleFieldsJoin() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("""artist="The Beatles" title="Help!" itunesTrackId="0""""),
        )
    }

    @Test
    fun nestedJunkInsideStreamTitleIsStillStripped() {
        assertEquals(
            "Song Name",
            displayIcyTitle("""StreamTitle='Song Name iTunesTrackId="0"';StreamUrl='';"""),
        )
        assertNull(displayIcyTitle("""StreamTitle='iTunesTrackId="0"';"""))
    }
}
