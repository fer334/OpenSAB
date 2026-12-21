package com.opensab.app.debug.lab

import com.opensab.app.debug.lab.LabRawFrameCodec.LabIcon
import com.opensab.app.debug.lab.LabRawFrameCodec.LabText
import com.opensab.app.debug.lab.LabRawFrameCodec.SlotAction

/**
 * The staged plan of a run: which frames go out, in which order, held for how long.
 *
 * Every probe is MYSTERY_BOX, POP_UP or ACTIVE_INDICATORS_CONTROL, checked once more by
 * [LabRawFrameCodec.requireLabCommand] on each built payload. No LIVE or MENU frame carries a
 * content icon together with a second text line, so a rejection can never be blamed on that pair.
 *
 * Block order: sync banner, the ten safe suites with an anchor after each of the first seven, the
 * opted-in extensions (actions, animation and limits first, the long atlases last), the rest of the
 * known atlas when the profile asks for it, and a closing anchor. Eight anchors in total.
 */
object LabProbeCatalog {

    val SEED_IDS: List<Int> = listOf(
        1, 2, 3, 4, 5, 10, 17, 18, 31, 62, 70, 81, 82, 89, 90, 91, 107, 108, 111, 117, 118, 119, 121, 123
    )
    val KNOWN_IDS: IntRange = 1..123
    val UNKNOWN_IDS: IntRange = 124..255
    val INDICATOR_CORE_MASKS: List<Int> = listOf(0x00, 0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x03, 0x3F, 0x00)
    const val ANCHOR_COUNT = 8
    const val SYNC_BANNER_MS = 2_500L
    const val ANCHOR_MS = 500L
    const val POPUP_HOLD_MS = 8_000L
    const val TEXT_HOLD_MS = 4_000L
    const val ANIMATION_HOLD_MS = 3_000L
    const val CADENCE_5HZ_MS = 200L
    const val CADENCE_10HZ_MS = 100L
    const val CADENCE_FRAMES = 12

    private const val WHITE = 0
    private const val BLACK = 1
    private const val NEGATIVE = 2
    private const val POSITIVE = 3
    private const val GREEN_DARK = 6
    private const val PURPLE_LIGHT = 7
    private const val PURPLE_DARK = 9
    private const val BLUE_LIGHT = 10
    private const val BLUE = 11
    private const val BLUE_DARK = 12
    private const val ORANGE_LIGHT = 13
    private const val ORANGE = 14
    private const val GREY_DARK = 18
    private const val CANONICAL_COLORS = 19

    private const val GEOMETRY_ICON = 10
    private const val POPUP_ICON = 31
    private const val SIMPLE_ICON = 10
    private const val MULTICOLOR_ICON = 107
    private const val ACCENT = ORANGE_LIGHT

    private val SAMPLE_TAIL = listOf(20, 24, 31, 32, 63, 64, 90, 123, 127, 128, 254, 255)

    fun build(config: LabRunConfig, runShort: String): List<LabProbe> {
        val plan = Plan(config, runShort)
        plan.syncBanner()
        plan.geometry()
        plan.anchor()
        plan.popUpNative()
        plan.anchor()
        plan.textGraphics()
        plan.anchor()
        plan.limitsNominal()
        plan.anchor()
        plan.paletteTints()
        plan.anchor()
        plan.indicatorsCore()
        plan.anchor()
        plan.atlas(LabSuiteId.ATLAS_SEED, SEED_IDS)
        plan.anchor()
        plan.actionsPacked()
        plan.cadence()
        val extensions = config.extensions
        if (LabExtension.ACTIONS_SAMPLE in extensions) plan.actionsSample()
        if (LabExtension.ANIMATION in extensions) plan.animation()
        if (LabExtension.LIMITS_OVER in extensions) plan.limitsOver()
        if (LabExtension.INDICATORS_RESERVED in extensions) plan.indicatorsReserved()
        if (LabExtension.COLORS_UNASSIGNED in extensions) plan.colorsUnassigned()
        if (config.profile == LabProfile.RECOMMENDED) {
            plan.atlas(LabSuiteId.ATLAS_KNOWN_REST, KNOWN_IDS.filterNot { it in SEED_IDS })
        }
        if (LabExtension.ATLAS_UNKNOWN in extensions) plan.atlas(LabSuiteId.OPT_ATLAS_UNKNOWN, UNKNOWN_IDS.toList())
        plan.anchor()
        check(plan.anchors == ANCHOR_COUNT)
        return plan.probes.toList()
    }

