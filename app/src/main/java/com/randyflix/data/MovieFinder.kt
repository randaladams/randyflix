package com.randyflix.data

/**
 * The questions behind the Movie Finder tab and which movies fit the answers. Every question takes
 * one answer, and its first choice is the default. Choices are counted against the answers to the
 * questions before, so one that would leave nothing can be shown as unavailable and the list at the
 * end is never empty.
 */
class MovieFinder private constructor(private val all: List<Facts>) {
    /** What the questions need to know about a movie. IMDb's data adds genres and fills in what the .nfo lacks. */
    class Facts(val movie: Movie, val genres: Set<String>, val year: Int?, val rating: Double?, val seen: Boolean)

    class Choice(val label: String, val fits: (Facts) -> Boolean)

    class Question(val title: String, val choices: List<Choice>)

    val questions: List<Question> = listOf(
        Question("What are you in the mood for?",
            listOf(Choice("Surprise me") { true }) +
                all.flatMap { it.genres }.distinct().sorted().map { g -> Choice(g) { g in it.genres } }),
        Question("From what era?",
            listOf(Choice("Any era") { true }, Choice("Before 1970") { it.year != null && it.year < 1970 }) +
                (1970..2020 step 10).map { d -> Choice("${d}s") { it.year != null && it.year in d..d + 9 } }),
        Question("What rating on IMDb?",
            listOf(Choice("Any rating") { true }) +
                listOf(8, 7, 6).map { r -> Choice("$r or higher") { it.rating != null && it.rating >= r } }),
        Question("Have you seen it?",
            listOf(Choice("Not seen") { !it.seen }, Choice("Seen") { it.seen })),
    )

    /** For each question, the position of the choice picked, or null before it's answered. */
    val answers: Array<Int?> = arrayOfNulls(questions.size)

    val isEmpty: Boolean get() = all.isEmpty()

    /** Movies that fit the answers to the first [count] questions. */
    private fun after(count: Int): List<Facts> = all.filter { f ->
        (0 until count).all { q -> answers[q]?.let { questions[q].choices[it].fits(f) } ?: true }
    }

    /** How many movies each of question [q]'s choices would leave. */
    fun counts(q: Int): List<Int> {
        val left = after(q)
        return questions[q].choices.map { c -> left.count(c.fits) }
    }

    /** The movies that fit every answer: best rated first, or in a new order each time for "Surprise me". */
    fun results(): List<Movie> {
        val fit = after(questions.size)
        val ordered = if (answers[0] == 0) fit.shuffled()
        else fit.sortedWith(compareByDescending<Facts> { it.rating ?: 0.0 }.thenBy { it.movie.sortTitle })
        return ordered.map { it.movie }
    }

    /** The answers in words: "Comedy · 1980s · Any rating · Not seen". */
    fun summary(): String = questions.indices.mapNotNull { q -> answers[q]?.let { questions[q].choices[it].label } }
        .joinToString("  ·  ")

    companion object {
        /** Reads the library; call off the main thread. */
        fun load(): MovieFinder = MovieFinder(Library.data.movies.map { m ->
            val imdb = Imdb.movie(m)
            Facts(
                movie = m,
                genres = realGenres(m.genres + (imdb?.genres ?: emptyList())),   // TMDB has no Sport or Biography
                year = m.year ?: imdb?.year,
                rating = (imdb?.rating ?: m.rating)?.takeIf { it > 0 },
                seen = Playback.isWatched(m.id),
            )
        })

        /**
         * TMDB's and IMDb's genres, under one name each. Left out: "TV Movie" and "Short" (kinds of
         * movie, not moods) and anything else a .nfo has in its genre fields (tags like "NBC" or "1968").
         */
        private val GENRES: Map<String, String> = listOf(
            "Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama", "Family",
            "Fantasy", "Film-Noir", "History", "Horror", "Music", "Mystery", "Romance", "Science Fiction", "Sport",
            "Thriller", "War", "Western",
        ).associateBy { it.lowercase() } + mapOf(
            "sci-fi" to "Science Fiction", "scifi" to "Science Fiction", "sci fi" to "Science Fiction",
            "science-fiction" to "Science Fiction", "musical" to "Music", "sports" to "Sport",
            "biopic" to "Biography", "film noir" to "Film-Noir", "suspense" to "Thriller",
            "kids" to "Family", "children" to "Family",
        )

        private fun realGenres(names: List<String>): Set<String> =
            names.mapNotNull { GENRES[it.trim().lowercase()] }.toSet()
    }
}
