/*
 * MainActivity.kt: the app's two pages (home and settings), built in code, and
 * what their buttons start. Whatever waits for the network or for the biometric
 * is a run: RunKeeper keeps it and reports to the page that is visible.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.FragmentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** A run of this app, as its pages begin it. */
private typealias PageRun = RunKeeper<MainActivity>.Run

/** The app's only activity. No screenshots and no preview in the list of recent apps (FLAG_SECURE). */
class MainActivity : FragmentActivity() {
    // What changes on the page that is shown now, while a run works.
    private var statusLine: TextView? = null
    private var cancelButton: Button? = null
    private val buttons = mutableListOf<Button>()
    private var content: ScrollView? = null

    // The fields of the settings page, while it is shown, and what it says about the biometric.
    private var settings: SettingsForm? = null
    private var biometricNotice: TextView? = null

    // The question of a run, and its window.
    private var question: Question? = null
    private var questionWindow: AlertDialog? = null

    /** The Back key on the settings page. On the home page Android does what it always does. */
    private val backToHome = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showHome()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        onBackPressedDispatcher.addCallback(this, backToHome)
        val worked = savedInstanceState?.getInt(WORKED) ?: 0
        if (worked != 0 && worked != Process.myPid()) {
            keeper.say("The app was closed before it could show how its last run ended. If that was a start, look at PiKVM's page before you start the NAS again: the passphrase can stand in the line of the prompt without Enter.")
        }
        val typed = savedInstanceState?.getBundle(TYPED)
        if (typed == null && AppStore.isConfigured(this)) showHome() else showSettings(typed)
    }

    override fun onStart() {
        super.onStart()
        showBiometricNotice() // the user may have been in Android's settings to set one up
        keeper.attach(this)
    }

    override fun onStop() {
        keeper.detach(this, rebuild = isChangingConfigurations)
        showQuestion(null) // closes only the window; with a page that Android builds anew the question comes back
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        settings?.let { outState.putBundle(TYPED, it.typed()) }
        if (keeper.state.running) outState.putInt(WORKED, Process.myPid())
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) keeper.close()
        super.onDestroy()
    }

    /** The home page: Start NAS, Stop NAS, Cancel, the status line and the tools. */
    private fun showHome() {
        val root = page()
        root.addView(title("NAS Start for PiKVM"))
        root.addView(subtitle("One tap to power on your NAS and unlock LUKS, or shut it down cleanly."))

        val configured = AppStore.isConfigured(this)
        val panel = card()
        panel.addView(label("STARTUP"))
        panel.addView(body("PiKVM HTTPS · certificate pinned\nStrong biometric protected · en-us keyboard"))
        panel.addView(newStatusLine())
        panel.addView(button("Start NAS", usable = configured) { startNas() }, matchWrap())
        panel.addView(button("Stop NAS", usable = configured) { confirmStopNas() }, matchWrap())
        panel.addView(newCancelButton(), matchWrap())
        root.addView(panel)

        val actions = card()
        actions.addView(label("TOOLS"))
        actions.addView(button("Test PiKVM connection") { testConnection() }, matchWrap())
        actions.addView(button("Show what PiKVM reads") { readScreen() }, matchWrap())
        actions.addView(button("Press power button (short)") { confirmPowerButton() }, matchWrap())
        actions.addView(button("Settings") { showSettings() }, matchWrap())
        actions.addView(button("About") { showAbout() }, matchWrap())
        root.addView(actions)

        root.addView(body("Keep the app open until it reports a result. It keeps the display on while it works: Android cuts the network of an app that is not visible."))
        root.addView(body("The LUKS passphrase is sent only after PiKVM OCR recognises a disk-unlock prompt. If the prompt is not recognised, the app stops without typing the passphrase."))
        root.addView(body("Security: this app pins the exact PiKVM HTTPS certificate and stores the LUKS passphrase encrypted with a biometric-bound Android Keystore key. Keep PiKVM reachable only from your trusted network or VPN, and its login switched on."))
        installPage()
    }

    /**
     * The settings page. Saving asks for the biometric; saved passwords are never shown again. [typed] is what stood in
     * the fields when Android took the page away.
     */
    private fun showSettings(typed: Bundle? = null) {
        val existing = AppStore.loadConfig(this)
        val root = page()
        backToHome.isEnabled = true
        root.addView(title("PiKVM setup"))
        root.addView(subtitle("Configure the local PiKVM address and protect your LUKS passphrase on this phone."))

        val panel = card()
        panel.addView(label("CONNECTION"))
        panel.addView(fieldLabel("PiKVM HTTPS address"))
        val urlInput = editField("https://192.168.1.50", existing?.baseUrl ?: "")
        panel.addView(urlInput, matchWrap())

        panel.addView(fieldLabel("TLS certificate SHA-256 fingerprint"))
        val pinInput = editField("64 hexadecimal characters", existing?.certificateSha256 ?: "")
        panel.addView(pinInput, matchWrap())
        panel.addView(button("Read from PiKVM") { readCertificate(urlInput.text.toString()) }, matchWrap())
        panel.addView(body("The SHA-256 fingerprint of PiKVM's HTTPS certificate (not the one of its public key). Tap \"Read from PiKVM\" while on your home Wi-Fi, then compare it with what PiKVM itself shows; the app names the command. Spaces and colons are fine."))

        panel.addView(fieldLabel("PiKVM user name (empty if PiKVM asks for no login)"))
        val pikvmUserInput = editField("e.g. admin", existing?.pikvmUser ?: "")
        panel.addView(pikvmUserInput, matchWrap())
        panel.addView(body("Its password has a field at the end of this page. Best keep PiKVM's login switched on: without it, everybody in your network can use the NAS's keyboard, screen and power button. The app cannot log in if PiKVM also asks for a one-time code."))

        panel.addView(fieldLabel("Extra text required in the LUKS prompt (optional)"))
        val markerInput = editField("e.g. unlock disk", existing?.extraPromptMarker ?: "")
        panel.addView(markerInput, matchWrap())
        panel.addView(body("The app types the passphrase only if the text on the NAS's screen ends with a question for a disk's passphrase, such as \"Please unlock disk …\" or \"Enter passphrase for /dev/…\". With an extra text, it must be a part of that question. Good are words that your prompt always has, such as \"unlock disk\". PiKVM often misreads the name of a disk: take it only if \"Show what PiKVM reads\" shows it right each time while the NAS waits at its prompt."))
        root.addView(panel)

        val sshPanel = card()
        sshPanel.addView(label("STOP NAS — SHUTDOWN OVER SSH"))
        val (savedAddress, savedPort) = NasSsh.splitTarget(existing?.nasSshTarget ?: "")
        val sshTargetInput = editField("e.g. 192.168.1.20", savedAddress)
        val sshPortInput = editField("22", savedPort).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        sshPanel.addView(LinearLayout(this).apply {
            gravity = Gravity.BOTTOM // the fields stay on one line if a large font breaks one of the names
            addView(namedField("NAS address (not PiKVM)", sshTargetInput), LinearLayout.LayoutParams(0, -2, 2f).apply { marginEnd = dp(8) })
            addView(namedField("SSH port", sshPortInput), LinearLayout.LayoutParams(0, -2, 1f))
        })
        sshPanel.addView(fieldLabel("NAS username"))
        val sshUserInput = editField("your Linux login name", existing?.nasSshUser ?: "")
        sshPanel.addView(sshUserInput, matchWrap())
        sshPanel.addView(fieldLabel("NAS SSH host key fingerprint"))
        val hostKeyInput = editField("SHA256:…", existing?.nasSshHostKey ?: "")
        sshPanel.addView(hostKeyInput, matchWrap())
        sshPanel.addView(button("Read from NAS") { readHostKey(NasSsh.joinTarget(sshTargetInput.text.toString(), sshPortInput.text.toString()), sshUserInput.text.toString().trim()) }, matchWrap())
        sshPanel.addView(body("Stop NAS logs in over SSH and runs \"sudo systemctl poweroff\", a normal clean shutdown. The user must be allowed to use sudo. Leave these fields empty if you do not want this."))
        root.addView(sshPanel)

        val secretsPanel = card()
        secretsPanel.addView(label("PASSWORDS — ENCRYPTED WITH STRONG BIOMETRIC"))
        secretsPanel.addView(fieldLabel("").also { biometricNotice = it })
        showBiometricNotice()
        if (typed?.getBoolean(SettingsForm.PASSWORDS_LOST) == true) {
            secretsPanel.addView(fieldLabel("Android has built this page anew. Type the passwords again: the app does not keep them."))
        }
        secretsPanel.addView(fieldLabel("LUKS passphrase"))
        val luksInput = editField("LUKS passphrase", password = true)
        secretsPanel.addView(luksInput, matchWrap())
        secretsPanel.addView(fieldLabel("NAS login password (for Stop NAS)"))
        val nasPasswordInput = editField("Leave empty if it is the same as the LUKS passphrase", password = true)
        secretsPanel.addView(nasPasswordInput, matchWrap())
        secretsPanel.addView(fieldLabel("PiKVM password (for the PiKVM user name above)"))
        val pikvmPasswordInput = editField("Leave empty if PiKVM asks for no login", password = true)
        secretsPanel.addView(pikvmPasswordInput, matchWrap())
        secretsPanel.addView(body("For safety, saved passwords are never shown here. Re-enter all of them whenever you save these settings. Do not send them to anyone or paste them into a chat."))
        root.addView(secretsPanel)

        val form = SettingsForm(
            address = urlInput, pin = pinInput, pikvmUser = pikvmUserInput, marker = markerInput,
            nasAddress = sshTargetInput, nasPort = sshPortInput, nasUser = sshUserInput, hostKey = hostKeyInput,
            luksPassphrase = luksInput, nasPassword = nasPasswordInput, pikvmPassword = pikvmPasswordInput
        )
        typed?.let { form.fill(it) }
        settings = form
        root.addView(button("Save securely") { save(form) }, matchWrap())
        root.addView(button("About") { showAbout() }, matchWrap())
        root.addView(newStatusLine())
        root.addView(newCancelButton(), matchWrap())
        root.addView(Button(this).apply {
            text = "Back"
            setOnClickListener { showHome() }
        }, matchWrap())
        root.addView(body("Important: the certificate fingerprint is the trust anchor for the connection. Do not accept a fingerprint supplied by an untrusted network or person. If the PiKVM certificate is renewed, verify and save the new fingerprint."))
        installPage()
    }

    /** The settings page says it as long as this phone cannot protect the passwords. */
    private fun showBiometricNotice() {
        val notice = biometricNotice ?: return
        val problem = SecureVault.problem(this)
        notice.text = problem
        notice.visibility = if (problem == null) View.GONE else View.VISIBLE
    }

    /** "Read from PiKVM": the fingerprint of the certificate that answers at [address]. */
    private fun readCertificate(address: String) {
        if (AppConfig.normalizeBaseUrl(address) == null) {
            showMessage("Enter the PiKVM address first, e.g. https://192.168.1.50")
            return
        }
        readRun("Reading the certificate of PiKVM…", "Could not read the certificate", { CertificateReader.readSha256(address) }) { page, read ->
            val saved = AppStore.loadConfig(page)?.certificateSha256.orEmpty()
            page.fillIn(
                read, saved, same = saved == read.filter { it != ':' }.lowercase(), field = page.settings?.pin,
                name = "PiKVM's certificate", change = "its certificate was renewed, or if this is another PiKVM",
                danger = "PiKVM's place, and would get the passphrase",
                check = "on PiKVM itself and compare:\nopenssl x509 -noout -fingerprint -sha256 -in /etc/kvmd/nginx/ssl/server.crt"
            )
        }
    }

    /** "Read from NAS": the SSH host key of the server that answers at [address]. */
    private fun readHostKey(address: String, user: String) {
        if (NasSsh.parseTarget(address) == null) {
            showMessage("Enter the NAS address first, e.g. 192.168.1.20. The SSH port is a number from 1 to 65535, or empty for 22.")
            return
        }
        readRun("Reading the SSH host key of the NAS…", "Could not read the host key", { NasSsh(address, user, "").readHostKey() }) { page, read ->
            val saved = AppStore.loadConfig(page)?.nasSshHostKey.orEmpty()
            page.fillIn(
                read.fingerprint, saved,
                same = NasSsh.normalizeFingerprint(saved) == NasSsh.normalizeFingerprint(read.fingerprint), field = page.settings?.hostKey,
                name = "the NAS's ${read.type} host key", change = "the NAS was installed again, or if this is another NAS",
                danger = "the NAS's place, and would get its password",
                check = "on the NAS itself and compare:\nssh-keygen -lf /etc/ssh/ssh_host_${page.sshKeyFileName(read.type)}_key.pub"
            )
        }
    }

    /** Begins a run of the settings page: what [read] returns goes to [show]. If it fails, a window says why. */
    private fun <T> readRun(message: String, failed: String, read: () -> T, show: (MainActivity, T) -> Unit) {
        val run = keeper.begin(message, cancelLabel = null) ?: return
        run.work(failed) {
            val result = runCatching(read)
            run.deliver { page ->
                result.onSuccess { show(page, it) }.onFailure { page.showMessage("$failed: ${textOf(it)}") }
            }
            "Ready"
        }
    }

    /**
     * Puts a fingerprint that was just read into its [field] and says how to check it. If [saved] is another one, the
     * user says which of the two shall stand there.
     */
    private fun fillIn(read: String, saved: String, same: Boolean, field: EditText?, name: String, change: String, danger: String, check: String) {
        if (field == null) return // the settings page was left meanwhile
        if (saved.isNotEmpty() && !same) {
            showWindow(
                "This is another one",
                "Read $name:\n\n$read\n\nThe app has saved another one. That is right if $change. Otherwise somebody else answers in $danger.\n\nTo find out, run this $check",
                yes = "Use the new one", no = "Keep the saved one"
            ) { useNew -> field.setText(if (useNew) read else saved) }
            return
        }
        field.setText(read)
        showMessage(
            if (same) "Read $name. It is the one that is saved already:\n\n$read"
            else "Read $name:\n\n$read\n\nTo verify it before you save, run this $check"
        )
    }

    /** "Save securely": checks the fields, asks for the biometric and saves everything. */
    private fun save(form: SettingsForm) {
        val config = form.config()
        val secrets = form.secrets()
        val mistake = config.validate() ?: secrets.validate(config.pikvmUser)
        if (mistake != null) return showMessage(mistake)
        val run = keeper.begin("Saving the settings…") ?: return
        val app = applicationContext
        val saved = "Settings saved securely on this phone." +
            if (config.shutdownConfigured && secrets.nasPassword.isEmpty()) "\n\nThe NAS password was left empty, so Stop NAS logs in with the LUKS passphrase." else ""
        SecureVault.encrypt(this, secrets.encode(), onSuccess = { encrypted ->
            // The settings page does not show the last message of a run. If this one fails, it needs a window.
            run.deliver { page -> page.showMessage(keeper.state.message) }
            run.work("Could not save the settings") {
                AppStore.save(app, config, encrypted)
                run.deliver { page ->
                    page.showHome()
                    page.showMessage(saved)
                }
                "Ready"
            }
        }, onError = { message -> run.end("Ready") { page -> page.showMessage(message) } })
    }

    /** Reads the NAS screen through PiKVM OCR. Never powers on or types anything. */
    private fun readScreen() = pikvmRun("Reading the NAS screen through PiKVM…", "Could not read the screen") { run, client, config ->
        val seen = client.readScreenOnce(config.extraPromptMarker)
        run.deliver { page -> page.showMessage(seen) }
        "Ready"
    }

    /** "Test PiKVM connection": certificate, login, OCR, keyboard layout and power light. Nothing happens on the NAS. */
    private fun testConnection() = pikvmRun("Testing PiKVM connection…", "Connection test failed") { _, client, _ ->
        val light = if (client.checkConnectionAndFeatures()) "on" else "off"
        "Connection verified. Certificate matches, OCR is enabled, and en-us keyboard mapping is available. PiKVM sees the NAS's power light $light. If that is wrong, the light is not connected to PiKVM, and the app cannot know whether the NAS is on."
    }

    /** "Stop NAS": asks whether the NAS shall really shut down. */
    private fun confirmStopNas() {
        val config = AppStore.loadConfig(this) ?: return showSettings()
        if (!config.shutdownConfigured) {
            showMessage("Stop NAS is not set up yet. In Settings, fill in the NAS address, username and SSH host key under \"Stop NAS\".")
            return
        }
        confirm(
            "Shut down the NAS?",
            "The NAS will run a normal Linux shutdown. Anything using it will be disconnected.",
            "Shut down"
        ) { stopNas() }
    }

    /** Shuts the NAS down over SSH, then watches its power light through PiKVM. [ShutdownRunner] does it in the background. */
    private fun stopNas() = unlockedRun("Preparing the shutdown…", "Stop NAS failed") { run, config, secrets ->
        val client = PiKvmClient(config, secrets.pikvmPassword)
        val ssh = NasSsh(config.nasSshTarget, config.nasSshUser, config.nasSshHostKey)
        run.onCancel = {
            client.breakOff()
            ssh.breakOff()
        }
        ShutdownRunner(
            client = client,
            ssh = ssh,
            password = secrets.effectiveNasPassword,
            cancelled = run.cancelled,
            ask = { run.ask(it) },
            onCommand = { run.cancelLabel("Stop watching") },
            status = { run.status(it) }
        ).shutDown()
    }

    /** "Press power button (short)": asks, then asks PiKVM to press it. */
    private fun confirmPowerButton() = confirm(
        "Press the NAS power button?",
        "A short press asks the NAS to shut down, the same as pressing the button on the case. OpenMediaVault ignores it unless you have changed that. PiKVM presses only if it sees the NAS's power light on.",
        "Press"
    ) {
        pikvmRun("Asking PiKVM to press the power button…", "Could not press the power button") { run, client, _ ->
            ShutdownRunner.pressPowerButton(client, run.cancelled)
        }
    }

    /** The middle of the host key's file name on the NAS: /etc/ssh/ssh_host_<this>_key.pub. */
    private fun sshKeyFileName(type: String): String = when {
        type.contains("ed25519") -> "ed25519"
        type.startsWith("ecdsa") -> "ecdsa"
        type.contains("rsa") -> "rsa"
        else -> "*"
    }

    /** "Start NAS": unlocks the passphrase and lets [StartupRunner] do the rest in the background. */
    private fun startNas() = unlockedRun("Preparing NAS startup…", "Startup stopped") { run, config, secrets ->
        val client = PiKvmClient(config, secrets.pikvmPassword)
        run.onCancel = { client.breakOff() }
        val runner = StartupRunner(
            client = client,
            config = config,
            passphrase = secrets.luksPassphrase,
            cancelled = run.cancelled,
            ask = { run.ask(it) },
            lastEnter = lastEnter,
            status = { run.status(it) }
        )
        runner.run()
    }

    /** Begins a run, asks for the biometric, then goes on with [task] in the background: it returns the last message. */
    private fun unlockedRun(message: String, failed: String, task: (PageRun, AppConfig, PiKvmSecrets) -> String) {
        val config = AppStore.loadConfig(this)
        val encrypted = AppStore.encryptedSecrets(this)
        if (config == null || encrypted == null) return showSettings()
        val run = keeper.begin(message) ?: return
        SecureVault.decrypt(this, encrypted, onSuccess = { bytes ->
            val secrets = runCatching { PiKvmSecrets.decode(bytes) }.getOrNull()
            bytes.fill(0)
            if (secrets == null) {
                run.end("Ready") { page -> page.showMessage("Could not read the saved passphrase. Re-enter it in Settings.") }
            } else {
                run.work(failed) { task(run, config, secrets) }
            }
        }, onError = { problem -> run.end("Ready") { page -> page.showMessage(problem) } })
    }

    /** The same for what only needs PiKVM: it asks for the biometric only if PiKVM's password is needed. */
    private fun pikvmRun(message: String, failed: String, task: (PageRun, PiKvmClient, AppConfig) -> String) {
        val config = AppStore.loadConfig(this) ?: return showSettings()
        val ask = { run: PageRun, client: PiKvmClient ->
            run.onCancel = { client.breakOff() }
            try {
                task(run, client, config)
            } catch (e: IOException) {
                if (run.cancelled.get()) throw InterruptedException("Cancelled.") else throw e
            }
        }
        if (config.pikvmUser.isEmpty()) {
            val run = keeper.begin(message) ?: return
            run.work(failed) { ask(run, PiKvmClient(config)) }
        } else {
            unlockedRun(message, failed) { run, _, secrets -> ask(run, PiKvmClient(config, secrets.pikvmPassword)) }
        }
    }

    /** Puts the state of the run on this page. While a run works, all its buttons wait, and the display stays on. */
    private fun showState(state: RunKeeper.State) {
        statusLine?.text = state.message
        // The settings page shows it only while a run works.
        statusLine?.visibility = if (state.running || settings == null) View.VISIBLE else View.GONE
        for (button in buttons) button.isEnabled = !state.running
        cancelButton?.text = state.cancelLabel
        cancelButton?.visibility = if (state.running && state.cancelLabel != null) View.VISIBLE else View.GONE
        content?.keepScreenOn = state.running && state.question == null
    }

    /** Opens the window with the question of the run, or closes it if nobody waits for an answer. */
    private fun showQuestion(asked: Question?) {
        if (asked === question) return
        questionWindow?.dismiss()
        question = asked
        questionWindow = asked?.let { open ->
            showWindow(open.title, open.text, open.yes, no = "Cancel") { yes -> keeper.answer(open, yes) }
        }
    }

    /** Asks before something that can switch the NAS off. If a run has begun meanwhile, [action] begins none. */
    private fun confirm(title: String, message: String, yes: String, action: () -> Unit) {
        if (keeper.state.running) return
        showWindow(title, message, yes, no = "Cancel") { agreed -> if (agreed) action() }
    }

    /**
     * What the app is, and its links and licence. It opens before setup too and contacts no server by itself: a tap on a
     * link opens the browser, and only a tap on "Look for a new version" asks GitHub.
     */
    private fun showAbout() {
        var about: AlertDialog? = null
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(4))
        }
        column.addView(body("Version " + BuildConfig.VERSION_NAME).apply { setPadding(0, dp(6), 0, 0) })
        column.addView(iconLabel("Look for a new version", R.drawable.ic_refresh).apply {
            typeface = Typeface.DEFAULT
            textSize = 15f
            setTextColor(Color.rgb(36, 92, 138)) // like the links
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setOnClickListener {
                about?.dismiss()
                lookForNewVersion()
            }
        })
        column.addView(body("An independent hobby project. Not made by the makers of PiKVM.").apply { textSize = 15f })
        column.addView(line())
        column.addView(iconLabel("Do you like the app?", R.drawable.ic_coffee))
        column.addView(linkText("", "Buy me a coffee on Ko-fi", "https://ko-fi.com/swiss_hoppy", "").apply { textSize = 15f })
        column.addView(line())
        column.addView(iconLabel("Manual, source code", R.drawable.ic_code))
        column.addView(linkText("", "Open the page on GitHub", PAGE, "").apply { textSize = 15f })
        column.addView(line())
        column.addView(
            linkText(
                "Copyright (C) 2026 The Swiss_Hoppy contributors. Free software under the ", "GNU GPL, version 3 or later",
                "$PAGE/blob/main/LICENSE", ", without any warranty."
            )
        )
        about = showWindow(
            "NAS Start for PiKVM", "", "Open-source licenses", "Close", content = ScrollView(this).apply { addView(column) }
        ) { open -> if (open) showLicenses() }
    }

    /** "Look for a new version": asks GitHub once and says what it has. */
    private fun lookForNewVersion() {
        val releases = ReleasePage()
        val run = keeper.begin("Looking for a new version on GitHub…") ?: return
        run.onCancel = { releases.breakOff() }
        run.work("Could not look for a new version") {
            val found = runCatching { releases.newest(BuildConfig.VERSION_NAME) }
            if (run.cancelled.get()) throw InterruptedException("Cancelled.")
            run.deliver { page ->
                found.onSuccess { page.showNewVersion(it) }
                    .onFailure { page.showMessage("Could not look for a new version. ${textOf(it)}") }
            }
            "Ready"
        }
    }

    /** What GitHub has: [found], or null if this version is the newest. Only "Install" goes on. */
    private fun showNewVersion(found: NewVersion?) {
        if (found == null) return showMessage("You have the newest version, ${BuildConfig.VERSION_NAME}.")
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(4))
        }
        column.addView(body("You have ${BuildConfig.VERSION_NAME}. The download is about ${found.megabytes} MB.").apply { textSize = 15f })
        column.addView(linkText("", "What has changed", "$PAGE/releases/tag/v${found.version}", "").apply { textSize = 15f })
        column.addView(body("Your settings and passwords stay on the phone.").apply { textSize = 15f })
        showWindow(
            "New version ${found.version}", "", "Install", no = "Not now", content = ScrollView(this).apply { addView(column) }
        ) { yes -> if (yes) install(found) }
    }

    /** Downloads the new version, then opens Android's question whether to install it. */
    private fun install(wanted: NewVersion) {
        val installer = UpdateInstaller(applicationContext)
        if (!installer.allowed()) return askForPermission()
        val releases = ReleasePage()
        val run = keeper.begin("Downloading version ${wanted.version}…") ?: return
        run.onCancel = { releases.breakOff() }
        run.work("Could not install the new version") {
            val question = runCatching {
                installer.prepare(wanted, releases) { run.status("Downloading version ${wanted.version}: $it %") }
            }
            if (run.cancelled.get()) throw InterruptedException("Cancelled. Nothing was installed.")
            run.deliver { page ->
                question.onSuccess { page.startActivity(it) }
                    .onFailure { page.showMessage("Could not install the new version. ${textOf(it)}") }
            }
            "Ready"
        }
    }

    /** Android lets the app install its new versions only after the user has allowed it, once, in Android's settings. */
    private fun askForPermission() {
        showWindow(
            "Android asks first",
            "Android has to allow NAS Start to install its new version. Allow it in the setting that opens, come back, and tap \"Look for a new version\" in About once more.\n\nYou can take the permission back after the update.",
            yes = "Open the setting", no = "Not now"
        ) { yes ->
            if (yes) try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (_: ActivityNotFoundException) {
                showMessage("This phone has no page for it. Search its settings for \"Install unknown apps\", or install the new version from the page on GitHub.")
            }
        }
    }

    /** Each selection opens a scrollable local copy in the same protected window as other messages. */
    private fun showLicenses() {
        val documents = linkedMapOf(
            "Third-party notices and licenses" to "THIRD-PARTY-NOTICES.txt",
            "NAS Start · GNU GPL v3" to "LICENSE",
            "Public Suffix List · Mozilla Public License 2.0" to "MPL-2.0.txt",
            "Kotlin math · Boost Software License 1.0" to "BSL-1.0.txt"
        )
        showWindow("Open-source licenses", "", "Close", documents = documents)
    }

    /** A message in a window with an OK button. */
    private fun showMessage(message: String) {
        showWindow("NAS Start", message, yes = "OK")
    }

    /**
     * Each window of the app: not in screenshots, like the pages. With [no] it is a question that needs a tap or the Back key.
     * It shows [message], or in its place a list of [documents] or the [content].
     */
    private fun showWindow(
        title: String, message: String, yes: String, no: String? = null,
        documents: Map<String, String>? = null, content: View? = null, onAnswer: (Boolean) -> Unit = {}
    ): AlertDialog {
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setPositiveButton(yes) { _, _ -> onAnswer(true) }
            .setOnCancelListener { onAnswer(false) }
        if (content != null) {
            builder.setView(content)
        } else if (documents == null) {
            builder.setMessage(message)
        } else {
            val titles = documents.keys.toTypedArray()
            builder.setItems(titles) { _, index ->
                val name = titles[index]
                val text = try {
                    assets.open("legal/${documents.getValue(name)}").bufferedReader().use { it.readText() }
                } catch (_: IOException) {
                    "Could not read this document. See the legal texts in the source ZIP for this version."
                }
                showWindow(name, text, "Back") { showLicenses() }
            }
        }
        if (no != null) builder.setNegativeButton(no) { _, _ -> onAnswer(false) }
        val dialog = builder.create()
        dialog.setCanceledOnTouchOutside(no == null)
        dialog.window?.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        dialog.show()
        return dialog
    }

    /** Starts a page: a column that scrolls and stays clear of the system's bars. [installPage] shows it. */
    private fun page(): LinearLayout {
        statusLine = null
        cancelButton = null
        buttons.clear()
        settings = null
        biometricNotice = null
        backToHome.isEnabled = false
        val scroll = ScrollView(this).apply {
            setFillViewport(true)
            setBackgroundColor(Color.rgb(244, 246, 248))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            // From Android 15 on, a page lies behind the bars, the camera and the keyboard. Older ones keep it clear of them.
            val covering = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) WindowInsetsCompat.Type.systemBars()
                else WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            val covered = insets.getInsets(covering)
            // A margin, no padding: only a page that gets smaller scrolls to the field in which somebody types.
            view.updateLayoutParams<ViewGroup.MarginLayoutParams> { setMargins(covered.left, covered.top, covered.right, covered.bottom) }
            insets
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }
        scroll.addView(column, FrameLayout.LayoutParams(-1, -2))
        return column.also { content = scroll }
    }

    /** A button that waits while a run works. Not [usable]: it waits until the app has its settings. */
    private fun button(text: String, usable: Boolean = true, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isEnabled = false
        setOnClickListener { onClick() }
        if (usable) buttons += this
    }

    /** The line with the message of the run; on the home page also the one of the last run. */
    private fun newStatusLine() = TextView(this).apply {
        textSize = 15f
        setTextColor(Color.rgb(42, 58, 72))
        setPadding(0, dp(18), 0, dp(10))
        statusLine = this
    }

    /** The button that cancels the run. It is there only while a run works that can be cancelled. */
    private fun newCancelButton() = Button(this).apply {
        visibility = View.GONE
        setOnClickListener { keeper.cancel() }
        cancelButton = this
    }

    /** The title of a page. */
    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 30f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(24, 39, 52))
        setPadding(0, dp(4), 0, dp(4))
    }

    /** The sentence below the title. */
    private fun subtitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(Color.rgb(91, 106, 119))
        setPadding(0, 0, 0, dp(18))
    }

    /** A white box with round corners around things that belong together. */
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.rgb(226, 232, 237))
        }
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.bottomMargin = dp(14)
        layoutParams = lp
    }

    /** The small heading of a card. */
    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(87, 105, 121))
        setPadding(0, 0, 0, dp(10))
    }

    /** A paragraph of text. */
    private fun body(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.rgb(90, 104, 117))
        setPadding(0, dp(6), 0, dp(12))
    }

    /** A paragraph with a link to [address] in it. */
    private fun linkText(before: String, link: String, address: String, after: String) = body("").apply {
        text = SpannableStringBuilder(before).append(link, URLSpan(address), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE).append(after)
        movementMethod = LinkMovementMethod.getInstance() // without it the link can be seen, but not tapped
    }

    /** A name with a small picture before it. */
    private fun iconLabel(text: String, icon: Int) = fieldLabel(text).apply {
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        compoundDrawablePadding = dp(8)
    }

    /** A thin line between two parts of a window. */
    private fun line() = View(this).apply {
        setBackgroundColor(Color.rgb(226, 232, 237))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(6) }
    }

    /** The name above an input field. */
    private fun fieldLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(45, 61, 75))
        setPadding(0, dp(10), 0, dp(5))
    }

    /** An input field. With [password], its text is hidden, and Android's autofill and the password managers leave it alone. */
    private fun editField(hint: String, value: String = "", password: Boolean = false): EditText {
        val field = if (password) object : EditText(this) {
            // From Android 14 on they look at the type of a field, and no longer only at its mark (importantForAutofill).
            override fun getAutofillType(): Int = View.AUTOFILL_TYPE_NONE
        } else EditText(this)
        return field.apply {
            this.hint = hint
            setText(value)
            textSize = 16f
            setSingleLine(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(248, 250, 252))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(211, 220, 228))
            }
            if (password) {
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            } else {
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
        }
    }

    /** An input [field] with its name above it, to stand beside another one. */
    private fun namedField(name: String, field: EditText) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(fieldLabel(name))
        addView(field, matchWrap())
    }

    /** Layout: as wide as the page, as high as the text needs. */
    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2).apply {
        bottomMargin = dp(8)
    }

    /** A size in dp as pixels of this screen. */
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Shows the page that [page] started. */
    private fun installPage() {
        super.setContentView(content)
        showState(keeper.state)
    }

    private companion object {
        /** The app's page on GitHub. */
        const val PAGE = "https://github.com/swiss-hoppy/Android-App-For-PiKVM"

        /** What Android keeps of the settings page while it builds the page anew. */
        const val TYPED = "typed"

        /** The number of the app's process, kept by Android while a run works: with another number the run is gone. */
        const val WORKED = "worked"

        /** When the app last submitted a passphrase: the next start needs to know it. */
        val lastEnter = LastEnter()

        private val mainThread = Handler(Looper.getMainLooper())

        /** The run of the app, with the one background thread it works on. They are there as long as the app's process. */
        val keeper = RunKeeper<MainActivity>(
            main = Executor { mainThread.post(it) },
            worker = Executors.newSingleThreadExecutor()
        ) { page, state ->
            page.showState(state)
            page.showQuestion(state.question)
        }

        init {
            // Android's installer says how it ended when no run waits for it any more.
            InstallAnswer.onEnd = { message ->
                val run = keeper.begin(message, cancelLabel = null)
                if (run == null) keeper.say(message) else run.end(message) { page -> page.showMessage(message) }
            }
        }
    }
}

