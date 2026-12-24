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


class PatchError(Exception):
    """Stock SDK text did not contain a required replacement anchor."""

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
                        recoveredFromInterruption = false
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

LISTENER_WITH_DEDUPE = """            addListener(object : Player.Listener {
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

HELPERS_ARMED_OLD = """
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

HELPERS_NEW = """
    private fun onRecordingConfigs(configs: List<AudioRecordingConfiguration>) { // LightFM-live-resume
        if (configs.isNotEmpty()) {
            if (hadPlayed && player.playWhenReady && player.mediaItemCount > 0 &&
                player.playbackState != Player.STATE_IDLE
            ) {
                resumeAfterRecording = true
                recoveredFromInterruption = false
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
                recoveredFromInterruption = false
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
    replacements = [
        ("imports", IMPORTS_OLD, IMPORTS_NEW),
        ("idle-handler fields", FIELDS_OLD, FIELDS_NEW),
        ("player listener", LISTENER_OLD, LISTENER_NEW),
        ("onCreate tail", ONCREATE_TAIL_OLD, ONCREATE_TAIL_NEW),
        ("onDestroy", ONDESTROY_OLD, ONDESTROY_NEW),
    ]
    helpers_anchor = "    private inner class SessionCallback : MediaSession.Callback {"
    missing = [name for name, old, _ in replacements if old not in text]
    if helpers_anchor not in text:
        missing.append("SessionCallback helpers")
    if missing:
        raise PatchError("missing anchors: " + ", ".join(missing))
    for _, old, new in replacements:
        text = text.replace(old, new, 1)
    if "private fun onRecordingConfigs" not in text:
        text = text.replace(helpers_anchor, HELPERS_FULL + helpers_anchor, 1)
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
    if LISTENER_WITH_DEDUPE in text:
        text = text.replace(LISTENER_WITH_DEDUPE, LISTENER_NEW, 1)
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
    if HELPERS_ARMED_OLD in text:
        text = text.replace(HELPERS_ARMED_OLD, HELPERS_NEW, 1)
    if HELPERS_OLD in text:
        text = text.replace(HELPERS_OLD, HELPERS_NEW, 1)
    if RESTART_OLD in text:
        text = text.replace(RESTART_OLD, RESTART_NEW, 1)
    return text


PLAYER_FIELD_OLD = """    private val _playWhenReady = MutableStateFlow(false)
    private val _playbackState = MutableStateFlow(LightPlaybackState.Idle)
"""

PLAYER_FIELD_NEW = """    private val _playWhenReady = MutableStateFlow(false)
    private val _playbackSuppressed = MutableStateFlow(false) // LightFM-live-resume
    private val _playbackState = MutableStateFlow(LightPlaybackState.Idle)
"""

PLAYER_API_OLD = """    val playWhenReady: StateFlow<Boolean> = _playWhenReady.asStateFlow()
    /** Whether the player is idle, buffering, ready, or past the end of its queue. */
    val playbackState: StateFlow<LightPlaybackState> = _playbackState.asStateFlow()
"""

PLAYER_API_NEW = """    val playWhenReady: StateFlow<Boolean> = _playWhenReady.asStateFlow()
    /** Transient audio-focus loss (dictation, nav). False for an explicit pause. */
    val playbackSuppressed: StateFlow<Boolean> = _playbackSuppressed.asStateFlow() // LightFM-live-resume
    /** Whether the player is idle, buffering, ready, or past the end of its queue. */
    val playbackState: StateFlow<LightPlaybackState> = _playbackState.asStateFlow()
"""

PLAYER_LISTENER_OLD = """            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                _playWhenReady.value = playWhenReady
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
"""

PLAYER_LISTENER_NEW = """            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                _playWhenReady.value = playWhenReady
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                _playbackSuppressed.value = playbackSuppressionReason ==
                    Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS // LightFM-live-resume
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
"""

PLAYER_INIT_OLD = """        _playWhenReady.value = state.playWhenReady
        _playbackState.value = state.playbackState
"""

PLAYER_INIT_NEW = """        _playWhenReady.value = state.playWhenReady
        _playbackSuppressed.value = connectedPlayer.playbackSuppressionReason ==
            Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS // LightFM-live-resume
        _playbackState.value = state.playbackState
"""


def patch_player(text: str) -> str:
    replacements = [
        ("playWhenReady field", PLAYER_FIELD_OLD, PLAYER_FIELD_NEW),
        ("playbackSuppressed API", PLAYER_API_OLD, PLAYER_API_NEW),
        ("suppression listener", PLAYER_LISTENER_OLD, PLAYER_LISTENER_NEW),
        ("suppression snapshot", PLAYER_INIT_OLD, PLAYER_INIT_NEW),
    ]
    missing = [name for name, old, _ in replacements if old not in text]
    if missing:
        raise PatchError("missing LightAudioPlayer anchors: " + ", ".join(missing))
    for _, old, new in replacements:
        text = text.replace(old, new, 1)
    return text


def player_complete(text: str) -> bool:
    return "val playbackSuppressed: StateFlow<Boolean>" in text and "onPlaybackSuppressionReasonChanged" in text


def apply_service(text: str) -> str:
    if MARKER in text:
        updated = patch_existing(text)
        if updated == text and patched_complete(updated):
            return text
        return updated
    return patch_stock(text)


def apply_player(text: str) -> str:
    if player_complete(text):
        return text
    if MARKER in text:
        raise PatchError("partial LightAudioPlayer live-resume patch")
    return patch_player(text)


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: patch-sdk-live-resume.py <sdk-root>", file=sys.stderr)
        return 2
    root = Path(sys.argv[1])
    service_path = root / "sdk/client/src/main/kotlin/com/thelightphone/sdk/audio/LightAudioService.kt"
    player_path = root / "sdk/client/src/main/kotlin/com/thelightphone/sdk/audio/LightAudioPlayer.kt"
    if not service_path.is_file():
        print(f"warn: {service_path} missing; skipping live-resume SDK patch")
        return 0
    if not player_path.is_file():
        print(f"error: {player_path} missing; live-resume needs LightAudioPlayer", file=sys.stderr)
        return 1
    service = service_path.read_text()
    player = player_path.read_text()
    original_service = service
    original_player = player
    try:
        service = apply_service(service)
        player = apply_player(player)
    except PatchError as exc:
        print(f"error: live-resume SDK patch did not apply ({exc})", file=sys.stderr)
        return 1
    if not patched_complete(service) or not player_complete(player):
        print("error: live-resume SDK patch did not apply", file=sys.stderr)
        return 1
    wrote = False
    if service != original_service:
        service_path.write_text(service)
        print("patched LightAudioService.kt")
        wrote = True
    if player != original_player:
        player_path.write_text(player)
        print("patched LightAudioPlayer.kt")
        wrote = True
    if not wrote:
        print("live-resume SDK patch already present")
    return 0


def patched_complete(text: str) -> bool:
    return (
        "import android.media.AudioManager" in text
        and "?.registerAudioRecordingCallback" in text
        and "player.playWhenReady" in text
        and "onPlaybackSuppressionReasonChanged" in text
        and "focusSuppressed = true\n                        recoveredFromInterruption = false" in text
        and "resumeAfterRecording = true\n                recoveredFromInterruption = false" in text
    )


if __name__ == "__main__":
    raise SystemExit(main())
