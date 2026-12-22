package com.aurora.music.ai

data class DjVocabulary(val genres: List<String> = emptyList(), val artists: List<String> = emptyList())

data class DjParse(val intent: DjIntent, val found: Set<String>)

object DjKeywords {
    private class Mood(val energy: Int, val tempo: DjTempo = DjTempo.ANY, val genres: List<String> = emptyList(), val vocals: DjVocals = DjVocals.ANY)

    private val moods = listOf(
        listOf("late night", "midnight") to Mood(3, DjTempo.SLOW, listOf("chill", "lo fi", "ambient")),
        listOf("feel good", "good vibes") to Mood(7, genres = listOf("pop", "funk", "soul")),
        listOf("road trip", "drive", "driving") to Mood(6, genres = listOf("rock", "pop", "indie")),
        listOf("wake up", "morning") to Mood(5, genres = listOf("acoustic", "pop", "indie")),
        listOf("sleep", "sleeping", "bedtime") to Mood(1, DjTempo.SLOW, listOf("ambient", "classical", "piano"), DjVocals.LESS),
        listOf("study", "studying", "focus", "concentrate", "concentration", "reading") to Mood(3, DjTempo.SLOW, listOf("lo fi", "ambient", "classical"), DjVocals.LESS),
        listOf("work", "working", "coding") to Mood(4, genres = listOf("lo fi", "electronic", "indie")),
        listOf("chill", "chilled", "chillout", "laid back") to Mood(3, DjTempo.SLOW, listOf("chill", "lo fi", "ambient", "acoustic")),
        listOf("relax", "relaxing", "relaxed", "unwind") to Mood(2, DjTempo.SLOW, listOf("ambient", "acoustic", "jazz")),
        listOf("calm", "peaceful", "quiet", "soft") to Mood(2, DjTempo.SLOW, listOf("ambient", "acoustic", "classical")),
        listOf("mellow", "cozy", "cosy", "lazy") to Mood(3, DjTempo.SLOW, listOf("acoustic", "folk", "jazz")),
        listOf("night", "evening") to Mood(3, genres = listOf("chill", "electronic")),
        listOf("dreamy", "ethereal") to Mood(3, DjTempo.SLOW, listOf("dream pop", "shoegaze", "ambient")),
        listOf("sad", "melancholic", "melancholy", "heartbreak", "rainy", "gloomy") to Mood(3, DjTempo.SLOW, listOf("indie", "acoustic", "singer songwriter")),
        listOf("romantic", "love songs", "date night") to Mood(4, genres = listOf("r and b", "soul", "jazz")),
        listOf("dinner", "cooking") to Mood(3, genres = listOf("jazz", "soul", "bossa nova")),
        listOf("happy", "joyful", "cheerful", "sunny") to Mood(7, genres = listOf("pop", "funk", "disco")),
        listOf("summer", "beach") to Mood(7, genres = listOf("pop", "dance", "reggaeton")),
        listOf("upbeat", "uplifting", "groovy") to Mood(7, DjTempo.FAST, listOf("pop", "dance", "funk")),
        listOf("energetic", "high energy", "pumped") to Mood(8, DjTempo.FAST, listOf("dance", "rock", "electronic")),
        listOf("hype", "banger", "bangers") to Mood(9, DjTempo.FAST, listOf("hip hop", "trap", "edm")),
        listOf("party", "dance", "dancing", "club") to Mood(8, DjTempo.FAST, listOf("dance", "house", "pop")),
        listOf("workout", "gym", "running", "run", "training", "cardio") to Mood(9, DjTempo.FAST, listOf("edm", "hip hop", "rock")),
        listOf("angry", "aggressive", "rage") to Mood(9, DjTempo.FAST, listOf("metal", "punk", "rock")),
        listOf("epic", "cinematic") to Mood(7, genres = listOf("soundtrack", "orchestral")),
    )

