package ai.hybrid.commandcenter.nexus

import kotlin.math.roundToInt

/** Give short contexts enough travel on a phone while keeping the full scale continuous. */
internal object ChatContextScale {
    private val anchors = intArrayOf(
        1, 1024, 2048, 4096, 8192, 16384, 32768, 65536, 131072, 262144, 524288, 750000, 1_000_000
    )
    val end = anchors.lastIndex.toFloat()

    fun tokens(position: Float): Int {
        val x = position.coerceIn(0f, end)
        val i = x.toInt().coerceAtMost(anchors.lastIndex - 1)
        return anchors[i] + ((x - i) * (anchors[i + 1] - anchors[i])).roundToInt()
    }

    fun position(tokens: Int): Float {
        if (tokens <= anchors.first()) return 0f
        if (tokens >= anchors.last()) return end
        val i = anchors.indexOfFirst { it >= tokens } - 1
        return i + (tokens - anchors[i]).toFloat() / (anchors[i + 1] - anchors[i])
    }
}
