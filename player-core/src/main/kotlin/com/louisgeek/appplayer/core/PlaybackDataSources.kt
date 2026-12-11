package com.louisgeek.appplayer.core

import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException

/**
 * #2 网络请求 + 回放缓存：全进程共享**单个** DataSource.Factory。
 *
 * 分层（自外向内）：
 * ```
 * CacheDataSource
 *   └─ DefaultDataSource（按 scheme 路由 file/content/asset/http）
 *        └─ OkHttpDataSource（HTTP/2、连接池复用、跨协议重定向）
 * ```
 *
 * 选型说明：
 * - 网络栈从 DefaultHttpDataSource 升级为 OkHttp：官方推荐序为
 *   HttpEngine(API 34+) > Cronet > OkHttp > DefaultHttpDataSource；OkHttp 全 API 可用、
 *   无 GMS 依赖，是 demo 阶段"可上线"的最低门槛。后续换 HttpEngine/Cronet 只改本文件。
 * - 缓存用 `SimpleCache` 进程级单例（官方要求同一目录只能有一个实例），LRU 上限 256 MB；
 *   点播回看/重复播放直接命中本地，避免重复拉流。直播分片同样受 LRU 约束，不会无限增长。
 * - `DefaultDataSource` 保留 file:// 与 content:// 路由，测试用本地不存在文件触发
 *   FileNotFound 的路径不变。
 *
 * 换栈 / 关缓存都只改这一处，多路共享同一份工厂，不会退化成 N 份连接池。
 */
@UnstableApi
object PlaybackDataSources {
    /** 缓存上限：256 MB，按 LRU 淘汰；时间优先缓冲下多路总量 60s 约 75 MB（10 Mbps 口径），留足余量 */
    private const val CACHE_MAX_BYTES = 256L * 1024 * 1024

    private const val CACHE_DIR_NAME = "media3-cache"

    /** 统一 HTTP 层参数；换网络栈时只改这一处 */
    private val okHttpClient: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(PlaybackConfig.CONNECT_TIMEOUT_MS.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(PlaybackConfig.READ_TIMEOUT_MS.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

    @Volatile
    private var cache: SimpleCache? = null

    @Volatile
    private var sharedFactory: DataSource.Factory? = null

    /** 首个调用方提供 Context 完成初始化，之后复用同一实例。 */
    fun factory(context: Context): DataSource.Factory =
        sharedFactory ?: synchronized(this) {
            sharedFactory ?: buildFactory(context.applicationContext).also { sharedFactory = it }
        }

    /** 当前缓存实例（诊断/测试用；未初始化时为 null） */
    fun cacheOrNull(): SimpleCache? = cache

    private fun buildFactory(appContext: Context): DataSource.Factory {
        // 超时/重定向由 OkHttpClient 统一控制（Factory 只负责 UA 等请求头）
        val httpFactory =
            OkHttpDataSource
                .Factory(okHttpClient)
                .setUserAgent(PlaybackConfig.USER_AGENT)

        // DefaultDataSource 负责 file/content/asset 路由；HTTP 落到 OkHttp
        val upstream = DefaultDataSource.Factory(appContext, httpFactory)

        val simpleCache =
            cache ?: synchronized(this) {
                cache ?: SimpleCache(
                    File(appContext.cacheDir, CACHE_DIR_NAME),
                    LeastRecentlyUsedCacheEvictor(CACHE_MAX_BYTES),
                    StandaloneDatabaseProvider(appContext),
                ).also { cache = it }
            }

        val cacheFactory =
            CacheDataSource
                .Factory()
                .setCache(simpleCache)
                .setUpstreamDataSourceFactory(upstream)
                // 缓存读写异常时回落直连，避免"缓存坏了就播不了"
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        // playlist 直连、分片走缓存：直播 media playlist 同一 URI 会持续更新，
        // 若被缓存会读到过期窗口；分片（TS/fMP4）才适合缓存复用。
        return object : DataSource.Factory {
            override fun createDataSource(): DataSource =
                RoutingDataSource(
                    cached = cacheFactory.createDataSource(),
                    direct = upstream.createDataSource(),
                )
        }
    }

    /**
     * 释放缓存与工厂（仅测试/进程收尾使用）。
     * 生产进程正常退出由系统回收；不要在播放中途调用。
     */
    @VisibleForTesting
    fun resetForTests() {
        synchronized(this) {
            sharedFactory = null
            cache?.release()
            cache = null
        }
    }
}

/**
 * 是否为 HLS playlist 路径（按 URI path 判定，query 不影响；大小写不敏感）。
 * 纯函数：路由决策与单元测试共用同一口径，避免测试复制实现。
 */
@VisibleForTesting
internal fun isPlaylistPath(path: String?): Boolean = path?.endsWith(".m3u8", ignoreCase = true) == true

/**
 * 按请求路径分流：`.m3u8`（playlist）走直连，分片走缓存。
 *
 * `CacheDataSource` 的缓存键在 open 时确定，无法直接"跳过某类 URI"；
 * 这里在 DataSource 层做一次路由，避免直播 playlist 被缓存成静态内容。
 */
@UnstableApi
@VisibleForTesting
internal class RoutingDataSource(
    private val cached: DataSource,
    private val direct: DataSource,
) : DataSource {
    private var delegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        cached.addTransferListener(transferListener)
        direct.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val chosen = if (isPlaylistPath(dataSpec.uri.path)) direct else cached
        // 同一实例若未 close 就再次 open，先关旧委托避免内层连接泄漏
        delegate?.close()
        delegate = chosen
        return chosen.open(dataSpec)
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        // DataSource 契约：未 open（或已 close）时 read 应抛 IOException 而非 NPE，
        // 调用方（Loader）对 IOException 有既定恢复路径，NPE 会直接崩播放线程
        (delegate ?: throw IOException("RoutingDataSource.read() called before open()")).read(buffer, offset, length)

    override fun getUri(): Uri? = delegate?.uri

    override fun close() {
        delegate?.close()
        delegate = null
    }
}
