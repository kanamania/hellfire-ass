package com.hellfire.ass

import android.Manifest
import android.os.CancellationSignal
import android.hardware.biometrics.BiometricPrompt
import android.hardware.biometrics.BiometricManager.Authenticators
import android.app.KeyguardManager
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import com.hellfire.ass.security.AppLock
import com.hellfire.ass.security.AppLockSession
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.hellfire.ass.ui.UiLanguage
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.ReportDrawnWhen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import com.hellfire.ass.assistant.HellFireVoiceService
import com.hellfire.ass.notifications.HellFireNotificationListener
import com.hellfire.ass.player.PipControls
import com.hellfire.ass.player.PlaybackFlags
import com.hellfire.ass.player.PlaybackLogic
import com.hellfire.ass.player.PresentationEvent
import com.hellfire.ass.ui.HellFireRoot
import com.hellfire.ass.ui.MainTab
import com.hellfire.ass.ui.PermissionActions
import com.hellfire.ass.sms.SmsCaptureSettings
import com.hellfire.ass.sms.SmsSyncWorker
import androidx.work.WorkManager
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.hellfire.ass.calendar.CalendarLinks
import com.hellfire.ass.tasks.TaskScheduler
import com.hellfire.ass.ui.SharedContent
import com.hellfire.ass.ui.components.PrimaryButton
import com.hellfire.ass.ui.theme.HellFireTheme

