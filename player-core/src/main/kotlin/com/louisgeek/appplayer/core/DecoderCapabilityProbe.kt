package com.louisgeek.appplayer.core

import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import androidx.annotation.VisibleForTesting

/**
 * 设备多路播放能力探测（#18 多路源入口的前置约束）。
 *
 * 多路并发受设备硬件解码器实例数限制：[PlaybackConfig.MAX_STREAM_COUNT] 是工程经验上限，
 * 低端机实际可能只支持 2 路并发硬解，硬夹 4 路会导致解码器初始化失败或互相挤兑。
 * 官方没有跨 Player 的能力仲裁——应用层组合必须自己探测。
 *
 * 探测口径（保守优先）：
 * - 只统计硬件解码器：API 29+ 用 [android.media.MediaCodecInfo.isHardwareAccelerated]，
 *   低版本按命名启发式（OMX.google / c2.android 前缀为软解）近似；
 * - 只看常见视频编码 H.264 / H.265（HLS 验证流的主流编码），取
 *   [android.media.MediaCodecInfo.CodecCapabilities.maxSupportedInstances] 的**最小值**——
 *   多路流编码不一定相同，按最弱编码兜底，防止混排流互相挤兑；
 * - 一路 Player 稳态占 1 个视频解码器实例，实例数即可同时播放的路数上限；
 * - 列表为空 / 无硬解 / API 行为差异：一律回退 fallback（默认 [PlaybackConfig.MAX_STREAM_COUNT]）。
 *   探测只做「往下夹」，永不放大路数，也不会因环境异常把多路功能夹没了。
 *
 * 已知边界：[MediaCodecInfo.CodecCapabilities.maxSupportedInstances] 是编解码器的**全局建议值**，
 * 部分设备在 1080p / 高码率并发时会低于该值（本次真机 N=4 第 4 路 `DECODER_INIT_FAILED` 即此情况）。
 * 因此探测只能做保守预判，运行期仍必须依赖逐路错误隔离与单独重试兜底。
 */
object DecoderCapabilityProbe {
    /** 探测视频硬解可并发实例数（= 可同时播放的最大路数），失败回退 [fallback] */
    fun maxConcurrentVideoInstances(fallback: Int = PlaybackConfig.MAX_STREAM_COUNT): Int =
        try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val mimes =
                listOf(
                    MediaFormat.MIMETYPE_VIDEO_AVC, // H.264：最普及
                    MediaFormat.MIMETYPE_VIDEO_HEVC, // H.265：主流高压缩流
                )
            val instances = mutableListOf<Int>()
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                if (!isHardwareAccelerated(info)) continue
                for (mime in mimes) {
                    val caps =
                        try {
                            info.getCapabilitiesForType(mime)
                        } catch (_: IllegalArgumentException) {
                            null // 该解码器不支持此编码，跳过
                        } ?: continue
                    instances += caps.maxSupportedInstances
                }
            }
            aggregate(instances, fallback)
        } catch (_: Exception) {
            // MediaCodecList 初始化等环境异常：按经验上限放行，由后续创建失败兜底
            fallback.coerceAtLeast(1)
        }

    /**
     * 聚合口径（纯函数，便于单测）：
     * - 无硬解（instances 为空）→ 回退 fallback；
     * - 有硬解 → 取最弱实现并以 fallback 封顶，且不低于 1。
     */
    @VisibleForTesting
    internal fun aggregate(
        instances: List<Int>,
        fallback: Int,
    ): Int {
        val weakest = instances.minOrNull() ?: return fallback
        return minOf(fallback, weakest).coerceAtLeast(1)
    }

    /** 硬件解码器判定：API 29+ 有权威标志，低版本按命名启发式（软解名单前缀） */
    private fun isHardwareAccelerated(info: android.media.MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            !info.name.startsWith("OMX.google") && !info.name.startsWith("c2.android")
        }
}
