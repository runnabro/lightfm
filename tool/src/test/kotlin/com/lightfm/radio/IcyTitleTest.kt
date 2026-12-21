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
    fun unquotedArtistAndTitleJoin() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("""artist=The Beatles title=Help! itunesTrackId=0"""),
        )
    }

    @Test
    fun semicolonSeparatedUnquotedFieldsJoin() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("artist=The Beatles;title=Help!;itunesTrackId=0;"),
        )
    }

    @Test
    fun artistIsNotDuplicatedWhenTextAlreadyHasArtist() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("""artist="The Beatles" text="The Beatles - Help!""""),
        )
    }

    @Test
    fun songSpotADropsTheTitle() {
        assertEquals(true, isIcyAd("""text="Ford" artist="Spot" song_spot="A" itunesTrackId="0""""))
        assertNull(
            displayIcyTitle("""text="Ford" artist="Spot" song_spot="A" itunesTrackId="0""""),
        )
    }

    @Test
    fun songSpotMusicIsNotAnAd() {
        assertEquals(false, isIcyAd("""text="Help!" artist="The Beatles" song_spot="M""""))
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("""text="Help!" artist="The Beatles" song_spot="M""""),
        )
    }

    @Test
    fun spotBlockLabelIsAnAd() {
        assertEquals(true, isIcyAd("""text="Spot Block" song_spot="T""""))
        assertNull(displayIcyTitle("""text="Spot Block" song_spot="T""""))
        assertNull(displayIcyTitle("Advertisement"))
        assertEquals(true, isIcyAd("Advertisement"))
        assertEquals(false, isIcyAd("Addicted"))
    }

    @Test
    fun junkOnlyCueIsNotAnAd() {
        assertEquals(false, isIcyAd("""iTunesTrackId="0""""))
        assertNull(displayIcyTitle("""iTunesTrackId="0""""))
    }

    @Test
    fun shortArtistIsNotTreatedAsSubstringOfTheSong() {
        assertEquals(
            "Yes - Yesterday and Today",
            displayIcyTitle("Yesterday and Today", itemArtist = "Yes"),
        )
    }

    @Test
    fun artistFieldIsNotDroppedWhenTextIsOnlyTheSong() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle(
                """text="Help!" artist="The Beatles" song_spot="M" itunesTrackId="0"""",
            ),
        )
    }

    @Test
    fun queueItemArtistIsMergedWhenIcyTitleIsOnlyTheSong() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("Help!", itemArtist = "The Beatles"),
        )
    }

    @Test
    fun queueItemArtistIsNotDuplicated() {
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("The Beatles - Help!", itemArtist = "The Beatles"),
        )
    }

    @Test
    fun stationNameAsQueueArtistIsDropped() {
        val station = Station(uuid = "1", name = "Wild 94.9", url = "https://example/live")
        assertEquals(
            "Help!",
            displayIcyTitle("Help!", station, itemArtist = "Wild 94.9"),
        )
        assertNull(displayIcyTitle(null, station, itemArtist = "Wild 94.9"))
    }

    @Test
    fun nestedJunkInsideStreamTitleIsStillStripped() {
        assertEquals(
            "Song Name",
            displayIcyTitle("""StreamTitle='Song Name iTunesTrackId="0"';StreamUrl='';"""),
        )
        assertNull(displayIcyTitle("""StreamTitle='iTunesTrackId="0"';"""))
    }

    @Test
    fun stationNameAloneIsDropped() {
        val station = Station(uuid = "1", name = "Wild 94.9", url = "https://example/live")
        assertNull(displayIcyTitle("Wild 94.9", station))
        assertNull(displayIcyTitle("wild 94.9", station))
    }

    @Test
    fun callSignAloneIsDropped() {
        val station = Station(
            uuid = "1",
            name = "KQED",
            url = "https://example/live",
            callSign = "KQED",
        )
        assertNull(displayIcyTitle("KQED", station))
    }

    @Test
    fun stationPrefixIsStrippedOffARealTrack() {
        val station = Station(uuid = "1", name = "Wild 94.9", url = "https://example/live")
        assertEquals(
            "The Beatles - Help!",
            displayIcyTitle("Wild 94.9 - The Beatles - Help!", station),
        )
    }

    @Test
    fun realTrackThatIsNotTheStationPassesThrough() {
        val station = Station(uuid = "1", name = "Wild 94.9", url = "https://example/live")
        assertEquals("The Beatles - Help!", displayIcyTitle("The Beatles - Help!", station))
    }
}
