@file:JvmName("CrosswordMakerCli")

package com.robbiebowman

import kotlin.random.Random
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

private const val USAGE = """Usage: gradlew run --args="[options]"

Options:
  --count N            Number of puzzles to generate (default 1)
  --seed N             Random seed, for reproducible output
  --timeout SECS       Give up on a puzzle after this many seconds (default 30)
  --size N             Size of the (square) grid when no layout is given (default 5)
  --layout GRID        CrosswordGrid to fill, rows separated by '/': '.' = empty, '#' = black square,
                       letters = pre-filled. e.g. --layout "#..../...../...../...../....#"
                       Its black squares are kept as they are unless --add-blocks is given.
  --add-blocks         Let the filler add black squares to --layout (always on without --layout)
  --max-blocks N       Most black squares allowed (default: about 1 cell in 5)
  --min-word-length N  Shortest word allowed when adding black squares (default 3)
  --symmetric          Keep black squares symmetric under 180° rotation
  --min-score N        Only use words scoring at least N out of 100 in the word list (default 50)
  --help               Show this message"""

private val VALUE_OPTIONS = setOf("count", "seed", "timeout", "size", "layout", "max-blocks", "min-word-length", "min-score")
private val FLAG_OPTIONS = setOf("add-blocks", "symmetric")

fun main(args: Array<String>) {
    val options = parseArgs(args)
    val rng = options["seed"]?.let { Random(it.toLong()) } ?: Random.Default
    val count = options["count"]?.toInt() ?: 1
    val timeout = options["timeout"]?.toDouble()?.seconds ?: CrosswordMaker.DEFAULT_TIMEOUT
    val layout = options["layout"]?.let(::parseLayout)
    val size = options["size"]?.toInt() ?: CrosswordMaker.DEFAULT_SIZE
    val template = layout ?: CrosswordMaker.emptyGrid(size)
    val blockRules = if (layout == null || "add-blocks" in options) {
        BlockRules(
            maxBlocks = options["max-blocks"]?.toInt(),
            minWordLength = options["min-word-length"]?.toInt() ?: 3,
            symmetric = "symmetric" in options,
        )
    } else {
        null
    }
    val dictionary = options["min-score"]?.let { CrosswordDictionary(it.toInt()) } ?: CrosswordDictionary.default

    val maker = CrosswordMaker(rng, dictionary)
    repeat(count) { i ->
        if (i > 0) println()
        val start = System.nanoTime()
        val puzzle = maker.createCrossword(template, timeout, blockRules)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        if (puzzle == null) {
            println("No fill found within $timeout")
            return@repeat
        }
        puzzle.forEach { row -> println(row.joinToString(" ") { if (it == ' ') "#" else it.uppercase() }) }
        val (across, down) = WordIsolator.getWords(puzzle)
        fun describe(words: List<WordWithCoordinate>) =
            words.joinToString { "${it.word} (${dictionary.score(it.word).takeIf { s -> s > 0 } ?: "?"})" }
        println("Across: ${describe(across)}")
        println("Down:   ${describe(down)}")
        println("(${elapsedMs}ms)")
    }
}

private fun parseArgs(args: Array<String>): Map<String, String> {
    val options = mutableMapOf<String, String>()
    var i = 0
    while (i < args.size) {
        val name = args[i].removePrefix("--")
        when {
            name == "help" || name == args[i] || (name !in VALUE_OPTIONS && name !in FLAG_OPTIONS) -> {
                println(USAGE)
                exitProcess(if (name == "help") 0 else 1)
            }
            name in FLAG_OPTIONS -> {
                options[name] = "true"
                i += 1
            }
            else -> {
                options[name] = args.getOrNull(i + 1) ?: run {
                    println("Missing value for --$name\n\n$USAGE")
                    exitProcess(1)
                }
                i += 2
            }
        }
    }
    return options
}

private fun parseLayout(layout: String): Crossword =
    layout.split('/').map { row -> row.map { if (it == '#') ' ' else it }.toTypedArray() }.toTypedArray()
