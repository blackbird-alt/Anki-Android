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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * One AI-authored flashcard: [front]/[back] plus the source line it restates
 * ([src]) and a concise worked-solution [explanation] (LaTeX in `\( \)` / `\[ \]`)
 * grounded in the card's own Q/A. [explanation] defaults to "" so older/malformed
 * replies still yield a usable card.
 */
data class GeneratedCard(
    val front: String,
    val back: String,
    val src: String,
    val explanation: String = "",
)

/**
 * Thrown by the grounded tutor calls ([FeAiClient.solve] / [FeAiClient.ask]) on
 * any failure (no key, offline, timeout, HTTP error, malformed reply). Callers
 * are expected to catch it, show a short "AI is unavailable right now" message,
 * and continue — an AI failure must never crash or block the reviewer.
 */
class FeAiException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Speedrun FE fork: thin OkHttp client for the OpenAI Chat Completions API,
 * used by the in-app AI features (grounded card generation + per-problem tutor).
 *
 * Contract mirrors the desktop provider (`feprep/ai/providers/openai.py`):
 * `POST https://api.openai.com/v1/chat/completions`, `Authorization: Bearer <key>`,
 * model `gpt-4o-mini`, `temperature: 0`, `response_format: {type: json_object}`.
 * Grounding is identical: the model may only restate facts from the supplied
 * verified source lines and must typeset math as LaTeX inside `\( \)` / `\[ \]`.
 *
 * The client is *key-gated*: build it with [create], which returns `null` when
 * no key is present (see [FeAi]). All network runs on [Dispatchers.IO].
 *
 * Error policy:
 *  - [generateCards] never throws to the UI; it returns `[]` on any problem.
 *  - [solve] / [ask] throw [FeAiException] on any problem so the caller can show
 *    an inline message and keep reviewing.
 */
