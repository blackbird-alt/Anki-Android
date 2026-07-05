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

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.fragment.app.DialogFragment
import timber.log.Timber

/**
 * Speedrun FE fork: an on-screen scientific calculator that students can pull up
 * during a review session, mirroring the desktop, so they practise under real FE
 * exam conditions.
 *
 * Hosts a [WebView] loading the self-contained, NCEES/TI-30XS MultiView-faithful
 * `fe-calculator.html` bundled in `assets`. Shown as a compact floating dialog
 * (not fullscreen) from the reviewer's overflow menu (both the legacy [Reviewer]
 * and the new [com.ichi2.anki.ui.windows.reviewer.ReviewerFragment]), so the
 * problem stays visible behind it.
 */
class FeCalculatorDialog : DialogFragment() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        Timber.i("Opening FE calculator")
        return WebView(requireContext()).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            setBackgroundColor(Color.parseColor("#0b1220"))
            loadUrl(CALCULATOR_URL)
        }
    }

    override fun onStart() {
        super.onStart()
        // A compact, calculator-shaped floating dialog that leaves the problem
        // visible behind it. Sized in dp but capped to the screen so it stays
        // usable on small devices; the dimmed backdrop keeps focus on the keypad.
        dialog?.window?.apply {
            val dm = resources.displayMetrics
            val width = minOf((320 * dm.density).toInt(), (dm.widthPixels * 0.9).toInt())
            val height = minOf((560 * dm.density).toInt(), (dm.heightPixels * 0.8).toInt())
            setLayout(width, height)
            setBackgroundDrawable(ColorDrawable(Color.parseColor("#0b1220")))
        }
    }

    companion object {
        private const val CALCULATOR_URL = "file:///android_asset/fe-calculator.html"

        const val TAG = "FeCalculatorDialog"
    }
}
