package com.ondatv.ui.player

/**
 * How the player maps a stream's pixels onto the screen.
 *
 * Chosen in Settings and applied per playback; see [VideoFit] for what each
 * mode does and why [SQUARE] is the default.
 */
enum class VideoFitMode {
    /** Honour the stream's own geometry, sample aspect ratio included. */
    STREAM,

    /** Read the pixels as square, ignoring any sample aspect ratio. */
    SQUARE,

    /** Crop to fill the screen, losing whatever falls outside it. */
    FILL,
}

/** Pure logic behind the Video fit setting, kept out of the player for tests. */
object VideoFit {

    /** Parses the stored setting; anything unrecognised falls back to [VideoFitMode.SQUARE]. */
    fun parse(raw: String?): VideoFitMode = when (raw) {
        "stream" -> VideoFitMode.STREAM
        "fill" -> VideoFitMode.FILL
        else -> VideoFitMode.SQUARE
    }

    /**
     * The aspect the video frame should take, or null to leave Media3's own
     * sizing in charge.
     *
     * [SQUARE] is the mode that needs it: the frame takes the raw pixel
     * geometry, which letterboxes scope content that a panel pre-squashed to
     * 16:9 with a sample aspect ratio. [FILL] lets `RESIZE_MODE_ZOOM` do the
     * work, and [STREAM] is exactly what Media3 does by itself.
     */
    fun targetAspect(width: Int, height: Int, mode: VideoFitMode): Float? {
        if (height <= 0 || width <= 0) return null
        return when (mode) {
            VideoFitMode.SQUARE -> width.toFloat() / height
            else -> null
        }
    }
}