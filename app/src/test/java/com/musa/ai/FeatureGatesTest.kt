package com.musa.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureGatesTest {
    @Test fun idsUniqueAndGatesInRange() {
        assertEquals(FEATURE_GATES.size, FEATURE_GATES.map { it.id }.toSet().size)
        assertTrue(FEATURE_GATES.all { it.gate in 0..4 })
        assertTrue(FEATURE_GATES.all { it.evidence.isNotBlank() })
    }
    @Test fun unavailableNeverVisible() {
        assertTrue(visibleFeatureGates().none { it.state == FeatureGateState.UNAVAILABLE })
        assertTrue(visibleFeatureGates().any { it.id == "linux_terminal" })
        assertTrue(visibleFeatureGates().any { it.id == "voice" })
    }
    @Test fun pluginsAvailabilityMatchesGates() {
        val byId = FEATURE_GATES.associateBy { it.id }
        assertEquals(FeatureGateState.UNAVAILABLE, byId["in_app_browser"]!!.state)
        assertTrue(BUILT_IN_PLUGINS.first { it.id == "terminal" }.available)
        assertTrue(BUILT_IN_PLUGINS.first { it.id == "voice" }.available)
        assertTrue(!BUILT_IN_PLUGINS.first { it.id == "browser" }.available)
    }
}
