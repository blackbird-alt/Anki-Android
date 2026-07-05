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
import com.ichi2.anki.common.preferences.sharedPrefs

/**
 * Speedrun FE fork: single source of truth for whether the in-app AI features
 * (grounded card generation and the per-problem AI helper) may be offered.
 *
 * Every AI affordance is *key-gated*: the OpenAI credential is pasted by the
 * student into a normal AnkiDroid preference (see `preferences_reviewer.xml`,
 * key [PREF_KEY]) and stored in the default [android.content.SharedPreferences].
 * Nothing is bundled and no key ships with the app, mirroring the desktop
 * provider which is gated on `OPENAI_API_KEY`.
 *
 * The rule enforced everywhere is simple: if [isAvailable] is false, the AI
 * menu items/affordances are hidden and the network client is never built, so
 * the app degrades gracefully (no crash, no freeze) with no key, offline, or
 * on a bad response.
 */
object FeAi {
    /** SharedPreferences key holding the user's OpenAI API key (blank/absent = disabled). */
    const val PREF_KEY = "feOpenAiKey"

    /** The trimmed API key, or `null` when none is set (or it is blank). */
    fun getKey(context: Context): String? =
        context
            .sharedPrefs()
            .getString(PREF_KEY, null)
            ?.trim()
            ?.ifEmpty { null }

    /** True when a non-blank OpenAI key is present, i.e. the AI features may be offered. */
    fun isAvailable(context: Context): Boolean = !getKey(context).isNullOrBlank()
}
