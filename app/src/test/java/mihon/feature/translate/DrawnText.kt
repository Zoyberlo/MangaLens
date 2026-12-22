package mihon.feature.translate

/** A drawn page for tests: letters are H-shaped, 12 wide and 20 tall in strokes of 3, 4 apart. */
object DrawnText {

    fun letters(left: Int, top: Int, count: Int) =
        List(count) { TextBox(left + it * 16, top, left + it * 16 + 12, top + 20) }

    /** 400 by 200 pixels of [ground] with [ink] in [level]. */
    fun page(ink: List<TextBox>, ground: Int = 255, level: Int = 0): Luma {
        val values = ByteArray(400 * 200) { index ->
            val x = index % 400
            val y = index / 400
            val drawn = ink.any {
                val middle = (it.top + it.bottom) / 2
                x in it.left until it.right && y in it.top until it.bottom &&
                    (x < it.left + 3 || x >= it.right - 3 || y in middle - 1..middle + 1)
            }
            (if (drawn) level else ground).toByte()
        }
        return Luma(0, 0, 400, 200, values)
    }
}