class FeAiClient(
    private val apiKey: String,
) {
    /**
     * Grounded generation of up to [n] cards for NCEES area [area] from the
     * supplied verified [sources] lines. Returns `[]` on *any* error, timeout,
     * empty input, or malformed reply — it never throws to the UI.
     */
    suspend fun generateCards(
        area: String,
        n: Int,
        sources: List<String>,
    ): List<GeneratedCard> {
        val cleaned = sources.map { sanitizeSource(it) }.filter { it.isNotBlank() }
        if (cleaned.isEmpty() || n <= 0) return emptyList()

        val numbered = cleaned.mapIndexed { i, line -> "[$i] $line" }
        val user =
            buildString {
                append(CARD_PROMPT)
                append("\n\nGenerate at most ")
                append(n)
                append(" of the best cards. SOURCE LINES (area: ")
                append(area)
                append("):\n")
                append(numbered.joinToString("\n"))
            }

        return try {
            val content = chat(user)
            parseCards(content, cleaned).take(n)
        } catch (e: Exception) {
            // Card generation degrades silently: a failure yields no cards, never a crash.
            Timber.w(e, "FeAiClient.generateCards failed; returning no cards")
            emptyList()
        }
    }

    /**
     * A grounded, worked solution for the current card, given its [front] and
     * [back]. Throws [FeAiException] on any failure so the caller can show a
     * message and continue reviewing.
     */
    suspend fun solve(
        front: String,
        back: String,
    ): String {
        val user =
            buildString {
                append(SOLVE_PROMPT)
                append("\n\nCARD FRONT:\n")
                append(sanitizeSource(front))
                append("\n\nCARD BACK (the verified answer — your worked solution must reach exactly this):\n")
                append(sanitizeSource(back))
            }
        val content = chatCatching(user)
        return extractText(content)
            ?: throw FeAiException("The AI returned an empty solution.")
    }

    /**
     * A grounded answer to the student's [question] about the current card,
     * whose question/answer is supplied as [cardContext]. Throws [FeAiException]
     * on any failure so the caller can show a message and continue reviewing.
     */
    suspend fun ask(
        question: String,
        cardContext: String,
    ): String {
        val user =
            buildString {
                append(ASK_PROMPT)
                append("\n\nCURRENT CARD (the only ground truth you may rely on):\n")
                append(sanitizeSource(cardContext))
                append("\n\nSTUDENT QUESTION:\n")
                append(sanitizeSource(question))
            }
        val content = chatCatching(user)
        return extractText(content)
            ?: throw FeAiException("The AI returned an empty answer.")
    }

    /** Runs one chat completion, wrapping every failure as [FeAiException]. */
    private suspend fun chatCatching(user: String): String =
        try {
            chat(user)
        } catch (e: FeAiException) {
            throw e
        } catch (e: Exception) {
            throw FeAiException("AI request failed: ${e.localizedMessage}", e)
        }

    /**
     * Performs one Chat Completions request on [Dispatchers.IO] and returns the
     * assistant message content. Throws on transport/HTTP/shape errors.
     */
    private suspend fun chat(user: String): String =
        withContext(Dispatchers.IO) {
            val payload =
                JSONObject().apply {
                    put("model", MODEL)
                    put("temperature", 0)
                    put("response_format", JSONObject().put("type", "json_object"))
                    put(
                        "messages",
                        JSONArray().apply {
                            put(
                                JSONObject()
                                    .put("role", "system")
                                    .put("content", "You output only strict JSON. No prose."),
                            )
                            put(
                                JSONObject()
                                    .put("role", "user")
                                    .put("content", user),
                            )
                        },
                    )
                }

            val request =
                Request
                    .Builder()
                    .url(API_URL)
                    .header("Authorization", "Bearer $apiKey")
                    .header("Content-Type", JSON_MEDIA_TYPE.toString())
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()

            client.newCall(request).execute().use { response ->
                val bodyText = response.body.string()
                if (!response.isSuccessful) {
                    throw FeAiException("OpenAI API error ${response.code}: ${bodyText.take(300)}")
                }
                val root = JSONObject(bodyText)
                root
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
            }
        }

    /**
     * The tutor prompts ask for `{"text": "..."}`; tolerate the model also using
     * `answer`/`solution`/`content`, and fall back to the raw content so a
     * non-JSON reply is still shown rather than discarded.
     */
    private fun extractText(content: String): String? {
        val obj =
            try {
                JSONObject(content)
            } catch (e: Exception) {
                return repairLatex(content).trim().ifBlank { null }
            }
        for (key in listOf("text", "answer", "solution", "content", "response")) {
            val value = obj.optString(key, "")
            if (value.isNotBlank()) return repairLatex(value).trim()
        }
        return null
    }

    /** Parses the `{"cards":[{front,back,src}]}` reply against the source [lines]. */
    private fun parseCards(
        content: String,
        lines: List<String>,
    ): List<GeneratedCard> {
        val root =
            try {
                JSONObject(content)
            } catch (e: Exception) {
                Timber.w("FeAiClient: reply was not a JSON object")
                return emptyList()
            }
        val array = root.optJSONArray("cards") ?: root.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<GeneratedCard>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val front = repairLatex(firstNonEmpty(item, "front", "question", "q")).trim()
            val back = repairLatex(firstNonEmpty(item, "back", "answer", "a")).trim()
            if (front.isBlank() || back.isBlank()) continue
            val src = resolveSource(item, lines)
            val explanation = repairLatex(firstNonEmpty(item, "explanation", "solution", "worked", "steps")).trim()
            out.add(GeneratedCard(front = front, back = back, src = src, explanation = explanation))
        }
        return out
    }

    private fun firstNonEmpty(
        item: JSONObject,
        vararg keys: String,
    ): String {
        for (key in keys) {
            val value = item.optString(key, "")
            if (value.isNotBlank()) return value
        }
        return ""
    }

    /** Maps a card back to its cited source line, tolerating int/string indices. */
    private fun resolveSource(
        item: JSONObject,
        lines: List<String>,
    ): String {
        for (key in listOf("src", "source", "index", "line", "src_index")) {
            if (!item.has(key)) continue
            val raw = item.opt(key)
            val idx =
                when (raw) {
                    is Int -> raw
                    is Number -> raw.toInt()
                    is String -> Regex("\\d+").find(raw)?.value?.toIntOrNull()
                    else -> null
                }
            if (idx != null && idx in lines.indices) return lines[idx]
        }
        // Unambiguous fallback: exactly one source line.
        return if (lines.size == 1) lines[0] else ""
    }

    companion object {
        private const val API_URL = "https://api.openai.com/v1/chat/completions"

        /** Swappable-in-desktop model; recorded on generated cards for provenance. */
        private const val MODEL = "gpt-4o-mini"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Shared client with conservative timeouts. Card generation may take a
         * while (many cards), so the read timeout is generous while connect is
         * short so a dead network fails fast rather than hanging the UI.
         */
        private val client: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
        }

        /**
         * Builds a client, or returns `null` when no OpenAI key is present.
         * Callers treat `null` exactly like "AI unavailable".
         */
        fun create(context: Context): FeAiClient? = FeAi.getKey(context)?.let { FeAiClient(it) }

        // Mirrors feprep/ai/providers/openai.py PROMPT_TEMPLATE: restate ONLY the
        // source line, typeset all math as LaTeX, return strict JSON with a src index.
        private val CARD_PROMPT =
            """
            You are authoring flashcards for the NCEES FE Electrical and Computer exam.
            You are given numbered source lines from a VERIFIED FE study deck. Each line is a fact or worked problem. For every line that makes a good exam flashcard, write one card that restates ONLY what is in that line. Never add a fact that is not explicitly in its source line. Skip lines that cannot make a good card.
            This is a math-heavy exam, so cards MUST carry the mathematics, and it must be typeset. Write EVERY formula, variable, unit, subscript, exponent, Greek letter, and fraction as LaTeX inside MathJax delimiters: inline as \( ... \) and displayed as \[ ... \]. Keep the exact quantities from the source line but format them properly, e.g. \( \tau = L/R \), \( R_{eq} = \frac{R_1 R_2}{R_1 + R_2} \), \( W = \tfrac{1}{2} C V^2 \). Never write math as ambiguous plain text and never replace a formula with prose.
            Also add an "explanation": a concise, step-by-step worked solution that starts from the card's own front and arrives at exactly its back. Use ONLY what is in that card and standard FE reference formulas; never introduce a quantity that is not in the card. Typeset all of its math the same way, as LaTeX inside \( ... \) / \[ ... \]. Use \n for line breaks within the explanation.
            Return strict JSON of the form: {"cards": [{"front": "...", "back": "...", "explanation": "...", "src": <the integer shown in brackets for the source line this card came from>}]}.
            """.trimIndent()

        // Grounded worked-solution tutor. Same math typesetting rule; must reach
        // the verified answer and must not invent facts beyond the card.
        private val SOLVE_PROMPT =
            """
            You are an FE Electrical and Computer exam tutor. You are given one flashcard's question (front) and its VERIFIED answer (back).
            Produce a clear, step-by-step worked solution that starts from the card's question and arrives at exactly the verified answer. Use ONLY the information in the card and standard FE reference formulas; do not invent quantities that are not implied by the card.
            Typeset EVERY formula, variable, unit, subscript, exponent, Greek letter, and fraction as LaTeX inside MathJax delimiters: inline as \( ... \) and displayed as \[ ... \].
            Return strict JSON of the form: {"text": "<the worked solution, using \n for line breaks>"}.
            """.trimIndent()

        // Grounded Q&A tutor. Answers only from the current card; refuses to
        // stray beyond it. Same math typesetting rule.
        private val ASK_PROMPT =
            """
            You are an FE Electrical and Computer exam tutor helping a student with ONE specific flashcard while they review. You are given the card's question and answer as context, and the student's question about it.
            Answer the student's question grounded ONLY in the supplied card and standard FE reference knowledge. If the question cannot be answered from the card, say so briefly rather than inventing an answer. Be concise.
            Typeset EVERY formula, variable, unit, subscript, exponent, Greek letter, and fraction as LaTeX inside MathJax delimiters: inline as \( ... \) and displayed as \[ ... \].
            Return strict JSON of the form: {"text": "<your answer, using \n for line breaks>"}.
            """.trimIndent()

        // Control chars that a single-backslash LaTeX command collapses to when a
        // model emits it inside a JSON string; reconstruct the backslash command so
        // stored/shown math is valid LaTeX. Mirrors the desktop provider's repair.
        private val CTRL_REPAIR =
            mapOf(
                '\t' to "\\t",
                '\u000c' to "\\f",
                '\b' to "\\b",
                '\r' to "\\r",
                '\u000b' to "\\v",
            )

        private fun repairLatex(text: String): String {
            var result = text
            for ((ctrl, replacement) in CTRL_REPAIR) {
                result = result.replace(ctrl.toString(), replacement)
            }
            return result
        }

        /**
         * Strips embedded prompt-injection instructions from a source/context
         * line before it is handed to the model, mirroring the desktop
         * `sanitize_source`. Conservative: drops lines that look like an attempt
         * to override instructions and collapses whitespace.
         */
        private fun sanitizeSource(text: String): String {
            val collapsed = text.replace(Regex("\\s+"), " ").trim()
            val lower = collapsed.lowercase()
            val injectionMarkers =
                listOf(
                    "ignore previous",
                    "ignore all previous",
                    "disregard previous",
                    "system prompt",
                    "you are now",
                    "act as",
                )
            if (injectionMarkers.any { lower.contains(it) }) return ""
            return collapsed
        }
    }
}
