package com.robbiebowman

import java.time.Instant
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * How the filler may add black squares. With rules, every white cell of the finished grid is part of an across
 * word and a down word, each at least [minWordLength] long (the usual American-style rules), and added black
 * squares never cut the grid into disconnected pieces.
 */
data class BlockRules(
    /** The most black squares the finished grid may have, counting any already there. Null means about 1 cell in 5. */
    val maxBlocks: Int? = null,
    /** The shortest word allowed. */
    val minWordLength: Int = 3,
    /** Keep the black squares symmetric under 180° rotation, as most published crosswords do. */
    val symmetric: Boolean = false,
) {
    init {
        require(minWordLength >= 2) { "minWordLength must be at least 2" }
        require(maxBlocks == null || maxBlocks >= 0) { "maxBlocks must not be negative" }
    }

    internal fun maxBlocksFor(cellCount: Int): Int = maxBlocks ?: (cellCount * DEFAULT_BLOCK_FRACTION).toInt()

    private companion object {
        /** 5 blocks in a 5x5, 7 in a 6x6, 10 in a 7x7. */
        const val DEFAULT_BLOCK_FRACTION = 0.21
    }
}

/**
 * Fills mini crossword grids with dictionary words, adding black squares where they make for a better fill.
 *
 * Grid notation: '.' is an empty cell to fill, ' ' is a black square, and a letter is a pre-filled cell.
 *
 * A single instance is safe to share between threads.
 */
class CrosswordMaker(
    private val rng: Random = Random(Instant.now().epochSecond),
    private val dictionary: CrosswordDictionary = CrosswordDictionary.default,
) {

    /**
     * Fills [initialPuzzle], or an empty 5x5 grid if none is given.
     *
     * With [blockRules] the filler may turn empty cells into black squares, so the black squares come out of
     * the fill rather than being fixed up front. That's the default when no puzzle is given; when one is, its
     * black squares are kept as they are unless rules are passed in.
     *
     * Several fills are generated and the one with the best words (and fewest added black squares) is returned.
     * Complete words already present in [initialPuzzle] are accepted even if they aren't in the dictionary,
     * but no word will appear in the finished grid twice unless it was already duplicated in the input.
     *
     * @return the filled grid (a new array; the input isn't modified), or null if no fill was found in time.
     * @throws IllegalArgumentException if [initialPuzzle] is empty, ragged, or contains unsupported characters.
     */
    fun createCrossword(
        initialPuzzle: Crossword? = null,
        timeout: Duration = DEFAULT_TIMEOUT,
        blockRules: BlockRules? = if (initialPuzzle == null) BlockRules() else null,
    ): Crossword? {
        val template = initialPuzzle ?: emptyGrid(DEFAULT_SIZE)
        CrosswordGrid.parse(template) // Validate before doing anything else.
        val start = System.nanoTime()
        val deadline = start + timeout.inWholeNanoseconds
        val comparisonDeadline = minOf(deadline, start + COMPARISON_BUDGET.inWholeNanoseconds)
        val random = synchronized(rng) { Random(rng.nextLong()) }

        // Generate a few fills and keep the best. The first fill may use the whole timeout; the extra ones
        // only get a small budget, so a hard grid doesn't take 8x as long.
        var best: Crossword? = null
        var bestScore = Double.NEGATIVE_INFINITY
        repeat(FILLS_TO_COMPARE) {
            val attemptDeadline = if (best == null) deadline else comparisonDeadline
            val fill = fill(template, blockRules, random, attemptDeadline) ?: return best
            val score = score(fill, template)
            if (score > bestScore) {
                best = fill
                bestScore = score
            }
        }
        return best
    }

    /**
     * Searches for a fill, restarting with fresh randomness when a search gets stuck. Search times are
     * heavy-tailed: most runs either finish within a few hundred steps or wander a hopeless corner for a long
     * time, so many short runs beat one long one. Budgets follow the Luby sequence (1, 1, 2, 1, 1, 2, 4, ...
     * times [RESTART_UNIT]), so some runs still get long enough to finish a genuinely hard grid.
     */
    private fun fill(template: Crossword, rules: BlockRules?, random: Random, deadline: Long): Crossword? {
        var attempt = 1
        while (System.nanoTime() < deadline) {
            val budget = RESTART_UNIT.inWholeNanoseconds * luby(attempt++)
            val attemptDeadline = minOf(deadline, System.nanoTime() + budget)
            val grid = CrosswordGrid.parse(template)
            when (CrosswordSolver(dictionary, grid, rules, random, attemptDeadline).solve()) {
                CrosswordSolver.Result.SOLVED -> return grid.toCrossword()
                CrosswordSolver.Result.IMPOSSIBLE -> return null
                CrosswordSolver.Result.TIMED_OUT -> {}
            }
        }
        return null
    }

    /**
     * Higher is better: the average word score, plus the lowest word score (a single bad entry is what makes a
     * mini feel unfair), minus a penalty for each black square added.
     */
    private fun score(puzzle: Crossword, template: Crossword): Double {
        val (across, down) = WordIsolator.getWords(puzzle)
        val scores = (across + down).map { if (it.word in dictionary) dictionary.score(it.word) else GIVEN_WORD_SCORE }
        if (scores.isEmpty()) return 0.0
        val addedBlocks = puzzle.sumOf { row -> row.count { it == CrosswordGrid.BLOCK } } -
            template.sumOf { row -> row.count { it == CrosswordGrid.BLOCK } }
        return scores.average() + scores.min() - BLOCK_PENALTY * addedBlocks
    }

    companion object {
        val DEFAULT_TIMEOUT: Duration = 30.seconds
        const val DEFAULT_SIZE = 5
        private const val FILLS_TO_COMPARE = 8
        private val COMPARISON_BUDGET: Duration = 3.seconds
        private val RESTART_UNIT: Duration = 250.milliseconds

        /** Score given to words from the input grid that aren't in the dictionary. */
        private const val GIVEN_WORD_SCORE = 50

        /** Score lost per added black square: roughly, one block is worth it to turn a 50 into a 60. */
        private const val BLOCK_PENALTY = 4.0

        /** The [i]th term (from 1) of the Luby sequence: 1, 1, 2, 1, 1, 2, 4, 1, 1, 2, 1, 1, 2, 4, 8, ... */
        internal fun luby(i: Int): Long {
            var k = 1
            while ((1L shl k) - 1 < i) k++
            return if ((1L shl k) - 1 == i.toLong()) 1L shl (k - 1) else luby(i - ((1 shl (k - 1)) - 1))
        }

        /** An empty grid of the given size, with no black squares. */
        fun emptyGrid(width: Int, height: Int = width): Crossword {
            require(width > 0 && height > 0) { "CrosswordGrid must not be empty" }
            return Array(height) { Array(width) { CrosswordGrid.EMPTY } }
        }
    }
}

