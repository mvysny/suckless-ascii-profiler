[![Maven Central](https://img.shields.io/maven-central/v/com.github.mvysny.sucklessprofiler/suckless-profiler)](https://central.sonatype.com/artifact/com.github.mvysny.sucklessprofiler/suckless-profiler)
[![Build](https://github.com/mvysny/suckless-ascii-profiler/actions/workflows/gradle.yml/badge.svg)](https://github.com/mvysny/suckless-ascii-profiler/actions/workflows/gradle.yml)

# Suckless ASCII Profiler

An embedded JVM profiler which you start and stop at will from your code, and it will dump the profiling info into
the console:

![Profiler Console](docs/images/profiler_console.png)

* Identifies longest-running methods in your code. Just follow the largest percentage trail.
* Uses thread stacktrace sampling, so the overhead is negligible. The accuracy
is not that great, but it definitely can identify the bottleneck in your code.
* IDE turns the console log into clickable links so you can navigate into your code easily
* Can print one line per stack instead, for AI agents, scripts and flame-graph tools
* No Java agent, no attaching, no bytecode instrumentation; the only dependency is the Kotlin standard library, 2.2 or newer.

What it's not:

* Remote profiler - cannot connect to a remote JVM
* Debugger
* It doesn't gather JVM/system statistics like CPU usage, memory usage and/or disk usage.
* Multi-thread profiler - it samples only the thread that called `start()`. Work handed off to other threads
  (executors, `CompletableFuture`, coroutines on another dispatcher, async servlets) shows up as that thread waiting.
* You need an initial hunch on where your code is actually slow, so that you can place the `profile` method around the code.

Please see [the introductory video](https://www.youtube.com/watch?v=LhPLXStYePw) for more details.

## Demo

We're going to profile the [demo main method](src/main/kotlin/com/github/mvysny/sucklessprofiler/Demo.kt) which looks like this:
```kotlin
Thread.sleep(500)
println(URI("https://aedict-online.eu").toURL().readText())
Thread.sleep(500)
```

Simply type this into your console (the demo downloads a web page, so it needs network access):

```bash
git clone https://github.com/mvysny/suckless-ascii-profiler
cd suckless-ascii-profiler
./gradlew run
```

After the page's HTML you should see a dump like the screenshot above, which is this demo's. The demo prints times
in milliseconds; the default is percentages.

## Usage

The profiler is in Maven Central, so it's very easy to add to your project.
Just add the following dependency to your Gradle script:

```kotlin
dependencies {
    implementation("com.github.mvysny.sucklessprofiler:suckless-profiler:0.5")
}
```

Maven:
```xml
    <dependencies>
        <dependency>
            <groupId>com.github.mvysny.sucklessprofiler</groupId>
            <artifactId>suckless-profiler</artifactId>
            <version>0.5</version>
        </dependency>
    </dependencies>
```

> Note: the Maven Central badge above shows the newest version. 0.5 runs on Java 8 or newer; the upcoming 0.6 needs Java 17
> and Kotlin 2.2 or newer. Spring Boot pins the Kotlin version, so 0.6 needs Spring Boot 4.0 or newer.

Then, in your code, just call the following:

```java
final SucklessProfiler p = new SucklessProfiler();
p.start();
try {
    callMethodYouNeedToProfile();
} finally {
    p.stop();  // this will dump the profiling info into the console
}
```

`start()` profiles the thread which calls it. Always call `stop()`: until then the profiler keeps sampling that thread
and keeps every sample in memory. A profiler instance profiles only once; create a new one for every run.

or in Kotlin:

```kotlin
SucklessProfiler().apply {
    coloredDump = true
}.profile {
    Thread.sleep(500)
    println(URI("https://aedict-online.eu").toURL().readText())
    Thread.sleep(500)
}   // this will call the stop() method and will dump the profiling info into the console
```

If the block throws, `profile {}` stops the profiler without dumping anything.

or around every request of your servlet app (a Vaadin app included):

```kotlin
@WebFilter(urlPatterns = ["/*"], asyncSupported = true)
class ProfilingFilter : HttpFilter() {
    override fun doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        SucklessProfiler().apply {
            coloredDump = true
            appPackages = listOf("com.example.ui.*")  // your views, not this filter's package
            dumpOnlyProfilingsLongerThan = Duration.ofSeconds(2)
        }.profile {
            chain.doFilter(request, response)
        }
    }
}
```

or in your JUnit tests:

```java
class MySlowTest {
    private static SucklessProfiler profiler;

    @BeforeAll
    static void startProfiler() {
        profiler = new SucklessProfiler();
        profiler.setColoredDump(true);
        profiler.setAppPackages(List.of("com.example.*"));
        profiler.start();
    }

    @AfterAll
    static void dumpProfiler() {
        profiler.stop();
    }

    // your tests
}
```

This relies on JUnit running `@BeforeAll`, the tests and `@AfterAll` on one thread, which it does unless the tests run
in parallel or under a `@Timeout` that runs them on a separate thread.

The dump is named after the class which called `start()`, `MySlowTest` here. `appPackages`, your app's package, starts
its stacks at the test methods, wherever `start()` is called from: the test class, a base class or a JUnit extension,
see [Where Every Stack Starts](#where-every-stack-starts). To profile every test on its own, start the profiler in
`@BeforeEach` and name the dump after the test:
`profiler.setName("MySlowTest." + testInfo.getTestMethod().orElseThrow().getName())`.

Every setting is a property of `SucklessProfiler`, documented together with its default in
[SucklessProfiler.kt](src/main/kotlin/com/github/mvysny/sucklessprofiler/SucklessProfiler.kt); the tips below show
the ones worth tuning.

## Reading the Dump

The dump is a call tree by default. Every line is one stack frame, with the methods it called indented below it:

* The header names what was profiled, the thread, how long it ran and how often it was sampled:
  `Result of profiling of MySlowTest (thread main): 1617ms, 81 samples every 20ms`. The lines below it say which
  frames are left out and where the stacks start, see [Where Every Stack Starts](#where-every-stack-starts).
* `total` is the time spent in the method including everything it called; `own` is the time spent in the method
  itself. `own` is printed for the leaves and wherever it's not zero.
* A `>` before a time, such as `>20ms`, marks a frame caught in a single sample only: the method may have run for
  anything between 0 and twice the sampling period, so don't trust that number.
* Times are percentages of the whole profiling time by default, and the longest call goes first.
* A method shows up once per line of it which was running: the demo's `profilingDemo()` appears three times, once
  for each of its lines.
* The right column is the frame exactly as a stack trace prints it, so your IDE turns it into a link to that line.
* The `Total:` line at the bottom sums the time spent in groups of libraries, see
  [Getting Summary Overview](#getting-summary-overview-where-your-app-spends-most-time).

## Reading the Folded Stacks

`profiler.dumpFormat = DumpFormatEnum.FoldedStacks` prints folded stacks instead of the tree: one line per distinct
stack. It's meant for AI agents and scripts rather than for your eyes: grep, sort and awk read it as it is, and it's
async-profiler's [`collapsed` format](https://github.com/async-profiler/async-profiler/blob/master/docs/OutputFormats.md#output-formats),
which flame-graph tools read:

```
# suckless-profiler: CrmIT, thread main, 64070 ms, 6407 samples every 10 ms; values in ms
# 54 frames shared by every stack, which called the profiled code, are left out, down to org.junit.platform.engine.support.hierarchical.Node.around:139
# stacks start at their outermost frame in appPackages [com.example.*]; 510 stacks with no such frame, 1210 ms (1.9%), are left out
com.example.CrmIT.logIn:45;com.example.LoginForm.login:71;java.util.concurrent.ArrayBlockingQueue.poll:435 8104
com.example.CrmIT.logIn:45;com.example.LoginForm.login:78;com.example.LoginForm.fill:102 2650
…
# total 64070 ms; DB 9991 ms (15.6%)
```

The first line names what was profiled, the thread, how long it ran, and how many samples were taken how often. The
next say which frames are left out and where the stacks start, see [Where Every Stack Starts](#where-every-stack-starts).
Lines starting with `#` are comments, so the whole block can go into a flame-graph tool as it is.

Every other line is one stack: its frames from the root, joined by `;`, then a space and the milliseconds the stack
was sampled on top, a whole number. The number follows the last space, since a Kotlin method named with backticks
may contain spaces.

* Every stack is printed, the largest first, except those [`appPackages`](#where-every-stack-starts) leaves out.
* A frame reads `com.example.Foo.bar:42`: the class, the method and the line running in it. The line is left out when
  it's unknown, as for a native method. There is no module prefix such as `java.base/`, and a hidden class, such as
  a lambda's, drops the address the JVM gives it, so that two runs compare: `Matcher$$Lambda/0x000070420500c5d8`
  reads `Matcher$$Lambda`.
* Since every frame carries its line, two calls from the same method stay apart, as they do in the tree.
* Unlike async-profiler's, the number is milliseconds rather than a sample count, and a class is dotted,
  `java.io.DataOutputStream`, rather than `java/io/DataOutputStream`.
* The [package collapsing](#hardsoft-stack-collapsing) applies, so a stack ends in the first JDK frame your code
  called, which says why it waited. `collapseBelowPercent`, `timeFormat` and `coloredDump` don't apply.

The last line, `# total`, sums the lines and the stacks the header says are left out. The run time in the header can
be up to one sampling interval longer, since the time after the last sample is in no stack. The groups with any time
follow, each with its share of the `# total`, see
[Getting Summary Overview](#getting-summary-overview-where-your-app-spends-most-time).

## How To Use / General Tips

### Globbing / Class Matching

All follow-up tips use class name matching, so it's best to show some examples for that:

* `java.*` will match `java.lang.String` and `java.io.BufferedReader` but not `javax.net.SocketFactory`
* `java.lang.String` will only match `java.lang.String` and not `java.lang.StringBuilder`
* `*Dao` will match every class whose name ends with `Dao`, in any package
* `com.example.Outer$*` will match the classes nested in `com.example.Outer`

A glob must match the whole class name: `*` matches any characters, dots included, and every other character matches
itself. A frame names the class which
declares the method, so a method inherited from a superclass is matched by the superclass's name.

### Hard/Soft Stack Collapsing

We generally don't want to dig into the internals of library classes such as `java.util.HashMap`. Collapsing a frame
removes everything it called from the dump, and counts that time towards the frame's own time.

`profiler.collapsePackagesSoft` lists the soft-collapsed globs, by default the packages of the JDK and of the Kotlin
standard library. A frame is soft-collapsed only if it and everything it called match these globs. Therefore
soft-collapsing `java.*` won't collapse a reflection call like `java.lang.reflect.Method.invoke()`, since the stack
trace continues with your app's logic which is not `java.*`.

`profiler.collapsePackagesHard` is empty by default. A frame matching any of its globs is collapsed whatever it called:

```kotlin
profiler.collapsePackagesHard.add("com.zaxxer.hikari.*")
```

Adding `java.*` to hard collapse would collapse all reflection calls which potentially continue executing
your app's logic, which is generally not what you want to do. However, hard-collapsing
terminal libraries like JDBC drivers is generally okay to do.

### Time-based Stack Collapsing

If you need the general overview of where your app spends most of the time, you don't
need to include all those 1-ms methods into your stack trace. You can therefore set
`profiler.collapseBelowPercent` variable to e.g. 5 (it's `0` by default) - that will
collapse all methods whose total time is below 5% of the total profile time: such a method stays in the dump,
but everything it called is counted towards its own time.

Many small calls can add up to a lot of time, and what they called may share a cause that the collapsing hides. The
dump's header therefore says how much time the collapsed calls take:

```
212 calls under 1% take 18% of the time; collapseBelowPercent hides what they called
```

If that's a lot, set `collapseBelowPercent` back to 0, or sum the [folded stacks](#grepping-the-folded-stacks) by
cause.

### Where Every Stack Starts

The frames which called the code under the profiler, such as `Thread.run()`, the test runner and the web server, are
the same in every stack, so the dump leaves them out, and its header says so:

```
54 frames shared by every stack, which called the profiled code, are left out, down to org.junit.platform.engine.support.hierarchical.Node.around(Node.java:139)
```

The cut stops at the method which called `start()`, so the code you profile always shows, even when every stack takes
the same path through it, such as a request blocked in one JDBC call.

That's all a `profile {}` block needs. In a JUnit test class, though, the stacks fork where JUnit calls `@BeforeAll`, the
tests and `@AfterAll`, and every test still runs through some 40 frames of JUnit before it reaches the test method.
`appPackages`, globs of your app's classes, starts every stack at its outermost frame of your app instead, which is the
test method, wherever `start()` is called from:

```java
profiler.setAppPackages(List.of("com.example.*"));
```

A stack with no frame of your app, for example while JUnit runs between two tests or Spring starts, is left out, and
the header counts such stacks and says how much time they take:

```
Stacks start at their outermost frame in appPackages [com.example.*]; 510 stacks with no such frame, 28.5% of the time, are left out
```

If that's a lot, leave `appPackages` empty to see where the time went. When no stack has a frame in `appPackages`,
nothing is left out and the header says that `appPackages` changes nothing.

Under a servlet filter, the filter is the outermost frame of your app in every stack, so list the packages of the code
the filter calls, such as `com.example.ui.*`, and not the filter's own: the stacks then skip the filter chain and the
framework and start in your views.

### Dumping Only Slow Runs

Profiling every request with `profiler.dumpOnlyProfilingsLongerThan = Duration.ofSeconds(2)` prints nothing for
the requests which took less than 2 seconds, so that only the slow ones fill your console.

### Milliseconds Instead of Percentages

`profiler.timeFormat = TimeFormatEnum.Millis` prints times as `250ms` instead of `25%`. If the `at …` column is too
far to the right, or the frames run into it, change `profiler.leftPaneSizeChars` (100 by default).

### Grepping the Folded Stacks

Some one-liners for the [folded stacks](#reading-the-folded-stacks), with the block cut out of the log into
`profile.folded`:

```bash
sed -n '/^# suckless-profiler: CrmIT,/,/^# total/p' build.log > profile.folded   # cut the block out of a log
head profile.folded                                                                # the largest stacks
grep 'org.hibernate' profile.folded | awk '{s += $NF} END {print s}'               # ms spent inside Hibernate
awk '!/^#/ {ms = $NF; sub(/ [0-9]+$/, ""); n = split($0, f, ";"); s[f[n]] += ms} END {for (k in s) print s[k], k}' \
    profile.folded | sort -rn | head                                               # ms per last frame
sed -E 's/:[0-9]+//g' profile.folded | flamegraph.pl > profile.svg                 # a flame graph, a box per method
```

Grepping counts every sample once, even when the frame is on the stack twice, for example under recursion.

### Getting Summary Overview Where Your App Spends Most Time

After the dump is printed on `profiler.stop()`, the line below it looks like the following:

```
Total: 100ms [DB: 25ms (25%), IO/Net: 10ms (10%)]
```

The profiler will sum up durations of certain call stacks, which will give you a nice
overall statistics. By default the following groups are supported:

* DB - sums time spent in the connection pool and in the JDBC driver. The following call stacks are considered: `"com.zaxxer.hikari.*", "org.mariadb.jdbc.*", "org.h2.*", "com.mysql.cj.*", "com.mysql.jdbc.*", "org.postgresql.*"`
* IO/Net - sums time spent in I/O or network. The following call stacks are considered: `"java.io.*", "java.net.*", "javax.net.*"`

Only the groups with some time spent are printed. You can define your own groups, simply by adding stuff into the
`profiler.groupTotals` map as follows:

```kotlin
profiler.groupTotals["Password Hashing"] = listOf("my.project.BCryptPasswordEncoder")
```

Neither collapsing nor `appPackages` affects the group totals: they are calculated from the full call tree.

#### Overlapping Groups

A slice of time is always counted towards one group at most.

When the groups overlap (they match the same class + method), first one in the order of
`profiler.groupTotals` keys wins (`profiler.groupTotals` is a `LinkedHashMap` therefore the keys are ordered).

When the groups target different parts of the call stack (e.g. you add groups both for JDBC and for your DAOs),
then the group for the shallowest stack frame wins (in this case your DAOs since they're calling JDBC and they're closer up the call stack).

### Working With the Call Tree in Code

`stop()` and `profile {}` return the `CallTree`, with whole stacks and nothing collapsed. `stop(false)`, or setting
`profiler.dump = false`, skips the dump, so you can print or examine the tree yourself:

```java
final CallTree tree = profiler.stop(false);
System.out.println(tree.withStacksStartingAt(new Glob(List.of("com.example.*"))).prettyPrint());
final Map<String, Duration> totals = tree.calculateGroupTotals(Map.of("DB", List.of("org.postgresql.*")));
```

From 0.6 on, `profiler.getCallTree()` returns the tree as it's dumped: the shared frames left out, the stacks starting
in `appPackages` and those with no frame there left out, collapsed as the settings say. `foldedStacks()` turns any tree into the folded stacks, for example into a file of their own:

```java
Files.writeString(Path.of("build", "MySlowTest.folded"), profiler.getCallTree().foldedStacks());
```

## About Stacktrace Sampling

A thread stacktrace is captured every 20ms (`profiler.sampleEachMs`) into a list of stacktrace samples. That list
is afterwards converted to a tree, and the time spent is assigned. The Stacktrace Sampling method of
profiling is non-intrusive: for example
you don't have to start a Java agent, as opposed to the tracing method (where every method is intercepted and call
statistics are stored - very accurate but very slow and often unnecessary). Stacktrace Sampling will thus profile a real code execution.

Stacktrace sampling is also unfortunately quite inaccurate. Sampling stacktrace every 20ms means that we have no idea what's going
on during those 20ms in between samplings. Thus, if a method is sampled only once, we cannot check whether
the method took less than 1ms to run, or whether it took 39ms. To remedy this, you can sample more often, every 10ms
(or even 2ms on JDK 21 or newer, see [Overhead](#overhead)), to obtain more accurate results while still maintaining
quite minor performance hit. However, this is often not required.

Usually what you hunt for is the place where your code spends 200ms or more. And that is something we can
detect with high accuracy. If a method is present in multiple samplings, then there is a high
probability that that method was running quite long. If instead a short method was called many times from the same
line, the samples add up: its total is then the time all those calls took together, which is just as worth knowing.

In order to obtain the stacktrace, the JVM must reach a safepoint; a thread may run for
just a bit until it hits the safepoint, and therefore the terminal method
may not be accurate. See [JVM safepoints](https://medium.com/software-under-the-hood/under-the-hood-java-peak-safepoints-dd45af07d766)
for more info. Especially high-CPU-usage functions may often be missed since it will take some time
until they reach a safepoint.

To conclude:

* Ignore methods present in just one sample (they are marked with the `>` sign, such as `>1%`)
* Focus on long-running methods, and dissect them until you find a culprit
* Remember that there is a probability that the profiler is lying to you :-)
* For accurate profiling data, use a profiler which doesn't wait for safepoints, such as
  [async-profiler](https://github.com/async-profiler/async-profiler) or the JDK's own
  [Flight Recorder](https://openjdk.org/jeps/328); IntelliJ IDEA's built-in profiler runs either of them.

### Overhead

The overhead is very low as compared to tracing, yet there still is a very minor overhead:

* The profiler starts up to 3 daemon threads per JVM, shared by all profiler instances, to collect samples.
* During the sampling, the stacktrace samples are stored in-memory: with the default settings, 50 full stack traces
  per second.
* Taking a thread stack trace pauses the JVM briefly.

Thus, the profiler will use a bit of CPU and memory. However, as long as your app is not eating 100%
CPU and is not taking nearly all of your JVM's memory, this overhead will not slow down your app.

The pause while the stack trace is taken depends on the JDK. On JDK 21 and newer it pauses only the sampled thread, for
a few tens of microseconds; negligible. On JDK 17 every sample pauses all threads of the JVM at a global safepoint,
for around 0.2ms: about 1% of the time at the default 20ms, but 10% if you sample every 2ms.

## License

Copyright 2019 Martin Vysny

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
