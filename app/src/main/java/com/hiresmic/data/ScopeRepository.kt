package com.hiresmic.data

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import com.hiresmic.core.ipc.VirtualMicProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

data class TargetAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val requestsMicPermission: Boolean,
    val enabled: Boolean
)

data class RootOperationResult(
    val success: Boolean,
    val message: String,
    val exitCode: Int = 0,
    val stderr: String = ""
)

private data class ShellExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false
)

/**
 * Manages target-app scope primarily via LSPosed XSharedPreferences (`xposedsharedprefs=true`)
 * with optional root (`su`) mirror to /data/local/tmp/hires_mic_scope.txt for legacy/debug fallback.
 * Also persists the ephemeral per-session IPC auth token inside XSharedPreferences.
 */
class ScopeRepository(private val context: Context) {

    private val validPackageRegex = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    @Suppress("DEPRECATION")
    private fun openScopePrefs() = try {
        context.getSharedPreferences(VirtualMicProtocol.SCOPE_PREFS_NAME, Context.MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        context.getSharedPreferences(VirtualMicProtocol.SCOPE_PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isValidPackageName(pkg: String): Boolean = validPackageRegex.matches(pkg)

    fun saveSessionToken(tokenHex: String) {
        val prefs = openScopePrefs()
        val editor = prefs.edit()
        if (tokenHex.isEmpty()) {
            editor.remove(VirtualMicProtocol.SESSION_TOKEN_PREF_KEY)
        } else {
            editor.putString(VirtualMicProtocol.SESSION_TOKEN_PREF_KEY, tokenHex)
        }
        editor.commit()
    }

    fun getEnabledPackagesSync(): Set<String> {
        val prefs = openScopePrefs()
        return prefs.getStringSet(VirtualMicProtocol.SCOPE_PREFS_KEY, emptySet())
            .orEmpty()
            .map { it.trim() }
            .filter { validPackageRegex.matches(it) }
            .toSet()
    }

    /**
     * Resolves the set of allowed Linux UIDs for @hires_mic_pcm peer-credential checks:
     * always includes HiResMic's own UID plus the UID of every enabled target package.
     */
    fun getAllowedUids(): Set<Int> {
        val uids = LinkedHashSet<Int>()
        uids.add(Process.myUid())
        val pm = context.packageManager
        for (pkg in getEnabledPackagesSync()) {
            runCatching { pm.getPackageUid(pkg, 0) }
                .getOrNull()
                ?.let { uids.add(it) }
        }
        return uids
    }

    suspend fun checkRootAvailable(): Boolean = withContext(Dispatchers.IO) {
        val res = runSuCommand("id")
        res.exitCode == 0 && res.stdout.contains("uid=0")
    }

    suspend fun readEnabledPackages(): Set<String> = withContext(Dispatchers.IO) {
        // 1) Primary source: LSPosed XSharedPreferences (works without root)
        val prefs = openScopePrefs()
        if (prefs.contains(VirtualMicProtocol.SCOPE_PREFS_KEY)) {
            return@withContext prefs.getStringSet(VirtualMicProtocol.SCOPE_PREFS_KEY, emptySet())
                .orEmpty()
                .map { it.trim() }
                .filter { validPackageRegex.matches(it) }
                .toSet()
        }

        // 2) Fallback: migrate existing /data/local/tmp/hires_mic_scope.txt if present
        val directFile = File(VirtualMicProtocol.SCOPE_FILE_PATH)
        val raw = if (directFile.exists() && directFile.canRead()) {
            runCatching { directFile.readText() }.getOrNull()
        } else {
            val quotedPath = shellSingleQuote(VirtualMicProtocol.SCOPE_FILE_PATH)
            val res = runSuCommand("test -f $quotedPath && cat -- $quotedPath")
            if (res.exitCode == 0) res.stdout else null
        }.orEmpty()

        val migrated = raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && validPackageRegex.matches(it) }
            .toSet()

        if (migrated.isNotEmpty()) {
            prefs.edit()
                .putStringSet(VirtualMicProtocol.SCOPE_PREFS_KEY, migrated)
                .commit()
        }
        migrated
    }

    suspend fun loadInstalledApps(enabledPackages: Set<String>): List<TargetAppInfo> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            val selfPkg = context.packageName

            packages.mapNotNull { pkgInfo ->
                val pkg = pkgInfo.packageName ?: return@mapNotNull null
                if (pkg == selfPkg) return@mapNotNull null
                val appInfo = pkgInfo.applicationInfo ?: return@mapNotNull null

                val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
                    .getOrDefault(pkg)
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                val requestsMic = pkgInfo.requestedPermissions
                    ?.contains(Manifest.permission.RECORD_AUDIO) == true

                TargetAppInfo(
                    packageName = pkg,
                    label = label,
                    isSystemApp = isSystem,
                    requestsMicPermission = requestsMic,
                    enabled = pkg in enabledPackages
                )
            }.sortedWith(
                compareByDescending<TargetAppInfo> { it.enabled }
                    .thenByDescending { it.requestsMicPermission }
                    .thenBy { it.label.lowercase() }
            )
        }

    suspend fun saveEnabledPackages(packages: Set<String>): RootOperationResult =
        withContext(Dispatchers.IO) {
            val invalid = packages.map { it.trim() }.filter { it.isNotEmpty() && !validPackageRegex.matches(it) }
            if (invalid.isNotEmpty()) {
                return@withContext RootOperationResult(
                    success = false,
                    message = "Rejected invalid package identifier: ${invalid.first()}",
                    exitCode = -2
                )
            }

            val sanitized = packages
                .map { it.trim() }
                .filter { it.isNotEmpty() && validPackageRegex.matches(it) }
                .sorted()

            // 1) Primary storage: LSPosed XSharedPreferences (xposedsharedprefs=true)
            val savedToPrefs = openScopePrefs()
                .edit()
                .putStringSet(VirtualMicProtocol.SCOPE_PREFS_KEY, sanitized.toSet())
                .commit()

            if (!savedToPrefs) {
                return@withContext RootOperationResult(
                    success = false,
                    message = "Failed to commit LSPosed scope preferences",
                    exitCode = -3
                )
            }

            // 2) Optional best-effort fallback mirror for debug/legacy setups (never blocks save)
            val mirrorRes = mirrorScopeFileViaRoot(sanitized)
            if (mirrorRes.exitCode == 0) {
                RootOperationResult(
                    success = true,
                    message = "Saved ${sanitized.size} target app(s) to LSPosed preferences (+ fallback mirror)",
                    exitCode = 0
                )
            } else {
                RootOperationResult(
                    success = true,
                    message = "Saved ${sanitized.size} target app(s) to LSPosed preferences",
                    exitCode = 0,
                    stderr = mirrorRes.stderr
                )
            }
        }

    private fun mirrorScopeFileViaRoot(sanitizedPackages: List<String>): ShellExecResult {
        val payload = buildString {
            appendLine("# HiResMic per-app virtual microphone scope (fallback mirror)")
            sanitizedPackages.forEach { appendLine(it) }
        }
        val quotedScope = shellSingleQuote(VirtualMicProtocol.SCOPE_FILE_PATH)
        val quotedTmp = shellSingleQuote("${VirtualMicProtocol.SCOPE_FILE_PATH}.tmp")

        val script = buildString {
            appendLine("set -e")
            appendLine("cat << 'EOF_HIRES_SCOPE' > $quotedTmp")
            append(payload)
            appendLine("EOF_HIRES_SCOPE")
            appendLine("chmod 0644 -- $quotedTmp")
            appendLine("if command -v chcon >/dev/null 2>&1; then chcon u:object_r:shell_data_file:s0 -- $quotedTmp 2>/dev/null; fi")
            appendLine("mv -f -- $quotedTmp $quotedScope")
            appendLine("chmod 0644 -- $quotedScope")
        }
        return runSuScript(script)
    }

    suspend fun forceStopPackage(packageName: String): RootOperationResult =
        withContext(Dispatchers.IO) {
            val trimmed = packageName.trim()
            if (!validPackageRegex.matches(trimmed)) {
                return@withContext RootOperationResult(
                    success = false,
                    message = "Rejected invalid package name",
                    exitCode = -2
                )
            }
            val quotedPkg = shellSingleQuote(trimmed)
            val res = runSuCommand("am force-stop $quotedPkg")
            if (res.exitCode == 0) {
                RootOperationResult(
                    success = true,
                    message = "Force-stopped $trimmed. Reopen it to apply hooks.",
                    exitCode = 0
                )
            } else {
                val errDetail = when {
                    res.timedOut -> "root command timed out"
                    res.stderr.isNotBlank() -> res.stderr.trim()
                    else -> "exit=${res.exitCode}"
                }
                RootOperationResult(
                    success = false,
                    message = "Failed to force-stop $trimmed ($errDetail)",
                    exitCode = res.exitCode,
                    stderr = res.stderr
                )
            }
        }

    private fun shellSingleQuote(arg: String): String {
        return "'" + arg.replace("'", "'\"'\"'") + "'"
    }

    private fun runSuCommand(command: String): ShellExecResult {
        return execWithTimeout(listOf("su", "-c", command), stdinPayload = null)
    }

    private fun runSuScript(script: String): ShellExecResult {
        return execWithTimeout(listOf("su"), stdinPayload = "$script\nexit\n")
    }

    /**
     * Executes a shell process with concurrent stdout/stderr draining so a hung `su` prompt
     * or full pipe buffer never deadlocks past [SU_TIMEOUT_SECONDS].
     */
    private fun execWithTimeout(argv: List<String>, stdinPayload: String?): ShellExecResult {
        return try {
            val proc = ProcessBuilder(argv).start()

            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()

            val outThread = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().use { r -> stdoutBuf.append(r.readText()) }
                }
            }.apply { isDaemon = true; start() }

            val errThread = Thread {
                runCatching {
                    proc.errorStream.bufferedReader().use { r -> stderrBuf.append(r.readText()) }
                }
            }.apply { isDaemon = true; start() }

            if (stdinPayload != null) {
                runCatching {
                    proc.outputStream.bufferedWriter().use { writer ->
                        writer.write(stdinPayload)
                        writer.flush()
                    }
                }
            } else {
                runCatching { proc.outputStream.close() }
            }

            val finished = proc.waitFor(SU_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                outThread.join(300L)
                errThread.join(300L)
                return ShellExecResult(
                    exitCode = -1,
                    stdout = stdoutBuf.toString(),
                    stderr = stderrBuf.toString().ifBlank { "Timed out after ${SU_TIMEOUT_SECONDS}s" },
                    timedOut = true
                )
            }

            outThread.join(500L)
            errThread.join(500L)
            ShellExecResult(
                exitCode = proc.exitValue(),
                stdout = stdoutBuf.toString(),
                stderr = stderrBuf.toString(),
                timedOut = false
            )
        } catch (t: Throwable) {
            ShellExecResult(
                exitCode = -1,
                stdout = "",
                stderr = t.message ?: t.javaClass.simpleName
            )
        }
    }

    companion object {
        private const val SU_TIMEOUT_SECONDS = 5L
    }
}
