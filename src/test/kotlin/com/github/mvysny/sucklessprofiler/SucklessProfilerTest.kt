package com.github.mvysny.sucklessprofiler

import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith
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
}
