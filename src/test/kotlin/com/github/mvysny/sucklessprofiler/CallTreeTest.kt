package com.github.mvysny.sucklessprofiler

import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.expect

class TreeBuilder {
    private class Frame(val className: String, val ownMs: Long, val children: TreeBuilder)
    private val nodes = mutableListOf<Frame>()
    operator fun String.invoke(ownMs: Long = 1, block: TreeBuilder.()->Unit = {}) {
        val treeBuilder = TreeBuilder()
        treeBuilder.block()
        nodes.add(Frame(this, ownMs, treeBuilder))
    }
    private fun Frame.toNode() =
            CallTree.Node(java.lang.StackTraceElement(className, "invoke", null, -1),
                children.toNodes(), Duration.ofMillis(ownMs), 1)

    internal fun toNodes(): List<CallTree.Node> = nodes.map { it.toNode() }
}
fun tree(block: TreeBuilder.()->Unit): CallTree {
    val treeBuilder = TreeBuilder()
    treeBuilder.block()
    return CallTree(Duration.ofMillis(100), treeBuilder.toNodes(), 1)
}

class CallTreeTest {

    @Test

    fun `pretty print`() {
        val callTree = tree {
            "com.test.Main" {
                "java.lang.Thread"()
                "kotlin.io.TextStreamsKt"()
                "java.lang.Thread"()
            }
        }
        expect("""
            \-Main.invoke(): total >4% / own >1%       at com.test.Main.invoke(Unknown Source)
              +-Thread.invoke(): total >1% / own >1%   at java.lang.Thread.invoke(Unknown Source)
              +-TextStreamsKt.invoke(): total >1% / own >1% at kotlin.io.TextStreamsKt.invoke(Unknown Source)
              \-Thread.invoke(): total >1% / own >1%   at java.lang.Thread.invoke(Unknown Source)
            """.trimIndent()) { callTree.prettyPrint().trim() }
    }

    @Test
    fun `a branch which is not the last draws a bar down to its sibling`() {
        val callTree = tree {
            "com.test.Main" {
                "com.test.Dao" {
                    "java.lang.Thread"()
                }
                "com.test.Service"()
            }
        }
        expect("""
            \-Main.invoke(): total >4% / own >1%       at com.test.Main.invoke(Unknown Source)
              +-Dao.invoke(): total >2% / own >1%      at com.test.Dao.invoke(Unknown Source)
              | \-Thread.invoke(): total >1% / own >1% at java.lang.Thread.invoke(Unknown Source)
              \-Service.invoke(): total >1% / own >1%  at com.test.Service.invoke(Unknown Source)
            """.trimIndent()) { callTree.prettyPrint().trim() }
    }

    @Test
    fun `pretty print in millis`() {
        val callTree = tree {
            "com.test.Main"(ownMs = 0) {
                "com.test.Dao"(ownMs = 25)
            }
        }
        expect("""
            \-Main.invoke(): total >25ms               at com.test.Main.invoke(Unknown Source)
              \-Dao.invoke(): total >25ms / own >25ms  at com.test.Dao.invoke(Unknown Source)
            """.trimIndent()) { callTree.prettyPrint(timeFormat = TimeFormatEnum.Millis).trim() }
    }

    @Test
    fun `colours leave the padding alone`() {
        val callTree = tree {
            "com.test.Main" {
                "java.lang.Thread"()
            }
        }
        val colored: String = callTree.prettyPrint(colored = true)
        assertTrue(colored.contains("\u001B["), colored)
        expect(callTree.prettyPrint()) { colored.replace(Regex("\u001B\\[\\d+m"), "") }
    }

    @Test
    fun `group totals print the non-zero groups`() {
        val groups: Map<String, Duration> = mapOf("DB" to Duration.ofMillis(25), "IO/Net" to Duration.ZERO)
        expect("Total: 100ms [DB: 25ms (25%)]\n") { groups.prettyPrint(Duration.ofMillis(100)) }
    }

