package se.kodhast.fonder.worker

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPendingIntent
import se.kodhast.fonder.MainActivity
import se.kodhast.fonder.domain.usecase.DecisionNoticePlanner.Notice

/**
 * Notisen om väntande beslut (issue #311): kanalen, texterna (antal och dagar, aldrig namn eller
 * belopp), att ett tryck öppnar Beslut via en explicit, oföränderlig intent och att ingenting visas
 * utan behörighet.
 */
@RunWith(RobolectricTestRunner::class)
class DecisionNotifierTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val notifier = DecisionNotifier(context)

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
    }

    private fun postedOnly() = shadowOf(manager).allNotifications.single()

    private fun textsOf(notice: Notice): Pair<String, String> {
        assertTrue(notifier.post(notice))
        val extras = postedOnly().extras
        return extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString() to extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString()
    }

    @Test
    fun `en kanal Beslut med standardvikt`() {
        notifier.post(Notice.NewProposals(1))

        val channel = manager.getNotificationChannel(DecisionNotifier.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals("Beslut", channel.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertEquals(DecisionNotifier.CHANNEL_ID, postedOnly().channelId)
    }

    @Test
    fun `nytt forslag - antal i singular och plural`() {
        assertEquals("Nytt förslag i Fonder" to "1 beslut väntar.", textsOf(Notice.NewProposals(1)))
        assertEquals("Nytt förslag i Fonder" to "4 beslut väntar.", textsOf(Notice.NewProposals(4)))
    }

    @Test
    fun `likvid som vantat - dagar utan belopp`() {
        assertEquals("Pengar väntar på köp" to "Du sålde för 3 dagar sedan. Välj köpfond.", textsOf(Notice.SoldWaiting(3)))
    }

    @Test
    fun `bevakning som gar ut - dagar kvar i singular och plural`() {
        assertEquals("Bevakningen går snart ut" to "3 dagar kvar att välja köpfond.", textsOf(Notice.WatchExpiring(3)))
        assertEquals("Bevakningen går snart ut" to "1 dag kvar att välja köpfond.", textsOf(Notice.WatchExpiring(1)))
    }

    @Test
    fun `en ny notis ersatter den forra`() {
        notifier.post(Notice.NewProposals(1))
        notifier.post(Notice.SoldWaiting(3))

        assertEquals(1, shadowOf(manager).size())
    }

    @Test
    fun `tryck oppnar Beslut - explicit intent mot MainActivity, oforanderlig, stangs vid tryck`() {
        notifier.post(Notice.NewProposals(1))
        val notification = postedOnly()

        assertTrue(notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
        val pendingIntent = shadowOf(notification.contentIntent) as ShadowPendingIntent
        assertTrue(pendingIntent.isActivity)
        assertTrue("FLAG_IMMUTABLE", pendingIntent.flags and android.app.PendingIntent.FLAG_IMMUTABLE != 0)
        val intent = pendingIntent.savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(context.packageName, intent.component?.packageName)
        assertTrue(DecisionNotifier.opensBeslut(intent))
    }

    @Test
    fun `bara den egna extran oppnar Beslut`() {
        assertFalse(DecisionNotifier.opensBeslut(null))
        assertFalse(DecisionNotifier.opensBeslut(android.content.Intent()))
        assertFalse(DecisionNotifier.opensBeslut(android.content.Intent().putExtra(DecisionNotifier.EXTRA_OPEN_BESLUT, "true")))
    }

    @Test
    fun `ingen notis utan behorighet - ingen krasch`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertFalse(notifier.canPost())
        assertFalse(notifier.post(Notice.NewProposals(2)))
        assertEquals(0, shadowOf(manager).size())
    }

    @Test
    fun `ingen notis nar notiserna ar avslagna for appen i systemet`() {
        shadowOf(manager).setNotificationsEnabled(false)

        assertFalse(notifier.canPost())
        assertFalse(notifier.post(Notice.WatchExpiring(2)))
        assertEquals(0, shadowOf(manager).size())
    }

    @Test
    fun `en start fran Senaste oppnar inte Beslut igen`() {
        val fromHistory = android.content.Intent()
            .putExtra(DecisionNotifier.EXTRA_OPEN_BESLUT, true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertFalse(DecisionNotifier.opensBeslut(fromHistory))
    }

    @Test
    fun `ingen notis nar kanalen Beslut ar avstangd`() {
        manager.createNotificationChannel(
            android.app.NotificationChannel(DecisionNotifier.CHANNEL_ID, "Beslut", android.app.NotificationManager.IMPORTANCE_NONE)
        )

        assertFalse(notifier.canPost())
        assertFalse(notifier.post(Notice.NewProposals(1)))
        assertEquals(0, shadowOf(manager).size())
    }
}
