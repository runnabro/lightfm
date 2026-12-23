#!/usr/bin/env python3
"""Resume live radio after talk-to-text: mic-stop + replay the current item.

Speech usage pauses on dictation, but a live mount is dead by the time focus
returns. The detached service sees the recording session end even while the
tool is in the background, then re-prepares the URL.
"""
from __future__ import annotations

import sys
from pathlib import Path

MARKER = "LightFM-live-resume"

IMPORTS_OLD = """import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
"""

IMPORTS_NEW = """import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper
"""

FIELDS_OLD = """    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleStop = Runnable { stopSelf() }
"""

FIELDS_NEW = """    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleStop = Runnable { stopSelf() }
    private var hadPlayed = false // LightFM-live-resume
    private var liveRestarts = 0
    private var resumeAfterRecording = false
    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            idleHandler.post { onRecordingConfigs(configs) }
        }
    }
"""

LISTENER_OLD = """            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    refreshIdleStop()
                }
            })
"""

LISTENER_NEW = """            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    refreshIdleStop()
                    if (isPlaying) { // LightFM-live-resume
                        hadPlayed = true
                        liveRestarts = 0
                    }
                }
            })
"""

ONCREATE_TAIL_OLD = """        detachedSessionState.setHandleChangedListener {
            idleHandler.post(::refreshIdleStop)
        }
        refreshIdleStop()
    }
"""

ONCREATE_TAIL_NEW = """        detachedSessionState.setHandleChangedListener {
            idleHandler.post(::refreshIdleStop)
        }
        refreshIdleStop()
        getSystemService(AudioManager::class.java)
            .registerAudioRecordingCallback(recordingCallback, idleHandler) // LightFM-live-resume
    }
"""

ONDESTROY_OLD = """    override fun onDestroy() {
        idleHandler.removeCallbacks(idleStop)
        detachedSessionState.setHandleChangedListener(null)
"""

ONDESTROY_NEW = """    override fun onDestroy() {
        runCatching { // LightFM-live-resume
            getSystemService(AudioManager::class.java)
                .unregisterAudioRecordingCallback(recordingCallback)
        }
        idleHandler.removeCallbacks(idleStop)
        detachedSessionState.setHandleChangedListener(null)
"""

HELPERS = """
    private fun onRecordingConfigs(configs: List<AudioRecordingConfiguration>) { // LightFM-live-resume
        if (configs.isNotEmpty()) {
            if (hadPlayed && player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE) {
                resumeAfterRecording = true
            }
            return
        }
        if (!resumeAfterRecording) return
        resumeAfterRecording = false
        restartCurrentItem()
    }

    private fun restartCurrentItem() { // LightFM-live-resume
        if (player.mediaItemCount == 0 || liveRestarts >= 2) return
        liveRestarts++
        val index = player.currentMediaItemIndex.coerceAtLeast(0)
        player.seekToDefaultPosition(index)
        player.prepare()
        player.play()
    }

"""


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: patch-sdk-live-resume.py <sdk-root>", file=sys.stderr)
        return 2
    path = Path(sys.argv[1]) / "sdk/client/src/main/kotlin/com/thelightphone/sdk/audio/LightAudioService.kt"
    if not path.is_file():
        print(f"warn: {path} missing; skipping live-resume SDK patch")
        return 0
    text = path.read_text()
    if MARKER in text and "onRecordingConfigs" in text:
        print("live-resume SDK patch already present")
        return 0
    original = text
    text = text.replace(IMPORTS_OLD, IMPORTS_NEW, 1)
    text = text.replace(FIELDS_OLD, FIELDS_NEW, 1)
    text = text.replace(LISTENER_OLD, LISTENER_NEW, 1)
    text = text.replace(ONCREATE_TAIL_OLD, ONCREATE_TAIL_NEW, 1)
    text = text.replace(ONDESTROY_OLD, ONDESTROY_NEW, 1)
    if "private fun onRecordingConfigs" not in text:
        anchor = "    private inner class SessionCallback : MediaSession.Callback {"
        if anchor not in text:
            print("error: LightAudioService.kt SessionCallback anchor missing", file=sys.stderr)
            return 1
        text = text.replace(anchor, HELPERS + anchor, 1)
    if MARKER not in text or original == text:
        print("error: LightAudioService.kt live-resume patch did not apply", file=sys.stderr)
        return 1
    path.write_text(text)
    print("patched LightAudioService.kt")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
