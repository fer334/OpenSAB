package com.opensab.app.debug.lab

import java.io.ByteArrayOutputStream

/**
 * Byte-level encoder for the lab's frames: MYSTERY_BOX (0x01), POP_UP (0x02) and
 * ACTIVE_INDICATORS_CONTROL (0x03), and nothing else.
 *
 * It mirrors the production encoder field for field, so an in-contract frame is byte-identical to
 * it, but takes raw `Int` ids (0..255, beyond the named catalogs), raw UTF-8 text with no folding
 * and no 30/90 B truncation (only the one-byte TLV length caps it at 255 B), and the indicator mask
 * as its two raw bytes, without the sign extension the production encoder applies.
 *
 * Absent optional fields follow the production grammar exactly: an absent text is a bare `0x00`, an
 * absent icon is `0x00` with no tint byte after it, an absent LIVE action is the single `0x00` of
 * its icon, and the POP_UP action block is 0, 6 or 10 bytes with zero-filled inner fields.
 */
object LabRawFrameCodec {

    const val CMD_MYSTERY_BOX = 0x01
    const val CMD_POP_UP = 0x02
    const val CMD_ACTIVE_INDICATORS = 0x03
    const val CMD_FIRMWARE_UPDATE = 0x0B

    val LAB_COMMANDS: Set<Int> = setOf(CMD_MYSTERY_BOX, CMD_POP_UP, CMD_ACTIVE_INDICATORS)

    const val BODY_MENU = 0x01
    const val BODY_LIVE_SCREEN = 0x02

    const val MAX_TLV_BYTES = 255

    /** A text field and its colour. Empty text is encoded as absent. */
    data class LabText(val text: String, val colorId: Int)

    /** An icon and its tint; always both, because the tint byte exists exactly when the icon does. */
    data class LabIcon(val iconId: Int, val tintColorId: Int)

    /** A LIVE or POP_UP button: outer icon + tint, inner icon + tint, and the button background. */
    data class SlotAction(
        val iconId: Int,
        val tintColorId: Int,
        val innerIconId: Int,
        val innerTintColorId: Int,
        val bgColorId: Int
    )

    fun encodeLiveScreen(
        requestId: Int,
        headerBg: Int,
        header: LabText?,
        bodyBg: Int,
        left: SlotAction?,
        right: SlotAction?,
        contentBg: Int,
        contentIcon: LabIcon?,
        line1: LabText?,
        line2: LabText?
    ): ByteArray = frame(CMD_MYSTERY_BOX, requestId) {
        byte(headerBg)
        text(header)
        byte(BODY_LIVE_SCREEN)
        byte(bodyBg)
        liveAction(left)
        liveAction(right)
        byte(contentBg)
        icon(contentIcon)
        text(line1)
        text(line2)
    }

    fun encodeMenuScreen(
        requestId: Int,
        headerBg: Int,
        header: LabText?,
        bodyBg: Int,
        up: LabIcon?,
        down: LabIcon?,
        left: LabIcon?,
        right: LabIcon?,
        contentIcon: LabIcon?,
        line1: LabText?,
        line2: LabText?
    ): ByteArray = frame(CMD_MYSTERY_BOX, requestId) {
        byte(headerBg)
        text(header)
        byte(BODY_MENU)
        byte(bodyBg)
        icon(up)
        icon(down)
        icon(left)
        icon(right)
        icon(contentIcon)
        text(line1)
        text(line2)
    }

    fun encodePopUp(
        requestId: Int,
        bg: Int,
        icon: LabIcon?,
        text: LabText?,
        left: SlotAction?,
        right: SlotAction?
    ): ByteArray {
        val hasLeft = left != null && left.iconId != 0
        val hasRight = right != null && right.iconId != 0
        require(!hasRight || hasLeft) { "right action requires left action" }
        return frame(CMD_POP_UP, requestId) {
            byte(bg)
            icon(icon)
            text(text)
            if (hasLeft) {
                actionBytes(left!!)
                if (hasRight) actionBytes(right!!) else byte(0)
            }
        }
    }

    /** `02 req 00 00 00`: background 0, no icon, no text. */
    fun encodeDismissModal(requestId: Int): ByteArray = frame(CMD_POP_UP, requestId) {
        byte(0)
        byte(0)
        byte(0)
    }

