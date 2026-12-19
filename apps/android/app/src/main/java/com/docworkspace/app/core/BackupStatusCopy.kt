package com.docworkspace.app.core

/** Host backup facts after transport parsing; contains no absolute PC paths. */
data class BackupFacts(
    val enabled: Boolean,
    val configured: Boolean,
    val running: Boolean,
    val nextDueAt: Long?,
    val lastSuccessAt: Long,
    val lastErrorAt: Long,
    val documents: Long,
    val versions: Long,
)

data class BackupPresentation(
    val title: String,
    val detail: String,
    val tone: Tone,
)

/** Plain-English backup assurance for the phone; the PC remains the authority that performs and stores backups. */
object BackupStatusCopy {
    fun past(at: Long, now: Long): String {
        val minutes = ((now - at).coerceAtLeast(0)) / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes == 1L -> "1 minute ago"
            minutes < 60 -> "$minutes minutes ago"
            minutes < 120 -> "about 1 hour ago"
            minutes < 48 * 60 -> "about ${minutes / 60} hours ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }

    fun future(at: Long, now: Long): String {
        val minutes = ((at - now).coerceAtLeast(0)) / 60_000
        return when {
            minutes < 1 -> "in less than a minute"
            minutes == 1L -> "in 1 minute"
            minutes < 60 -> "in $minutes minutes"
            minutes < 120 -> "in about 1 hour"
            minutes < 48 * 60 -> "in about ${minutes / 60} hours"
            else -> "in ${minutes / (24 * 60)} days"
        }
    }

    fun present(facts: BackupFacts, now: Long): BackupPresentation = when {
        !facts.configured -> BackupPresentation(
            "Backups are not set up",
            "Set up automatic backups on the PC. Version history still protects changed files.",
            Tone.WARNING,
        )
        facts.running -> BackupPresentation(
            "Backup running now",
            "The PC is copying and verifying the workspace.",
            Tone.INFO,
        )
        !facts.enabled -> {
            val evidence = if (facts.lastSuccessAt > 0) {
                "The latest verified backup is still kept."
            } else {
                "No verified backup has completed yet."
            }
            val failure = if (facts.lastErrorAt > facts.lastSuccessAt) " The last attempt failed." else ""
            BackupPresentation(
                "Backups are paused",
                "$evidence$failure Resume them when this workspace should protect itself.",
                Tone.WARNING,
            )
        }
        facts.lastErrorAt > facts.lastSuccessAt -> {
            val retry = facts.nextDueAt?.takeIf { it > now }?.let { " The PC will try again ${future(it, now)}." }.orEmpty()
            val kept = if (facts.lastSuccessAt > 0) {
                "The latest verified backup is still kept."
            } else {
                "No verified backup has completed yet."
            }
            BackupPresentation(
                "Last backup failed",
                "$kept$retry Open Settings on the PC if this continues.",
                Tone.WARNING,
            )
        }
        facts.lastSuccessAt > 0 -> BackupPresentation(
            "Latest backup verified",
            "${count(facts.documents, "document", "documents")} and ${count(facts.versions, "revision", "revisions")} · ${past(facts.lastSuccessAt, now)}",
            Tone.SUCCESS,
        )
        facts.enabled -> BackupPresentation(
            "Backups are on",
            "The first backup has not finished yet.",
            Tone.INFO,
        )
        else -> BackupPresentation(
            "Backups are paused",
            "Resume them in Settings on the PC when this workspace should protect itself.",
            Tone.WARNING,
        )
    }

    private fun count(value: Long, singular: String, plural: String): String =
        if (value == 1L) "1 $singular" else "${CountFormat.grouped(value)} $plural"
}
