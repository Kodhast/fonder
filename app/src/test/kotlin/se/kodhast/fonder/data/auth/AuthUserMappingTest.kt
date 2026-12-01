package se.kodhast.fonder.data.auth

import android.net.Uri
import com.google.firebase.auth.FirebaseUser
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import se.kodhast.fonder.ui.navigation.toAccountInfo
import se.kodhast.ui.components.AccountInfo

/**
 * Profilbilden ska hela vägen från Firebase till avatarmenyn (NAV-7). Före 1.12.3 tappades den på två ställen –
 * mappningen från `FirebaseUser` tog inte med den och avatarmenyn fick `photoUrl = null` – så avataren visade
 * alltid initialerna.
 */
class AuthUserMappingTest {

    private fun firebaseUser(photo: String?) = mockk<FirebaseUser> {
        every { uid } returns "uid-1"
        every { displayName } returns "Test Testsson"
        every { email } returns "test@example.com"
        every { photoUrl } returns photo?.let { url -> mockk<Uri> { every { this@mockk.toString() } returns url } }
    }

    @Test
    fun `profilbilden följer med från Firebase till avatarmenyn`() {
        val url = "https://lh3.googleusercontent.com/a/bild=s96-c"

        val user = firebaseUser(url).toAuthUser()

        assertEquals(AuthUser("uid-1", "Test Testsson", "test@example.com", photoUrl = url), user)
        assertEquals(AccountInfo("Test Testsson", "test@example.com", url), user.toAccountInfo())
    }

    @Test
    fun `utan profilbild får avatarmenyn ingen bild och visar initialerna`() {
        val user = firebaseUser(null).toAuthUser()

        assertNull(user.photoUrl)
        assertNull(user.toAccountInfo().photoUrl)
    }
}