    internal val genres = listOf(
        "drum and bass", "hip hop", "trip hop", "lo fi", "dream pop", "k pop", "j pop", "bossa nova", "post rock", "singer songwriter",
        "r and b", "new wave", "synthpop", "synthwave", "shoegaze", "rock", "pop", "jazz", "blues", "classical", "metal", "rap",
        "soul", "funk", "disco", "house", "techno", "trance", "dubstep", "edm", "electronic", "ambient", "indie", "folk", "country",
        "reggae", "punk", "grunge", "latin", "reggaeton", "afrobeats", "gospel", "soundtrack", "downtempo", "emo", "ska", "opera",
        "piano", "acoustic", "alternative", "garage", "grime", "drill", "trap", "dancehall", "orchestral", "hardcore", "chillwave",
    )

    private val words = mapOf("fifties" to 1950, "sixties" to 1960, "seventies" to 1970, "eighties" to 1980, "nineties" to 1990, "noughties" to 2000)
    private val shortDecade = Regex("""\b(?:19)?([5-9])0 ?'?s\b""")
    private val longDecade = Regex("""\b20([0-2])0 ?'?s\b""")
    private val songsCount = Regex("""\b(\d{1,3}) (?:songs?|tracks?|tunes?)\b""")
    private val hoursCount = Regex("""\b(\d{1,2}(?:[.,]\d{1,2})?)[\s-]*(?:hours?|hrs?|h)\b""")
    private val minutesCount = Regex("""\b(\d{1,3}) ?(?:minutes?|mins?)\b""")
    private val like = Regex("""\b(?:like|similar to|sounds like|in the style of|by) ([\p{L}\p{N}][\p{L}\p{N} ']{1,40})""")
    private val negators = setOf("no", "without", "not", "except", "skip", "avoid", "less", "minus", "don't", "dont", "never", "nothing")
    // what may stand between "don't" and the thing that isn't wanted
    private val afterNegator = setOf("any", "too", "so", "much", "many", "more", "play", "want", "like", "by", "of", "the", "a", "an", "to", "me", "really", "very", "all", "that", "add", "give")
    private val clause = Regex(" (?:but|with|without|no|for|except|from|in|at|that|to|please) ")
    private val stop = setOf("a", "an", "the", "some", "me", "my", "for", "to", "and", "with", "of", "in", "on", "music", "songs", "song", "tracks",
        "playlist", "mix", "set", "please", "play", "give", "make", "something", "that", "is", "at", "end", "start", "more", "less", "i", "want", "it",
        "put", "listen", "hear", "lets", "let's", "can", "you", "could", "dj", "us", "this", "like", "similar", "one", "ones", "stuff", "sounds", "by", "but", "or",
        "energy", "tempo", "bpm", "vocals", "want", "wanna", "need", "love", "kind", "sort", "type", "all", "any", "only", "just", "now", "instead", "switch", "change", "maybe",
        "hour", "hours", "minute", "minutes", "min", "mins", "half", "long", "good", "best", "nice", "great", "from", "sound", "sounding", "style", "vibe", "vibes", "really", "very", "too")

    private val separators = Regex("[^\\p{L}\\p{N}']+")

    fun norm(value: String): String = value.lowercase().replace("&", " and ").replace(separators, " ").trim()

    private fun has(text: String, term: String) = term.isNotEmpty() && " $text ".contains(" $term ")

    /** The genres that usually carry these moods. */
    internal fun moodGenres(words: List<String>): List<String> =
        moods.filter { (keys, _) -> words.any { word -> keys.any { has(norm(word), it) } } }.flatMap { it.second.genres }.distinct()

    // a name that is also an everyday word of a request is only an artist after "by" or "like"
    private val everyday = moods.flatMap { it.first }.toSet() + genres + setOf("faster", "harder", "livelier", "calmer", "slower", "softer", "quieter", "build", "builds",
        "building", "crescendo", "rising", "instrumental", "singing", "liked", "familiar", "classics", "discover", "fresh", "unknown", "slow", "fast", "uptempo", "midtempo",
        "favorite", "favorites", "favourite", "favourites")

    private fun String.without(phrase: String) = " $this ".replace(" $phrase ", " ").trim()