    fun overlayMenu(runShort: String, step: LabOverlayStep, firstFrame: Boolean): LabProbe {
        val anchor = "R$runShort A%02d".format(step.ordinal + 1)
        return LabProbe(
            suite = LabSuiteId.OPT_HANDOVER_NATIVE_OVERLAY,
            label = "${step.name} MENU",
            slot = "M",
            dwellMs = 1_000,
            anchorCode = anchor.takeIf { firstFrame }
        ) { id ->
            Menu(headerBg = BLUE, header = text(anchor), line1 = text("OPENSAB LAB")).encode(id)
        }
    }

    /** A known-good LIVE frame, sent after two consecutive timeouts to tell a dead BTU from a bad probe. */
    fun goldenControl(suite: LabSuiteId, dwellMs: Long): LabProbe = LabProbe(
        suite = suite,
        label = "GOLDEN CONTROL",
        slot = "LIVE_CONTENT",
        dwellMs = dwellMs,
        buildPayload = Live(header = text("GOLDEN"), line1 = text("CONTROL"))::encode
    )

    // --- Frame shapes --------------------------------------------------------------------------

    private fun text(value: String, color: Int = WHITE) = LabText(value, color)

    private data class Live(
        val headerBg: Int = BLACK,
        val header: LabText? = null,
        val bodyBg: Int = BLACK,
        val left: SlotAction? = null,
        val right: SlotAction? = null,
        val contentBg: Int = GREY_DARK,
        val icon: LabIcon? = null,
        val line1: LabText? = null,
        val line2: LabText? = null
    ) {
        init {
            require(!(icon != null && icon.iconId != 0 && !line2?.text.isNullOrEmpty())) {
                "A content icon never travels with a second text line"
            }
        }

        fun encode(requestId: Int): ByteArray = LabRawFrameCodec.encodeLiveScreen(
            requestId, headerBg, header, bodyBg, left, right, contentBg, icon, line1, line2
        )
    }

    private data class Menu(
        val headerBg: Int = BLACK,
        val header: LabText? = null,
        val bodyBg: Int = BLACK,
        val up: LabIcon? = null,
        val down: LabIcon? = null,
        val left: LabIcon? = null,
        val right: LabIcon? = null,
        val icon: LabIcon? = null,
        val line1: LabText? = null,
        val line2: LabText? = null
    ) {
        init {
            require(!(icon != null && icon.iconId != 0 && !line2?.text.isNullOrEmpty())) {
                "A content icon never travels with a second text line"
            }
        }

        fun encode(requestId: Int): ByteArray = LabRawFrameCodec.encodeMenuScreen(
            requestId, headerBg, header, bodyBg, up, down, left, right, icon, line1, line2
        )
    }

    private data class Pop(
        val bg: Int = BLACK,
        val icon: LabIcon? = null,
        val text: LabText? = null,
        val left: SlotAction? = null,
        val right: SlotAction? = null
    ) {
        fun encode(requestId: Int): ByteArray = LabRawFrameCodec.encodePopUp(requestId, bg, icon, text, left, right)
    }

    private class Plan(val config: LabRunConfig, val runShort: String) {
        val probes = mutableListOf<LabProbe>()
        var anchors = 0
            private set

        private val dwell get() = config.dwellMs

        fun live(
            suite: LabSuiteId, label: String, frame: Live, slot: String? = "LIVE_CONTENT", dwellMs: Long = dwell,
            iconId: Int? = null, colorId: Int? = null, anchorCode: String? = null, blank: Boolean = false
        ) {
            probes += LabProbe(
                suite = suite, label = label, slot = slot, iconId = iconId, colorId = colorId, dwellMs = dwellMs,
                isBlankControl = blank, anchorCode = anchorCode, buildPayload = frame::encode
            )
        }

        fun menu(
            suite: LabSuiteId, label: String, frame: Menu, slot: String? = "MENU_CONTENT", dwellMs: Long = dwell,
            iconId: Int? = null, colorId: Int? = null, blank: Boolean = false
        ) {
            probes += LabProbe(
                suite = suite, label = label, slot = slot, iconId = iconId, colorId = colorId, dwellMs = dwellMs,
                isBlankControl = blank, buildPayload = frame::encode
            )
        }

        fun pop(
            suite: LabSuiteId, label: String, frame: Pop, slot: String? = "POPUP", dwellMs: Long = dwell,
            iconId: Int? = null, colorId: Int? = null
        ) {
            probes += LabProbe(
                suite = suite, label = label, slot = slot, iconId = iconId, colorId = colorId, dwellMs = dwellMs,
                isPopup = true, buildPayload = frame::encode
            )
        }

