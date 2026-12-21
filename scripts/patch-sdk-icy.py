#!/usr/bin/env python3
"""Overlay LightFM ICY sanitizer onto a light-sdk clone (lock screen + streamMetadata)."""
from __future__ import annotations

import shutil
import sys
from pathlib import Path

MARKER = "LightFM-icy"

STREAM_METADATA_FN = '''internal fun Metadata.toLightStreamMetadata(): LightStreamMetadata? {
    for (i in length() - 1 downTo 0) {
        val icy = get(i) as? IcyInfo ?: continue
        if (icy.title != null || icy.url != null) {
            return LightStreamMetadata(title = icy.title, url = icy.url)
        }
    }
    return null
}
'''

STREAM_METADATA_FN_PATCHED = '''internal fun Metadata.toLightStreamMetadata(
    previous: LightStreamMetadata? = null,
): LightStreamMetadata? { // LightFM-icy
    var icyTitle: String? = null
    var icyUrl: String? = null
    var id3Artist: String? = null
    var id3Title: String? = null
    for (i in 0 until length()) {
        when (val entry = get(i)) {
            is IcyInfo -> {
                if (entry.title != null) icyTitle = entry.title
                if (entry.url != null) icyUrl = entry.url
            }
            is TextInformationFrame -> when (entry.id) {
                "TPE1" -> id3Artist = entry.values.firstOrNull()
                "TIT2" -> id3Title = entry.values.firstOrNull()
            }
        }
    }
    val url = icyUrl ?: previous?.url
    if (icyTitle == null && id3Title == null && url == null && id3Artist == null) return previous
    if (icyIsAd(icyTitle) || icyIsAd(id3Title)) {
        return LightStreamMetadata(title = "Advertisement", url = url)
    }
    val line = icyNowPlayingLine(icyTitle, id3Artist)
        ?: icyNowPlayingLine(id3Title, id3Artist)
    return LightStreamMetadata(title = line ?: previous?.title, url = url)
}
'''

GET_STATE_OLD = '''        val title = icyTitle.title.takeIf { trackedItem === item } ?: return state
        val artist = item.mediaMetadata.artist
        val base = state.currentMetadata
        if (base.title == title && base.artist == artist) return state

        val projected = base.buildUpon().setTitle(title).setArtist(artist).build()
'''

GET_STATE_KEEP = '''        val rawTitle = icyTitle.title.takeIf { trackedItem === item } ?: return state
        val timedArtist = state.currentMetadata.artist?.toString()
        val title = icyNowPlayingLine(rawTitle, timedArtist) ?: return state // LightFM-icy
        val base = state.currentMetadata
        if (base.title == title && base.artist.isNullOrEmpty()) return state

        val projected = base.buildUpon().setTitle(title).setArtist("").build()
'''

GET_STATE_NEW = '''        val rawTitle = icyTitle.title.takeIf { trackedItem === item } ?: return state
        val timedArtist = state.currentMetadata.artist?.toString()
        val title = when {
            icyIsAd(rawTitle) -> item.mediaMetadata.title?.toString().orEmpty()
            else -> icyNowPlayingLine(rawTitle, timedArtist) ?: return state
        } // LightFM-icy
        val base = state.currentMetadata
        if (base.title == title && (title.isEmpty() || base.artist.isNullOrEmpty())) return state

        val projected = base.buildUpon().setTitle(title).setArtist("").build()
'''

ON_METADATA_OLD = "        if (item != null) metadata.toLightStreamMetadata()?.let(::update)"
ON_METADATA_NEW = "        if (item != null) metadata.toLightStreamMetadata(value)?.let(::update) // LightFM-icy"


