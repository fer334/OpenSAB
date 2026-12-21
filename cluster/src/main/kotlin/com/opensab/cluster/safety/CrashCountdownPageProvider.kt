package com.opensab.cluster.safety

import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.redrawOn
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.flow.Flow

/**
 * Highest-priority interrupt page displayed during an active crash countdown.
 *
 * **Any** handlebar press cancels the countdown immediately so a conscious rider wearing gloves
 * cannot accidentally fail to abort a false alarm. Respects the `LIVE_SCREEN` wire invariant
 * (`contentIconId = IC_NONE` whenever `contentTextLine2` is non-empty).
 */
class CrashCountdownPageProvider(
    private val controller: CrashAlertController,
    private val headerLabel: String = "SOS",
    private val cancelPromptLabel: String = "Crash? Cancel",
    private val sosSentLabel: String = "SOS Sent",
    private val sosFailedLabel: String = "SOS Failed",
) : PageProvider {

    override val name: String = "CrashCountdownPage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    override val invalidations: Flow<Unit> = redrawOn(controller.state)

    override fun render(requestId: Int): ProjectionFrame.LiveScreen {
        val current = controller.state.value
        val sending = current is CrashAlertState.SosSending
        val (line1, line2) = when (current) {
            is CrashAlertState.Countdown -> cancelPromptLabel to "${current.secondsRemaining}s"
            CrashAlertState.SosSending -> "Sending SOS" to ""
            is CrashAlertState.SosSent -> sosSentLabel to if (current.isSimulation) "Test" else "OK"
            CrashAlertState.SosFailed -> sosFailedLabel to ""
            CrashAlertState.Idle -> cancelPromptLabel to ""
        }

        return ProjectionFrame.LiveScreen(
            requestId = requestId,
            headerBgColorId = ColorId.NEGATIVE,
            headerText = headerLabel,
            headerTextColorId = ColorId.PURE_WHITE,
            bodyBgColorId = ColorId.NEGATIVE,
            leftActionIconId = if (sending) IconId.IC_NONE else IconId.LIVE_ARROW_LEFT,
            leftActionIconTintColorId = if (sending) null else ColorId.PURE_BLACK,
            leftActionContentIconId = if (sending) null else IconId.LIVE_CANCEL_ONE_BUTTON,
            leftActionContentIconTintColorId = if (sending) null else ColorId.PURE_WHITE,
            leftActionBgColorId = if (sending) null else ColorId.GREY_DARK,
            rightActionIconId = IconId.IC_NONE,
            rightActionIconTintColorId = null,
            rightActionContentIconId = null,
            rightActionContentIconTintColorId = null,
            rightActionBgColorId = null,
            contentBgColorId = ColorId.GREY_DARK,
            contentIconId = IconId.IC_NONE,
            contentIconTintColorId = null,
            contentTextLine1 = line1,
            contentTextColorIdLine1 = ColorId.PURE_WHITE,
            contentTextLine2 = line2,
            contentTextColorIdLine2 = if (line2.isNotEmpty()) ColorId.PURE_WHITE else null,
        )
    }

    override fun mirror(): MirrorPage {
        val frame = render(MIRROR_REQUEST_ID)
        return mirrorPageOf(
            pageName = name,
            frame = frame,
            actions = if (frame.leftActionIconId == IconId.IC_NONE) emptyList() else listOf(
                MirrorAction(
                    token = MirrorActionToken.DISMISS,
                    functionId = FunctionId.SELECT,
                    slot = MirrorSlot.PRIMARY,
                    aliases = setOf(
                        FunctionId.BACK, FunctionId.PREVIOUS, FunctionId.NEXT, FunctionId.MENU,
                        FunctionId.VOLUME_UP, FunctionId.VOLUME_DOWN, FunctionId.VOLUME_MUTE,
                    ),
                ),
            ),
        )
    }

    override fun onInput(functionId: FunctionId): NavigationAction =
        if (controller.cancel(playCue = false)) NavigationAction.Pop else NavigationAction.None
}