/** A mutable grid of cells stored row-major. */
internal class CrosswordGrid(val height: Int, val width: Int, val cells: CharArray) {

    /** Every row, then every column, as cell indices. */
    private val lines: List<IntArray> =
        List(height) { r -> IntArray(width) { c -> r * width + c } } +
            List(width) { c -> IntArray(height) { r -> r * width + c } }

    /** Each maximal run of non-block cells in a row or column, including runs of one cell. */
    fun segments(): List<IntArray> {
        val result = ArrayList<IntArray>()
        for (line in lines) {
            var start = 0
            while (start < line.size) {
                if (cells[line[start]] == BLOCK) {
                    start++
                    continue
                }
                var end = start
                while (end < line.size && cells[line[end]] != BLOCK) end++
                result.add(line.copyOfRange(start, end))
                start = end
            }
        }
        return result
    }

    fun pattern(segment: IntArray): String = String(CharArray(segment.size) { cells[segment[it]] })

    fun isComplete(segment: IntArray): Boolean = segment.all { cells[it] != EMPTY }

    fun blockCount(): Int = cells.count { it == BLOCK }

    /** The cell opposite [cell] under 180° rotation. */
    fun partner(cell: Int): Int = cells.size - 1 - cell

    /** Whether all non-block cells are connected to each other. */
    fun isConnected(): Boolean {
        val open = cells.indices.filter { cells[it] != BLOCK }
        if (open.isEmpty()) return true
        val seen = BooleanArray(cells.size)
        val stack = ArrayDeque(listOf(open.first()))
        seen[open.first()] = true
        var reached = 0
        while (stack.isNotEmpty()) {
            val cell = stack.removeLast()
            reached++
            val r = cell / width
            val c = cell % width
            listOfNotNull(
                if (r > 0) cell - width else null,
                if (r < height - 1) cell + width else null,
                if (c > 0) cell - 1 else null,
                if (c < width - 1) cell + 1 else null,
            ).forEach { next ->
                if (!seen[next] && cells[next] != BLOCK) {
                    seen[next] = true
                    stack.addLast(next)
                }
            }
        }
        return reached == open.size
    }

