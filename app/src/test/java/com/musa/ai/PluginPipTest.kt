package com.musa.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure logic in PluginCards.kt and LiveWindowPip.kt.
 * No Android framework types are touched, so these run on the JVM.
 * Place at app/src/test/java/com/musa/ai/PluginPipTest.kt
 */
class PluginPipTest {

    // --------------------------------------------------------------
    // Catalog sanity
    // --------------------------------------------------------------

    @Test
    fun catalogHasEightUniquePlugins() {
        assertEquals(8, BUILT_IN_PLUGINS.size)
        assertEquals(8, BUILT_IN_PLUGINS.map { it.id }.toSet().size)
        assertEquals(
            setOf(
                "terminal", "files", "browser", "phone_control",
                "memory", "scheduler", "share", "voice",
            ),
            BUILT_IN_PLUGINS.map { it.id }.toSet(),
        )
    }

    @Test
    fun unavailablePluginsAreNeverEnabledByDefault() {
        BUILT_IN_PLUGINS.filter { !it.available }.forEach { plugin ->
            assertFalse("${plugin.id} must default to off", plugin.enabled)
        }
        // Honest availability as of CI #212.
        val unavailable = BUILT_IN_PLUGINS.filter { !it.available }.map { it.id }.toSet()
        assertEquals(setOf("terminal", "browser", "voice"), unavailable)
    }

    // --------------------------------------------------------------
    // filterPlugins / search
    // --------------------------------------------------------------

    @Test
    fun blankQueryReturnsEverything() {
        assertEquals(BUILT_IN_PLUGINS, filterPlugins(BUILT_IN_PLUGINS, query = "  "))
    }

    @Test
    fun searchMatchesArabicTitle() {
        val result = filterPlugins(BUILT_IN_PLUGINS, query = "ذاكرة")
        assertEquals(listOf("memory"), result.map { it.id })
    }

    @Test
    fun searchNormalisesArabicSpellingVariants() {
        // ة/ه and إ/ا variants must still match.
        assertEquals(
            listOf("memory"),
            filterPlugins(BUILT_IN_PLUGINS, query = "ذاكره").map { it.id },
        )
        assertEquals(
            listOf("share"),
            filterPlugins(BUILT_IN_PLUGINS, query = "المشاركه").map { it.id },
        )
    }

    @Test
    fun searchMatchesIdAndDescription() {
        assertEquals(
            listOf("phone_control"),
            filterPlugins(BUILT_IN_PLUGINS, query = "phone_control").map { it.id },
        )
        assertTrue(
            filterPlugins(BUILT_IN_PLUGINS, query = "إتاحة")
                .map { it.id }
                .contains("phone_control"),
        )
    }

    @Test
    fun searchWithNoMatchReturnsEmpty() {
        assertTrue(filterPlugins(BUILT_IN_PLUGINS, query = "zzz-no-such-plugin").isEmpty())
    }

    @Test
    fun filterByCategory() {
        val result = filterPlugins(BUILT_IN_PLUGINS, category = PluginCategory.COMMUNICATION)
        assertEquals(setOf("share", "voice"), result.map { it.id }.toSet())
    }

    @Test
    fun filterByTier() {
        val result = filterPlugins(
            BUILT_IN_PLUGINS,
            tier = PluginApprovalTier.ASK_EVERY_TIME,
        )
        assertEquals(
            setOf("terminal", "phone_control", "share"),
            result.map { it.id }.toSet(),
        )
    }

    @Test
    fun filterOnlyEnabled() {
        val result = filterPlugins(BUILT_IN_PLUGINS, onlyEnabled = true)
        assertTrue(result.isNotEmpty())
        assertTrue(result.all { it.enabled })
        assertEquals(enabledPluginIds(BUILT_IN_PLUGINS), result.map { it.id }.toSet())
    }

    @Test
    fun filtersCombine() {
        val result = filterPlugins(
            BUILT_IN_PLUGINS,
            query = "هاتف",
            category = PluginCategory.DEVICE,
            tier = PluginApprovalTier.ASK_EVERY_TIME,
        )
        assertEquals(listOf("phone_control"), result.map { it.id })
    }

    // --------------------------------------------------------------
    // togglePlugin / enabled ids
    // --------------------------------------------------------------

