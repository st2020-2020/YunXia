package app.yunxia

import android.app.Application
import app.yunxia.core.data.DataGraph
import app.yunxia.core.data.DataGraphProvider
import app.yunxia.core.data.DataGraphs
import app.yunxia.core.data.VaultUrls
import app.yunxia.update.AppUpdates
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageResult
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath

class YunxiaApp : Application(), DataGraphProvider, SingletonImageLoader.Factory {

    internal val updates by lazy { AppUpdates(this) }

    override val dataGraph: DataGraph by lazy { DataGraphs.create(this) }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Thumbnails are cached by a stable key ("account/bucket/key@etag"), never by the presigned URL. */
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val loader = ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory())
                add(DecryptedContentInterceptor)
            }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("thumbnails").toOkioPath())
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }
            .crossfade(true)
            .build()
        // Decrypted vault images live only in the memory cache; every vault lock takes them away.
        appScope.launch { dataGraph.vaults.lockEvents.collect { loader.memoryCache?.clear() } }
        return loader
    }
}

/**
 * Images served decrypted by the vault's loopback server must never land in the disk cache (it would keep
 * plaintext after the vault locks). Applies to whatever cache keys the screens set.
 */
private object DecryptedContentInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val data = request.data
        val url = when (data) {
            is String -> data
            is coil3.Uri, is android.net.Uri -> data.toString()
            else -> null
        }
        if (url == null || !VaultUrls.isDecrypted(url)) return chain.proceed()
        val noDisk = request.newBuilder()
            .diskCachePolicy(CachePolicy.DISABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .build()
        return chain.withRequest(noDisk).proceed()
    }
}
