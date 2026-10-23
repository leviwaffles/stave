package com.stave.notation.model

/**
 * Unlimited undo and redo. Each step remembers the score before and after; because scores are
 * immutable and share unchanged structure, keeping every version costs little.
 *
 * Coalescing: commands sent with the same [coalesceKey] within [coalesceWindowMs] of each other
 * merge into one undo step (e.g. pressing Octave up three times on the same note).
 */
class History(initial: Score, private val coalesceWindowMs: Long = 1_500) {
    private class Step(val before: Score, var after: Score, val label: String, val key: String?, var at: Long)

    private val done = ArrayList<Step>()
    private val undone = ArrayList<Step>()

    var score: Score = initial
        private set

    val canUndo get() = done.isNotEmpty()
    val canRedo get() = undone.isNotEmpty()
    val undoLabel: String? get() = done.lastOrNull()?.label
    val redoLabel: String? get() = undone.lastOrNull()?.label
    val depth get() = done.size

    /** Applies [command]. Returns the new score; throws (leaving everything unchanged) if the command is invalid. */
    fun execute(command: Command, coalesceKey: String? = null, now: Long = System.currentTimeMillis()): Score {
        val before = score
        val after = command.apply(before)
        val top = done.lastOrNull()
        if (coalesceKey != null && top != null && top.key == coalesceKey && (coalesceKey.startsWith("+") || now - top.at <= coalesceWindowMs)) {
            top.after = after
            top.at = now
        } else {
            done += Step(before, after, command.label, coalesceKey, now)
        }
        undone.clear()
        score = after
        return after
    }

    fun undo(): Score? {
        val step = done.removeLastOrNull() ?: return null
        undone += step
        score = step.before
        return score
    }

    fun redo(): Score? {
        val step = undone.removeLastOrNull() ?: return null
        done += step
        score = step.after
        return score
    }
}
