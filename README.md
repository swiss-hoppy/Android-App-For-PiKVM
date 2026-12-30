# NAS Start for PiKVM: start and unlock your NAS from your phone

A small Android app for a NAS whose encrypted system disk asks for its passphrase at
every start. One tap switches the NAS on through [PiKVM](https://pikvm.org/), waits for
the question on the NAS's screen and types the passphrase, once. A second button shuts
the NAS down.

The passphrase is stored only on your phone, encrypted, and opens only with your
fingerprint (or another strong biometric of the phone). The app talks only to your PiKVM
and your NAS: no cloud, no account. Only when you tap **Look for a new version** does it
contact GitHub.

**[Download the app](https://github.com/swiss-hoppy/Android-App-For-PiKVM/releases/latest)**
(the file `NASStart-....apk` under "Assets")

> [!WARNING]
> **Try it at home first, next to the NAS.** The app has started and stopped real
> systems with Debian and with Ubuntu, each with an encrypted system disk, from one
> phone and through one PiKVM. Other phones, PiKVM versions and systems were not tried.
> Keep the passphrase in another place as well. There is no warranty.
> [What was tested, and what was not](nas-start/README.md#what-was-tested-and-what-was-not)

## Jump start

1. **Prepare PiKVM:** text recognition with English, and the power button and the power
   light of the NAS connected. If PiKVM asks for a login, have its user name and password
   ready ([Preparing PiKVM](nas-start/README.md#preparing-pikvm)).
2. **Install the app:** open this page on your phone, tap the download link above and
   then the `.apk` file, and open it. Android asks whether your browser may install
   apps: allow it, and take that back afterwards.
3. **Set it up:** type the address of PiKVM and tap **Read from PiKVM**. **Compare the
   certificate's fingerprint** with the one that PiKVM itself shows: only this keeps
   others from getting your passphrase. Then type the passphrase and, if PiKVM asks for a
   login, its user name and password, and tap **Save securely**
   ([First-time setup](nas-start/README.md#first-time-setup)).
4. **Try it:** **Test PiKVM connection**, then **Start NAS**.

**To update later,** tap **Look for a new version** in **About**. Version 2026-12_07 does
not have that yet: install the new one over it by hand, as in step 2.

## What you need

- A phone with Android 9 or newer and a fingerprint (or another strong biometric)
- A [PiKVM](https://pikvm.org/) that is connected to the NAS with picture (HDMI), keyboard
  (USB), power button and power light (ATX), and does not ask for a one-time code (2FA)
- A NAS that asks for a LUKS passphrase on its screen, **with the US keyboard layout**
- For **Stop NAS:** a user who may log in over SSH with a password and use `sudo`
- The phone in the same network, or connected to it through a VPN. **Never open PiKVM to
  the Internet for it.**

**[The manual](nas-start/README.md)** has every step, what each message means, the
security notes and how to build the app yourself.

It fits a NAS made with the
[NAS setup](https://github.com/swiss-hoppy/Debian-ZFS-NAS_OMV-Photostructure), if its
system disk was encrypted when Debian was installed, but does not need it.

## Why is it not on Google Play?

For a small, free hobby project, the effort and the loss of privacy are out of proportion
for me: Google Play would publish my legal name and eventually my full home address.
[The reasons in detail](NOT-ON-GOOGLE-PLAY.md).

## Questions and problems

This is a hobby project. Questions and reports are welcome under **Issues**, but
nobody can promise an answer. Never post passwords, addresses or pictures of your
NAS's screen there.

The app and the manual were written with the help of the AI assistants Claude and
Codex. The project does not belong to PiKVM.

What happens to your data: [privacy notice](PRIVACY.md).

## Licence

Copyright (C) 2026 The Swiss_Hoppy contributors. Free software under the GNU General
Public License, version 3 or (at your option) any later version
(`GPL-3.0-or-later`), without any warranty: see [`LICENSE`](LICENSE).

Third-party material keeps its own terms:
[`THIRD-PARTY-NOTICES.txt`](nas-start/THIRD-PARTY-NOTICES.txt).
