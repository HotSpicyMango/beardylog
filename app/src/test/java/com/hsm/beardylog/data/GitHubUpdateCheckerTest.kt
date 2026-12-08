package com.hsm.beardylog.data

import com.hsm.beardylog.data.GitHubUpdateChecker.Companion.isNewerVersion
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubUpdateCheckerTest {
    @Test
    fun numericParts() {
        assertTrue(isNewerVersion("2.0.2", "2.0.1"))
        assertTrue(isNewerVersion("2.1", "2.0.9"))
        assertFalse(isNewerVersion("2.0.1", "2.0.1"))
        assertFalse(isNewerVersion("2.0.0", "2.0.1"))
    }

    @Test
    fun stableBeatsBetaOfSameVersion() {
        assertTrue(isNewerVersion("2.0.1", "2.0.1-b3"))
        assertFalse(isNewerVersion("2.0.1-b3", "2.0.1"))
    }

    @Test
    fun betaNumbers() {
        assertTrue(isNewerVersion("2.0.1-b2", "2.0.1-b1"))
        assertTrue(isNewerVersion("2.0.1-b10", "2.0.1-b9"))
        assertFalse(isNewerVersion("2.0.1-b1", "2.0.1-b1"))
        assertTrue(isNewerVersion("2.0.2-b1", "2.0.1"))
    }
}
