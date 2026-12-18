package com.github.mvysny.sucklessprofiler

import java.time.Duration

/**
 * Represents a call tree - a call history. Every node contains a pointer to a class+method, time spent etc. Immutable.
 * @param totalTime how long the profiler ran
 * @param roots root nodes
 * @param sampleCount how many times the stacktrace sample was taken, over the entire profiling period.
 */
class CallTree(val totalTime: Duration, val roots: List<Node>, val sampleCount: Int) {
    init {
        require(totalTime >= Duration.ZERO) { "Got negative totalTime $totalTime" }
    }

    /**
     * A node in the stack tree. Contains a pointer to the class+method where the program spent time, the time that was spent etc.
     * Immutable.
     * @property element the pointer to the class+method the program called.
     * @property children child nodes - functions that the [element] called.
     * @property ownTime how much time was spent executing code in this very function. Equals to this [totalTime] minus total times of all chidren. Milliseconds.
     * @property occurrences in how many stack trace samples this node is present.
     */
    data class Node(val element: StackTraceElement, val children: List<Node>, val ownTime: Duration, val occurrences: Int) {

        /**
         * The total time spent in this function including all children, in milliseconds.
         */
        val totalTime: Duration by lazy { ownTime + children.map { it.totalTime }.sum() }

        override fun toString() = "Node($element, $ownTime/$totalTime, occurrences=$occurrences)"
        override fun equals(other: Any?): Boolean = other is Node && element == other.element
        override fun hashCode(): Int = element.hashCode()

        /**
         * Whether some stack ends in this frame: it has own time, or a sample shorter than a millisecond ended here.
         */
        internal val endsStacks: Boolean get() = ownTime > Duration.ZERO || occurrences > children.sumOf { it.occurrences }

        /**
         * How many distinct stacks pass through this frame: the frames under it, itself included, where one ends.
         */
        internal val stackCount: Int get() = (if (endsStacks) 1 else 0) + children.sumOf { it.stackCount }

        /**
         * Merges [other], a node of the same [element] reached along another path, into one node; children of the
         * same element merge the same way.
         */
        internal fun mergedWith(other: Node): Node =
            Node(element, (children + other.children).merged(), ownTime + other.ownTime, occurrences + other.occurrences)

        /**
         * Creates a new node which is collapsed - it has no children and [ownTime] equal to [totalTime]
         */
        fun collapsed() = copy(children = listOf(), ownTime = totalTime)

        /**
         * Checks whether this node and the whole tree matches given [glob].
         */
        fun treeMatches(glob: Glob): Boolean = glob.matches(element) && children.all { it.treeMatches(glob) }

        fun withChildrenSortedWith(comparator: Comparator<Node>): Node =
                copy(children = children.map { it.withChildrenSortedWith(comparator) } .sortedWith(comparator))
    }

    /**
     * The frames every stack starts with, outermost first: under one JUnit test class, the test runner's frames down to
     * the one which calls `@BeforeAll`, the tests and `@AfterAll`. It stops above a frame where a stack ends, so
     * [withPrefixCut] loses no time.
     */
    fun commonPrefix(): List<StackTraceElement> = buildList {
        var nodes: List<Node> = roots
        while (nodes.size == 1 && !nodes[0].endsStacks) {
            add(nodes[0].element)
            nodes = nodes[0].children
        }
    }

    /**
     * Returns a tree without the outermost [frames] frames of every stack:
     * ```
     * tree.withPrefixCut(tree.commonPrefix().size)   // the stacks start where they fork
     * ```
     * @throws IllegalArgumentException if [frames] is negative or more than the [commonPrefix] holds.
     */
    fun withPrefixCut(frames: Int): CallTree {
        val shared: Int = commonPrefix().size
        require(frames in 0..shared) { "Every stack shares $shared frames, can't cut $frames" }
        var nodes: List<Node> = roots
        repeat(frames) { nodes = nodes.single().children }
        return CallTree(totalTime, nodes, sampleCount)
    }

    /**
     * Returns a tree whose every stack starts at its outermost frame matching [glob], without the frames which called
     * it; a stack with no matching frame stays as it is. A frame reached along several paths becomes one root.
     * ```
     * tree.withStacksStartingAt("com.example.*".toGlob())   // starts at the test methods instead of Thread.run()
     * ```
     */
    fun withStacksStartingAt(glob: Glob): CallTree {
        val rooted = mutableListOf<Node>()
        /**
         * Returns what remains of [node] once the subtrees under a matching frame moved to [rooted], or null if nothing.
         */
        fun detach(node: Node): Node? {
            if (glob.matches(node.element)) {
                rooted += node
                return null
            }
            val children: List<Node> = node.children.mapNotNull { detach(it) }
            if (children.isEmpty() && !node.endsStacks) return null
            val childOccurrences: Int = node.children.sumOf { it.occurrences }
            val detachedOccurrences: Int = childOccurrences - children.sumOf { it.occurrences }
            return node.copy(children = children, occurrences = node.occurrences - detachedOccurrences)
        }
        val remaining: List<Node> = roots.mapNotNull { detach(it) }
        return CallTree(totalTime, (rooted + remaining).merged(), sampleCount)
    }

