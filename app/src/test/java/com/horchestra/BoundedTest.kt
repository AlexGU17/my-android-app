package com.horchestra

import org.junit.Rule
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

/**
 * Per-test watchdog for integration-style JVM tests. JUnit reports the timed-out
 * test and searches for stuck threads, preventing one test from hanging CI.
 */
abstract class BoundedTest {
    @get:Rule
    val testTimeout: Timeout = Timeout.builder()
        .withTimeout(60, TimeUnit.SECONDS)
        .withLookingForStuckThread(true)
        .build()
}