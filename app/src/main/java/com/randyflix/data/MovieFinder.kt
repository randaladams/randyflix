package com.randyflix.data

/**
 * The questions behind the Movie Finder tab and which movies fit the answers. Each question's
 * choices are counted against the answers to the questions before it, so a choice that would leave
 * nothing can be shown as unavailable and the list at the end is never empty.
 */
class MovieFinder private constructor(private val all: List<Facts>) {
    /** What the questions need to know about a movie. IMDb's data adds genres and fills in what the .nfo lacks. */
    class Facts(
        val movie: Movie, val genres: Set<String>, val runtime: Int?, val year: Int?, val rating: Double?, val seen: Boolean,
    )

    class Choice(val label: String, val fits: (Facts) -> Boolean)

    /** [several]: more than one choice can be picked, and a movie has to fit any one of them. */
    class Question(val title: String, val hint: String, val several: Boolean, val choices: List<Choice>)

    val questions: List<Question> = listOf(
        Question("What are you in the mood for?", "Pick one or more, then Next.", true,
            all.flatMap { it.genres }.distinct().sortedBy { it.lowercase() }.map { g -> Choice(g) { g in it.genres } }),
        Question("How much time do you have?", "Pick one.", false, listOf(
            Choice("Under 90 minutes") { it.runtime != null && it.runtime < 90 },
            Choice("90 minutes to 2 hours") { it.runtime != null && it.runtime in 90..120 },
            Choice("Over 2 hours") { it.runtime != null && it.runtime > 120 },
        )),
        Question("From what era?", "Pick one or more, then Next.", true,
            listOf(Choice("Before 1970") { it.year != null && it.year < 1970 }) +
                (1970..2020 step 10).map { d -> Choice("${d}s") { it.year != null && it.year in d..d + 9 } }),
        Question("How good does it have to be?", "By its rating on IMDb. Pick one.", false,
            listOf(8, 7, 6).map { r -> Choice("$r or higher") { it.rating != null && it.rating >= r } }),
        Question("Seen it before?", "Pick one.", false, listOf(
            Choice("Something new to me") { !it.seen },
            Choice("One I've seen before") { it.seen },
        )),
    )

    /** For each question, the choices picked (their positions). None = doesn't matter. */
    val answers: List<MutableSet<Int>> = questions.map { sortedSetOf<Int>() }

    val isEmpty: Boolean get() = all.isEmpty()

    /** Movies that fit the answers to the first [count] questions. */
    private fun after(count: Int): List<Facts> = all.filter { f ->
        (0 until count).all { q -> answers[q].isEmpty() || answers[q].any { questions[q].choices[it].fits(f) } }
    }

    /** How many movies each of question [q]'s choices would leave. Picked choices that no longer fit any are dropped. */
    fun counts(q: Int): List<Int> {
        val left = after(q)
        val counts = questions[q].choices.map { c -> left.count(c.fits) }
        answers[q].removeAll { counts[it] == 0 }
        return counts
    }

    /** Movies that fit the answers up to and including question [q]. */
    fun matches(q: Int): Int = after(q + 1).size

    /** The movies that fit every answer, best rated first. */
    fun results(): List<Movie> = after(questions.size)
        .sortedWith(compareByDescending<Facts> { it.rating ?: 0.0 }.thenBy { it.movie.sortTitle })
        .map { it.movie }

    /** The answers in words: "Comedy or Horror · Under 90 minutes". */
    fun summary(): String = questions.indices.filter { answers[it].isNotEmpty() }.joinToString("  ·  ") { q ->
        val picked = answers[q].joinToString(" or ") { questions[q].choices[it].label }
        if (questions[q].title.startsWith("How good")) "rated $picked" else picked
    }

    companion object {
        /** Reads the library; call off the main thread. */
        fun load(): MovieFinder = MovieFinder(Library.data.movies.map { m ->
            val imdb = Imdb.movie(m)
            Facts(
                movie = m,
                genres = realGenres(m.genres + (imdb?.genres ?: emptyList())),   // TMDB has no Sport or Biography
                runtime = (m.runtime ?: imdb?.runtime)?.takeIf { it > 0 },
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
