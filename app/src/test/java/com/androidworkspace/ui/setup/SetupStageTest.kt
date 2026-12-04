package com.androidworkspace.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for SetupStage transitions and ordering.
 */
class SetupStageTest {

    @Test
    fun testSetupStageValuesAndSequence() {
        val stages = SetupStage.values()
        assertEquals(5, stages.size)
        assertEquals(SetupStage.ENGINE_DOWNLOAD, stages[0])
        assertEquals(SetupStage.AUTH_LOGIN, stages[1])
        assertEquals(SetupStage.ALPINE_SETUP, stages[2])
        assertEquals(SetupStage.BATTERY_OPTIMIZATION, stages[3])
        assertEquals(SetupStage.COMPLETED, stages[4])
    }

    @Test
    fun testSetupStageNames() {
        assertEquals("ENGINE_DOWNLOAD", SetupStage.ENGINE_DOWNLOAD.name)
        assertEquals("AUTH_LOGIN", SetupStage.AUTH_LOGIN.name)
        assertEquals("ALPINE_SETUP", SetupStage.ALPINE_SETUP.name)
        assertEquals("BATTERY_OPTIMIZATION", SetupStage.BATTERY_OPTIMIZATION.name)
        assertEquals("COMPLETED", SetupStage.COMPLETED.name)
    }

    @Test
    fun testBatteryOptimizationStageIsStepFour() {
        val stepNumber = SetupStage.BATTERY_OPTIMIZATION.ordinal + 1
        assertEquals(4, stepNumber)
        assertEquals(0, SetupStage.ENGINE_DOWNLOAD.ordinal)
        assertEquals(1, SetupStage.AUTH_LOGIN.ordinal)
        assertEquals(2, SetupStage.ALPINE_SETUP.ordinal)
        assertEquals(3, SetupStage.BATTERY_OPTIMIZATION.ordinal)
        assertEquals(4, SetupStage.COMPLETED.ordinal)
    }

    @Test
    fun testSetupStageValueOf() {
        assertEquals(SetupStage.ENGINE_DOWNLOAD, SetupStage.valueOf("ENGINE_DOWNLOAD"))
        assertEquals(SetupStage.AUTH_LOGIN, SetupStage.valueOf("AUTH_LOGIN"))
        assertEquals(SetupStage.ALPINE_SETUP, SetupStage.valueOf("ALPINE_SETUP"))
        assertEquals(SetupStage.BATTERY_OPTIMIZATION, SetupStage.valueOf("BATTERY_OPTIMIZATION"))
        assertEquals(SetupStage.COMPLETED, SetupStage.valueOf("COMPLETED"))
    }
}
