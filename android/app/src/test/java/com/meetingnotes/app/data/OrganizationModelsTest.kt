package com.meetingnotes.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class OrganizationModelsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `archives retain unavailable original references without implying deletion`() {
        val archive = json.decodeFromString<PersonalArchive>("""{"id":"archive-1","title":"Project","revision":2,"references":[{"kind":"note","entity_id":"job-1","title":null,"available":false}]}""")
        assertFalse(archive.references.single().available)
        assertEquals("job-1", archive.references.single().entityId)
        assertEquals(2L, archive.revision)
    }

    @Test
    fun `classification carries independent revision manual lock and evidence`() {
        val value = json.decodeFromString<RecordingClassification>("""{"recording_id":"r-1","revision":9,"kind":"meeting","locked":true,"courses":[],"evidence":{"reason":"manual"},"updated_at":"2026-12-18T00:00:00Z"}""")
        assertEquals("meeting", value.kind)
        assertTrue(value.locked)
        assertEquals(9L, value.revision)
    }
}