        fun dismiss(suite: LabSuiteId, label: String) {
            probes += LabProbe(
                suite = suite, label = label, slot = "POPUP", dwellMs = config.dismissDwellMs,
                isPopup = true, isDismiss = true, buildPayload = LabRawFrameCodec::encodeDismissModal
            )
        }

        fun indicator(suite: LabSuiteId, label: String, high: Int, low: Int, dwellMs: Long = dwell) {
            probes += LabProbe(
                suite = suite, label = label, slot = "INDICATORS", dwellMs = dwellMs,
                buildPayload = { requestId -> LabRawFrameCodec.encodeActiveIndicatorsRaw(requestId, high, low) }
            )
        }

        // --- 1. Sync -----------------------------------------------------------------------------

        fun syncBanner() = live(
            LabSuiteId.SYNC_ANCHORS, "SYNC BANNER",
            Live(header = text("OPENSAB LAB"), contentBg = BLUE, line1 = text("RUN $runShort"), line2 = text("SYNC 00:00")),
            dwellMs = SYNC_BANNER_MS, anchorCode = "R$runShort SYNC"
        )

        /** Two alternating cards of clearly different tones, so consecutive anchors are told apart. */
        fun anchor() {
            anchors++
            val code = "R%s A%02d".format(runShort, anchors)
            live(
                LabSuiteId.SYNC_ANCHORS, "ANCHOR A%02d".format(anchors),
                Live(
                    header = text(code),
                    contentBg = if (anchors % 2 == 1) BLUE else ORANGE,
                    line1 = text("A%02d".format(anchors))
                ),
                dwellMs = ANCHOR_MS, anchorCode = code
            )
        }

        // --- 2. Geometry -------------------------------------------------------------------------

        fun geometry() {
            val suite = LabSuiteId.GEOMETRY_LM
            val ref = text("REF")
            val two = text("LINE TWO")
            val icon = LabIcon(GEOMETRY_ICON, WHITE)
            val left = SlotAction(1, BLACK, 1, WHITE, NEGATIVE)
            val right = SlotAction(2, BLACK, 2, WHITE, POSITIVE)
            val zones = Live(headerBg = BLUE, bodyBg = GREEN_DARK, contentBg = PURPLE_LIGHT)
            fun h(n: Int) = text("GEO L%02d".format(n))
            val liveStates = listOf(
                "TEMPLATE" to zones.copy(header = h(1), line1 = ref),
                "NO HEADER" to zones.copy(line1 = ref),
                "SPACE HEADER" to zones.copy(header = text(" "), line1 = ref),
                "BLANK CENTER" to zones.copy(header = h(4)),
                "L2" to zones.copy(header = h(5), line1 = text("L1"), line2 = two),
                "L1 L2" to zones.copy(header = h(6), line1 = ref, line2 = two),
                "ICON ONLY" to zones.copy(header = h(7), icon = icon),
                "ICON L1" to zones.copy(header = h(8), icon = icon, line1 = ref),
                "LEFT ACTION" to zones.copy(header = h(9), line1 = ref, left = left),
                "RIGHT ACTION" to zones.copy(header = h(10), line1 = ref, right = right),
                "ALL" to zones.copy(header = h(11), icon = icon, line1 = ref, left = left, right = right),
                "ALL ROTATED" to Live(
                    headerBg = POSITIVE, header = h(12), bodyBg = BLUE, contentBg = GREEN_DARK, icon = icon, line1 = ref,
                    left = left.copy(bgColorId = PURPLE_LIGHT), right = right.copy(bgColorId = NEGATIVE)
                )
            )
            liveStates.forEachIndexed { i, (name, frame) ->
                live(suite, "GEO L%02d %s".format(i + 1, name), frame, blank = name == "BLANK CENTER")
            }

            val up = LabIcon(3, ORANGE_LIGHT)
            val down = LabIcon(4, BLUE_LIGHT)
            val mLeft = LabIcon(1, NEGATIVE)
            val mRight = LabIcon(2, POSITIVE)
            val base = Menu(headerBg = BLUE, bodyBg = GREEN_DARK)
            fun m(n: Int) = text("GEO M%02d".format(n))
            val menuStates = listOf(
                "TEMPLATE" to base.copy(header = m(1), line1 = ref),
                "NO HEADER" to base.copy(line1 = ref),
                "SPACE HEADER" to base.copy(header = text(" "), line1 = ref),
                "BLANK CENTER" to base.copy(header = m(4)),
                "L2" to base.copy(header = m(5), line1 = text("L1"), line2 = two),
                "L1 L2" to base.copy(header = m(6), line1 = ref, line2 = two),
                "ICON ONLY" to base.copy(header = m(7), icon = icon),
                "ICON L1" to base.copy(header = m(8), icon = icon, line1 = ref),
                "LEFT ARROW" to base.copy(header = m(9), line1 = ref, left = mLeft),
                "RIGHT ARROW" to base.copy(header = m(10), line1 = ref, right = mRight),
                "ALL" to base.copy(header = m(11), line1 = ref, up = up, down = down, left = mLeft, right = mRight),
                "ALL ROTATED" to Menu(
                    headerBg = GREEN_DARK, header = m(12), bodyBg = BLUE, line1 = ref,
                    up = up.copy(tintColorId = NEGATIVE), down = down.copy(tintColorId = POSITIVE),
                    left = mLeft.copy(tintColorId = ORANGE_LIGHT), right = mRight.copy(tintColorId = BLUE_LIGHT)
                )
            )
            menuStates.forEachIndexed { i, (name, frame) ->
                menu(suite, "GEO M%02d %s".format(i + 1, name), frame, blank = name == "BLANK CENTER")
            }
        }

