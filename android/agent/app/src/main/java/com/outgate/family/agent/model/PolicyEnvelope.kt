package com.outgate.family.agent.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The on-device policy file is this envelope — a WHOLE document the hub (or a debug import)
 * replaces atomically, never merges (Claude consult #5). `policyVersion` is strictly
 * monotonic; the repository rejects any version <= the current one. `signature` is reserved
 * for the Phase-3.2 hub sync (SPKI-pinned).
 */
@Serializable
data class PolicyEnvelope(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("policy_version") val policyVersion: Long,
    @SerialName("issued_at") val issuedAt: String,
    @SerialName("policy") val policy: Policy,
    @SerialName("signature") val signature: String? = null,
)