package dev.mailflow.m3

import org.json.JSONObject

// Fixed-result message actions reuse the pinned result box (and its Regenerate button) once a
// saved result exists. Reply and direct-instruction actions keep their Run button because the
// user may edit the instruction before asking again.
internal fun m3AssistantKeepsRunButton(kind: String, hasResult: Boolean): Boolean =
    !hasResult || kind == "action" || kind == "reply"

// M3 web has no extra instruction field for Write draft / Improve / Shorten / Fix grammar.
// The Android writing sheet exposes one, so append it to the system prompt when present rather
// than silently dropping what the user typed. The original payload is left untouched.
internal fun JSONObject.withComposeInstruction(instruction: String): JSONObject {
    val extra = instruction.trim()
    if (extra.isEmpty()) return this
    val copy = JSONObject(toString())
    val messages = copy.optJSONArray("messages") ?: return copy
    val first = messages.optJSONObject(0) ?: return copy
    if (first.str("role") != "system") return copy
    val base = first.str("content")
    first.put("content", if (base.isBlank()) extra else "$base\n\nAdditional instruction from the user: $extra")
    return copy
}
