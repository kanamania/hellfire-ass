package com.hellfire.ass

import android.Manifest
import android.app.Application
import android.speech.RecognizerIntent
import com.hellfire.ass.assistant.LocalVoiceInput
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalVoiceInputTest {
    @Test fun `denied microphone does not launch any recognition activity`() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val statuses = mutableListOf<String>()
        var results = 0
        val voice = LocalVoiceInput(context, { statuses += it }, {}, { results++ })
        voice.start(Locale.forLanguageTag("sw-TZ"))
        assertEquals(0, results)
        assertEquals(context.createConfigurationContext(android.content.res.Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("sw-TZ"))
        }).getString(R.string.voice_permission_missing), statuses.last())
        assertNull(shadowOf(context).nextStartedActivity)
        voice.close()
    }

    @Test @Config(sdk = [29]) fun `older android stays typed rather than launching a network recognizer`() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val statuses = mutableListOf<String>()
        val voice = LocalVoiceInput(context, { statuses += it }, {}, { fail("Unexpected recognition result") })
        voice.start(Locale.ENGLISH)
        assertEquals(context.getString(R.string.voice_local_unavailable), statuses.last())
        assertNull(shadowOf(context).nextStartedActivity)
        voice.close()
    }

    @Test fun `request includes editable partials and does not pretend a preference enforces privacy`() {
        val request = LocalVoiceInput.request(Locale.forLanguageTag("sw-TZ"))
        assertEquals("sw-TZ", request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertTrue(request.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        assertFalse(request.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))
        assertEquals(3, request.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0))
    }
}
