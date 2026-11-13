package com.deeper1deep.instantreplay.data

/** The one selectable "how much to save" duration. Everything that shows or uses the selection reads [Prefs.saveSeconds]. */
object SaveChoice {
    val CHOICES = listOf(15, 30, 60, 120, 300)
    const val DEFAULT = 30

    fun normalize(v: Int) = if (v in CHOICES) v else DEFAULT

    /** Post-roll for a choice: 15 s always adds 5 s after the tap; the others follow Settings (-1 = use Settings). */
    fun postFor(seconds: Int) = if (seconds == 15) 5 else -1

    fun label(seconds: Int) = if (seconds < 60) "$seconds s" else "${seconds / 60} min"

    /** True for exactly the selected duration, so two choices can never both be highlighted. */
    fun isSelected(choice: Int, selected: Int) = choice == normalize(selected)
}
