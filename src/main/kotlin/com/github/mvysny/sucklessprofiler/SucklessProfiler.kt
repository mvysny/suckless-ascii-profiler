package com.github.mvysny.sucklessprofiler

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Duration
import java.util.*
import java.util.concurrent.*

enum class TimeFormatEnum {
    /**
     * Formats the duration as percentage of total time, using one decimal point. Example: `25.4%`.
     */
    Percentage {
        override fun format(duration: Duration, totalDuration: Duration) =
            DecimalFormat("#.#%").format(duration.toMillis().toFloat() / totalDuration.toMillis())
    },
    /**
     * Formats the duration as milliseconds, for example `250ms`.
     */
    Millis {
        override fun format(duration: Duration, totalDuration: Duration) = "${duration.toMillis()}ms"
    };

    /**
     * Formats and returns the [duration], optionally as a part of [totalDuration].
     */
    abstract fun format(duration: Duration, totalDuration: Duration): String
}

/**
 * What [SucklessProfiler.dump] prints.
 */
enum class DumpFormatEnum {
    /**
     * The call tree, a frame per line with its total and own time, for reading in a console.
     */
    Tree,

    /**
     * One line per distinct stack, the "folded stacks" format flame-graph tools read, for grep and scripts:
     * ```
     * # suckless-profiler: CrmIT, thread main, 64070 ms, 6407 samples every 10 ms; values in ms
     * # 54 frames shared by every stack, which called the profiled code, are left out, down to org.junit.platform.engine.support.hierarchical.Node.around:139
     * # stacks start at their outermost frame in appPackages [com.example.*]; 510 stacks with no such frame, 1210 ms (1.9%), are left out
     * com.example.CrmIT.logIn:45;com.example.LoginForm.login:71;java.util.concurrent.ArrayBlockingQueue.poll:435 8104
     * …
     * # total 64070 ms; DB 9991 ms (15.6%)
     * ```
     * The lines are the [CallTree.foldedStacks] of [SucklessProfiler.callTree], largest first; with the stacks the
     * header leaves out, they add up to the `# total`. Ignores
     * [SucklessProfiler.collapseBelowPercent], [SucklessProfiler.timeFormat] and [SucklessProfiler.coloredDump].
     */
    FoldedStacks
}

/**
 * The profiler. Create a new instance, configure it, then call [start]+[stop] or [profile].
 *
 * Every profiler instance can be used only once. Calling [start] multiple times leads to undefined results.
 *
 * Thread-unsafe - the profiler is intended to profile one thread only.
 */
class SucklessProfiler {
    private lateinit var samplerFuture: ScheduledFuture<*>
    private lateinit var sampler: StacktraceSampler
    /**
     * When the profiling session was started. Populated in [start].
     */
    private var startedAt: Long? = null
    /**
     * The class which called [start]: the default [name].
     */
    private lateinit var callerClassName: String
    /**
     * The frames above the one which called [start], outermost first.
     */
    private lateinit var framesAboveCaller: List<StackTraceElement>
    /**
     * The raw call tree captured by this profiler: whole stacks, nothing collapsed. Only accessible after [stop] has
     * been called.
     */
    lateinit var rawCallTree: CallTree
        private set

    /**
     * The call tree as the dump shows it: [rawCallTree] without the frames which called the profiled code, its stacks
     * starting in [appPackages] and those with no frame there left out, collapsed per [collapsePackagesSoft],
     * [collapsePackagesHard] and [collapseBelowPercent], sorted if [sortLongestFirst]. Only accessible after [stop]
     * has been called.
     */
    val callTree: CallTree get() = callTreeAboveThreshold.collapsedBelowThreshold()

    /**
     * The frames the dump leaves out: those every stack shares with the call to [start], so the code it profiles
     * always shows, even when every stack takes one path through it.
     */
    private val cutFrames: List<StackTraceElement>
        get() = rawCallTree.commonPrefix().zip(framesAboveCaller).takeWhile { it.first == it.second }.map { it.first }

