package com.hiresmic.xposed

/**
 * Self-check helper. When LSPosed loads this module into com.hiresmic,
 * XposedEntry hooks [isActive] to return true.
 */
object ModuleStatus {
    fun isActive(): Boolean = false
}
