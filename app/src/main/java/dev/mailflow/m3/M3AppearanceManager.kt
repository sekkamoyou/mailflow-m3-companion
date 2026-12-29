package dev.mailflow.m3

import android.content.Context

// Owned by the signed-in mailbox, not by a settings screen or a process-global registry.
internal fun Mailbox.appearanceForSession(context: Context): M3AppearanceController {
    val origin = (api as? HttpMailApi)?.origin ?: if (api.demo) "demo" else "unknown"
    val identity = M3AppearanceIdentity(origin, user.id)
    appearanceController?.let {
        if (it.identity == identity) return it
        it.close()
    }
    return M3AppearanceController(
        identity = identity,
        api = api,
        scope = scope,
        store = if (identity.persistent && !api.demo) M3AppearancePrefsStore.from(context)
            else M3AppearanceMemoryStore(),
        serverPrefs = { prefs },
        ownerValid = { identity.userId.isNotBlank() && user.id == identity.userId },
        onSaved = ::reloadPrefs
    ).also { appearanceController = it }
}
