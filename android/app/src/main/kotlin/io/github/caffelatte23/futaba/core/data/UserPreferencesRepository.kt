@file:Suppress("RedundantSuspendModifier") // detekt false positive: DataStore.edit is a suspend call

package io.github.caffelatte23.futaba.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.caffelatte23.futaba.core.model.PickedLabel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class ThemeMode { System, Light, Dark }

@Singleton
class UserPreferencesRepository
    @Inject
    constructor(
        private val dataStore: DataStore<Preferences>,
    ) {
        val draft: Flow<String> = dataStore.data.map { it[DRAFT] ?: "" }
        val draftPicked: Flow<List<PickedLabel>> = dataStore.data.map { decodePicked(it[DRAFT_PICKED]) }

        /** The account the saved picks belong to; they are dropped for anyone else. */
        val draftPickedOwner: Flow<String?> = dataStore.data.map { it[DRAFT_PICKED_OWNER] }
        val openKeyboardOnLaunch: Flow<Boolean> = dataStore.data.map { it[OPEN_KEYBOARD] ?: true }
        val theme: Flow<ThemeMode> =
            dataStore.data.map { prefs ->
                ThemeMode.entries.firstOrNull { it.name == prefs[THEME] } ?: ThemeMode.System
            }

        /** Text and picked labels go in one write so a restart can never see them out of step. */
        suspend fun setDraft(
            text: String,
            picked: List<PickedLabel> = emptyList(),
            owner: String? = null,
        ) {
            dataStore.edit {
                it[DRAFT] = text
                it[DRAFT_PICKED] = encodePicked(picked)
                if (owner == null) it.remove(DRAFT_PICKED_OWNER) else it[DRAFT_PICKED_OWNER] = owner
            }
        }

        suspend fun setOpenKeyboardOnLaunch(value: Boolean) {
            dataStore.edit { it[OPEN_KEYBOARD] = value }
        }

        suspend fun setTheme(mode: ThemeMode) {
            dataStore.edit { it[THEME] = mode.name }
        }

        private companion object {
            val DRAFT = stringPreferencesKey("draft")
            val OPEN_KEYBOARD = booleanPreferencesKey("open_keyboard_on_launch")
            val THEME = stringPreferencesKey("theme")
            val DRAFT_PICKED = stringPreferencesKey("draft_picked")
            val DRAFT_PICKED_OWNER = stringPreferencesKey("draft_picked_owner")
        }
    }

// One entry per line: "e:<label id>" or "n:<new name>"; new names are single-line (see PickedLabel use).
private fun encodePicked(picked: List<PickedLabel>) =
    picked.joinToString("\n") {
        when (it) {
            is PickedLabel.Existing -> "e:${it.id}"
            is PickedLabel.New -> "n:${it.name}"
        }
    }

private fun decodePicked(raw: String?): List<PickedLabel> =
    raw
        .orEmpty()
        .lineSequence()
        .mapNotNull { line ->
            val value = line.drop(2)
            when {
                value.isEmpty() -> null
                line.startsWith("e:") -> PickedLabel.Existing(value)
                line.startsWith("n:") -> PickedLabel.New(value)
                else -> null
            }
        }.toList()
