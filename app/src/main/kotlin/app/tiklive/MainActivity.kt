package app.tiklive

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

/**
 * Foundation placeholder: proves the toolchain, signing, CI and install-over-previous work.
 * M1 replaces this with the favorites list + share target, M2 adds the player (see HANDOFF.md NEXT STEPS).
 * Plain platform Activity and Views on purpose: no AppCompat / Compose on the 2 GB Go tablet.
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        setContentView(TextView(this).apply {
            text = getString(R.string.foundation_text, version)
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        })
    }
}
