package es.doc.docfilesplus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Notices {
    const val WATCH_ID = 1
    private const val PROBLEM_ID = 3
    private const val WATCH = "ediciones"
    private const val PROBLEM = "problemas"

    private var lastProblem = ""

    private fun manager(context: Context): NotificationManager =
        context.getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(
                NotificationChannel(WATCH, "Ediciones y subidas", NotificationManager.IMPORTANCE_LOW),
            )
            createNotificationChannel(
                NotificationChannel(PROBLEM, "Conflictos y errores", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }

    private fun open(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, ChangesActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    fun watching(context: Context, items: List<WorkItem>): Notification {
        manager(context)
        val waiting = items.filter { it.state != SyncState.SYNCED && it.state != SyncState.CONFLICT }
        val online = Work.online(context)
        val title = when (waiting.size) {
            0 -> "Todo subido"
            1 -> waiting[0].name
            else -> Status.summary(waiting, emptySet(), online)!!.text
        }
        val about = when (waiting.size) {
            0 -> "Atento a lo que guarden los editores"
            1 -> Status.of(waiting[0], online).text
            else -> waiting.joinToString(", ") { it.name }
        }
        val stop = PendingIntent.getService(
            context, 1,
            Intent(context, WatchService::class.java).setAction(WatchService.STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(context, WATCH)
            .setSmallIcon(if (waiting.isEmpty()) android.R.drawable.stat_sys_upload_done else android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(about)
            .setContentIntent(open(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (waiting.isEmpty()) {
                    addAction(Notification.Action.Builder(null, "He terminado de editar", stop).build())
                }
            }
            .build()
    }

    /** Avisa una vez de cada conflicto o error nuevo. */
    @Synchronized
    fun problems(context: Context) {
        Prefs.load(context)
        val items = Work.store(context).visible()
            .filter { it.state == SyncState.CONFLICT && Status.key(it) !in Prefs.seenConflicts || Status.of(it, Work.online(context)).look == Status.Look.FAILED }
        val key = items.joinToString("|") { "${it.id}${it.state}${it.error}${it.remotePath}" }
        if (key == lastProblem) return
        lastProblem = key
        val manager = manager(context)
        val item = items.firstOrNull() ?: return manager.cancel(PROBLEM_ID)
        val conflict = item.state == SyncState.CONFLICT
        val text = if (conflict) {
            "El original cambió mientras editabas. Tu versión está en ${item.placeLabel} como «${item.name}»."
        } else {
            "${item.error}\nEl cambio sigue guardado en el móvil."
        }
        manager.notify(
            PROBLEM_ID,
            Notification.Builder(context, PROBLEM)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(if (conflict) "Hay dos versiones" else "Sin subir: ${item.name}")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open(context))
                .setAutoCancel(true)
                .build(),
        )
    }
}
