package com.meetingnotes.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class UiStyleSettingsTest {
    @Test
    fun styleSelectionDefaultsToExistingAndSurvivesStoreRecreation() {
        val preferences = MemoryPreferences()
        val firstSession = SettingsStore(preferences)

        assertEquals(UiStyle.EXISTING, firstSession.uiStyleState.value)

        firstSession.setUiStyle(UiStyle.CUTAWAY)
        val nextSession = SettingsStore(preferences)

        assertEquals(UiStyle.CUTAWAY, nextSession.uiStyleState.value)

        nextSession.setUiStyle(UiStyle.EXISTING)
        assertEquals(UiStyle.EXISTING, SettingsStore(preferences).uiStyleState.value)
    }
}
