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

import androidx.fragment.app.FragmentManager

/**
 * Speedrun FE fork: shared wiring that lets both the legacy [Reviewer] and the new
 * [com.ichi2.anki.ui.windows.reviewer.ReviewerFragment] open the FE Reference
 * Handbook from their overflow menu.
 *
 * All of the state handling lives in [FeHandbookDialog], which is both the upload
 * page and the viewer: it decides whether to show the blank upload state or render
 * the handbook (uploaded here or synced in from another device), owns the SAF
 * picker, and stores the file in the collection's synced media folder (see
 * [FeHandbookManager]). This opener simply shows that dialog; it never
 * auto-launches the file picker.
 */
class FeHandbookOpener(
    private val fragmentManager: () -> FragmentManager,
) {
    /** Opens the handbook screen (blank upload page or viewer, decided by the dialog). */
    fun open() {
        FeHandbookDialog().show(fragmentManager(), FeHandbookDialog.TAG)
    }
}
