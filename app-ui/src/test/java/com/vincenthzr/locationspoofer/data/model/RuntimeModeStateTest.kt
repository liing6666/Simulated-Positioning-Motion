package com.vincenthzr.locationspoofer.data.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeModeStateTest {
    @Test
    fun frameworkBindsBeforeRootCheckCompletes() {
        val initial = AppState()
        val bound = initial.copy(isLSPosedActive = true).synchronizeRuntimeMode()
        // Root has not been detected yet, so the initial fallback is rootless.
        assertTrue(bound.isNoRootMode)

        val initialized = bound.copy(
            isInitializing = false,
            hasRootAccess = true
        ).synchronizeRuntimeMode()

        assertTrue(initialized.isLSPosedActive)
        assertFalse(initialized.isNoRootMode)
        assertFalse(initialized.showModeGuide)
    }

    @Test
    fun frameworkBindsAfterRootCheckCompletes() {
        val initialized = AppState(
            isInitializing = false,
            hasRootAccess = true,
            isMockLocationAllowed = false
        ).synchronizeRuntimeMode()
        assertTrue(initialized.showModeGuide)

        val bound = initialized.copy(isLSPosedActive = true).synchronizeRuntimeMode()

        assertFalse(bound.isNoRootMode)
        assertFalse(bound.showModeGuide)
        // Root entry must not depend on the unrelated mock-location permission.
        assertFalse(bound.isNoRootPermissionReady)
    }

    @Test
    fun resumeRefreshRepairsStaleRootlessFlag() {
        val stale = AppState(
            isInitializing = false,
            hasRootAccess = true,
            isLSPosedActive = true,
            isNoRootMode = true,
            isMockLocationAllowed = false
        )

        val refreshed = stale.synchronizeRuntimeMode()

        assertFalse(refreshed.isNoRootMode)
        assertFalse(refreshed.showModeGuide)
    }

    @Test
    fun explicitRootlessPreferenceIsPreservedAfterBinding() {
        val state = AppState(
            hasRootAccess = true,
            isLSPosedActive = true,
            runModePreference = RunModePreference.NO_ROOT
        ).synchronizeRuntimeMode()

        assertTrue(state.isNoRootMode)
    }

    @Test
    fun manualRootEntryOverridesRootlessPreference() {
        val state = AppState(
            hasRootAccess = true,
            isLSPosedActive = true,
            runModePreference = RunModePreference.NO_ROOT,
            isNoRootMode = true
        ).copy(
            runModePreference = RunModePreference.ROOT,
            isGuideBypassed = false
        ).synchronizeRuntimeMode()

        assertFalse(state.isNoRootMode)
        assertFalse(state.showModeGuide)
    }

    @Test
    fun rootWithoutModuleRemainsOnGuide() {
        val state = AppState(
            hasRootAccess = true,
            runModePreference = RunModePreference.ROOT,
            isLSPosedActive = false
        ).synchronizeRuntimeMode()

        assertTrue(state.showModeGuide)
    }
}
