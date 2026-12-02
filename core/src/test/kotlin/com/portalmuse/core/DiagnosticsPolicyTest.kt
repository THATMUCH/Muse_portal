package com.portalmuse.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsPolicyTest {
    @Test
    fun anErrorOpensThePanelOnlyWhenTheSettingIsOn() {
        assertTrue(DiagnosticsPolicy.revealsPanel(DiagLevel.ERROR, enabled = true))
        assertFalse(DiagnosticsPolicy.revealsPanel(DiagLevel.ERROR, enabled = false))
    }

    @Test
    fun anInfoLineNeverOpensThePanel() {
        assertFalse(DiagnosticsPolicy.revealsPanel(DiagLevel.INFO, enabled = true))
        assertFalse(DiagnosticsPolicy.revealsPanel(DiagLevel.INFO, enabled = false))
    }
}
