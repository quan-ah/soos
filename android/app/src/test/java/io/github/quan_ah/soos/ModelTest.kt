package io.github.quan_ah.soos

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTest {
    private fun folder(): File = Files.createTempDirectory("soos-model").toFile()

    @Test
    fun theSaveReadsBackAsItWasWritten() {
        val saved = Saved(
            tabs = listOf(SavedTab(3, "Rent: 1800\n\"quoted\" €5 😀"), SavedTab(7, "")),
            active = 1,
            converters = "// boxes\n1 teu (TEU, teus) = 33.2 cbm",
            decimalComma = true,
            highPrecision = true,
        )
        assertEquals(saved, decode(encode(saved)))
    }

    @Test
    fun aSaveMissingFieldsKeepsTheRest() {
        val saved = decode("""{"tabs":[{"id":2,"text":"1 + 1"}]}""")
        assertEquals(Saved(tabs = listOf(SavedTab(2, "1 + 1"))), saved)
    }

    @Test
    fun somethingThatIsNotASaveIsNull() {
        assertNull(decode("not json"))
        assertNull(decode("""{"tabs":[{"id":"x"}]}"""))
    }

    @Test
    fun anUnreadableSaveIsKeptNextToTheNewOne() {
        val dir = folder()
        val file = File(dir, "state.json")
        file.writeText("garbage")
        val loaded = loadSaved(file)
        assertEquals(Saved(), loaded.saved)
        assertTrue(loaded.warning!!.contains("state.json.bak"))
        assertFalse(file.exists())
        assertEquals("garbage", File(dir, "state.json.bak").readText())

        // A second one doesn't replace the first.
        file.writeText("more garbage")
        assertTrue(loadSaved(file).warning!!.contains("state.json.bak.2"))
        assertEquals("garbage", File(dir, "state.json.bak").readText())
    }

    @Test
    fun aMissingOrEmptySaveIsAFirstRun() {
        val file = File(folder(), "state.json")
        assertNull(loadSaved(file).warning)
        file.writeText("")
        assertNull(loadSaved(file).warning)
        assertTrue(file.exists())
    }

    @Test
    fun anAtomicWriteReplacesAndLeavesNoTempFile() {
        val dir = folder()
        val file = File(dir, "state.json")
        writeAtomically(file, "one")
        writeAtomically(file, "two")
        assertEquals("two", file.readText())
        assertEquals(listOf("state.json"), dir.list()!!.toList())
    }

    @Test
    fun aTabIsTitledByItsFirstLine() {
        assertEquals("Tab 1", tabTitle("", 0))
        assertEquals("Tab 3", tabTitle("\n  \n", 2))
        assertEquals("Trip", tabTitle("\n# Trip\n1 + 1", 0))
        assertEquals("note", tabTitle("//// note", 0))
        assertEquals("Tab 2", tabTitle("###", 1))
        assertEquals("Rent: 1800", tabTitle("Rent: 1800", 0))
    }

    @Test
    fun theBridgesAnswerIsRead() {
        val calculated = parseCalculated(
            """{"converters":[{"ok":"33.2 m^3"},{"error":"unknown unit"},null],
                "lines":[null,{"text":"10","copy":"10","error":null,"total":true},
                         {"text":"unknown x","copy":"unknown x","error":"unknown identifier 'x'","total":false}]}""",
        )
        assertEquals(ConverterStatus("33.2 m^3", null), calculated.converters[0])
        assertEquals(ConverterStatus(null, "unknown unit"), calculated.converters[1])
        assertNull(calculated.converters[2])
        assertNull(calculated.lines[0])
        assertEquals(Cell("10", "10", null, true), calculated.lines[1])
        assertEquals("unknown identifier 'x'", calculated.lines[2]!!.error)
    }

    @Test
    fun addTabStopsAtMaxTabs() {
        var nextId = 1
        var list = TabList(listOf(0), active = 0)
        repeat(MAX_TABS - 1) {
            list = list.add { nextId++ }!!
            assertEquals(list.tabs.lastIndex, list.active)
        }
        assertEquals(MAX_TABS, list.tabs.size)
        val createdBefore = nextId
        assertNull(list.add { nextId++ })
        assertEquals(createdBefore, nextId)
    }

    @Test
    fun closeTabSelectsRightNeighborAndLeavesEmptyLastTab() {
        // Closing the active middle tab selects its right neighbor.
        val middle = TabList(listOf("a", "b", "c"), active = 1).close(1) { "empty" }
        assertEquals(TabList(listOf("a", "c"), active = 1), middle)

        // Closing the active last tab selects the new last tab.
        val last = TabList(listOf("a", "b"), active = 1).close(1) { "empty" }
        assertEquals(TabList(listOf("a"), active = 0), last)

        // Closing a tab before the active one keeps the same tab selected.
        val before = TabList(listOf("a", "b", "c"), active = 2).close(0) { "empty" }
        assertEquals(TabList(listOf("b", "c"), active = 1), before)

        // Closing the only tab replaces it with a fresh empty tab.
        val sole = TabList(listOf("a"), active = 0).close(0) { "empty" }
        assertEquals(TabList(listOf("empty"), active = 0), sole)
    }

    @Test
    fun undoCloseRestoresAtOriginalIndexAndRespectsMaxTabs() {
        val restored = TabList(listOf("a", "c"), active = 1).undoClose("b", 1)
        assertEquals(TabList(listOf("a", "b", "c"), active = 1), restored)

        val clamped = TabList(listOf("a"), active = 0).undoClose("z", 5)
        assertEquals(TabList(listOf("a", "z"), active = 1), clamped)

        val full = TabList(List(MAX_TABS) { "t$it" }, active = 0)
        assertNull(full.undoClose("closed", 1))
    }

    @Test
    fun pausedCrashGuardMatchesExactTabAndClearsOnEdit() {
        val guard = 4L to "bad"

        // Exact (id, text) pauses recalculation and keeps the guard.
        assertEquals(PauseCheck(shouldPause = true, nextPaused = guard), checkPaused(guard, 4L, "bad"))

        // Switching to another tab still runs it, even with identical text, and keeps the guard.
        assertEquals(PauseCheck(shouldPause = false, nextPaused = guard), checkPaused(guard, 5L, "bad"))

        // Editing the paused tab clears the guard and resumes recalculation.
        assertEquals(PauseCheck(shouldPause = false, nextPaused = null), checkPaused(guard, 4L, "fixed"))

        // No guard set runs normally.
        assertEquals(PauseCheck(shouldPause = false, nextPaused = null), checkPaused(null, 4L, "bad"))
    }

    @Test
    fun cancelledWriteWaitingOnLockDoesNotOverwriteNewerSave() {
        val dir = folder()
        val file = File(dir, "state.json")
        val lock = Any()
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        val started = java.util.concurrent.CountDownLatch(1)
        lateinit var staleWriter: Thread
        synchronized(lock) {
            staleWriter = Thread {
                started.countDown()
                writeAtomicallyIfWanted(lock, file, "stale") { active.get() }
            }.apply { start() }
            started.await()
            // Cancel before releasing the lock, as saveNow() does after writing newer data.
            active.set(false)
            writeAtomically(file, "newer")
        }
        staleWriter.join()
        assertEquals("newer", file.readText())
    }
}
