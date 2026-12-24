#!/usr/bin/env python3
"""Resume live radio after talk-to-text or other transient focus loss.

Speech usage pauses on dictation, but a live mount is dead by the time focus
returns. The detached service re-prepares the URL when the mic stops or when
Media3 clears TRANSIENT_AUDIO_FOCUS_LOSS (nav prompts keep playWhenReady true).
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
    private var focusSuppressed = false
    private var recoveredFromInterruption = false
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
                        focusSuppressed = false
                        resumeAfterRecording = false
                        recoveredFromInterruption = false
                    }
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady) resumeAfterRecording = false // LightFM-live-resume
                }
                override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                    val lost = playbackSuppressionReason ==
                        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    if (lost) {
                        focusSuppressed = true
                        return
                    }
                    if (!focusSuppressed || !hadPlayed || !player.playWhenReady) {
                        focusSuppressed = false
                        return
                    }
                    focusSuppressed = false
                    restartCurrentItem() // LightFM-live-resume
                }
            })
"""

LISTENER_WITH_READY = """            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    refreshIdleStop()
                    if (isPlaying) { // LightFM-live-resume
                        hadPlayed = true
                        liveRestarts = 0
                    }
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady) resumeAfterRecording = false // LightFM-live-resume
                }
            })
"""

LISTENER_MARKED_OLD = """            addListener(object : Player.Listener {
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
            ?.registerAudioRecordingCallback(recordingCallback, idleHandler) // LightFM-live-resume
    }
"""

ONCREATE_TAIL_MARKED_OLD = """        getSystemService(AudioManager::class.java)
            .registerAudioRecordingCallback(recordingCallback, idleHandler) // LightFM-live-resume
"""

ONCREATE_TAIL_MARKED_NEW = """        getSystemService(AudioManager::class.java)
            ?.registerAudioRecordingCallback(recordingCallback, idleHandler) // LightFM-live-resume
"""

ONDESTROY_OLD = """    override fun onDestroy() {
        idleHandler.removeCallbacks(idleStop)
        detachedSessionState.setHandleChangedListener(null)
"""

ONDESTROY_NEW = """    override fun onDestroy() {
        runCatching { // LightFM-live-resume
            getSystemService(AudioManager::class.java)
                ?.unregisterAudioRecordingCallback(recordingCallback)
        }
        idleHandler.removeCallbacks(idleStop)
        detachedSessionState.setHandleChangedListener(null)
"""

ONDESTROY_MARKED_OLD = """            getSystemService(AudioManager::class.java)
                .unregisterAudioRecordingCallback(recordingCallback)
"""

ONDESTROY_MARKED_NEW = """            getSystemService(AudioManager::class.java)
                ?.unregisterAudioRecordingCallback(recordingCallback)
"""

HELPERS_OLD = """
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
"""

HELPERS_NEW = """
    private fun onRecordingConfigs(configs: List<AudioRecordingConfiguration>) { // LightFM-live-resume
        if (configs.isNotEmpty()) {
            if (hadPlayed && player.playWhenReady && player.mediaItemCount > 0 &&
                player.playbackState != Player.STATE_IDLE
            ) {
                resumeAfterRecording = true
            }
            return
        }
        if (!resumeAfterRecording || !player.playWhenReady) {
            resumeAfterRecording = false
            return
        }
        resumeAfterRecording = false
        restartCurrentItem()
    }
"""

HELPERS_FULL = """
    private fun onRecordingConfigs(configs: List<AudioRecordingConfiguration>) { // LightFM-live-resume
        if (configs.isNotEmpty()) {
            if (hadPlayed && player.playWhenReady && player.mediaItemCount > 0 &&
                player.playbackState != Player.STATE_IDLE
            ) {
                resumeAfterRecording = true
            }
            return
        }
        if (!resumeAfterRecording || !player.playWhenReady) {
            resumeAfterRecording = false
            return
        }
        resumeAfterRecording = false
        restartCurrentItem()
    }

    private fun restartCurrentItem() { // LightFM-live-resume
        resumeAfterRecording = false
        focusSuppressed = false
        if (recoveredFromInterruption || player.mediaItemCount == 0 || liveRestarts >= 2) return
        if (player.isPlaying) return
        recoveredFromInterruption = true
        liveRestarts++
        val index = player.currentMediaItemIndex.coerceAtLeast(0)
        player.seekToDefaultPosition(index)
        player.prepare()
        player.play()
    }

"""


def patch_stock(text: str) -> str:
    text = text.replace(IMPORTS_OLD, IMPORTS_NEW, 1)
    text = text.replace(FIELDS_OLD, FIELDS_NEW, 1)
    text = text.replace(LISTENER_OLD, LISTENER_NEW, 1)
    text = text.replace(ONCREATE_TAIL_OLD, ONCREATE_TAIL_NEW, 1)
    text = text.replace(ONDESTROY_OLD, ONDESTROY_NEW, 1)
    if "private fun onRecordingConfigs" not in text:
        anchor = "    private inner class SessionCallback : MediaSession.Callback {"
        text = text.replace(anchor, HELPERS_FULL + anchor, 1)
    return text


