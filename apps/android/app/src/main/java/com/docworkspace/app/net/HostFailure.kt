package com.docworkspace.app.net

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/** A same-host pinned-certificate change the person explicitly chose to trust. */
data class PinnedCertificateChange(
    val hostId: String,
    val previousFingerprint: String,
    val nextFingerprint: String,
)

/** What actually went wrong between this phone and the PC. */
enum class FailureKind {
    NOT_PAIRED,
    REVOKED,
    OFFLINE,
    REFUSED,
    TIMEOUT,
    TLS,
    SERVER,
    CONTRACT,
    ACCESS,
    INTERRUPTED,
    UNKNOWN,
}

/**
 * A failure phrased for the person holding the phone. The UI shows [title],
 * [detail] and [action] verbatim, so they must never contain exception class
 * names or stack traces. The technical cause stays attached as the cause for
 * development builds.
 */
class HostFailure(
    val kind: FailureKind,
    val title: String,
    val detail: String,
    val action: String,
    val canRetry: Boolean,
    val needsPairing: Boolean = false,
    val certificateChange: PinnedCertificateChange? = null,
) : Exception("$title — $detail") {

    /** Nothing in this app deletes drafts to satisfy a failed read. */
    val draftsSafe: Boolean get() = true

    companion object {
        fun from(error: Throwable): HostFailure {
            if (error is HostFailure) return error

            if (error is ApiContractException) {
                return HostFailure(
                    kind = FailureKind.CONTRACT,
                    title = "The PC replied in a format this app cannot read",
                    detail = "The PC answered ${error.path} with ${error.found}. " +
                        "That means the two DocWorkspace apps are not the same version — " +
                        "the network itself is working.",
                    action = "Install the same build on both the PC and this phone, then try again.",
                    canRetry = false,
                )
            }

            if (error is ApiException) {
                val byStatus: HostFailure? = when (error.code) {
                    // The host answers 401 both for a token it never issued and
                    // for one it revoked. Only the body tells them apart, and the
                    // second one needs different words: the person was removed on
                    // the PC, they did not type something wrong.
                    401 -> if (error.body.contains("DEVICE_REVOKED", ignoreCase = true)) {
                        HostFailure(
                            kind = FailureKind.REVOKED,
                            title = "Access was revoked on the PC",
                            detail = "This device was removed from the PC's paired list, so the " +
                                "PC refused the request. Your drafts are still on this phone.",
                            action = "Pair again from Settings, or re-add the device on the PC.",
                            canRetry = false,
                            needsPairing = true,
                        )
                    } else {
                        HostFailure(
                            kind = FailureKind.NOT_PAIRED,
                            title = "This phone is no longer paired",
                            detail = "The PC rejected the credential saved on this phone. " +
                                "Nothing was read, and nothing on the PC was changed.",
                            action = "Pair again from Settings to reconnect.",
                            canRetry = false,
                            needsPairing = true,
                        )
                    }
                    403 -> when {
                        error.body.contains("PATH_NOT_ALLOWED", ignoreCase = true) -> HostFailure(
                            kind = FailureKind.ACCESS,
                            title = "That item is unavailable",
                            detail = "The PC says this file or folder is unavailable or outside the approved share.",
                            action = "Refresh the folder. If it is still shown, sync again before changing it.",
                            canRetry = true,
                        )
                        error.body.contains("RESOURCE_UNAVAILABLE", ignoreCase = true) -> HostFailure(
                            kind = FailureKind.ACCESS,
                            title = "That share is unavailable",
                            detail = "Windows paused sharing, or this phone no longer has access to that share.",
                            action = "Check the share on the PC, then try again.",
                            canRetry = true,
                        )
                        error.body.contains("READ_ONLY", ignoreCase = true) -> HostFailure(
                            kind = FailureKind.ACCESS,
                            title = "This share is view only",
                            detail = "You can open these files, but the PC does not allow changes in this share.",
                            action = "Change the share access on the PC, or choose a share you can edit.",
                            canRetry = false,
                        )
                        else -> HostFailure(
                            kind = FailureKind.REVOKED,
                            title = "Access was revoked on the PC",
                            detail = "This device was removed from the PC's paired list, so the PC " +
                                "refused the request. Your drafts are still on this phone.",
                            action = "Pair again from Settings, or re-add the device on the PC.",
                            canRetry = false,
                            needsPairing = true,
                        )
                    }
                    404 -> HostFailure(
                        kind = FailureKind.ACCESS,
                        title = "That item is no longer on the PC",
                        detail = "The PC could not find the requested file or folder. It may have " +
                            "been moved, renamed or removed since this list was loaded.",
                        action = "Refresh the folder to load the current contents.",
                        canRetry = true,
                    )
                    429 -> HostFailure(
                        kind = FailureKind.SERVER,
                        title = "The PC is refusing new attempts",
                        detail = "Too many failed attempts were made recently, so the PC is " +
                            "temporarily blocking new ones.",
                        action = "Wait five minutes, then try again.",
                        canRetry = true,
                    )
                    else -> null
                }
                if (byStatus != null) return byStatus
                if (error.code >= 500) {
                    return HostFailure(
                        kind = FailureKind.SERVER,
                        title = "The PC app hit a problem",
                        detail = "The PC answered, but it could not complete the request " +
                            "(error ${error.code}). Nothing was changed on either device.",
                        action = "Try again. If it keeps happening, restart the app on the PC.",
                        canRetry = true,
                    )
                }
                return HostFailure(
                    kind = FailureKind.ACCESS,
                    title = "The PC refused the request",
                    detail = "The PC answered with error ${error.code}, so this action was not " +
                        "carried out.",
                    action = "Try again, or choose another folder.",
                    canRetry = true,
                )
            }

            return when (error) {
                is UnknownHostException, is NoRouteToHostException -> HostFailure(
                    kind = FailureKind.OFFLINE,
                    title = "This phone cannot find the PC",
                    detail = "The PC's address is not reachable from this network. The PC may be " +
                        "off, asleep, or on a different Wi-Fi network.",
                    action = "Wake the PC, then try again. If you are away from home, use the private-network address for the PC.",
                    canRetry = true,
                )
                is ConnectException -> HostFailure(
                    kind = FailureKind.REFUSED,
                    title = "The PC is not accepting connections",
                    detail = "The address is right but nothing is listening on that port. The " +
                        "DocWorkspace app on the PC is probably closed, or Windows Firewall is " +
                        "blocking the connection.",
                    action = "Open DocWorkspace on the PC, allow it on Private networks, then retry.",
                    canRetry = true,
                )
                is SocketTimeoutException -> HostFailure(
                    kind = FailureKind.TIMEOUT,
                    title = "The PC did not answer in time",
                    detail = "The request was sent but no reply arrived. The PC may be busy, " +
                        "asleep, or the Wi-Fi connection may be weak.",
                    action = "Try again. If it repeats, move closer to the router or restart the PC app.",
                    canRetry = true,
                )
                is SSLException -> {
                    // A handshake can fail for three different reasons, and they
                    // need different advice: a changed certificate, a rejected
                    // certificate, or no shared protocol version.
                    val chain = generateSequence<Throwable>(error) { it.cause }.toList()
                    val certError = chain.filterIsInstance<CertificateException>().firstOrNull()
                    val certText = certError?.message.orEmpty()
                    when {
                        certText.contains("fingerprint", ignoreCase = true) -> HostFailure(
                            kind = FailureKind.TLS,
                            title = "This phone is paired with a different PC certificate",
                            detail = "The PC presented a certificate that does not match the one " +
                                "saved on this phone, so the connection was refused and nothing " +
                                "was sent. This happens when DocWorkspace is reinstalled, reset, " +
                                "or run from a second copy on the PC.",
                            action = "On the PC, open Devices → Pair a phone, then scan the new code.",
                            canRetry = false,
                            needsPairing = true,
                        )
                        certError != null -> HostFailure(
                            kind = FailureKind.TLS,
                            title = "Android rejected the PC's certificate",
                            detail = "The certificate itself was refused — usually because this " +
                                "phone's date or time is wrong. Nothing was sent.",
                            action = "Set the phone's date and time to automatic, then try again.",
                            canRetry = true,
                        )
                        else -> HostFailure(
                            kind = FailureKind.TLS,
                            title = "No secure connection could be made",
                            detail = "The encrypted handshake failed before anything was sent. " +
                                "This usually means the two apps are different builds, or this " +
                                "phone's Android version is older than the PC app expects.",
                            action = "Install the newest DocWorkspace on both devices, then try again.",
                            canRetry = true,
                        )
                    }
                }
                is InterruptedIOException -> HostFailure(
                    kind = FailureKind.INTERRUPTED,
                    title = "The connection was interrupted",
                    detail = "The transfer or request stopped before the PC finished answering. " +
                        "Your drafts and previously downloaded copies are untouched.",
                    action = "Try again when the connection is stable.",
                    canRetry = true,
                )
                is IOException -> HostFailure(
                    kind = FailureKind.INTERRUPTED,
                    title = "The connection dropped",
                    detail = "The phone lost its connection to the PC while the request was in " +
                        "flight. Your drafts are still saved on this phone.",
                    action = "Try again when the connection is stable.",
                    canRetry = true,
                )
                else -> HostFailure(
                    kind = FailureKind.UNKNOWN,
                    title = "Something went wrong talking to the PC",
                    detail = error.message?.takeIf { it.isNotBlank() && !it.contains("java.") }
                        ?: "The request could not be completed.",
                    action = "Try again. If it keeps happening, restart both apps.",
                    canRetry = true,
                )
            }
        }
    }
}