    /**
     * Returns a new stack tree with nodes matching given pair of globs collapsed.
     * @param soft the 'soft' collapser - the node including the subtree must match in order to be collapsed.
     * @param hard the 'hard' collapser - it is enough that this node matches this glob.
     */
    @JvmOverloads
    fun withCollapsed(soft: Glob = Glob.MATCH_NOTHING, hard: Glob = Glob.MATCH_NOTHING): CallTree =
            withCollapsed { node: Node -> hard.matches(node.element) || node.treeMatches(soft) }

    /**
     * Returns a new stack tree with every node matching [shouldCollapse] [collapsed][Node.collapsed]; the nodes
     * under a collapsed one are never offered to [shouldCollapse].
     */
    fun withCollapsed(shouldCollapse: (Node)->Boolean): CallTree {
        fun collapseIfMatches(node: Node): Node = if (shouldCollapse(node)) {
            node.collapsed()
        } else {
            node.copy(children = node.children.map { collapseIfMatches(it) })
        }
        return CallTree(totalTime, roots.map { collapseIfMatches(it) }, sampleCount)
    }

    /**
     * Returns a pretty tree. The tree is optionally [colored].
     * @param timeFormat the format to print the time in.
     * @param leftPaneSizeChars how many characters to pad the right stacktrace pointer.
     */
    @JvmOverloads
    fun prettyPrint(colored: Boolean = false,
                    leftPaneSizeChars: Int = 40,
                    timeFormat: TimeFormatEnum = TimeFormatEnum.Percentage): String =
        buildString { prettyPrintTo(this, colored, leftPaneSizeChars, timeFormat) }

    /**
     * Dumps a pretty tree into the string builder. The tree is optionally [colored].
     * @param timeFormat the format to print the time in.
     * @param leftPaneSizeChars how many characters to pad the right stacktrace pointer.
     */
    fun prettyPrintTo(sb: StringBuilder, colored: Boolean, leftPaneSizeChars: Int, timeFormat: TimeFormatEnum) {

        /**
         * Converts our stack node into the [PrettyPrintTree] which will then pretty-print itself.
         */
        fun toTreeNode(node: Node, padding: Int): PrettyPrintTree {
            val text = buildString {
                var colorControlChars = 0
                fun StringBuilder.appendColor(color: String) {
                    if (colored) {
                        append(color); colorControlChars += color.length
                    }
                }

                // left pane: the call tree with call times
                with(node.element) {
                    appendColor("\u001B[35m")
                    append(className.replaceBeforeLast('.', "").removePrefix("."))
                    appendColor("\u001B[0m")
                    append('.')
                    appendColor("\u001B[34m")
                    append(methodName)
                    append("()")
                    appendColor("\u001B[0m")
                    append(": ")
                }
                append("total ")
                appendColor("\u001B[33m")
                if (node.occurrences <= 1) append('>')
                append(timeFormat.format(node.totalTime, totalTime))
                appendColor("\u001B[0m")
                if (node.children.isEmpty() || node.ownTime > Duration.ZERO) {
                    append(" / own ")
                    appendColor("\u001B[32m")
                    if (node.occurrences <= 1) append('>')
                    append(timeFormat.format(node.ownTime, totalTime))
                    appendColor("\u001B[0m")
                }
                // right pane: stacktrace element so that the programmer can ctrl+click
                val charactersUsed = length + padding - colorControlChars
                repeat((leftPaneSizeChars - charactersUsed).coerceAtLeast(0)) { append(' ') }
                append(" at ")
                append(node.element)
            }
            return PrettyPrintTree(text, node.children.map { toTreeNode(it, padding + 2) })
        }

        for (root in roots) {
            toTreeNode(root, 0).print(sb)
        }
    }

    /**
     * Returns one line per distinct stack, largest first: its frames from the root, joined by `;`, then a space and its
     * milliseconds. Flame-graph tools read this "folded stacks" format:
     * ```
     * com.example.Main.main:12;com.example.Dao.find:31;java.net.SocketInputStream.read:68 640
     * com.example.Main.main:14 20
     * ```
     * Every frame with own time ends a stack, so the lines add up to the roots' total time. A frame reads
     * `class.method:line`, without the line when it is unknown; a lambda's class drops the address the JVM gives it,
     * `Foo$$Lambda/0x0000…` reads `Foo$$Lambda`, so that two runs compare.
     */
    fun foldedStacks(): String = buildString { foldedStacksTo(this) }

