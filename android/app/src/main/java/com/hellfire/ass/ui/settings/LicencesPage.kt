package com.hellfire.ass.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hellfire.ass.R
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One third-party component the app ships. [modules] are the `group:artifact` coordinates from gradle/libs.versions.toml it covers
 * (checked by LicencesTest); [texts] are asset paths of the licence or notice text, which stays in English.
 */
class Licence(
    val name: String, val modules: List<String>, val version: String, val licence: String, val texts: List<String> = emptyList(),
    val url: String? = null, @StringRes val note: Int? = null,
)

private const val L = "licenses/"
private const val APACHE = L + "Apache-2.0.txt"

/** Hand-maintained. When a runtime dependency is added or its version changes, update this list; LicencesTest fails until it matches. */
object Licences {
    val libraries = listOf(
        Licence("Qualcomm QNN runtime (HTP libraries)", listOf("com.qualcomm.qti:qnn-runtime"), "2.53.0", "Qualcomm AI Stack License",
            listOf(L + "Qualcomm-AI-Stack-License.txt", L + "Qualcomm-qnn-runtime-NOTICE.txt"), note = R.string.lic_note_qualcomm),
        Licence("LiteRT NPU runtime for Qualcomm", listOf("com.google.ai.edge.litert:litert-npu-runtime-qualcomm"), "2.3.2", "Apache License 2.0", listOf(APACHE)),
        Licence("LiteRT-LM", listOf("com.google.ai.edge.litertlm:litertlm-android"), "0.12.0", "Apache License 2.0", listOf(APACHE)),
        Licence("MediaPipe Tasks Text", listOf("com.google.mediapipe:tasks-text"), "0.10.26", "Apache License 2.0", listOf(APACHE)),
        Licence("ONNX Runtime", listOf("com.microsoft.onnxruntime:onnxruntime-android"), "1.31.1", "MIT License", listOf(L + "MIT-onnxruntime.txt")),
        Licence("Bouncy Castle (bcprov)", listOf("org.bouncycastle:bcprov-jdk18on"), "1.87", "Bouncy Castle Licence (MIT-style)", listOf(L + "BouncyCastle-MIT.txt"), "https://www.bouncycastle.org/licence.html"),
        Licence("JSch (mwiede fork)", listOf("com.github.mwiede:jsch"), "2.28.9", "BSD-3-Clause, with JZlib (BSD) and jBCrypt (ISC) parts", listOf(L + "JSch-licences.txt")),
        Licence("SQLCipher for Android", listOf("net.zetetic:sqlcipher-android"), "4.20.0", "BSD-style (Zetetic)", listOf(L + "SQLCipher-BSD.txt"), "https://www.zetetic.net/sqlcipher/license/"),
        Licence("Android JavaMail and Activation", listOf("com.sun.mail:android-mail", "com.sun.mail:android-activation"), "1.6.8",
            "EPL 2.0 or GPL 2.0 with Classpath Exception (used under EPL 2.0)", listOf(L + "EPL-2.0.txt"), "https://github.com/eclipse-ee4j/mail"),
        Licence("Google Play services Location", listOf("com.google.android.gms:play-services-location"), "21.4.0", "Android Software Development Kit License", url = "https://developer.android.com/studio/terms.html"),
        Licence("Google Play services Auth", listOf("com.google.android.gms:play-services-auth"), "22.0.0", "Android Software Development Kit License", url = "https://developer.android.com/studio/terms.html"),
        Licence("ML Kit Text Recognition", listOf("com.google.mlkit:text-recognition"), "16.0.1", "ML Kit Terms of Service", url = "https://developers.google.com/ml-kit/terms"),
        Licence("ML Kit Image Labeling", listOf("com.google.mlkit:image-labeling"), "17.0.9", "ML Kit Terms of Service", url = "https://developers.google.com/ml-kit/terms"),
        Licence("ML Kit Barcode Scanning", listOf("com.google.mlkit:barcode-scanning"), "17.3.0", "ML Kit Terms of Service", url = "https://developers.google.com/ml-kit/terms"),
        Licence("AndroidX Camera", listOf("androidx.camera:camera-camera2", "androidx.camera:camera-lifecycle"), "1.5.3", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX Lifecycle", listOf("androidx.lifecycle:lifecycle-service", "androidx.lifecycle:lifecycle-runtime-compose"), "2.9.4", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX WorkManager", listOf("androidx.work:work-runtime-ktx"), "2.10.5", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX Core", listOf("androidx.core:core"), "1.15.0", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX Activity Compose", listOf("androidx.activity:activity-compose"), "1.11.0", "Apache License 2.0", listOf(APACHE)),
        Licence("Jetpack Compose BOM", listOf("androidx.compose:compose-bom"), "2025.10.00", "Apache License 2.0", listOf(APACHE)),
        Licence("Jetpack Compose UI and Material 3", listOf("androidx.compose.ui:ui", "androidx.compose.material3:material3"), "1.9.3 / 1.4.0 (from the BOM)", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX Room", listOf("androidx.room:room-runtime"), "2.8.4", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX AppFunctions", listOf("androidx.appfunctions:appfunctions"), "1.0.0", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX Glance", listOf("androidx.glance:glance-appwidget", "androidx.glance:glance-material3"), "1.1.1", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX Media3", listOf("androidx.media3:media3-exoplayer", "androidx.media3:media3-ui", "androidx.media3:media3-session", "androidx.media3:media3-transformer"), "1.11.1", "Apache License 2.0", listOf(APACHE)),
        Licence("AndroidX ExifInterface", listOf("androidx.exifinterface:exifinterface"), "1.4.2", "Apache License 2.0", listOf(APACHE)),
        Licence("kotlinx.coroutines", listOf("org.jetbrains.kotlinx:kotlinx-coroutines-android"), "1.10.2", "Apache License 2.0", listOf(APACHE)),
    )