    @Test
    fun toggleAvailablePluginOnAndOff() {
        val on = togglePlugin(BUILT_IN_PLUGINS, "phone_control", enabled = true)
        assertTrue(on.first { it.id == "phone_control" }.enabled)
        // Other plugins are untouched.
        assertEquals(
            BUILT_IN_PLUGINS.filter { it.id != "phone_control" },
            on.filter { it.id != "phone_control" },
        )
        val off = togglePlugin(on, "phone_control", enabled = false)
        assertFalse(off.first { it.id == "phone_control" }.enabled)
    }

    @Test
    fun toggleRefusesToEnableUnavailablePlugin() {
        listOf("terminal", "browser", "voice").forEach { id ->
            val result = togglePlugin(BUILT_IN_PLUGINS, id, enabled = true)
            assertFalse("$id must stay off", result.first { it.id == id }.enabled)
        }
    }

    @Test
    fun toggleUnknownIdLeavesListUnchanged() {
        assertEquals(
            BUILT_IN_PLUGINS,
            togglePlugin(BUILT_IN_PLUGINS, "no_such_plugin", enabled = true),
        )
    }

    @Test
    fun applyEnabledIdsNullKeepsDefaults() {
        val result = applyEnabledPluginIds(BUILT_IN_PLUGINS, null)
        assertEquals(enabledPluginIds(BUILT_IN_PLUGINS), enabledPluginIds(result))
    }

    @Test
    fun applyEnabledIdsUsesSavedSetAndIgnoresUnavailable() {
        val result = applyEnabledPluginIds(
            BUILT_IN_PLUGINS,
            setOf("scheduler", "terminal", "ghost"),
        )
        assertEquals(setOf("scheduler"), enabledPluginIds(result))
    }

    @Test
    fun applyEnabledIdsEmptySetDisablesAll() {
        val result = applyEnabledPluginIds(BUILT_IN_PLUGINS, emptySet())
        assertTrue(enabledPluginIds(result).isEmpty())
        assertTrue(result.none { it.enabled })
    }

    // --------------------------------------------------------------
    // PiP aspect-ratio clamp
    // --------------------------------------------------------------

    @Test
    fun clampKeepsNormalPortraitRatio() {
        val aspect = clampPipAspect(1080, 2400)
        assertEquals(0.45, aspect.ratio, 0.001)
        assertEquals(PipAspect(9, 20), aspect)
    }

    @Test
    fun clampKeepsNormalLandscapeRatio() {
        val aspect = clampPipAspect(1920, 1080)
        assertEquals(16.0 / 9.0, aspect.ratio, 0.002)
    }

    @Test
    fun clampLimitsTooTallFrame() {
        val aspect = clampPipAspect(100, 2000)
        assertEquals(PIP_MIN_ASPECT_RATIO, aspect.ratio, 0.002)
        assertTrue(aspect.ratio >= PIP_MIN_ASPECT_RATIO - 0.001)
    }

    @Test
    fun clampLimitsTooWideFrame() {
        val aspect = clampPipAspect(4000, 100)
        assertEquals(PIP_MAX_ASPECT_RATIO, aspect.ratio, 0.002)
        assertTrue(aspect.ratio <= PIP_MAX_ASPECT_RATIO + 0.001)
    }

    @Test
    fun clampInvalidSizeFallsBackToPortraitDefault() {
        assertEquals(PipAspect(9, 16), clampPipAspect(0, 0))
        assertEquals(PipAspect(9, 16), clampPipAspect(-720, 1280))
        assertEquals(PipAspect(9, 16), clampPipAspect(720, 0))
    }

    @Test
    fun clampRatioHandlesNaNAndInfinity() {
        assertEquals(PIP_DEFAULT_ASPECT_RATIO, clampPipAspectRatio(Double.NaN), 0.0)
        assertEquals(
            PIP_DEFAULT_ASPECT_RATIO,
            clampPipAspectRatio(Double.POSITIVE_INFINITY),
            0.0,
        )
        assertEquals(PIP_DEFAULT_ASPECT_RATIO, clampPipAspectRatio(0.0), 0.0)
        assertEquals(PIP_DEFAULT_ASPECT_RATIO, clampPipAspectRatio(-1.0), 0.0)
    }

    @Test
    fun clampRatioPassesThroughInRangeValues() {
        assertEquals(1.0, clampPipAspectRatio(1.0), 0.0)
        assertEquals(0.5, clampPipAspectRatio(0.5), 0.0)
        assertEquals(PIP_MIN_ASPECT_RATIO, clampPipAspectRatio(0.1), 0.0)
        assertEquals(PIP_MAX_ASPECT_RATIO, clampPipAspectRatio(10.0), 0.0)
    }
}
