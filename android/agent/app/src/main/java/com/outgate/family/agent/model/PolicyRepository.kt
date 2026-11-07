package com.outgate.family.agent.model

import android.content.Context
import android.util.Log
import androidx.core.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Owns the policy on disk + in memory (Claude consult #5 design).
 *
 * - Single whole document, replaced atomically (`AtomicFile` = temp+rename). Never merged.
 * - Monotonic `policyVersion`: `apply()` rejects any version <= current.
 * - Published to a `StateFlow<Policy>` that enforcement (VPN UID drop, limit checker, app
 *   watcher) observes; NO enforcement code reads the file itself.
 * - The file lives in `noBackupFilesDir` (child can't reach without root; Auto Backup cannot
 *   restore an old policy over a newer one).
 * - Load failure chain: disk file -> bundled restrictive default. The default is NEVER
 *   "allow all"; unknown apps fall back to Blocked (system apps stay allowed, enforced in
 *   StateResolver). No YouTube test block in the default.
 * - `signature` is reserved for 3.2; when the hub sync lands it just calls [apply].
 */
object PolicyRepository {

    private const val TAG = "PolicyRepo"
    private const val SCHEMA_VERSION = 1
    private const val FILE_NAME = "policy.json"

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    private val _policy = MutableStateFlow(bundledRestrictiveDefault())
    val policy: StateFlow<Policy> = _policy

    private var file: File? = null
    private var appContextRef: Context? = null

    @Volatile private var latestVersion: Long = 0

    /** App context kept for services that need system access from the policy layer. */
    fun appContext(): Context? = appContextRef

    /** Call once at app start. */
    fun init(context: Context) {
        appContextRef = context.applicationContext
        val f = File(context.noBackupFilesDir, FILE_NAME)
        file = f
        val envelope = loadEnvelopeFrom(f)
        if (envelope != null) {
            latestVersion = envelope.policyVersion
            _policy.value = envelope.policy
            Log.i(TAG, "policy loaded from disk: v${envelope.policyVersion} mode=${envelope.policy.mode}")
        } else {
            latestVersion = 1
            _policy.value = bundledRestrictiveDefault()
            Log.i(TAG, "no usable policy file; bundled restrictive default active")
        }
    }

    fun current(): Policy = _policy.value

    fun currentVersion(): Long = latestVersion

    /** Test-only seam (JVM tests): replace the in-memory policy without disk I/O. */
    fun _policyForTest(p: Policy) {
        _policy.value = p
        latestVersion = p.policyVersion.toLong()
    }

    /**
     * Whole-replace the policy. Returns true when accepted (schema ok + strictly newer).
     * A rejected envelope is ignored, not merged.
     */
    fun apply(envelope: PolicyEnvelope): Boolean {
        if (envelope.schemaVersion > SCHEMA_VERSION) {
            Log.w(TAG, "reject policy: schema ${envelope.schemaVersion} > $SCHEMA_VERSION")
            return false
        }
        if (envelope.policyVersion <= latestVersion) {
            Log.w(TAG, "reject policy: version ${envelope.policyVersion} <= $latestVersion")
            return false
        }
        val f = file ?: return false
        return try {
            val bytes = json.encodeToString(PolicyEnvelope.serializer(), envelope).toByteArray()
            val af = AtomicFile(f)
            var out: java.io.FileOutputStream? = null
            try {
                out = af.startWrite()
                out.write(bytes)
                af.finishWrite(out)
            } catch (e: Exception) {
                af.failWrite(out)
                throw e
            }
            latestVersion = envelope.policyVersion
            _policy.value = envelope.policy
            Log.i(TAG, "policy applied: v${envelope.policyVersion}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "policy write failed: $e", e)
            false
        }
    }

    private fun loadEnvelopeFrom(f: File): PolicyEnvelope? {
        if (!f.exists()) return null
        return try {
            val env = json.decodeFromString(PolicyEnvelope.serializer(), f.readText())
            if (env.schemaVersion > SCHEMA_VERSION) {
                Log.w(TAG, "policy file schema ${env.schemaVersion} unsupported")
                null
            } else env
        } catch (e: Exception) {
            Log.e(TAG, "policy file corrupt ($e); using bundled default", e)
            null
        }
    }

    /**
     * Bundled restrictive default — NEVER allow-all. Unknown apps fall back to Blocked;
     * system apps are allowed by StateResolver regardless. Deliberately has NO YouTube block.
     */
    private fun bundledRestrictiveDefault(): Policy = Policy(
        id = "00000000-0000-4000-8000-000000000000",
        ts = "2026-11-07T00:00:00Z",
        policyVersion = 1,
        childId = "c-device",
        mode = Mode.LITE,
        safe = SafeSettings(dnsBlocklists = listOf("family", "explicit-adult")),
        apps = emptyMap(), // unknown apps -> newAppDefault
        time = TimeRules(),
        newAppDefault = NewAppDefault.BLOCK,
    )
}