    fun parse(request: String, vocabulary: DjVocabulary = DjVocabulary(), base: DjIntent? = null): DjParse {
        val text = norm(request).replace("lofi", "lo fi").replace("rnb", "r and b").replace("work out", "workout").replace("working out", "workout")
            .replace("anything but", "without").replace("everything but", "without")
        val found = HashSet<String>()
        var intent = base ?: DjIntent(title = title(request))
        val start = base?.energyEnd ?: 5

        // names come first and leave the text, or Daft Punk asks for punk and Sleep Token for something to sleep to
        val compared = like.findAll(text).flatMap { " ${it.groupValues[1]} ".split(clause).first().split(" and ", " or ").asSequence() }
            .map { part -> part.split(' ').filter { w -> w.isNotEmpty() && w !in stop }.take(3).joinToString(" ") }.filter { it.isNotBlank() }.distinct().toList()
        val meant = compared.mapNotNull { term -> vocabulary.artists.firstOrNull { norm(it) == term } }
        val artistNames = (meant + vocabulary.artists.filterIndexed { i, artist ->
            val name = norm(artist)
            name.length >= 4 && name !in everyday && name !in stop && (i < BEST_KNOWN || ' ' in name) && has(text, name)
        }).distinctBy(::norm)
        val likeTerms = compared.filter { term -> meant.none { norm(it) == term } && match(term, vocabulary) == null }
        var rest = (artistNames.map(::norm) + likeTerms).sortedByDescending { it.length }.fold(text) { left, name -> left.without(name) }

        // what isn't wanted leaves it too
        val avoided = ArrayList<String>()
        fun ruleOut(from: String, names: Boolean): String {
            val tokens = from.split(' ')
            val gone = HashSet<Int>()
            var i = 0
            while (i < tokens.size) {
                if (tokens[i] !in negators) { i++; continue }
                var at = i + 1
                while (true) {
                    while (at < tokens.size && tokens[at] in afterNegator) at++
                    val phrase = tokens.drop(at).take(4)
                    val unwanted = match(phrase.joinToString(" "), vocabulary)?.takeIf { it != "vocals" }
                    val size = if (unwanted != null) norm(unwanted).split(' ').size
                        else (4 downTo 1).firstOrNull { n -> phrase.size >= n && phrase.take(n).joinToString(" ").let { w -> w in moodWords || w in TEMPO_WORDS } } ?: break
                    if (unwanted != null && !names) avoided += unwanted
                    if (unwanted != null && names && vocabulary.artists.any { it == unwanted }) avoided += unwanted
                    gone += at until at + size
                    at += size
                    if (tokens.getOrNull(at) != "or" && tokens.getOrNull(at) != "nor") break
                    at++
                }
                i = maxOf(at, i + 1)
            }
            return tokens.filterIndexed { n, _ -> n !in gone }.joinToString(" ")
        }
        ruleOut(text, names = true)
        rest = ruleOut(rest, names = false)
        val unwanted = avoided.distinctBy(::norm)

        val used = HashSet<String>()
        fun asks(vararg phrases: String): Boolean = phrases.filter { has(rest, it) }.also { used += it }.isNotEmpty()

        val mood = moods.mapNotNull { (keys, m) -> keys.firstOrNull { has(rest, it) }?.let { it to m } }
        if (mood.isNotEmpty()) {
            found += "moods"
            val energy = mood.map { it.second.energy }.average().toInt()
            intent = intent.copy(
                moods = (mood.map { it.first } + intent.moods).distinct().take(6),
                energyStart = energy, energyEnd = energy,
                tempo = mood.firstNotNullOfOrNull { it.second.tempo.takeIf { t -> t != DjTempo.ANY } } ?: intent.tempo,
                vocals = if (mood.any { it.second.vocals == DjVocals.LESS } && intent.vocals == DjVocals.ANY) DjVocals.LESS else intent.vocals,
            )
        }
        val level = if (mood.isNotEmpty()) intent.energyEnd else start
        when {
            asks("more upbeat", "more energy", "faster", "pick it up", "turn it up", "more intense", "harder", "livelier") -> {
                found += "energy"; val e = (start + 2).coerceAtMost(10); intent = intent.copy(energyStart = e, energyEnd = e, tempo = if (e >= 7) DjTempo.FAST else intent.tempo)
            }
            asks("calmer", "slower", "tone it down", "less energy", "more chill", "softer", "quieter", "more relaxed") -> {
                found += "energy"; val e = (start - 2).coerceAtLeast(0); intent = intent.copy(energyStart = e, energyEnd = e, tempo = if (e <= 3) DjTempo.SLOW else intent.tempo)
            }
        }
        if (asks("build", "build up", "builds", "building", "ramp up", "crescendo", "end high", "end strong", "warm up", "rising", "get more intense")) {
            found += "energy"; intent = intent.copy(energyStart = (level - 3).coerceAtLeast(1), energyEnd = (level + 3).coerceAtMost(10))
        } else if (asks("wind down", "cool down", "come down", "end calm", "fade out", "winding down", "slow down at the end")) {
            found += "energy"; intent = intent.copy(energyStart = (level + 2).coerceAtMost(10), energyEnd = (level - 3).coerceAtLeast(0))
        }

        val decades = (shortDecade.findAll(rest).map { 1900 + it.groupValues[1].toInt() * 10 } +
            longDecade.findAll(rest).map { 2000 + it.groupValues[1].toInt() * 10 } +
            words.filterKeys { has(rest, it) }.values).distinct().toList()
        if (decades.isNotEmpty()) { found += "decades"; intent = intent.copy(decades = decades) }

        when {
            asks("no vocals", "without vocals", "instrumental", "no singing", "no lyrics", "vocal free", "no voice", "no words") &&
                !asks("mostly instrumental", "some vocals") -> { found += "vocals"; intent = intent.copy(vocals = DjVocals.NONE) }
            asks("less vocals", "fewer vocals", "mostly instrumental", "light vocals", "few vocals") -> { found += "vocals"; intent = intent.copy(vocals = DjVocals.LESS) }
            asks("with vocals", "vocals ok", "singing", "sing along", "singalong") -> { found += "vocals"; intent = intent.copy(vocals = DjVocals.ANY) }
        }

        when {
            asks("favorites", "favourites", "favorite", "favourite", "liked", "most played", "my top", "familiar", "classics", "i love", "my best") ->
                { found += "familiar"; intent = intent.copy(familiarity = DjFamiliarity.FAVOURITES) }
            asks("new to me", "discover", "something new", "fresh", "i haven't heard", "haven't heard", "i havent heard", "havent heard", "never heard", "unknown", "deep cuts", "never played", "new music") ->
                { found += "familiar"; intent = intent.copy(familiarity = DjFamiliarity.DISCOVER) }
        }

        when {
            asks("slow", "slower tempo", "low bpm") -> { found += "tempo"; intent = intent.copy(tempo = DjTempo.SLOW) }
            asks("fast", "uptempo", "up tempo", "high bpm", "faster") -> { found += "tempo"; intent = intent.copy(tempo = DjTempo.FAST) }
            asks("mid tempo", "midtempo", "medium tempo") -> { found += "tempo"; intent = intent.copy(tempo = DjTempo.MID) }
        }

        val count = songsCount.find(text)?.groupValues?.get(1)?.toIntOrNull()
            // the cleaned text has lost the point in "1.5 hours"
            ?: (hoursCount.find(request.lowercase()) ?: hoursCount.find(text))?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()?.let { (it * 15).toInt() }
            ?: minutesCount.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { it / 4 }
            ?: when { has(text, "half an hour") -> 8; has(text, "an hour") || has(text, "one hour") -> 15; else -> null }
        if (count != null) { found += "count"; intent = intent.copy(count = count.coerceIn(5, DjIntent.MAX_COUNT)) }

        fun ruledOut(value: String) = unwanted.any { norm(it) == norm(value) }
        val genreHits = (vocabulary.genres.filter { has(rest, norm(it)) } + genres.filter { has(rest, it) }).distinctBy(::norm).filterNot(::ruledOut)
        val artistHits = artistNames.filterNot(::ruledOut)

        if (unwanted.isNotEmpty()) {
            found += "avoid"
            intent = intent.copy(avoid = (intent.avoid + unwanted).distinctBy(::norm), genres = intent.genres.filterNot(::ruledOut), artists = intent.artists.filterNot(::ruledOut))
        }
        // mood genres stay a hint scored at pick time, genres here are only the ones the request names
        if (genreHits.isNotEmpty()) {
            found += "genres"
            val replace = base != null && listOf("switch to", "change to", "only", "now", "instead").any { has(text, it) }
            val kept = if (replace) emptyList() else intent.genres
            intent = intent.copy(genres = (genreHits + kept).distinctBy(::norm).filter { g -> intent.avoid.none { norm(it) == norm(g) } }.take(6))
        }
        if (artistHits.isNotEmpty()) { found += "artists"; intent = intent.copy(artists = (artistHits + intent.artists).distinctBy(::norm).take(6)) }
        if (likeTerms.isNotEmpty()) { found += "search"; intent = intent.copy(search = (likeTerms + intent.search).distinct().take(4)) }

        // words no rule knows are looked for, together with the genre or mood beside them: "christian rock", "happy birthday"
        val left = used.sortedByDescending { it.length }.fold(rest) { t, phrase -> t.without(phrase) }.split(' ')
            .filter { it !in stop && it !in negators && it.length > 1 && it.toIntOrNull() == null && it !in words && !decadeWord.matches(it) }
        val known = (genreHits.map(::norm) + mood.map { it.first }).flatMap { it.split(' ') }.toSet()
        if ((base == null || found.isEmpty()) && artistHits.isEmpty() && likeTerms.isEmpty()) {
            val moodWords = mood.flatMap { it.first.split(' ') }.distinct().joinToString(" ")
            val free = listOf(left.take(5).joinToString(" ").takeIf { left.any { word -> word !in known } }.orEmpty(), moodWords.takeIf { genreHits.isEmpty() }.orEmpty())
                .filter { it.isNotBlank() }.distinct()
            if (free.isNotEmpty()) intent = (if (base == null) intent else DjIntent(title = title(request))).copy(search = free)
        }
        return DjParse(intent, found)
    }

