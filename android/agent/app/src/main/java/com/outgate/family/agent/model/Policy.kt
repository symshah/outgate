package com.outgate.family.agent.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Kotlin model that mirrors protocol/policy.schema.json (OutGate Family "policy" message).
 *
 * The Android agent parses exactly this shape. Classroom: keys are the stable fields the
 * protocol and the Windows hub both use; `policy_version` is monotonic and carried from day
 * one so a stale agent can reject an older policy during sync.
 */
@Serializable
data class Policy(
    @SerialName("t") val t: String = "policy",
    @SerialName("id") val id: String,
    @SerialName("ts") val ts: String,
    @SerialName("policy_version") val policyVersion: Int,
    @SerialName("child_id") val childId: String,
    @SerialName("mode") val mode: Mode,
    @SerialName("safe") val safe: SafeSettings,
    @SerialName("apps") val apps: Map<String, AppState>,
    @SerialName("time") val time: TimeRules,
    @SerialName("new_app_default") val newAppDefault: NewAppDefault,
    @SerialName("paused") val paused: Boolean = false,
)

@Serializable
enum class Mode {
    @SerialName("full") FULL,
    @SerialName("lite") LITE,
}

@Serializable
enum class AppState {
    @SerialName("allowed") ALLOWED,
    @SerialName("offline") OFFLINE,
    @SerialName("blocked") BLOCKED,
}

@Serializable
enum class NewAppDefault {
    @SerialName("ask") ASK,
    @SerialName("block") BLOCK,
    @SerialName("allow") ALLOW,
}

@Serializable
data class SafeSettings(
    @SerialName("dns_blocklists") val dnsBlocklists: List<String> = emptyList(),
    @SerialName("safe_search") val safeSearch: Boolean = false,
    @SerialName("block_doh_dot") val blockDohDot: Boolean = false,
    @SerialName("youtube_restricted") val youtubeRestricted: Boolean = false,
)

@Serializable
data class TimeRules(
    @SerialName("windows") val windows: List<TimeWindow> = emptyList(),
    @SerialName("daily_minutes") val dailyMinutes: Int = 0,
    @SerialName("per_app_minutes") val perAppMinutes: Map<String, Int> = emptyMap(),
)

@Serializable
data class TimeWindow(
    @SerialName("days") val days: List<Int>,
    @SerialName("start") val start: String,
    @SerialName("end") val end: String,
)