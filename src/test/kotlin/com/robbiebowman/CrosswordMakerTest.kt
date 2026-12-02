package com.robbiebowman

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class CrosswordMakerTest {

    companion object {
        private val dictionary = CrosswordDictionary.default
    }

    private fun grid(vararg rows: String): Crossword =
        rows.map { row -> row.map { if (it == '#') ' ' else it }.toTypedArray() }.toTypedArray()

    private fun allWords(puzzle: Crossword): List<String> {
        val (across, down) = WordIsolator.getWords(puzzle)
        return (across + down).map { it.word }
    }

    private fun blocks(puzzle: Crossword): Int = puzzle.sumOf { row -> row.count { it == ' ' } }

    /** Checks the fill keeps [template]'s letters, fills every empty cell (or, with [blocksAllowed], blocks it). */
    private fun assertValidFill(
        puzzle: Crossword,
        template: Crossword,
        allowedExtraWords: Set<String> = emptySet(),
        blocksAllowed: Boolean = false,
    ) {
        assertEquals(template.size, puzzle.size)
        template.indices.forEach { r ->
            assertEquals(template[r].size, puzzle[r].size)
            template[r].indices.forEach { c ->
                val expected = template[r][c]
                val actual = puzzle[r][c]
                when (expected) {
                    ' ' -> assertEquals(' ', actual, "Black square at $r,$c was changed")
                    '.' -> assertTrue(actual in 'a'..'z' || (blocksAllowed && actual == ' '), "Cell $r,$c wasn't filled: '$actual'")
                    else -> assertEquals(expected.lowercaseChar(), actual, "Pre-filled cell $r,$c was changed")
                }
            }
        }
        val words = allWords(puzzle)
        words.forEach { assertTrue(it in dictionary || it in allowedExtraWords, "'$it' isn't a dictionary word") }
        assertEquals(words.size, words.toSet().size, "Duplicate words in $words")
    }

    /** Every white cell is in an across and a down word of at least [minLength], and white cells are connected. */
    private fun assertAmericanStyle(puzzle: Crossword, minLength: Int = 3) {
        val height = puzzle.size
        val width = puzzle[0].size
        fun runLength(r: Int, c: Int, dr: Int, dc: Int): Int {
            var length = 1
            var (rr, cc) = r - dr to c - dc
            while (rr in 0 until height && cc in 0 until width && puzzle[rr][cc] != ' ') { length++; rr -= dr; cc -= dc }
            rr = r + dr; cc = c + dc
            while (rr in 0 until height && cc in 0 until width && puzzle[rr][cc] != ' ') { length++; rr += dr; cc += dc }
            return length
        }
        val white = (0 until height).flatMap { r -> (0 until width).map { c -> r to c } }.filter { (r, c) -> puzzle[r][c] != ' ' }
        white.forEach { (r, c) ->
            assertTrue(runLength(r, c, 0, 1) >= minLength, "Cell $r,$c has a short across run")
            assertTrue(runLength(r, c, 1, 0) >= minLength, "Cell $r,$c has a short down run")
        }
        val seen = mutableSetOf(white.first())
        val queue = ArrayDeque(listOf(white.first()))
        while (queue.isNotEmpty()) {
            val (r, c) = queue.removeFirst()
            listOf(r - 1 to c, r + 1 to c, r to c - 1, r to c + 1)
                .filter { it in white && it !in seen }
                .forEach { seen.add(it); queue.addLast(it) }
        }
        assertEquals(white.size, seen.size, "White cells aren't all connected")
    }

    @Test
    fun `default puzzles are valid 5x5 grids with added black squares`() {
        val maker = CrosswordMaker(Random(1), dictionary)
        repeat(20) {
            val puzzle = assertNotNull(maker.createCrossword())
            assertEquals(5, puzzle.size)
            assertValidFill(puzzle, CrosswordMaker.emptyGrid(5), blocksAllowed = true)
            assertAmericanStyle(puzzle)
            assertTrue(blocks(puzzle) <= 5, "Too many black squares")
        }
    }

    @Test
    fun `adds black squares where words fit`() {
        // The only way to fill a 4x4 with these words is a 3x3 block of them in a corner, the rest black.
        val words = listOf("abc", "def", "ghi", "adg", "beh", "cfi")
        val maker = CrosswordMaker(Random(1), CrosswordDictionary.of(words))
        val puzzle = assertNotNull(maker.createCrossword(CrosswordMaker.emptyGrid(4), blockRules = BlockRules(maxBlocks = 7)))
        assertEquals(7, blocks(puzzle))
        assertEquals(words.toSet(), allWords(puzzle).toSet())
        assertAmericanStyle(puzzle)

        // With too few black squares allowed there's no fill.
        assertNull(maker.createCrossword(CrosswordMaker.emptyGrid(4), blockRules = BlockRules(maxBlocks = 6)))
    }

    @Test
    fun `adds blocks around existing ones, even in a grid they already split`() {
        // The given black squares already cut the grid in two, so connectivity can't be required, and the
        // open bottom row can only be filled as two 3-letter words either side of another black square.
        val words = listOf("abc", "def", "ghi", "jkl", "mno", "pqr", "adg", "beh", "cfi", "jmp", "knq", "lor")
        val maker = CrosswordMaker(Random(2), CrosswordDictionary.of(words))
        val template = grid("...#...", "...#...", ".......")
        assertNull(maker.createCrossword(template, blockRules = BlockRules()), "Should refuse to disconnect the grid")
        val split = grid("...#...", "...#...", "...#...")
        val puzzle = assertNotNull(maker.createCrossword(split, blockRules = BlockRules()))
        assertEquals(words.toSet(), allWords(puzzle).toSet())
    }

    @Test
    fun `fills a 7x7 grid`() {
        val puzzle = assertNotNull(CrosswordMaker(Random(6), dictionary).createCrossword(CrosswordMaker.emptyGrid(7), blockRules = BlockRules()))
        assertValidFill(puzzle, CrosswordMaker.emptyGrid(7), blocksAllowed = true)
        assertAmericanStyle(puzzle)
        assertTrue(blocks(puzzle) <= 10)
    }

    @Test
    fun `symmetric rule keeps black squares symmetric`() {
        val maker = CrosswordMaker(Random(4), dictionary)
        repeat(5) {
            val puzzle = assertNotNull(maker.createCrossword(CrosswordMaker.emptyGrid(5), blockRules = BlockRules(symmetric = true)))
            puzzle.indices.forEach { r ->
                puzzle[r].indices.forEach { c ->
                    assertEquals(puzzle[r][c] == ' ', puzzle[4 - r][4 - c] == ' ', "Asymmetric at $r,$c")
                }
            }
            assertAmericanStyle(puzzle)
        }
    }

    @Test
    fun `fills larger grids`() {
        val maker = CrosswordMaker(Random(5), dictionary)
        val puzzle = assertNotNull(maker.createCrossword(CrosswordMaker.emptyGrid(6), blockRules = BlockRules()))
        assertValidFill(puzzle, CrosswordMaker.emptyGrid(6), blocksAllowed = true)
        assertAmericanStyle(puzzle)
    }

    @Test
    fun `fills an open 5x5 grid as given`() {
        val template = grid(".....", ".....", ".....", ".....", ".....")
        val puzzle = assertNotNull(CrosswordMaker(Random(7), dictionary).createCrossword(template))
        assertValidFill(puzzle, template)
    }

    @Test
    fun `same seed gives the same puzzle`() {
        val a = CrosswordMaker(Random(99), dictionary).createCrossword()
        val b = CrosswordMaker(Random(99), dictionary).createCrossword()
        assertTrue(a.contentDeepEquals(b))
    }

    @Test
    fun `keeps pre-filled letters, accepting either case`() {
        val template = grid("#C...", ".....", "..T..", ".....", "....#")
        val puzzle = assertNotNull(CrosswordMaker(Random(3), dictionary).createCrossword(template))
        assertValidFill(puzzle, template)
    }

    @Test
    fun `keeps pre-filled letters and black squares when adding blocks`() {
        val template = grid("#....", ".....", "..Z..", ".....", ".....")
        val puzzle = assertNotNull(CrosswordMaker(Random(3), dictionary).createCrossword(template, blockRules = BlockRules()))
        assertValidFill(puzzle, template, blocksAllowed = true)
        assertAmericanStyle(puzzle)
    }

    @Test
    fun `accepts complete words in the input that aren't in the dictionary`() {
        val template = grid("zxqvw", ".....", ".....", ".....", ".....")
        // Every column would have to start with one of these letters; a solution may or may not exist,
        // but we must not crash and anything returned must keep the given row.
        val puzzle = CrosswordMaker(Random(3), dictionary).createCrossword(template, 5.seconds)
        if (puzzle != null) assertValidFill(puzzle, template, allowedExtraWords = setOf("zxqvw"))
    }

    @Test
    fun `does not modify the input grid`() {
        val template = grid(".....", ".....", ".....", ".....", ".....")
        val copy = template.map { it.copyOf() }.toTypedArray()
        CrosswordMaker(Random(5), dictionary).createCrossword(template, blockRules = BlockRules())
        assertTrue(template.contentDeepEquals(copy))
    }

    @Test
    fun `returns null quickly for an impossible grid`() {
        val start = System.nanoTime()
        val puzzle = CrosswordMaker(Random(1), dictionary).createCrossword(grid("qqqq.", ".....", ".....", ".....", "....."))
        assertNull(puzzle)
        assertTrue(System.nanoTime() - start < 5_000_000_000, "Took too long to give up")
    }

    @Test
    fun `respects the timeout`() {
        val maker = CrosswordMaker(Random(1), dictionary)
        val start = System.nanoTime()
        // An open 8x8 with no black squares is far too hard to fill, so this runs until the timeout.
        assertNull(maker.createCrossword(CrosswordMaker.emptyGrid(8), timeout = 1.seconds))
        val elapsed = (System.nanoTime() - start) / 1_000_000_000.0
        assertTrue(elapsed in 0.9..3.0, "Took ${elapsed}s")
    }

    @Test
    fun `does not reuse a word`() {
        // Every 2x2 fill from these words repeats one (e.g. ab/ba reads the same across and down).
        val symmetric = CrosswordDictionary.of(listOf("ab", "ba", "aa", "bb"))
        assertNull(CrosswordMaker(Random(1), symmetric).createCrossword(grid("..", "..")))

        // With one asymmetric option available, that's the fill we must get.
        val tiny = CrosswordDictionary.of(listOf("ab", "ba", "aa", "bb", "cd", "ac", "bd"))
        val puzzle = assertNotNull(CrosswordMaker(Random(1), tiny).createCrossword(grid("..", "..")))
        assertEquals(4, allWords(puzzle).toSet().size, "Got ${allWords(puzzle)}")
    }

    @Test
    fun `rejects ragged or invalid grids`() {
        val maker = CrosswordMaker(Random(1), dictionary)
        assertFailsWith<IllegalArgumentException> { maker.createCrossword(grid(".....", "....")) }
        assertFailsWith<IllegalArgumentException> { maker.createCrossword(grid("..?..", ".....")) }
        assertFailsWith<IllegalArgumentException> { maker.createCrossword(arrayOf()) }
    }

    @Test
    fun `is safe to share between threads`() {
        val maker = CrosswordMaker(Random(1), dictionary)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val results = pool.invokeAll((1..8).map { Callable { maker.createCrossword() } })
                .map { it.get(60, TimeUnit.SECONDS) }
            results.forEach { puzzle ->
                assertNotNull(puzzle)
                val words = allWords(puzzle)
                words.forEach { assertTrue(it in dictionary) }
                assertEquals(words.size, words.toSet().size)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `luby sequence`() {
        assertEquals(listOf<Long>(1, 1, 2, 1, 1, 2, 4, 1, 1, 2, 1, 1, 2, 4, 8), (1..15).map { CrosswordMaker.luby(it) })
    }

    @Test
    fun `dictionary includes crossword vocabulary`() {
        assertTrue(dictionary.size > 10_000)
        assertTrue("about" in dictionary)
        listOf("msg", "bbking", "oprah", "nasa", "ikea").forEach { assertTrue(it in dictionary, "Missing '$it'") }
        assertContentEquals(listOf("about"), dictionary.matching("about"))
        assertTrue(dictionary.matching("a.o.t").contains("about"))
        assertEquals(dictionary.matching("..a..").size, dictionary.count("..a.."))
        assertEquals(dictionary.matching(".....").size, dictionary.count("....."))
        assertEquals(0, dictionary.count("zzzzz"))
        assertTrue(dictionary.score("oprah") > dictionary.score("ene"))
    }

    @Test
    fun `dictionary leaves out low scores and blocked words`() {
        assertFalse("ort" in dictionary) // Scores 40.
        val lenient = CrosswordDictionary(40)
        assertTrue("ort" in lenient)
        assertFalse("shit" in lenient) // Scores 40, but blocklisted.
        assertTrue("wonky" in dictionary) // Scores below 50, but allowlisted.
        assertTrue("wonky" in CrosswordDictionary(90))
    }
}
