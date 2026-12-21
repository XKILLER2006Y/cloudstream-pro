package com.lagradost.cloudstream3.ui.settings

import com.mihon.presentation.settings.SettingsData
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Holds the expensive "all settings screens" search index until the settings revision changes.
 * Typing in the search field only filters [current]; it never rebuilds the preferences.
 */
internal class SettingsSearchIndexCache<T> {
    private var revision: Int? = null
    private var items: ImmutableList<SettingsData<T>> = persistentListOf()

    fun needsRebuild(revision: Int): Boolean = this.revision != revision

    fun update(revision: Int, items: ImmutableList<SettingsData<T>>) {
        this.revision = revision
        this.items = items
    }

    fun current(): ImmutableList<SettingsData<T>> = items

    fun clear() {
        revision = null
        items = persistentListOf()
    }
}
