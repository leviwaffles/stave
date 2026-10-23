package com.stave.notation.model

/** Built-in example music (public domain), offered when starting a new score. */
object Samples {
    /** The first eight bars of the "Ode to Joy" melody (Beethoven, Symphony No. 9), in D major. */
    fun odeToJoy(ids: IdSource): Score {
        val base = Scores.singleStaff(
            ids,
            ScoreInfo(title = "Ode to Joy", composer = "Ludwig van Beethoven"),
            key = KeySignature(2),
            time = TimeSignature.FOUR_FOUR,
            tempo = Tempo(108, text = "Allegro assai"),
            measures = 8,
        )
        val staff = base.parts[0].staves[0].id
        val q = Duration(DurationType.QUARTER)
        val dq = Duration(DurationType.QUARTER, 1)
        val e = Duration(DurationType.EIGHTH)
        val h = Duration(DurationType.HALF)
        fun n(step: Step, d: Duration, octave: Int = 4): Event {
            val key = KeySignature(2)
            return Chord(ids.next(), d, listOf(Note(ids.next(), Pitch(step, key.alterFor(step), octave))))
        }
        val bars = listOf(
            listOf(n(Step.F, q), n(Step.F, q), n(Step.G, q), n(Step.A, q)),
            listOf(n(Step.A, q), n(Step.G, q), n(Step.F, q), n(Step.E, q)),
            listOf(n(Step.D, q), n(Step.D, q), n(Step.E, q), n(Step.F, q)),
            listOf(n(Step.F, dq), n(Step.E, e), n(Step.E, h)),
            listOf(n(Step.F, q), n(Step.F, q), n(Step.G, q), n(Step.A, q)),
            listOf(n(Step.A, q), n(Step.G, q), n(Step.F, q), n(Step.E, q)),
            listOf(n(Step.D, q), n(Step.D, q), n(Step.E, q), n(Step.F, q)),
            listOf(n(Step.E, dq), n(Step.D, e), n(Step.D, h)),
        )
        return bars.foldIndexed(base) { m, s, events -> SetVoice(staff, m, 0, events).apply(s) }
    }
}
