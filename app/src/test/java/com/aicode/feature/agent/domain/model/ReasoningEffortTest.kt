package com.aicode.feature.agent.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ReasoningEffortTest {

    @Test
    fun fromValues_parsesSupportedLevels() {
        assertEquals(
            listOf(
                ReasoningEffort.NONE, ReasoningEffort.MINIMAL, ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH, ReasoningEffort.MAX,
                ReasoningEffort.ULTRA, ReasoningEffort.PERSISTENT
            ),
            ReasoningEffort.fromValues(listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra", "persistent"))
        )
    }

    @Test
    fun fromValues_keepsValuesOrder() {
        assertEquals(
            listOf(ReasoningEffort.MAX, ReasoningEffort.LOW),
            ReasoningEffort.fromValues(listOf("max", "low"))
        )
    }

    @Test
    fun fromValues_filtersUnknown() {
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH),
            ReasoningEffort.fromValues(listOf("low", "unknown", "high"))
        )
    }

    @Test
    fun fromValues_empty() {
        assertEquals(emptyList<ReasoningEffort>(), ReasoningEffort.fromValues(emptyList()))
    }
}