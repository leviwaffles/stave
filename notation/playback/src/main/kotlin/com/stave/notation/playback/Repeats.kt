package com.stave.notation.playback

import com.stave.notation.model.Barline
import com.stave.notation.model.Jump
import com.stave.notation.model.Marker
import com.stave.notation.model.Score

/**
 * The order bars are played in: repeats taken, endings chosen by pass, D.C./D.S. followed to Fine
 * or the coda. After a D.C. or D.S. repeats are not taken again and the last ending is played,
 * as most players do.
 */
object Repeats {
    /** A safety stop for scores whose jumps could otherwise loop forever. */
    const val MAX_BARS = 20_000

    fun unroll(score: Score): List<Int> {
        val ms = score.measures
        val n = ms.size
        val order = ArrayList<Int>()
        val repeatsTaken = IntArray(n)
        val jumpsTaken = HashSet<Int>()
        val segno = ms.indexOfFirst { it.marker == Marker.SEGNO }
        val hasFine = ms.any { it.jump == Jump.FINE }

        var i = 0
        var pass = 1
        var repeatStart = 0
        var arrivedByRepeat = false
        var afterJump = false
        var stopAtFine = false
        var toCoda = false
        var voltaFrom = -1
        var voltaUntil = -1
        var previous = -1

        fun isRepeatEnd(b: Barline) = b == Barline.REPEAT_END || b == Barline.REPEAT_BOTH

        while (i in 0 until n && order.size < MAX_BARS) {
            val info = ms[i]
            if (info.startRepeat && !arrivedByRepeat && !afterJump) { repeatStart = i; pass = 1 }
            arrivedByRepeat = false

            val volta = info.volta
            if (volta != null) {
                val last = minOf(n - 1, i + volta.length - 1)
                // After a jump, play only the final ending (the one not closed by a repeat sign).
                val play = if (afterJump) !isRepeatEnd(ms[last].endBarline) else pass in volta.numbers
                if (!play) { i = last + 1; continue }
                voltaFrom = i; voltaUntil = last + 1
            }

            // Leaving the endings of a finished repeat: the next repeat counts its passes afresh.
            val inVolta = i in voltaFrom until voltaUntil
            val wasInVolta = previous in voltaFrom until voltaUntil
            if (!inVolta && wasInVolta && i == previous + 1 && !afterJump) { pass = 1; repeatStart = i }

            order += i
            previous = i

            if (!afterJump && isRepeatEnd(info.endBarline)) {
                if (repeatsTaken[i] < info.repeatTimes - 1) {
                    repeatsTaken[i]++
                    pass++
                    i = repeatStart
                    arrivedByRepeat = true
                    continue
                }
                if (volta == null) { pass = 1; repeatStart = i + 1 }
            }
            if (info.endBarline == Barline.REPEAT_BOTH && !afterJump && repeatsTaken[i] >= info.repeatTimes - 1) repeatStart = i + 1

            when (info.jump) {
                Jump.FINE -> if (stopAtFine) break
                Jump.TO_CODA -> if (toCoda) {
                    val coda = (i + 1 until n).firstOrNull { ms[it].marker == Marker.CODA }
                        ?: ms.indexOfFirst { it.marker == Marker.CODA }.takeIf { it >= 0 }
                    if (coda != null) { toCoda = false; i = coda; previous = -1; continue }
                }
                Jump.DC, Jump.DC_AL_FINE, Jump.DC_AL_CODA, Jump.DS, Jump.DS_AL_FINE, Jump.DS_AL_CODA -> if (i !in jumpsTaken) {
                    jumpsTaken += i
                    val jump = info.jump!!
                    afterJump = true
                    stopAtFine = jump == Jump.DC_AL_FINE || jump == Jump.DS_AL_FINE ||
                        ((jump == Jump.DC || jump == Jump.DS) && hasFine)
                    toCoda = jump == Jump.DC_AL_CODA || jump == Jump.DS_AL_CODA
                    val ds = jump == Jump.DS || jump == Jump.DS_AL_FINE || jump == Jump.DS_AL_CODA
                    i = if (ds && segno >= 0) segno else 0
                    previous = -1
                    continue
                }
                null -> Unit
            }
            i++
        }
        return order
    }
}
