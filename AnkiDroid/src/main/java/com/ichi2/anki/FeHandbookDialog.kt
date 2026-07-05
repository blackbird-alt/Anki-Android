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
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.DialogFragment
import com.ichi2.anki.CollectionManager.withCol
import timber.log.Timber
import java.io.File
import java.net.URLEncoder

/**
 * Speedrun FE fork: near-fullscreen "FE Reference Handbook" screen.
 *
 * The real FE exam presents the official handbook on-screen as a *searchable* PDF.
 * To let students practise under those conditions they import **their own** copy
 * of the (NCEES-copyrighted) handbook, which is stored in the collection's synced
 * media folder (see [FeHandbookManager]) so it follows them to their other
 * devices via Anki's media sync. No copyrighted or sample PDF is ever bundled.
 *
 * This dialog is both the *upload page* and the *viewer*:
 *  - When no handbook is present (nothing uploaded locally and nothing synced in),
 *    it opens to a blank empty-state page with an **Upload** button. It never
 *    auto-launches the file picker and never shows sample content.
 *  - Tapping **Upload** launches the Storage Access Framework PDF picker, copies
 *    the chosen file into the synced media file, and renders it.
 *  - When a handbook *is* present, it renders directly in Mozilla's Apache-2.0
 *    licensed PDF.js viewer (bundled under `assets/pdfjs/`), which supplies the
 *    exam-style find/search bar, plus a **Replace** affordance to re-upload.
 */
class FeHandbookDialog : DialogFragment() {
    private lateinit var root: FrameLayout

    /**
     * SAF PDF picker. Registered as a field initializer so it is ready before the
     * fragment reaches STARTED. On a successful pick the file is copied into the
     * synced media folder and the viewer is rendered.
     */
    private val uploadLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) {
                Timber.i("FeHandbookDialog: handbook upload cancelled")
                return@registerForActivityResult
            }
            Timber.i("FeHandbookDialog: uploading handbook from %s", uri)
            launchCatchingTask {
                val mediaDir = withCol { media.dir }
                if (FeHandbookManager.importHandbook(requireContext(), mediaDir, uri)) {
                    showViewer(FeHandbookManager.getHandbookFile(mediaDir))
                } else {
                    Timber.w("FeHandbookDialog: handbook upload failed")
                }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        root =
            FrameLayout(requireContext()).apply {
                setBackgroundColor(VIEWER_BACKGROUND)
            }
        // Resolving the media folder needs the collection, so decide the initial
        // state (blank upload page vs. viewer) once it is available.
        launchCatchingTask {
            val mediaDir = withCol { media.dir }
            if (FeHandbookManager.isHandbookImported(mediaDir)) {
                showViewer(FeHandbookManager.getHandbookFile(mediaDir))
            } else {
                showEmptyState()
            }
        }
        return root
    }

    /** Blank upload page shown when no handbook has been uploaded or synced in. */
    private fun showEmptyState() {
        if (!isAdded) return
        val ctx = requireContext()
        val pad = dp(24)
        val content =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(pad, pad, pad, pad)
                layoutParams =
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
            }
        val hint =
            TextView(ctx).apply {
                text =
                    "Upload your own official NCEES FE Reference Handbook. " +
                    "It stays on your device and syncs to your other devices."
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }
        val uploadButton =
            Button(ctx).apply {
                text = "Upload your FE Reference Handbook (PDF)"
                setOnClickListener { launchUpload() }
            }
        val closeButton =
            Button(ctx).apply {
                text = "\u2715 Close"
                setOnClickListener { dismiss() }
            }
        content.addView(hint)
        content.addView(
            uploadButton,
            LinearLayout
                .LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(24) },
        )
        content.addView(
            closeButton,
            LinearLayout
                .LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(12) },
        )
        root.removeAllViews()
        root.addView(content)
    }

    /** Renders [handbook] in the PDF.js viewer with a Replace affordance. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun showViewer(handbook: File) {
        if (!isAdded) return
        Timber.i("Opening FE handbook viewer (%s)", handbook.absolutePath)
        val ctx = requireContext()

        val column =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams =
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
            }

        val closeButton =
            Button(ctx).apply {
                text = "\u2715 Close"
                setOnClickListener { dismiss() }
            }
        val replaceButton =
            Button(ctx).apply {
                text = "Replace"
                setOnClickListener { launchUpload() }
            }
        val topBar =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(VIEWER_BACKGROUND)
                addView(closeButton)
                addView(
                    Space(ctx),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(replaceButton)
            }

        val fileUrl = Uri.fromFile(handbook).toString()
        val viewerUrl = VIEWER_URL + URLEncoder.encode(fileUrl, "UTF-8")
        val webView =
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                @Suppress("DEPRECATION")
                settings.allowFileAccess = true
                @Suppress("DEPRECATION")
                settings.allowFileAccessFromFileURLs = true
                @Suppress("DEPRECATION")
                settings.allowUniversalAccessFromFileURLs = true
                setBackgroundColor(VIEWER_BACKGROUND)
                loadUrl(viewerUrl)
            }

        column.addView(
            topBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        column.addView(
            webView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        root.removeAllViews()
        root.addView(column)
    }

    private fun launchUpload() {
        Timber.i("FeHandbookDialog: launching SAF PDF picker")
        uploadLauncher.launch(arrayOf("application/pdf"))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onStart() {
        super.onStart()
        // A handbook is a reading document, so give it (nearly) the whole screen,
        // in contrast to the compact floating calculator dialog.
        dialog?.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
    }

    companion object {
        /**
         * The bundled PDF.js viewer. The handbook path is appended as a
         * URL-encoded `?file=` argument in [showViewer].
         */
        private const val VIEWER_URL = "file:///android_asset/pdfjs/web/viewer.html?file="

        private val VIEWER_BACKGROUND = Color.parseColor("#525659")

        const val TAG = "FeHandbookDialog"
    }
}
