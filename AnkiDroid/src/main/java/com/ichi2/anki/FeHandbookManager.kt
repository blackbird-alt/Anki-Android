/*
 * Copyright (c) 2026 Speedrun FE fork
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY
 * WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more
 * details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.ichi2.anki

import android.content.Context
import android.net.Uri
import timber.log.Timber
import java.io.File

/**
 * Speedrun FE fork: storage helper for the student-supplied NCEES FE Reference
 * Handbook PDF.
 *
 * The real FE exam shows the official handbook on-screen as a searchable PDF. To
 * let students practise under those conditions we let them import **their own**
 * copy of the (NCEES-copyrighted) handbook at runtime.
 *
 * The handbook is stored inside the collection's media folder ([com.ichi2.anki.libanki.Media.dir])
 * under the name [HANDBOOK_FILE_NAME]. The leading underscore marks the file as
 * *protected* so Anki never treats it as unused media, and files in the media
 * folder are carried by Anki's normal media sync. This matches the desktop
 * client, which stores the handbook at `collection.media/_fe_handbook.pdf`, so a
 * handbook imported on one device appears on the student's other devices after a
 * sync. Nothing copyrighted is ever bundled into the app or committed to the
 * repository. The bundled viewer itself is Mozilla's Apache-2.0 licensed PDF.js.
 */
object FeHandbookManager {
    /**
     * The synced media filename shared with the desktop client. The leading
     * underscore marks it protected, and media-folder files sync automatically.
     */
    const val HANDBOOK_FILE_NAME = "_fe_handbook.pdf"

    /**
     * The synced media file the imported handbook is stored at.
     *
     * @param mediaDir the collection's media folder, resolved by the caller via
     * `CollectionManager.withCol { media.dir }`.
     */
    fun getHandbookFile(mediaDir: File): File = File(mediaDir, HANDBOOK_FILE_NAME)

    /** Whether a handbook copy already exists in the media folder. */
    fun isHandbookImported(mediaDir: File): Boolean {
        val file = getHandbookFile(mediaDir)
        return file.exists() && file.length() > 0
    }

    /**
     * Copies the PDF pointed to by [uri] (picked via the Storage Access Framework)
     * into the synced media folder, replacing any previous copy.
     *
     * @return `true` if the copy succeeded and a non-empty file now exists.
     */
    fun importHandbook(
        context: Context,
        mediaDir: File,
        uri: Uri,
    ): Boolean {
        val dest = getHandbookFile(mediaDir)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: run {
                Timber.w("FeHandbookManager: could not open input stream for %s", uri)
                return false
            }
            val ok = dest.exists() && dest.length() > 0
            Timber.i("FeHandbookManager: imported handbook (%d bytes, ok=%b)", dest.length(), ok)
            ok
        } catch (e: Exception) {
            Timber.w(e, "FeHandbookManager: failed to import handbook")
            if (dest.exists()) dest.delete()
            false
        }
    }
}
