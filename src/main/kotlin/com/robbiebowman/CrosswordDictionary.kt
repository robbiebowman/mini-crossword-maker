package com.robbiebowman

/**
 * An immutable, scored word list. Scores run from 0 to 100; higher means a better crossword entry
 * (more familiar, more lively). Words are lowercase letters only, and may be proper nouns, abbreviations
 * or phrases with the spaces removed ("bbking", "msg", "onair").
 *
 * Patterns use '.' for an unknown letter, e.g. "c.t" matches "cat" and "cot".
 *
 * Instances are immutable once built, so a single instance can safely be shared between threads.
 */
class CrosswordDictionary internal constructor(scores: Map<String, Int>) {

    /** The bundled word list, keeping words that score at least [minScore] (see [DEFAULT_MIN_SCORE]). */
    constructor(minScore: Int) : this(loadWordList(minScore))

    private val scores: Map<String, Int> = HashMap(scores)
    private val indexes: Map<Int, LengthIndex> =
        scores.keys.groupBy { it.length }.mapValues { (length, words) -> LengthIndex(length, words.sorted()) }

    val size: Int get() = scores.size

    operator fun contains(word: String): Boolean = word in scores

    /** The word's score (0-100), or 0 if it isn't in the dictionary. */
    fun score(word: String): Int = scores[word] ?: 0

    /** All words matching [pattern], where '.' matches any letter. */
    fun matching(pattern: String): List<String> = indexes[pattern.length]?.matching(pattern) ?: emptyList()

    /** How many words match [pattern]; cheaper than `matching(pattern).size`. */
    fun count(pattern: String): Int = indexes[pattern.length]?.count(pattern) ?: 0

    /** For each position and letter, a bitset of the words (of one length) with that letter there. */
    private class LengthIndex(length: Int, private val words: List<String>) {
        private val bitsets = Array(length) { Array(26) { LongArray((words.size + 63) / 64) } }

        init {
            words.forEachIndexed { i, word ->
                word.forEachIndexed { pos, c -> bitsets[pos][c - 'a'][i / 64] = bitsets[pos][c - 'a'][i / 64] or (1L shl (i % 64)) }
            }
        }

        /** The bitset of words matching [pattern], or null if the pattern has no fixed letters (everything matches). */
        private fun matches(pattern: String): LongArray? {
            var result: LongArray? = null
            pattern.forEachIndexed { pos, c ->
                if (c == '.') return@forEachIndexed
                if (c !in 'a'..'z') return LongArray(0)
                val bits = bitsets[pos][c - 'a']
                result = result?.also { r -> for (j in r.indices) r[j] = r[j] and bits[j] } ?: bits.copyOf()
            }
            return result
        }

        fun count(pattern: String): Int = matches(pattern)?.sumOf { java.lang.Long.bitCount(it) } ?: words.size

        fun matching(pattern: String): List<String> {
            val bits = matches(pattern) ?: return words
            val result = ArrayList<String>()
            bits.forEachIndexed { j, block ->
                var b = block
                while (b != 0L) {
                    result.add(words[j * 64 + java.lang.Long.numberOfTrailingZeros(b)])
                    b = b and (b - 1)
                }
            }
            return result
        }
    }

    companion object {
        private const val WORD_LIST = "xwordlist.dict"
        private const val BLOCKLIST = "blocklist.txt"
        private const val ALLOWLIST = "allowlist.txt"
        private const val ALLOWLIST_DEFAULT_SCORE = 60

        /**
         * The default cut-off. In the source list 50 means "fine"; 40-46 is mostly obscure abbreviations,
         * partial phrases and junk, and 60+ is good to great.
         */
        const val DEFAULT_MIN_SCORE = 50

        /** The bundled word list at [DEFAULT_MIN_SCORE], loaded once and shared. */
        val default: CrosswordDictionary by lazy { CrosswordDictionary(DEFAULT_MIN_SCORE) }

        /** Builds a dictionary from an explicit word list, every word scoring [score]. Mostly useful for tests. */
        fun of(words: Collection<String>, score: Int = DEFAULT_MIN_SCORE): CrosswordDictionary =
            CrosswordDictionary(words.associate { it.lowercase() to score })

        /** Builds a dictionary from explicit words and scores. */
        fun of(scores: Map<String, Int>): CrosswordDictionary = CrosswordDictionary(scores.mapKeys { it.key.lowercase() })

        private fun loadWordList(minScore: Int): Map<String, Int> {
            val blocked = listLines(BLOCKLIST).toSet()
            val scores = HashMap<String, Int>()
            resourceLines(WORD_LIST).forEach { line ->
                val (word, score) = parseEntry(line) ?: return@forEach
                if (score < minScore || word in blocked) return@forEach
                scores[word] = maxOf(scores[word] ?: 0, score)
            }
            // Allowlisted words go in regardless of minScore, at their listed score (or a default).
            listLines(ALLOWLIST).forEach { line ->
                val (word, score) = (if (';' in line) parseEntry(line) else line to ALLOWLIST_DEFAULT_SCORE) ?: return@forEach
                if (word in blocked || !word.all { it in 'a'..'z' }) return@forEach
                scores[word] = maxOf(scores[word] ?: 0, score)
            }
            return scores
        }

        /** Parses "word;score", or returns null if the line isn't one or the word isn't all letters. */
        private fun parseEntry(line: String): Pair<String, Int>? {
            val separator = line.lastIndexOf(';')
            if (separator <= 0) return null
            val word = line.substring(0, separator).trim().lowercase()
            val score = line.substring(separator + 1).trim().toIntOrNull() ?: return null
            return if (word.all { it in 'a'..'z' }) word to score else null
        }

        /** Non-blank, non-comment lines of a resource list, trimmed and lowercased. */
        private fun listLines(path: String): List<String> =
            resourceLines(path).map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }

        private fun resourceLines(path: String): List<String> {
            val resource = CrosswordDictionary::class.java.classLoader.getResource(path) ?: error("$path not found on classpath")
            return resource.readText().lines()
        }
    }
}
