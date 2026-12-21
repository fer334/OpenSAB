package com.opensab.logging.journal

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionJournalSnapshotTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun snapshotsOnlyAnEnabledOpenSessionAndKeepsWriting() {
        val clock = MutableClock().apply { set("2026-09-24T18:00:00Z") }
        val root = tmp.newFolder()
        val journal = SessionJournal(
            root, tmp.newFolder(), clock, { MADRID }, { 50L shl 20 }, ManualJournalExecutor(),
            JournalFileWriter.APPENDING, SessionSummarizer(), startPending = true
        )
        val dest = tmp.root.resolve("run/snapshot.log")
        assertNull(NoSessionJournal.openSessionSnapshot(1))
        journal.append('I', "OpenSAB", "SabSession #1 opened for 02:00:00:00:00:01 (origin=RECEIVER)")
        assertNull(journal.openSessionSnapshot(1))
        journal.setEnabled(true)
        assertNull(journal.openSessionSnapshot(2))
        val snapshot = requireNotNull(journal.openSessionSnapshot(1))
        assertTrue(snapshot.saveTo(dest))
        val log = root.resolve("sessions").listFiles()!!.single { it.extension == "log" }
        assertEquals(log.readText(), dest.readText())
        journal.append('D', "OpenSAB", "later")
        assertFalse(dest.readText().contains("later"))
        assertTrue(snapshot.saveTo(dest))
        assertTrue(dest.readText().contains("later"))
        journal.setEnabled(false)
        assertFalse(snapshot.saveTo(dest))
    }
}