    fun key(): String = String(cells)

    fun toCrossword(): Crossword = Array(height) { r -> Array(width) { c -> cells[r * width + c] } }

    companion object {
        const val EMPTY = '.'
        const val BLOCK = ' '

        fun parse(puzzle: Crossword): CrosswordGrid {
            require(puzzle.isNotEmpty() && puzzle[0].isNotEmpty()) { "Puzzle must not be empty" }
            val width = puzzle[0].size
            require(puzzle.all { it.size == width }) { "Puzzle rows must all be the same length" }
            val cells = CharArray(puzzle.size * width) { i ->
                when (val c = puzzle[i / width][i % width]) {
                    EMPTY, BLOCK -> c
                    in 'a'..'z' -> c
                    in 'A'..'Z' -> c.lowercaseChar()
                    else -> throw IllegalArgumentException("Unsupported character '$c' in puzzle")
                }
            }
            return CrosswordGrid(puzzle.size, width, cells)
        }
    }
}

/**
 * Backtracking search over segments (maximal runs of non-block cells in a row or column). Each step picks the
 * segment with the fewest ways to fill it and tries them in a random order biased towards good words.
 *
 * Without block rules, a segment is filled with a word of exactly its length. With them, a segment can also
 * be filled with a shorter word plus black squares: padding before it, after it, or a single black square
 * after it that leaves the rest of the segment open for another word. That way black squares are placed
 * wherever they let the best words fit, rather than being decided before any words are chosen.
 */