    /** `03 req high low`, both bytes exactly as given. */
    fun encodeActiveIndicatorsRaw(requestId: Int, highByte: Int, lowByte: Int): ByteArray =
        frame(CMD_ACTIVE_INDICATORS, requestId) {
            byte(highByte)
            byte(lowByte)
        }

    /**
     * Second, independent barrier against anything but the lab's three commands; the gateway is
     * the first. Returns the command byte.
     */
    fun requireLabCommand(payload: ByteArray): Int {
        require(payload.size >= 2) { "A frame needs at least a command and a requestId" }
        val command = payload[0].toInt() and 0xFF
        require(command != CMD_FIRMWARE_UPDATE) { "Command 0x0B is never sent by the lab" }
        require(command in LAB_COMMANDS) { "Command 0x%02X is outside the lab's allowed set".format(command) }
        return command
    }

    // --- Reading frames back, for checks and logs ----------------------------------------------

    data class MysteryBoxView(
        val bodyType: Int,
        val header: String?,
        val contentIconId: Int,
        val line1: String?,
        val line2: String?
    )

    data class PopUpView(val iconId: Int, val text: String?)

    /** Walks a MYSTERY_BOX frame produced by this codec; `null` when it is not one. */
    fun parseMysteryBox(payload: ByteArray): MysteryBoxView? {
        if (payload.size < 4 || (payload[0].toInt() and 0xFF) != CMD_MYSTERY_BOX) return null
        val reader = Reader(payload, 2)
        reader.u8()
        val header = reader.text()
        val bodyType = reader.u8()
        reader.u8()
        val contentIcon = when (bodyType) {
            BODY_LIVE_SCREEN -> {
                reader.liveAction()
                reader.liveAction()
                reader.u8()
                reader.icon()
            }
            BODY_MENU -> {
                repeat(4) { reader.icon() }
                reader.icon()
            }
            else -> return null
        }
        return MysteryBoxView(bodyType, header, contentIcon, reader.text(), reader.text())
    }

    fun parsePopUp(payload: ByteArray): PopUpView? {
        if (payload.size < 5 || (payload[0].toInt() and 0xFF) != CMD_POP_UP) return null
        val reader = Reader(payload, 2)
        reader.u8()
        val icon = reader.icon()
        return PopUpView(icon, reader.text())
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    // --- Internals -----------------------------------------------------------------------------

    private class Writer {
        val out = ByteArrayOutputStream()

        fun byte(value: Int) {
            require(value in 0..0xFF) { "Byte value $value is outside 0..255" }
            out.write(value)
        }

        fun text(value: LabText?) {
            if (value == null || value.text.isEmpty()) {
                byte(0)
                return
            }
            val bytes = value.text.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_TLV_BYTES) { "Text of ${bytes.size} B does not fit a one-byte length" }
            byte(bytes.size)
            out.write(bytes)
            byte(value.colorId)
        }

        fun icon(value: LabIcon?) {
            if (value == null || value.iconId == 0) {
                byte(0)
            } else {
                byte(value.iconId)
                byte(value.tintColorId)
            }
        }

        fun liveAction(value: SlotAction?) {
            if (value == null || value.iconId == 0) byte(0) else actionBytes(value)
        }

        fun actionBytes(value: SlotAction) {
            byte(value.iconId)
            byte(value.tintColorId)
            byte(value.innerIconId)
            byte(value.innerTintColorId)
            byte(value.bgColorId)
        }
    }

    private inline fun frame(command: Int, requestId: Int, body: Writer.() -> Unit): ByteArray {
        require(requestId in 0..0xFF) { "requestId $requestId is outside 0..255" }
        val writer = Writer()
        writer.byte(command)
        writer.byte(requestId)
        writer.body()
        return writer.out.toByteArray()
    }

    private class Reader(private val bytes: ByteArray, private var position: Int) {
        fun u8(): Int = bytes[position++].toInt() and 0xFF

        fun text(): String? {
            val length = u8()
            if (length == 0) return null
            val value = String(bytes, position, length, Charsets.UTF_8)
            position += length + 1
            return value
        }

        fun icon(): Int {
            val id = u8()
            if (id != 0) u8()
            return id
        }

        fun liveAction() {
            if (u8() != 0) position += 4
        }
    }
}