def main() -> int:
    if len(sys.argv) < 3:
        print("usage: patch-sdk-icy.py <sdk-root> <icy-now-playing.kt>", file=sys.stderr)
        return 2
    sdk = Path(sys.argv[1])
    src = Path(sys.argv[2])
    audio = sdk / "sdk/client/src/main/kotlin/com/thelightphone/sdk/audio"
    if not audio.is_dir():
        print(f"warn: {audio} missing; skipping ICY SDK patch")
        return 0
    dest = audio / "IcyNowPlaying.kt"
    shutil.copyfile(src, dest)
    print(f"copied {dest.name}")

    stream = audio / "StreamMetadata.kt"
    text = stream.read_text()
    if "import androidx.media3.extractor.metadata.id3.TextInformationFrame" not in text:
        text = text.replace(
            "import androidx.media3.extractor.metadata.icy.IcyInfo",
            "import androidx.media3.extractor.metadata.icy.IcyInfo\n"
            "import androidx.media3.extractor.metadata.id3.TextInformationFrame",
        )
    if STREAM_METADATA_FN in text:
        text = text.replace(STREAM_METADATA_FN, STREAM_METADATA_FN_PATCHED, 1)
    else:
        if "title = line ?: raw" in text:
            text = text.replace(
                "return LightStreamMetadata(title = line ?: raw, url = url)",
                "return LightStreamMetadata(title = line ?: previous?.title, url = url)",
                1,
            )
        STREAM_METADATA_KEEP = (
            "    val raw = icyTitle ?: id3Title ?: previous?.title\n"
            "    val url = icyUrl ?: previous?.url\n"
            "    if (raw == null && url == null && id3Artist == null) return null\n"
            "    val line = icyNowPlayingLine(raw, id3Artist)\n"
            "    return LightStreamMetadata(title = line ?: previous?.title, url = url)\n"
        )
        STREAM_METADATA_AD_NULL = (
            "        return LightStreamMetadata(title = null, url = url)\n"
        )
        STREAM_METADATA_AD_MARKER = (
            "        return LightStreamMetadata(title = \"Advertisement\", url = url)\n"
        )
        STREAM_METADATA_INCOMING_OLD = (
            "    val incoming = icyTitle ?: id3Title\n"
            "    val url = icyUrl ?: previous?.url\n"
            "    if (incoming == null && url == null && id3Artist == null) return previous\n"
            "    if (icyIsAd(incoming)) {\n"
            "        return LightStreamMetadata(title = \"Advertisement\", url = url)\n"
            "    }\n"
            "    val raw = incoming ?: previous?.title\n"
            "    if (raw == null && url == null && id3Artist == null) return null\n"
            "    val line = icyNowPlayingLine(raw, id3Artist)\n"
            "    return LightStreamMetadata(title = line ?: previous?.title, url = url)\n"
        )
        STREAM_METADATA_INCOMING = (
            "    val url = icyUrl ?: previous?.url\n"
            "    if (icyTitle == null && id3Title == null && url == null && id3Artist == null) return previous\n"
            "    if (icyIsAd(icyTitle) || icyIsAd(id3Title)) {\n"
            "        return LightStreamMetadata(title = \"Advertisement\", url = url)\n"
            "    }\n"
            "    val line = icyNowPlayingLine(icyTitle, id3Artist)\n"
            "        ?: icyNowPlayingLine(id3Title, id3Artist)\n"
            "    return LightStreamMetadata(title = line ?: previous?.title, url = url)\n"
        )
        if STREAM_METADATA_KEEP in text:
            text = text.replace(STREAM_METADATA_KEEP, STREAM_METADATA_INCOMING, 1)
        elif STREAM_METADATA_INCOMING_OLD in text:
            text = text.replace(STREAM_METADATA_INCOMING_OLD, STREAM_METADATA_INCOMING, 1)
        elif STREAM_METADATA_AD_NULL in text:
            text = text.replace(STREAM_METADATA_AD_NULL, STREAM_METADATA_AD_MARKER, 1)
        elif 'icyNowPlayingLine(id3Title, id3Artist)' not in text:
            print("error: StreamMetadata.kt toLightStreamMetadata() did not match", file=sys.stderr)
            return 1
    if 'title = "Advertisement"' not in text:
        print("error: StreamMetadata.kt ad marker missing after patch", file=sys.stderr)
        return 1
    if ON_METADATA_OLD in text:
        text = text.replace(ON_METADATA_OLD, ON_METADATA_NEW, 1)
    stream.write_text(text)
    print("patched StreamMetadata.kt")

    exo = audio / "SdkExoPlayer.kt"
    exo_text = exo.read_text()
    if GET_STATE_OLD in exo_text:
        exo_text = exo_text.replace(GET_STATE_OLD, GET_STATE_NEW, 1)
    elif "?: rawTitle // LightFM-icy" in exo_text:
        exo_text = exo_text.replace(
            "val title = icyNowPlayingLine(rawTitle, timedArtist) ?: rawTitle // LightFM-icy",
            "val title = icyNowPlayingLine(rawTitle, timedArtist) ?: return state // LightFM-icy",
            1,
        )
    if GET_STATE_KEEP in exo_text:
        exo_text = exo_text.replace(GET_STATE_KEEP, GET_STATE_NEW, 1)
    if GET_STATE_NEW not in exo_text:
        if MARKER not in exo_text:
            print("error: SdkExoPlayer.kt getState() did not match", file=sys.stderr)
            return 1
        print("error: SdkExoPlayer.kt ad getState branch missing after patch", file=sys.stderr)
        return 1
    exo.write_text(exo_text)
    print("patched SdkExoPlayer.kt")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