        // --- 3. Native POP_UP --------------------------------------------------------------------

        fun popUpNative() {
            val suite = LabSuiteId.POPUP_NATIVE
            val icon = LabIcon(POPUP_ICON, WHITE)
            val left = SlotAction(1, WHITE, 0, 0, NEGATIVE)
            val right = SlotAction(2, WHITE, 0, 0, POSITIVE)
            val configs = listOf(
                Triple("ICON ONLY", Pop(icon = icon), dwell),
                Triple("TEXT ONLY", Pop(text = text("POP TEXT ONLY")), dwell),
                Triple("BOTH NO BUTTON HOLD", Pop(icon = icon, text = text("POP HOLD 8S")), POPUP_HOLD_MS),
                Triple("ONE BUTTON", Pop(icon = icon, text = text("POP ONE BUTTON"), left = left), dwell),
                Triple("TWO BUTTONS", Pop(icon = icon, text = text("POP TWO BUTTONS"), left = left, right = right), dwell),
                Triple(
                    "TWO BUTTONS INNER",
                    Pop(
                        icon = icon, text = text("POP INNER ICONS"),
                        left = SlotAction(1, BLACK, 3, WHITE, NEGATIVE), right = SlotAction(2, BLACK, 4, WHITE, POSITIVE)
                    ),
                    dwell
                )
            )
            configs.forEachIndexed { i, (name, frame, hold) ->
                pop(suite, "POP C%d %s".format(i + 1, name), frame, dwellMs = hold, iconId = frame.icon?.iconId)
                dismiss(suite, "POP C%d DISMISS".format(i + 1))
            }
            val baseA = Live(header = text("BASE A"), contentBg = BLUE, line1 = text("BASE A"))
            val baseB = Live(header = text("BASE B"), contentBg = ORANGE, line1 = text("BASE B"))
            val p1 = Pop(icon = icon, text = text("SEQ P1"))
            val p2 = Pop(bg = BLUE_DARK, icon = icon, text = text("SEQ P2"))
            live(suite, "POP S1 BASE A", baseA)
            pop(suite, "POP S1 P1", p1, iconId = POPUP_ICON)
            pop(suite, "POP S1 P2", p2, iconId = POPUP_ICON)
            dismiss(suite, "POP S1 DISMISS")
            pop(suite, "POP S2 P1", p1, iconId = POPUP_ICON)
            live(suite, "POP S2 BASE B", baseB)
            dismiss(suite, "POP S2 DISMISS")
            live(suite, "POP S2 BASE A", baseA)
        }

        // --- 4. Text and graphics ----------------------------------------------------------------

