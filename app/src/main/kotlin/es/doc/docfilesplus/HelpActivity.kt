package es.doc.docfilesplus

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** Los temas y un buscador; al tocar uno, su página con las capturas. */
class HelpActivity : Activity() {
    private val help by lazy { Help(assets.open("ayuda/ayuda.md").bufferedReader().readText()) }
    private val shots by lazy { assets.list("ayuda").orEmpty().toSet() }
    private lateinit var stage: FrameLayout
    private lateinit var home: LinearLayout
    private lateinit var results: LinearLayout
    private var topic = -1
    private var page: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.load(this)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        fun dp(n: Int) = Ui.dp(this, n)
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(24)) }
        val query = EditText(this).apply {
            hint = "Buscar en la ayuda"
            textSize = 16f
            isSingleLine = true
            background = Ui.ripple(Ui.CHIP, dp(10).toFloat())
            setPadding(dp(14), 0, dp(14), 0)
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.DIM)
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable) = list(s.toString())
            })
        }
        home = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Para que el teclado no salga solo al entrar.
            isFocusableInTouchMode = true
            addView(query, LinearLayout.LayoutParams(Ui.MATCH, dp(48)).apply { setMargins(dp(14), dp(12), dp(14), dp(6)) })
            addView(ScrollView(context).apply { addView(results) }, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        }
        stage = FrameLayout(this).apply { setBackgroundColor(Ui.BACKGROUND); addView(home) }
        setContentView(stage)
        list("")
        savedInstanceState?.getInt("tema", -1)?.takeIf { it in help.topics.indices }?.let { open(it, 0) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("tema", topic)
        super.onSaveInstanceState(outState)
    }

    private fun list(query: String) {
        results.removeAllViews()
        if (query.isBlank()) {
            help.topics.forEachIndexed { i, t -> results.addView(Ui.row(this, 0, t.title) { open(i, 0) }) }
            return
        }
        val hits = help.search(query)
        val side = Ui.dp(this, 16)
        for (hit in hits) results.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, Ui.dp(context, 9), side, Ui.dp(context, 9))
            background = Ui.ripple(0)
            addView(Ui.text(context, hit.title, 16f))
            addView(Ui.text(context, hit.snippet, 13.5f, Ui.DIM).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            setOnClickListener { open(hit.topic, hit.article) }
        })
        if (hits.isEmpty()) results.addView(Ui.text(this, "Nada con esas palabras. Prueba con otra, como «pegar» o «conflicto».", 15f, Ui.DIM).apply { setPadding(side, side, side, side) })
    }

    private fun open(index: Int, article: Int) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(home.windowToken, 0)
        closePage()
        topic = index
        title = help.topics[index].title
        home.visibility = View.GONE
        page = Page.view(this, help.html(index) { "$it.webp" in shots }, "help", article).also { stage.addView(it, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH)) }
    }

    private fun closePage() {
        page?.let { stage.removeView(it); it.destroy() }
        page = null
        topic = -1
        title = "Ayuda"
        home.visibility = View.VISIBLE
    }

    @Deprecated("La navegación predictiva exige Android 13")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (page != null) closePage() else super.onBackPressed()
    }

    override fun onNavigateUp(): Boolean {
        if (page != null) closePage() else finish()
        return true
    }

    override fun onDestroy() {
        page?.destroy()
        super.onDestroy()
    }
}
