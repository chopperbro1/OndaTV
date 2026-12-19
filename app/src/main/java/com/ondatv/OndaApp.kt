package com.ondatv

import android.app.Application
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder

class OndaApp : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    /**
     * The loader every `AsyncImage` uses.
     *
     * The catalogue carries SVG artwork — channel logos especially are often
     * vector files — and Coil's core decoders reject it, which shows as the
     * fallback letter on a card whose neighbours all have artwork. Registering
     * the SVG decoder here makes every image request in the app able to
     * render one, with no change at any call site.
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components { add(SvgDecoder.Factory()) }
            .build()
}

/** The dependency container, reachable from a Composable via `LocalContext`. */
val Context.ondaContainer: AppContainer
    get() = (applicationContext as OndaApp).container
