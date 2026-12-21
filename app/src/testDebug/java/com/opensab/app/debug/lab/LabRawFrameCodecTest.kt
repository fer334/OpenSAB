package com.opensab.app.debug.lab

import com.opensab.app.debug.lab.LabRawFrameCodec.LabIcon
import com.opensab.app.debug.lab.LabRawFrameCodec.LabText
import com.opensab.app.debug.lab.LabRawFrameCodec.SlotAction
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.FrameEncoder
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LabRawFrameCodecTest {

    @Test
    fun liveScreenMatchesFrameEncoderForInContractFrameWithBothActions() {
        val production = FrameEncoder.encodeLiveScreen(
            ProjectionFrame.LiveScreen(
                requestId = 42,
                headerBgColorId = ColorId.BLUE,
                headerText = "Header",
                headerTextColorId = ColorId.PURE_WHITE,
                bodyBgColorId = ColorId.GREEN_DARK,
                leftActionIconId = IconId.LIVE_ARROW_LEFT,
                leftActionIconTintColorId = ColorId.PURE_WHITE,
                leftActionContentIconId = IconId.fromId(3),
                leftActionContentIconTintColorId = ColorId.PURE_BLACK,
                leftActionBgColorId = ColorId.NEGATIVE,
                rightActionIconId = IconId.LIVE_ARROW_RIGHT,
                rightActionIconTintColorId = ColorId.PURE_WHITE,
                rightActionContentIconId = IconId.fromId(4),
                rightActionContentIconTintColorId = ColorId.PURE_BLACK,
                rightActionBgColorId = ColorId.POSITIVE,
                contentBgColorId = ColorId.PURPLE_LIGHT,
                contentIconId = IconId.fromId(10)!!,
                contentIconTintColorId = ColorId.PURE_WHITE,
                contentTextLine1 = "Line one",
                contentTextColorIdLine1 = ColorId.PURE_WHITE,
                contentTextLine2 = null,
                contentTextColorIdLine2 = null
            )
        )
        val lab = LabRawFrameCodec.encodeLiveScreen(
            requestId = 42,
            headerBg = ColorId.BLUE.id,
            header = LabText("Header", ColorId.PURE_WHITE.id),
            bodyBg = ColorId.GREEN_DARK.id,
            left = SlotAction(1, 0, 3, 1, ColorId.NEGATIVE.id),
            right = SlotAction(2, 0, 4, 1, ColorId.POSITIVE.id),
            contentBg = ColorId.PURPLE_LIGHT.id,
            contentIcon = LabIcon(10, 0),
            line1 = LabText("Line one", 0),
            line2 = null
        )
        assertArrayEquals(production, lab)
    }

    @Test
    fun liveScreenMatchesFrameEncoderWithoutActionsOrIcon() {
        val production = FrameEncoder.encodeLiveScreen(
            ProjectionFrame.LiveScreen(
                requestId = 7,
                headerBgColorId = ColorId.PURE_BLACK,
                headerText = null,
                headerTextColorId = null,
                bodyBgColorId = ColorId.PURE_BLACK,
                leftActionIconId = IconId.IC_NONE,
                leftActionIconTintColorId = null,
                leftActionContentIconId = null,
                leftActionContentIconTintColorId = null,
                leftActionBgColorId = null,
                rightActionIconId = IconId.IC_NONE,
                rightActionIconTintColorId = null,
                rightActionContentIconId = null,
                rightActionContentIconTintColorId = null,
                rightActionBgColorId = null,
                contentBgColorId = ColorId.GREY_DARK,
                contentIconId = IconId.IC_NONE,
                contentIconTintColorId = null,
                contentTextLine1 = "A",
                contentTextColorIdLine1 = ColorId.PURE_WHITE,
                contentTextLine2 = "B",
                contentTextColorIdLine2 = ColorId.NEGATIVE
            )
        )
        val lab = LabRawFrameCodec.encodeLiveScreen(
            requestId = 7, headerBg = 1, header = null, bodyBg = 1, left = null, right = null,
            contentBg = 18, contentIcon = null, line1 = LabText("A", 0), line2 = LabText("B", 2)
        )
        assertArrayEquals(production, lab)
    }

    @Test
    fun menuScreenMatchesFrameEncoder() {
        val production = FrameEncoder.encodeMenuScreen(
            ProjectionFrame.MenuScreen(
                requestId = 200,
                headerBgColorId = ColorId.BLUE,
                headerText = "Menu",
                headerTextColorId = ColorId.PURE_WHITE,
                bodyBgColorId = ColorId.GREEN_DARK,
                upActionIconId = IconId.MENU_ARROW_UP,
                upActionIconTintColorId = ColorId.PURE_WHITE,
                downActionIconId = IconId.IC_NONE,
                downActionIconTintColorId = null,
                leftActionIconId = IconId.MENU_ARROW_LEFT,
                leftActionIconTintColorId = ColorId.NEGATIVE,
                rightActionIconId = IconId.MENU_ARROW_RIGHT,
                rightActionIconTintColorId = ColorId.POSITIVE,
                contentIconId = IconId.IC_NONE,
                contentIconTintColorId = null,
                contentTextLine1 = "Weather",
                contentTextColorIdLine1 = ColorId.PURE_WHITE,
                contentTextLine2 = "Sunny",
                contentTextColorIdLine2 = ColorId.GREY_LIGHT
            )
        )
        val lab = LabRawFrameCodec.encodeMenuScreen(
            requestId = 200, headerBg = 11, header = LabText("Menu", 0), bodyBg = 6,
            up = LabIcon(3, 0), down = null, left = LabIcon(1, 2), right = LabIcon(2, 3),
            contentIcon = null, line1 = LabText("Weather", 0), line2 = LabText("Sunny", 16)
        )
        assertArrayEquals(production, lab)
    }

    @Test
    fun popUpMatchesFrameEncoderWithTwoButtonsAndZeroFilledInnerIcons() {
        val production = FrameEncoder.encodePopUp(
            ProjectionFrame.PopUp(
                requestId = 9,
                bgColorId = ColorId.PURE_BLACK,
                iconId = IconId.fromId(31)!!,
                iconTintColorId = ColorId.PURE_WHITE,
                text = "Incoming",
                textColorId = ColorId.PURE_WHITE,
                leftActionIconId = IconId.fromId(1)!!,
                leftActionIconTintColorId = ColorId.PURE_WHITE,
                leftActionBgColorId = ColorId.NEGATIVE,
                rightActionIconId = IconId.fromId(2)!!,
                rightActionIconTintColorId = ColorId.PURE_WHITE,
                rightActionBgColorId = ColorId.POSITIVE
            )
        )
        val lab = LabRawFrameCodec.encodePopUp(
            requestId = 9, bg = 1, icon = LabIcon(31, 0), text = LabText("Incoming", 0),
            left = SlotAction(1, 0, 0, 0, 2), right = SlotAction(2, 0, 0, 0, 3)
        )
        assertArrayEquals(production, lab)
    }

    @Test
    fun popUpMatchesFrameEncoderWithoutButtons() {
        val production = FrameEncoder.encodePopUp(
            ProjectionFrame.PopUp(
                requestId = 255, bgColorId = ColorId.PURE_BLACK, iconId = IconId.IC_NONE,
                iconTintColorId = null, text = "Text only", textColorId = ColorId.PURE_WHITE
            )
        )
        val lab = LabRawFrameCodec.encodePopUp(
            requestId = 255, bg = 1, icon = null, text = LabText("Text only", 0), left = null, right = null
        )
        assertArrayEquals(production, lab)
    }

    @Test
    fun dismissModalMatchesProductionFrame() {
        assertArrayEquals(ProjectionFrame.DismissModal(77).encode(), LabRawFrameCodec.encodeDismissModal(77))
    }

    @Test
    fun indicatorsMatchFrameEncoderForPositiveMask() {
        val production = FrameEncoder.encodeActiveIndicators(ProjectionFrame.ActiveIndicators(5, 0x3F))
        assertArrayEquals(production, LabRawFrameCodec.encodeActiveIndicatorsRaw(5, 0x00, 0x3F))
    }

    @Test
    fun indicatorsCarryRawSixteenBitsWithoutSignExtension() {
        val frame = LabRawFrameCodec.encodeActiveIndicatorsRaw(1, 0x00, 0xFF)
        assertArrayEquals(byteArrayOf(0x03, 0x01, 0x00, 0xFF.toByte()), frame)
        val high = LabRawFrameCodec.encodeActiveIndicatorsRaw(2, 0xFF, 0x80)
        assertArrayEquals(byteArrayOf(0x03, 0x02, 0xFF.toByte(), 0x80.toByte()), high)
        val bit8 = LabRawFrameCodec.encodeActiveIndicatorsRaw(3, 0x01, 0x00)
        assertArrayEquals(byteArrayOf(0x03, 0x03, 0x01, 0x00), bit8)
    }

    @Test
    fun overContractUtf8TextIsKeptWhole() {
        val sixty = "X".repeat(60)
        val frame = LabRawFrameCodec.encodeLiveScreen(
            requestId = 1, headerBg = 1, header = LabText(sixty, 0), bodyBg = 1, left = null, right = null,
            contentBg = 1, contentIcon = null, line1 = null, line2 = null
        )
        assertEquals(60, frame[3].toInt() and 0xFF)
        val view = LabRawFrameCodec.parseMysteryBox(frame)!!
        assertEquals(sixty, view.header)

        val popText = "é".repeat(60) // 120 UTF-8 bytes, beyond the 90 B contract
        val pop = LabRawFrameCodec.encodePopUp(1, 1, null, LabText(popText, 0), null, null)
        assertEquals(120, pop[4].toInt() and 0xFF)
        assertEquals(popText, LabRawFrameCodec.parsePopUp(pop)!!.text)
    }

    @Test
    fun textIsNotFoldedToAscii() {
        val frame = LabRawFrameCodec.encodeLiveScreen(
            requestId = 1, headerBg = 1, header = LabText("Ñandú █▓", 0), bodyBg = 1, left = null, right = null,
            contentBg = 1, contentIcon = null, line1 = LabText("A\nB", 0), line2 = null
        )
        val view = LabRawFrameCodec.parseMysteryBox(frame)!!
        assertEquals("Ñandú █▓", view.header)
        assertEquals("A\nB", view.line1)
    }

    @Test
    fun textBeyondOneByteLengthIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            LabRawFrameCodec.encodePopUp(1, 1, null, LabText("x".repeat(256), 0), null, null)
        }
    }

    @Test
    fun outOfRangeIdsAreRejectedButFullByteRangeIsAccepted() {
        val frame = LabRawFrameCodec.encodeLiveScreen(
            requestId = 1, headerBg = 255, header = null, bodyBg = 255, left = SlotAction(255, 255, 255, 255, 255),
            right = null, contentBg = 255, contentIcon = LabIcon(255, 255), line1 = null, line2 = null
        )
        assertEquals(255, frame[2].toInt() and 0xFF)
        assertEquals(255, LabRawFrameCodec.parseMysteryBox(frame)!!.contentIconId)
        assertThrows(IllegalArgumentException::class.java) {
            LabRawFrameCodec.encodeLiveScreen(1, 256, null, 1, null, null, 1, null, null, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LabRawFrameCodec.encodeActiveIndicatorsRaw(1, -1, 0)
        }
    }

    @Test
    fun popUpRightButtonWithoutLeftIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            LabRawFrameCodec.encodePopUp(1, 1, null, LabText("x", 0), null, SlotAction(2, 0, 0, 0, 3))
        }
    }

    @Test
    fun firmwareUpdateCommandIsBannedAndOnlyLabCommandsPass() {
        assertThrows(IllegalArgumentException::class.java) {
            LabRawFrameCodec.requireLabCommand(byteArrayOf(0x0B, 0x01, 0x00))
        }
        for (forbidden in listOf(0x00, 0x04, 0x09, 0x0A, 0x0C, 0x0F, 0xFF)) {
            assertThrows(IllegalArgumentException::class.java) {
                LabRawFrameCodec.requireLabCommand(byteArrayOf(forbidden.toByte(), 0x01, 0x00))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { LabRawFrameCodec.requireLabCommand(byteArrayOf(0x01)) }
        assertEquals(0x01, LabRawFrameCodec.requireLabCommand(byteArrayOf(0x01, 0x05, 0x00)))
        assertEquals(0x02, LabRawFrameCodec.requireLabCommand(LabRawFrameCodec.encodeDismissModal(3)))
        assertEquals(0x03, LabRawFrameCodec.requireLabCommand(LabRawFrameCodec.encodeActiveIndicatorsRaw(1, 0, 0)))
    }

    @Test
    fun parseReadsBackLiveAndMenuFields() {
        val live = LabRawFrameCodec.encodeLiveScreen(
            requestId = 3, headerBg = 11, header = LabText("H", 0), bodyBg = 6, left = SlotAction(1, 0, 1, 0, 2),
            right = null, contentBg = 7, contentIcon = LabIcon(89, 0), line1 = LabText("L1", 0), line2 = null
        )
        val liveView = LabRawFrameCodec.parseMysteryBox(live)!!
        assertEquals(LabRawFrameCodec.BODY_LIVE_SCREEN, liveView.bodyType)
        assertEquals(89, liveView.contentIconId)
        assertEquals("L1", liveView.line1)
        assertNull(liveView.line2)

        val menu = LabRawFrameCodec.encodeMenuScreen(
            requestId = 3, headerBg = 11, header = null, bodyBg = 6, up = null, down = LabIcon(4, 0), left = null,
            right = null, contentIcon = null, line1 = null, line2 = LabText("two", 0)
        )
        val menuView = LabRawFrameCodec.parseMysteryBox(menu)!!
        assertEquals(LabRawFrameCodec.BODY_MENU, menuView.bodyType)
        assertEquals(0, menuView.contentIconId)
        assertEquals("two", menuView.line2)
    }
}
