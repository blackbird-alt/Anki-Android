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
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import anki.decks.Deck
import anki.decks.DeckKt.FilteredKt.searchTerm
import anki.decks.DeckKt.filtered
import anki.decks.filteredDeckForUpdate
import com.google.android.material.appbar.MaterialToolbar
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.common.utils.android.showThemedToast
import com.ichi2.anki.utils.ext.showDialogFragment

/**
 * Speedrun FE fork: the phone-side FE Electrical & Computer dashboard.
 *
 * Renders the same visual language as the desktop dashboard (dark navy panel,
 * copper accent, colour-coded knowledge-area tiles grouped into Durable and
 * Cram tracks, in points-at-stake weight order). Each tile shows the NCEES
 * question-count range for that area plus how many cards in the collection are
 * tagged to it and how many were studied today.
 *
 * The per-area counts come from ordinary tag searches on the shared engine, so
 * this screen needs no AI and works fully offline.
 */
class FeDashboardFragment : Fragment(R.layout.fragment_fe_dashboard) {
    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?,
    ) {
        super.onViewCreated(view, savedInstanceState)

        val toolbar = view.findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.title = "FE Electrical & Computer"
        // Speedrun FE fork: this dashboard is the app's home screen, not a sub-screen, so drop the
        // Up/Back affordance entirely. The normal deck list is reachable from the overflow menu below.
        toolbar.navigationIcon = null
        (requireActivity() as AppCompatActivity).setSupportActionBar(toolbar)

        // Speedrun FE fork: this dashboard is the home screen, so Back exits the app rather than
        // revealing the DeckPicker that sits beneath it in the launch task.
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    requireActivity().finishAffinity()
                }
            },
        )

        // Speedrun FE fork: overflow entry to generate cards with AI. The item is HIDDEN when no
        // OpenAI key is set (see FeAi.isAvailable); the dashboard also renders an on-screen hint so
        // the student knows how to enable it. Generation itself runs off the UI thread.
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(
                    menu: Menu,
                    menuInflater: MenuInflater,
                ) {
                    menuInflater.inflate(R.menu.fe_dashboard, menu)
                    // Speedrun FE fork: since the dashboard replaces the deck list as the home
                    // screen, add an explicit way back to the normal decks. Added in code (not the
                    // menu xml) so this stays contained to the dashboard fragment.
                    menu.add(Menu.NONE, MENU_ITEM_DECKS, Menu.NONE, "Decks")
                }

                override fun onPrepareMenu(menu: Menu) {
                    menu.findItem(R.id.action_fe_generate_cards)?.isVisible = FeAi.isAvailable(requireContext())
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    when (menuItem.itemId) {
                        MENU_ITEM_DECKS -> {
                            startActivity(Intent(requireContext(), DeckPicker::class.java))
                            return true
                        }
                        R.id.action_fe_generate_cards -> {
                            if (!FeAi.isAvailable(requireContext())) {
                                showThemedToast(requireContext(), getString(R.string.fe_ai_set_key_hint), false)
                                return true
                            }
                            showDialogFragment(FeCardGeneratorDialog())
                            return true
                        }
                        else -> return false
                    }
                }
            },
            viewLifecycleOwner,
        )

        val webView = view.findViewById<WebView>(R.id.web_view)
        webView.setBackgroundColor(Color.parseColor("#0b1220"))
        // Interactive like the desktop: tiles/buttons use `fe:` links that we
        // intercept here and turn into a study session (mirrors desktop pycmd).
        webView.webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val url = request?.url?.toString() ?: return false
                    if (url.startsWith("fe:")) {
                        onFeAction(url.removePrefix("fe:"))
                        return true
                    }
                    return false
                }
            }

        launchCatchingTask {
            val counts = HashMap<String, Int>()
            val studied = HashMap<String, Int>()
            lateinit var scores: List<ScorePanel>
            withCol {
                for (topic in FE_TOPICS) {
                    counts[topic.key] = findCards("tag:fe::${topic.key}").size
                    studied[topic.key] = findCards("tag:fe::${topic.key} rated:1").size
                }
                // Three honest scores from the shared Rust engine (no AI).
                val mem = backend.memoryScore(search = "is:review OR is:learn")
                val perf = backend.performanceScore(search = "tag:track::durable")
                val rdy = backend.readinessScore(search = "is:review OR is:learn")

                fun ev(
                    reviews: Int,
                    count: String,
                    unit: String,
                    coverage: Double,
                ) = "evidence: $reviews reviews &middot; $count $unit &middot; " +
                    "${"%.0f".format(coverage * 100)}% coverage"
                scores =
                    listOf(
                        ScorePanel(
                            "Memory",
                            mem.shown,
                            mem.pointEstimate,
                            mem.rangeLow,
                            mem.rangeHigh,
                            if (mem.shown) mem.mainReason else mem.withheldReason,
                            mem.nextAction,
                            ev(mem.gradedReviews, mem.topicsCovered.toString(), "topics", mem.coverage),
                        ),
                        ScorePanel(
                            "Performance",
                            perf.shown,
                            perf.pointEstimate,
                            perf.rangeLow,
                            perf.rangeHigh,
                            if (perf.shown) perf.mainReason else perf.withheldReason,
                            perf.nextAction,
                            ev(perf.gradedReviews, perf.topicsCovered.toString(), "topics", perf.coverage),
                        ),
                        ScorePanel(
                            "Readiness",
                            rdy.shown,
                            rdy.passProbability,
                            rdy.rangeLow,
                            rdy.rangeHigh,
                            if (rdy.shown) rdy.mainReason else rdy.withheldReason,
                            rdy.nextAction,
                            ev(rdy.gradedReviews, "${rdy.areasCovered}/${rdy.areasTotal}", "areas", rdy.coverage),
                        ),
                    )
            }
            val aiAvailable = FeAi.isAvailable(requireContext())
            webView.loadDataWithBaseURL(null, buildHtml(counts, studied, scores, aiAvailable), "text/html", "UTF-8", null)
        }
    }

    /**
     * Handle a tap from the dashboard WebView. Mirrors the desktop: study a
     * whole track, a single area, or everything.
     *
     * Anki filtered (dynamic) decks are mutually exclusive — a card can live in at
     * most one at a time. So instead of a deck per scope (which would fight over
     * the same fe:: cards), every action builds/rebuilds a SINGLE reusable
     * "FE Study" filtered deck with the appropriate search. Rebuilding releases the
     * deck's previously-gathered cards back to their home decks and re-gathers per
     * the new search, so switching scopes always works and nothing is stranded.
     *
     * Before building we also empty any leftover FE filtered decks (including the
     * per-area/track decks the earlier version of this screen created) so their
     * trapped cards are available to gather. Emptying is non-destructive: cards
     * return to their home decks.
     */
    private fun onFeAction(action: String) {
        val query =
            when {
                action == "all" -> "tag:fe::*"
                action == "track:durable" -> trackSearch(durable = true)
                action == "track:cram" -> trackSearch(durable = false)
                action.startsWith("area:") -> {
                    val key = action.removePrefix("area:")
                    if (FE_TOPICS.none { it.key == key }) return
                    "tag:fe::$key"
                }
                else -> return
            }
        launchCatchingTask {
            withCol {
                // Release cards held by any FE dashboard filtered deck ("FE Study" plus the older
                // "FE: All" / "FE Track: ..." / "FE: <area>" decks) so this rebuild can gather them.
                for (deck in decks.allNamesAndIds(includeFiltered = true)) {
                    val isFeDeck = deck.name.startsWith("FE:") || deck.name.startsWith("FE ")
                    if (isFeDeck && decks.isFiltered(deck.id)) {
                        sched.emptyFilteredDeck(deck.id)
                    }
                }
                // Build (or rebuild) the one reusable FE filtered deck for this scope.
                val existing = decks.idForName(FE_STUDY_DECK)
                val data =
                    filteredDeckForUpdate {
                        id = existing ?: 0L
                        name = FE_STUDY_DECK
                        config =
                            filtered {
                                reschedule = true
                                searchTerms.add(
                                    searchTerm {
                                        search = query
                                        limit = 9999
                                        order = Deck.Filtered.SearchTerm.Order.RANDOM
                                    },
                                )
                            }
                    }
                val id = sched.addOrUpdateFilteredDeck(data).id
                decks.select(id)
            }
            startActivity(Reviewer.getIntent(requireContext()))
        }
    }

    /** OR of the fe:: tags for every area on the given track (durable/cram). */
    private fun trackSearch(durable: Boolean): String {
        val terms = FE_TOPICS.filter { it.durable == durable }.joinToString(" OR ") { "tag:fe::${it.key}" }
        return if (terms.isEmpty()) "tag:fe::*" else "($terms)"
    }

    /**
     * Replace every raw fe:: topic key (e.g. "digital_systems") embedded in an engine reason
     * string with its human display name (e.g. "Digital Systems"). Keys contain underscores, so
     * we match on word boundaries to avoid touching partial words. Longest keys are replaced first
     * so a key that is a substring of another (e.g. "computer_systems" vs a longer key) can't be
     * clobbered. Purely a label swap — no behaviour change.
     */
    private fun prettifyTopicKeys(text: String): String {
        if (text.isEmpty()) return text
        var result = text
        for (topic in FE_TOPICS.sortedByDescending { it.key.length }) {
            result = result.replace(Regex("\\b${Regex.escape(topic.key)}\\b"), topic.name)
        }
        return result
    }

    /** A rendered score (memory / performance / readiness) for the dashboard. */
    private data class ScorePanel(
        val label: String,
        val shown: Boolean,
        val estimate: Double,
        val low: Double,
        val high: Double,
        val reason: String,
        val nextAction: String,
        val evidence: String,
    )

    private fun buildHtml(
        counts: Map<String, Int>,
        studied: Map<String, Int>,
        scores: List<ScorePanel>,
        aiAvailable: Boolean,
    ): String {
        val covered = FE_TOPICS.count { (counts[it.key] ?: 0) > 0 }
        val total = FE_TOPICS.sumOf { counts[it.key] ?: 0 }
        val studiedToday = FE_TOPICS.sumOf { studied[it.key] ?: 0 }

        fun scorePanel(s: ScorePanel): String {
            val next =
                if (s.nextAction.isNotEmpty()) {
                    """<div class="score-next">Next: ${s.nextAction}</div>"""
                } else {
                    ""
                }
            return if (s.shown) {
                val lo = "%.0f".format(s.low * 100)
                val hi = "%.0f".format(s.high * 100)
                val pt = "%.0f".format(s.estimate * 100)
                // Lead with the honest range; the point estimate is small and
                // clearly labelled as the mid, never a bare headline number.
                """
                <div class="score">
                  <div class="score-top"><span class="score-chip">${s.label}</span>
                    <span class="score-range">best ~$pt%</span></div>
                  <div class="score-val">$lo&ndash;$hi<span class="score-unit">%</span></div>
                  <div class="score-note">${s.reason}</div>
                  <div class="score-note score-ev">${s.evidence}</div>
                  $next
                </div>
                """.trimIndent()
            } else {
                """
                <div class="score score-off">
                  <div class="score-top"><span class="score-chip">${s.label}</span>
                    <span class="score-range">withheld</span></div>
                  <div class="score-note">${s.reason}</div>
                  <div class="score-note score-ev">${s.evidence}</div>
                  $next
                </div>
                """.trimIndent()
            }
        }
        val scoresHtml =
            """
            <div class="sec-label" style="margin-top:6px"><span class="sec-dot sec-dot--durable"></span>Readiness &amp; scores</div>
            <div class="sec-desc">Three separate, honest measures &mdash; each a range, never a bare number, backed by its evidence and a next action, and hidden until there is enough data to defend it.</div>
            <div class="scores">${scores.joinToString("\n") { scorePanel(it) }}</div>
            """.trimIndent()

        fun tile(t: FeTopic): String {
            val n = counts[t.key] ?: 0
            val s = studied[t.key] ?: 0
            val studiedRow =
                if (s > 0) {
                    """<div class="tile-studied">$s studied today</div>"""
                } else {
                    ""
                }
            return """
                <a class="tile" href="fe:area:${t.key}" style="--chip:${t.color}">
                  <div class="tile-top">
                    <span class="tile-dot"></span>
                    <span class="tile-q">Q ${t.range}</span>
                  </div>
                  <div class="tile-name">${t.name}</div>
                  <div class="tile-meta">
                    <span class="tile-count">$n cards</span>
                  </div>
                  $studiedRow
                </a>
                """.trimIndent()
        }

        fun section(
            label: String,
            dotClass: String,
            desc: String,
            durable: Boolean,
        ): String {
            val tiles = FE_TOPICS.filter { it.durable == durable }.joinToString("\n") { tile(it) }
            return """
                <div class="sec">
                  <div class="sec-label"><span class="sec-dot $dotClass"></span>$label<a class="track-btn" href="fe:track:${if (durable) "durable" else "cram"}">Study</a></div>
                  <div class="sec-desc">$desc</div>
                  <div class="grid">$tiles</div>
                </div>
                """.trimIndent()
        }

        // Speedrun FE fork: tell the student where AI card generation lives, and how to enable it
        // when no OpenAI key is set (the ⋮ overflow entry is hidden in that case).
        val aiHtml =
            if (aiAvailable) {
                """
                <div class="sec-desc" style="margin-top:2px">
                  Generate grounded cards with AI from the <b>⋮</b> menu — the model may only restate your existing verified cards for an area.
                </div>
                """.trimIndent()
            } else {
                """
                <div class="sec-desc" style="margin-top:2px">
                  Set an OpenAI API key in <b>Settings → Advanced → FE AI</b> to enable in-app AI card generation and the per-problem AI helper.
                </div>
                """.trimIndent()
            }

        val durableSection =
            section(
                "Durable track",
                "sec-dot--durable",
                "Field areas to learn for keeps — deeper encoding, scheduled to last past the exam.",
                durable = true,
            )
        val cramSection =
            section(
                "Cram track",
                "sec-dot--cram",
                "Outside the candidate's field — peak for test day, allowed to decay after.",
                durable = false,
            )

        return """
            <!DOCTYPE html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>
            html,body{background:#0b1220;margin:0;padding:0;}
            *{box-sizing:border-box;}
            body{--copper:#E0A45C;--panel:#141f36;--line:#26344f;--text:#eaf1fc;--muted:#93a2bd;
              font-family:system-ui,Roboto,-apple-system,sans-serif;color:var(--text);
              padding:16px 14px 40px;-webkit-font-smoothing:antialiased;}
            .hero{position:relative;overflow:hidden;border:1px solid var(--line);border-radius:16px;
              padding:20px 18px;margin-bottom:18px;
              background:linear-gradient(180deg,#141f36,#0f1830);}
            .hero::before{content:"";position:absolute;top:0;left:0;width:56px;height:4px;
              background:var(--copper);border-bottom-right-radius:4px;}
            .eyebrow{font:600 10px/1 ui-monospace,monospace;letter-spacing:.2em;text-transform:uppercase;color:var(--copper);}
            .title{font:700 24px/1.1 system-ui;letter-spacing:-.02em;margin:12px 0 0;}
            .lede{font:400 13px/1.5 system-ui;color:var(--muted);margin:10px 0 0;}
            .stats{display:flex;gap:22px;margin-top:16px;}
            .stat-num{font:700 22px/1 ui-monospace,monospace;color:var(--copper);}
            .stat-cap{font:600 10px/1 system-ui;letter-spacing:.08em;text-transform:uppercase;color:var(--muted);margin-top:5px;}
            .sec{margin-bottom:22px;}
            .sec-label{font:700 14px/1 system-ui;display:flex;align-items:center;margin:4px 2px 6px;}
            .sec-dot{width:9px;height:9px;border-radius:3px;display:inline-block;margin-right:9px;}
            .sec-dot--durable{background:#E0A45C;box-shadow:0 0 0 4px rgba(224,164,92,.18);}
            .sec-dot--cram{background:#7FB2F0;box-shadow:0 0 0 4px rgba(127,178,240,.18);}
            .sec-desc{font:400 12px/1.45 system-ui;color:var(--muted);margin:0 2px 12px;}
            .grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:10px;}
            .tile{--chip:var(--copper);display:block;position:relative;overflow:hidden;text-decoration:none;
              background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:13px 14px;}
            .tile::before{content:"";position:absolute;top:0;left:0;width:30px;height:3px;
              background:var(--chip);border-bottom-right-radius:3px;}
            .tile-top{display:flex;align-items:center;justify-content:space-between;margin-bottom:9px;}
            .tile-dot{width:9px;height:9px;border-radius:3px;background:var(--chip);
              box-shadow:0 0 0 4px color-mix(in srgb,var(--chip) 20%,transparent);}
            .tile-q{font:600 9px/1 ui-monospace,monospace;letter-spacing:.08em;text-transform:uppercase;color:var(--muted);}
            .tile-name{font:600 14px/1.25 system-ui;color:var(--text);letter-spacing:-.01em;}
            .tile-meta{margin-top:9px;}
            .tile-count{font:600 12px/1 ui-monospace,monospace;color:var(--chip);}
            .tile-studied{margin-top:9px;padding-top:8px;
              border-top:1px solid color-mix(in srgb,var(--chip) 22%,transparent);
              font:600 11px/1 system-ui;color:var(--chip);}
            .scores{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:10px;margin-bottom:22px;}
            .score{position:relative;overflow:hidden;background:var(--panel);border:1px solid var(--line);
              border-radius:12px;padding:13px 14px;}
            .score::before{content:"";position:absolute;top:0;left:0;width:34px;height:3px;
              background:var(--copper);border-bottom-right-radius:3px;}
            .score-off::before{background:var(--muted);}
            .score-top{display:flex;align-items:center;justify-content:space-between;gap:6px;margin-bottom:8px;}
            .score-chip{font:600 10px/1 system-ui;letter-spacing:.12em;text-transform:uppercase;color:var(--copper);}
            .score-off .score-chip{color:var(--muted);}
            .score-range{font:600 10px/1 ui-monospace,monospace;color:var(--muted);}
            .score-val{font:700 30px/1 ui-monospace,monospace;color:var(--copper);}
            .score-unit{font-size:15px;color:var(--muted);margin-left:2px;}
            .score-note{font:400 11px/1.45 system-ui;color:var(--muted);margin-top:7px;}
            .score-next{font:600 11px/1.4 system-ui;color:var(--text);margin-top:7px;
              padding-top:7px;border-top:1px solid var(--line);}
            a{-webkit-tap-highlight-color:rgba(224,164,92,.3);}
            .tile{cursor:pointer;}
            .tile:active{border-color:var(--copper);transform:scale(.99);}
            .track-btn{margin-left:auto;font:600 11px/1 system-ui;letter-spacing:.06em;text-transform:uppercase;
              color:var(--copper);text-decoration:none;white-space:nowrap;
              border:1px solid color-mix(in srgb,var(--copper) 50%,transparent);border-radius:999px;padding:7px 12px;}
            .track-btn:active{background:var(--copper);color:#2a1b08;}
            .hero-btn{display:inline-block;margin-top:16px;font:700 14px/1 system-ui;color:#2a1b08;
              text-decoration:none;background:linear-gradient(180deg,#ecb877,var(--copper));border-radius:12px;padding:13px 22px;}
            .hero-btn:active{filter:brightness(1.05);}
            </style></head><body>
              <div class="hero">
                <div class="eyebrow">NCEES · Points-at-stake order</div>
                <div class="title">FE Electrical &amp; Computer</div>
                <div class="lede">Every card is a checked FE fact or worked problem, tagged to one of the
                  ${FE_TOPICS.size} NCEES knowledge areas. Areas are ordered by exam weight (heaviest first)
                  and split into two study tracks.</div>
                <div class="stats">
                  <div><div class="stat-num">$total</div><div class="stat-cap">cards</div></div>
                  <div><div class="stat-num">$covered/${FE_TOPICS.size}</div><div class="stat-cap">areas covered</div></div>
                  <div><div class="stat-num">$studiedToday</div><div class="stat-cap">studied today</div></div>
                </div>
                <a class="hero-btn" href="fe:all">Study all</a>
              </div>
              $scoresHtml
              $aiHtml
              $durableSection
              $cramSection
            </body></html>
            """.trimIndent()
    }

    /** One NCEES knowledge area: display name, accent colour, question-count range, tag key, track. */
    private data class FeTopic(
        val name: String,
        val color: String,
        val range: String,
        val key: String,
        val durable: Boolean,
    )

    companion object {
        fun getIntent(context: Context): Intent = SingleFragmentActivity.getIntent(context, FeDashboardFragment::class)

        /**
         * The single, reusable native filtered deck backing every FE study action. Anki filtered
         * decks are mutually exclusive, so all scopes (all/track/area) rebuild this one deck rather
         * than competing for the same fe:: cards across many decks.
         */
        private const val FE_STUDY_DECK = "FE Study"

        /** Programmatic id for the overflow "Decks" item (not defined in the menu xml). */
        private const val MENU_ITEM_DECKS = 1001

        // Display name, chip accent, NCEES question-count range, fe:: tag key,
        // and Durable/Cram track — in points-at-stake weight order (heaviest
        // first). Mirrors the desktop dashboard (qt/aqt/deckbrowser.py).
        private val FE_TOPICS =
            listOf(
                FeTopic("Mathematics", "#5C9BFF", "11-17", "mathematics", true),
                FeTopic("Circuit Analysis", "#E7A867", "10-15", "circuit_analysis", true),
                FeTopic("Power Systems", "#F2849E", "8-12", "power_systems", true),
                FeTopic("Electronics", "#C58BF2", "7-11", "electronics", true),
                FeTopic("Digital Systems", "#5FD0C0", "7-11", "digital_systems", false),
                FeTopic("Engineering Sciences", "#D9A066", "6-9", "engineering_sciences", true),
                FeTopic("Control Systems", "#6FA8DC", "6-9", "control_systems", true),
                FeTopic("Signal Processing", "#7FB2F0", "5-8", "signal_processing", true),
                FeTopic("Linear Systems", "#9AA7F0", "5-8", "linear_systems", true),
                FeTopic("Electromagnetics", "#8FD0A0", "5-8", "electromagnetics", true),
                FeTopic("Communications", "#E0A45C", "5-8", "communications", false),
                FeTopic("Computer Systems", "#7FC8D8", "4-6", "computer_systems", false),
                FeTopic("Probability & Statistics", "#8FBCE0", "4-6", "probability_statistics", false),
                FeTopic("Electrical Materials", "#C79AD8", "4-6", "properties_of_electrical_materials", false),
                FeTopic("Computer Networks", "#6FB0C8", "4-6", "computer_networks", false),
                FeTopic("Software Development", "#B7A6F0", "4-6", "software_development", false),
                FeTopic("Engineering Economics", "#D8B36A", "3-5", "engineering_economics", false),
                FeTopic("Ethics", "#8AC0A8", "3-5", "ethics", false),
            )
    }
}
