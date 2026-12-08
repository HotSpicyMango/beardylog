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
        assertTrue(isNewerVersion("2.0.1", "2.0.1-beta.2"))
        assertFalse(isNewerVersion("2.0.1-beta.2", "2.0.1"))
    }

    @Test
    fun betaNumbers() {
        assertTrue(isNewerVersion("2.0.1-beta.2", "2.0.1-beta.1"))
        assertTrue(isNewerVersion("2.0.1-beta.10", "2.0.1-beta.9"))
        assertFalse(isNewerVersion("2.0.1-beta.1", "2.0.1-beta.1"))
        assertTrue(isNewerVersion("2.0.2-beta.1", "2.0.1"))
    }
}