        fun textGraphics() {
            val suite = LabSuiteId.TEXT_GRAPHICS
            val batches = listOf(
                Triple("ÁÉÍÓÚ ÑÇ", "àèìòù âêîôû ü", "ß øå æœ ¿¡"),
                Triple("UNITS 25°C 80%", "120 km/h 3.5 L", "±×÷ ≤≥ ≠ ∞"),
                Triple("ARROWS", "← ↑ → ↓ ↖ ↗", "⇦ ⇧ ⇨ ⇩"),
                Triple("SCRIPTS", "αβγδ ΩΣ", "АБВГД ЖЯ"),
                Triple("SPACES", "A  B   C", " EDGE A B ")
            )
            batches.forEachIndexed { i, (header, l1, l2) ->
                live(suite, "TXT UTF8 B%d".format(i + 1), Live(header = text(header), line1 = text(l1), line2 = text(l2)))
            }
            val cards = listOf(
                Triple("GFX BLOCKS", "█▓▒░▏▎▍▌▋▊", "▉─│●○◆◇▲▼▶"),
                Triple("GFX BOX BARS", "◀┌┐└┘├┤┬┴┼", "▁▂▃▄▅▆▇█"),
                Triple("GFX PROGRESS", "███▌░░░░", "[###---]"),
                Triple("GFX TABULAR", "iiii WWWW", "0188 1111 8888")
            )
            cards.forEachIndexed { i, (header, l1, l2) ->
                live(suite, "TXT GFX C%d".format(i + 1), Live(header = text(header), line1 = text(l1), line2 = text(l2)))
            }
            val controls = listOf("LF" to "A\nB", "CR" to "A\rB", "TAB" to "A\tB")
            for ((name, value) in controls) {
                live(suite, "TXT CTRL L $name", Live(header = text("CTRL $name"), line1 = text(value)))
            }
            for ((name, value) in controls) {
                pop(suite, "TXT CTRL P $name", Pop(text = text(value)))
                dismiss(suite, "TXT CTRL P $name DISMISS")
            }
            live(
                suite, "TXT NFC NFD",
                Live(header = text("NFC VS NFD"), line1 = text("NFC Café"), line2 = text("NFD Café"))
            )
            live(
                suite, "TXT HOLD L HEADER",
                Live(header = text("HEADER WRAP 0123456789ABCDEF"), line1 = text("HOLD HEADER")),
                dwellMs = TEXT_HOLD_MS
            )
            live(
                suite, "TXT HOLD L LINE1",
                Live(header = text("HOLD L1"), line1 = text("LIVE LINE ONE 0123456789ABCD")),
                dwellMs = TEXT_HOLD_MS
            )
            menu(
                suite, "TXT HOLD M LINE1",
                Menu(header = text("HOLD M L1"), line1 = text("MENU LINE ONE 0123456789ABCD")),
                dwellMs = TEXT_HOLD_MS
            )
            pop(suite, "TXT HOLD P TEXT", Pop(text = text("POPUP WRAP TEXT 0123456789AB")), dwellMs = TEXT_HOLD_MS)
            dismiss(suite, "TXT HOLD P DISMISS")
        }

        // --- 5 and extension: lengths ------------------------------------------------------------

        fun limitsNominal() = limits(LabSuiteId.LIMITS_NOMINAL, listOf(15, 29, 30), listOf(30, 89, 90))

        fun limitsOver() = limits(LabSuiteId.OPT_LIMITS_OVER, listOf(31, 40, 60), listOf(91, 100, 120))

        private fun limits(suite: LabSuiteId, screenLengths: List<Int>, popLengths: List<Int>) {
            for (n in screenLengths) {
                live(suite, "LIM L HEADER $n", Live(header = text(pattern(n)), line1 = text("LIM L HDR $n")))
            }
            for (n in screenLengths) {
                live(suite, "LIM L LINE1 $n", Live(header = text("LIM L L1 $n"), line1 = text(pattern(n))))
            }
            for (n in screenLengths) {
                live(suite, "LIM L LINE2 $n", Live(header = text("LIM L L2 $n"), line1 = text("LINE ONE"), line2 = text(pattern(n))))
            }
            for (n in screenLengths) {
                menu(suite, "LIM M HEADER $n", Menu(header = text(pattern(n)), line1 = text("LIM M HDR $n")))
            }
            for (n in screenLengths) {
                menu(suite, "LIM M LINE1 $n", Menu(header = text("LIM M L1 $n"), line1 = text(pattern(n))))
            }
            for (n in screenLengths) {
                menu(suite, "LIM M LINE2 $n", Menu(header = text("LIM M L2 $n"), line1 = text("LINE ONE"), line2 = text(pattern(n))))
            }
            for (n in popLengths) {
                pop(suite, "LIM P TEXT $n", Pop(text = text(pattern(n))))
                dismiss(suite, "LIM P TEXT $n DISMISS")
            }
        }

        // --- 6 and extension: colours ------------------------------------------------------------

