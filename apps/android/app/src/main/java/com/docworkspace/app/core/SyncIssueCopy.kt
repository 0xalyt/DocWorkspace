package com.docworkspace.app.core

/** User-facing rendering of stored sync failure details. */
object SyncIssueCopy {
    private const val LEGACY_ACCESS_DETAIL = "this resource is paused or not granted to this device"
    private const val ACCESS_DETAIL = "Windows paused sharing, or this phone no longer has access"

    /**
     * Home is not a log stream. Stored details may come from an older host or
     * a low-level failure path, so translate the known ones into the same plain
     * meaning while preserving unfamiliar details for diagnosis.
     */
    fun userDetail(detail: String?): String {
        val raw = detail?.trim().orEmpty()
        if (raw.isEmpty()) {
            return "This change is saved here, but the PC has not confirmed it yet."
        }
        val copy = when {
            raw.equals(LEGACY_ACCESS_DETAIL, ignoreCase = true) ||
                raw.equals(ACCESS_DETAIL, ignoreCase = true) ->
                "Windows paused sharing, or this phone no longer has access"
            raw.startsWith("automatic retries stopped") ->
                "Automatic retries stopped. Tap Retry when you are ready"
            raw.startsWith("your PC was not reachable") ->
                "Your PC was not reachable when this was last tried"
            raw.contains("saved bytes are unavailable") ->
                "The saved bytes are missing on this phone, so retrying cannot recreate them"
            raw == "the edit was sent but the PC's result could not be read" ->
                "The edit may have reached the PC, but its result could not be confirmed"
            else -> raw.replaceFirstChar { it.uppercase() }
        }
        return if (copy.endsWith('.') || copy.endsWith('!') || copy.endsWith('?')) copy else "$copy."
    }
}
