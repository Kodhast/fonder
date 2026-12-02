package se.kodhast.fonder.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import se.kodhast.fonder.MainActivity
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.usecase.DecisionNoticePlanner.Notice
import se.kodhast.ui.components.R as UiR

/**
 * Visar notisen om ett väntande beslut (BYT-notiser, issue #311) — vilken avgör
 * [se.kodhast.fonder.domain.usecase.DecisionNoticePlanner], den här klassen ritar den bara.
 *
 * - En kanal, "Beslut", med standardvikt ([CHANNEL_ID]).
 * - Ett notis-id ([NOTIFICATION_ID]): en ny notis ersätter den förra i stället för att lägga sig bredvid.
 * - Texten bär bara antal och dagar, aldrig fondnamn eller belopp — notisen syns på låsskärmen
 *   (skill `data-privacy-security`).
 * - Ett tryck öppnar fliken Beslut: en **explicit** intent till [MainActivity] med [EXTRA_OPEN_BESLUT],
 *   som en `FLAG_IMMUTABLE`-`PendingIntent` (skill `android:android-intent-security`).
 * - Utan behörighet ([canPost]) visas ingenting och ingenting kraschar; en behörighet som dras in
 *   mellan kollen och anropet fångas som `SecurityException`.
 */
@Singleton
class DecisionNotifier @Inject constructor(
    @ApplicationContext private val context: Context
) {

    /** Får appen visa notiser — behörigheten (API 33+) och systemets reglage för appen. */
    fun canPost(): Boolean = canPostNotifications(context)

    /** Visar [notice]. Sant om notisen lämnades till systemet, falskt om behörighet saknas. */
    fun post(notice: Notice): Boolean {
        if (!canPost()) return false
        ensureChannel()
        val resources = context.resources
        val (title, text) = when (notice) {
            is Notice.WatchExpiring -> resources.getString(R.string.notice_watch_expiring_title) to
                resources.getQuantityString(R.plurals.format_notice_watch_expiring_text, notice.daysLeft.toInt(), notice.daysLeft)

            is Notice.SoldWaiting -> resources.getString(R.string.notice_sold_waiting_title) to
                resources.getQuantityString(R.plurals.format_notice_sold_waiting_text, notice.daysWaiting.toInt(), notice.daysWaiting)

            is Notice.NewProposals -> resources.getString(R.string.notice_new_proposals_title) to
                resources.getQuantityString(R.plurals.format_notice_new_proposals_text, notice.waitingCount, notice.waitingCount)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(UiR.drawable.ic_decisions)
            .setColor(ContextCompat.getColor(context, R.color.brand_splash))
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openBeslutIntent())
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        } catch (_: SecurityException) {
            // Behörigheten drogs in mellan kollen och anropet — tyst, nästa körning frågar igen.
            false
        }
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notice_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        // Idempotent: en befintlig kanal behåller användarens val, bara namnet följer språket.
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun openBeslutIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_BESLUT, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    companion object {
        const val CHANNEL_ID = "decisions"
        const val NOTIFICATION_ID = 311
        private const val REQUEST_CODE = 311

        /** Extran som får [MainActivity] att öppna fliken Beslut. Bara ett booleskt värde läses. */
        const val EXTRA_OPEN_BESLUT = "se.kodhast.fonder.extra.OPEN_BESLUT"

        /**
         * Om [intent] ber om fliken Beslut — det enda appen läser ur en inkommande intent. En start från
         * Senaste bär den gamla intenten med extran; den räknas inte, annars öppnade appen Beslut varje gång.
         */
        fun opensBeslut(intent: Intent?): Boolean = intent != null &&
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 &&
            intent.getBooleanExtra(EXTRA_OPEN_BESLUT, false)

        /**
         * Får appen visa notiser: `POST_NOTIFICATIONS` (API 33+) och systemets reglage för appen.
         * Delad av bakgrundskörningen och Inställningar, så de aldrig bedömer olika.
         */
        fun canPostNotifications(context: Context): Boolean {
            val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val manager = NotificationManagerCompat.from(context)
            // En avstängd kanal "Beslut" sväljer notisen tyst — då får den inte loggas som visad.
            val channelBlocked = manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
            return permitted && manager.areNotificationsEnabled() && !channelBlocked
        }
    }
}
