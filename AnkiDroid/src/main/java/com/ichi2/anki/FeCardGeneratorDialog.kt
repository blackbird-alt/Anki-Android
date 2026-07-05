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
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.backend.stripHTMLAndSpecialFields
import com.ichi2.anki.libanki.Note
import com.ichi2.anki.worker.SyncWorker
import timber.log.Timber

/**
 * Sets the field named [name] to [value] when the note type actually has such a
 * field (mapping by name, given the note type's [fieldNames]). Missing fields are
 * skipped, so a note type without e.g. an "Explanation" field never crashes.
 */
private fun Note.setFieldByName(
    fieldNames: List<String>,
    name: String,
    value: String,
) {
    val idx = fieldNames.indexOf(name)
    if (idx in fields.indices) setField(idx, value)
}

/**
 * Speedrun FE fork: in-app grounded card generator.
 *
 * Lets a student pick one of the ~18 NCEES knowledge areas (mirroring the FE
 * dashboard) and a count, then generates flashcards with the AI — but *grounded*
 * on the deck's own verified cards: the fronts/backs of the existing
 * `tag:fe::<area>` cards are handed to the model as the only source lines it may
 * restate. The returned cards are previewed with checkboxes; the chosen ones are
 * added to the collection as notes tagged `fe::<area> ai::generated`.
 *
 * Graceful degradation:
 *  - The dashboard entry that opens this is hidden when no OpenAI key is set
 *    ([FeAi.isAvailable]); this dialog also guards defensively.
 *  - Generation runs off the UI thread ([FeAiClient.generateCards] uses
 *    `Dispatchers.IO`; the collection queries use `withCol`), so the app never
 *    freezes.
 *  - [FeAiClient.generateCards] returns `[]` on any error/timeout, so a failure
 *    simply shows "no cards" — it never crashes.
 */
class FeCardGeneratorDialog : DialogFragment() {
    private lateinit var areaSpinner: Spinner
    private lateinit var countInput: EditText
    private lateinit var generateButton: Button
    private lateinit var addButton: Button
    private lateinit var closeButton: Button
    private lateinit var statusView: TextView
    private lateinit var previewContainer: LinearLayout

    /** The most recent generation result, paired with its selection checkbox. */
    private val previewed = mutableListOf<Pair<GeneratedCard, CheckBox>>()
    private var busy = false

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

