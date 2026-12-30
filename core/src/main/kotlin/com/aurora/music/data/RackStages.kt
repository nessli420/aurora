package com.aurora.music.data

// a stage only sounds when the output leads back to it, so adding one also has to move the routes that end where it goes
object RackStages {
    /** a new saturation stage gets 4x, as long as the rack has room for it. */
    fun oversamplingFor(kind: RackNodeKind, rack: ProcessingRack): Int? = if (kind == RackNodeKind.SATURATION &&
        rack.nodes.filter { it.kind == RackNodeKind.SATURATION }.sumOf { it.oversampling ?: 1 } <= 12) 4 else null

    fun append(rack: ProcessingRack, added: List<ProcessingRackNode>, beforeLimiter: Boolean = false): ProcessingRack {
        if (added.isEmpty()) return rack
        val last = rack.nodes.lastOrNull()
        // an output mix of just the last stage is no mix
        val mix = rack.output?.takeIf { it != listOf(RackInput(last?.id ?: RackInput.INPUT)) }
        if (beforeLimiter && last?.kind == RackNodeKind.LIMITER && (mix == null || mix.singleOrNull()?.source == last.id)) {
            return rack.copy(nodes = rack.nodes.dropLast(1) + added.first().copy(inputs = last.inputs) + added.drop(1) + last.copy(inputs = null))
        }
        if (mix == null) return rack.copy(nodes = rack.nodes + added, output = null)
        return rack.copy(nodes = rack.nodes + added.first().copy(inputs = mix) + added.drop(1), output = listOf(RackInput(added.last().id)))
    }

    // the copy follows its original and takes over everything that listened to it
    fun duplicate(rack: ProcessingRack, id: String, copyId: String, name: String): ProcessingRack {
        val index = rack.nodes.indexOfFirst { it.id == id }
        if (index < 0) return rack
        fun follow(inputs: List<RackInput>?) = inputs?.map { if (it.source == id) it.copy(source = copyId) else it }
        return rack.copy(output = follow(rack.output), nodes = rack.nodes.take(index + 1) +
            rack.nodes[index].copy(id = copyId, name = name, inputs = null) +
            rack.nodes.drop(index + 1).map { it.copy(inputs = follow(it.inputs)) })
    }
}
