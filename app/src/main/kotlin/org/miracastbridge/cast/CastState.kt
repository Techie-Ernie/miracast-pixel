package org.miracastbridge.cast

import org.miracastbridge.core.wfd.VideoPreference

sealed interface CastState {
    /** @param message why the last session ended, if the user should know. */
    data class Idle(val message: String?) : CastState
    data class Connecting(val receiverName: String, val step: Step) : CastState
    data class Casting(val receiverName: String, val format: String) : CastState

    enum class Step { REACHING_RECEIVER, WAITING_FOR_RECEIVER, NEGOTIATING }
}

enum class Quality(val preference: VideoPreference) {
    P1080_30(VideoPreference(1920, 1080, 30)),
    P1080_60(VideoPreference(1920, 1080, 60)),
    P720_30(VideoPreference(1280, 720, 30)),
    P720_60(VideoPreference(1280, 720, 60)),
}

data class CastOptions(val quality: Quality, val audio: Boolean)
