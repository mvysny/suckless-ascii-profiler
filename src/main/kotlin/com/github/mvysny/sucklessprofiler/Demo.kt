package com.github.mvysny.sucklessprofiler

import java.net.URI

private fun profilingDemo() {
    SucklessProfiler().apply {
        leftPaneSizeChars = 70
        coloredDump = true
        timeFormat = TimeFormatEnum.Millis
    }.profile {
        Thread.sleep(500)
        println(URI("https://aedict-online.eu").toURL().readText())
        Thread.sleep(500)
    }
}

fun main() {
    profilingDemo()
}