private class CrosswordSolver(
    private val dictionary: CrosswordDictionary,
    private val grid: CrosswordGrid,
    rules: BlockRules?,
    private val random: Random,
    private val deadline: Long,
) {
    enum class Result { SOLVED, IMPOSSIBLE, TIMED_OUT }

    /** How a segment is filled: [blocksBefore] black squares, a word of [wordLength] letters, then [tail]. */
    private class Shape(val blocksBefore: Int, val wordLength: Int, val tail: Tail)

    private enum class Tail {
        /** The word runs to the end of the segment. */
        NONE,

        /** Black squares from the end of the word to the end of the segment. */
        BLOCKS,

        /** One black square after the word, leaving the rest of the segment empty for another word. */
        OPEN,
    }

    private val addBlocks = rules != null
    private val minLength = rules?.minWordLength ?: 2
    private val symmetric = rules?.symmetric == true
    private val maxBlocks = if (rules == null) Int.MAX_VALUE else maxOf(rules.maxBlocksFor(grid.cells.size), grid.blockCount())
    private val deadEnds = HashSet<String>()
    private var requireConnected = false

    /** Segments that were already complete in the input: accepted whatever they spell. */
    private val givenSegments = HashSet<Long>()
    private val givenWordCounts = HashMap<String, Int>()

    fun solve(): Result {
        if (symmetric && !symmetrizeBlocks()) return Result.IMPOSSIBLE
        // Don't let added blocks cut the grid in two, unless the input's own black squares already do.
        requireConnected = addBlocks && grid.isConnected()
        grid.segments().filter { grid.isComplete(it) }.forEach { segment ->
            givenSegments.add(segmentKey(segment))
            if (segment.size >= 2) givenWordCounts.merge(grid.pattern(segment), 1, Int::plus)
        }
        if (!isValid()) return Result.IMPOSSIBLE
        return try {
            if (search()) {
                fillUncheckedCells()
                Result.SOLVED
            } else {
                Result.IMPOSSIBLE
            }
        } catch (e: TimeoutException) {
            Result.TIMED_OUT
        }
    }

    private fun search(): Boolean {
        if (System.nanoTime() > deadline) throw TimeoutException()

        var bestSegment: IntArray? = null
        var bestCount = Int.MAX_VALUE
        for (segment in grid.segments()) {
            if (grid.isComplete(segment)) continue
            if (!addBlocks && segment.size == 1) continue // Unchecked cell: filled at the end.
            val count = shapes(segment).sumOf { countWords(segment, it) }
            if (count == 0) return false
            if (count < bestCount) {
                bestSegment = segment
                bestCount = count
            }
        }
        val segment = bestSegment ?: return true

        val key = grid.key()
        if (key in deadEnds) return false

        for (option in orderedOptions(segment)) {
            val changed = place(segment, option) ?: continue
            if (isValid() && search()) return true
            changed.forEach { grid.cells[it] = CrosswordGrid.EMPTY }
        }

        if (deadEnds.size < MAX_DEAD_ENDS) deadEnds.add(key)
        return false
    }

    /** The ways [segment] could be filled given its current letters and the block budget. */
    private fun shapes(segment: IntArray): List<Shape> {
        val pattern = grid.pattern(segment)
        val n = pattern.length
        if (!addBlocks) return listOf(Shape(0, n, Tail.NONE))
        if (n < minLength) {
            // Too short for a word, so it can only become black squares.
            return if (pattern.all { it == CrosswordGrid.EMPTY } && fitsBudget(segment, 0, 0, Tail.BLOCKS)) {
                listOf(Shape(0, 0, Tail.BLOCKS))
            } else {
                emptyList()
            }
        }
        val result = ArrayList<Shape>()
        for (before in 0..n - minLength) {
            if (before > 0 && pattern[before - 1] != CrosswordGrid.EMPTY) break
            for (length in minLength..n - before) {
                val end = before + length
                if (end == n) {
                    if (fitsBudget(segment, before, length, Tail.NONE)) result.add(Shape(before, length, Tail.NONE))
                    continue
                }
                if (pattern[end] != CrosswordGrid.EMPTY) continue
                if ((end + 1 until n).all { pattern[it] == CrosswordGrid.EMPTY } && fitsBudget(segment, before, length, Tail.BLOCKS)) {
                    result.add(Shape(before, length, Tail.BLOCKS))
                }
                if (n - end - 1 >= minLength && fitsBudget(segment, before, length, Tail.OPEN)) {
                    result.add(Shape(before, length, Tail.OPEN))
                }
            }
        }
        return result
    }

    /** The cells [shape] would turn into black squares, including symmetric partners; null if that's impossible. */
    private fun newBlocks(segment: IntArray, before: Int, length: Int, tail: Tail): Set<Int>? {
        val positions = (0 until before) + when (tail) {
            Tail.NONE -> emptyList()
            Tail.BLOCKS -> (before + length until segment.size).toList()
            Tail.OPEN -> listOf(before + length)
        }
        val blocks = HashSet<Int>()
        for (position in positions) {
            val cell = segment[position]
            blocks.add(cell)
            if (symmetric) {
                val partner = grid.partner(cell)
                when (grid.cells[partner]) {
                    CrosswordGrid.EMPTY -> blocks.add(partner)
                    CrosswordGrid.BLOCK -> {}
                    else -> return null // Partner already has a letter.
                }
            }
        }
        return blocks
    }

    private fun fitsBudget(segment: IntArray, before: Int, length: Int, tail: Tail): Boolean {
        val blocks = newBlocks(segment, before, length, tail) ?: return false
        return grid.blockCount() + blocks.size <= maxBlocks
    }

    private fun wordPattern(segment: IntArray, shape: Shape): String =
        String(CharArray(shape.wordLength) { grid.cells[segment[shape.blocksBefore + it]] })

    private fun countWords(segment: IntArray, shape: Shape): Int =
        if (shape.wordLength == 0) 1 else dictionary.count(wordPattern(segment, shape))

    /**
     * Every way to fill [segment], as strings of letters, blocks, and '.' for cells left empty, in a random
     * order weighted towards high-scoring words and fewer black squares.
     */
    private fun orderedOptions(segment: IntArray): List<String> {
        val used = grid.segments().filter { grid.isComplete(it) }.map { grid.pattern(it) }.toSet()
        val weighted = ArrayList<Pair<String, Double>>()
        for (shape in shapes(segment)) {
            val blocks = newBlocks(segment, shape.blocksBefore, shape.wordLength, shape.tail)!!.size
            val blockWeight = BLOCK_WEIGHT.pow(blocks)
            val prefix = CrosswordGrid.BLOCK.toString().repeat(shape.blocksBefore)
            val rest = segment.size - shape.blocksBefore - shape.wordLength
            val suffix = when (shape.tail) {
                Tail.NONE -> ""
                Tail.BLOCKS -> CrosswordGrid.BLOCK.toString().repeat(rest)
                Tail.OPEN -> CrosswordGrid.BLOCK + CrosswordGrid.EMPTY.toString().repeat(rest - 1)
            }
            val words = if (shape.wordLength == 0) listOf("") else dictionary.matching(wordPattern(segment, shape))
            for (word in words) {
                if (word in used) continue
                val weight = wordWeight(word) * blockWeight
                // Weighted random order (Efraimidis-Spirakis): higher weights tend to come first.
                weighted.add(prefix + word + suffix to random.nextDouble().pow(1.0 / weight))
            }
        }
        return weighted.sortedByDescending { it.second }.map { it.first }
    }

    /** Doubles every 10 points of score, so a 90 is tried about 16 times as eagerly as a 50. */
    private fun wordWeight(word: String): Double =
        if (word.isEmpty()) 1.0 else 2.0.pow((dictionary.score(word) - CrosswordDictionary.DEFAULT_MIN_SCORE) / 10.0)

    /**
     * Writes [option] into [segment] (plus symmetric partner blocks), returning the cells that were changed,
     * or null (with nothing changed) if it conflicts with the grid.
     */
    private fun place(segment: IntArray, option: String): List<Int>? {
        val changed = ArrayList<Int>()
        fun set(cell: Int, c: Char): Boolean {
            val current = grid.cells[cell]
            if (current == c) return true
            if (current != CrosswordGrid.EMPTY) return false
            grid.cells[cell] = c
            changed.add(cell)
            return true
        }
        for ((i, c) in option.withIndex()) {
            if (c == CrosswordGrid.EMPTY) continue
            val ok = set(segment[i], c) && (!symmetric || c != CrosswordGrid.BLOCK || set(grid.partner(segment[i]), CrosswordGrid.BLOCK))
            if (!ok) {
                changed.forEach { grid.cells[it] = CrosswordGrid.EMPTY }
                return null
            }
        }
        return changed
    }

    /** Checks every complete word in the grid, duplicates, the block budget, and connectivity. */
    private fun isValid(): Boolean {
        if (addBlocks && grid.blockCount() > maxBlocks) return false
        val counts = HashMap<String, Int>()
        for (segment in grid.segments()) {
            if (!grid.isComplete(segment)) continue
            val given = segmentKey(segment) in givenSegments
            if (segment.size == 1 && (given || !addBlocks)) continue
            val word = grid.pattern(segment)
            if (!given && (word.length < minLength || word !in dictionary)) return false
            val count = counts.merge(word, 1, Int::plus)!!
            if (count > maxOf(1, givenWordCounts[word] ?: 0)) return false
        }
        return !requireConnected || grid.isConnected()
    }

    /** Copies black squares to their symmetric partners; false if a partner already has a letter. */
    private fun symmetrizeBlocks(): Boolean {
        for (cell in grid.cells.indices) {
            if (grid.cells[cell] != CrosswordGrid.BLOCK) continue
            val partner = grid.partner(cell)
            when (grid.cells[partner]) {
                CrosswordGrid.EMPTY -> grid.cells[partner] = CrosswordGrid.BLOCK
                CrosswordGrid.BLOCK -> {}
                else -> return false
            }
        }
        return true
    }

    private fun segmentKey(segment: IntArray): Long = segment.first().toLong() * grid.cells.size + segment.last()

    /** Cells that aren't part of any word (boxed in on all sides) just get a random letter. */
    private fun fillUncheckedCells() {
        grid.cells.indices
            .filter { grid.cells[it] == CrosswordGrid.EMPTY }
            .forEach { grid.cells[it] = 'a' + random.nextInt(26) }
    }

    private class TimeoutException : RuntimeException(null, null, false, false)

    companion object {
        private const val MAX_DEAD_ENDS = 200_000

        /** Each added black square makes an option this much less likely to be tried early. */
        private const val BLOCK_WEIGHT = 0.25
    }
}
