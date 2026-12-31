package com.aurora.music.data

import com.aurora.music.playback.DspCoeffBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Files the way other programs write them. */
class EqImportFormatsTest {
    private fun read(text: String) = RackEqTextCodec.read(text).getOrThrow()
    private fun EqImport.reasons() = skipped.map { it.line to it.reason }
    private fun one(line: String) = read(line).also { assertEquals(line, emptyList<SkippedEqLine>(), it.skipped) }.eq.bands.single()
    private fun response(eq: ParsedEq, hz: Double) =
        eq.preampDb + eq.bands.sumOf { DspCoeffBuilder.bandMagnitudeDb(it.type, it.freqHz, it.gainDb, it.q, hz) }

    @Test fun autoEqParametricFile() {
        val file = read("Preamp: -6.1 dB\nFilter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.70\nFilter 2: ON PK Fc 180 Hz Gain -3.1 dB Q 0.59\nFilter 3: ON HSC Fc 10000 Hz Gain -1.5 dB Q 0.70\n")
        assertEquals(EqImport(ParsedEq(-6.1f, listOf(ParamBand(105f, 5.5f, .7f, BandType.LOW_SHELF), ParamBand(180f, -3.1f, .59f), ParamBand(10000f, -1.5f, .7f, BandType.HIGH_SHELF)))), file)
    }

    @Test fun rewFileWithItsHeaderAndDecimalCommas() {
        val file = read("Filter Settings file\n\nRoom EQ V5.31\nDated: 01-Jan-2024 10:00:00\n\nNotes:Left chair\n\nEqualiser: Generic\nAverage 1\n" +
            "Filter  1: ON  PK       Fc    63,8 Hz  Gain  -5,0 dB  Q  4,00\nFilter  2: ON  Modal    Fc   120,0 Hz  Gain  -3,0 dB  Q  8,000  T60 target 300 ms\nFilter  3: ON  None\n")
        assertEquals(EqImport(ParsedEq(0f, listOf(ParamBand(63.8f, -5f, 4f), ParamBand(120f, -3f, 8f)))), file)
        assertEquals("a thousands mark", ParamBand(1000f, -3f, 2f), one("Filter  1: ON  PK       Fc   1,000 Hz  Gain  -3.0 dB  Q  2.00"))
    }

    @Test fun shelvesWithASlopeKeepTheCurveOfEqualizerApo() {
        val corner = one("Filter: ON LS 6 dB Fc 100 Hz Gain 3 dB")
        assertEquals(118.85f, corner.freqHz, .01f)
        assertEquals(.4981f, corner.q, .001f)
        val middle = one("Filter: ON LSC 12 dB Fc 100 Hz Gain 3 dB")
        assertEquals(100f, middle.freqHz, 0f)
        assertEquals(.7071f, middle.q, .0001f)
        assertEquals(3.0, DspCoeffBuilder.bandMagnitudeDb(middle.type, middle.freqHz, middle.gainDb, middle.q, 10.0), .05)
        assertTrue("the middle lies below where the shelf is full", one("Filter: ON HS Fc 1 kHz Gain -4 dB").freqHz < 1000f)
    }

    @Test fun otherFiltersAndBandwidths() {
        assertEquals(1.4142f, one("Filter: ON PK Fc 100 Hz Gain 3 dB BW Oct 1").q, .0001f)
        assertEquals(ParamBand(80f, 0f, .7071f, FilterType.HIGH_PASS.code), one("Filter: ON HP Fc 80 Hz"))
        assertEquals(ParamBand(50f, 0f, 30f, FilterType.NOTCH.code), one("Filter: ON NO Fc 50 Hz"))
        assertEquals(ParamBand(1000f, -3f, 1f), one("Filter: ON PEQ Fc 1000 Hz Gain \u22123 dB Q 1"))
    }

