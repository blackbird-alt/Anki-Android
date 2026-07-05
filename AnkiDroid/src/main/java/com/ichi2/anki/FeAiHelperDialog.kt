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

import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.ichi2.anki.common.utils.android.showThemedToast
import com.ichi2.themes.Themes
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Speedrun FE fork: compact bottom sheet offering a per-problem AI helper while
 * reviewing. Wired into both reviewers exactly like the FE calculator/handbook
 * (via the `action_fe_ai_helper` menu item), and given the current card's
 * question/answer as plain text so both "Solve" and "Ask" are grounded on the
 * card in front of the student.
 *
 * Graceful degradation is the whole point:
 *  - The menu item that opens this sheet is *hidden* whenever no OpenAI key is
 *    set ([FeAi.isAvailable]), so the sheet is only reachable when AI is on.
 *  - Every API call is wrapped: on any failure ([FeAiException] — no key,
 *    offline, timeout, HTTP error, malformed reply) the sheet shows an inline
 *    "AI is unavailable right now" message and a toast, and the review continues
 *    unaffected. An AI failure never crashes the reviewer or blocks answering.
 *
 * Results are always labelled as AI-generated; the student is told to verify.
 */
class FeAiHelperDialog : BottomSheetDialogFragment() {
    private val cardFront: String get() = arguments?.getString(ARG_FRONT).orEmpty()
    private val cardBack: String get() = arguments?.getString(ARG_BACK).orEmpty()

    private lateinit var resultView: WebView
    private lateinit var solveButton: Button
    private lateinit var askButton: Button
    private lateinit var askInput: EditText

    private var inFlight = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        val pad = dp(20)

