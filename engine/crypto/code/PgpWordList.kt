package wormhole.core.crypto.code

/**
 * The PGP Word List, transcribed verbatim from upstream (pinned `e2c3f35`):
 * `upstream/magic-wormhole/src/wormhole/_wordlist.py:16-273` (`raw_words`).
 *
 * Source notes (verbatim from that file):
 *   "The PGP Word List, which maps bytes to phonetically-distinct words. There
 *    are two lists, even and odd, and encodings should alternate between them to
 *    detect dropped words. https://en.wikipedia.org/wiki/PGP_Words
 *    Thanks to Warren Guy for transcribing them:
 *    https://github.com/warrenguy/javascript-pgp-word-list"
 *
 * Each entry is `[even_word, odd_word]` (Python column order), keyed by byte
 * `00`..`FF`. Capitalization is preserved exactly as upstream: generation
 * lowercases at runtime, but `byte_to_*_word` returns the original spelling.
 *
 * Python generation (`choose_words`, _wordlist.py:313-321) is ODD FIRST:
 *   index 0 -> byte_to_odd_word = pair.second.lower()
 *   index 1 -> byte_to_even_word = pair.first.lower()
 * Completions (`get_completions`, :291-311) use dash count parity: even -> odd
 * set, odd -> even set (same alternation).
 *
 * Known-answer tests from `src/wormhole/test/test_wordlist.py` (verbatim):
 *   gc("ar",2) == {"armistice-", "article-"}
 *   gc("armis",2) == {"armistice-"}
 *   gc("armistice",2) == {"armistice-"}
 *   len(gc("armistice-",2)) == 256
 *   gc("armistice-ba",2) == {"armistice-baboon","armistice-backfield",
 *                            "armistice-backward","armistice-banjo"}
 *   gc("armistice-ba",3) == same four with trailing "-"
 *   gc("armistice-baboon",2) == {"armistice-baboon"}
 *   gc("armistice-baboon",3)/(4) end with "-"
 *   os.urandom mocked [b"\x04", b"\x10"]: choose_words(2) == "alkali-assume"
 *     (byte 0x04 odd = "alkali"; byte 0x10 even = "assume")
 */

/** One byte-keyed PGP word pair: [even word, odd word] (Python column order). */
data class PgpWordPair(val even: String, val odd: String)

/**
 * Immutable 256-entry PGP word list, ordered by byte 00..FF.
 * No global mutable state: the backing array is private and every exposed
 * collection is read-only.
 */
class PgpWordList private constructor(private val entries: List<PgpWordPair>) {

    val size: Int get() = entries.size

    /** Byte -> even word (Python `byte_to_even_word`, index [0]). */
    fun evenWord(byte: UByte): String = entries[byte.toInt()].even

    /** Byte -> odd word (Python `byte_to_odd_word`, index [1]). */
    fun oddWord(byte: UByte): String = entries[byte.toInt()].odd

    /** Pair at byte value, preserving original capitalization. */
    fun pair(byte: UByte): PgpWordPair = entries[byte.toInt()]

    /** Lowercased even words, derived by `.lowercase()` like Python. */
    val evenWordsLowercase: Set<String> by lazy {
        entries.mapTo(LinkedHashSet(entries.size)) { it.even.lowercase() }
    }

    /** Lowercased odd words, derived by `.lowercase()` like Python. */
    val oddWordsLowercase: Set<String> by lazy {
        entries.mapTo(LinkedHashSet(entries.size)) { it.odd.lowercase() }
    }

    /**
     * Python `get_completions(prefix, num_words=2)`: dash-count parity selects
     * the odd set at even counts, even set at odd counts; completion appends '-'
     * while more words are expected. Returns a set (insertion-ordered here).
     */
    fun getCompletions(prefix: String, numWords: Int = 2): Set<String> {
        val count = prefix.count { it == '-' }
        val words = if (count % 2 == 0) oddWordsLowercase else evenWordsLowercase
        val lastPartial = prefix.substringAfterLast('-', prefix)
        val lp = lastPartial.length
        val completions = LinkedHashSet<String>()
        for (word in words) {
            if (word.startsWith(lastPartial)) {
                val suffix = if (lp == 0) prefix + word else prefix.dropLast(lp) + word
                completions.add(if (count + 1 < numWords) "$suffix-" else suffix)
            }
        }
        return completions
    }

