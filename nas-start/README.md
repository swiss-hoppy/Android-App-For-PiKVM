# NAS Start for PiKVM: start and unlock a NAS from your phone — Version 2027-01_01

A small Android app for a NAS whose disk is encrypted with LUKS and asks for
its passphrase at every start. One tap switches the NAS on through PiKVM, waits
until the unlock prompt is on the NAS's screen, and types the passphrase there,
once. A second button shuts the NAS down cleanly over SSH.

The passphrase is stored on the phone, encrypted, and opens only with your
fingerprint (or another strong biometric of the phone). The app talks directly
to your PiKVM and your NAS. It needs no cloud service, no account and no script
on the NAS. Only when you ask it to look for a new version does it contact
GitHub.

NAS Start is a hobby project of its own. It is not made or supported by the
makers of PiKVM.

## TL;DR

1. **Prepare PiKVM:** its text recognition (OCR) knows English, the NAS's power
   button and power light are connected to it. If PiKVM asks for a login, have
   its user name and password ready ([Preparing PiKVM](#preparing-pikvm)).
2. **Install the app:** download `NASStart-<version>.apk` on the phone and open it
   ([Installing and updating the app](#installing-and-updating-the-app)).
3. **Set it up:** PiKVM's address, **Read from PiKVM**, compare the
   fingerprint, type the LUKS passphrase and, if PiKVM asks for a login, its
   user name and password, **Save securely**
   ([First-time setup](#first-time-setup)).
4. **Try it at home:** **Test PiKVM connection**, then the first start, step by
   step ([First-time setup](#first-time-setup), steps 7 to 10).
5. **Every day:** **Start NAS** and **Stop NAS**. Keep the app open until it
   reports a result.

## Contents

- [What it does](#what-it-does) · [Requirements](#requirements) · [The
  files](#the-files)
- [Preparing PiKVM](#preparing-pikvm) · [Installing and updating the
  app](#installing-and-updating-the-app) · [First-time
  setup](#first-time-setup)
- [Everyday use](#everyday-use) · [How the app recognises the
  prompt](#how-the-app-recognises-the-prompt) · [When it stops with a
  message](#when-it-stops-with-a-message)
- [Security notes](#security-notes) · [Limits](#limits)
- [Building the app](#building-the-app) · [The libraries](#the-libraries)
- [What was tested](#what-was-tested-and-what-was-not) · [Version
  history](#version-history) · [Licence](#licence)

## What it does

**Start NAS**

1. asks for your fingerprint and decrypts the stored passwords;
2. checks PiKVM: its certificate is the saved one, it accepts the login, if you
   have entered one, it has the US keyboard layout (`en-us`) and OCR with
   English, and it controls the NAS's power button;
3. looks at the NAS's power light and screen. If the screen shows a login, the
   NAS is running, and the app stops. If the light is on, or if there is a
   picture although the light is off, it shows what it sees and asks you;
4. otherwise asks PiKVM to switch the NAS on. PiKVM presses the power button
   only if it sees the NAS's power light off;
5. reads the screen again and again, for up to five minutes, until it ends with
   the question for the passphrase, in two looks one after the other ([how it
   decides](#how-the-app-recognises-the-prompt));
6. empties the line of the prompt, types the passphrase once and presses Enter.
   If it has not recognised a prompt, it stops and has typed nothing;
7. checks whether the LUKS prompt has cleared. Two consecutive readable
   pictures without an open question usually settle this. If the console goes
   blank, the app waits for a third picture. A missing video signal does not
   count. The app sends no more keys and makes no SSH connection.

**Stop NAS** asks first, then for your fingerprint. The app logs in to the NAS
over SSH, runs `sudo systemctl poweroff`, the normal shutdown of Linux, and
watches the power light for up to three minutes. If PiKVM sees the light off
from the beginning, the app asks whether it shall send the command all the
same.

**Tools**, on the same page:

| Button | What it does |
|---|---|
| **Test PiKVM connection** | Step 2 of Start NAS alone. It also says whether PiKVM sees the NAS's power light on. Nothing happens on the NAS |
| **Show what PiKVM reads** | Reads the NAS's screen once, shows the text and says whether it looks like an unlock prompt. It types nothing |
| **Press power button (short)** | After a question, one short press of the power button, if PiKVM sees the power light on. Linux normally takes it as a request to shut down; OpenMediaVault ignores it until you change that ([Preparing PiKVM](#the-power-button-and-the-power-light)) |
| **Settings** | The page of the [first-time setup](#first-time-setup) |
| **About** | The app's version and licence, **Look for a new version** ([Installing and updating the app](#installing-and-updating-the-app)), links to its page on GitHub and to Ko-fi, and the licences of its libraries; also on the settings page |

## Requirements

- **A phone** with Android 9 or newer and a strong biometric that is set up: on
  most phones the fingerprint, on some the face as well. Android decides which
  of them it offers.
- **A PiKVM** with up-to-date software that is connected to the NAS with its
  picture (HDMI), its keyboard (USB), the power button and the power light
  (ATX).
- **A NAS** that asks for its LUKS passphrase on the screen when it starts,
  with the US keyboard layout at that prompt ([Limits](#limits)).
- **For Stop NAS:** an SSH server on the NAS that accepts a password, with an
  ECDSA or RSA host key (Debian and Ubuntu make both), and a user who may use
  `sudo` (a member of the group `sudo`). On OpenMediaVault that user also has
  to be in the group `_ssh`; its web UI sets both at **Users > Users > Edit >
  Groups**. If the NAS accepts only SSH keys, **Press power button (short)** is
  the other way, provided that the NAS shuts down at its power button
  ([Preparing PiKVM](#the-power-button-and-the-power-light)).
- **The phone in the same network** as PiKVM and the NAS, or connected to it
  through a VPN.

## The files

This folder is the whole Android project, the app's source code included. To
use the app you need only the APK that is built from it.

| File | What it is |
|---|---|
| `README.md` | This manual |
| `LICENSE` | The licence: GNU General Public License, version 3 (see [Licence](#licence)) |
| `THIRD-PARTY-NOTICES.txt` | Release inventory, attribution and Apache, BSD and ISC terms |
| `legal/BSL-1.0.txt` | Boost Software License for parts of Kotlin math |
| `legal/MPL-2.0.txt` | Mozilla Public License for the Public Suffix List |
| `legal/public_suffix_list.dat` | Exact list used by OkHttp in this APK |
| `app/src/main/java/ch/home/nasstart/MainActivity.kt` | The app's two pages and what their buttons start |
| `app/src/main/java/ch/home/nasstart/RunKeeper.kt` | The one thing the app does at a time, its messages and its question, whatever happens to the page |
| `app/src/main/java/ch/home/nasstart/StartupRunner.kt` | Start NAS from the power button to the unlocked disk, and what counts as the unlock prompt |
| `app/src/main/java/ch/home/nasstart/PiKvmClient.kt` | Everything the app asks of PiKVM, its login, and the check of its certificate |
| `app/src/main/java/ch/home/nasstart/NasSsh.kt` | Stop NAS: the host key and the shutdown over SSH |
| `app/src/main/java/ch/home/nasstart/ShutdownRunner.kt` | Stop NAS from the first look at the power light to the last one, and the short press of the power button |
| `app/src/main/java/ch/home/nasstart/AppUpdate.kt` | A new version of the app: what GitHub has published, the download, and Android's installer |
| `app/src/main/java/ch/home/nasstart/AppConfig.kt` | The settings and how they are stored on the phone |
| `app/src/main/java/ch/home/nasstart/SecureVault.kt` | The encryption of the passwords with the biometric |
| `app/src/main/AndroidManifest.xml` | What Android has to know about the app: its permissions, its start page, no backup |
| `app/src/main/res/` | The app's icon and colours |
| `app/src/test/` | Tests of the app against a stand-in PiKVM and a stand-in NAS; they are not part of the app |
| `app/build.gradle.kts` | The version, the Android versions, the signature and the libraries |
| `app/lint.xml` | The findings of Android Lint that are intended, each with its reason |
| `app/proguard-rules.pro` | What a build that shrinks the app would have to keep (the app is not shrunk) |
| `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties` | The project: plugins, where they come from, settings of the build |
| `gradle/wrapper/gradle-wrapper.properties` | The version of Gradle, which builds the app, and its SHA-256 |
| `build-apk.sh` | Builds a debug APK on a computer that has Gradle |
| `.gitignore` | What must not get into git: the signing key and everything a build writes |

## Preparing PiKVM

This is done once. Only the steps with commands need PiKVM's terminal, as
`root`. Open it on a computer (Windows Terminal, or the terminal of a Mac or of
Linux) with `ssh root@<PiKVM address>`; on a new PiKVM the password is `root`.
PiKVM's disk is read-only in normal use: `rw` makes it writable, `ro` read-only
again.

### A login for the app

**Only needed if your PiKVM asks for a login.** A new PiKVM does. To find out,
open PiKVM's web page in a private browser window.

| Your PiKVM | What to do in PiKVM | In the app's Settings |
|---|---|---|
| asks for a user name and password | nothing; a user of its own for the app is optional | enter user name and password |
| asks for no login (it was switched off) | nothing, no user is needed | leave both fields empty |
| also asks for a one-time code (2FA) | the app cannot log in to it | – |

**Change the default passwords.** A new PiKVM has the user `admin` with the
password `admin` on its web page, and `root` with `root` in its terminal. Type
these lines one after the other; PiKVM asks for each new password:

```sh
rw
kvmd-htpasswd set admin
passwd root
ro
```

**A user of its own for the app (optional).** All PiKVM users have the same
rights, so this does not limit the app. But you can change or delete this user
without touching your own. The name may have small letters, digits and `.`, `_`,
`-`, `@`. Again one line after the other:

```sh
rw
kvmd-htpasswd add nasstart
ro
```

**Without a login,** whoever reaches PiKVM in your network can see the NAS's
screen, type on it and press its power button. They could also show the app a
false prompt and read the passphrase that it types there. So a login is safer.
If you go without, let only devices you trust into PiKVM's network.

**To switch PiKVM's login on again:** `rw`, then
`nano /etc/kvmd/override.yaml`, take out the lines `auth:` and `enabled: false` (and
`kvmd:`, if nothing else stands below it), save with Ctrl+O and Enter, and leave
with Ctrl+X. Then:

```sh
systemctl restart kvmd
systemctl enable --now kvmd-webterm
ro
```

The second line switches the terminal on PiKVM's web page on again, if you want
it.

From outside, always use a VPN: never make PiKVM reachable from the Internet.
PiKVM's own page about the login: <https://docs.pikvm.org/auth/>.

### The text recognition knows English

PiKVM's official image already has it, and **Test PiKVM connection** says if it
is missing. Then:

```sh
rw
pacman --assume-installed tessdata -S tesseract-data-eng
systemctl restart kvmd
ro
```

PiKVM's own page: <https://docs.pikvm.org/ocr/>. Bring PiKVM itself up to date
with its command `pikvm-update`, but only when you can get at the device: if an
update fails, its memory card has to be written anew, and PiKVM then has a new
certificate, too.

### The power button and the power light

PiKVM goes by the NAS's power light: to start the NAS it presses the button
only if the light is off, to shut it down only if the light is on. So not only
the button has to be connected, but the light as well. Without it PiKVM sees
the light always off. The app then asks before it presses the button of a NAS
that shows a picture, because a press can shut down a NAS that runs, and it
cannot see when the NAS is off. PiKVM's web page shows the light in its ATX
menu, and **Test PiKVM connection** names it: compare it with the NAS switched
on and switched off.

**Press power button (short)** is of use only if the NAS shuts down at its
power button. Linux does that by default, but OpenMediaVault does nothing until
you set **System > Power Management > Settings > Power button** to **Power
Off** in its web UI.

## Installing and updating the app

The app is one file, `NASStart-<version>.apk`. It is on [the app's page on
GitHub](https://github.com/swiss-hoppy/Android-App-For-PiKVM/releases/latest),
under **Assets**; [Building the app](#building-the-app) says how it is made.

1. Open that page on the phone, tap the file, and open it when it is
   downloaded.
2. Android asks whether the program that opens the file may install apps. Allow
   it, and take the permission back afterwards: search the phone's settings for
   **Install unknown apps**. Google Play Protect may want to scan the app
   first. If the phone blocks every app that does not come from a store, look
   in **Settings > Security & privacy** for **Advanced Protection**, on a
   Samsung phone for **Auto Blocker**: switch it off for the installation, and
   on again afterwards.

**To update,** tap **Look for a new version** in **About**. The app asks GitHub
for the newest version, only then and never by itself. If there is a newer one,
**What has changed** opens its description, and **Install** downloads it.
Android then asks whether to update the app. The settings and the passphrase
stay.

- The first time, Android wants you to allow NAS Start to install apps. The app
  opens that setting; allow it, come back and look for the new version once
  more. You can take the permission back after the update.
- The phone needs the Internet for it. If your VPN leads only into your home
  network, switch it off meanwhile.
- You can also download the new APK and open it, as in the steps above. That is
  the only way from 2026-12_07, which cannot look for a new version yet.

**The app is registered with Google** under its package name,
`ch.swiss_hoppy.PiKVM`, and its signing key. So the extra hurdle that Android
puts before the apps of unregistered developers, worldwide from 2027 on, does
not concern it ([Google's page about
it](https://developer.android.com/developer-verification/guides/faq)).

Android accepts an update only if it is signed with the same key as the
installed app. The debug build (`app-debug.apk`) is another app for Android,
beside this one and with settings of its own; for every day, use the release.

## First-time setup

The app opens its settings by itself until something is saved; later they are
behind **Settings**.

1. **PiKVM HTTPS address**, for example `192.168.1.50`, and further down the
   **PiKVM user name**, only if PiKVM asks for a login ([A login for the
   app](#a-login-for-the-app)).
2. Tap **Read from PiKVM**, at home in your own network. It fills in the **TLS
   certificate SHA-256 fingerprint**. Compare it with what PiKVM itself says,
   in its terminal (`ssh root@<PiKVM address>`):

   ```sh
   openssl x509 -noout -fingerprint -sha256 -in /etc/kvmd/nginx/ssl/server.crt
   ```

   or with Chrome on a PC: open PiKVM's page, click the icon to the left of the
   address, then the certificate, and take the SHA-256 fingerprint
   **Certificate**, not **Public Key**. PiKVM's terminal is the better witness:
   somebody in your network who passes himself off as PiKVM can deceive the PC
   like the phone. From now on the app accepts only this certificate.
3. **Extra text required in the LUKS prompt:** leave it empty for now; step 8
   finds it.
4. For **Stop NAS** (optional; leave its fields empty if you don't want it):
   - **NAS address:** the NAS itself, not PiKVM, for example `192.168.1.20`;
   - **SSH port**, beside it: only if SSH on the NAS uses another port than 22;
   - **NAS username:** your login on the NAS, which may use `sudo`;
   - **NAS SSH host key fingerprint:** tap **Read from NAS**, then compare it
     on the NAS with the command the app shows, for example
     `ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub`.
5. The passwords: the **LUKS passphrase**, the **NAS login password** if it is
   another one (empty means: the same as the LUKS passphrase; if Stop NAS is set
   up, the app says so when it has saved), and, only if
   PiKVM asks for a login, the **PiKVM password**. The app refuses a LUKS
   passphrase with characters that a US
   keyboard does not have, such as umlauts, accents or the euro sign: PiKVM
   cannot type them. Then give the disk a second passphrase without them, on
   the NAS, with `sudo cryptsetup luksAddKey /dev/sda3` (the partition that is
   encrypted on your NAS; `lsblk` shows it). It asks for the old one first,
   which stays valid.
6. **Save securely**, and confirm with your fingerprint. Nothing is saved
   before that.
7. **Test PiKVM connection.** It checks PiKVM's certificate and login, the
   keyboard layout, OCR and the power control, and says whether PiKVM sees the
   NAS's power light on. Is that right? It does not check the power button, the
   keyboard cable or the picture.
8. **Find the extra text** (optional, but good). Shut the NAS down, and switch
   it on again without the app: with its own button, or in the ATX menu of
   PiKVM's web page. When it asks for its passphrase, tap **Show what PiKVM
   reads**. The message has to end with "This looks like the unlock prompt."
   Type words that your prompt always has into **Settings**, such as `unlock
   disk`, as PiKVM reads them. The name of the disk is a good choice only if
   PiKVM reads it right every time, also after the next restarts: it often
   misreads such names. Type the passwords again, and **Save securely**.
9. **The first Start NAS,** while the NAS still waits at its prompt: the app
   says that the NAS is on already; tap **Wait for the prompt**. Watch the
   NAS's screen on PiKVM's web page, on a computer, because the app has to stay
   open on the phone. Open that page first and leave it open until the app
   reports a result: PiKVM drops the keys it is just typing when a web page
   connects or leaves.
10. **A complete start:** shut the NAS down, wait until its power light is off,
    and tap **Start NAS**. Do it a second time before you rely on it from far
    away.

**When you change a setting later,** type all passwords again: the app never
shows saved passwords, and it saves what is in the fields.

## Everyday use

**About → Open-source licenses** works offline on both pages, even before
setup. Select a document to scroll through it. Back returns to the list
without changing your settings.

- **Keep the app open** until it reports a result; a start can take several
  minutes. It keeps the display on while it works. If you leave it, it goes on,
  but from Android 15 on it then loses its network after some seconds, and the
  start fails. The message is there when you come back.
- **Start NAS is for a NAS that is switched off or waits at its unlock
  prompt,** as it does after a restart or a power failure. If the NAS seems to
  be on, the app shows what PiKVM reads and asks. Say **Wait for the prompt**
  only if the NAS waits there, or is on its way there.
- **"LUKS prompt cleared."** means the screen moved past the question.
  **"The disk is unlocked"** means PiKVM read an unlock message or a login.
  If the console goes quiet after Enter, the app reports **"PiKVM no longer
  shows the LUKS prompt."** The NAS may still be starting. None of these
  messages checks whether its services are ready.
- **Cancel** ends what the app is doing; the NAS stays as it is. If the
  passphrase was typed, but Enter not yet pressed, the app empties the line of
  the prompt again. To switch off a NAS that waits at its unlock prompt, use
  the long press in the ATX menu of PiKVM's web page: Stop NAS cannot log in
  there, and the short press normally does nothing.
- **If a message says that the passphrase can still stand in the line of the
  prompt,** open PiKVM's web page, click into the picture and press Ctrl+U.
  Otherwise whoever presses Enter there submits it.
- **A second start right after the first one** can wait for up to three minutes
  at the prompt before it types: the NAS may still be checking the passphrase
  it got, and it would show in clear what is typed then. The app forgets this
  when it is closed. If you close it in between, wait those three minutes
  yourself.
- **Cancel during Stop NAS** stops the shutdown as long as the command was not
  sent. After that the button says **Stop watching**, and the NAS shuts down
  all the same.
- **After a shutdown** wait until the power light is off before you tap Start
  NAS. If the light is still on, the app asks: say **Cancel**, and tap Start
  NAS again later.

## How the app recognises the prompt

PiKVM reads the text on the NAS's screen: the whole screen, and if that shows
no prompt, its lower middle alone, where boot screens show theirs. The app
types the passphrase only if all of this is true in two looks, two seconds
apart:

- **The text ends with the question for the passphrase of a disk:** `unlock
  disk` (Debian asks "Please unlock disk ..."), also with the usual reading
  mistakes between `l`, `i` and `1`; `enter passphrase for` (the words of
  `cryptsetup`, and of systemd, which asks on newer Ubuntu versions); or
  `passphrase`, `pass phrase` or `password` at the end, close to `disk`,
  `crypt`, `luks`, `unlock`, `volume`, `/dev/`, `partition` or `drive`.
- **The question is still open:** nothing stands behind it that comes after an
  answer, such as "set up successfully", an error, a line of systemd or a
  shell, and nothing is typed there yet.
- **Nothing on the screen belongs to a system that runs, or to another
  question:** a login, the prompt of a shell (of Debian, Ubuntu, Fedora, Arch or
  openSUSE), `sudo`, the root password for maintenance, the key of an SSH
  client.
- **The extra text is in that question,** if you have set one.

An **extra text** makes it stricter. It has to be a part of the question
itself, not only somewhere on the screen. Good are words that your prompt
always has, such as `unlock disk`. With the name of a disk the app also keeps
the prompts of other disks apart, but the text recognition misreads some names:
in a trial `sda3_crypt` was right in 67 of 70 readings, `nvme0n1p3_crypt` in
none of 10. Behind a misread name the app types nothing. **Show what PiKVM
reads** shows the text as PiKVM reads it; that is what has to be in the
settings.

## When it stops with a message

| Message | What to do |
|---|---|
| PiKVM asks for a login, or PiKVM refuses the login | Enter its user name and password in Settings ([A login for the app](#a-login-for-the-app)). A PiKVM that also asks for a one-time code cannot be used |
| PiKVM OCR is disabled, or English OCR data (eng) is not installed | Install it ([Preparing PiKVM](#the-text-recognition-knows-english)) |
| PiKVM TLS certificate fingerprint does not match the saved pin | PiKVM has another certificate than the saved one. That is normal after PiKVM was installed anew or got a new certificate: read and compare it again in Settings. If nothing of that happened, find out which device answers at that address |
| This is another one | The fingerprint that was just read is not the saved one. Keep the saved one until you have compared the new one on the device itself, with the command in the message |
| PiKVM's power control (ATX) is switched off | Take the lines `atx:` and `type: disabled` out of `/etc/kvmd/override.yaml` and restart `kvmd` ([Preparing PiKVM](#a-login-for-the-app) says how to change that file) |
| LUKS passphrase: it has a character that PiKVM cannot type | Give the disk a second passphrase without it ([First-time setup](#first-time-setup), step 5) |
| PiKVM stopped answering while waiting for the prompt | Nothing was typed. The phone has lost the connection: another app was in front, or the Wi-Fi or the VPN broke off. When the NAS waits at its prompt, tap Start NAS again and keep the app open |
| Read timed out, timeout, or another message about the network | PiKVM did not answer in time: is the phone in your network, or is the VPN on? If the app was typing already, the message says what became of the passphrase |
| No unlock prompt recognised within 5 minutes, so no passphrase was sent | The message ends with what PiKVM read. If the prompt was on the screen: check the extra text in Settings. If not: look at the NAS's screen on PiKVM's web page |
| The NAS has switched off while the app was waiting | Tap Start NAS again |
| The screen appears to report an incorrect passphrase | Look at the NAS's screen. Check the passphrase in Settings, and the keyboard layout ([Limits](#limits)) |
| The NAS asks for a passphrase again | The passphrase was wrong, a key got lost on its way, or a second disk is locked too. Look at the NAS's screen on PiKVM's web page |
| The NAS has stopped starting | The screen shows a rescue shell or an error behind the question. Look at it on PiKVM's web page: the lines above the shell say what is wrong |
| The LUKS prompt is still visible, or The NAS is still checking the passphrase | The NAS may need longer than the app watches, which is half a minute. Check PiKVM before trying again |
| PiKVM has no video from the NAS | Wait for the picture to return on PiKVM's page before trying again |
| PiKVM did not confirm Enter | Check the screen on PiKVM's page. If the passphrase is still in the prompt, clear it with Ctrl+U |
| The app was closed before it could show how its last run ended | Android ended the app while it was not visible: during the run, or after it and before you came back. Look at the NAS's screen on PiKVM's web page: if it still asks, press Ctrl+U there, then tap Start NAS |
| The NAS SSH host key does not match the saved fingerprint | The password was not sent. That is normal after the NAS was installed anew: read and compare the key again in Settings |
| The NAS has no SSH host key of a type that the app can use | The message says how to make one on the NAS; then read it again in Settings |
| Could not connect to the NAS over SSH | The NAS did not answer, so the app did not shut it down: it is still starting or waits at its unlock prompt, the address or the port in Settings is wrong, or the phone is not in your network (is the VPN on?) |
| The NAS rejected the username or password for SSH login | Check both in Settings. The NAS has to allow login with a password, and on OpenMediaVault the user has to be in the group `_ssh` |
| This NAS user is not allowed to use sudo | Put the user into the group `sudo` ([Requirements](#requirements)), or use another one |
| A registered strong biometric is required | Set up a fingerprint in Android's settings, then try again |
| GitHub cannot be reached | The phone has no Internet, or a VPN leads only into your home network. The app works without it; only looking for a new version needs it |
| Version … is there, but its file cannot be checked, or The file that came is not the one that GitHub has named | Nothing was installed. Try again later, or download the APK from the app's page on GitHub |
| Android did not install the new version | The message ends with Android's reason. The installed app is unchanged |
| Secure storage is unavailable | A fingerprint or face was added to the phone, or all were removed. In Settings, type all passwords again, and save |

## Security notes

- **The passphrase, the NAS password and PiKVM's password** are stored only on
  the phone, encrypted with AES-GCM. The key is held by Android's Keystore and
  works only after a strong biometric, each time anew. Android makes the key
  unusable when a fingerprint or face is added, or when all are removed; then
  you type the passwords again. Android chooses what it asks for, so the app
  cannot insist on the fingerprint.
- **With a login for PiKVM every button that reaches PiKVM asks for the
  biometric,** because PiKVM's password is encrypted too. Without a login,
  whoever holds your unlocked phone can open the app, read the NAS's screen and
  press its power button.
- **PiKVM is recognised by its certificate alone.** Most PiKVM have a
  self-signed one, so the app compares the SHA-256 fingerprint of the exact
  certificate, in every connection, before it sends anything. (It does not
  compare the name in the certificate: the fingerprint says more.) Do not
  accept a fingerprint from a network or a person you don't trust. If the app
  reads another one than the saved one, it says so and changes nothing until
  you agree.
- **The NAS is recognised by its SSH host key** in the same way. The password
  goes to `sudo` on its standard input, never on a command line. A wrong
  password is sent once. If the NAS asks for anything else than the password,
  such as a one-time code, it gets no answer.
- **PiKVM without a login** is open to everyone in your network, and through it
  the NAS's screen, keyboard and power button, and the passphrase: see [A login
  for the app](#a-login-for-the-app).
- **In the phone's memory** the passwords stand while the app works with them
  and while you type them into Settings, and for some time after that: the app
  cannot wipe them, they go when Android clears the memory or ends the app.
  Android's Keystore protects what is stored, not a phone that someone else
  controls.
- **If a password manager offers to save the passphrase** when you leave the
  settings, decline: it may keep it in its cloud. The app tells Android that
  its password fields are none for a password manager, but that is no guarantee
  with every one.
- **The app talks only to PiKVM and the NAS,** with one exception: when you tap
  **Look for a new version** or **Install**, it contacts GitHub. GitHub then
  sees your Internet address, as with every website, and the name "NAS-Start",
  but nothing about you, your phone, your NAS or your settings. There is no
  cloud service, no statistics and no log.
- **A new version is installed only if you agree in Android's own window.** The
  app downloads it from its page on GitHub over TLS and compares it with the
  size and the SHA-256 that GitHub names. Android refuses it unless it is signed
  with the same key as the installed app.
- **No pictures of the app:** its pages and windows do not appear in
  screenshots or in a shared screen, and the list of recent apps shows no
  picture of them.
- **Android's backup is off** for the app. Some phones may still copy its data
  when you move to a new phone; the passwords cannot be decrypted there, so
  type them again.

| Permission | What for |
|---|---|
| `INTERNET` | The connections to PiKVM and to the NAS, and to GitHub when you look for a new version |
| `REQUEST_INSTALL_PACKAGES` | To hand a new version of the app to Android's installer. It works only after you have allowed it in Android's settings |
| `USE_BIOMETRIC`, `USE_FINGERPRINT` | The question for your fingerprint; added by the library for it |
| `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Internal to the app; added by an AndroidX library |

## Limits

- **The US keyboard layout only.** The app has PiKVM type with `en-us`. Where
  the NAS uses another layout at the prompt, only characters that sit at the
  same place on both keyboards arrive as they should.
- **The app can be wrong about the screen.** It sees what OCR reads, and a
  prompt it does not recognise gets no passphrase. If somebody has begun to
  type at a prompt that shows stars, the app waits: empty the line with Ctrl+U
  on PiKVM's web page.
- **It has one try.** If the passphrase was not accepted, the app stops and
  says so, as far as it can see that on the screen.
- **One prompt per start.** If the NAS asks for the passphrases of several
  disks one after the other, the app answers the first one only, and stops with
  a message at the next one. Tap Start NAS again if it has the same passphrase,
  or let the NAS unlock the other disks with a key file.
- **PiKVM needs HTTPS** (it comes with it), and its login must not ask for a
  one-time code. A PiKVM with software older than KVMD 4.79 cannot empty the
  line of the prompt; the app says so where it matters.
- **A certificate that changes by itself,** as one of Let's Encrypt does, does
  not fit the app: after every renewal the app stops until you have read and
  compared the new fingerprint. PiKVM's own certificate stays the same when
  PiKVM is updated.
- **One NAS.** The app has one set of settings.
- **English only.**

## Building the app

You need a JDK (Java 17 to 24), the Android SDK (Platform 35, build-tools
34.0.0) and Gradle 8.14 in the version that
`gradle/wrapper/gradle-wrapper.properties` names. The first build downloads the
libraries. (There is no `gradlew` here: it needs `gradle-wrapper.jar`, a program
in binary form that nobody can review.)

**With Android Studio:** open this folder, the one with `settings.gradle.kts`.
Android Studio installs the SDK and takes the named version of Gradle by
itself. The Java it brings can be too new for this Gradle (in today's versions
it is Java 25). Then it asks for another one when it opens the project: choose
**Use JVM 21**, and it downloads that one if it has none. **Build > Generate
App Bundles or APKs > Generate APKs** makes the debug APK in
`app/build/outputs/apk/debug/`.

**On the command line:** `gradle :app:assembleDebug` or `sh build-apk.sh` in
this folder.

**A release** for every day needs a signing key of your own. Without one the
build gives `app-release-unsigned.apk`, which no phone installs.

- **With Android Studio:** **Build > Generate Signed App Bundle or APK**, then
  **APK** and **Create new**.
- **On the command line:** put your key file and a file `keystore.properties`
  next to `settings.gradle.kts`. It has a line `name=value` for each of the four
  names that `app/build.gradle.kts` reads: `storeFile`, `storePassword`,
  `keyAlias` and `keyPassword`. `.gitignore` keeps both files out of git.
  `gradle :app:assembleRelease` then makes
  `app/build/outputs/apk/release/app-release.apk`.

**Keep your key and its passwords safe and never share them:** without them
there is no update for the app that you have installed, only a new app that has
to be set up again, and whoever has them can sign an app that your phone takes
for an update of yours.

Your build and the published app have different keys, so Android does not
install one over the other: uninstall the first one before. Your key is not
registered with Google either. From 2027 on it is simplest to install such an
app from a computer, with `adb install`, which does not ask for it. If you give
your build to others, change `applicationId` in `app/build.gradle.kts` first:
the package name there belongs to the published app.

## The libraries

| Library | What for | Licence |
|---|---|---|
| `androidx.biometric:biometric` | Android's question for the fingerprint or face | Apache-2.0 |
| `androidx.core:core-ktx` | Distances to the system's bars | Apache-2.0 |
| `androidx.fragment:fragment-ktx` | The page that the biometric library needs | Apache-2.0 |
| `com.squareup.okhttp3:okhttp` | The video session with PiKVM (WebSocket) | Apache-2.0 |
| `com.github.mwiede:jsch` | SSH to the NAS | BSD-3-Clause, parts of it ISC |

See `THIRD-PARTY-NOTICES.txt` for the complete inventory, including indirect
dependencies. The APK carries these notices, the GPL and the contents of
`legal/` under `assets/legal/`. The list in `legal/public_suffix_list.dat`
is the source of OkHttp's compressed data, preserved under MPL 2.0.

## What was tested, and what was not

**On real hardware:** one phone and one PiKVM so far. In December 2026 the app
started and stopped real systems with Debian and with Ubuntu, each with an
encrypted system disk. Other phones, other versions of PiKVM and other systems
were not tried.

**On GitHub's computers,** against a stand-in PiKVM (a web server with HTTPS and
a WebSocket that answers as the source code of PiKVM's software says, KVMD
4.246) and a stand-in NAS (an SSH server):

- **The tests of the app** (`app/src/test/`), 136 of them. The long waits run
  with a clock that the tests move on:

| Area | What the tests check |
|---|---|
| Start NAS | The passphrase is typed once, after the prompt was there in two looks, then Enter. Nothing is typed without a prompt for five minutes, at a prompt without the extra text, after Cancel, at a NAS that runs, while a NAS may still be checking the last passphrase, right after a lost video session, and when PiKVM has another certificate. Nothing is typed or pressed again after a wrong passphrase or a lost answer. What was typed without Enter is taken back. Success is reported only if the screen shows it |
| A run and the page | A run goes on when Android builds the page anew, its question and its result come with the next page; leaving the app means no; Cancel works at every point; a fingerprint that comes after two minutes starts nothing |
| PiKVM | The login goes with each request and is in no message. The connection test only asks, and names what is missing. The passphrase arrives exactly as it was typed in. A PiKVM with another certificate gets no request at all, also if it sends the right one behind its own |
| The prompt | Prompts of Debian, Ubuntu, systemd and `cryptsetup` are recognised, also with the usual reading mistakes; answered ones, logins, shells, other questions and logs are not; the extra text has to be in the question |
| Stop NAS | The password reaches only the NAS with the saved host key, once, and `sudo` on its standard input; the NAS counts as off after three looks; a lost connection, a NAS that takes only keys or asks for a code, and a server that never answers each get their own message |
| A new version | Only a newer one is offered, and only with a size and a SHA-256; a file that differs in anything is refused; no address without TLS is followed; the question to GitHub says nothing about you or your phone |
| Stored data | What an older version has saved is read, and is written under the same names; nothing else is stored in the clear (the encryption itself needs a phone) |

- **The app itself on emulators** with Android 9 and 15: the first set-up with a
  fingerprint, a start with the right passphrase and one with a wrong one, Stop
  NAS, turning the phone, leaving the app during a start, a phone that cannot
  store the settings, an update, the settings page with the keyboard, and
  **About** with its documents. A screen lock that was taken away and set again
  also with Android 10 and 11. All of this ran before the app got its new name;
  the set-up, both starts and Stop NAS ran once more after it, and the links in
  **About** and the field for the SSH port for the first time. With 2027-01_01
  the set-up, a start, Stop NAS, **About**, saving without a NAS password and the
  update from 2026-12_08 ran again.
- **Look for a new version** on the same emulators, against a stand-in for
  GitHub: no Internet, no newer version, the permission still missing, a file
  with one wrong byte, a file signed with another key, **Cancel** in Android's
  window, and an update. After it the settings were the same, and Start NAS and
  Stop NAS worked. An update from the real GitHub on a real phone was not tried
  yet.
- **The rules for the prompt** against drawn screens, read by Tesseract 5, the
  text recognition that PiKVM uses: 40 situations, each before and after Enter,
  in 17 combinations of size and font. The app would have typed at none of the
  wrong places, and it judges what follows Enter right in 678 of 680. In the
  other two, with a console font of twice the usual size, it overlooks
  systemd's message that the disk is unlocked. The rules give the same answers
  in ICU, Android's engine for such rules, as in Java's, with which the tests
  run. The shells of Fedora, Arch and openSUSE came later (2027-01_01): they
  were tried with the tests of the app and in both engines, not as pictures.
- **Android Lint:** nothing but the intended findings (`app/lint.xml`).

**So try it at home first,** next to the NAS ([First-time
setup](#first-time-setup), steps 7 to 10). What the app cannot do is in
[Limits](#limits).

## Version history

Newest first. A version is named after its month and its number in that month:
`YYYY-MM_NN`. Versions before 2026-12_07 were not public.

### 2027-01_01 (2027-01-01), version code 14

Start NAS recognises the shells of more systems and types nothing there, and two
messages say more.

Changed files: `README.md`, `app/build.gradle.kts`, `StartupRunner.kt`,
`MainActivity.kt`, `AppUpdate.kt`, `PromptDetectorTest.kt` and
`AppUpdateTest.kt`.

- **The shells of Fedora, Arch and openSUSE** (`[root@nas ~]#`, `nas:~ #`) are
  none of the places where the app types, also if an answered question for a
  passphrase still stands above them. Before, the app knew only those like
  `root@nas:~#`, and could have typed the passphrase into such a shell. Debian
  and Ubuntu were not affected.
- **The emergency shells of Arch and dracut** after the passphrase count as a
  start that has stopped. Before, the app could take the old question above them
  for an open one, or report "LUKS prompt cleared."
- **Save securely** says so if Stop NAS is set up and the NAS password was left
  empty: Stop NAS then logs in with the LUKS passphrase. Before, it only said that it had saved.
- **If Android refuses a new version** after a check of its own, the app shows
  Android's reason. Before, it said the same as after your own **Cancel**.

Install it over the installed app; from 2026-12_08 on, **Look for a new version**
in **About** does it. The settings and the passphrase stay.

### 2026-12_08 (2026-12-30), version code 13

The app can look for its new versions and install them. Start NAS and Stop NAS
work as in 2026-12_07.

Changed files: `README.md`, `app/build.gradle.kts`,
`app/src/main/AndroidManifest.xml` and `MainActivity.kt`; new are
`AppUpdate.kt`, `AppUpdateTest.kt` and `app/src/main/res/drawable/ic_refresh.xml`.

- **Look for a new version** in **About** asks GitHub, shows what is new and
  installs it after your yes in Android's window. Before, you had to look on the
  page on GitHub, download the APK and open it.
- **For this the app contacts GitHub,** only after your tap, and has the
  permission to ask for an installation ([Security notes](#security-notes)).
  Before, it reached nothing but PiKVM and the NAS.

Install this version once more by hand, over the installed app: 2026-12_07
cannot look for it. The settings and the passphrase stay.

### 2026-12_07 (2026-12-29), version code 12

The first public version, under a new name: NAS Start for PiKVM. Start NAS and
Stop NAS work as in 2026-12_06.

Changed files: `README.md`, `.gitignore`, `app/build.gradle.kts`,
`app/src/main/AndroidManifest.xml` and, in
`app/src/main/java/ch/home/nasstart/`, `MainActivity.kt`, `AppConfig.kt` and
`NasSsh.kt`; the new pictures in `app/src/main/res/drawable/`; `NasSshTest.kt`.
Only comments changed in the other Kotlin files except `ShutdownRunner.kt`, in
the other tests, `app/lint.xml`, `build.gradle.kts`, `build-apk.sh` and
`gradle/wrapper/gradle-wrapper.properties`.

- **The name** is "NAS Start for PiKVM" under the app's icon, on its first page
  and in **About**. Before, it was "NAS Start".
- **The package name** is `ch.swiss_hoppy.PiKVM`, registered with Google
  together with the app's key ([Installing and updating the
  app](#installing-and-updating-the-app)). Before, it was `ch.home.nasstart` and
  not registered: from 2027 on Android would have asked for more before it
  installs an update.
- **The SSH port** of the NAS has a field of its own beside the address. Before,
  it had to be typed into the address, as `192.168.1.20:2222`; that still works.
- **About** is shorter and has links to the app's page on GitHub, to the licence
  and to Ko-fi. Before, it said to ask the person who gave you the APK.
- **The licence text** in **About** and in this manual names "The Swiss_Hoppy
  contributors", as the other projects of
  [swiss-hoppy](https://github.com/swiss-hoppy) do on their pages.
- **This manual** and the comments in the code name only files that are public.

**If you have 2026-12_06 or an older version:** Android takes this one for
another app. It comes beside the old one, with empty settings.

1. Install it. The old app is called "NAS Start", the new one "NAS Start for
   PiKVM".
2. Open **Settings** in both. Copy the addresses, the user names, the
   fingerprints and the extra text from the old app into the new one, type the
   passwords again, and **Save securely**.
3. **Test PiKVM connection**, then **Start NAS** and **Stop NAS** once.
4. Only then uninstall the old app.

## Licence

Copyright (C) 2026 The Swiss_Hoppy contributors

This app and this manual are free software: you can redistribute them and/or
modify them under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or (at your
option) any later version (`GPL-3.0-or-later`).

They are distributed in the hope that they will be useful, but WITHOUT ANY
WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
PARTICULAR PURPOSE. See the GNU General Public License for more details.

The file `LICENSE` holds the licence; if it is missing, see
<https://www.gnu.org/licenses/>. In short: use, change and share the app
freely; whoever passes it on, changed or not, does so under the same licence,
with its text (`LICENSE`), with `THIRD-PARTY-NOTICES.txt` and with the source
of that version; a changed copy also says that it was changed, and when.
Installing the app on your own phones asks for nothing. The libraries in the app
have licences of their own ([The libraries](#the-libraries)).

When sharing the app, pass on all four files of its release: the APK,
`NASStart-<version>-sources.zip`, `LICENSE` and `THIRD-PARTY-NOTICES.txt`. That
ZIP contains this Android project, build instructions and library source JARs
under `third-party/`; GitHub's own "Source code" files do not have these JARs.
