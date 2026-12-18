package edu.campus.market

/** 图片原始像素坐标。手势坐标、位移均按预览框宽高归一化。 */
internal class CoverCrop(val imageWidth: Int, val imageHeight: Int) {
    companion object {
        const val ASPECT = 9f / 4f
        const val MAX_ZOOM = 4f
    }

    private val baseWidth = minOf(imageWidth.toFloat(), imageHeight * ASPECT)
    var zoom = 1f
        private set
    val width get() = baseWidth / zoom
    val height get() = width / ASPECT
    var left = (imageWidth - width) / 2f
        private set
    var top = (imageHeight - height) / 2f
        private set

    fun reset() {
        zoom = 1f
        left = (imageWidth - width) / 2f
        top = (imageHeight - height) / 2f
    }

    fun adjust(scale: Float = zoom, x: Float = .5f, y: Float = .5f, dx: Float = 0f, dy: Float = 0f) {
        val oldWidth = width
        val oldHeight = height
        zoom = scale.coerceIn(1f, MAX_ZOOM)
        // 先平移再围绕手指缩放。缩放不变时差值为零，切换手指数不会产生漂移。
        left = (left - dx * oldWidth + x * (oldWidth - width)).coerceIn(0f, (imageWidth - width).coerceAtLeast(0f))
        top = (top - dy * oldHeight + y * (oldHeight - height)).coerceIn(0f, (imageHeight - height).coerceAtLeast(0f))
    }

    fun copy() = CoverCrop(imageWidth, imageHeight).also {
        it.zoom = zoom
        it.left = left
        it.top = top
    }
}
