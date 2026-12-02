package com.hiresmic.xposed

import android.annotation.SuppressLint
import android.util.Log
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loads libhires_xposed_hook.so (which has ZERO non-system DT_NEEDED libs) from the HiResMic
 * module APK and passes the absolute path of libshadowhook.so for runtime dlopen().
 * Also provides the JNI callback [readSessionTokenHex] so native AAudio/OpenSL hooks
 * authenticate every virtual mic socket connection with the fresh per-session token.
 */
object NativeAudioHookBridge {

    private const val TAG = "HiResMic-NativeBridge"
    private val initialized = AtomicBoolean(false)

    private fun logInfo(msg: String) {
        Log.i(TAG, msg)
        XposedBridge.log("$TAG: $msg")
    }

    private fun logError(msg: String) {
        Log.e(TAG, msg)
        XposedBridge.log("$TAG: $msg")
    }

    /**
     * Called from native [NativeSocketClient] via JNI before each socket connection attempt.
     */
    @JvmStatic
    fun readSessionTokenHex(): String {
        return XposedEntry.readSessionTokenHex()
    }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    fun init(moduleApkPath: String?) {
        if (!initialized.compareAndSet(false, true)) return
        if (moduleApkPath.isNullOrBlank()) {
            logError("Missing moduleApkPath; native hooks skipped")
            return
        }

        try {
            val hookLibPath = loadModuleLibrary(moduleApkPath, "hires_xposed_hook")
            val shadowhookPath = resolveModuleLibraryPath(moduleApkPath, "shadowhook")
            logInfo("Loaded $hookLibPath; initializing ShadowHook from $shadowhookPath")

            val mask = nativeInitHooks(shadowhookPath)
            if (mask >= 0) {
                val aaudioOk = (mask and (1 shl 0)) != 0
                val openslOk = (mask and (1 shl 1)) != 0
                logInfo("Native hooks active (AAudio=$aaudioOk, OpenSLES=$openslOk)")
            } else {
                logError("nativeInitHooks returned error code ${-mask}")
            }
        } catch (t: Throwable) {
            logError("Failed to initialize native hooks: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun resolveModuleLibraryPath(moduleApkPath: String, libName: String): String {
        val fileName = "lib$libName.so"
        val apkFile = File(moduleApkPath)
        val extractedArm64 = apkFile.parentFile?.let { File(it, "lib/arm64/$fileName") }
        if (extractedArm64 != null && extractedArm64.exists()) {
            return extractedArm64.absolutePath
        }
        val extractedArm64v8a = apkFile.parentFile?.let { File(it, "lib/arm64-v8a/$fileName") }
        if (extractedArm64v8a != null && extractedArm64v8a.exists()) {
            return extractedArm64v8a.absolutePath
        }
        return "$moduleApkPath!/lib/arm64-v8a/$fileName"
    }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private fun loadModuleLibrary(moduleApkPath: String, libName: String): String {
        val fileName = "lib$libName.so"
        val apkFile = File(moduleApkPath)
        val extractedArm64 = apkFile.parentFile?.let { File(it, "lib/arm64/$fileName") }
        val extractedArm64v8a = apkFile.parentFile?.let { File(it, "lib/arm64-v8a/$fileName") }

        val candidatePaths = buildList {
            if (extractedArm64 != null && extractedArm64.exists()) add(extractedArm64.absolutePath)
            if (extractedArm64v8a != null && extractedArm64v8a.exists()) add(extractedArm64v8a.absolutePath)
            add("$moduleApkPath!/lib/arm64-v8a/$fileName")
        }

        var lastErr: Throwable? = null
        for (path in candidatePaths) {
            try {
                System.load(path)
                return path
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        throw lastErr ?: UnsatisfiedLinkError("Could not load $fileName from $moduleApkPath")
    }

    @JvmStatic
    private external fun nativeInitHooks(shadowhookPath: String): Int
}