        fun paletteTints() {
            val suite = LabSuiteId.PALETTE_TINTS
            for (color in 0 until CANONICAL_COLORS) colorCard(suite, color)
            val accentCases = listOf(WHITE, ACCENT)
            for (tint in accentCases) {
                live(suite, "TINT HEADER C%02d".format(tint), Live(header = text("TINT HEADER", tint), line1 = text("HDR")), colorId = tint)
            }
            for (tint in accentCases) {
                live(suite, "TINT LINE1 C%02d".format(tint), Live(header = text("TINT L1"), line1 = text("TINT LINE ONE", tint)), colorId = tint)
            }
            for (tint in accentCases) {
                live(suite, "TINT LINE2 C%02d".format(tint), Live(header = text("TINT L2"), line1 = text("LINE ONE"), line2 = text("TINT LINE TWO", tint)), colorId = tint)
            }
            for (tint in accentCases) {
                live(
                    suite, "TINT SIMPLE ICON C%02d".format(tint),
                    Live(header = text("TINT ICON %03d".format(SIMPLE_ICON)), icon = LabIcon(SIMPLE_ICON, tint)),
                    iconId = SIMPLE_ICON, colorId = tint
                )
            }
            for (tint in accentCases) {
                live(
                    suite, "TINT MULTI ICON C%02d".format(tint),
                    Live(header = text("TINT MULTI %03d".format(MULTICOLOR_ICON)), icon = LabIcon(MULTICOLOR_ICON, tint)),
                    iconId = MULTICOLOR_ICON, colorId = tint
                )
            }
            for (tint in accentCases) {
                live(
                    suite, "TINT INNER ACTION C%02d".format(tint),
                    Live(header = text("TINT INNER"), line1 = text("INNER"), left = SlotAction(1, BLACK, 1, tint, GREY_DARK)),
                    slot = "LIVE_ACTIONS", colorId = tint
                )
            }
        }

        fun colorsUnassigned() {
            for (color in 19..32) colorCard(LabSuiteId.OPT_COLORS_UNASSIGNED, color)
            colorCard(LabSuiteId.OPT_COLORS_UNASSIGNED, 255)
        }

        /** One zone painted with [color], external code in the header, white and black witnesses. */
        private fun colorCard(suite: LabSuiteId, color: Int) = live(
            suite, "COLOR C%03d".format(color),
            Live(header = text("COLOR %03d".format(color)), contentBg = color, line1 = text("WHITE", WHITE), line2 = text("BLACK", BLACK)),
            slot = "LIVE_CONTENT_BG", colorId = color
        )

        // --- 7 and extension: indicators ---------------------------------------------------------

        fun indicatorsCore() {
            for (mask in INDICATOR_CORE_MASKS) {
                indicator(LabSuiteId.INDICATORS_CORE, "IND MASK 0x%02X".format(mask), 0x00, mask)
            }
        }

        fun indicatorsReserved() {
            val suite = LabSuiteId.OPT_INDICATORS_RESERVED
            for (bit in 6..15) {
                val value = 1 shl bit
                indicator(suite, "IND BIT %02d 0x%04X".format(bit, value), value ushr 8, value and 0xFF)
            }
            for ((high, low) in listOf(0x00 to 0xFF, 0xFF to 0x80, 0xFF to 0xFF, 0x00 to 0x00)) {
                indicator(suite, "IND RAW 0x%02X%02X".format(high, low), high, low)
            }
        }

        // --- 8, 11 and extension: icon atlas -----------------------------------------------------

        /** Center icon per id in LIVE, MENU and POP_UP; the code rides in the header, the center has no text. */
        fun atlas(suite: LabSuiteId, ids: List<Int>) {
            live(suite, "ATLAS L BLANK", Live(header = text("L ICON 000")), blank = true)
            menu(suite, "ATLAS M BLANK", Menu(header = text("M ICON 000")), blank = true)
            for (id in ids) {
                val code = "%03d".format(id)
                live(suite, "ATLAS L $code", Live(header = text("L ICON $code"), icon = LabIcon(id, WHITE)), iconId = id)
                menu(suite, "ATLAS M $code", Menu(header = text("M ICON $code"), icon = LabIcon(id, WHITE)), iconId = id)
                pop(suite, "ATLAS P $code", Pop(icon = LabIcon(id, WHITE), text = text("P ICON $code")), slot = "POPUP_ICON", iconId = id)
                dismiss(suite, "ATLAS P $code DISMISS")
            }
        }

