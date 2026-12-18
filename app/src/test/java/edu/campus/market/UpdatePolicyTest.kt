package edu.campus.market

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private val release = Release(5, "2.3", "market", "a".repeat(64), "修复问题", "b".repeat(64), 1024, "optional")

    @Test fun skipAppliesOnlyToThisOptionalApk() {
        assertFalse(release.shouldPrompt(4, release.sha256, false))
        assertTrue(release.shouldPrompt(4, release.sha256, true))
        assertTrue(release.shouldPrompt(4, "old", false))
        val mandatory = release.copy(mode = "required")
        assertTrue(mandatory.shouldPrompt(4, release.sha256, false))
        assertFalse(mandatory.shouldPrompt(5, null, true))
        assertFalse(mandatory.shouldPrompt(6, null, true))
    }

    @Test fun checkChannelAndMetadata() {
        fun Release.valid() = matches("market", release.signer)
        assertTrue(release.valid())
        assertFalse(release.copy(packageName = "other").valid())
        assertFalse(release.copy(signer = "other").valid())
        assertFalse(release.copy(mode = "draft").valid())
        assertFalse(release.copy(sha256 = "bad").valid())
        assertFalse(release.copy(size = 10485761).valid())
    }
}
