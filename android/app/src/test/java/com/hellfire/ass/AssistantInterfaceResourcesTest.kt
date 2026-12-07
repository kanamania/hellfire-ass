package com.hellfire.ass

import android.app.Application
import android.content.res.Configuration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantInterfaceResourcesTest {
    @Test fun `home and command outcomes have Kiswahili copy with quantity formatting`() {
        val base = RuntimeEnvironment.getApplication()
        val context = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(Locale.ENGLISH) })
        val sw = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("sw-TZ"))
        })
        for (id in listOf(R.string.assistant_more_tools, R.string.assistant_ask_intro, R.string.assistant_draft_saved,
            R.string.assistant_saved_for_review, R.string.assistant_scheduling_pending, R.string.assistant_ask_by_voice))
            assertNotEquals(context.getString(id), sw.getString(id))
        assertEquals("Thibitisha malipo 3", sw.resources.getQuantityString(R.plurals.assistant_confirm_payments, 3, 3))
        assertEquals("Confirm 1 payment", context.resources.getQuantityString(R.plurals.assistant_confirm_payments, 1, 1))
        assertEquals("Confirm 2 payments", context.resources.getQuantityString(R.plurals.assistant_confirm_payments, 2, 2))
        assertTrue(sw.getString(R.string.assistant_source_count, 4).contains("4"))
        assertFalse(sw.getString(R.string.assistant_scheduling_pending).contains("%"))
    }
}
