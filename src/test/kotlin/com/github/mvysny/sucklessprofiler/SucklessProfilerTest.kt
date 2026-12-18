package com.github.mvysny.sucklessprofiler

import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.Locale
import kotlin.test.assertFailsWith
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