    /**
     * [callTree] with the stacks outside [appPackages] still in, before [collapseBelowPercent] applies and unsorted.
     */
    private val reRootedCallTree: CallTree get() {
        var tree: CallTree = rawCallTree.withPrefixCut(cutFrames.size)
        if (appPackages.isNotEmpty()) {
            tree = tree.withStacksStartingAt(Glob(appPackages))
        }
        return tree.withCollapsed(soft = Glob(collapsePackagesSoft + collapsePackagesHard), hard = Glob(collapsePackagesHard))
    }

    /**
     * The roots of [reRootedCallTree] with no frame in [appPackages], which the dump leaves out. None when no root has
     * such a frame, since [appPackages] then changes nothing.
     */
    private fun CallTree.rootsOutsideAppPackages(): List<CallTree.Node> {
        if (appPackages.isEmpty()) return listOf()
        val glob = Glob(appPackages)
        val outside: List<CallTree.Node> = roots.filterNot { glob.matches(it.element) }
        return if (outside.size < roots.size) outside else listOf()
    }

    /**
     * [callTree] before [collapseBelowPercent] applies.
     */
    private val callTreeAboveThreshold: CallTree get() {
        val reRooted: CallTree = reRootedCallTree
        val outside: List<CallTree.Node> = reRooted.rootsOutsideAppPackages()
        var tree = CallTree(reRooted.totalTime, reRooted.roots.filter { it !in outside }, reRooted.sampleCount)
        if (sortLongestFirst) {
            // re-rooting merges frames reached along different paths, so the raw tree's order no longer holds.
            tree = tree.sortedLongestFirst()
        }
        return tree
    }

    private val collapseBelowDuration: Duration
        get() = Duration.ofMillis(rawCallTree.totalTime.toMillis() * collapseBelowPercent / 100)

    private fun CallTree.collapsedBelowThreshold(): CallTree =
        if (collapseBelowPercent > 0) withCollapsed { it.totalTime < collapseBelowDuration } else this

    /**
     * What was profiled, as the dump's header names it: `CrmIT`, or `CrmIT.logIn` when you profile every test on its
     * own. Null names the class which called [start]; `CrmIT` too when its companion object called it.
     */
    var name: String? = null

    /**
     * Globs of your app's classes: every stack starts at its outermost frame of your app, the test method rather than
     * JUnit's frames which called it, and the stacks with no such frame, such as Spring starting, are left out. The
     * dump's header counts them and says how much time they take. When no stack has such a frame, nothing changes.
     * ```
     * profiler.appPackages = listOf("com.example.*")
     * ```
     * Leave out the package of the code which calls [start] when it calls the rest of your app, as a servlet filter
     * does: every stack would start at it.
     */
    var appPackages: List<String> = listOf()

    /**
     * Whether [dump] prints the call tree or the folded stacks.
     */
    var dumpFormat: DumpFormatEnum = DumpFormatEnum.Tree

    /**
     * Whether [stop] and [profile] will dump profiling info. Defaults to true.
     */
    var dump: Boolean = true

    /**
     * Set to true to obtain a nice colored output. Defaults to `false`.
     */
    var coloredDump: Boolean = false

    /**
     * If the call ends in one of these classes, just collapse the call node (all sub-calls will simply be counted towards the own time of this method).
     * Useful for `java.*` since we typically don't want to profile Java built-in classes.
     *
     * The difference between this and [collapsePackagesHard] is that soft-collapsing `java.*` won't collapse `java.lang.reflect.Method.invoke()`
     * since the stack trace continues with your app's logic which is not `java.*`.
     *
     * All [collapsePackagesHard] packages are automatically included in this list.
     */
    var collapsePackagesSoft: MutableList<String> = mutableListOf("java.*", "javax.*", "sun.*", "sunw.*", "com.sun.*", "jdk.*", "kotlin.*")

    /**
     * Don't profile classes from any of the package that matches these globs. Basically, any class matching these globs will
     * be counted towards the own time of the callee method. For example: `com.zaxxer.hikari.*` hard-truncates the HikariCP and the JDBC
     * driver stacktrace which we typically don't want to profile and it would just pollute the profiled call tree.
     *
     * Use with care. This glob hard-collapses any matching node which may be unwanted. For example `java.*` would collapse `java.lang.reflect.Method.invoke()`
     * even though it's a reflective call to your app's logic which you want to profile.
     */
    var collapsePackagesHard: MutableList<String> = mutableListOf()

