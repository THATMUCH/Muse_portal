package com.portalmuse.core

/** When the diagnostics panel may open by itself. It covers the home screen, so it is off unless asked for. */
object DiagnosticsPolicy {
    fun revealsPanel(level: DiagLevel, enabled: Boolean): Boolean = enabled && level == DiagLevel.ERROR
}
