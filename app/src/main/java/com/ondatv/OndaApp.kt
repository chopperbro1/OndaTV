package com.ondatv

import android.app.Application
import android.content.Context
import android.net.Uri
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import coil.disk.DiskCache
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.ErrorResult
import coil.request.ImageResult
import com.ondatv.data.remote.CATALOG_USER_AGENT
import com.ondatv.data.remote.Http
import com.ondatv.data.repo.httpUrl
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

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
     *
     * Also:
     *  - images go through a client derived from [Http.media], with the same
     *    User-Agent as the catalogue: panels that block unknown clients block
     *    their logo URLs too, and Coil's own default client would be a second
     *    connection pool besides;
     *  - the caches are capped for a TV box with little RAM and storage,
     *    which a catalogue of thousands of posters would otherwise fill;
     *  - only `http`/`https` artwork is loaded. Artwork URLs come from the
     *    provider, and a `file:` or `content:` one must not read local data.
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient { imageHttpClient() }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(IMAGE_MEMORY_CACHE_BYTES)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(IMAGE_DISK_CACHE_BYTES)
                    .build()
            }
            .allowRgb565(true)
            .components {
                add(HttpOnlyImages)
                add(SvgDecoder.Factory())
            }
            .build()

    private fun imageHttpClient(): OkHttpClient =
        Http.media.newBuilder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("User-Agent", CATALOG_USER_AGENT).build()
                )
            }
            .build()

    private companion object {
        const val IMAGE_MEMORY_CACHE_BYTES = 48 * 1024 * 1024
        const val IMAGE_DISK_CACHE_BYTES = 96L * 1024 * 1024
    }
}

/**
 * Lets an image request through only when its address is `http` or `https`,
 * normalised by [httpUrl] (Coil only treats a lowercase scheme as a network
 * fetch). Data that is not an address — a drawable resource, a bitmap — is
 * not artwork from the provider and passes untouched.
 */
private object HttpOnlyImages : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val raw = when (val data = request.data) {
            is String -> data
            is Uri -> data.toString()
            is HttpUrl -> data.toString()
            else -> return chain.proceed(request)
        }
        val url = httpUrl(raw)
            ?: return ErrorResult(
                drawable = null,
                request = request,
                throwable = IllegalArgumentException("Only http and https artwork is loaded."),
            )
        return chain.proceed(if (url == raw) request else request.newBuilder().data(url).build())
    }
}

/** The dependency container, reachable from a Composable via `LocalContext`. */
val Context.ondaContainer: AppContainer
    get() = (applicationContext as OndaApp).container