    /**
     * At the end, calculate totals of how much time the program spent in particular libraries.
     *
     * The "IO/Net" is grouped together: for example the InputStream from a Socket (Net) is wrapped in a BufferedReader which would then count
     * towards IO rather than towards the "Net".
     */
    var groupTotals: MutableMap<String, List<String>> = mapOf(
        "DB" to listOf("com.zaxxer.hikari.*", "org.mariadb.jdbc.*", "org.h2.*", "com.mysql.cj.*", "com.mysql.jdbc.*", "org.postgresql.*"),
        "IO/Net" to listOf("java.io.*", "java.net.*", "javax.net.*")
    ).toMutableMap()

    /**
     * How often to sample the profiled thread's stack trace, in milliseconds. On JDK 21+ even 2 is reasonable; on
     * JDK 17 every sample pauses the whole JVM, so stay at 10 or above there (the README's "Overhead" has the numbers).
     */
    var sampleEachMs: Int = 20

    /**
     * The size of the left pane when pretty-printing the profiler dump to console, in characters. Decrease if you know your stacktraces won't be deep.
     */
    var leftPaneSizeChars: Int = 100

    /**
     * Often dumping all web requests will produce a lot of clutter; we often want to not to dump any info for short requests which
     * show no performance bottlenecks. Just set this value to `Duration.ofSeconds(2)` to ignore short requests.
     */
    var dumpOnlyProfilingsLongerThan: Duration = Duration.ZERO

    /**
     * How to format the call duration for every frame, either as millis (`250ms`) or percentage (`10.4%`). Defaults
     * to percentage.
     */
    var timeFormat: TimeFormatEnum = TimeFormatEnum.Percentage

    /**
     * If true, sort stack frames, longest first.
     */
    var sortLongestFirst: Boolean = true

    /**
     * Collapses every call whose total time is under this percentage of the whole run: it stays in the tree, and what it
     * called counts towards its own time. 5 gives an overview of where the app spends its time; 0 collapses nothing.
     * The tree dump's header then says how much time such calls take.
     */
    var collapseBelowPercent: Int = 0

    /**
     * Starts to profile [Thread.currentThread]. There is no support for profiling multiple threads.
     * @throws IllegalStateException if the profiler is already running, or it has been stopped.
     */
    fun start() {
        check(!isRunning) { "The profiler is already running" }
        check(!wasStarted) { "This profiler instance has been already started. It is not possible to reuse profiler instances, please create a new profiler instance for new profiling session." }
        startedAt = System.currentTimeMillis()
        val thread: Thread = Thread.currentThread()
        // taken by another thread, as the samples are: on JDK 17, a thread's own stack trace leaves out lambda frames.
        val stack: List<StackTraceElement> = executor.submit<Array<StackTraceElement>> { thread.stackTrace }.getUninterruptibly().asList()
            // skips profile(), which runs here when Java calls it: Kotlin inlines it into the caller.
            .dropWhile { it.className != SucklessProfiler::class.java.name }
            .dropWhile { it.className == SucklessProfiler::class.java.name }
        callerClassName = stack.first().className
        framesAboveCaller = stack.drop(1).reversed()
        sampler = StacktraceSampler(thread)
        samplerFuture = executor.scheduleAtFixedRate(sampler, 0, sampleEachMs.toLong(), TimeUnit.MILLISECONDS)
    }

    /**
     * Profiles given block. A shorthand for calling [start], then your code, then [stop]. Dumps the data obtained, and returns the
     * stack tree which you can examine further.
     */
    inline fun profile(block: () -> Unit): CallTree {
        start()
        return try {
            block()
            stop()
        } finally {
            stop(dumpProfilingInfo = false)
        }
    }

    /**
     * Checks whether the profiler is currently running: it has been started with [start]
     * and hasn't been yet stopped with [stop].
     */
    val isRunning: Boolean get() = wasStarted && !wasStopped

