package dev.streamdl.app.ui.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What is expected was made with another program (python-qrcode: level L, bytes, mask 0). */
class QrTest {
    private fun draw(text: String) = Qr.encode(text)!!.map { row -> row.joinToString("") { if (it) "#" else "." } }

    private fun sum(rows: List<String>): Int = rows.joinToString("").fold(7) { n, c -> (n * 31 + (if (c == '#') 1 else 0)) and 0x7fffffff }

    @Test
    fun theAddressOfASignIn() {
        val expected = listOf(
            "#######...#...#..###..#######",
            "#.....#..#.....######.#.....#",
            "#.###.#.#..#..#.#..#..#.###.#",
            "#.###.#..#..#..#......#.###.#",
            "#.###.#..#..#....###..#.###.#",
            "#.....#...####.##.###.#.....#",
            "#######.#.#.#.#.#.#.#.#######",
            "........#..#.######..........",
            "###.#####...####.#..###...#..",
            "#.####...#.####.....#.#..#..#",
            "#..#.##...#####.....#.#...###",
            "..##.#.#.##.##.###..#.#.#..#.",
            "#..######.##..#.##.####..#.##",
            "####....#.##....#.....##.#..#",
            "#..#.##.###..#..##...###.#.##",
            "..#....#.###...####.##...#.#.",
            "...#.###.##.#...##.#####.#.##",
            ".##.#...######..##..#.#..##.#",
            "#....##...###.#..#....##...##",
            ".###.#..###.###.####.##..#.#.",
            "#....#####.#..####.######....",
            "........#.##..#.#..##...#.###",
            "#######.#....#....###.#.##.##",
            "#.....#.#..#.....##.#...##..#",
            "#.###.#.#...#...##..#####..##",
            "#.###.#..#.###..#.......#.###",
            "#.###.#.#####.#..#.#...###..#",
            "#.....#.#...###.##.##...#..#.",
            "#######.####..##.#########.##",
        )
        assertEquals(expected, draw("https://www.stremio.com/login?code=AB12"))
    }

    @Test
    fun theSmallestAndTheLargest() {
        assertEquals(21 to 1723044853, draw("a").let { it.size to sum(it) })
        assertEquals(37 to 1821466409, draw("https://www.stremio.com/register?code=" + "Z9".repeat(32)).let { it.size to sum(it) })
        assertNull(Qr.encode("x".repeat(107)))
    }
}
