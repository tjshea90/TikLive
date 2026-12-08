package app.tiklive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Start screen: type or paste a username or TikTok link, or tap a recent creator. The recents are also the swipe list of the
 * player. Plain platform Views (no AppCompat / Compose on the 2 GB Go tablet).
 */
class MainActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var error: TextView
    private lateinit var recentsBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(getString(R.string.app_name), 28f, Color.WHITE, true))
        col.addView(label(getString(R.string.tagline), 14f, 0xFFB0B0B8.toInt(), false), lp(top = 4))

        input = EditText(this).apply {
            hint = getString(R.string.input_hint)
            setHintTextColor(0xFF808088.toInt()); setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
            setOnEditorActionListener { _, _, _ -> watchTyped(); true }
        }
        col.addView(input, lp(top = 24))
        error = label("", 14f, 0xFFFF6B81.toInt(), false).apply { visibility = View.GONE }
        col.addView(error)
        col.addView(Button(this).apply { setText(R.string.watch); setOnClickListener { watchTyped() } }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })

        col.addView(label(getString(R.string.recent), 14f, 0xFFB0B0B8.toInt(), true), lp(top = 28))
        recentsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(recentsBox)

        val scroll = ScrollView(this).apply { isFillViewport = true; addView(col) }
        col.padForSystemBars(dp(20), dp(20), dp(20), dp(20))
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        showRecents()
    }

    private fun watchTyped() {
        val user = TikTokLinks.usernameFrom(input.text.toString())
        if (user == null) {
            error.text = getString(R.string.bad_input); error.visibility = View.VISIBLE
            return
        }
        error.visibility = View.GONE
        watch(user)
    }

    private fun watch(user: String) {
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_USER, user))
    }

    private fun showRecents() {
        recentsBox.removeAllViews()
        val list = Recents.decode(getSharedPreferences(PlayerActivity.PREFS, Context.MODE_PRIVATE).getString(PlayerActivity.KEY_RECENTS, null))
        if (list.isEmpty()) { recentsBox.addView(label(getString(R.string.recent_empty), 15f, 0xFF808088.toInt(), false)); return }
        for (name in list) {
            recentsBox.addView(label("@$name", 18f, Color.WHITE, false).apply {
                minHeight = dp(52); gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setOnClickListener { watch(name) }
                setOnLongClickListener {
                    val prefs = getSharedPreferences(PlayerActivity.PREFS, Context.MODE_PRIVATE)
                    prefs.edit().putString(PlayerActivity.KEY_RECENTS, Recents.encode(Recents.remove(Recents.decode(prefs.getString(PlayerActivity.KEY_RECENTS, null)), name))).apply()
                    showRecents(); true
                }
            })
        }
        recentsBox.addView(label(getString(R.string.recent_hint), 12f, 0xFF808088.toInt(), false), lp(top = 8))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun label(text: String, sp: Float, color: Int, bold: Boolean) = TextView(this).apply {
        this.text = text; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
}
