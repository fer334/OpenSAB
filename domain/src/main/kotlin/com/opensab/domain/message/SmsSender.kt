package com.opensab.domain.message

/** Implemented by `AndroidSmsSender` (`:app`). */
interface SmsSender {

    /**
     * `true` only once the telephony layer confirmed the send; `false` on any failure (no SMS
     * capability, permission denied, failure broadcast, timeout).
     */
    suspend fun send(recipientNumber: String, text: String): Boolean

    /**
     * Calls [tryCommit] once just before dispatch and skips the send if it returns false.
     * Implementations that prepare the send separately must override this overload to place
     * the decision after preparation and before the irreversible platform call.
     * Calls [onDispatchRejected] only when the platform definitively rejects a committed send
     * synchronously. An uncertain outcome (such as a timeout or broadcast failure) leaves
     * the commitment in place.
     */
    suspend fun send(
        recipientNumber: String,
        text: String,
        tryCommit: () -> Boolean,
        onDispatchRejected: () -> Unit,
    ): Boolean = tryCommit() && send(recipientNumber, text)
}
