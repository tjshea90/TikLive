package app.tiklive

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.webkit.WebView

/** Plain-text facts about this device for the "Device check" dialog (what engine / memory / CPU the app really runs on). */
object DeviceInfo {
    fun report(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val dm = context.resources.displayMetrics
        val webview = try {
            // static lookup of the installed provider: does NOT load or start WebView
            WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "none found"
        } catch (t: Throwable) { "unknown (${t.javaClass.simpleName})" }
        return buildString {
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}, ${Build.HARDWARE})")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), patch ${Build.VERSION.SECURITY_PATCH}")
            appendLine("CPU ABIs: ${Build.SUPPORTED_ABIS.joinToString()}  | app process is ${if (Process.is64Bit()) "64" else "32"}-bit")
            appendLine("RAM: ${mem.totalMem / (1024 * 1024)} MB total, ${mem.availMem / (1024 * 1024)} MB free now, low-RAM device: ${am.isLowRamDevice}")
            appendLine("Memory class: ${am.memoryClass} MB (large: ${am.largeMemoryClass} MB)")
            appendLine("Screen: ${dm.widthPixels}x${dm.heightPixels} px, ${dm.densityDpi} dpi, font scale ${context.resources.configuration.fontScale}")
            appendLine("WebView provider: $webview")
            append("TikLive ${context.packageManager.getPackageInfo(context.packageName, 0).versionName}")
        }
    }
}
