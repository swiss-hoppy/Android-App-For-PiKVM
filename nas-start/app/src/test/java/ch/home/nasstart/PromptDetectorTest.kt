/*
 * PromptDetectorTest.kt: which screens count as a disk-unlock prompt. On any
 * other one the app types nothing.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import ch.home.nasstart.PromptDetector.AfterEnter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptDetectorTest {
    @Test
    fun thePromptsOfAnEncryptedDiskAreRecognised() {
        val prompts = listOf(
            "Please unlock disk dm_crypt-1: ",                      // Debian's and Ubuntu's boot screen
            "cryptsetup: Waiting for encrypted source device...\nPlease unlock disk\nsda3_crypt:",
            "Enter passphrase for /dev/sda3: ",                     // cryptsetup
            "Please enter passphrase for disk Samsung SSD (cryptroot):: ", // systemd
            "ENTER THE LUKS PASSPHRASE",
            "P1ease un1ock d1sk sda3_crypt",                        // slips of the text recognition
            "Unlocking volume. Password:",
            // After a wrong passphrase, and after the first of two disks
            "Please unlock disk sda3_crypt: \ncryptsetup: ERROR: sda3_crypt: cryptsetup failed, bad password or options?\nPlease unlock disk sda3_crypt: ",
            "Please unlock disk sda3_crypt: \ncryptsetup: sda3_crypt: set up successfully\nPlease unlock disk sdb1_crypt: ",
            // systemd: its hint, its other wording, and the kernel, which goes on writing
            "Please enter passphrase for disk cryptroot: (press TAB for no echo) ",
            "Please enter passphrase or recovery key for disk cryptroot: (press TAB for no echo) ",
            "Please enter passphrase for disk cryptroot: (press TAB for no echo) \n[   12.345678] usb 1-3: new high-speed USB device number 4",
            // A disk whose name has signs of a shell
            "Please enter passphrase for disk WD_Red #2 (luks-0f1e2d3c): ",
            "Please enter passphrase for disk /dev/disk/by-uuid/0f1e2d3c (cryptroot): ",
            "Please unlock disk data@nas: "
        )
        for (screen in prompts) assertTrue(screen, PromptDetector.isLuksPrompt(screen, ""))
    }

    @Test
    fun otherScreensAreNotTakenForThePrompt() {
        val screens = listOf(
            "",
            " \n\t",
            "GRUB loading.\nWelcome to GRUB!",
            "Loading Linux 6.12.57 ...\nLoading initial ramdisk ...",
            "nas login: somebody\nPassword: ",                      // a login, not the disk
            "[ OK ] Reached target cryptsetup.target - Local Encrypted Volumes.",
            "Press F2 to enter the setup, F8 for the boot menu",
            // The question has its answer already
            "Please unlock disk sda3_crypt: \ncryptsetup: sda3_crypt: set up successfully",
            "Please unlock disk sda3_crypt: \nNo key available with this passphrase.",
            "Please unlock disk sda3_crypt: \n[   45.123456] sd 0:0:0:0: [sda] Attached SCSI disk",
            "Please unlock disk sda3_crypt: \ncryptsetup: ERROR: sda3_crypt: maximum number of tries exceeded\nDropping to a shell.\n(initramfs) ",
            "Please enter passphrase for disk cryptroot: (press TAB for no echo) \n[  OK  ] Finished systemd-cryptsetup@cryptroot.service - Cryptography Setup for cryptroot.",
            "Please enter passphrase for disk cryptroot: (press TAB for no echo) \nA start job is running for Cryptography Setup for cryptroot (15s / no limit)",
            // A shell after a wrong passphrase: GRUB's own, and the one of dracut
            "Enter passphrase for hd0,gpt2 (0123456789abcdef): \nerror: access denied.\nerror: no such cryptodisk found.\ngrub rescue> ",
            "Enter passphrase for hd0,gpt2 (0123456789abcdef): \nerror: access denied.\nEntering rescue mode...",
            "Enter passphrase for /dev/sda3: \nsh-5.2# ",
            "Enter passphrase for /dev/sda3:\nsh-5 .2i#",              // as it was read in a trial
            "Enter passphrase for /dev/sda3: \nEntering emergency mode. Exit the shell to continue.\n:/# ",
            // The shells of other systems (the first lines as their own files set them), also as they can be misread
            "Enter passphrase for /dev/sda3: \n[root@nas ~]# ",          // Fedora, Arch
            "Enter passphrase for /dev/sda3: \n[root@nas ~j# ",
            "Enter passphrase for /dev/sda3: \n[somebody@nas backup]$ ",
            "Enter passphrase for /dev/sda3: \nnas:~ # ",                // openSUSE
            "Enter passphrase for /dev/sda3: \nnas:/etc/zfs # ",
            "Enter passphrase for /dev/sda3: \nsomebody@nas:~> ",
            "Enter passphrase for /dev/sda3: \nroot@archiso ~ # ",
            "Enter passphrase for /dev/sda3: \nroot@archiso /mnt # ",
            "Enter passphrase for /dev/sda3: \n[root@nas my files]# ",
            "Enter passphrase for /dev/sda3: \n[root@nas ~I# ",
            "Enter passphrase for /dev/sda3: \nnas:- # ",
            "Enter passphrase for /dev/sda3: \n[root@nas ~]#_",
            "Enter passphrase for /dev/sda3: \nnas:~ #_",
            "Enter passphrase for /dev/sda2: \nYou are now being dropped into an emergency shell.\n[rootfs ~]# ",
            "Enter passphrase for /dev/sda2: \n[rootfs ~]# ",
            "[root@nas ~]# cryptsetup open /dev/sdb1 backup\nEnter passphrase for /dev/sdb1: ",
            "nas:~ # cryptsetup open /dev/sdb1 backup\nEnter passphrase for /dev/sdb1: ",
            // Somebody has begun to type
            "Please enter passphrase for disk cryptroot: ********",
            // A running system, with the words of a prompt somewhere on its screen
            "Debian GNU/Linux 13 nas tty1\n\nnas login: ",
            "Please unlock disk sda3_crypt: \nDebian GNU/Linux 13 nas tty1\n\nnas login: ",
            "root@nas:~# cat prompt.txt\nPlease unlock disk sda3_crypt:",
            "[sudo] password for somebody: ",
            "Enter passphrase for key '/home/somebody/.ssh/id_ed25519': ",
            "Password entry required for 'Please enter passphrase for disk cryptroot:' (PID 1234).\nPlease enter password with the systemd-tty-ask-password-agent tool.",
            "You are in emergency mode.\nGive root password for maintenance\n(or press Control-D to continue): "
        )
        for (screen in screens) assertFalse(screen, PromptDetector.isLuksPrompt(screen, ""))
    }

    @Test
    fun theExtraTextMustBeThereToo() {
        val screen = "Please unlock disk  SDA3_crypt:"
        assertTrue(PromptDetector.isLuksPrompt(screen, " sda3_CRYPT "))
        assertFalse(PromptDetector.isLuksPrompt(screen, "cryptroot"))
        assertFalse("the extra text alone is no prompt", PromptDetector.isLuksPrompt("booting cryptroot", "cryptroot"))
        assertTrue("in the next line", PromptDetector.isLuksPrompt("Please unlock disk\nsda3_crypt:", "sda3_crypt"))
        val another = "cryptsetup: sda3_crypt: set up successfully\nPlease unlock disk sdb1_crypt: "
        assertFalse("not in the question that is open", PromptDetector.isLuksPrompt(another, "sda3_crypt"))
    }

    @Test
    fun theScreenAfterEnterSaysHowItWentOn() {
        val question = "Please unlock disk sda3_crypt: "
        val open = PromptDetector.traces(question)
        assertEquals(PromptDetector.Traces(asks = true, questions = 1), open)
        assertTrue(PromptDetector.traces("$question\ncryptsetup: sda3_crypt: set up successfully").unlocked)
        assertTrue(PromptDetector.traces("nas login: ").unlocked)
        assertFalse("another disk asks", PromptDetector.traces("$question\ncryptsetup: sda3_crypt: set up successfully\n$question").unlocked)
        assertTrue(PromptDetector.traces("$question\nDropping to a shell.\n(initramfs) ").stopped)
        assertTrue(PromptDetector.traces("Enter passphrase for hd0,gpt2 (0123456789abcdef): \nerror: access denied.\ngrub rescue> ").stopped)
        assertTrue(PromptDetector.traces("Enter passphrase for /dev/sda3: \nsh-5.2# ").stopped)
        assertTrue(PromptDetector.traces("$question\nYou are now being dropped into an emergency shell.").stopped)
        assertTrue(PromptDetector.traces("Enter passphrase for /dev/sda2: \n[rootfs ~]# ").stopped)
        assertTrue(PromptDetector.traces("Enter passphrase for /dev/sda3: \ndracut:/# ").stopped)
        assertFalse("a system that runs", PromptDetector.traces("Enter passphrase for /dev/sda3: \n[root@nas ~]# ").stopped)
        assertTrue(PromptDetector.traces("[    5.123456] Kernel panic - not syncing: VFS: Unable to mount root fs").stopped)
        val again = PromptDetector.traces("$question\nNo key available with this passphrase.\n$question")
        assertEquals(PromptDetector.Traces(asks = true, questions = 2, errors = 1), again)
    }

    @Test
    fun afterEnterOnlyAnAnsweredQuestionCanStayInTheLog() {
        val question = "Please unlock disk sda3_crypt: "
        val before = PromptDetector.traces(question)
        assertEquals(AfterEnter.WAITING, PromptDetector.afterEnter(question, before, false))
        assertEquals(AfterEnter.WAITING, PromptDetector.afterEnter("$question****", before, false))
        assertEquals(AfterEnter.CHECKING, PromptDetector.afterEnter("$question\nA start job is running for Cryptography Setup", before, false))
        val kernel = "[   31.123456] usb 1-4: device descriptor read/64, error -110"
        assertEquals("the kernel is no answer", AfterEnter.CHECKING, PromptDetector.afterEnter("$question\n$kernel", before, false))
        assertEquals(AfterEnter.UNLOCKED, PromptDetector.afterEnter("$question\n$kernel\ncryptsetup: sda3_crypt: set up successfully", before, false))
        assertEquals(AfterEnter.AGAIN, PromptDetector.afterEnter(question, before, true))
        assertEquals(AfterEnter.AGAIN, PromptDetector.afterEnter("$question\nPlease unlock disk sdb: ", before, false))
        assertEquals(AfterEnter.CLEARED, PromptDetector.afterEnter("$question\n[ OK ] Mounted /", before, false))
        assertEquals(AfterEnter.UNLOCKED, PromptDetector.afterEnter("nas login", before, false))
        assertEquals(AfterEnter.STOPPED, PromptDetector.afterEnter("nas login:\nKernel panic", before, false))
        assertEquals(AfterEnter.WRONG, PromptDetector.afterEnter("Bad password\n$question", before, false))
        assertEquals(AfterEnter.BLANK, PromptDetector.afterEnter(" \n ", before, false))
    }

    /** systemd shows its jobs in turn. Without a question on the screen the NAS can be far beyond the check. */
    @Test
    fun afterEnterNotEveryJobIsTheCheckOfThePassphrase() {
        val question = "Please enter passphrase for disk cryptroot: (press TAB for no echo) "
        val before = PromptDetector.traces(question)
        val crypt = "[ *** ] (1 of 2) A start job is running for Cryptography Setup for cryptroot (15s / no limit)"
        val other = "[ *** ] (2 of 2) A start job is running for Import ZFS pools by cache file (12s / no limit)"
        assertEquals(AfterEnter.CHECKING, PromptDetector.afterEnter("$question\n$other", before, false))
        assertEquals(AfterEnter.CHECKING, PromptDetector.afterEnter(crypt, before, false))
        for (job in listOf(
            "Job systemd-cryptsetup@cryptroot.service/start running (15s / no limit)",
            "Job systemd-cryptsetup@luks\\x2d5f3c1b0e\\x2d6a9d\\x2d4c0f\\x2d8b7a\\x2d1d2e3f4a5b6c.service/start running (15s / no limit)",
            "(2 of 2) Job dev-disk-by\\x2duuid-0f1e2d3c.device/start running (9s / no limit)",
            "(2 of 2) A start job is running for /dev/disk/by-uuid/0f1e2d3c (9s / no limit)"
        )) assertEquals(job, AfterEnter.CHECKING, PromptDetector.afterEnter(job, before, false))
        assertEquals(AfterEnter.CLEARED, PromptDetector.afterEnter("[  OK  ] Started zed.\n$other", before, false))
    }

    /** Two disks on a boot screen: the message about the first one stays there while the second one asks. */
    @Test
    fun afterEnterAnOldMessageSaysNothingAboutTheSecondDisk() {
        val first = "Please unlock disk sda3_crypt: "
        val message = "cryptsetup: sda3_crypt: set up successfully"
        val second = "$message\nPlease unlock disk sdb1_crypt: "
        val before = PromptDetector.traces(second)
        assertEquals(AfterEnter.CLEARED, PromptDetector.afterEnter(message, before, false))
        assertEquals(AfterEnter.UNLOCKED, PromptDetector.afterEnter("$message\ncryptsetup: sdb1_crypt: set up successfully", before, false))
        assertEquals(AfterEnter.UNLOCKED, PromptDetector.afterEnter("nas login: ", before, false))
        assertEquals("the second one asks", AfterEnter.AGAIN, PromptDetector.afterEnter(second, PromptDetector.traces(first), false))
    }

    @Test
    fun aLoginIsRecognisedOnlyAtTheEnd() {
        assertTrue(PromptDetector.showsLogin("Debian GNU/Linux 13 nas tty1\n\nnas login: "))
        assertTrue(PromptDetector.showsLogin("nas 1ogin:"))
        assertFalse(PromptDetector.showsLogin("login: " + "a line of text\n".repeat(10)))
    }

    @Test
    fun theReportSaysWhatPiKvmSees() {
        assertEquals("PiKVM has no video from the NAS yet (no signal).", PromptDetector.describe(null, ""))
        assertEquals("PiKVM sees the NAS screen, but no readable text on it.", PromptDetector.describe(" \n ", ""))
        assertEquals(
            "PiKVM reads: \"please unlock disk a:\"\nThis looks like the unlock prompt.",
            PromptDetector.describe("Please unlock\ndisk a:", "")
        )
        assertEquals(
            "PiKVM reads: \"please unlock disk a:\"\nThis looks like an unlock prompt, but your extra required text \"b\" is not in it.",
            PromptDetector.describe("Please unlock disk a:", "b")
        )
        assertEquals(
            "PiKVM reads: \"…" + "x".repeat(400) + "\"\nThis does not look like an unlock prompt that waits for its passphrase.",
            PromptDetector.describe("y" + "x".repeat(400), "")
        )
    }
}