    @Nested
    inner class CommonPrefix {
        private val forked: CallTree = tree {
            "java.lang.Thread"(ownMs = 0) {
                "org.junit.Runner"(ownMs = 0) {
                    "com.test.MyTest"(ownMs = 10)
                    "com.test.Other"(ownMs = 5)
                }
            }
        }

        @Test
        fun `the frames every stack shares, down to where they fork`() {
            expect(listOf("java.lang.Thread", "org.junit.Runner")) { forked.commonPrefix().map { it.className } }
            expect("""
                com.test.MyTest.invoke 10
                com.test.Other.invoke 5
                """.trimIndent()) { forked.withPrefixCut(2).foldedStacks().trim() }
        }

        @Test
        fun `it stops above a frame where a stack ends`() {
            val callTree = tree {
                "com.test.Main"(ownMs = 0) {
                    "com.test.Fun"(ownMs = 3) {
                        "com.test.Fun2"(ownMs = 5)
                    }
                }
            }
            expect(listOf("com.test.Main")) { callTree.commonPrefix().map { it.className } }
            expect("""
                com.test.Fun.invoke;com.test.Fun2.invoke 5
                com.test.Fun.invoke 3
                """.trimIndent()) { callTree.withPrefixCut(1).foldedStacks().trim() }
        }

        @Test
        fun `stacks with different outermost frames share nothing`() {
            val callTree = tree {
                "com.test.Main"()
                "java.lang.Thread"()
            }
            expect(listOf()) { callTree.commonPrefix() }
        }

        @Test
        fun `cutting more than every stack shares fails`() {
            assertFailsWith<IllegalArgumentException> { forked.withPrefixCut(3) }
            assertFailsWith<IllegalArgumentException> { forked.withPrefixCut(-1) }
        }
    }

    @Nested
    inner class FoldedStacks {
        @Test
        fun `one line per stack, largest first`() {
            val callTree = tree {
                "com.test.Main"(ownMs = 0) {
                    "com.test.Dao"(ownMs = 30)
                    "com.test.Service"(ownMs = 50) {
                        "java.lang.Thread"(ownMs = 20)
                    }
                }
            }
            expect("""
                com.test.Main.invoke;com.test.Service.invoke 50
                com.test.Main.invoke;com.test.Dao.invoke 30
                com.test.Main.invoke;com.test.Service.invoke;java.lang.Thread.invoke 20
                """.trimIndent()) { callTree.foldedStacks().trim() }
        }

        @Test
        fun `a frame counts the stacks through it, a line each`() {
            val callTree = tree {
                "com.test.Main"(ownMs = 0) {
                    "com.test.Dao"(ownMs = 30)
                    "com.test.Service"(ownMs = 50) {
                        "java.lang.Thread"(ownMs = 20)
                    }
                }
            }
            expect(3) { callTree.roots.single().stackCount }
            expect(3) { callTree.foldedStacks().lines().count { it.isNotBlank() } }
        }

        @Test
        fun `a frame carries its line, never the module`() {
            expect("java.lang.Thread.run:833") {
                StackTraceElement("app", "java.base", "17", "java.lang.Thread", "run", "Thread.java", 833).toFoldedFrame()
            }
            expect("com.example.Foo.bar") { StackTraceElement("com.example.Foo", "bar", null, -1).toFoldedFrame() }
            expect("java.lang.Thread.sleep0") { StackTraceElement("java.lang.Thread", "sleep0", null, -2).toFoldedFrame() }
        }

        @Test
        fun `hidden classes drop their address`() {
            expect("com.example.Matcher\$\$Lambda.apply") {
                StackTraceElement("com.example.Matcher\$\$Lambda/0x000070420500c5d8", "apply", null, -1).toFoldedFrame()
            }
            expect("com.example.Matcher\$\$Lambda.apply") {
                StackTraceElement("com.example.Matcher\$\$Lambda\$14/0x0000000800c03000", "apply", null, -1).toFoldedFrame()
            }
            expect("java.lang.invoke.LambdaForm\$MH.invoke") {
                StackTraceElement("java.lang.invoke.LambdaForm\$MH/0x0000000800c04000", "invoke", null, -1).toFoldedFrame()
            }
        }
    }

    @Nested
    inner class StacksStartingAt {
        @Test
        fun `stacks start at the outermost matching frame`() {
            val callTree = tree {
                "java.lang.Thread"(ownMs = 0) {
                    "org.junit.Runner"(ownMs = 0) {
                        "com.test.MyTest"(ownMs = 0) {
                            "com.test.Dao"(ownMs = 10)
                        }
                    }
                    "org.junit.Other"(ownMs = 0) {
                        "com.test.MyTest"(ownMs = 5) {
                            "com.test.MyTest"(ownMs = 7)
                        }
                    }
                }
            }
            expect("""
                com.test.MyTest.invoke;com.test.Dao.invoke 10
                com.test.MyTest.invoke;com.test.MyTest.invoke 7
                com.test.MyTest.invoke 5
                """.trimIndent()) { callTree.withStacksStartingAt("com.test.MyTest".toGlob()).foldedStacks().trim() }
        }

        @Test
        fun `a stack without a matching frame stays as it is`() {
            val callTree = tree {
                "java.lang.Thread"(ownMs = 0) {
                    "org.junit.Runner"(ownMs = 3)
                    "com.test.MyTest"(ownMs = 10)
                }
            }
            expect("""
                com.test.MyTest.invoke 10
                java.lang.Thread.invoke;org.junit.Runner.invoke 3
                """.trimIndent()) { callTree.withStacksStartingAt("com.test.MyTest".toGlob()).foldedStacks().trim() }
        }
    }