    @Test fun channelLinesGoToTheirSide() {
        val filter = "Filter: ON PK Fc 1000 Hz Gain -3 dB Q 1"
        val file = read("Channel: L\n$filter\nChannel: R\nPreamp: -2 dB\nChannel: all\nPreamp: -3 dB\nChannel: C\n$filter")
        assertEquals(-3f, file.eq.preampDb, 0f)
        assertEquals(listOf(ParamBand(1000f, -3f, 1f)), file.eq.left)
        assertEquals("the right side is 2 dB lower", .7943, file.eq.right.single().coefficients!!.first(), .0001)
        assertEquals(emptyList<ParamBand>(), file.eq.bands)
        assertEquals(listOf(7 to EqSkipReason.CHANNEL, 8 to EqSkipReason.CHANNEL), file.reasons())
        val sides = read("Channel: L\n$filter\nChannel: R\n$filter\n$filter").eq
        assertEquals(listOf(0, 1, 2), listOf(sides.bands.size, sides.left.size, sides.right.size))
        assertEquals(sides, read(RackEqTextCodec.encode(sides)).eq)
        val rack = RackEqTextCodec.appendToRack(ProcessingRack(), sides, "Both sides").getOrThrow()
        assertEquals(listOf(RackEqChannel.LEFT, RackEqChannel.RIGHT), rack.nodes.map { it.eqChannel })
    }

    @Test fun onlyTheFirstDeviceOfAnEqualizerApoFileIsRead() {
        val phones = ParamBand(1000f, -3f, 1f); val filter = "Filter: ON PK Fc 1000 Hz Gain -3 dB Q 1"
        val file = read("Preamp: -1 dB\nDevice: Headphones\nPreamp: -6 dB\n$filter\nDevice: Speakers\nStage: capture\nChannel: L\nPreamp: -4 dB\n" +
            "Filter: ON PK Fc 200 Hz Gain 2 dB Q 1\nGraphicEQ: 20 0; 1000 3\nDevice: all\n$filter\nDevice:  HEADPHONES\n$filter")
        assertEquals(ParsedEq(-7f, listOf(phones, phones, phones)), file.eq)
        assertEquals(listOf(2 to EqSkipReason.COMMAND, 5 to EqSkipReason.COMMAND, 6 to EqSkipReason.COMMAND, 7 to EqSkipReason.SCOPE, 8 to EqSkipReason.SCOPE,
            9 to EqSkipReason.SCOPE, 10 to EqSkipReason.SCOPE, 11 to EqSkipReason.COMMAND, 13 to EqSkipReason.COMMAND), file.reasons())
    }

    @Test fun recordingAndTheOtherBranchesOfAConditionAreLeftOut() {
        fun filter(hz: Int) = "Filter: ON PK Fc $hz Hz Gain -3 dB Q 1"
        fun frequencies(vararg lines: String) = read(lines.joinToString("\n")).eq.bands.map { it.freqHz.toInt() }
        assertEquals(listOf(100, 300), frequencies("Stage: pre-mix", filter(100), "Stage: capture", filter(200), "Stage: post-mix capture", filter(300)))
        assertEquals(listOf(100, 200, 600), frequencies("If: a", filter(100), "If: b", filter(200), "Else:", filter(300), "EndIf:", "ElseIf: c", filter(400),
            "Else:", "Device: Speakers", filter(500), "EndIf:", filter(600)))
    }

    @Test fun aPointBetweenThousandsIsReadNextToDecimalCommas() {
        assertEquals(ParamBand(10_000f, -4f, .71f, BandType.HIGH_SHELF), one("Filter 5: ON HS Fc 10.000 Hz Gain -4,0 dB Q 0,71"))
        assertEquals(ParamBand(1250f, -4f, 1f), one("Filter 5: ON PK Fc 1.250 Hz Gain -4 dB Q 1,00"))
        assertEquals("three decimals", ParamBand(10_000f, -4f, 1.414f), one("Filter 5: ON PK Fc 10.000 Hz Gain -4,0 dB Q 1,414"))
        assertEquals(ParamBand(10f, -4f, .71f, BandType.HIGH_SHELF), one("Filter 5: ON HS Fc 10.000 Hz Gain -4.0 dB Q 0.71"))
        assertEquals("nothing says which one it is", 10f, one("Filter 5: ON PK Fc 10.000 Hz Gain -4 dB Q 1").freqHz, 0f)
        assertEquals(1000f, one("Filter 5: ON PK Fc 1.000 kHz Gain -4,0 dB Q 1").freqHz, 0f)
        assertEquals(1000f, one("Filter 5: ON PK Fc 1,000 kHz Gain -4 dB Q 1").freqHz, 0f)
        val curve = read("GraphicEQ: 20 0,5; 1.000 -2,5; 10.000 -6,5")
        assertEquals(-6.5, response(curve.eq, 10_000.0), .6)
        val english = read("GraphicEQ: 20.125 0; 1,000 -3; 10,000 -6")
        assertEquals("the other commas are groups too", -3.0, response(english.eq, 1000.0), .6)
        assertEquals(-6.0, response(english.eq, 20_000.0), .6)
    }

