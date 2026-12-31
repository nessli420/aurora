package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class RackOrderTest {
    private fun id(name: String) = UUID.nameUUIDFromBytes(name.toByteArray()).toString()
    private fun stage(name: String, vararg inputs: RackInput) = ProcessingRackNode(id(name), name, RackNodeKind.GAIN, inputs = inputs.toList().ifEmpty { null })
    private fun from(name: String, channel: RackChannel = RackChannel.STEREO, gain: Double = 0.0) = RackInput(if (name == "in") RackInput.INPUT else id(name), channel, gain)
    private fun rack(vararg nodes: ProcessingRackNode, output: List<RackInput>? = null) = ProcessingRack(nodes = nodes.toList(), output = output)
    private fun ProcessingRack.names() = nodes.map { it.name }.joinToString("")

    @Test fun aSerialStageMovesAnywhere() {
        val rack = rack(stage("a"), stage("b"), stage("c"))
        assertEquals(0..2, RackOrder.places(rack, id("b")))
        assertEquals("bca", RackOrder.move(rack, id("a"), 2).names())
        assertEquals("cab", RackOrder.move(rack, id("c"), -4).names())
        assertEquals(rack, RackOrder.move(rack, "gone", 1))
    }

    @Test fun aRoutedStageStaysBetweenItsNeighbours() {
        val rack = rack(stage("a"), stage("b"), stage("c", from("a"), from("b")), stage("d"))
        assertEquals(2..3, RackOrder.places(rack, id("c")))
        assertEquals(0..1, RackOrder.places(rack, id("a")))
        rack.nodes.forEach { node -> (0..3).forEach { ProcessingRackCodec.validate(RackOrder.move(rack, node.id, it)) } }
        assertEquals("abdc", RackOrder.move(rack, id("c"), 0).let { RackOrder.move(it, id("c"), 3) }.names())
    }

    @Test fun theOutputFollowsTheLastPlaceAndNotTheStage() {
        val moved = RackOrder.move(rack(stage("a"), stage("b"), output = listOf(from("b"))), id("b"), 0)
        assertNull(moved.output)
        assertEquals(setOf(id("a"), id("b")), RackOrder.heard(moved))
    }

    @Test fun removingAStageHandsItsSourcesOn() {
        val rack = rack(stage("a"), stage("b", from("in", RackChannel.LEFT, -3.0)), stage("c"), stage("d", from("b", gain = -2.0), from("a")),
            output = listOf(from("d"), from("b")))
        val left = ProcessingRackCodec.validate(RackOrder.remove(rack, id("b")))
        assertEquals("acd", left.names())
        assertEquals(listOf(from("in", RackChannel.LEFT, -3.0)), left.nodes[1].inputs)
        assertEquals(listOf(from("in", RackChannel.LEFT, -5.0), from("a")), left.nodes[2].inputs)
        assertEquals(listOf(from("d"), from("in", RackChannel.LEFT, -3.0)), left.output)
        assertEquals(rack, RackOrder.restore(rack.copy(nodes = rack.nodes.drop(1)), rack.nodes[0], 0))
    }

    @Test fun removingAPlainStageLeavesAPlainRack() {
        val rack = rack(stage("a"), stage("b"), stage("c", from("b")))
        assertEquals(rack(stage("a"), stage("c")), RackOrder.remove(rack, id("b")))
        val mixed = rack(stage("a"), stage("b", from("in")), stage("c", from("a"), from("b")))
        assertEquals(listOf(from("a"), from("b")), RackOrder.remove(mixed, id("c")).output)
        rack.nodes.forEach { ProcessingRackCodec.validate(RackOrder.remove(rack, it.id)) }
    }

    @Test fun twoWaysToTheSameSourceAddUp() {
        val rack = rack(stage("a"), stage("b", from("a")), stage("c", from("a"), from("b")))
        assertEquals(6.02, RackOrder.remove(rack, id("b")).nodes[1].inputs!!.single().gainDb, 0.01)
    }

    @Test fun onlyWhatReachesTheOutputIsHeard() {
        val rack = rack(stage("a"), stage("b"), stage("c", from("a")))
        assertEquals(setOf(id("a"), id("c")), RackOrder.heard(rack))
        assertEquals(emptySet<String>(), RackOrder.heard(rack.copy(output = listOf(from("in")))))
    }
}
