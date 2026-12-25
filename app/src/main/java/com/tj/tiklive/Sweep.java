package com.tj.tiklive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Round 23 (Tj, 2026-12-24: "a search for the browse section which runs in the background automatically ... female names like
 * Kayla, Lauren, etc. And female type topics like beautiful, fit check, etc. ... hundreds of searches to continually add more
 * live streams", then "I just want women"), phone: which words the background search asks TikTok's LIVE search next, and how fast.
 *
 * The words are first names of women who are adults now (names given mostly 1980-2003) and topics women go live about, both
 * picked by Tj's preferences (round 25, 2026-12-25). Each word's results are remembered on the phone (a small file), so every
 * visit goes on where the last one stopped: words that found lives come first, the rest take turns, words that found nothing
 * rest for days.
 *
 * The pace: one search at a time, {@link #FAST_GAP_MS} apart for the first {@link #FAST_CALLS} of a run, then
 * {@link #STEP_GAP_MS}: 3 s at first, a step quicker (down to 1.5 s) after every {@link #STEP_CLEAN} searches TikTok answered
 * normally (round 25, Tj: "see if it can search them faster"). When TikTok shows a check or answers 403/429 the app's shared
 * pause stops everything as before, the quicker steps are gone ({@link #cap}: the step that met the stop is not tried again
 * for two weeks), and the next runs are slower ({@link #level}: doubled each time, one step back per quiet day). Nothing here
 * avoids a check.
 *
 * Pure (no Android; clocks are passed in), unit-tested. Thread-safe: every method that touches the words is synchronized.
 */
final class Sweep {
    static final String FILE = "sweep.tsv";

    static final int NAME = 0, TOPIC = 1;

    // ---------------------------------------------------------------- the words

    /**
     * Women's names the phone searches by itself (round 25: search list updated to Tj's preferences). First names given mostly
     * between 1980 and 2003 (checked against US birth figures), then pairs many women write as their shown name. Left out on
     * purpose: names popular for children after 2000 and names men have as often.
     */
    static final String[] NAMES = {
            "kayla", "lauren", "ashley", "megan", "emily", "rachel", "hannah", "samantha", "katie", "sarah",
            "kelsey", "amanda", "haley", "molly", "caitlin", "lindsey", "jessica", "paige", "brittany", "allison",
            "heather", "jenna", "erin", "chelsea", "kaitlyn", "brooke", "katelyn", "abby", "whitney", "shelby",
            "meghan", "bethany", "mallory", "lindsay", "kristen", "holly", "kelly", "amber", "anna", "rebecca",
            "katherine", "carly", "cassidy", "nicole", "kaitlin", "brittney", "sara", "jillian", "meredith", "kirsten",
            "hayley", "stephanie", "alyssa", "emilee", "madeline", "cassie", "kasey", "lacey", "rachael", "rebekah",
            "meagan", "ashleigh", "ashlee", "chelsey", "kelsie", "katlyn", "caitlyn", "kristin", "krista", "kristina",
            "jaclyn", "alison", "miranda", "carley", "kacie", "maggie", "colleen", "bridget", "shannon", "kara",
            "tara", "kathryn", "caroline", "julianne", "joanna", "julia", "elizabeth", "britney", "chelsie", "kelsi",
            "kelsea", "lyndsey", "lyndsay", "linsey", "stefanie", "nichole", "becca", "bekah", "brenna", "breanne",
            "brianne", "karly", "karley", "karli", "karissa", "carissa", "kaleigh", "kaley", "kassidy", "haleigh",
            "hallie", "hanna", "katelynn", "kaitlynn", "katlin", "emilie", "alexandra", "tori", "tess", "ally",
            "kate", "katy", "kathleen", "gillian", "allyson", "alyson", "corinne", "maura", "keely", "taryn",
            "michaela", "rhiannon", "elyse", "autumn", "cheyenne", "kacey", "kaci", "leanna", "leanne", "kari",
            "kelli", "kellie", "shauna", "jacquelyn", "lauryn", "jena", "jenn", "jenny", "jennifer", "melissa",
            "laura", "heidi", "amy", "april", "kristy", "christina", "siobhan", "niamh", "aoife", "sinead",
            "gemma", "kirsty", "bronwyn", "ailish", "shayna", "johanna", "ashley nicole", "kayla marie", "emily rose", "hannah marie",
            "megan marie", "sarah beth", "katie lynn", "lauren ashley", "samantha jo", "rachel ann", "haley rae", "jessica lynn", "amanda lynn", "brittany nicole",
            "kelsey lynn", "molly ann", "anna leigh", "katie jo", "emily ann", "hannah rose", "sarah ann", "ashley marie", "kayla rae", "amber lynn",
            "jenna marie", "mary beth", "mary kate", "heather marie", "lauren elizabeth", "sara beth", "hannah leigh", "emily kate", "katie ann", "kaitlyn marie",
            "courtney lynn", "chelsea marie", "brooke ashley", "allison marie", "abby lynn", "lindsey marie", "erin elizabeth", "paige marie", "shelby lynn", "anna marie",
            "brittany lynn", "ashley lynn", "samantha marie", "rachel marie", "jamie lynn", "carly rae", "hannah kate", "sarah jane", "lacey jo", "kelly ann",
            "megan rose", "haley nicole", "rebecca jane",
    };

    /**
     * Women's first names TikLive knows as such ({@link #womansName}, the "Women" filter) but does not search by itself: which
     * names are searched never changes who the filter takes for a woman.
     */
    static final String[] KNOWN_NAMES = {
            "courtney", "danielle", "tiffany", "vanessa", "crystal", "kimberly", "michelle", "monica", "natalie", "natasha",
            "veronica", "bianca", "diana", "adriana", "gabriela", "alejandra", "karina", "marissa", "cassandra", "brandi",
            "candace", "keisha", "latoya", "ebony", "jasmine", "brianna", "destiny", "sierra", "lisa", "angela",
            "erica", "tanya", "katrina", "misty", "stacy", "tracy", "wendy", "denise", "yolanda", "maribel",
            "maricela", "leticia", "claudia", "patricia", "sandra", "carolina", "paola", "yesenia", "brenda", "cynthia",
            "lorena", "marisol", "rocio", "viviana", "liliana", "guadalupe", "rosa", "carmen", "teresa", "kendra",
            "krystal", "latasha", "leslie", "maria", "marie", "melanie", "priscilla", "raven", "sabrina", "selena",
            "sharon", "sheena", "sonia", "susan", "tabitha", "tamara", "tasha", "tatiana", "theresa", "tina",
            "toni", "trisha", "valerie", "victoria", "virginia", "yvette", "yvonne", "alicia", "alisha", "ana",
            "andrea", "angelica", "annie", "ariel", "barbara", "becky", "beth", "bonnie", "brandy", "carrie",
            "catherine", "charlene", "christine", "cindy", "cristina", "dana", "dawn", "deanna", "debbie", "deja",
            "desiree", "diamond", "dominique", "erika", "felicia", "gina", "ginger", "gloria", "imani", "irene",
            "ivette", "jackie", "jacqueline", "janelle", "janet", "janice", "jeanette", "jessie", "julie", "kiara",
            "kiersten", "krystle", "lakeisha", "latisha", "linda", "lori", "margaret", "marina", "martha", "mary",
            "mercedes", "mindy", "monique", "nadia", "nancy", "nina", "pamela", "paula", "penny", "ramona",
            "regina", "renee", "rhonda", "robin", "roxanne", "ruth", "sasha", "shana", "shanice", "sheila",
            "sherry", "simone", "stacey", "sylvia", "tammy", "tonya", "christy", "connie", "donna", "ellen",
            "gretchen", "hillary", "jazmin", "jodi", "jolene", "karen", "kathy", "kassandra", "kim", "lakisha",
            "larissa", "lena", "lucia", "mandy", "margarita", "marisa", "marlene", "mayra", "melinda", "melody",
            "michele", "miriam", "nadine", "nikki", "norma", "raquel", "roxana", "sally", "shantel", "shawna",
            "sherri", "sonya", "susana", "suzanne", "tameka", "tania", "tanisha", "tricia", "vicky", "vivian",
            "xiomara", "araceli", "blanca", "celeste", "graciela", "iris", "magdalena", "mireya", "silvia",
    };

    /**
     * What women go live about, Tj's own examples first ("beautiful, fit check"); round 25: search list updated to Tj's
     * preferences. Only topics whose lives are mostly women's: general ones (music, games, running, just chatting) are left
     * out since Tj wants "just women" (2026-12-24).
     */
    static final String[] TOPICS = {
            "beautiful", "fit check", "women", "blonde", "get ready with me", "grwm", "outfit check", "makeup", "ladies", "brunette",
            "ootd", "redhead", "hair and makeup", "women in their 20s", "gorgeous", "blonde hair", "women chatting", "makeup tutorial", "single woman", "nails",
            "natural blonde", "ladies night", "skincare routine", "beautiful women", "ginger hair", "makeup and chat", "single in my 20s", "country woman", "wine night", "get unready with me",
            "natural redhead", "outfit ideas", "waitress life", "balayage", "ladies chat", "fashion haul", "spray tan", "pilates", "dress haul", "chit chat grwm",
            "blonde highlights", "flight attendant", "beauty tips", "date night makeup", "southern woman", "strawberry blonde", "thrift haul", "makeup artist", "in my 20s", "nail tech",
            "platinum blonde", "beach waves", "wine and chat", "hairstylist", "leggings haul", "irish woman", "night out makeup", "going out outfit", "esthetician", "dirty blonde",
            "dating in my 20s", "western fashion", "sundress haul", "hot yoga", "texas woman", "press on nails", "coffee and makeup", "midwest woman", "boho fashion", "bride to be",
            "messy bun", "curtain bangs", "barre workout", "british woman", "brow lamination", "self tanner", "concert outfit", "wedding makeup", "scottish woman", "yoga",
            "tattooed woman", "vintage fashion", "dating advice for women", "gel nails", "australian woman", "spa day", "crochet", "alt woman", "romance books", "bachelorette party",
            "bridesmaid dress", "canadian woman", "hair stylist live", "woman to woman", "late night with the ladies", "perfume collection", "self care", "modeling", "goth woman", "winter outfits",
            "sweater weather outfit", "skincare and chat", "women over 21", "gamer woman", "cosmetologist", "blue eyes makeup", "freckles makeup",
    };

    /** Words that must never be searched (brief: adults only; nothing that points at minors or at school). */
    private static final Pattern NOT_ADULT = Pattern.compile(
            "\\b(teen\\w*|tween\\w*|preteen\\w*|minor|minors|under ?age\\w*|under ?18|kid|kids|kiddo\\w*|child\\w*|girl|girls|gurl\\w*|girlie\\w*|boy|boys|"
                    + "young|younger|youth|little|lil|baby|babies|toddler\\w*|infant\\w*|daughter\\w*|son|niece\\w*|jr|junior|school\\w*|highschool\\w*|"
                    + "student\\w*|classroom|homework|class of|grade|grader\\w*|freshman|sophomore|prom|homecoming|cheerleader\\w*|college|campus|dorm|"
                    + "teacher\\w*|jailbait|lolita|loli|barely legal|1[0-7]|sweet sixteen|sixteen|seventeen)\\b", Pattern.CASE_INSENSITIVE);

    /** Whether a word may be searched: only plain letters, digits and spaces, and nothing that points at minors or school. */
    static boolean adult(String word) {
        if (word == null) return false;
        String w = word.trim().toLowerCase(Locale.ROOT);
        return w.matches("[a-z0-9][a-z0-9' ]{1,29}") && !NOT_ADULT.matcher(w).find();
    }

    /** Round 25: words and names Tj does not want searched by themselves; {@link #auto} keeps them out of every automatic search. */
    private static final Pattern NOT_WANTED = Pattern.compile(
            "\\b(wigs?|wigs?(?:tok|install)\\w*|lace ?fronts?|frontals?|weaves?|sew ?ins?|braid\\w*|knotless|cornrow\\w*|locs|dreads?|dreadlocks?|silk ?press|"
                    + "natural hair|afro\\w*|blacks?|black ?(?:wom[ae]n|girl|owned|excellence|hair|queen|creator|live|tiktok)\\w*|africa\\w*|melanin\\w*|nubian|"
                    + "hbcu|brown ?skin\\w*|dark ?skin\\w*|"
                    + "\\w*moms?|mommy\\w*|mommies|mommas?|mom ?life|mom ?tok|moms? ?of\\w*|mums?|mummy|mamas?|mama ?\\w*|mother\\w*|sahm|milfs?|grandma\\w*|granny|"
                    + "parent\\w*|pregnan\\w*|prego|preggo|preggers|maternity|postpartum|trimester|expecting|newborn\\w*|gender reveal|\\w*baby\\w*|"
                    + "breastfe\\w*|midwife|doula|ivf|"
                    + "aaliyah|aliyah|tamika|latonya|lashonda|shaniqua|nakia|tanesha|jada|nia|kiana|kianna|tiana|tierra|tiara|shaniya|zaria|nyla|"
                    + "ayanna|tyra|latrice|tamia|kenya|laquita|shante|lashawn|chantel|shanika|janae|janiya|kenyatta|tyesha|tyisha)\\b",
            Pattern.CASE_INSENSITIVE);

    /**
     * Whether the phone may search {@code word} without being asked: the rule for what TikLive learned from watching, favorites
     * and typed searches (Reco's picks). Nothing about minors, nothing Tj does not want ({@link #NOT_WANTED}), and no first name
     * that is known but not on the searched list. A search Tj types himself is never held back.
     */
    static boolean auto(String word) {
        if (word == null) return false;
        String w = word.trim().toLowerCase(Locale.ROOT);
        if (w.isEmpty() || NOT_ADULT.matcher(w).find() || NOT_WANTED.matcher(w).find()) return false;
        if (SEARCHED.contains(w)) return true;
        Matcher m = LETTERS.matcher(w);
        while (m.find()) if (KNOWN_SET.contains(m.group())) return false;
        return true;
    }

    /** A live that says its host is under 18 or is about school: "15 y/o", "im 16", "17f", "high school", "8th grade", "teen". */
    private static final Pattern MINOR_HINT = Pattern.compile(
            "\\b(?:teen|teens|teenage\\w*|tween\\w*|preteen\\w*|(?<!\\bno )under ?age\\w*|(?<!\\bno )(?<!\\bnot for )minors|middle ?school\\w*|high ?school\\w*|elementary school|"
                    + "(?:[6-9]|1[0-2])th grade\\w*|freshman|sophomore|"
                    + "(?:i'?m|i am|age|aged|turning|just turned) ?1[0-7](?![/0-9]| ?(?:w(?:ee)?ks?|months?|days?|min(?:ute)?s?|hours?|hrs|years? sober|years? clean|lbs|k\\b|%))|1[0-7]f|1[0-7] ?(?:yo|y/o)|1[0-7] ?(?:yrs?|years?) ?olds?)\\b",
            Pattern.CASE_INSENSITIVE);

    /** Whether a live's own words say it is a minor's: such a live is left out of what the background search adds. */
    static boolean minorHint(String text) {
        return text != null && !text.isEmpty() && MINOR_HINT.matcher(text).find();
    }

    private static final Set<String> KNOWN_SET = new HashSet<>(Arrays.asList(KNOWN_NAMES));
    private static final Set<String> NAME_SET = new HashSet<>(Arrays.asList(NAMES));
    private static final Set<String> SEARCHED = new HashSet<>(Arrays.asList(NAMES));
    static { NAME_SET.addAll(KNOWN_SET); SEARCHED.addAll(Arrays.asList(TOPICS)); }
    private static final Set<String> TOPIC_SET = new HashSet<>(Arrays.asList(TOPICS));
    static { TOPIC_SET.addAll(Topics.words(Topics.WOMEN)); TOPIC_SET.addAll(Arrays.asList(Reco.WOMEN_WORDS)); }
    /** Searched, but not taken as a sign that a creator is a woman (words, places and names men have too). */
    private static final Set<String> NOT_A_SIGN = new HashSet<>(Arrays.asList("april", "raven", "crystal", "diamond", "destiny", "sierra", "ginger", "misty",
            "penny", "robin", "toni", "leslie", "dominique", "ariel", "jackie", "jessie", "dana", "tracy", "stacy", "stacey", "shannon", "sasha", "virginia",
            "carmen", "mercedes", "dawn", "holly", "ebony", "shelby", "courtney", "guadalupe", "rosa", "ana", "kelly", "marina", "marie", "kendra", "andrea",
            "simone", "imani", "mary", "ramona", "regina", "victoria", "selena", "kim", "melody", "iris", "blanca", "celeste", "deja", "karen", "sandra",
            "lena", "lucia", "kara", "tara", "asia", "carolina", "chelsea", "autumn", "cheyenne", "ally", "kasey", "kacey"));

    /** Whether a creator's shown name or @name has, as a word of its own, a first name that is almost only women's. */
    static boolean womansName(String nick, String user) { return hasName(nick) || hasName(user); }

    /**
     * Whether a live found by searching the woman's name {@code word} is by someone who carries it: as a word of their names,
     * or, for names of five letters and more, inside them (@kaylarose22). Names that are also words or men's never count, nor
     * does a creator whose names say a man ("Julian" holds "julia", "Brendan" "brenda").
     */
    static boolean nameHint(String word, String nick, String user) {
        if (word == null || !NAME_SET.contains(word) || NOT_A_SIGN.contains(word)) return false;
        return (carries(word, nick) || carries(word, user)) && Women.textSign(nick, user, "") != Women.MAN;
    }

    /**
     * What a search for {@code word} says of a live it found ({@link Room#womanHint}): 2 when the creator's names carry the
     * woman's name searched, 1 for any other word of the lists here, 0 for a word that says nothing about women.
     */
    static int hintOf(String word, String nick, String user) {
        if (word == null) return 0;
        String w = word.trim().toLowerCase(Locale.ROOT);
        if (nameHint(w, nick, user)) return 2;
        return NAME_SET.contains(w) || TOPIC_SET.contains(w) ? 1 : 0;
    }

    private static boolean carries(String name, String text) {
        if (text == null || text.isEmpty()) return false;
        String t = text.toLowerCase(Locale.ROOT);
        if (name.length() >= 5) return t.contains(name);
        Matcher m = LETTERS.matcher(t);
        while (m.find()) if (m.group().equals(name)) return true;
        return false;
    }

    private static final Pattern LETTERS = Pattern.compile("[a-z]+");

    private static boolean hasName(String text) {
        if (text == null || text.isEmpty()) return false;
        Matcher m = LETTERS.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String w = m.group();
            if (w.length() >= 3 && NAME_SET.contains(w) && !NOT_A_SIGN.contains(w)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- one word's memory

    static final class Word {
        final String text;
        final int kind, order;
        int asks;               // answers so far
        int empty;              // answers in a row with no live at all
        double fresh = -1;      // new lives an ask brings, newest answers weigh most (-1: never asked)
        long at;                // wall clock of its last answer (0: never)
        long handed;            // wall clock when it was last handed out (not saved)

        Word(String text, int kind, int order) { this.text = text; this.kind = kind; this.order = order; }
    }

    /** A word that found lives before is asked again after this long (lives come and go; the phone keeps them 30 minutes). */
    static final long GOOD_AGAIN_MS = 20 * 60_000L;
    /** Any other word after this long. */
    static final long AGAIN_MS = 60 * 60_000L;
    /** A word whose last {@link #DEAD_EMPTY} answers had no live rests this long. */
    static final int DEAD_EMPTY = 2;
    static final long DEAD_MS = 5 * 24 * 3_600_000L;
    static final long HANDED_MS = 10 * 60_000L;
    /** New lives an ask must bring for a word to count as good. */
    static final double GOOD = 3;
    /** Good words asked first in a run, before the others get their turns. */
    static final int GOOD_FIRST = 8;

    private final LinkedHashMap<String, Word> words = new LinkedHashMap<>();
    private int picked;                     // words handed out in this run
    private boolean dirty;

    Sweep() {
        // Two names for each topic, in turn: both lists are reached early, and the names find the most different lives.
        int n = 0, t = 0, o = 0;
        while (n < NAMES.length || t < TOPICS.length) {
            if (t < TOPICS.length) o = put(TOPICS[t++], TOPIC, o);
            for (int i = 0; i < 2 && n < NAMES.length; i++) o = put(NAMES[n++], NAME, o);
        }
    }

    private int put(String w, int kind, int order) {
        if (!adult(w) || words.containsKey(w)) return order;
        words.put(w, new Word(w, kind, order));
        return order + 1;
    }

    synchronized int size() { return words.size(); }
    synchronized Word get(String w) { return words.get(w); }

    /** A new run (Browse opened): the good words lead again. */
    synchronized void newRun() { picked = 0; }

    static boolean dead(Word w, long now) { return w.empty >= DEAD_EMPTY && now - w.at < DEAD_MS && now >= w.at; }

    private static boolean due(Word w, long now) {
        // Handed out a moment ago (its answer never came, or was empty like its neighbours'): the others go first.
        if (now >= w.handed && now - w.handed < HANDED_MS) return false;
        if (w.at == 0 || now < w.at) return true;                 // never asked, or the clock was set back
        return !dead(w, now) && now - w.at >= (w.fresh >= GOOD ? GOOD_AGAIN_MS : AGAIN_MS);
    }

    /**
     * The next word to search, or null when every word was asked lately. The first {@link #GOOD_FIRST} of a run are the words
     * that found most new lives before; then one good word for every two of the others, which take turns: never asked ones in
     * the list's order, then the one asked longest ago (so a visit goes on where the last one stopped).
     */
    synchronized String next(long now) {
        Word good = null, turn = null;
        for (Word w : words.values()) {
            if (!due(w, now)) continue;
            if (w.fresh >= GOOD) { if (good == null || w.fresh > good.fresh) good = w; }
            else if (turn == null || before(w, turn)) turn = w;
        }
        boolean wantGood = picked < GOOD_FIRST || picked % 3 == 0;
        Word w = wantGood ? (good != null ? good : turn) : (turn != null ? turn : good);
        if (w == null) return null;
        picked++;
        w.handed = now;
        return w.text;
    }

    private static boolean before(Word a, Word b) {
        if (a.at != b.at) return a.at < b.at;                    // never asked (0) first, then the longest ago
        return a.order < b.order;
    }

    /** What a search brought: {@code lives} in the answer, {@code fresh} of them new to the phone's list. */
    synchronized void answered(String word, int lives, int fresh, long now) {
        Word w = words.get(word);
        if (w == null) return;
        w.asks++;
        w.at = now;
        w.empty = lives > 0 ? 0 : w.empty + 1;
        w.fresh = w.fresh < 0 ? fresh : 0.5 * w.fresh + 0.5 * fresh;
        dirty = true;
    }

    /** The words that find most, for the log: "kayla 14, makeup 11". */
    synchronized String bestText(int n) {
        List<Word> l = new ArrayList<>();
        for (Word w : words.values()) if (w.fresh > 0) l.add(w);
        Collections.sort(l, (a, b) -> Double.compare(b.fresh, a.fresh));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.size() && i < n; i++) b.append(i == 0 ? "" : ", ").append(l.get(i).text).append(' ').append(Math.round(l.get(i).fresh));
        return b.toString();
    }

    /** "N words, A asked, D resting". */
    synchronized String countText(long now) {
        int asked = 0, rest = 0;
        for (Word w : words.values()) { if (w.at > 0) asked++; if (dead(w, now)) rest++; }
        return words.size() + " words, " + asked + " asked so far, " + rest + " resting (found nothing)";
    }

    // ---------------------------------------------------------------- the pace

    static final long FAST_GAP_MS = 1500, GAP_MS = 3000, AHEAD_GAP_MS = 10_000, MAX_GAP_MS = 24_000;
    static final int FAST_CALLS = 20;
    /** TikTok's stops so far, 0-4: each doubles the gap. */
    static final int MAX_LEVEL = 4;
    static final long LEVEL_DOWN_MS = 24 * 3_600_000L;
    private int level;
    private long levelAt;                    // wall clock of the last change

    /** Round 25: the gap after the quick start, by step: 20, 24, 30, 40 searches a minute. */
    static final long[] STEP_GAP_MS = {GAP_MS, 2500, 2000, FAST_GAP_MS};
    /** Searches TikTok must answer normally at one step before the next, quicker one. */
    static final int STEP_CLEAN = 100;
    /** How long the step that met TikTok's stop is not tried again. */
    static final long CAP_MS = 14 * 24 * 3_600_000L;
    /** Stops closer together than this are the same one. */
    static final long SAME_STOP_MS = 3_600_000L;
    private int step, clean, cap = STEP_GAP_MS.length - 1;
    private long capAt;                      // wall clock of the stop that set the cap (0: none)

    /** Start-to-start gap before search number {@code calls} of a run, {@code ahead} lives waiting that the tablet has not seen. */
    static long gap(int calls, int level, int step, boolean ahead) {
        long g = ahead ? AHEAD_GAP_MS : level > 0 ? GAP_MS : calls < FAST_CALLS ? FAST_GAP_MS : STEP_GAP_MS[step];
        for (int i = 0; i < level; i++) g *= 2;
        return Math.min(g, MAX_GAP_MS);
    }

    /** {@link #gap} with this phone's own slow-downs and steps. */
    synchronized long gapNow(int calls, boolean ahead, long now) { return gap(calls, level(now), step, ahead); }

    /** TikTok answered a search normally at the full pace: after {@link #STEP_CLEAN} of them the next step, never past the cap. */
    synchronized void clean(long now) {
        if (level(now) > 0) return;
        if (capAt > 0 && (now - capAt >= CAP_MS || now < capAt)) { cap = STEP_GAP_MS.length - 1; capAt = 0; dirty = true; }
        if (step >= cap || ++clean < STEP_CLEAN) return;
        step++;
        clean = 0;
        dirty = true;
    }

    /** "step 2 of 4, 24 a minute" and what holds it back, for the log. */
    synchronized String paceText(long now) {
        int l = level(now);
        return "pace step " + (step + 1) + " of " + STEP_GAP_MS.length + ", " + 60_000 / gap(FAST_CALLS, l, step, false) + " a minute"
                + (l > 0 ? " (slower after TikTok's stop: " + l + ")" : "") + (capAt > 0 ? " (not past step " + (cap + 1) + " for now)" : "");
    }

    /** The slow-down steps now: one less for each quiet day since the last stop. */
    synchronized int level(long now) {
        while (level > 0 && now - levelAt >= LEVEL_DOWN_MS) { level--; levelAt += LEVEL_DOWN_MS; dirty = true; }
        return level;
    }

    /** TikTok showed a check or answered 403/429 while the search ran: the next searches are slower. */
    synchronized void refused(long now) {
        level(now);
        level = Math.min(MAX_LEVEL, level + 1);
        levelAt = now;
        // Round 25: the step that met the stop is out for two weeks. One stop is often told twice (the answer, then the end of
        // the run): the second time says nothing new.
        if (capAt == 0 || step > 0 || now - capAt >= SAME_STOP_MS || now < capAt) { cap = Math.max(0, step - 1); capAt = now; }
        step = 0;
        clean = 0;
        dirty = true;
    }

    /** Lives the phone holds beyond what the tablet has: past this the search slows down (no use hurrying). */
    static final int AHEAD = 1000;
    /** The search stops while the phone holds this many lives (the list's limit is 4000). */
    static final int FULL = 3500;
    /** Searches after the tablet's last sign of interest (Browse opened, a page asked, ⟳) before it rests. */
    static final int PER_INTEREST = 250;

    /**
     * Why the search must stop now ("" = go on). {@code sinceInterest}: searches since the tablet last opened Browse or asked
     * for a page. Pure.
     */
    static String stopWhy(int held, int sinceInterest, boolean signedIn, boolean signIn, boolean check, boolean paused) {
        if (signIn) return "sign-in is open on the phone";
        if (check) return "TikTok shows a check on the phone";
        if (paused) return "TikTok asked the phone to slow down";
        if (!signedIn) return "the phone is not signed in to TikTok";
        if (held >= FULL) return "the phone holds " + held + " lives, enough for now";
        if (sinceInterest >= PER_INTEREST) return PER_INTEREST + " searches since Browse was last used";
        return "";
    }

    // ---------------------------------------------------------------- the file

    synchronized boolean dirty() { return dirty; }

    synchronized String save() {
        StringBuilder b = new StringBuilder(words.size() * 32);
        b.append("#\t").append(level).append('\t').append(levelAt).append('\t').append(step).append('\t').append(clean).append('\t')
                .append(cap).append('\t').append(capAt).append('\n');
        for (Word w : words.values()) {
            if (w.at == 0) continue;
            b.append(w.text).append('\t').append(w.asks).append('\t').append(w.empty).append('\t')
                    .append(String.format(Locale.US, "%.2f", w.fresh)).append('\t').append(w.at).append('\n');
        }
        dirty = false;
        return b.toString();
    }

    /** Reads what {@link #save} wrote; damaged lines, words no longer in the lists and times in the future are left out. */
    synchronized void parse(String raw, long now) {
        if (raw == null) return;
        for (String line : raw.split("\n")) {
            String[] f = line.split("\t", -1);
            try {
                if ((f.length == 3 || f.length == 7) && "#".equals(f[0])) {       // 3: before round 25
                    level = Math.max(0, Math.min(MAX_LEVEL, Integer.parseInt(f[1])));
                    levelAt = Math.min(now, Long.parseLong(f[2]));
                    if (f.length == 7) {
                        int top = STEP_GAP_MS.length - 1, c = Integer.parseInt(f[5]), st = Integer.parseInt(f[3]), cl = Integer.parseInt(f[4]);
                        capAt = Math.max(0, Math.min(now, Long.parseLong(f[6])));
                        cap = capAt == 0 ? top : Math.max(0, Math.min(top, c));
                        step = Math.max(0, Math.min(cap, st));
                        clean = Math.max(0, Math.min(STEP_CLEAN, cl));
                    }
                    continue;
                }
                if (f.length != 5) continue;
                Word w = words.get(f[0]);
                if (w == null) continue;
                int asks = Integer.parseInt(f[1]), empty = Integer.parseInt(f[2]);
                double fresh = Double.parseDouble(f[3]);
                long at = Long.parseLong(f[4]);
                if (at <= 0 || at > now || Double.isNaN(fresh)) continue;
                w.asks = Math.max(0, asks);
                w.empty = Math.max(0, empty);
                w.fresh = Math.max(0, Math.min(200, fresh));
                w.at = at;
            } catch (NumberFormatException ignored) { }
        }
        dirty = false;
    }

    // ---------------------------------------------------------------- one answer

    /** What a live-search answer held. */
    static final class Answer {
        int code = -1;                       // TikTok's status_code (-1: none, or not JSON)
        boolean json;
        List<Room> rooms = new ArrayList<>();
    }

    /** Reads a search answer once (status code and rooms; {@link Discover#roomsOf} reads the same shapes). */
    static Answer read(String text, int max) {
        Answer a = new Answer();
        if (text == null || text.isEmpty() || text.charAt(0) != '{') return a;
        org.json.JSONObject j;
        try { j = new org.json.JSONObject(text); } catch (Exception e) { return a; }
        a.json = true;
        a.code = j.has("status_code") ? j.optInt("status_code", -1) : j.optInt("statusCode", -1);
        List<org.json.JSONObject> objs = new ArrayList<>();
        Discover.roomsIn(j, 0, objs, max);
        for (org.json.JSONObject o : objs) { Room r = Room.parseAny(o); if (r != null) a.rooms.add(r); }
        return a;
    }

    /** What the search has done since the phone's helper started (hold the run's lock or call from its thread). */
    static final class Tally {
        int calls, lives, fresh, unanswered, bad;
        long busyMs;

        /** Searches a minute over the time the search really ran. */
        double perMinute() { return busyMs < 1000 ? 0 : calls * 60_000.0 / busyMs; }
    }
}
