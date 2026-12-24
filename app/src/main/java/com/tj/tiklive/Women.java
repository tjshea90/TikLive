package com.tj.tiklive;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Round 23 (Tj, 2026-12-24: "I don't want the tiktok gaming feed. I just want women"): whether anything says that a live is a
 * woman's. TikTok itself never said so in Tj's log (its gender field was empty on every live), so what there is counts:
 * Tj's own marks, TikTok's field if it ever comes, a woman's first name, word or emoji in the names, and which search found the
 * live. A man's name or word in the names takes the weak signs away. It is a guess: it hides lives only under Browse's "Women"
 * filter, never marks anyone, and "Show all" is one tap away.
 *
 * The same rules run on the phone (which hands the tablet only these lives when it is asked with w=1) and on the tablet.
 * Pure, unit-tested.
 */
final class Women {
    /** What {@link #sign} answers. MAN and NONE are not shown under the "Women" filter. */
    static final int MAN = -1, NONE = 0, WEAK = 1, STRONG = 2;

    /** {@code mark}: Tj's own mark or the "auto ♀" one (Prefs.FEMALE / MALE / NONE); it always wins. */
    static int sign(Room r, int mark) {
        if (mark == Prefs.FEMALE) return STRONG;
        if (mark == Prefs.MALE) return MAN;
        if (r.gender == 2) return STRONG;
        if (r.gender == 1) return MAN;
        if (r.femaleGuess()) return STRONG;
        int t = r.womanCache;
        if (t == Integer.MIN_VALUE) r.womanCache = t = textSign(r.nick, r.user, r.title);
        if (t == MAN) return MAN;
        return t == WEAK || r.womanHint > 0 ? WEAK : NONE;
    }

    /** Whether the "Women" filter shows it: any sign, or a creator Tj's account follows (his own choice) he did not mark ♂. */
    static boolean shown(Room r, int mark) {
        if (sign(r, mark) > NONE) return true;
        return mark != Prefs.MALE && (r.follow > 0 || r.pick == Room.PICK_FOLLOWING);
    }

    /** The names and title of a live whose names hold no sign of a woman: MAN, WEAK (a title women write) or NONE. */
    static int textSign(String nick, String user, String title) {
        String n = (nick == null ? "" : nick) + " " + (user == null ? "" : user);
        for (String e : MAN_EMOJI) if (n.contains(e)) return MAN;
        Matcher m = LETTERS.matcher(n.toLowerCase(Locale.ROOT));
        while (m.find()) if (MEN.contains(m.group())) return MAN;
        return title != null && !title.isEmpty() && TITLE.matcher(title).find() ? WEAK : NONE;
    }

    private static final String[] MAN_EMOJI = {"👨", "🤴", "🧔", "🙋‍♂", "💁‍♂", "♂"};
    private static final Pattern LETTERS = Pattern.compile("[a-z]+");

    /** Titles women write about themselves (not "women" or "ladies": men write those too, to women). */
    private static final Pattern TITLE = Pattern.compile(
            "\\b(?:grwm|get ready with me|get unready with me|ootd|fit check|outfit check|make ?up|lashes|nails|nail tech|wig install|braids|silk press|"
                    + "hairstylist|esthetician|skin ?care|single mom|mom life|momlife|wife life|wifey|as a mom|as a woman|girl talk|ladies night)\\b",
            Pattern.CASE_INSENSITIVE);