    @Test fun aGraphicCurveBecomesFiltersThatFollowIt() {
        val file = read("Preamp: -1 dB\nGraphicEQ: 20 0; 100 0; 1000 -6; 20000 -6")
        assertTrue(file.eq.bands.size in 5..31)
        for ((hz, db) in listOf(60.0 to -1.0, 316.0 to -4.0, 5000.0 to -7.0)) assertEquals("$hz Hz", db, response(file.eq, hz), .5)
        assertTrue("says how far it strays: ${file.graphicErrorDb}", file.graphicErrorDb!! in .1f..2.5f)
        assertEquals(listOf(1 to EqSkipReason.VALUES), read("GraphicEQ: 20 0; 100\nPreamp: -1 dB").reasons())
    }

    @Test fun powerampPreset() {
        val file = read("""[{"name":"HD 600","preamp":-5.5,"parametric":true,"bands":[{"type":0,"channels":0,"frequency":90,"q":0.8,"gain":4.0,"color":0},
            {"type":1,"channels":0,"frequency":10000,"q":0.6,"gain":0.0,"color":0},{"type":3,"channels":0,"frequency":1200,"q":1.5,"gain":-2.5,"color":0},
            {"type":3,"channels":1,"frequency":3000,"q":1.5,"gain":-2.5,"color":0},{"type":4,"channels":0,"frequency":60,"q":0.7,"gain":1.0,"color":0}]},{"name":"Other","bands":[]}]""")
        assertEquals(ParsedEq(-5.5f, listOf(ParamBand(90f, 4f, .8f, BandType.LOW_SHELF), ParamBand(1200f, -2.5f, 1.5f), ParamBand(60f, 1f, .7f, BandType.LOW_SHELF))), file.eq)
        assertEquals(1, file.approximated)
        assertEquals(listOf(0 to EqSkipReason.PRESET, 4 to EqSkipReason.CHANNEL), file.reasons())
    }

    @Test fun textInTheEncodingsOfWindowsPrograms() {
        val text = "# Kopfh\u00F6rer\nPreamp: -3 dB\n"
        for (bytes in listOf(text.toByteArray(), text.toByteArray(charset("windows-1252")), text.toByteArray(Charsets.UTF_16),
            byteArrayOf(0xff.toByte(), 0xfe.toByte()) + text.toByteArray(Charsets.UTF_16LE))) assertEquals(text, RackEqTextCodec.text(bytes))
    }

    @Test fun anExportCarriesSlidersAndThePreampItNeeds() {
        val cut = ParamBand(100f, -3f, 1f)
        val node = ProcessingRackNode(UUID.randomUUID().toString(), "EQ", RackNodeKind.EQ,
            audio = AudioPrefs(dspGraphicBands = List(10) { if (it == 5) 6f else 0f }, dspParametric = listOf(cut)))
        val exported = RackEqTextCodec.exported(node)
        assertEquals(listOf(6f, -3f), exported.bands.map { it.gainDb })
        assertTrue("${exported.preampDb}", exported.preampDb in -6.2f..-5.8f)
        assertEquals(exported, read(RackEqTextCodec.encode(exported)).eq)
        assertEquals(0f, RackEqTextCodec.exported(node.copy(audio = AudioPrefs(dspGraphicBands = emptyList(), dspParametric = listOf(cut)))).preampDb, 0f)
    }
}
