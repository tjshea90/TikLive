package app.tiklive

import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.WindowInsets

/** Pads [this] by the system bars + display cutout (edge-to-edge is enforced on Android 15+; on older versions the insets arrive as 0). */
@Suppress("DEPRECATION")
fun View.padForSystemBars(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) {
    setPadding(l, t, r, b)
    setOnApplyWindowInsetsListener { v, ins ->
        val i = if (Build.VERSION.SDK_INT >= 30) {
            ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).let { Rect(it.left, it.top, it.right, it.bottom) }
        } else Rect(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
        v.setPadding(l + i.left, t + i.top, r + i.right, b + i.bottom)
        ins
    }
}
