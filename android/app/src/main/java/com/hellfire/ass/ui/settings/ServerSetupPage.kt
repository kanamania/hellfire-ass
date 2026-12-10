package com.hellfire.ass.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.hellfire.ass.BuildConfig
import com.hellfire.ass.R
import com.hellfire.ass.communications.Accounts
import com.hellfire.ass.communications.GatewayAdapter
import com.hellfire.ass.provision.*
import com.hellfire.ass.sync.ServerDomain
import com.hellfire.ass.sync.WebSync
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private val stepLabels = mapOf(
    "connect" to R.string.ui_server_step_connect, "key" to R.string.ui_server_step_key, "code" to R.string.ui_server_step_code,
    "secrets" to R.string.ui_server_step_secrets, "envfiles" to R.string.ui_server_step_envfiles, "packages" to R.string.ui_server_step_packages,
    "node" to R.string.ui_server_step_node, "postgres" to R.string.ui_server_step_postgres, "deps" to R.string.ui_server_step_deps,
    "units" to R.string.ui_server_step_units, "nginx" to R.string.ui_server_step_nginx, "cert" to R.string.ui_server_step_cert,
    "health" to R.string.ui_server_step_health, "pair" to R.string.ui_server_step_pair,
)

/** Settings › Server: set the owner's server up from the phone over SSH, and rotate its tokens. */
@Composable
fun ServerSetupPage() {
    val app = LocalEnv.current.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf(ServerLink.get(app, "host")) }
    var port by remember { mutableStateOf(ServerLink.port(app).toString()) }
    var user by remember { mutableStateOf(ServerLink.get(app, "user")) }
    var repoUrl by remember { mutableStateOf(ServerLink.get(app, "repo_url", Remote.DEFAULT_REPO)) }
    var repoDir by remember { mutableStateOf(ServerLink.get(app, "repo_dir", Remote.DEFAULT_DIR)) }
    var domain by remember { mutableStateOf(ServerDomain.get(app)) }
    var email by remember { mutableStateOf("") }
    var installPackages by remember { mutableStateOf(!ServerLink.hasKey(app)) }
    var getCert by remember { mutableStateOf(true) }
    var whatsapp by remember { mutableStateOf(true) }
    var telegram by remember { mutableStateOf(false) }
    var apiId by remember { mutableStateOf("") }
    var apiHash by remember { mutableStateOf("") }
    var web1 by remember { mutableStateOf("") }
    var web2 by remember { mutableStateOf("") }
    var serverPassword by remember { mutableStateOf("") }
    var sudo by remember { mutableStateOf("") }
    var regenerate by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<ProvisionState?>(null) }
    var running by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var trust by remember { mutableStateOf<Pair<String, CompletableFuture<Boolean>>?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var session by remember { mutableStateOf<SshSession?>(null) }
    var gateways by remember { mutableStateOf(Accounts.gateways(app.secrets)) }

    /** Blocks the connection thread until the owner answers the host-key dialog. */
    fun confirmHostKey(fingerprint: String): Boolean {
        val answer = CompletableFuture<Boolean>()
        trust = fingerprint to answer
        return try { answer.get(180, TimeUnit.SECONDS) } catch (e: Exception) { false } finally { trust = null }
    }
    fun sshPort() = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val passwordsOk = web1 == web2 && (web1.isEmpty() || web1.length >= PasswordHash.MIN_LENGTH)
    val formOk = host.isNotBlank() && sshPort() != null && user.isNotBlank() && ServerDomain.parse(domain) != null && passwordsOk && sudo.isNotEmpty() &&
        (!telegram || (apiId.isNotBlank() && apiHash.isNotBlank()))

    fun start() {
        val request = ProvisionRequest(host.trim(), sshPort() ?: 22, user.trim(), repoUrl.trim(), repoDir.trim(), ServerDomain.parse(domain) ?: domain, email.trim().ifEmpty { null },
            installPackages, getCert, EnvInputs(whatsapp, telegram, apiId, apiHash, null, regenerate), web1.ifEmpty { null })
        val firstPassword = serverPassword.ifEmpty { null }; val sudoPassword = sudo
        serverPassword = ""; sudo = ""; web1 = ""; web2 = ""
        running = true; message = null; state = ProvisionState()
        ServerLink.saveForm(app, request.repoUrl, request.repoDir)
        job = scope.launch(Dispatchers.IO) {
            try {
                val link = ServerLink.connect(app, request.host, request.port, request.user, firstPassword, ::confirmHostKey)
                session = link.session
                val ok = link.session.use {
                    ProvisionFlow(it, BuildConfig.GIT_COMMIT, GatewayAdapter(app).publicKey(), sudoPassword, link.installKey, { s -> state = s },
                        { input -> runBlocking { Pairing.apply(app, input) } }).run(request)
                }
                if (ok) message = context.getString(R.string.ui_server_done)
                gateways = Accounts.gateways(app.secrets)
            } catch (e: CancellationException) { message = context.getString(R.string.ui_server_cancelled) }
            catch (e: Exception) { message = e.message ?: context.getString(R.string.ui_server_cancelled) }
            running = false; session = null
        }
    }

    fun rotate(target: Rotator.Target, transport: String?) {
        val sudoPassword = sudo; sudo = ""
        running = true; message = null
        job = scope.launch(Dispatchers.IO) {
            try {
                val link = ServerLink.connect(app, host.trim(), sshPort() ?: 22, user.trim(), null, ::confirmHostKey)
                session = link.session
                val account = transport?.let { t -> Accounts.gateways(app.secrets).firstOrNull { Accounts.transport(it) == t } }
                val web = if (transport == null) app.secrets.read(WebSync.CONFIG) else null
                val probe = if (account != null) account.getString("url").trimEnd('/') + "/device/events" else web?.getString("url")?.trimEnd('/') + "/api/sync/state"
                val outcome = link.session.use {
                    val dir = Remote.resolveDir(it, repoDir.trim())
                    Rotator(it, sudoPassword, ServerLink::accepts).rotate(target, dir, probe) { new ->
                        runBlocking { Pairing.rotated(app, transport, account?.optString("token"), new) }
                    }
                }
                message = context.getString(when (outcome) {
                    Rotator.Outcome.ROTATED -> R.string.ui_server_rotated
                    Rotator.Outcome.ROLLED_BACK -> R.string.ui_server_rolled_back
                    Rotator.Outcome.ROLLBACK_FAILED -> R.string.ui_server_rollback_failed
                })
            } catch (e: CancellationException) { message = context.getString(R.string.ui_server_cancelled) }
            catch (e: Exception) { message = e.message ?: context.getString(R.string.ui_server_cancelled) }
            running = false; session = null
        }
    }

    PushedPage(stringResource(R.string.ui_server), breadcrumb = "Settings") {
        message?.let { Banner(it, if (state?.error != null) Tone.Info else Tone.Success, null) }
        Note(stringResource(R.string.ui_server_intro))
        SectionCard(stringResource(R.string.ui_server_setup_title)) {
            HfTextField(host, { host = it.trim() }, stringResource(R.string.ui_server_host), enabled = !running)
            HfTextField(port, { port = it.filter(Char::isDigit) }, stringResource(R.string.ui_server_port), number = true, enabled = !running)
            HfTextField(user, { user = it.trim() }, stringResource(R.string.ui_server_user), enabled = !running)
            HfTextField(serverPassword, { serverPassword = it }, stringResource(R.string.ui_server_password), password = true, enabled = !running,
                supporting = stringResource(R.string.ui_server_password_hint))
            HfTextField(sudo, { sudo = it }, stringResource(R.string.ui_server_sudo), password = true, enabled = !running, supporting = stringResource(R.string.ui_server_sudo_hint))
            HfTextField(repoUrl, { repoUrl = it.trim() }, stringResource(R.string.ui_server_repo), enabled = !running)
            HfTextField(repoDir, { repoDir = it.trim() }, stringResource(R.string.ui_server_repo_dir), enabled = !running)
            HfTextField(domain, { domain = it.trim() }, stringResource(R.string.ui_server_domain), enabled = !running, supporting = stringResource(R.string.ui_server_domain_hint))
            HfTextField(email, { email = it.trim() }, stringResource(R.string.ui_server_email), enabled = !running)
            CheckRow(stringResource(R.string.ui_server_install_packages), installPackages, { installPackages = it })
            CheckRow(stringResource(R.string.ui_server_get_cert), getCert, { getCert = it })
            SwitchRow(stringResource(R.string.ui_server_whatsapp), whatsapp, { whatsapp = it }, enabled = !running)
            SwitchRow(stringResource(R.string.ui_server_telegram), telegram, { telegram = it }, enabled = !running)
            if (telegram) {
                HfTextField(apiId, { apiId = it.trim() }, stringResource(R.string.ui_server_api_id), number = true, enabled = !running)
                HfTextField(apiHash, { apiHash = it.trim() }, stringResource(R.string.ui_server_api_hash), password = true, enabled = !running)
            }
            HfTextField(web1, { web1 = it }, stringResource(R.string.ui_server_web_password), password = true, enabled = !running, supporting = stringResource(R.string.ui_server_web_password_hint))
            HfTextField(web2, { web2 = it }, stringResource(R.string.ui_server_web_password2), password = true, enabled = !running,
                supporting = if (passwordsOk) null else stringResource(R.string.ui_server_password_problem))
            CheckRow(stringResource(R.string.ui_server_regenerate), regenerate, { regenerate = it })
            Note(stringResource(R.string.ui_server_privacy))
            PrimaryButton(stringResource(if (state == null) R.string.ui_server_run else R.string.ui_server_run_again), { start() }, Modifier.fillMaxWidth(), enabled = !running && formOk)
            if (running) SecondaryButton(stringResource(R.string.ui_cancel), { job?.cancel(); session?.close() }, Modifier.fillMaxWidth())
            QuietButton(stringResource(R.string.ui_server_forget_key), { ServerLink.forgetHostKey(app); message = null }, Modifier.fillMaxWidth(), enabled = !running)
        }
        state?.let { s ->
            SectionCard(stringResource(R.string.ui_server_progress)) {
                s.steps.forEach { step ->
                    val mark = when (step.status) { StepStatus.OK -> "✓"; StepStatus.FAILED -> "✗"; StepStatus.RUNNING -> "…"; StepStatus.SKIPPED -> "–"; StepStatus.PENDING -> "·" }
                    Note("$mark ${stringResource(stepLabels.getValue(step.name))}" + step.message.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty())
                }
                s.warnings.forEach { Banner(it, Tone.Info, null) }
                s.error?.let { Banner(stringResource(R.string.ui_server_failed, it), Tone.Info, null) }
                if (s.log.isNotEmpty()) Note(s.log.takeLast(40).joinToString("\n"))
            }
        }
        SectionCard(stringResource(R.string.ui_server_rotate_title)) {
            Note(stringResource(R.string.ui_server_rotate_note))
            HfTextField(sudo, { sudo = it }, stringResource(R.string.ui_server_sudo), password = true, enabled = !running)
            val ready = !running && sudo.isNotEmpty() && host.isNotBlank() && user.isNotBlank() && ServerLink.hasKey(app)
            if (gateways.any { Accounts.transport(it) == "web" }) SecondaryButton(stringResource(R.string.ui_server_rotate_whatsapp), { rotate(Rotator.WHATSAPP, "web") }, Modifier.fillMaxWidth(), enabled = ready)
            if (gateways.any { Accounts.transport(it) == "telegram" }) SecondaryButton(stringResource(R.string.ui_server_rotate_telegram), { rotate(Rotator.TELEGRAM, "telegram") }, Modifier.fillMaxWidth(), enabled = ready)
            SecondaryButton(stringResource(R.string.ui_server_rotate_web), { rotate(Rotator.WEB, null) }, Modifier.fillMaxWidth(), enabled = ready)
        }
    }
    trust?.let { (fingerprint, answer) ->
        ConfirmDialog(stringResource(R.string.ui_server_trust_title), stringResource(R.string.ui_server_trust_text, fingerprint), stringResource(R.string.ui_server_trust_yes),
            onConfirm = { answer.complete(true) }, onDismiss = { answer.complete(false) })
    }
}