        val title =
            TextView(ctx).apply {
                text = getString(R.string.fe_ai_generate_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
        val disclaimer =
            TextView(ctx).apply {
                text = getString(R.string.fe_ai_generated_label)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                alpha = 0.7f
            }

        areaSpinner =
            Spinner(ctx).apply {
                adapter =
                    ArrayAdapter(
                        ctx,
                        android.R.layout.simple_spinner_dropdown_item,
                        FE_AREAS.map { it.name },
                    )
            }

        val countLabel =
            TextView(ctx).apply {
                text = getString(R.string.fe_ai_count_label)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }
        countInput =
            EditText(ctx).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText("5")
                setSingleLine(true)
            }

        generateButton =
            Button(ctx).apply {
                text = getString(R.string.fe_ai_generate)
                setOnClickListener { generate() }
            }

        statusView =
            TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(10), 0, dp(6))
            }

        previewContainer =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
        val previewScroll =
            ScrollView(ctx).apply {
                addView(previewContainer)
            }

        addButton =
            Button(ctx).apply {
                text = getString(R.string.fe_ai_add_selected)
                isEnabled = false
                setOnClickListener { addSelected() }
            }
        // Always-available way out: dismiss without adding anything.
        closeButton =
            Button(ctx).apply {
                text = getString(android.R.string.cancel)
                setOnClickListener { dismiss() }
            }

        val buttonRow =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(
                    closeButton,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(
                    addButton,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
            }

        root.addView(title)
        root.addView(disclaimer, marginTop(dp(2)))
        root.addView(areaSpinner, marginTop(dp(14)))
        root.addView(countLabel, marginTop(dp(10)))
        root.addView(countInput)
        root.addView(generateButton, marginTop(dp(12)))
        root.addView(statusView)
        root.addView(
            previewScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        root.addView(buttonRow, marginTop(dp(8)))
        return root
    }

    private fun generate() {
        if (busy) return
        val area = FE_AREAS.getOrNull(areaSpinner.selectedItemPosition) ?: return
        val n =
            countInput.text
                ?.toString()
                ?.trim()
                ?.toIntOrNull()
                ?.coerceIn(1, 30) ?: 5

        val client = FeAiClient.create(requireContext())
        if (client == null) {
            // Defensive: the entry is hidden without a key, but never crash.
            statusView.text = getString(R.string.fe_ai_unavailable)
            return
        }

        setBusy(true)
        clearPreview()
        statusView.text = getString(R.string.fe_ai_generating)

        launchCatchingTask {
            try {
                // Ground on the deck's own verified cards for this area (off the UI thread).
                val sources =
                    withCol {
                        findNotes("tag:fe::${area.key}")
                            .take(MAX_SOURCE_NOTES)
                            .mapNotNull { noteId ->
                                val note = getNote(noteId)
                                val front = stripHTMLAndSpecialFields(note.fields.getOrElse(0) { "" }).trim()
                                val back = stripHTMLAndSpecialFields(note.fields.getOrElse(1) { "" }).trim()
                                val line = listOf(front, back).filter { it.isNotBlank() }.joinToString(" — ")
                                line.ifBlank { null }
                            }
                    }
                if (sources.isEmpty()) {
                    statusView.text = getString(R.string.fe_ai_no_source_cards, area.name)
                    return@launchCatchingTask
                }

                // generateCards never throws: it returns [] on any error/timeout.
                val cards = client.generateCards(area.key, n, sources)
                if (cards.isEmpty()) {
                    statusView.text = getString(R.string.fe_ai_none_generated)
                    return@launchCatchingTask
                }
                renderPreview(cards)
                statusView.text = ""
            } finally {
                setBusy(false)
            }
        }
    }

    private fun renderPreview(cards: List<GeneratedCard>) {
        clearPreview()
        val ctx = requireContext()
        for (card in cards) {
            val checkbox =
                CheckBox(ctx).apply {
                    isChecked = true
                    text = card.front
                }
            val backView =
                TextView(ctx).apply {
                    text = card.back
                    alpha = 0.75f
                    setPadding(dp(32), 0, 0, if (card.explanation.isBlank()) dp(10) else dp(4))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                }
            previewContainer.addView(checkbox)
            previewContainer.addView(backView)
            // Show the worked solution under the answer so the student can judge it before adding.
            if (card.explanation.isNotBlank()) {
                val explanationView =
                    TextView(ctx).apply {
                        text = getString(R.string.fe_ai_worked_solution, card.explanation)
                        alpha = 0.6f
                        setPadding(dp(32), 0, 0, dp(10))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    }
                previewContainer.addView(explanationView)
            }
            previewed.add(card to checkbox)
        }
        addButton.isEnabled = true
    }

    private fun addSelected() {
        if (busy) return
        val area = FE_AREAS.getOrNull(areaSpinner.selectedItemPosition) ?: return
        val chosen = previewed.filter { it.second.isChecked }.map { it.first }
        if (chosen.isEmpty()) {
            statusView.text = getString(R.string.fe_ai_none_generated)
            return
        }
        setBusy(true)
        launchCatchingTask {
            try {
                val added =
                    withCol {
                        // Prefer the FE "FE Prep" note type (fields: Front, Back, Topic, Accent,
                        // Explanation) so the worked solution renders on flip; fall back to Basic.
                        val fePrep = notetypes.byName(FE_PREP_NOTETYPE)
                        val notetype = fePrep ?: notetypes.byName("Basic") ?: notetypes.current()
                        val fieldNames = notetype.fieldsNames
                        val deckId = decks.selected()
                        var count = 0
                        for (card in chosen) {
                            val note = newNote(notetype)
                            if (fePrep != null) {
                                // Map by field name so it survives field reordering.
                                note.setFieldByName(fieldNames, "Front", card.front)
                                note.setFieldByName(fieldNames, "Back", card.back)
                                note.setFieldByName(fieldNames, "Topic", area.name)
                                note.setFieldByName(fieldNames, "Accent", area.color)
                                note.setFieldByName(fieldNames, "Explanation", card.explanation)
                            } else {
                                note.setField(0, card.front)
                                // Basic has no Explanation field, so append the worked solution to the
                                // Back (labelled) so it still shows on flip.
                                val back =
                                    if (card.explanation.isBlank()) {
                                        card.back
                                    } else {
                                        card.back + "\n\n" + getString(R.string.fe_ai_worked_solution, card.explanation)
                                    }
                                if (note.fields.size > 1) note.setField(1, back)
                            }
                            note.addTag("fe::${area.key}")
                            note.addTag("ai::generated")
                            addNote(note, deckId)
                            count++
                        }
                        count
                    }
                Timber.i("FE AI: added %d generated card(s) to fe::%s", added, area.key)
                statusView.text = getString(R.string.fe_ai_added_cards, added)
                clearPreview()
                // Push the new cards to AnkiWeb, mirroring the DeckPicker sync path.
                if (added > 0) triggerSyncIfLoggedIn()
            } finally {
                setBusy(false)
            }
        }
    }

    /**
     * Best-effort background sync so freshly generated cards reach AnkiWeb without
     * the student having to open the Sync menu.
     *
     * Reuses AnkiDroid's own sync path: [syncAuth] returns the stored AnkiWeb
     * credentials (from `Prefs.hkey`, the same check the Sync menu / [isLoggedIn]
     * use) or `null` when no account is configured — in which case this is a
     * silent no-op (it never opens the login screen). When logged in, the sync is
     * handed to [SyncWorker] (WorkManager), so it runs off the UI thread and does
     * not block the dialog. Everything is wrapped so any failure is logged and
     * never crashes: the card-add success/UX is unaffected.
     */
    private fun triggerSyncIfLoggedIn() {
        try {
            val ctx = context?.applicationContext ?: return
            val auth = syncAuth()
            if (auth == null) {
                Timber.i("FE AI: no sync account configured; skipping AnkiWeb sync")
                return
            }
            Timber.i("FE AI: triggering background sync to AnkiWeb for new cards")
            SyncWorker.start(ctx, auth, shouldFetchMedia())
        } catch (e: Exception) {
            Timber.w(e, "FE AI: failed to trigger background sync (ignored)")
        }
    }

    private fun clearPreview() {
        previewContainer.removeAllViews()
        previewed.clear()
        addButton.isEnabled = false
    }

    private fun setBusy(value: Boolean) {
        busy = value
        generateButton.isEnabled = !value
        if (value) addButton.isEnabled = false
    }

    private fun marginTop(px: Int) =
        LinearLayout
            .LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = px }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
            setGravity(Gravity.CENTER)
        }
    }

    /**
     * One selectable NCEES knowledge area: display name, `fe::` tag key, and the
     * chip accent colour mirrored from the FE dashboard (used for the FE Prep
     * note's Accent field).
     */
    private data class FeArea(
        val name: String,
        val key: String,
        val color: String,
    )

    companion object {
        const val TAG = "FeCardGeneratorDialog"

        /** Cap the grounding context so a huge deck doesn't blow up the request. */
        private const val MAX_SOURCE_NOTES = 80

        /**
         * The FE worked-solution note type (fields: Front, Back, Topic, Accent,
         * Explanation) synced from desktop. When present, generated cards use it
         * so the explanation renders on flip; otherwise we fall back to Basic.
         */
        private const val FE_PREP_NOTETYPE = "FE Prep"

        // The ~18 NCEES knowledge areas, in points-at-stake weight order. Mirrors
        // the FE dashboard (FeDashboardFragment.FE_TOPICS) and the desktop —
        // including the per-area chip accent colour.
        private val FE_AREAS =
            listOf(
                FeArea("Mathematics", "mathematics", "#5C9BFF"),
                FeArea("Circuit Analysis", "circuit_analysis", "#E7A867"),
                FeArea("Power Systems", "power_systems", "#F2849E"),
                FeArea("Electronics", "electronics", "#C58BF2"),
                FeArea("Digital Systems", "digital_systems", "#5FD0C0"),
                FeArea("Engineering Sciences", "engineering_sciences", "#D9A066"),
                FeArea("Control Systems", "control_systems", "#6FA8DC"),
                FeArea("Signal Processing", "signal_processing", "#7FB2F0"),
                FeArea("Linear Systems", "linear_systems", "#9AA7F0"),
                FeArea("Electromagnetics", "electromagnetics", "#8FD0A0"),
                FeArea("Communications", "communications", "#E0A45C"),
                FeArea("Computer Systems", "computer_systems", "#7FC8D8"),
                FeArea("Probability & Statistics", "probability_statistics", "#8FBCE0"),
                FeArea("Electrical Materials", "properties_of_electrical_materials", "#C79AD8"),
                FeArea("Computer Networks", "computer_networks", "#6FB0C8"),
                FeArea("Software Development", "software_development", "#B7A6F0"),
                FeArea("Engineering Economics", "engineering_economics", "#D8B36A"),
                FeArea("Ethics", "ethics", "#8AC0A8"),
            )
    }
}
