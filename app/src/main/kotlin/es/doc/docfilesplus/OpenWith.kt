package es.doc.docfilesplus

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/** Con qué archivos sale la app en el «Abrir con» de las demás: solo comprimidos o todos. Lo guarda Android. */
object OpenWith {
    private fun name(context: Context, alias: String) = ComponentName(context.packageName, "es.doc.docfilesplus.$alias")

    fun isEverything(context: Context) =
        context.packageManager.getComponentEnabledSetting(name(context, "OpenEverything")) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun setEverything(context: Context, on: Boolean) {
        fun set(alias: String, active: Boolean) = context.packageManager.setComponentEnabledSetting(
            name(context, alias),
            if (active) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        // Las dos a la vez saldrían repetidas con los comprimidos.
        set("OpenEverything", on)
        set("OpenArchives", !on)
    }
}
