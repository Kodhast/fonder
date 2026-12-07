package se.kodhast.fonder.testing

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.rules.ExternalResource

/**
 * `android.util.Log` i JVM-tester utan Robolectric: anropen gör ingenting, i stället för att kasta "not mocked". För
 * tester som går igenom en felväg som loggar (t.ex. en lyssnare som stängs i `FonderStore`).
 */
class SilentAndroidLog : ExternalResource() {
    override fun before() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
    }

    override fun after() = unmockkStatic(Log::class)
}