    /**
     * Checks whether [start] has been called on this instance.
     */
    val wasStarted: Boolean get() = startedAt != null

    /**
     * Checks whether [stop] has been called on this instance.
     */
    val wasStopped: Boolean get() = ::rawCallTree.isInitialized

    /**
     * Stops the profiler and by default dumps the data obtained. This method *must* be called to stop the profiling thread,
     * otherwise it will continue to watch this thread endlessly and needlessly, wasting both CPU cycles and memory (since the stacktrace samples are
     * stored in-memory).
     *
     * This method may be called multiple times; every consecutive call will simply
     * return the same [CallTree], optionally dumping it to the console.
     * @param dumpProfilingInfo defaults to [dump]. If false, nothing is dumped - collected profiling info is just thrown away.
     * @return [rawCallTree]
     */
    @JvmOverloads
    fun stop(dumpProfilingInfo: Boolean = dump): CallTree {
        check(wasStarted) { "Profiler has not been started with start()" }
        if (isRunning) {
            val stoppedAt: Long = System.currentTimeMillis()
            samplerFuture.cancel(false)
            val totalTime: Duration = Duration.ofMillis(stoppedAt - startedAt!!)
            val tree: StacktraceSamples = sampler.copy()
            rawCallTree = tree.toCallTree(totalTime)
            if (sortLongestFirst) {
                rawCallTree = rawCallTree.sortedLongestFirst()
            }
        }

        val dump: Boolean = dumpProfilingInfo && dumpOnlyProfilingsLongerThan <= rawCallTree.totalTime
        if (dump) {
            // only now it is safe to access Sampler since Future.get() forms the happens-before relation
            dump()
        }

        return rawCallTree
    }

    /**
     * Prints the [callTree] and the [groupTotals] to stdout, as the [dumpFormat] says.
     */
    fun dump() {
        // one println: other threads print too, and line-by-line output would interleave with theirs.
        println(formatDump().removeSuffix("\n"))
    }

    internal fun formatDump(): String = when (dumpFormat) {
        DumpFormatEnum.Tree -> formatTree()
        DumpFormatEnum.FoldedStacks -> formatFoldedStacks()
    }

    private val displayName: String get() = name ?: callerClassName.substringAfterLast('.').removeSuffix("\$Companion")

    /**
     * The dump's header lines saying where the stacks start and which are left out, with [frame] and [time] formatting
     * for the dump:
     * ```
     * 54 frames shared by every stack, which called the profiled code, are left out, down to org.junit.platform.engine.support.hierarchical.Node.around:139
     * stacks start at their outermost frame in appPackages [com.example.*]; 510 stacks with no such frame, 10649 ms (28.5%), are left out
     * ```
     */
    private fun stackStartNotes(frame: (StackTraceElement) -> String, time: (Duration) -> String): List<String> = buildList {
        val cut: List<StackTraceElement> = cutFrames
        if (cut.isNotEmpty()) {
            val frames: String = if (cut.size == 1) "1 frame shared by every stack, which called the profiled code, is"
                else "${cut.size} frames shared by every stack, which called the profiled code, are"
            add("$frames left out, down to ${frame(cut.last())}")
        }
        if (appPackages.isNotEmpty()) {
            val tree: CallTree = reRootedCallTree
            val outside: List<CallTree.Node> = tree.rootsOutsideAppPackages()
            val glob = Glob(appPackages)
            add(when {
                outside.isNotEmpty() -> {
                    val stacks: Int = outside.sumOf { it.stackCount }
                    val share: String = time(outside.map { it.totalTime }.sum())
                    val leftOut: String = if (stacks == 1) "1 stack with no such frame, $share, is"
                        else "$stacks stacks with no such frame, $share, are"
                    "stacks start at their outermost frame in appPackages $appPackages; $leftOut left out"
                }
                tree.roots.any { glob.matches(it.element) } -> "every stack starts at its outermost frame in appPackages $appPackages"
                else -> "no frame is in appPackages $appPackages, so it changes nothing"
            })
        }
    }