class MainActivity : ComponentActivity() {
    private val lockSession = AppLockSession()
    private var lockEnabled by mutableStateOf(false)
    private var locked by mutableStateOf(true)
    private var authentication: CancellationSignal? = null
    private var lockMessage by mutableStateOf("")
    private var permissions by mutableStateOf(PermissionStatus())
    private var message by mutableStateOf<String?>(null)
    private var schedulerRestored = false
    private var alertsBlocked = false
    private var deepLink by mutableStateOf<Uri?>(null)
    private fun t(id: Int) = UiLanguage.context(this).getString(id)
    private val requestPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        refreshStatus()
        val microphone = result[Manifest.permission.RECORD_AUDIO]
        val notifications = result[Manifest.permission.POST_NOTIFICATIONS]
        message = when {
            microphone == true -> t(R.string.main_mic_ready)
            microphone == false -> t(R.string.main_mic_denied)
            notifications == true -> t(R.string.main_notifications_allowed)
            else -> t(R.string.main_notifications_denied)
        }
    }
    private val requestSms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val app = application as HellFireApp
        if (!SmsCaptureSettings.setEnabled(app, SmsCaptureSettings.canRead(app))) {
            SmsCaptureSettings.setEnabled(app, false)
            message = t(R.string.main_sms_consent_failed)
            refreshStatus()
            return@registerForActivityResult
        }
        app.refreshSmsCapture()
        refreshStatus()
        message = if (permissions.smsRead) t(R.string.main_sms_enabled)
            else t(R.string.main_sms_not_granted)
    }
    private val requestRole = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { refreshStatus() }
    private val pipScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Debug builds allow screenshots so UI work can be checked over adb; release builds keep them blocked.
        if (!BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        pipScope.launch {
            kotlinx.coroutines.flow.combine(PlaybackFlags.playing, PlaybackFlags.video, PlaybackFlags.presentation) { playing, video, presentation ->
                PlaybackLogic.shouldAutoEnterPip(video, playing, presentation)
            }.collect { syncPip(it) }
        }
        lockEnabled = AppLock.enabled(this)
        locked = lockSession.requiresUnlock(lockEnabled)
        deepLink = linkFor(intent)
        setContent {
            val storage by (application as HellFireApp).storageStatus.collectAsStateWithLifecycle()
            ReportDrawnWhen { !locked && storage == "READY" }
            val privateUi = rememberSaveableStateHolder()
            if (!locked) privateUi.SaveableStateProvider("private-ui") {
                HellFireRoot(
                    app = application as HellFireApp,
                    permissions = permissions,
                    actions = PermissionActions(
                        onAppLockChange = { authenticate(it) },
                        onRole = ::selectAssistant,
                        onSettings = ::openSettings,
                        onMicrophone = {
                            val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
                            requestPermissions.launch(needed.toTypedArray())
                        },
                        onNotifications = {
                            if (Build.VERSION.SDK_INT >= 33) requestPermissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                            else openSettings(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        },
                        onSmsEnable = {
                            requestSms.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS))
                        },
                        onSmsDisable = {
                            val saved = SmsCaptureSettings.setEnabled(this, false)
                            WorkManager.getInstance(this).cancelUniqueWork(SmsSyncWorker.WORK_NAME)
                            (application as HellFireApp).refreshSmsCapture()
                            refreshStatus()
                            message = if (saved) t(R.string.main_sms_disabled)
                                else t(R.string.main_sms_disable_unsaved)
                        },
                        onSession = {
                            if (permissions.voiceServiceActive) {
                                try { startLocalVoiceInteraction(Bundle()) }
                                catch (caught: Exception) { Diagnostics.warn(caught); message = t(R.string.main_session_unavailable) }
                            } else message = t(R.string.main_select_assistant)
                        },
                    ),
                    initialTab = MainTab.Home,
                    deepLink = deepLink,
                    onDeepLinkHandled = { deepLink = null },
                    message = message,
                    onMessageShown = { message = null },
                )
            } else {
                HellFireTheme {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(stringResource(R.string.main_locked_title), style = MaterialTheme.typography.headlineMedium)
                            Text(stringResource(R.string.main_locked_body))
                            PrimaryButton(stringResource(R.string.main_unlock), { authenticate() })
                            Text(lockMessage)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLink = linkFor(intent)
    }

    /**
     * Deep links come from widgets and reminder notifications, which address this (unexported) activity directly.
     * Intents through the exported launcher alias come from other apps or the system, so their data is ignored.
     */
    private fun linkFor(intent: Intent?): Uri? = when {
        intent?.component?.className == MainActivity::class.java.name && intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE) -> {
            SharedContent.intent = Intent(intent)
            Uri.parse("hellfire://share")
        }
        CalendarLinks.external(intent) != null -> CalendarLinks.external(intent)
        intent?.action == Intent.ACTION_ASSIST -> Uri.parse("hellfire://ask")
        intent?.data?.scheme == "hellfire" && intent.component?.className == MainActivity::class.java.name -> intent.data
        else -> null
    }

    override fun onResume() {
        super.onResume(); refreshStatus()
        LauncherShortcuts.publish(this)
        com.hellfire.ass.insights.AppPresence.resumed(this, System.currentTimeMillis())
        val app = application as HellFireApp
        app.refreshSmsCapture()
        // Re-arm alarms as soon as the owner re-enables notifications or the alarm channel, not at the next maintenance run.
        val notices = getSystemService(android.app.NotificationManager::class.java)
        val blockedNow = !notices.areNotificationsEnabled() ||
            notices.getNotificationChannel(com.hellfire.ass.tasks.TaskAlerts.ALARM)?.importance == android.app.NotificationManager.IMPORTANCE_NONE
        val reenabled = alertsBlocked && !blockedNow
        alertsBlocked = blockedNow
        if (!schedulerRestored || reenabled) {
            schedulerRestored = true
            app.captureScope.launch { runCatching { TaskScheduler.restore(app) }; runCatching { com.hellfire.ass.sharing.ShareSession.cleanup(app) } }
        }
    }
    @Suppress("DEPRECATION")
    private fun authenticate(enable: Boolean? = null) {
        if (authentication != null) return
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            lockMessage = t(R.string.main_set_device_lock)
            message = lockMessage
            return
        }
        val signal = CancellationSignal()
        authentication = signal
        val builder = BiometricPrompt.Builder(this)
            .setTitle(if (enable == null) t(R.string.main_unlock) else t(R.string.main_confirm_lock_change))
            .setDescription(t(R.string.main_biometric_description))
        if (Build.VERSION.SDK_INT >= 30) builder.setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
        else builder.setDeviceCredentialAllowed(true)
        try {
            builder.build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (authentication !== signal) return
                    authentication = null
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
                    try {
                        if (enable != null) AppLock.setEnabled(this@MainActivity, enable)
                        lockEnabled = AppLock.enabled(this@MainActivity)
                        refreshStatus()
                        lockSession.authenticate()
                        locked = lockSession.requiresUnlock(lockEnabled)
                        lockMessage = ""
                        message = if (lockEnabled) t(R.string.main_lock_enabled) else t(R.string.main_lock_disabled)
                    } catch (caught: Exception) { Diagnostics.warn(caught); lockMessage = t(R.string.main_lock_save_failed); message = lockMessage }
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (authentication !== signal) return
                    authentication = null
                    lockMessage = t(R.string.main_auth_cancelled)
                    message = lockMessage
                }
            })
        } catch (caught: Exception) { Diagnostics.warn(caught);
            authentication = null
            lockMessage = t(R.string.main_auth_failed_start)
            message = lockMessage
        }
    }

    override fun onUserLeaveHint() {
        if (PlaybackLogic.shouldAutoEnterPip(PlaybackFlags.video.value, PlaybackFlags.playing.value, PlaybackFlags.presentation.value)) {
            val entered = runCatching { enterPictureInPictureMode(PipControls.params(this, true, true)) }.getOrDefault(false)
            PlaybackFlags.present(if (entered) PresentationEvent.ENTER_PIP else PresentationEvent.PIP_REFUSED)
        }
        super.onUserLeaveHint()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) PlaybackFlags.present(PresentationEvent.ENTER_PIP)
        else PlaybackFlags.present(PresentationEvent.LEAVE_PIP)
    }

    private fun syncPip(autoEnter: Boolean) {
        if (Build.VERSION.SDK_INT >= 31 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            runCatching { setPictureInPictureParams(PipControls.params(this, autoEnter, PlaybackFlags.playing.value)) }
        }
    }

    override fun onStop() {
        lockSession.lock()
        locked = lockSession.requiresUnlock(lockEnabled)
        if (isLocalVoiceInteractionSupported) stopLocalVoiceInteraction()
        com.hellfire.ass.insights.AppPresence.stopped(this, System.currentTimeMillis())
        super.onStop()
    }

    override fun onDestroy() {
        pipScope.cancel()
        val pending = authentication
        authentication = null
        pending?.cancel()
        super.onDestroy()
    }

    private fun refreshStatus() {
        val roles = getSystemService(RoleManager::class.java)
        val notifications = getSystemService(NotificationManager::class.java)
        permissions = PermissionStatus(
            appLockEnabled = lockEnabled,
            roleAvailable = roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT),
            roleHeld = roles.isRoleHeld(RoleManager.ROLE_ASSISTANT),
            voiceServiceActive = VoiceInteractionService.isActiveService(this, ComponentName(this, HellFireVoiceService::class.java)),
            notificationAccess = notifications.isNotificationListenerAccessGranted(ComponentName(this, HellFireNotificationListener::class.java)),
            notificationPosting = notifications.areNotificationsEnabled(),
            smsRead = SmsCaptureSettings.canRead(this),
            smsReceive = checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED,
            smsEnabled = SmsCaptureSettings.enabled(this),
            microphone = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            exactAlarm = if (Build.VERSION.SDK_INT >= 31) getSystemService(AlarmManager::class.java).canScheduleExactAlarms() else null,
            batteryExempt = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
        )
    }

    private fun selectAssistant() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
            try { requestRole.launch(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)); return }
            catch (caught: Exception) { Diagnostics.warn(caught); message = t(R.string.main_role_unavailable) }
        }
        openSettings(Settings.ACTION_VOICE_INPUT_SETTINGS)
    }

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action).apply {
                if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS || action == Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) data = Uri.parse("package:$packageName")
                if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            })
        } catch (caught: Exception) { Diagnostics.warn(caught);
            message = t(R.string.main_settings_unavailable)
        }
    }
}

data class PermissionStatus(
    val appLockEnabled: Boolean = false,
    val roleAvailable: Boolean = false,
    val roleHeld: Boolean = false,
    val voiceServiceActive: Boolean = false,
    val notificationAccess: Boolean = false,
    val notificationPosting: Boolean = false,
    val smsRead: Boolean = false,
    val smsReceive: Boolean = false,
    val smsEnabled: Boolean = false,
    val microphone: Boolean = false,
    val exactAlarm: Boolean? = null,
    val batteryExempt: Boolean = false,
)