    /**
     * Python `choose_words(length)` is odd-first, one CSPRNG byte per word.
     * Byte source is injected (allocation layer supplies `java.security.SecureRandom`
     * or a deterministic test source) so this class holds no mutable state.
     */
    fun chooseWords(length: Int, randomByte: () -> UByte): String {
        require(length >= 0) { "length must be non-negative" }
        val words = ArrayList<String>(length)
        for (i in 0 until length) {
            val b = randomByte()
            words.add(if (i % 2 == 0) oddWord(b).lowercase() else evenWord(b).lowercase())
        }
        return words.joinToString("-")
    }

    /** Immutable snapshot of every pair, byte order 00..FF. */
    fun allPairs(): List<PgpWordPair> = entries.toList()

    companion object {
        private val RAW_WORDS: List<PgpWordPair> = listOf(
            /* 00 */ PgpWordPair("aardvark", "adroitness"),
            /* 01 */ PgpWordPair("absurd", "adviser"),
            /* 02 */ PgpWordPair("accrue", "aftermath"),
            /* 03 */ PgpWordPair("acme", "aggregate"),
            /* 04 */ PgpWordPair("adrift", "alkali"),
            /* 05 */ PgpWordPair("adult", "almighty"),
            /* 06 */ PgpWordPair("afflict", "amulet"),
            /* 07 */ PgpWordPair("ahead", "amusement"),
            /* 08 */ PgpWordPair("aimless", "antenna"),
            /* 09 */ PgpWordPair("Algol", "applicant"),
            /* 0A */ PgpWordPair("allow", "Apollo"),
            /* 0B */ PgpWordPair("alone", "armistice"),
            /* 0C */ PgpWordPair("ammo", "article"),
            /* 0D */ PgpWordPair("ancient", "asteroid"),
            /* 0E */ PgpWordPair("apple", "Atlantic"),
            /* 0F */ PgpWordPair("artist", "atmosphere"),
            /* 10 */ PgpWordPair("assume", "autopsy"),
            /* 11 */ PgpWordPair("Athens", "Babylon"),
            /* 12 */ PgpWordPair("atlas", "backwater"),
            /* 13 */ PgpWordPair("Aztec", "barbecue"),
            /* 14 */ PgpWordPair("baboon", "belowground"),
            /* 15 */ PgpWordPair("backfield", "bifocals"),
            /* 16 */ PgpWordPair("backward", "bodyguard"),
            /* 17 */ PgpWordPair("banjo", "bookseller"),
            /* 18 */ PgpWordPair("beaming", "borderline"),
            /* 19 */ PgpWordPair("bedlamp", "bottomless"),
            /* 1A */ PgpWordPair("beehive", "Bradbury"),
            /* 1B */ PgpWordPair("beeswax", "bravado"),
            /* 1C */ PgpWordPair("befriend", "Brazilian"),
            /* 1D */ PgpWordPair("Belfast", "breakaway"),
            /* 1E */ PgpWordPair("berserk", "Burlington"),
            /* 1F */ PgpWordPair("billiard", "businessman"),
            /* 20 */ PgpWordPair("bison", "butterfat"),
            /* 21 */ PgpWordPair("blackjack", "Camelot"),
            /* 22 */ PgpWordPair("blockade", "candidate"),
            /* 23 */ PgpWordPair("blowtorch", "cannonball"),
            /* 24 */ PgpWordPair("bluebird", "Capricorn"),
            /* 25 */ PgpWordPair("bombast", "caravan"),
            /* 26 */ PgpWordPair("bookshelf", "caretaker"),
            /* 27 */ PgpWordPair("brackish", "celebrate"),
            /* 28 */ PgpWordPair("breadline", "cellulose"),
            /* 29 */ PgpWordPair("breakup", "certify"),
            /* 2A */ PgpWordPair("brickyard", "chambermaid"),
            /* 2B */ PgpWordPair("briefcase", "Cherokee"),
            /* 2C */ PgpWordPair("Burbank", "Chicago"),
            /* 2D */ PgpWordPair("button", "clergyman"),
            /* 2E */ PgpWordPair("buzzard", "coherence"),
            /* 2F */ PgpWordPair("cement", "combustion"),
            /* 30 */ PgpWordPair("chairlift", "commando"),
            /* 31 */ PgpWordPair("chatter", "company"),
            /* 32 */ PgpWordPair("checkup", "component"),
            /* 33 */ PgpWordPair("chisel", "concurrent"),
            /* 34 */ PgpWordPair("choking", "confidence"),
            /* 35 */ PgpWordPair("chopper", "conformist"),
            /* 36 */ PgpWordPair("Christmas", "congregate"),
            /* 37 */ PgpWordPair("clamshell", "consensus"),
            /* 38 */ PgpWordPair("classic", "consulting"),
            /* 39 */ PgpWordPair("classroom", "corporate"),
            /* 3A */ PgpWordPair("cleanup", "corrosion"),
            /* 3B */ PgpWordPair("clockwork", "councilman"),
            /* 3C */ PgpWordPair("cobra", "crossover"),
            /* 3D */ PgpWordPair("commence", "crucifix"),
            /* 3E */ PgpWordPair("concert", "cumbersome"),
            /* 3F */ PgpWordPair("cowbell", "customer"),
            /* 40 */ PgpWordPair("crackdown", "Dakota"),
            /* 41 */ PgpWordPair("cranky", "decadence"),
            /* 42 */ PgpWordPair("crowfoot", "December"),
            /* 43 */ PgpWordPair("crucial", "decimal"),
            /* 44 */ PgpWordPair("crumpled", "designing"),
            /* 45 */ PgpWordPair("crusade", "detector"),
            /* 46 */ PgpWordPair("cubic", "detergent"),
            /* 47 */ PgpWordPair("dashboard", "determine"),
            /* 48 */ PgpWordPair("deadbolt", "dictator"),
            /* 49 */ PgpWordPair("deckhand", "dinosaur"),
            /* 4A */ PgpWordPair("dogsled", "direction"),
            /* 4B */ PgpWordPair("dragnet", "disable"),
            /* 4C */ PgpWordPair("drainage", "disbelief"),
            /* 4D */ PgpWordPair("dreadful", "disruptive"),
            /* 4E */ PgpWordPair("drifter", "distortion"),
            /* 4F */ PgpWordPair("dropper", "document"),
            /* 50 */ PgpWordPair("drumbeat", "embezzle"),
            /* 51 */ PgpWordPair("drunken", "enchanting"),
            /* 52 */ PgpWordPair("Dupont", "enrollment"),
            /* 53 */ PgpWordPair("dwelling", "enterprise"),
            /* 54 */ PgpWordPair("eating", "equation"),
            /* 55 */ PgpWordPair("edict", "equipment"),
            /* 56 */ PgpWordPair("egghead", "escapade"),
            /* 57 */ PgpWordPair("eightball", "Eskimo"),
            /* 58 */ PgpWordPair("endorse", "everyday"),
            /* 59 */ PgpWordPair("endow", "examine"),
            /* 5A */ PgpWordPair("enlist", "existence"),
            /* 5B */ PgpWordPair("erase", "exodus"),
            /* 5C */ PgpWordPair("escape", "fascinate"),
            /* 5D */ PgpWordPair("exceed", "filament"),
            /* 5E */ PgpWordPair("eyeglass", "finicky"),
            /* 5F */ PgpWordPair("eyetooth", "forever"),
            /* 60 */ PgpWordPair("facial", "fortitude"),
            /* 61 */ PgpWordPair("fallout", "frequency"),
            /* 62 */ PgpWordPair("flagpole", "gadgetry"),
            /* 63 */ PgpWordPair("flatfoot", "Galveston"),
            /* 64 */ PgpWordPair("flytrap", "getaway"),
            /* 65 */ PgpWordPair("fracture", "glossary"),
            /* 66 */ PgpWordPair("framework", "gossamer"),
            /* 67 */ PgpWordPair("freedom", "graduate"),
            /* 68 */ PgpWordPair("frighten", "gravity"),
            /* 69 */ PgpWordPair("gazelle", "guitarist"),
            /* 6A */ PgpWordPair("Geiger", "hamburger"),
            /* 6B */ PgpWordPair("glitter", "Hamilton"),
            /* 6C */ PgpWordPair("glucose", "handiwork"),
            /* 6D */ PgpWordPair("goggles", "hazardous"),
            /* 6E */ PgpWordPair("goldfish", "headwaters"),
            /* 6F */ PgpWordPair("gremlin", "hemisphere"),
            /* 70 */ PgpWordPair("guidance", "hesitate"),
            /* 71 */ PgpWordPair("hamlet", "hideaway"),
            /* 72 */ PgpWordPair("highchair", "holiness"),
            /* 73 */ PgpWordPair("hockey", "hurricane"),
            /* 74 */ PgpWordPair("indoors", "hydraulic"),
            /* 75 */ PgpWordPair("indulge", "impartial"),
            /* 76 */ PgpWordPair("inverse", "impetus"),
            /* 77 */ PgpWordPair("involve", "inception"),
            /* 78 */ PgpWordPair("island", "indigo"),
            /* 79 */ PgpWordPair("jawbone", "inertia"),
            /* 7A */ PgpWordPair("keyboard", "infancy"),
            /* 7B */ PgpWordPair("kickoff", "inferno"),
            /* 7C */ PgpWordPair("kiwi", "informant"),
            /* 7D */ PgpWordPair("klaxon", "insincere"),
            /* 7E */ PgpWordPair("locale", "insurgent"),
            /* 7F */ PgpWordPair("lockup", "integrate"),
            /* 80 */ PgpWordPair("merit", "intention"),
            /* 81 */ PgpWordPair("minnow", "inventive"),
            /* 82 */ PgpWordPair("miser", "Istanbul"),
            /* 83 */ PgpWordPair("Mohawk", "Jamaica"),
            /* 84 */ PgpWordPair("mural", "Jupiter"),
            /* 85 */ PgpWordPair("music", "leprosy"),
            /* 86 */ PgpWordPair("necklace", "letterhead"),
            /* 87 */ PgpWordPair("Neptune", "liberty"),
            /* 88 */ PgpWordPair("newborn", "maritime"),
            /* 89 */ PgpWordPair("nightbird", "matchmaker"),
            /* 8A */ PgpWordPair("Oakland", "maverick"),
            /* 8B */ PgpWordPair("obtuse", "Medusa"),
            /* 8C */ PgpWordPair("offload", "megaton"),
            /* 8D */ PgpWordPair("optic", "microscope"),
            /* 8E */ PgpWordPair("orca", "microwave"),
            /* 8F */ PgpWordPair("payday", "midsummer"),
            /* 90 */ PgpWordPair("peachy", "millionaire"),
            /* 91 */ PgpWordPair("pheasant", "miracle"),
            /* 92 */ PgpWordPair("physique", "misnomer"),
            /* 93 */ PgpWordPair("playhouse", "molasses"),
            /* 94 */ PgpWordPair("Pluto", "molecule"),
            /* 95 */ PgpWordPair("preclude", "Montana"),
            /* 96 */ PgpWordPair("prefer", "monument"),
            /* 97 */ PgpWordPair("preshrunk", "mosquito"),
            /* 98 */ PgpWordPair("printer", "narrative"),
            /* 99 */ PgpWordPair("prowler", "nebula"),
            /* 9A */ PgpWordPair("pupil", "newsletter"),
            /* 9B */ PgpWordPair("puppy", "Norwegian"),
            /* 9C */ PgpWordPair("python", "October"),
            /* 9D */ PgpWordPair("quadrant", "Ohio"),
            /* 9E */ PgpWordPair("quiver", "onlooker"),
            /* 9F */ PgpWordPair("quota", "opulent"),
            /* A0 */ PgpWordPair("ragtime", "Orlando"),
            /* A1 */ PgpWordPair("ratchet", "outfielder"),
            /* A2 */ PgpWordPair("rebirth", "Pacific"),
            /* A3 */ PgpWordPair("reform", "pandemic"),
            /* A4 */ PgpWordPair("regain", "Pandora"),
            /* A5 */ PgpWordPair("reindeer", "paperweight"),
            /* A6 */ PgpWordPair("rematch", "paragon"),
            /* A7 */ PgpWordPair("repay", "paragraph"),
            /* A8 */ PgpWordPair("retouch", "paramount"),
            /* A9 */ PgpWordPair("revenge", "passenger"),
            /* AA */ PgpWordPair("reward", "pedigree"),
            /* AB */ PgpWordPair("rhythm", "Pegasus"),
            /* AC */ PgpWordPair("ribcage", "penetrate"),
            /* AD */ PgpWordPair("ringbolt", "perceptive"),
            /* AE */ PgpWordPair("robust", "performance"),
            /* AF */ PgpWordPair("rocker", "pharmacy"),
            /* B0 */ PgpWordPair("ruffled", "phonetic"),
            /* B1 */ PgpWordPair("sailboat", "photograph"),
            /* B2 */ PgpWordPair("sawdust", "pioneer"),
            /* B3 */ PgpWordPair("scallion", "pocketful"),
            /* B4 */ PgpWordPair("scenic", "politeness"),
            /* B5 */ PgpWordPair("scorecard", "positive"),
            /* B6 */ PgpWordPair("Scotland", "potato"),
            /* B7 */ PgpWordPair("seabird", "processor"),
            /* B8 */ PgpWordPair("select", "provincial"),
            /* B9 */ PgpWordPair("sentence", "proximate"),
            /* BA */ PgpWordPair("shadow", "puberty"),
            /* BB */ PgpWordPair("shamrock", "publisher"),
            /* BC */ PgpWordPair("showgirl", "pyramid"),
            /* BD */ PgpWordPair("skullcap", "quantity"),
            /* BE */ PgpWordPair("skydive", "racketeer"),
            /* BF */ PgpWordPair("slingshot", "rebellion"),
            /* C0 */ PgpWordPair("slowdown", "recipe"),
            /* C1 */ PgpWordPair("snapline", "recover"),
            /* C2 */ PgpWordPair("snapshot", "repellent"),
            /* C3 */ PgpWordPair("snowcap", "replica"),
            /* C4 */ PgpWordPair("snowslide", "reproduce"),
            /* C5 */ PgpWordPair("solo", "resistor"),
            /* C6 */ PgpWordPair("southward", "responsive"),
            /* C7 */ PgpWordPair("soybean", "retraction"),
            /* C8 */ PgpWordPair("spaniel", "retrieval"),
            /* C9 */ PgpWordPair("spearhead", "retrospect"),
            /* CA */ PgpWordPair("spellbind", "revenue"),
            /* CB */ PgpWordPair("spheroid", "revival"),
            /* CC */ PgpWordPair("spigot", "revolver"),
            /* CD */ PgpWordPair("spindle", "sandalwood"),
            /* CE */ PgpWordPair("spyglass", "sardonic"),
            /* CF */ PgpWordPair("stagehand", "Saturday"),
            /* D0 */ PgpWordPair("stagnate", "savagery"),
            /* D1 */ PgpWordPair("stairway", "scavenger"),
            /* D2 */ PgpWordPair("standard", "sensation"),
            /* D3 */ PgpWordPair("stapler", "sociable"),
            /* D4 */ PgpWordPair("steamship", "souvenir"),
            /* D5 */ PgpWordPair("sterling", "specialist"),
            /* D6 */ PgpWordPair("stockman", "speculate"),
            /* D7 */ PgpWordPair("stopwatch", "stethoscope"),
            /* D8 */ PgpWordPair("stormy", "stupendous"),
            /* D9 */ PgpWordPair("sugar", "supportive"),
            /* DA */ PgpWordPair("surmount", "surrender"),
            /* DB */ PgpWordPair("suspense", "suspicious"),
            /* DC */ PgpWordPair("sweatband", "sympathy"),
            /* DD */ PgpWordPair("swelter", "tambourine"),
            /* DE */ PgpWordPair("tactics", "telephone"),
            /* DF */ PgpWordPair("talon", "therapist"),
            /* E0 */ PgpWordPair("tapeworm", "tobacco"),
            /* E1 */ PgpWordPair("tempest", "tolerance"),
            /* E2 */ PgpWordPair("tiger", "tomorrow"),
            /* E3 */ PgpWordPair("tissue", "torpedo"),
            /* E4 */ PgpWordPair("tonic", "tradition"),
            /* E5 */ PgpWordPair("topmost", "travesty"),
            /* E6 */ PgpWordPair("tracker", "trombonist"),
            /* E7 */ PgpWordPair("transit", "truncated"),
            /* E8 */ PgpWordPair("trauma", "typewriter"),
            /* E9 */ PgpWordPair("treadmill", "ultimate"),
            /* EA */ PgpWordPair("Trojan", "undaunted"),
            /* EB */ PgpWordPair("trouble", "underfoot"),
            /* EC */ PgpWordPair("tumor", "unicorn"),
            /* ED */ PgpWordPair("tunnel", "unify"),
            /* EE */ PgpWordPair("tycoon", "universe"),
            /* EF */ PgpWordPair("uncut", "unravel"),
            /* F0 */ PgpWordPair("unearth", "upcoming"),
            /* F1 */ PgpWordPair("unwind", "vacancy"),
            /* F2 */ PgpWordPair("uproot", "vagabond"),
            /* F3 */ PgpWordPair("upset", "vertigo"),
            /* F4 */ PgpWordPair("upshot", "Virginia"),
            /* F5 */ PgpWordPair("vapor", "visitor"),
            /* F6 */ PgpWordPair("village", "vocalist"),
            /* F7 */ PgpWordPair("virus", "voyager"),
            /* F8 */ PgpWordPair("Vulcan", "warranty"),
            /* F9 */ PgpWordPair("waffle", "Waterloo"),
            /* FA */ PgpWordPair("wallet", "whimsical"),
            /* FB */ PgpWordPair("watchword", "Wichita"),
            /* FC */ PgpWordPair("wayside", "Wilmington"),
            /* FD */ PgpWordPair("willow", "Wyoming"),
            /* FE */ PgpWordPair("woodlark", "yesteryear"),
            /* FF */ PgpWordPair("Zulu", "Yucatan"),
        )

        /** The single canonical instance; immutable, safe to share. */
        @JvmField
        val INSTANCE: PgpWordList = PgpWordList(RAW_WORDS)
    }
}