/** The input fields of the settings page. */
private class SettingsForm(
    val address: EditText,
    val pin: EditText,
    val pikvmUser: EditText,
    val marker: EditText,
    val nasAddress: EditText,
    val nasPort: EditText,
    val nasUser: EditText,
    val hostKey: EditText,
    val luksPassphrase: EditText,
    val nasPassword: EditText,
    val pikvmPassword: EditText
) {
    /** The fields that Android may keep, each with its name there. The passwords are none of them. */
    private val kept = mapOf(
        "address" to address, "pin" to pin, "pikvmUser" to pikvmUser, "marker" to marker,
        "nasAddress" to nasAddress, "nasPort" to nasPort, "nasUser" to nasUser, "hostKey" to hostKey
    )

    // The passwords are lost already: nobody has typed them again since Android has built the page anew.
    private var passwordsLost = false

    /** What stands in the fields, for a page that Android builds anew. Of the passwords it only says that there were some. */
    fun typed() = Bundle().apply {
        for ((name, field) in kept) putString(name, NasSsh.withoutPassword(field.text.toString()))
        putBoolean(PASSWORDS_LOST, passwordsLost || listOf(luksPassphrase, nasPassword, pikvmPassword).any { it.text.isNotEmpty() })
    }

    /** The way back from [typed]. */
    fun fill(typed: Bundle) {
        for ((name, field) in kept) typed.getString(name)?.let { field.setText(it) }
        passwordsLost = typed.getBoolean(PASSWORDS_LOST)
    }

    /** The settings as they stand in the fields. */
    fun config() = AppConfig(
        baseUrl = AppConfig.normalizeBaseUrl(address.text.toString()) ?: address.text.toString().trim(),
        certificateSha256 = pin.text.toString().trim(),
        extraPromptMarker = marker.text.toString().trim(),
        nasSshTarget = NasSsh.joinTarget(nasAddress.text.toString(), nasPort.text.toString()),
        nasSshUser = nasUser.text.toString().trim(),
        nasSshHostKey = hostKey.text.toString().trim(),
        pikvmUser = pikvmUser.text.toString().trim()
    )

    /** The passwords as they stand in the fields. A line break at the end was pasted along and belongs to none of them. */
    fun secrets() = PiKvmSecrets(
        luksPassphrase = luksPassphrase.text.toString().trimEnd('\r', '\n'),
        nasPassword = nasPassword.text.toString().trimEnd('\r', '\n'),
        pikvmPassword = pikvmPassword.text.toString().trimEnd('\r', '\n')
    )

    companion object {
        /** The name under which [typed] says that a password stood in one of the fields. */
        const val PASSWORDS_LOST = "passwordsLost"
    }
}
