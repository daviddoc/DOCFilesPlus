package es.doc.docfilesplus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread

/** Android cierra la app para actualizarla. Al terminar avisa aquí, y lo que estaba sin subir sigue su camino sin tener que abrirla. */
class Updated : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val wait = goAsync()
        thread(name = "actualizada") {
            try {
                if (runCatching { Work.syncer(app).scan() }.getOrDefault(0) > 0) {
                    Work.schedule(app)
                    // Si Android no deja acompañarlo en primer plano, queda el trabajo programado.
                    runCatching { WatchService.start(app) }
                }
            } finally {
                wait.finish()
            }
        }
    }
}