    private fun formatTree(): String = buildString {
        val tree: CallTree = callTreeAboveThreshold
        append(SEPARATOR)
        append("Result of profiling of $displayName (thread $sampler): ${rawCallTree.totalTime.toMillis()}ms, ")
        append("${rawCallTree.sampleCount} samples every ${sampleEachMs}ms\n")
        val percentage = { time: Duration -> "${TimeFormatEnum.Percentage.format(time, rawCallTree.totalTime)} of the time" }
        for (note in stackStartNotes({ it.toString() }, percentage)) {
            append(note.replaceFirstChar { it.uppercase() }).append('\n')
        }
        if (collapseBelowPercent > 0) {
            val collapsed: List<CallTree.Node> = tree.callsCollapsedBelow(collapseBelowDuration)
            if (collapsed.isNotEmpty()) {
                val time: String = TimeFormatEnum.Percentage.format(collapsed.map { it.totalTime }.sum(), rawCallTree.totalTime)
                append("${collapsed.size} calls under $collapseBelowPercent% take $time of the time; collapseBelowPercent hides what they called\n")
            }
        }
        append(SEPARATOR)
        tree.collapsedBelowThreshold().prettyPrintTo(this, coloredDump, leftPaneSizeChars, timeFormat)
        append(SEPARATOR)
        append(rawCallTree.calculateGroupTotals(groupTotals).prettyPrint(rawCallTree.totalTime))
        append(SEPARATOR)
    }

    private fun formatFoldedStacks(): String = buildString {
        val sampled: Duration = rawCallTree.roots.map { it.totalTime }.sum()
        append("# suckless-profiler: $displayName, thread $sampler, ${rawCallTree.totalTime.toMillis()} ms, ")
        append("${rawCallTree.sampleCount} samples every $sampleEachMs ms; values in ms\n")
        for (note in stackStartNotes({ it.toFoldedFrame() }, { "${it.toMillis()} ms (${scriptPercent(it, sampled)})" })) {
            append("# ").append(note).append('\n')
        }
        callTreeAboveThreshold.foldedStacksTo(this)
        append("# total ${sampled.toMillis()} ms")
        val groups: Map<String, Duration> = rawCallTree.calculateGroupTotals(groupTotals).filterValues { it > Duration.ZERO }
        if (groups.isNotEmpty()) {
            append(groups.entries.joinToString(", ", prefix = "; ") { group ->
                "${group.key} ${group.value.toMillis()} ms (${scriptPercent(group.value, sampled)})"
            })
        }
        append('\n')
    }

    /**
     * Calculates overall statistics on the [callTree] and dumps them into stdout.
     */
    fun dumpGroupTotals() {
        val sb = StringBuilder()
        val groups: Map<String, Duration> = rawCallTree.calculateGroupTotals(groupTotals)
        sb.append(groups.prettyPrint(rawCallTree.totalTime))
        sb.append(SEPARATOR)
        println(sb)
    }
}

private const val SEPARATOR = "====================================================================\n"

/**
 * Formats [part] as a share of [whole] for scripts to read, `15.6%`: a decimal point whatever the locale, unlike
 * [TimeFormatEnum.Percentage].
 */
internal fun scriptPercent(part: Duration, whole: Duration): String =
    DecimalFormat("#.#%", DecimalFormatSymbols.getInstance(Locale.ROOT)).format(part.toMillis().toFloat() / whole.toMillis())

// oh crap: ScheduledExecutorService acts as a fixed-sized pool using corePoolSize threads and an unbounded queue, adjustments to maximumPoolSize have no useful effect?!?
// better have more core pool threads then.
private val executor = Executors.newScheduledThreadPool(3) { runnable ->
    val t = Thread(runnable)
    t.name = "Suckless Profiler Thread"
    t.isDaemon = true
    t
}

/**
 * Waits for the result like [Future.get], but an interrupt doesn't end the wait: it stays set on the thread instead.
 */
