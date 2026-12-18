package com.github.mvysny.sucklessprofiler

import org.junit.jupiter.api.Test
import java.time.Duration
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
