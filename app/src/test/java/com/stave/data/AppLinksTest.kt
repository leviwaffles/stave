package com.stave.data

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppLinksTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun `widget and shortcut intents turn back into requests`() {
        assertEquals(AppRequest.OpenScore(42), AppLinks.requestFrom(AppLinks.score(context, 42)))
        assertEquals(AppRequest.OpenSetlist(7), AppLinks.requestFrom(AppLinks.setlist(context, 7)))
        assertEquals(AppRequest.OpenTool("TUNER"), AppLinks.requestFrom(AppLinks.tool(context, "TUNER")))
        // Ordinary launches and shares aren't links.
        assertNull(AppLinks.requestFrom(android.content.Intent(android.content.Intent.ACTION_MAIN)))
        assertNull(AppLinks.requestFrom(null))
    }
}
