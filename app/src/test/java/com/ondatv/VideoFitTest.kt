package com.ondatv

import com.ondatv.ui.player.VideoFit
import com.ondatv.ui.player.VideoFitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Video fit setting's pure half.
 *
 * The numbers are the shapes this provider's catalogue actually carries:
 * scope content squashed into a 16:9 frame with a compensating sample aspect
 * ratio, which is what made playback fill the screen with the bars gone.
 */
class VideoFitTest {

    @Test
    fun `parses the stored values`() {
        assertEquals(VideoFitMode.STREAM, VideoFit.parse("stream"))
        assertEquals(VideoFitMode.SQUARE, VideoFit.parse("square"))
        assertEquals(VideoFitMode.FILL, VideoFit.parse("fill"))
    }

    @Test
    fun `falls back to square pixels on anything unrecognised`() {
        assertEquals(VideoFitMode.SQUARE, VideoFit.parse(null))
        assertEquals(VideoFitMode.SQUARE, VideoFit.parse(""))
        assertEquals(VideoFitMode.SQUARE, VideoFit.parse("zoom"))
    }

    @Test
    fun `square pixels take the raw geometry, bars included`() {
        // 3840x1608 with SAR 0.744 arrives as 2.39:1 once the SAR is ignored.
        val aspect = VideoFit.targetAspect(3840, 1608, VideoFitMode.SQUARE)
        assertEquals(2.3881f, aspect!!, 0.001f)
    }

    @Test
    fun `stream and fill leave the frame to Media3`() {
        assertNull(VideoFit.targetAspect(3840, 1608, VideoFitMode.STREAM))
        assertNull(VideoFit.targetAspect(3840, 1608, VideoFitMode.FILL))
    }

    @Test
    fun `no video size yet means no override`() {
        assertNull(VideoFit.targetAspect(0, 0, VideoFitMode.SQUARE))
        assertNull(VideoFit.targetAspect(1920, 0, VideoFitMode.SQUARE))
    }
}