    /**
     * Men's first names that women hardly ever have, and words a man writes in his name. Names both have (Jordan, Taylor,
     * Chris, Sam, Alex, Jamie, Charlie, Angel, Terry...) and plain words (will, chase, grant) are left out.
     */
    private static final Set<String> MEN = new HashSet<>(Arrays.asList(
            "mr", "mister", "sir", "king", "kingz", "prince", "bro", "bruh", "dude", "guy", "dad", "daddy", "dada", "papa", "papi", "husband", "hubby",
            "uncle", "tio", "padre", "señor", "senor", "hombre", "grandpa", "gentleman", "bossman", "cowboy", "handyman",
            "james", "john", "johnny", "robert", "bob", "michael", "mike", "mikey", "william", "bill", "billy", "david", "dave", "richard",
            "rick", "ricky", "joseph", "joe", "joey", "thomas", "tom", "tommy", "charles", "chuck", "christopher", "daniel", "dan", "danny",
            "matthew", "matt", "anthony", "tony", "mark", "marcus", "donald", "steven", "stephen", "steve", "paul", "andrew", "andy",
            "joshua", "josh", "kenneth", "ken", "kenny", "kevin", "kev", "brian", "bryan", "george", "timothy", "tim", "timmy", "ronald", "ron",
            "edward", "eddie", "jason", "jeffrey", "jeff", "geoff", "ryan", "jacob", "jake", "gary", "nicholas", "nick", "eric", "erik", "jonathan",
            "jon", "larry", "justin", "scott", "scotty", "brandon", "benjamin", "ben", "benny", "samuel", "gregory", "greg", "frank",
            "raymond", "patrick", "jack", "dennis", "jerry", "tyler", "aaron", "jose", "adam", "nathan", "nate", "henry", "zachary", "zach", "zack",
            "douglas", "doug", "peter", "pete", "kyle", "noah", "ethan", "jeremy", "walter", "walt", "keith", "austin", "roger", "sean",
            "shaun", "shawn", "gerald", "carl", "harold", "dylan", "arthur", "lawrence", "jesse", "juan", "bruce", "willie", "alan", "allen",
            "ralph", "roy", "eugene", "randy", "louis", "russell", "russ", "vincent", "vince", "vinny", "philip", "phillip", "phil", "bradley", "brad",
            "carlos", "luis", "miguel", "jorge", "pedro", "manuel", "manny", "antonio", "francisco", "alejandro", "ricardo", "fernando", "roberto", "javier",
            "eduardo", "sergio", "hector", "raul", "oscar", "ruben", "diego", "pablo", "rafael", "enrique", "alberto", "mario", "marco", "marcos", "cesar",
            "victor", "ernesto", "ivan", "omar", "andres", "julio", "armando", "gustavo", "gerardo", "salvador", "alfredo", "arturo", "ramon",
            "jamal", "tyrone", "darnell", "terrell", "deshawn", "malik", "marquis", "tyrell", "lamar", "darius", "reggie", "reginald", "jermaine", "andre",
            "trevor", "travis", "derek", "derrick", "dustin", "cody", "chad", "corey", "craig", "todd", "troy", "wayne", "dwayne", "duane", "earl",
            "ernest", "ernie", "floyd", "fred", "freddy", "glenn", "howard", "ian", "isaac", "jared", "joel", "keegan", "kurt", "lance",
            "leonard", "leon", "liam", "lucas", "luke", "martin", "marty", "mason", "maurice", "mitch", "mitchell", "neil", "norman", "nolan", "oliver",
            "preston", "quentin", "quinton", "rob", "rodney", "ross", "seth", "spencer", "stanley", "ted", "teddy", "theodore", "trent", "tristan",
            "tucker", "wade", "warren", "wesley", "wyatt", "xavier", "zane", "gabriel", "caleb", "connor", "conner", "owen", "brett",
            "brent", "bryce", "calvin", "clayton", "clint", "clinton", "colin", "collin", "cole", "colton", "cooper", "curtis", "damon",
            "damian", "darren", "darryl", "daryl", "devin", "dominic", "donnie", "donny", "elijah", "eli", "emmanuel", "evan", "felix", "garrett",
            "gavin", "gilbert", "harry", "herman", "hugo", "irving", "isaiah", "jackson", "jeremiah", "jerome", "jimmy", "jim", "kirk", "lonnie",
            "ahmed", "mohamed", "mohammed", "muhammad", "ibrahim", "hassan", "hussein", "mustafa", "abdul", "abdullah", "yusuf", "raj", "ravi"));

    private Women() { }
}