FIELDS_MARKED_OLD = """    private var hadPlayed = false // LightFM-live-resume
    private var liveRestarts = 0
    private var resumeAfterRecording = false
"""

FIELDS_WITH_SUPPRESSION = """    private var hadPlayed = false // LightFM-live-resume
    private var liveRestarts = 0
    private var focusSuppressed = false
    private var resumeAfterRecording = false
"""

FIELDS_MARKED_NEW = """    private var hadPlayed = false // LightFM-live-resume
    private var liveRestarts = 0
    private var focusSuppressed = false
    private var recoveredFromInterruption = false
    private var resumeAfterRecording = false
"""

RESTART_OLD = """    private fun restartCurrentItem() { // LightFM-live-resume
        if (player.mediaItemCount == 0 || liveRestarts >= 2) return
        liveRestarts++
        val index = player.currentMediaItemIndex.coerceAtLeast(0)
        player.seekToDefaultPosition(index)
        player.prepare()
        player.play()
    }
"""

RESTART_NEW = """    private fun restartCurrentItem() { // LightFM-live-resume
        resumeAfterRecording = false
        focusSuppressed = false
        if (recoveredFromInterruption || player.mediaItemCount == 0 || liveRestarts >= 2) return
        if (player.isPlaying) return
        recoveredFromInterruption = true
        liveRestarts++
        val index = player.currentMediaItemIndex.coerceAtLeast(0)
        player.seekToDefaultPosition(index)
        player.prepare()
        player.play()
    }
"""

LISTENER_WITH_SUPPRESSION = """            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    refreshIdleStop()
                    if (isPlaying) { // LightFM-live-resume
                        hadPlayed = true
                        liveRestarts = 0
                        focusSuppressed = false
                    }
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady) resumeAfterRecording = false // LightFM-live-resume
                }
                override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                    val lost = playbackSuppressionReason ==
                        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    if (lost) {
                        focusSuppressed = true
                        return
                    }
                    if (!focusSuppressed || !hadPlayed || !player.playWhenReady) {
                        focusSuppressed = false
                        return
                    }
                    focusSuppressed = false
                    restartCurrentItem() // LightFM-live-resume
                }
            })
"""


def patch_existing(text: str) -> str:
    if FIELDS_WITH_SUPPRESSION in text:
        text = text.replace(FIELDS_WITH_SUPPRESSION, FIELDS_MARKED_NEW, 1)
    if FIELDS_MARKED_OLD in text:
        text = text.replace(FIELDS_MARKED_OLD, FIELDS_MARKED_NEW, 1)
    if LISTENER_WITH_SUPPRESSION in text:
        text = text.replace(LISTENER_WITH_SUPPRESSION, LISTENER_NEW, 1)
    if LISTENER_WITH_READY in text:
        text = text.replace(LISTENER_WITH_READY, LISTENER_NEW, 1)
    if LISTENER_MARKED_OLD in text:
        text = text.replace(LISTENER_MARKED_OLD, LISTENER_NEW, 1)
    if ONCREATE_TAIL_MARKED_OLD in text:
        text = text.replace(ONCREATE_TAIL_MARKED_OLD, ONCREATE_TAIL_MARKED_NEW, 1)
    if ONDESTROY_MARKED_OLD in text:
        text = text.replace(ONDESTROY_MARKED_OLD, ONDESTROY_MARKED_NEW, 1)
    if HELPERS_OLD in text:
        text = text.replace(HELPERS_OLD, HELPERS_NEW, 1)
    if RESTART_OLD in text:
        text = text.replace(RESTART_OLD, RESTART_NEW, 1)
    return text


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: patch-sdk-live-resume.py <sdk-root>", file=sys.stderr)
        return 2
    path = Path(sys.argv[1]) / "sdk/client/src/main/kotlin/com/thelightphone/sdk/audio/LightAudioService.kt"
    if not path.is_file():
        print(f"warn: {path} missing; skipping live-resume SDK patch")
        return 0
    text = path.read_text()
    original = text
    if MARKER in text:
        text = patch_existing(text)
        if text == original and "recoveredFromInterruption" in text and "?." in text:
            print("live-resume SDK patch already present")
            return 0
    else:
        text = patch_stock(text)
    if MARKER not in text or text == original:
        print("error: LightAudioService.kt live-resume patch did not apply", file=sys.stderr)
        return 1
    if "?.registerAudioRecordingCallback" not in text:
        print("error: LightAudioService.kt missing safe AudioManager register", file=sys.stderr)
        return 1
    if "player.playWhenReady" not in text:
        print("error: LightAudioService.kt missing playWhenReady resume guard", file=sys.stderr)
        return 1
    if "onPlaybackSuppressionReasonChanged" not in text:
        print("error: LightAudioService.kt missing suppression-restore resume", file=sys.stderr)
        return 1
    if "recoveredFromInterruption" not in text:
        print("error: LightAudioService.kt missing restart dedupe", file=sys.stderr)
        return 1
    path.write_text(text)
    print("patched LightAudioService.kt")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