    /** Shipped but not Gradle dependencies: the native speech code, the bundled fonts, and the terms of models the owner downloads. */
    val others = listOf(
        Licence("whisper.cpp / ggml", emptyList(), "1.9.5", "MIT License", listOf("whisper-LICENSE")),
        Licence("Inter (font)", emptyList(), "", "SIL Open Font License 1.1", listOf(L + "OFL-Inter.txt")),
        Licence("Space Grotesk (font)", emptyList(), "", "SIL Open Font License 1.1", listOf(L + "OFL-SpaceGrotesk.txt")),
        Licence("Gemma models (downloaded, not shipped)", emptyList(), "", "Gemma Terms of Use", url = "https://ai.google.dev/gemma/terms", note = R.string.lic_note_gemma),
    )
}

/** Settings › Open-source licences: a plain list; the licence text of an entry opens inline. */
@Composable
fun LicencesPage() {
    PushedPage(stringResource(R.string.lic_title), breadcrumb = stringResource(R.string.ui_settings)) {
        Note(stringResource(R.string.lic_intro))
        (Licences.libraries + Licences.others).forEach { LicenceCard(it) }
        Note(stringResource(R.string.lic_footer))
    }
}

@Composable
private fun LicenceCard(item: Licence) {
    var open by remember { mutableStateOf(false) }
    SectionCard(item.name) {
        Note(listOf(item.version, item.licence).filter { it.isNotBlank() }.joinToString(" · "))
        item.modules.forEach { Note(it) }
        item.url?.let { Note(it) }
        item.note?.let { Note(stringResource(it)) }
        if (item.texts.isNotEmpty()) QuietButton(stringResource(if (open) R.string.lic_hide else R.string.lic_show), { open = !open })
        if (open) item.texts.forEach { LicenceText(it) }
    }
}

@Composable
private fun LicenceText(asset: String) {
    val context = LocalContext.current
    val text by produceState<String?>(null, asset) {
        value = withContext(Dispatchers.IO) { runCatching { context.assets.open(asset).bufferedReader().use { it.readText() } }.getOrNull() ?: "" }
    }
    // Paragraph by paragraph: one very tall Text for a 130 KB notice file is slow to lay out.
    text?.split("\n\n")?.forEach { Text(it.trim('\n'), style = Hf.type.rowSubtitle, modifier = Modifier.padding(top = 6.dp)) }
}
