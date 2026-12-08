package com.hellfire.ass

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.hellfire.ass.ui.UiLanguage
import com.hellfire.ass.widgets.RecordActivity

/**
 * Long-press launcher shortcuts. Recording opens the same consent sheet as the Record widget, so it never starts silently.
 * Republished when the app opens so the labels follow the chosen language.
 */
object LauncherShortcuts {
    fun publish(app: Context) {
        val text = UiLanguage.context(app)
        fun link(id: String, label: Int, uri: String) = shortcut(app, id, text.getString(label),
            Intent(Intent.ACTION_VIEW, Uri.parse(uri), app, MainActivity::class.java))
        runCatching {
            ShortcutManagerCompat.setDynamicShortcuts(app, listOf(
                link("ask", R.string.shortcut_ask, "hellfire://ask"),
                shortcut(app, "record", text.getString(R.string.shortcut_record), Intent(Intent.ACTION_VIEW, null, app, RecordActivity::class.java)),
                link("reminder", R.string.shortcut_reminder, "hellfire://tasks/new"),
                link("money", R.string.shortcut_money, "hellfire://money"),
            ))
        }
    }

    private fun shortcut(app: Context, id: String, label: String, intent: Intent) = ShortcutInfoCompat.Builder(app, id)
        .setShortLabel(label).setIcon(IconCompat.createWithResource(app, R.drawable.ic_hellfire)).setIntent(intent).build()
}
