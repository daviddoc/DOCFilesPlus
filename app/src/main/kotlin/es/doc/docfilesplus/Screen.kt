package es.doc.docfilesplus

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle

/** Una pantalla de la app con el tema elegido. [bare]: sin la barra de título de Android. */
abstract class Screen(private val bare: Boolean = false) : Activity() {
    private var light = false

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.load(this)
        light = isLight(this)
        Ui.palette = if (light) Look.LIGHT else Look.DARK
        val theme = when {
            light && bare -> R.style.BrowserThemeLight
            light -> R.style.AppThemeLight
            bare -> R.style.BrowserTheme
            else -> R.style.AppTheme
        }
        setTheme(theme)
        // Que la próxima vez se abra ya con el color que toca, sin un destello del otro tema.
        if (bare && Build.VERSION.SDK_INT >= 31) splashScreen.setSplashScreenTheme(theme)
        super.onCreate(savedInstanceState)
    }

    /** Vuelve a crear la pantalla si el tema ya no es el que tenía. */
    protected fun followTheme(): Boolean {
        if (light == isLight(this)) return false
        recreate()
        return true
    }

    private fun isLight(context: Context) = when (Prefs.theme) {
        Look.Theme.DARK -> false
        Look.Theme.LIGHT -> true
        Look.Theme.SYSTEM -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
    }
}
