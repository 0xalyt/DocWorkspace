package com.docworkspace.app.data

import kotlinx.coroutines.sync.Mutex

/**
 * Process-wide ordering point for draft bytes and sync reconciliation. The
 * foreground repository and WorkManager often construct separate objects in
 * the same process; an instance mutex would let them delete or rebase a draft
 * halfway through each other's write.
 */
object DraftJournalLock {
    val mutex = Mutex()
}