    private val moodWords = moods.flatMap { it.first }.toSet()
    private val TEMPO_WORDS = setOf("slow", "fast", "uptempo", "up tempo", "mid tempo", "midtempo")
    private val decadeWord = Regex("(?:19|20)?\\d0'?s")
    // the artists the listener has most of come first
    private const val BEST_KNOWN = 30

    private fun match(phrase: String, vocabulary: DjVocabulary): String? {
        val words = phrase.split(' ')
        for (n in minOf(4, words.size) downTo 1) {
            val head = words.take(n).joinToString(" ")
            if (head == "vocals" || head == "singing") return "vocals"
            (vocabulary.genres + vocabulary.artists).firstOrNull { norm(it) == head }?.let { return it }
            genres.firstOrNull { it == head || "${it}s" == head }?.let { return it }
        }
        return null
    }

    // hard constraints come only from the request words, the small model adds soft expansions
    fun merge(model: DjIntent, keywords: DjParse, request: String, steering: Boolean = false): DjIntent {
        val k = keywords.intent
        val f = keywords.found
        val text = norm(request)
        val avoid = (k.avoid + model.avoid.filter { has(text, norm(it)) }).distinctBy(::norm)
        fun allowed(values: List<String>) = values.filter { v -> avoid.none { norm(it) == norm(v) } }
        val keywordEnergy = steering || "energy" in f || "moods" in f
        // a steer the rules understand keeps the set's genres, the model only reshapes ones they can't read
        val understood = steering && f.isNotEmpty()
        return k.copy(
            title = model.title.ifBlank { k.title },
            energyStart = if (keywordEnergy) k.energyStart else model.energyStart,
            energyEnd = if (keywordEnergy) k.energyEnd else model.energyEnd,
            moods = (k.moods + if (understood) emptyList() else model.moods).distinctBy(::norm).take(6),
            genres = allowed(if ("genres" in f || understood) k.genres else model.genres + k.genres).distinctBy(::norm).take(6),
            artists = allowed(k.artists + model.artists.filter { has(text, norm(it)) }).distinctBy(::norm).take(6),
            avoid = avoid,
            tempo = if (steering || "tempo" in f || "moods" in f) k.tempo else model.tempo,
            search = allowed(k.search + if (understood) emptyList() else model.search).distinct().take(4),
        )
    }

    private fun title(request: String): String {
        val clean = request.trim().replace(Regex("\\s+"), " ").take(40).trimEnd(',', '.', ' ')
        return clean.replaceFirstChar { it.uppercase() }
    }
}
