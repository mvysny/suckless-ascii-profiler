package com.github.mvysny.sucklessprofiler

import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.time.Duration
import java.util.Locale
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.expect

class SucklessProfilerTest {
    @Test
    fun `exception propagates out of profile() method`() {
        val e = assertFailsWith<RuntimeException> {
            SucklessProfiler().profile {
                throw RuntimeException("simulated")
            }
        }
        expect("simulated") { e.message }
    }

    @Test
    fun `stacks start at the class which called start()`() {
        val profiler = SucklessProfiler().apply { dump = false }
        profiler.profile { Thread.sleep(100) }
        val roots: List<String> = profiler.callTree.roots.map { it.element.className }
        expect(listOf(SucklessProfilerTest::class.java.name)) { roots.distinct() }
    }

    @Test
    fun `an empty rootAt keeps the stacks whole`() {
        val profiler = SucklessProfiler().apply {
            dump = false
            rootAt = listOf()
        }
        profiler.profile { Thread.sleep(50) }
        val roots: List<String> = profiler.callTree.roots.map { it.element.className }
        assertTrue(roots.isNotEmpty())
        assertFalse(roots.contains(SucklessProfilerTest::class.java.name), roots.toString())
    }

    @Nested
    inner class Lifecycle {
        @Test
        fun `start() twice fails`() {
            val profiler = SucklessProfiler()
            profiler.start()
            try {
                assertFailsWith<IllegalStateException> { profiler.start() }
            } finally {
                profiler.stop(false)
            }
        }

        @Test
        fun `a stopped profiler can't be started again`() {
            val profiler = SucklessProfiler()
            profiler.start()
            profiler.stop(false)
            assertFailsWith<IllegalStateException> { profiler.start() }
        }

        @Test
        fun `stop() before start() fails`() {
            assertFailsWith<IllegalStateException> { SucklessProfiler().stop(false) }
        }

        @Test
        fun `stop() again returns the same tree`() {
            val profiler = SucklessProfiler()
            profiler.start()
            val tree: CallTree = profiler.stop(false)
            assertSame(tree, profiler.stop(false))
            assertFalse(profiler.isRunning)
        }
    }

    @Nested
    inner class Dump {
        private fun captureStdout(block: () -> Unit): String {
            val original: PrintStream = System.out
            val out = ByteArrayOutputStream()
            System.setOut(PrintStream(out, true))
            try {
                block()
            } finally {
                System.setOut(original)
            }
            return out.toString()
        }

        @Test
        fun `stop() prints the dump`() {
            val out: String = captureStdout { SucklessProfiler().profile { Thread.sleep(50) } }
            assertTrue(out.contains("Result of profiling of SucklessProfilerTest\$Dump (thread "), out)
            assertTrue(out.lines().any { it.startsWith("Total: ") }, out)
        }

        @Test
        fun `a profiling shorter than dumpOnlyProfilingsLongerThan prints nothing`() {
            val profiler = SucklessProfiler().apply { dumpOnlyProfilingsLongerThan = Duration.ofHours(1) }
            expect("") { captureStdout { profiler.profile { Thread.sleep(50) } } }
        }

        @Test
        fun `dumpGroupTotals() prints the totals`() {
            val profiler = SucklessProfiler().apply { dump = false }
            profiler.profile { Thread.sleep(50) }
            val out: String = captureStdout { profiler.dumpGroupTotals() }
            assertTrue(Regex("""^Total: \d+ms \[]\n=+\n""").containsMatchIn(out), out)
        }
    }

    @Test
    fun `collapseBelowPercent collapses the small calls, and the header says how much they take`() {
        val profiler = SucklessProfiler().apply {
            dump = false
            // every call is under 1000% of the run, so the test doesn't depend on which frames the samples caught.
            collapseBelowPercent = 1000
        }
        profiler.profile { Thread.sleep(50) }
        assertTrue(profiler.callTree.roots.all { it.children.isEmpty() }, profiler.callTree.roots.toString())
        val dump: String = profiler.formatDump()
        assertTrue(Regex("""\n\d+ calls under 1000% take \S+ of the time; collapseBelowPercent hides what they called\n""").containsMatchIn(dump), dump)
    }

    @Test
    fun `the tree dump names the class which called start()`() {
        val profiler = SucklessProfiler().apply { dump = false }
        profiler.profile { Thread.sleep(50) }
        val dump: String = profiler.formatDump()
        assertTrue(dump.contains("Result of profiling of SucklessProfilerTest (thread "), dump)
    }

    @Nested
    inner class FoldedStacks {
        private fun profile(configure: SucklessProfiler.() -> Unit = {}): String {
            val profiler = SucklessProfiler().apply {
                dump = false
                dumpFormat = DumpFormatEnum.FoldedStacks
                configure()
            }
            profiler.profile { Thread.sleep(100) }
            return profiler.formatDump()
        }

        @Test
        fun `the header names the class which called start()`() {
            val dump: String = profile()
            assertTrue(dump.startsWith("# suckless-profiler: SucklessProfilerTest\$FoldedStacks, thread "), dump)
            assertTrue(dump.lines().first().endsWith(" samples every 20 ms; values in ms"), dump)
        }

        @Test
        fun `name overrides the class`() {
            assertTrue(profile { name = "CrmIT.logIn" }.startsWith("# suckless-profiler: CrmIT.logIn, thread "))
        }

        @Test
        fun `the lines add up to the total`() {
            val lines: List<String> = profile().lines().filter { it.isNotBlank() }
            val stacks: List<String> = lines.filterNot { it.startsWith("#") }
            assertTrue(stacks.isNotEmpty(), lines.joinToString("\n"))
            val total: Long = Regex("""^# total (\d+) ms""").find(lines.last())!!.groupValues[1].toLong()
            expect(total) { stacks.sumOf { it.substringAfterLast(' ').toLong() } }
        }

        @Test
        fun `the total line ends with the non-zero groups`() {
            // the outermost frame of this class holds every sample, so the group takes all of the time.
            val dump: String = profile {
                groupTotals = mutableMapOf("Test" to listOf("${SucklessProfilerTest::class.java.name}*"), "None" to listOf("com.example.*"))
            }
            val total: String = Regex("""^# total (\d+) ms""", RegexOption.MULTILINE).find(dump)!!.groupValues[1]
            assertTrue(dump.endsWith("# total $total ms; Test $total ms (100%)\n"), dump)
        }

        @Test
        fun `percentages use a decimal point whatever the locale`() {
            val locale: Locale = Locale.getDefault()
            Locale.setDefault(Locale.forLanguageTag("cs"))
            try {
                expect("15.6%") { scriptPercent(Duration.ofMillis(156), Duration.ofMillis(1000)) }
            } finally {
                Locale.setDefault(locale)
            }
        }
    }

    @Test
    fun `default DB group covers MySQL Connector-J 8`() {
        val callTree = tree {
            "com.test.Dao" {
                "com.mysql.cj.jdbc.ClientPreparedStatement"()
            }
        }
        expect(Duration.ofMillis(1)) { callTree.calculateGroupTotals(SucklessProfiler().groupTotals)["DB"] }
    }
}
