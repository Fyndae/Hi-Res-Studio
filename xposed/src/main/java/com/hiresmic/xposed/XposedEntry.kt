package com.hiresmic.xposed

import android.util.Log
import com.hiresmic.core.ipc.VirtualMicProtocol
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

/**
 * LSPosed module entry point.
 *
 * - In com.hiresmic: hooks [ModuleStatus.isActive] to return true for UI verification.
 * - In target apps: reads enablement and per-session IPC auth token primarily via LSPosed
 *   XSharedPreferences (`xposedsharedprefs=true`, with reload()), falling back to
 *   /data/local/tmp/hires_mic_scope.txt only if XSharedPreferences is unreadable, then installs
 *   Java android.media.AudioRecord hooks and native ShadowHook AAudio / OpenSL ES hooks.
 */
class XposedEntry : IXposedHookZygoteInit, IXposedHookLoadPackage {

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        moduleApkPath = startupParam.modulePath
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName ?: return

        if (pkg == SELF_PACKAGE) {
            hookSelfStatus(lpparam)
            return
        }

        val scopeDecision = checkPackageScope(pkg)
        if (!scopeDecision.enabled) {
            Log.i(TAG, "Skipping $pkg (${scopeDecision.reason})")
            XposedBridge.log("$TAG: Skipping $pkg (${scopeDecision.reason})")
            return
        }

        Log.i(TAG, "Enabling Virtual Microphone hooks for $pkg (${scopeDecision.reason})")
        XposedBridge.log("$TAG: Enabling Virtual Microphone hooks for $pkg (${scopeDecision.reason})")

        // 1) Java AudioRecord.read(...) hooks
        AudioRecordHook.install(lpparam.classLoader)

        // 2) Native AAudio & OpenSL ES hooks via ShadowHook
        NativeAudioHookBridge.init(moduleApkPath)
    }

    private fun hookSelfStatus(lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                ModuleStatus::class.java.name,
                lpparam.classLoader,
                "isActive",
                XC_MethodReplacement.returnConstant(true)
            )
            XposedBridge.log("$TAG: Self-check hook installed")
        }.onFailure { err ->
            XposedBridge.log("$TAG: Failed to install self-check hook: ${err.message}")
        }
    }

    private data class ScopeDecision(val enabled: Boolean, val reason: String)

    private fun checkPackageScope(packageName: String): ScopeDecision {
        // 1) Primary source: LSPosed New XSharedPreferences (works under Android 14/15 SELinux without root)
        var xPrefsError: String? = null
        val xPrefsDecision = try {
            val xPrefs = XSharedPreferences(SELF_PACKAGE, VirtualMicProtocol.SCOPE_PREFS_NAME)
            xPrefs.reload()
            if (xPrefs.file.canRead()) {
                if (xPrefs.contains(VirtualMicProtocol.SCOPE_PREFS_KEY)) {
                    val enabledSet = xPrefs.getStringSet(VirtualMicProtocol.SCOPE_PREFS_KEY, emptySet()).orEmpty()
                    if (packageName in enabledSet) {
                        ScopeDecision(true, "matched XSharedPreferences")
                    } else {
                        ScopeDecision(false, "not enabled in XSharedPreferences")
                    }
                } else {
                    xPrefsError = "XSharedPreferences readable but '${VirtualMicProtocol.SCOPE_PREFS_KEY}' not saved yet"
                    null
                }
            } else {
                xPrefsError = "XSharedPreferences file unreadable (${xPrefs.file.absolutePath})"
                null
            }
        } catch (t: Throwable) {
            xPrefsError = "XSharedPreferences read error: ${t.javaClass.simpleName}: ${t.message}"
            null
        }

        if (xPrefsDecision != null) {
            return xPrefsDecision
        }

        if (xPrefsError != null) {
            Log.w(TAG, "Scope lookup warning for $packageName: $xPrefsError")
            XposedBridge.log("$TAG: Scope lookup warning for $packageName: $xPrefsError")
        }

        // 2) Legacy / debug fallback: /data/local/tmp/hires_mic_scope.txt
        val file = File(VirtualMicProtocol.SCOPE_FILE_PATH)
        val fileLines = runCatching {
            if (file.exists() && file.canRead()) {
                file.readLines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .toSet()
            } else {
                null
            }
        }.getOrNull()

        if (fileLines != null) {
            return if (packageName in fileLines) {
                ScopeDecision(true, "matched fallback ${VirtualMicProtocol.SCOPE_FILE_PATH}")
            } else {
                ScopeDecision(false, "not listed in fallback ${VirtualMicProtocol.SCOPE_FILE_PATH}")
            }
        }

        // 3) Neither XSharedPreferences nor fallback file was readable:
        //    LSPosed ONLY injects this module into apps explicitly enabled in LSPosed Manager scope.
        XposedBridge.log("$TAG: Both XSharedPreferences and fallback file unavailable for $packageName; honoring LSPosed Manager scope")
        return ScopeDecision(true, "LSPosed Manager scope fallback (prefs unavailable)")
    }

    companion object {
        private const val TAG = "HiResMic-Xposed"
        private const val SELF_PACKAGE = "com.hiresmic"

        @Volatile
        private var moduleApkPath: String? = null

        @Volatile
        private var cachedTokenPrefs: XSharedPreferences? = null

        /**
         * Reads the latest 64-char hex per-session IPC auth token from LSPosed XSharedPreferences.
         * LSPosed exposes XSharedPreferences strictly to scoped hooked processes.
         */
        fun readSessionTokenHex(): String {
            return runCatching {
                val prefs = cachedTokenPrefs ?: XSharedPreferences(
                    SELF_PACKAGE,
                    VirtualMicProtocol.SCOPE_PREFS_NAME
                ).also { cachedTokenPrefs = it }
                prefs.reload()
                if (!prefs.file.canRead()) return ""
                prefs.getString(VirtualMicProtocol.SESSION_TOKEN_PREF_KEY, "").orEmpty()
            }.getOrDefault("")
        }

        fun readSessionToken(): ByteArray? {
            return VirtualMicProtocol.decodeHexToken(readSessionTokenHex())
        }
    }
}
