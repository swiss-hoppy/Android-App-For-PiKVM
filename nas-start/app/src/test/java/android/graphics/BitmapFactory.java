/*
 * BitmapFactory.java: a stand-in for Android's class of this name, for the tests
 * of the app. It is never part of the app.
 *
 * The tests run in the Java of the computer, where Android's classes are empty
 * shells that only throw an exception. The app needs one thing of this class:
 * the size of the picture that PiKVM sends (PiKvmClient.frameSize). The tests'
 * own classes come first on the class path, so this one is used.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package android.graphics;

/** Reads the size of a JPEG picture from its header, and nothing else. */
public class BitmapFactory {
    /** The part of Android's Options that the app uses. */
    public static class Options {
        public boolean inJustDecodeBounds;
        public int outWidth;
        public int outHeight;
    }

    /** Sets the size in opts (-1 if the data is no JPEG picture) and returns null, as Android does for inJustDecodeBounds. */
    public static Bitmap decodeByteArray(byte[] data, int offset, int length, Options opts) {
        if (opts == null || !opts.inJustDecodeBounds) {
            throw new UnsupportedOperationException("this stand-in reads only the size of a picture");
        }
        opts.outWidth = -1;
        opts.outHeight = -1;
        int end = offset + length;
        if (length < 4 || at(data, offset) != 0xFF || at(data, offset + 1) != 0xD8) {
            return null;
        }
        // A JPEG picture is a row of segments: FF, the kind, two bytes with the
        // length. The segment of kind C0 to CF (but C4, C8 and CC) has the size.
        int p = offset + 2;
        while (p + 9 <= end && at(data, p) == 0xFF) {
            int kind = at(data, p + 1);
            if (kind >= 0xC0 && kind <= 0xCF && kind != 0xC4 && kind != 0xC8 && kind != 0xCC) {
                opts.outHeight = at(data, p + 5) << 8 | at(data, p + 6);
                opts.outWidth = at(data, p + 7) << 8 | at(data, p + 8);
                return null;
            }
            p += 2 + (at(data, p + 2) << 8 | at(data, p + 3));
        }
        return null;
    }

    /** One byte as a number from 0 to 255. */
    private static int at(byte[] data, int index) {
        return data[index] & 0xFF;
    }
}