    @Test
    fun `calls collapsed below a threshold`() {
        val callTree = tree {
            "com.test.Main"(ownMs = 0) {
                "com.test.Big"(ownMs = 50) {
                    "com.test.Small"(ownMs = 1) {
                        "com.test.Leaf"(ownMs = 2)
                    }
                }
                "com.test.Tiny"(ownMs = 2)
            }
        }
        expect(listOf("com.test.Small")) { callTree.callsCollapsedBelow(Duration.ofMillis(5)).map { it.element.className } }
    }

    @Nested
    inner class Collapse {
        @Test
        fun `collapse soft`() {
            val callTree = tree {
                "com.test.Main" {
                    "java.lang.String" {
                        "java.lang.String"()
                    }
                }
            }
            expect("""
                \-Main.invoke(): total >3% / own >1%       at com.test.Main.invoke(Unknown Source)
                  \-String.invoke(): total >2% / own >2%   at java.lang.String.invoke(Unknown Source)
                """.trimIndent()) { callTree.withCollapsed(soft = "java.lang.*".toGlob()).prettyPrint().trim() }
        }

        @Test

        fun `soft collapse does not collapse unmatched calls`() {
            val callTree = tree {
                "com.test.Main" {
                    "java.lang.Method" {
                        "com.test.ReflectiveCall"()
                    }
                }
            }
            expect("""
                \-Main.invoke(): total >3% / own >1%       at com.test.Main.invoke(Unknown Source)
                  \-Method.invoke(): total >2% / own >1%   at java.lang.Method.invoke(Unknown Source)
                    \-ReflectiveCall.invoke(): total >1% / own >1% at com.test.ReflectiveCall.invoke(Unknown Source)
                """.trimIndent()) { callTree.withCollapsed(soft = "java.lang.*".toGlob()).prettyPrint().trim() }
        }

        @Test

        fun `simple hard collapse`() {
            val callTree = tree {
                "com.test.Main" {
                    "java.lang.String" {
                        "java.lang.String"()
                    }
                }
            }
            expect("""
                \-Main.invoke(): total >3% / own >1%       at com.test.Main.invoke(Unknown Source)
                  \-String.invoke(): total >2% / own >2%   at java.lang.String.invoke(Unknown Source)
                """.trimIndent()) { callTree.withCollapsed(hard = "java.lang.*".toGlob()).prettyPrint().trim() }
        }

        @Test

        fun `hard collapse collapses unmatched calls`() {
            val callTree = tree {
                "com.test.Main" {
                    "java.lang.Method" {
                        "com.test.ReflectiveCall"()
                    }
                }
            }
            expect("""
                \-Main.invoke(): total >3% / own >1%       at com.test.Main.invoke(Unknown Source)
                  \-Method.invoke(): total >2% / own >2%   at java.lang.Method.invoke(Unknown Source)
                """.trimIndent()) { callTree.withCollapsed(hard = "java.lang.*".toGlob()).prettyPrint().trim() }
        }

        @Test

        fun `soft+hard collapse`() {
            val callTree = tree {
                "java.lang.Class" {
                    "java.lang.Class" {
                        "org.eclipse.jetty.webapp.WebAppClassLoader"()
                    }
                }
            }
            expect("""
                \-Class.invoke(): total >3% / own >1%      at java.lang.Class.invoke(Unknown Source)
                  \-Class.invoke(): total >2% / own >1%    at java.lang.Class.invoke(Unknown Source)
                    \-WebAppClassLoader.invoke(): total >1% / own >1% at org.eclipse.jetty.webapp.WebAppClassLoader.invoke(Unknown Source)
                """.trimIndent()) { callTree.withCollapsed(soft = Glob(listOf("java.lang.*")), hard = Glob(listOf("org.*"))).prettyPrint().trim() }
        }

        @Test

        fun `soft+hard collapse 2`() {
            val callTree = tree {
                "java.lang.Class" {
                    "java.lang.Class" {
                        "org.eclipse.jetty.webapp.WebAppClassLoader"()
                    }
                }
            }
            expect("""\-Class.invoke(): total >3% / own >3%      at java.lang.Class.invoke(Unknown Source)""") {
                callTree.withCollapsed(soft = Glob(listOf("java.lang.*", "org.*")), hard = Glob(listOf("org.*"))).prettyPrint().trim()
            }
        }
    }
}