    /**
     * Appends [foldedStacks] to [sb].
     */
    fun foldedStacksTo(sb: StringBuilder) {
        val stacks = mutableListOf<Pair<String, Long>>()
        val path = mutableListOf<String>()
        fun walk(node: Node) {
            path += node.element.toFoldedFrame()
            if (node.ownTime > Duration.ZERO) {
                stacks += path.joinToString(";") to node.ownTime.toMillis()
            }
            node.children.forEach { walk(it) }
            path.removeAt(path.lastIndex)
        }
        roots.forEach { walk(it) }
        for (stack in stacks.sortedByDescending { it.second }) {
            sb.append(stack.first).append(' ').append(stack.second).append('\n')
        }
    }

    /**
     * Returns the outermost calls under [minTotalTime] which called anything: collapsing below [minTotalTime] hides
     * what they called.
     */
    internal fun callsCollapsedBelow(minTotalTime: Duration): List<Node> = buildList {
        fun walk(node: Node) {
            if (node.totalTime >= minTotalTime) {
                node.children.forEach { walk(it) }
            } else if (node.children.isNotEmpty()) {
                add(node)
            }
        }
        roots.forEach { walk(it) }
    }

    /**
     * Calculates summary durations of various libraries, represented as package matcher [Glob]s.
     *
     * Note: if a package is matched for one group, the algorithm does not dig deeper into child stack traces! Therefore, if your class
     * matches some group and performs a DB or IO, the DB/IO time is not considered.
     * @param groups calculate totals of how much time the program spent in particular libraries. Maps a human-readable group name (e.g. "DB")
     * to a list of package names to match (e.g. `listOf("com.zaxxer.hikari.*", "org.mariadb.jdbc.*")`.
     * @return totals, keyed by [groups] keys, mapping to duration.
     */
    fun calculateGroupTotals(groups: Map<String, List<String>>): Map<String, Duration> {
        val totals: MutableMap<String, Long> = groups.keys.associateWith { 0L }.toMutableMap()
        val globs: Map<String, Glob> = groups.mapValues { Glob(it.value) }
        fun walkNodes(nodes: Collection<Node>) {
            for (node in nodes) {
                val matchingGroupName: String? = globs.entries.firstOrNull { it.value.matches(node.element) } ?.key
                if (matchingGroupName != null) {
                    // match! Append the node time towards the total for given group/key.
                    totals.compute(matchingGroupName) { _, v: Long? -> v!! + node.totalTime.toMillis() }
                } else {
                    // no match, search its children.
                    walkNodes(node.children)
                }
            }
        }
        walkNodes(roots)
        return totals.mapValues { (_, v: Long) -> Duration.ofMillis(v) }
    }

    /**
     * Returns a copy of this call tree, with all nodes sorted using given [comparator].
     */
    fun sortedWith(comparator: Comparator<Node>): CallTree {
        val sorted: List<Node> = this.roots.map { it.withChildrenSortedWith(comparator) } .sortedWith(comparator)
        return CallTree(totalTime, sorted, sampleCount)
    }

    /**
     * Returns a copy of this call tree, with all nodes sorted longest [Node.totalTime] first.
     */
    fun sortedLongestFirst(): CallTree = sortedWith(compareBy { -it.totalTime.toMillis() })
}

/**
 * Merges the nodes of the same [CallTree.Node.element] into one, keeping the order of their first occurrence.
 */
private fun List<CallTree.Node>.merged(): List<CallTree.Node> {
    val byElement = LinkedHashMap<StackTraceElement, CallTree.Node>()
    for (node in this) {
        byElement.merge(node.element, node) { a, b -> a.mergedWith(b) }
    }
    return byElement.values.toList()
}

private val hiddenClassAddress = Regex($$"""(\$\$Lambda)(\$\d+)?/0x\p{XDigit}+|/0x\p{XDigit}+""")

/**
 * The frame as [CallTree.foldedStacks] writes it: `com.example.Foo.bar:42`. A hidden class drops its address, and a
 * lambda JDK 17's counter too: `Foo$$Lambda$14/0x0000000800c03000` reads `Foo$$Lambda`.
 */
internal fun StackTraceElement.toFoldedFrame(): String {
    val clazz: String = className.replace(hiddenClassAddress) { it.groupValues[1] }
    return if (lineNumber >= 0) "$clazz.$methodName:$lineNumber" else "$clazz.$methodName"
}

/**
 * Pretty-prints all non-zero groups, e.g. `Total: 100ms [DB: 25ms (25%), IO/Net: 10ms (10%)]`.
 * @param totalTime the overall duration of the profiled code.
 */
fun Map<String, Duration>.prettyPrint(totalTime: Duration): String {
    val groupsDuration: List<Map.Entry<String, Duration>> = entries.filter { it.value != Duration.ZERO }
    val groupDump: List<String> = groupsDuration.map { (group, duration) ->
        "$group: ${TimeFormatEnum.Millis.format(duration, totalTime)} (${TimeFormatEnum.Percentage.format(duration, totalTime)})"
    }
    return "Total: ${totalTime.toMillis()}ms [${groupDump.joinToString(", ")}]\n"
}
