package com.opensab.app.debug.lab

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

enum class LabOverlayStep(val timeoutMs: Long) {
    OIL_WARNING(30_000),
    DISMISS_WARNING(20_000),
    START_ENGINE(30_000),
    HOLD_RIGHT(20_000),
    REQUEST_AGAIN(20_000)
}

enum class LabStepResult { DONE, SKIPPED, TIMED_OUT }

data class LabOverlayResume(val previousRunId: String, val step: LabOverlayStep)

/** Owns the current prompt, its decision and its timeout. Each answer applies to one prompt. */
class LabOverlayGuide {
    private data class Prompt(val step: LabOverlayStep, val answer: CompletableDeferred<LabStepResult>)

    private val prompt = AtomicReference<Prompt?>(null)
    private val current = MutableStateFlow<LabOverlayStep?>(null)
    val step = current.asStateFlow()

    fun answer(step: LabOverlayStep, result: LabStepResult) {
        require(result != LabStepResult.TIMED_OUT)
        prompt.get()?.takeIf { it.step == step }?.answer?.complete(result)
    }

    suspend fun run(
        first: LabOverlayStep = LabOverlayStep.OIL_WARNING,
        measure: suspend (LabOverlayStep, suspend () -> LabStepResult) -> Unit
    ) {
        for (next in LabOverlayStep.entries.drop(first.ordinal)) {
            val pending = Prompt(next, CompletableDeferred())
            check(prompt.compareAndSet(null, pending))
            current.value = next
            try {
                measure(next) {
                    val result = withTimeoutOrNull(next.timeoutMs) { pending.answer.await() } ?: LabStepResult.TIMED_OUT
                    current.value = null
                    result
                }
            } finally {
                prompt.compareAndSet(pending, null)
                current.value = null
            }
        }
    }
}