private fun <T> Future<T>.getUninterruptibly(): T {
    var interrupted = false
    try {
        while (true) {
            try {
                return get()
            } catch (e: InterruptedException) {
                interrupted = true
            }
        }
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
}

/**
 * Periodically invoked by the [executor], collects one stacktrace sample per invocation.
 */
private class StacktraceSampler(val threadToProfile: Thread) : Runnable {
    val nameOfThreadToProfile: String = threadToProfile.name
    private val samples = ConcurrentLinkedQueue<StacktraceSamples.Sample>()
    // guarded-by: happens-before relationship guaranteed by ScheduledThreadPoolExecutor
    private var lastStacktraceSampleAt = System.currentTimeMillis()
    /**
     * Thread-safe and safe to call at any time, since [samples] is thread-safe.
     */
    fun copy() = StacktraceSamples(samples.toList())

    override fun run() {
        try {
            // having the run() guarded by synchronized(lock) this will generally perform very well, since the executor will reuse one thread to run all samplers.
            // however, if the contention is really high (lots of samplers running in parallel), this may be a performance bottleneck?
            // yet, removing this synchronized block would leave `lastStacktraceSampleAt` unguarded... yet perhaps there is a happens-before
            // relationship guaranteed by the executor between multiple invocations of the same runnable?

            // AHA! Yes: https://docs.oracle.com/javase/7/docs/api/java/util/concurrent/ScheduledThreadPoolExecutor.html
            // Successive executions of a task scheduled via scheduleAtFixedRate or scheduleWithFixedDelay do not overlap.
            // While different executions may be performed by different threads, the effects of prior executions happen-before those of subsequent ones.

            // peachy. How can I now, upon cancelation, await for the ongoing call to finish?
            // I don't! Since `samples` is thread-safe, I can just create a copy of whatever the sampler collected at any time, and work on that.
//            synchronized(lock) {
                val now: Long = System.currentTimeMillis()
            val trace: Array<StackTraceElement> = threadToProfile.stackTrace
            if (trace.isNotEmpty()) {
                samples.add(StacktraceSamples.Sample(trace, (now - lastStacktraceSampleAt).toInt()))
            }
                lastStacktraceSampleAt = now
//            }
        } catch (t: Throwable) {
            println("Sampling of $this failed!")
            t.printStackTrace()
        }
    }

    override fun toString() = nameOfThreadToProfile
}

/**
 * An immutable copy of samples, produced after the actual sampling finishes. Therefore, this class doesn't need to be optimized much.
 */
private class StacktraceSamples(val samples: List<Sample>) {
    /**
     * A stacktrace sample at some arbitrary time.
     * @property stacktrace the stacktrace. Note that it is reversed: 0th item is the most nested method call; last item is probably something like `Thread.run()`.
     * @property durationMs the actual delay between previous sample and this one.
     */
    class Sample(val stacktrace: Array<StackTraceElement>, val durationMs: Int)

    val sampleCount: Int get() = samples.size

    fun toCallTree(totalTime: Duration): CallTree {
        /**
         * @property element the pointer to the class+method the program called.
         * @property children child nodes - functions that the [element] called.
         * @property ownTime how much time was spent executing code in this very function. Equals to this [totalTime] minus total times of all chidren. Milliseconds.
         * @property occurrences in how many stack trace samples this node is present.
         */
        data class SNode(val element: StackTraceElement, var occurrences: Int = 0, var ownTime: Long = 0L,
                         val children: MutableMap<StackTraceElement, SNode> = LinkedHashMap()) {
            fun toNode(): CallTree.Node = CallTree.Node(element,
                    children.values.map { it.toNode() },
                    Duration.ofMillis(ownTime),
                    occurrences)
        }

        val roots = LinkedHashMap<StackTraceElement, SNode>()

        for (sample: Sample in samples) {
            var parentNode: SNode? = null
            for (element: StackTraceElement in sample.stacktrace.reversedArray()) {
                val node: SNode
                if (parentNode == null) {
                    node = roots.getOrPut(element) { SNode(element) }
                    roots[element] = node
                } else {
                    node = parentNode.children.getOrPut(element) { SNode(element) }
                }
                node.occurrences++
                parentNode = node
            }
            val leafNode = parentNode!!
            leafNode.ownTime += sample.durationMs.toLong()
        }

        return CallTree(totalTime, roots.values.map { it.toNode() }, sampleCount)
    }
}
