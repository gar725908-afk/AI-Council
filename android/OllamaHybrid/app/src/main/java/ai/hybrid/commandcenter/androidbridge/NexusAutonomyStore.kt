package ai.hybrid.commandcenter.androidbridge

import android.content.Context

/**
 * Legacy preference storage retained for migration compatibility only.
 * It no longer gates NEXUS tool execution; Android permissions and OS-owned
 * consent screens remain authoritative.
 */
class NexusAutonomyStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    fun isEnabled(): Boolean = preferences.getBoolean(KEY_ENABLED, false)

    fun setEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "nexus_autonomy"
        const val KEY_ENABLED = "persistent_owner_trust_enabled"
    }
}
