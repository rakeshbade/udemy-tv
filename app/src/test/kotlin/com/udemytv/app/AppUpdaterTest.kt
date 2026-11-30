package com.udemytv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun parsesAndComparesSemanticVersions() {
        val v100 = AppUpdater.parseSemVer("1.0.0")
        val v101 = AppUpdater.parseSemVer("v1.0.1")
        val v120 = AppUpdater.parseSemVer("v1.2.0")
        assertNotNull(v100)
        assertNotNull(v101)
        assertNotNull(v120)
        assertTrue(v101!! > v100!!)
        assertTrue(v120!! > v101)
        assertNull(AppUpdater.parseSemVer("v1.2.3-rc1", allowSuffix = false))
        assertEquals(
            AppUpdater.SemVer(1, 2, 3),
            AppUpdater.parseSemVer("1.2.3-debug", allowSuffix = true)
        )
    }

    @Test
    fun selectsHighestPublishedStableReleaseWithApkAsset() {
        val json = """
            [
              {
                "tag_name": "v1.3.0",
                "draft": true,
                "prerelease": false,
                "body": "Draft release",
                "assets": [
                  {
                    "name": "udemy-tv-v1.3.0.apk",
                    "size": 650000,
                    "browser_download_url": "https://github.com/rakeshbade/udemy-tv/releases/download/v1.3.0/udemy-tv-v1.3.0.apk"
                  }
                ]
              },
              {
                "tag_name": "v1.2.0",
                "draft": false,
                "prerelease": true,
                "body": "Beta",
                "assets": [
                  {
                    "name": "udemy-tv.apk",
                    "size": 640000,
                    "browser_download_url": "https://github.com/rakeshbade/udemy-tv/releases/download/v1.2.0/udemy-tv.apk"
                  }
                ]
              },
              {
                "tag_name": "v1.0.1",
                "draft": false,
                "prerelease": false,
                "body": "Fixes\n\u2022 \"Menu\" toggles",
                "assets": [
                  {
                    "name": "checksums.txt",
                    "size": 128,
                    "browser_download_url": "https://github.com/rakeshbade/udemy-tv/releases/download/v1.0.1/checksums.txt"
                  },
                  {
                    "name": "udemy-tv.apk",
                    "size": 636000,
                    "browser_download_url": "https://github.com/rakeshbade/udemy-tv/releases/download/v1.0.1/udemy-tv.apk"
                  },
                  {
                    "name": "udemy-tv-v1.0.1.apk",
                    "size": 636000,
                    "browser_download_url": "https://github.com/rakeshbade/udemy-tv/releases/download/v1.0.1/udemy-tv-v1.0.1.apk"
                  }
                ]
              },
              {
                "tag_name": "v1.0.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {
                    "name": "udemy-tv.apk",
                    "size": 630000,
                    "browser_download_url": "https://github.com/rakeshbade/udemy-tv/releases/download/v1.0.0/udemy-tv.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val selected = AppUpdater.selectLatestRelease(json)
        assertNotNull(selected)
        assertEquals("v1.0.1", selected!!.tagName)
        assertEquals("1.0.1", selected.versionName)
        assertEquals("udemy-tv-v1.0.1.apk", selected.apkName)
        assertEquals(636000L, selected.apkSizeBytes)
        assertTrue(selected.releaseNotes.contains("\"Menu\" toggles"))
    }

    @Test
    fun evaluatesUpdateAvailableAndUpToDateStates() {
        val json = """
            [
              {
                "tag_name": "v1.0.1",
                "draft": false,
                "prerelease": false,
                "body": "Update notes",
                "assets": [
                  {
                    "name": "udemy-tv.apk",
                    "size": 650000,
                    "browser_download_url": "https://github.com/rakeshbade/udemy-tv/releases/download/v1.0.1/udemy-tv.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val available = AppUpdater.evaluateUpdate("1.0.0", json)
        assertTrue(available is AppUpdater.CheckResult.UpdateAvailable)
        assertEquals("1.0.1", (available as AppUpdater.CheckResult.UpdateAvailable).release.versionName)

        val same = AppUpdater.evaluateUpdate("1.0.1", json)
        assertTrue(same is AppUpdater.CheckResult.UpToDate)
        assertEquals("1.0.1", (same as AppUpdater.CheckResult.UpToDate).latestVersion)

        val newerLocal = AppUpdater.evaluateUpdate("1.1.0", json)
        assertTrue(newerLocal is AppUpdater.CheckResult.UpToDate)

        val empty = AppUpdater.evaluateUpdate("1.0.0", "[]")
        assertTrue(empty is AppUpdater.CheckResult.UpToDate)
        assertNull((empty as AppUpdater.CheckResult.UpToDate).latestVersion)
    }

    @Test
    fun validatesApkZipHeader() {
        assertTrue(AppUpdater.isValidApkHeader(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertFalse(AppUpdater.isValidApkHeader("<html>404</html>".toByteArray()))
        assertFalse(AppUpdater.isValidApkHeader(byteArrayOf(0x50, 0x4B)))
    }
}