        fun animation() {
            val suite = LabSuiteId.OPT_ANIMATION
            live(
                suite, "ANIM CONTROL %03d".format(SIMPLE_ICON),
                Live(header = text("ANIM CTRL"), icon = LabIcon(SIMPLE_ICON, WHITE)),
                dwellMs = ANIMATION_HOLD_MS, iconId = SIMPLE_ICON
            )
            for (id in listOf(89, 81, 82)) {
                live(
                    suite, "ANIM %03d".format(id), Live(header = text("ANIM %03d".format(id)), icon = LabIcon(id, WHITE)),
                    dwellMs = ANIMATION_HOLD_MS, iconId = id
                )
            }
        }

        // --- 9 and extension: actions ------------------------------------------------------------

        fun actionsPacked() {
            val suite = LabSuiteId.ACTIONS_PACKED
            for (rotation in 0 until 5) {
                val ids = (0 until 4).map { (rotation + it) % 5 + 1 }
                menu(
                    suite, "ACT M ROT %d".format(rotation + 1),
                    Menu(
                        header = text("ACT M " + ids.joinToString(" ")), line1 = text("ARROWS"),
                        up = LabIcon(ids[0], WHITE), down = LabIcon(ids[1], WHITE),
                        left = LabIcon(ids[2], WHITE), right = LabIcon(ids[3], WHITE)
                    ),
                    slot = "MENU_ARROWS"
                )
            }
            for (pair in 0 until 8) {
                val outerLeft = pair % 4 + 1
                val outerRight = (pair + 1) % 4 + 1
                val innerLeft = 2 * pair + 1
                val innerRight = if (pair == 7) 1 else 2 * pair + 2
                live(
                    suite, "ACT L PAIR %d".format(pair + 1),
                    Live(
                        header = text("ACT L %d/%d %d/%d".format(outerLeft, innerLeft, outerRight, innerRight)),
                        line1 = text("ACTIONS"),
                        left = SlotAction(outerLeft, BLACK, innerLeft, WHITE, NEGATIVE),
                        right = SlotAction(outerRight, BLACK, innerRight, WHITE, POSITIVE)
                    ),
                    slot = "LIVE_ACTIONS"
                )
            }
            for (pair in 0 until 6) {
                val outerLeft = pair % 4 + 1
                val outerRight = (pair + 1) % 4 + 1
                pop(
                    suite, "ACT P PAIR %d".format(pair + 1),
                    Pop(
                        text = text("ACT P %d/%d %d/%d".format(outerLeft, 2 * pair + 1, outerRight, 2 * pair + 2)),
                        left = SlotAction(outerLeft, BLACK, 2 * pair + 1, WHITE, NEGATIVE),
                        right = SlotAction(outerRight, BLACK, 2 * pair + 2, WHITE, POSITIVE)
                    ),
                    slot = "POPUP_ACTIONS"
                )
                dismiss(suite, "ACT P PAIR %d DISMISS".format(pair + 1))
            }
        }

        /** Sixteen out-of-catalog ids per family: the four after the last known one, then fixed edges. */
        fun actionsSample() {
            val suite = LabSuiteId.OPT_ACTIONS_SAMPLE
            fun sample(lastKnown: Int) = (lastKnown + 1..lastKnown + 4).toList() + SAMPLE_TAIL
            sample(5).chunked(4).forEachIndexed { i, ids ->
                menu(
                    suite, "SAMPLE M %d".format(i + 1),
                    Menu(
                        header = text("SMP M " + ids.joinToString(" ")), line1 = text("ARROWS"),
                        up = LabIcon(ids[0], WHITE), down = LabIcon(ids[1], WHITE),
                        left = LabIcon(ids[2], WHITE), right = LabIcon(ids[3], WHITE)
                    ),
                    slot = "MENU_ARROWS"
                )
            }
            sample(4).chunked(2).forEachIndexed { i, (a, b) ->
                live(
                    suite, "SAMPLE L OUTER %d".format(i + 1),
                    Live(
                        header = text("SMP L OUT %d %d".format(a, b)), line1 = text("OUTER"),
                        left = SlotAction(a, WHITE, 1, WHITE, NEGATIVE), right = SlotAction(b, WHITE, 2, WHITE, POSITIVE)
                    ),
                    slot = "LIVE_ACTIONS"
                )
            }
            sample(15).chunked(2).forEachIndexed { i, (a, b) ->
                live(
                    suite, "SAMPLE L INNER %d".format(i + 1),
                    Live(
                        header = text("SMP L IN %d %d".format(a, b)), line1 = text("INNER"),
                        left = SlotAction(1, BLACK, a, WHITE, NEGATIVE), right = SlotAction(2, BLACK, b, WHITE, POSITIVE)
                    ),
                    slot = "LIVE_ACTIONS"
                )
            }
            sample(4).chunked(2).forEachIndexed { i, (a, b) ->
                pop(
                    suite, "SAMPLE P OUTER %d".format(i + 1),
                    Pop(
                        text = text("SMP P OUT %d %d".format(a, b)),
                        left = SlotAction(a, WHITE, 0, 0, NEGATIVE), right = SlotAction(b, WHITE, 0, 0, POSITIVE)
                    ),
                    slot = "POPUP_ACTIONS"
                )
                dismiss(suite, "SAMPLE P OUTER %d DISMISS".format(i + 1))
            }
            sample(12).chunked(2).forEachIndexed { i, (a, b) ->
                pop(
                    suite, "SAMPLE P INNER %d".format(i + 1),
                    Pop(
                        text = text("SMP P IN %d %d".format(a, b)),
                        left = SlotAction(1, BLACK, a, WHITE, NEGATIVE), right = SlotAction(2, BLACK, b, WHITE, POSITIVE)
                    ),
                    slot = "POPUP_ACTIONS"
                )
                dismiss(suite, "SAMPLE P INNER %d DISMISS".format(i + 1))
            }
        }

