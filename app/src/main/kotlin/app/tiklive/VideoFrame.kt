package app.tiklive

import android.content.Context
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup

/** A SurfaceView centred inside this frame at the video's aspect ratio (fit, no cropping). Replaces media3-ui's PlayerView. */
class VideoFrame(context: Context) : ViewGroup(context) {
    val surface = SurfaceView(context)
    private var videoW = 0
    private var videoH = 0

    init { addView(surface) }

    fun setVideoSize(w: Int, h: Int) {
        if (w == videoW && h == videoH) return
        videoW = w; videoH = h
        requestLayout()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(View.getDefaultSize(0, widthSpec), View.getDefaultSize(0, heightSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        var sw = w
        var sh = h
        if (videoW > 0 && videoH > 0 && w > 0 && h > 0) {
            if (w * videoH > h * videoW) sw = h * videoW / videoH else sh = w * videoH / videoW
        }
        val x = (w - sw) / 2
        val y = (h - sh) / 2
        surface.measure(View.MeasureSpec.makeMeasureSpec(sw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(sh, View.MeasureSpec.EXACTLY))
        surface.layout(x, y, x + sw, y + sh)
    }
}