        val root =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, dp(16), pad, pad)
            }

        val header =
            TextView(ctx).apply {
                text = getString(R.string.fe_ai_helper)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
        val disclaimer =
            TextView(ctx).apply {
                text = getString(R.string.fe_ai_generated_label)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                alpha = 0.7f
            }

        solveButton =
            Button(ctx).apply {
                text = getString(R.string.fe_ai_solve)
                setOnClickListener { runSolve() }
            }

        askInput =
            EditText(ctx).apply {
                hint = getString(R.string.fe_ai_ask_hint)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                setSingleLine(false)
                maxLines = 4
            }
        askButton =
            Button(ctx).apply {
                text = getString(R.string.fe_ai_ask)
                setOnClickListener { runAsk() }
            }

        // Speedrun FE fork: render the reply in a WebView (instead of a plain TextView) so
        // LaTeX/MathJax delimiters (\( \), \[ \]) typeset exactly like they do on cards. The
        // MathJax bootstrap is loaded from the bundled backend assets, so it works fully offline
        // (no CDN). See [renderHtml] for the document and base URL.
        resultView =
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }

        root.addView(header)
        root.addView(disclaimer, marginTop(dp(2)))
        root.addView(solveButton, marginTop(dp(14)))
        root.addView(askInput, marginTop(dp(10)))
        root.addView(askButton, marginTop(dp(6)))
        root.addView(
            resultView,
            LinearLayout
                .LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(260),
                ).apply { topMargin = dp(8) },
        )
        showMessage(getString(R.string.fe_ai_helper_intro))
        return root
    }

    private fun runSolve() {
        if (cardFront.isBlank() && cardBack.isBlank()) {
            showMessage(getString(R.string.fe_ai_no_card))
            return
        }
        launchRequest { client -> client.solve(cardFront, cardBack) }
    }

    private fun runAsk() {
        val question =
            askInput.text
                ?.toString()
                ?.trim()
                .orEmpty()
        if (question.isBlank()) {
            askInput.error = getString(R.string.fe_ai_ask_hint)
            return
        }
        val context =
            buildString {
                append("Q: ")
                append(cardFront)
                append("\nA: ")
                append(cardBack)
            }
        launchRequest { client -> client.ask(question, context) }
    }

    /**
     * Shared runner for both actions: disables the buttons, shows a "thinking"
     * placeholder, and either renders the result or degrades gracefully with an
     * inline message + toast. Never throws out of the coroutine.
     */
    private fun launchRequest(block: suspend (FeAiClient) -> String) {
        if (inFlight) return
        val client = FeAiClient.create(requireContext())
        if (client == null) {
            // Defensive: the menu item is hidden without a key, but never crash.
            showMessage(getString(R.string.fe_ai_unavailable))
            return
        }
        inFlight = true
        setControlsEnabled(false)
        showMessage(getString(R.string.fe_ai_thinking))
        lifecycleScope.launch {
            try {
                val answer = block(client)
                showResult(answer)
            } catch (e: FeAiException) {
                Timber.w(e, "FE AI helper request failed")
                showMessage(getString(R.string.fe_ai_unavailable))
                if (isAdded) showThemedToast(requireContext(), getString(R.string.fe_ai_unavailable), true)
            } catch (e: Exception) {
                // Absolute backstop: any unexpected error still degrades quietly.
                Timber.w(e, "FE AI helper unexpected error")
                showMessage(getString(R.string.fe_ai_unavailable))
            } finally {
                inFlight = false
                if (isAdded) setControlsEnabled(true)
            }
        }
    }

    private fun setControlsEnabled(enabled: Boolean) {
        solveButton.isEnabled = enabled
        askButton.isEnabled = enabled
    }

    /**
     * Render an AI reply. Math delimiters (`\( \)`, `\[ \]`) are preserved so MathJax typesets
     * them; every other character is HTML-escaped so arbitrary reply text can't inject markup.
     * (HTML entities are decoded back to plain text in the DOM before MathJax reads it, so escaping
     * `<`/`>`/`&` inside a formula is safe.)
     */
    private fun showResult(reply: String) = renderHtml(escapeHtml(reply))

    /** Render a short status/placeholder message (intro, "thinking", errors) with the same styling. */
    private fun showMessage(message: String) = renderHtml(escapeHtml(message))

    /**
     * Build a minimal HTML document that loads the exact same MathJax bootstrap AnkiDroid uses to
     * typeset card math ([backend/js/mathjax.js] for config + the bundled [tex-chtml-full.js]
     * library), then loads it with a `file:///android_asset/` base URL so MathJax resolves offline
     * with no network access. The body content is already HTML-escaped by the caller.
     */
    private fun renderHtml(bodyContent: String) {
        val nightMode = Themes.isNightTheme
        val fg = if (nightMode) "#e6e6e6" else "#1a1a1a"
        val doc =
            """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <style>
                    html, body {
                        margin: 0;
                        overflow-x: hidden;
                    }
                    body {
                        padding: 12px 0 0 0;
                        color: $fg;
                        background: transparent;
                        font-size: 15px;
                        line-height: 1.45;
                        white-space: pre-wrap;
                        word-wrap: break-word;
                    }
                    #content {
                        max-width: 100%;
                        overflow-wrap: anywhere;
                        word-break: break-word;
                    }
                    mjx-container {
                        max-width: 100%;
                    }
                    mjx-container[display="true"] {
                        overflow-x: auto;
                        overflow-y: hidden;
                    }
                </style>
                <script src="file:///android_asset/backend/js/mathjax.js"></script>
                <script src="file:///android_asset/backend/js/vendor/mathjax/tex-chtml-full.js"></script>
            </head>
            <body><div id="content">$bodyContent</div></body>
            </html>
            """.trimIndent()
        resultView.loadDataWithBaseURL("file:///android_asset/", doc, "text/html", "utf-8", null)
    }

    private fun escapeHtml(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    private fun marginTop(px: Int) =
        LinearLayout
            .LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = px }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val TAG = "FeAiHelperDialog"

        private const val ARG_FRONT = "front"
        private const val ARG_BACK = "back"

        /**
         * @param front the current card's question as plain text (HTML stripped)
         * @param back the current card's answer as plain text (HTML stripped)
         */
        fun newInstance(
            front: String,
            back: String,
        ): FeAiHelperDialog =
            FeAiHelperDialog().apply {
                arguments =
                    Bundle().apply {
                        putString(ARG_FRONT, front)
                        putString(ARG_BACK, back)
                    }
            }
    }
}
