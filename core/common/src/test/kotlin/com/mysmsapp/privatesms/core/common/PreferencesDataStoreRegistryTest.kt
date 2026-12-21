package com.mysmsapp.privatesms.core.common

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

class PreferencesDataStoreRegistryTest {
    @TempDir
    lateinit var tempDir: File

    private fun mockContextWithFilesDir(filesDir: File): Context {
        val context = mockk<Context>()
        every { context.applicationContext } returns context
        every { context.filesDir } returns filesDir
        return context
    }

    @Test
    fun `returns same DataStore for distinct Context wrappers sharing canonical filesDir and prefsName`() {
        val nestedDir = File(tempDir, "nested").apply { mkdirs() }
        val nonCanonicalDir = File(nestedDir, "..")
        val contextA = mockContextWithFilesDir(tempDir)
        val contextB = mockContextWithFilesDir(nonCanonicalDir)

        val storeA = PreferencesDataStoreRegistry.getOrCreate(contextA, "shared_prefs")
        val storeB = PreferencesDataStoreRegistry.getOrCreate(contextB, "shared_prefs")

        assertSame(storeA, storeB)
    }

    @Test
    fun `returns distinct DataStores for different prefsName values in same filesDir`() {
        val context = mockContextWithFilesDir(tempDir)

        val themeStore = PreferencesDataStoreRegistry.getOrCreate(context, "mysms_theme_prefs")
        val onboardingStore = PreferencesDataStoreRegistry.getOrCreate(context, "mysms_onboarding_prefs")

        assertNotSame(themeStore, onboardingStore)
    }

    @Test
    fun `falls back to absolutePath when canonicalPath throws IOException`() {
        val fallbackDir =
            object : File(tempDir, "canonical_failure") {
                override fun getCanonicalPath(): String = throw IOException("canonicalization unavailable")
            }
        val contextA = mockContextWithFilesDir(fallbackDir)
        val contextB = mockContextWithFilesDir(fallbackDir)

        val storeA = PreferencesDataStoreRegistry.getOrCreate(contextA, "fallback_prefs")
        val storeB = PreferencesDataStoreRegistry.getOrCreate(contextB, "fallback_prefs")

        assertSame(storeA, storeB)
    }
}