        // --- 10. Cadence -------------------------------------------------------------------------

        /**
         * Four variables at 5 and 10 Hz, twelve frames each, behind one static control per block.
         * Only the variable moves; neighbours always differ and no sequence repeats with a period,
         * and nothing flashes the whole screen between black and white.
         */
        fun cadence() {
            val suite = LabSuiteId.CADENCE_5_10HZ
            val volume = listOf(117, 120, 118, 123, 119, 121, 117, 122, 120, 118, 123, 121)
            val backgrounds = listOf(
                GREEN_DARK, BLUE_DARK, PURPLE_DARK, GREEN_DARK, PURPLE_DARK, BLUE_DARK,
                GREEN_DARK, BLUE_DARK, PURPLE_DARK, BLUE_DARK, GREEN_DARK, PURPLE_DARK
            )
            val masks = listOf(0x01, 0x04, 0x02, 0x08, 0x10, 0x01, 0x20, 0x04, 0x08, 0x02, 0x10, 0x00)
            for ((rate, period) in listOf("5HZ" to CADENCE_5HZ_MS, "10HZ" to CADENCE_10HZ_MS)) {
                val digitsHeader = text("CAD DIGITS $rate")
                live(suite, "CAD DIGITS $rate CONTROL", Live(header = digitsHeader, line1 = text("CTRL")))
                for (k in 0 until CADENCE_FRAMES) {
                    val value = "%04d".format((k * 7919 + 1234) % 10_000)
                    live(suite, "CAD DIGITS $rate F%02d".format(k + 1), Live(header = digitsHeader, line1 = text(value)), dwellMs = period)
                }

                val volumeHeader = text("CAD VOLUME $rate")
                live(suite, "CAD VOLUME $rate CONTROL", Live(header = volumeHeader, line1 = text("CTRL")))
                volume.forEachIndexed { k, id ->
                    live(
                        suite, "CAD VOLUME $rate F%02d".format(k + 1),
                        Live(header = volumeHeader, icon = LabIcon(id, WHITE)), dwellMs = period, iconId = id
                    )
                }

                val bgHeader = text("CAD BG $rate")
                val actionBase = SlotAction(1, WHITE, 1, WHITE, GREY_DARK)
                live(
                    suite, "CAD BG $rate CONTROL", Live(header = bgHeader, line1 = text("CTRL"), left = actionBase),
                    slot = "LIVE_ACTIONS"
                )
                backgrounds.forEachIndexed { k, color ->
                    live(
                        suite, "CAD BG $rate F%02d".format(k + 1),
                        Live(header = bgHeader, line1 = text("CTRL"), left = actionBase.copy(bgColorId = color)),
                        slot = "LIVE_ACTIONS", dwellMs = period, colorId = color
                    )
                }

                live(suite, "CAD MASK $rate CONTROL", Live(header = text("CAD MASK $rate"), line1 = text("CTRL")))
                masks.forEachIndexed { k, value ->
                    indicator(suite, "CAD MASK $rate F%02d 0x%02X".format(k + 1, value), 0x00, value, dwellMs = period)
                }
            }
        }
    }

    /** `123456789A123456789B...`: every tenth position names its decade, so a cut shows where it fell. */
    fun pattern(length: Int): String = buildString {
        for (position in 1..length) {
            append(if (position % 10 == 0) 'A' + (position / 10 - 1) else '0' + position % 10)
        }
    }
}
