package com.tahadeab.aradockit.app

import com.tahadeab.aradockit.app.data.AppUpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {
    @Test
    fun semVerComparison() {
        assertTrue(AppUpdateChecker.isNewerVersion("v0.4.1", "0.4.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("v1.0.0", "0.4.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("v0.4.0", "0.4.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("v0.3.9", "0.4.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("invalid", "0.4.0"))
    }

    @Test
    fun parseReleaseJsonExtractsApkAsset() {
        val json = """
            {
              "tag_name": "v0.5.0",
              "html_url": "https://github.com/tahadeab-ai/aradockit/releases/tag/v0.5.0",
              "body": "Performance improvements",
              "assets": [
                {
                  "name": "aradockit-sample-v0.5.0-debug.apk",
                  "browser_download_url": "https://example.com/aradockit-sample-v0.5.0-debug.apk"
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdateChecker.parseReleaseJson(json)
        assertNotNull(info)
        assertEquals("v0.5.0", info?.tagName)
        assertEquals("https://example.com/aradockit-sample-v0.5.0-debug.apk", info?.apkDownloadUrl)
    }
}
