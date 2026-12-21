package com.opensab.app.debug.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabProbeCatalogTest {

    private val allConfigs: List<LabRunConfig> = LabProfile.entries.flatMap { profile ->
        listOf(
            LabRunConfig(profile = profile),
            LabRunConfig(profile = profile, extensions = LabExtension.entries.toSet())
        ) + LabExtension.entries.map { LabRunConfig(profile = profile, extensions = setOf(it)) }
    }

    private fun plan(config: LabRunConfig) = LabProbeCatalog.build(config, "1234")

    private val blankTokens = setOf("BLANK", "EMPTY", "CLEAR")

    private fun tokens(label: String) = label.uppercase().split(Regex("[^A-Za-z0-9]+")).toSet()

    @Test
    fun everyPayloadOfEveryProfileAndExtensionIsOneOfTheThreeLabCommands() {
        for (config in allConfigs) {
            plan(config).forEachIndexed { index, probe ->
                val payload = probe.buildPayload(index % 255 + 1)
                val command = payload[0].toInt() and 0xFF
                assertTrue("${probe.label} uses 0x%02X".format(command), command in setOf(0x01, 0x02, 0x03))
                assertEquals(command, LabRawFrameCodec.requireLabCommand(payload))
                assertEquals("requestId sits at byte 1", index % 255 + 1, payload[1].toInt() and 0xFF)
            }
        }
    }

    @Test
    fun noFirmwareUpdateByteEverLeadsAFrame() {
        for (config in allConfigs) {
            assertTrue(plan(config).none { (it.buildPayload(0x0B)[0].toInt() and 0xFF) == 0x0B })
        }
    }

    @Test
    fun occupiedSecondLineAlwaysHasFirstLine() {
        for (config in allConfigs) {
            for (probe in plan(config)) {
                val view = LabRawFrameCodec.parseMysteryBox(probe.buildPayload(1)) ?: continue
                assertFalse(probe.label, !view.line2.isNullOrEmpty() && view.line1.isNullOrEmpty())
            }
        }
    }

    @Test
    fun noLiveOrMenuFrameCombinesContentIconWithSecondLine() {
        for (config in allConfigs) {
            for (probe in plan(config)) {
                val view = LabRawFrameCodec.parseMysteryBox(probe.buildPayload(1)) ?: continue
                assertFalse(
                    "${probe.label} pairs icon ${view.contentIconId} with line 2",
                    view.contentIconId != 0 && !view.line2.isNullOrEmpty()
                )
            }
        }
    }

    @Test
    fun textGraphicsFieldsStayWithinThirtyUtf8Bytes() {
        val probes = plan(LabRunConfig()).filter { it.suite == LabSuiteId.TEXT_GRAPHICS }
        assertEquals(24, probes.size)
        var fieldsChecked = 0
        for (probe in probes) {
            val payload = probe.buildPayload(1)
            val fields = LabRawFrameCodec.parseMysteryBox(payload)?.let { listOf(it.header, it.line1, it.line2) }
                ?: listOf(LabRawFrameCodec.parsePopUp(payload)?.text)
            for (field in fields.filterNotNull()) {
                fieldsChecked++
                val size = field.toByteArray(Charsets.UTF_8).size
                assertTrue("${probe.label}: '$field' is $size B", size <= 30)
            }
        }
        assertTrue(fieldsChecked > 40)
    }

    @Test
    fun graphicsCardsCarryTheUnicodeBarsVerbatim() {
        val texts = plan(LabRunConfig()).filter { it.suite == LabSuiteId.TEXT_GRAPHICS }
            .mapNotNull { LabRawFrameCodec.parseMysteryBox(it.buildPayload(1)) }
            .flatMap { listOf(it.line1, it.line2) }
        for (expected in listOf("█▓▒░▏▎▍▌▋▊", "▁▂▃▄▅▆▇█", "[###---]", "A\nB", "A\rB", "A\tB", "NFC Café", "NFD Café")) {
            assertTrue("missing $expected", expected in texts)
        }
    }

    @Test
    fun recommendedCoversAllKnownCenterIdsInEverySlot() {
        val probes = plan(LabRunConfig(profile = LabProfile.RECOMMENDED))
        for (slot in listOf("LIVE_CONTENT", "MENU_CONTENT", "POPUP_ICON")) {
            val atlasIds = probes.filter {
                it.slot == slot && it.suite in setOf(LabSuiteId.ATLAS_SEED, LabSuiteId.ATLAS_KNOWN_REST)
            }.mapNotNull { it.iconId }.toSet()
            assertEquals(slot, (1..123).toSet(), atlasIds)
        }
        val seed = probes.filter { it.suite == LabSuiteId.ATLAS_SEED && it.iconId != null }.map { it.iconId }.toSet()
        assertEquals(LabProbeCatalog.SEED_IDS.toSet(), seed)
    }

    @Test
    fun quickLeavesTheRestOfTheAtlasOut() {
        val probes = plan(LabRunConfig(profile = LabProfile.QUICK))
        assertTrue(probes.none { it.suite == LabSuiteId.ATLAS_KNOWN_REST })
        assertTrue(probes.none { it.suite.name.startsWith("OPT_") })
    }

    @Test
    fun atlasUnknownCoversEveryUnnamedId() {
        val probes = plan(LabRunConfig(profile = LabProfile.QUICK, extensions = setOf(LabExtension.ATLAS_UNKNOWN)))
            .filter { it.suite == LabSuiteId.OPT_ATLAS_UNKNOWN }
        for (slot in listOf("LIVE_CONTENT", "MENU_CONTENT", "POPUP_ICON")) {
            assertEquals((124..255).toSet(), probes.filter { it.slot == slot }.mapNotNull { it.iconId }.toSet())
        }
        val atlasCenters = probes.filter { it.iconId != null }
        assertTrue(atlasCenters.all { LabRawFrameCodec.parseMysteryBox(it.buildPayload(1))?.let { v -> v.line1 == null && v.line2 == null } ?: true })
    }

    @Test
    fun atlasCentersCarryNoTextAndTheCodeInTheHeader() {
        val probes = plan(LabRunConfig()).filter { it.suite == LabSuiteId.ATLAS_SEED && it.iconId != null && !it.isPopup }
        assertEquals(48, probes.size)
        for (probe in probes) {
            val view = LabRawFrameCodec.parseMysteryBox(probe.buildPayload(1))!!
            assertEquals(probe.iconId, view.contentIconId)
            assertEquals(null, view.line1)
            assertEquals(null, view.line2)
            assertTrue(view.header!!.endsWith("%03d".format(probe.iconId)))
        }
    }

    @Test
    fun blankControlsCarryABlankTokenAndOnlyThemDo() {
        for (config in allConfigs) {
            for (probe in plan(config)) {
                val hasToken = tokens(probe.label).any { it in blankTokens }
                assertEquals(probe.label, probe.isBlankControl, hasToken)
            }
        }
        val atlasBlanks = plan(LabRunConfig()).filter { it.suite == LabSuiteId.ATLAS_SEED && it.isBlankControl }
        assertEquals(2, atlasBlanks.size)
    }

    @Test
    fun suiteSizesMatchTheStagedBudget() {
        val quick = plan(LabRunConfig(profile = LabProfile.QUICK)).groupingBy { it.suite }.eachCount()
        val expected = mapOf(
            LabSuiteId.SYNC_ANCHORS to 9,
            LabSuiteId.GEOMETRY_LM to 24,
            LabSuiteId.POPUP_NATIVE to 20,
            LabSuiteId.TEXT_GRAPHICS to 24,
            LabSuiteId.LIMITS_NOMINAL to 24,
            LabSuiteId.PALETTE_TINTS to 31,
            LabSuiteId.INDICATORS_CORE to 10,
            LabSuiteId.ATLAS_SEED to 96 + 2,
            LabSuiteId.ACTIONS_PACKED to 25,
            LabSuiteId.CADENCE_5_10HZ to 104
        )
        assertEquals(expected, quick)
        assertEquals(LabProfile.QUICK.nominalTx + 2, quick.values.sum())

        val recommended = plan(LabRunConfig(profile = LabProfile.RECOMMENDED))
        assertEquals(396 + 2, recommended.count { it.suite == LabSuiteId.ATLAS_KNOWN_REST })
        assertEquals(LabProfile.RECOMMENDED.nominalTx + 4, recommended.size)

        val extended = plan(LabRunConfig(profile = LabProfile.QUICK, extensions = LabExtension.entries.toSet()))
            .groupingBy { it.suite }.eachCount()
        assertEquals(4, extended[LabSuiteId.OPT_ANIMATION])
        assertEquals(24, extended[LabSuiteId.OPT_LIMITS_OVER])
        assertEquals(14, extended[LabSuiteId.OPT_INDICATORS_RESERVED])
        assertEquals(528 + 2, extended[LabSuiteId.OPT_ATLAS_UNKNOWN])
        assertEquals(15, extended[LabSuiteId.OPT_COLORS_UNASSIGNED])
        assertEquals(52, extended[LabSuiteId.OPT_ACTIONS_SAMPLE])
    }

    @Test
    fun extensionsStayOffByDefault() {
        assertEquals(emptySet<LabExtension>(), LabRunConfig().extensions)
        assertTrue(plan(LabRunConfig()).none { it.suite.name.startsWith("OPT_") })
    }

    @Test
    fun openingBannerAndEightAnchorsFrameTheRun() {
        val probes = plan(LabRunConfig(profile = LabProfile.QUICK))
        val banner = probes.first()
        assertEquals(LabProbeCatalog.SYNC_BANNER_MS, banner.dwellMs)
        val view = LabRawFrameCodec.parseMysteryBox(banner.buildPayload(1))!!
        assertEquals("OPENSAB LAB", view.header)
        assertEquals("RUN 1234", view.line1)
        assertEquals("SYNC 00:00", view.line2)
        assertEquals(0, view.contentIconId)

        val anchors = probes.filter { it.label.startsWith("ANCHOR") }
        assertEquals((1..8).map { "R1234 A%02d".format(it) }, anchors.map { it.anchorCode })
        assertTrue(anchors.all { it.dwellMs == LabProbeCatalog.ANCHOR_MS })
        assertEquals("the closing anchor is the last write", anchors.last(), probes.last())
    }

    @Test
    fun indicatorsCoreWalksTheKnownBitsOnAStillScreen() {
        val masks = plan(LabRunConfig()).filter { it.suite == LabSuiteId.INDICATORS_CORE }
            .map { it.buildPayload(1) }
        assertTrue(masks.all { it.size == 4 && it[0] == 0x03.toByte() && it[2] == 0x00.toByte() })
        assertEquals(LabProbeCatalog.INDICATOR_CORE_MASKS, masks.map { it[3].toInt() and 0xFF })
    }

    @Test
    fun reservedIndicatorsCarryRawHighBytes() {
        val frames = plan(LabRunConfig(extensions = setOf(LabExtension.INDICATORS_RESERVED)))
            .filter { it.suite == LabSuiteId.OPT_INDICATORS_RESERVED }
            .map { (it.buildPayload(1)[2].toInt() and 0xFF) to (it.buildPayload(1)[3].toInt() and 0xFF) }
        assertTrue((0x80 to 0x00) in frames)
        assertTrue((0xFF to 0x80) in frames)
        assertTrue((0x00 to 0xFF) in frames)
        assertEquals(0x00 to 0x00, frames.last())
    }

    @Test
    fun overContractLengthsAreKeptWholeOnlyInTheOptInBlock() {
        val nominal = plan(LabRunConfig()).filter { it.suite == LabSuiteId.LIMITS_NOMINAL }
        assertTrue(nominal.all { it.buildPayload(1).fieldLengths().all { n -> n <= 90 } })
        val over = plan(LabRunConfig(extensions = setOf(LabExtension.LIMITS_OVER)))
            .filter { it.suite == LabSuiteId.OPT_LIMITS_OVER }
        val lengths = over.flatMap { it.buildPayload(1).fieldLengths() }
        assertTrue(60 in lengths)
        assertTrue(120 in lengths)
    }

    @Test
    fun cadenceNeverRepeatsANeighbourWithinABlock() {
        val cadence = plan(LabRunConfig()).filter { it.suite == LabSuiteId.CADENCE_5_10HZ && !it.label.endsWith("CONTROL") }
        assertEquals(96, cadence.size)
        cadence.chunked(LabProbeCatalog.CADENCE_FRAMES).forEach { block ->
            val payloads = block.map { it.buildPayload(1).toList() }
            payloads.zipWithNext().forEach { (a, b) -> assertTrue(block.first().label, a != b) }
            assertTrue(block.all { it.dwellMs == LabProbeCatalog.CADENCE_5HZ_MS || it.dwellMs == LabProbeCatalog.CADENCE_10HZ_MS })
        }
    }

    @Test
    fun colorsUnassignedOnlyPaintsAndNeverAssigns() {
        val probes = plan(LabRunConfig(extensions = setOf(LabExtension.COLORS_UNASSIGNED)))
            .filter { it.suite == LabSuiteId.OPT_COLORS_UNASSIGNED }
        assertEquals((19..32).toList() + 255, probes.map { it.colorId })
        assertTrue(probes.all { it.buildPayload(1)[0] == 0x01.toByte() })
    }

    @Test
    fun popUpsAreAlwaysFollowedByADismissOutsideTheSequences() {
        for (config in allConfigs) {
            val probes = plan(config)
            val last = probes.last { it.isPopup }
            assertTrue("the last modal write is a dismiss", last.isDismiss)
            probes.filter { it.isDismiss }.forEach {
                assertEquals(listOf<Byte>(0x02, 0x07, 0x00, 0x00, 0x00), it.buildPayload(7).toList())
            }
        }
    }

    /** TLV lengths of the header and both lines, or of the POP_UP text. */
    private fun ByteArray.fieldLengths(): List<Int> {
        val texts = LabRawFrameCodec.parseMysteryBox(this)?.let { listOf(it.header, it.line1, it.line2) }
            ?: listOf(LabRawFrameCodec.parsePopUp(this)?.text)
        return texts.filterNotNull().map { it.toByteArray(Charsets.UTF_8).size }
    }
}
