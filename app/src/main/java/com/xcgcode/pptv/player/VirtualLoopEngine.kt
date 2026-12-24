package com.xcgcode.pptv.player

import com.xcgcode.pptv.data.VirtualLoopConfig
import com.xcgcode.pptv.data.VirtualLoopEpisode

data class VirtualLoopPosition(
    val episodeIndex: Int,
    val episode: VirtualLoopEpisode,
    val positionMs: Long
)

/**
 * 客户端时间轴伪轮播引擎：
 * 根据当前系统时间与固定基准时间，将多集电视剧映射为 24 小时同步轮播进度，
 * 无需服务器常驻转码推流，多台电视打开进度完全一致。
 */
object VirtualLoopEngine {

    fun resolveCurrentPosition(
        config: VirtualLoopConfig,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): VirtualLoopPosition? {
        val validEpisodes = config.episodes.filter { it.durationSec > 0 && it.url.isNotBlank() }
        if (validEpisodes.isEmpty()) return null

        val totalDurationSec = validEpisodes.sumOf { it.durationSec }
        if (totalDurationSec <= 0L) return null

        val delta = nowEpochSec - config.epochSec
        var offsetSec = ((delta % totalDurationSec) + totalDurationSec) % totalDurationSec

        validEpisodes.forEachIndexed { index, episode ->
            if (offsetSec < episode.durationSec) {
                // 若计算进度落在本集末尾 2 分钟内，直接从下一集开头播，避免短集 seek 越界触发空载 STATE_ENDED
                if (episode.durationSec > 300L && offsetSec >= episode.durationSec - 120L) {
                    val nextIdx = (index + 1) % validEpisodes.size
                    return VirtualLoopPosition(
                        episodeIndex = nextIdx,
                        episode = validEpisodes[nextIdx],
                        positionMs = 0L
                    )
                }
                return VirtualLoopPosition(
                    episodeIndex = index,
                    episode = episode,
                    positionMs = offsetSec * 1000L
                )
            }
            offsetSec -= episode.durationSec
        }

        val first = validEpisodes.first()
        return VirtualLoopPosition(episodeIndex = 0, episode = first, positionMs = 0L)
    }

    fun nextEpisode(config: VirtualLoopConfig, currentIndex: Int): VirtualLoopPosition? {
        val validEpisodes = config.episodes.filter { it.durationSec > 0 && it.url.isNotBlank() }
        if (validEpisodes.isEmpty()) return null
        val nextIndex = (currentIndex + 1) % validEpisodes.size
        return VirtualLoopPosition(
            episodeIndex = nextIndex,
            episode = validEpisodes[nextIndex],
            positionMs = 0L
        )
    }
}
