package com.swissknife.core.pipeline

/**
 * One engine invocation. All [steps] are applied in a single decode→encode pass
 * (or none at all when [streamCopy] is true).
 */
data class Pass(val engine: EngineKind, val steps: List<Step>, val streamCopy: Boolean)

/**
 * Turns a [Job] into the minimum number of [Pass]es: consecutive fusable steps on the same
 * engine are merged so the media is encoded once.
 */
object Planner {

    fun plan(job: Job): List<Pass> {
        val passes = mutableListOf<Pass>()
        var group = mutableListOf<Step>()

        fun flush() {
            if (group.isEmpty()) return
            val engine = group.first().engine
            passes += Pass(engine, group.toList(), streamCopy = canStreamCopy(engine, group))
            group = mutableListOf()
        }

        for (step in job.steps) {
            val canJoin = group.isNotEmpty() &&
                group.first().engine == step.engine &&
                step.fusable && group.all { it.fusable }
            if (!canJoin) flush()
            group += step
        }
        flush()
        return passes
    }

    /**
     * Stream copy is possible when nothing touches pixels or samples: only trims and
     * container-only converts. The executor still has to confirm trims land on keyframes
     * (or fall back to re-encoding the edges).
     */
    fun canStreamCopy(engine: EngineKind, steps: List<Step>): Boolean =
        engine == EngineKind.MEDIA3 && steps.all { it is Step.Trim || (it is Step.Convert && it.isContainerOnly) }

    /** Collapse successive trims (each relative to the previous result) into one absolute range. */
    fun effectiveTrim(steps: List<Step>): Step.Trim? =
        steps.filterIsInstance<Step.Trim>().reduceOrNull { acc, next ->
            val start = acc.startMs + next.startMs
            val end = minOf(acc.startMs + next.endMs, acc.endMs)
            Step.Trim(start, maxOf(end, start + 1))
        }
}
