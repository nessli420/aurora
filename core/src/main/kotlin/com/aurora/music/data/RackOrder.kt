package com.aurora.music.data

import kotlin.math.log10
import kotlin.math.pow

// stages can take their sound from any stage before them, so moving or removing one has to keep those routes whole
object RackOrder {
    fun sources(rack: ProcessingRack, index: Int): List<RackInput> =
        rack.nodes[index].inputs ?: listOf(RackInput(rack.nodes.getOrNull(index - 1)?.id ?: RackInput.INPUT))

    fun output(rack: ProcessingRack): List<RackInput> = rack.output ?: listOf(RackInput(rack.nodes.lastOrNull()?.id ?: RackInput.INPUT))

    // where a stage may stand: after the stages it was told to listen to and before those told to listen to it
    fun places(rack: ProcessingRack, id: String): IntRange {
        val index = rack.nodes.indexOfFirst { it.id == id }
        if (index < 0) return IntRange.EMPTY
        val first = rack.nodes[index].inputs?.maxOf { edge -> rack.nodes.indexOfFirst { it.id == edge.source } + 1 } ?: 0
        val listener = rack.nodes.indexOfFirst { node -> node.inputs?.any { it.source == id } == true }
        return first..if (listener < 0) rack.nodes.lastIndex else listener - 1
    }

    fun move(rack: ProcessingRack, id: String, to: Int): ProcessingRack {
        val from = rack.nodes.indexOfFirst { it.id == id }
        val target = to.coerceIn(places(rack, id).takeIf { from >= 0 } ?: return rack)
        if (target == from) return rack
        return rack.copy(output = mix(rack.output, rack.nodes), nodes = rack.nodes.toMutableList().apply { add(target, removeAt(from)) })
    }

    // whoever listened to the stage now listens to what went into it
    fun remove(rack: ProcessingRack, id: String): ProcessingRack {
        val index = rack.nodes.indexOfFirst { it.id == id }
        if (index < 0) return rack
        val feeds = sources(rack, index)
        val routed = rack.nodes[index].inputs
        val nodes = rack.nodes.mapIndexedNotNull { i, node ->
            when {
                i == index -> null
                i == index + 1 && node.inputs == null -> node.copy(inputs = routed?.let { serial(it, rack.nodes.getOrNull(index - 1)) })
                node.inputs?.any { it.source == id } == true ->
                    node.copy(inputs = serial(through(node.inputs, id, feeds), rack.nodes.getOrNull(if (i == index + 1) index - 1 else i - 1)))
                else -> node
            }
        }
        val output = rack.output?.let { through(it, id, feeds) } ?: routed?.takeIf { index == rack.nodes.lastIndex }
        return rack.copy(nodes = nodes, output = mix(output, nodes))
    }

    // puts a removed stage back, on its old routes where those still exist
    fun restore(rack: ProcessingRack, node: ProcessingRackNode, index: Int): ProcessingRack {
        val at = index.coerceIn(0, rack.nodes.size)
        val before = rack.nodes.take(at).map { it.id } + RackInput.INPUT
        return rack.copy(output = mix(rack.output, rack.nodes), nodes = rack.nodes.toMutableList().apply {
            add(at, node.copy(inputs = node.inputs?.takeIf { edges -> edges.all { it.source in before } }))
        })
    }

    // the stages whose sound reaches the output
    fun heard(rack: ProcessingRack): Set<String> {
        val places = rack.nodes.withIndex().associate { it.value.id to it.index }
        val found = mutableSetOf<String>()
        fun visit(edges: List<RackInput>) {
            for (edge in edges) if (edge.source in places && found.add(edge.source)) visit(sources(rack, places.getValue(edge.source)))
        }
        visit(output(rack))
        return found
    }

    // an output of just the last stage is no mix and must not stay behind when that stage moves
    private fun mix(output: List<RackInput>?, nodes: List<ProcessingRackNode>) =
        output?.takeIf { it != listOf(RackInput(nodes.lastOrNull()?.id ?: RackInput.INPUT)) }

    private fun serial(edges: List<RackInput>, above: ProcessingRackNode?) = edges.takeIf { it != listOf(RackInput(above?.id ?: RackInput.INPUT)) }

    private fun through(edges: List<RackInput>, id: String, feeds: List<RackInput>): List<RackInput> = edges.flatMap { edge ->
        if (edge.source != id) listOf(edge)
        else feeds.map { RackInput(it.source, if (edge.channel == RackChannel.STEREO) it.channel else edge.channel, it.gainDb + edge.gainDb) }
    }.groupBy { it.source to it.channel }.values.map { same ->
        val gain = if (same.size == 1) same.single().gainDb else 20 * log10(same.sumOf { 10.0.pow(it.gainDb / 20) })
        same.first().copy(gainDb = gain.coerceIn(-60.0, 12.0))
    }.take(4)
}
