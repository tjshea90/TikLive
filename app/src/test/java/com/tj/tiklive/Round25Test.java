package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Round 25: the search list by Tj's preferences (also for what TikLive learned), and searches that get quicker while TikTok answers. */
public class Round25Test {
    private static final long MIN = 60_000L, DAY = 24 * 60 * MIN, T0 = 1_800_000_000_000L;

    // ---------------------------------------------------------------- the words

    @Test public void everySearchedWordIsAllowedAndLongEnoughAList() {
        List<String> all = new ArrayList<>(Arrays.asList(Sweep.NAMES));
        all.addAll(Arrays.asList(Sweep.TOPICS));
        all.addAll(Topics.words(Topics.WOMEN));
        all.addAll(Arrays.asList(Reco.WOMEN_WORDS));
        for (String w : all) assertTrue(w, Sweep.auto(w) && Sweep.adult(w));
        assertTrue("hundreds of searches", new Sweep().size() >= 300);
    }

    @Test public void theNamesAreKnownOrSearchedNeverBoth() {
        List<String> searched = Arrays.asList(Sweep.NAMES);
        for (String n : Sweep.KNOWN_NAMES) {
            assertFalse(n, searched.contains(n));
            assertNull(n + " is not searched", new Sweep().get(n));
            assertFalse(n + " is not searched when it was learned", Sweep.auto(n));
        }
    }

    @Test public void theWomenFilterKnowsEveryNameAsBefore() {
        for (String n : new String[]{"tiffany", "vanessa", "keisha", "maribel", "jasmine", "debbie", "yolanda", "kayla", "emily", "whitney", "amy", "natalie"}) {
            assertTrue(n, Sweep.womansName(n + " live", "x"));
            assertTrue(n, Room.guessFemale(n, "user1"));
            assertEquals(n, 2, Sweep.hintOf(n, n, "x"));
        }
        for (String n : Sweep.KNOWN_NAMES) assertTrue(n, Sweep.hintOf(n, n, "x") >= 1);
        assertFalse("a place as well", Sweep.womansName("Cheyenne live", "x"));
        assertEquals(1, Sweep.hintOf("ashley nicole", "Ash", "ashn"));
        assertEquals(2, Sweep.hintOf("ashley nicole", "Ashley Nicole", "ashn"));
    }

    /** Only words of TikLive's own lists are searched without a tap; whatever else was learned (joined hashtags too) is not. */
    @Test public void whatTikLiveLearnedAddsNoOtherWord() {
        for (String w : new String[]{"single mom", "singlemomlife", "momsoftiktok", "wig install", "gluelesswig", "keisha", "natalie", "horses", "middleschool",
                "8thgrade", "girls", "teen", "school", "", " ", "x", "blonde2010", "#blonde"}) assertFalse("'" + w + "'", Sweep.auto(w));
        assertFalse(Sweep.auto(null));
        for (String w : new String[]{"gta", "cats", "yoga", "guitar", "Blonde", " kayla ", "emily rose", "grand theft auto", "storytime"}) assertTrue(w, Sweep.auto(w));
        for (String id : Topics.IDS) for (String w : Topics.words(id)) assertTrue(id + ": " + w, Sweep.auto(w));
        assertEquals(Arrays.asList("cats", "yoga", "dance", "women", "guitar"), Reco.pickWordList(Arrays.asList("horses", "cats", "moms", "yoga", "chill"),
                Arrays.asList("knitting", "dance"), "women", Arrays.asList("keisha", "guitar", "kids")));
        assertEquals("p:cats,yoga", Reco.picksTopic(Arrays.asList("momlife", "cats", "keisha", "yoga")));
        assertNull(Reco.picksTopic(Arrays.asList("momlife", "horses")));
        assertEquals("cats,tiktok dance", Reco.pickTerms(Arrays.asList("mommy", "cats"), Arrays.asList("Mom Life", "TikTok Dance", "horses")));
        assertEquals("an older tablet's topic", "p:cats", Reco.picksTopic(Reco.pickWords("p:horses,cats,moms")));
    }

    /** Taste learns single words from titles; none of these reaches the phone's searches. */
    @Test public void aWatchedLivesTitleBringsNoNewSearch() {
        Taste t = new Taste();
        t.add("someone", 3000, 60, "#singlemomlife #momsover30 blonde and brunette night");
        List<String> learned = t.searchWords(12, Arrays.asList("knotless braids today", "yoga with us"));
        assertTrue(learned.toString(), learned.contains("momsover30"));
        assertEquals("women,blonde,brunette,yoga", Reco.pickTerms(Reco.pickWordList(null, null, "women", learned), null));
    }

    @Test public void aMemoryFileFromTheOldListIsReadWithoutTheRemovedWords() {
        Sweep s = new Sweep();
        s.parse("#\t1\t" + (T0 - MIN) + "\nsingle mom\t4\t0\t12.00\t" + (T0 - MIN) + "\nkayla\t3\t0\t9.00\t" + (T0 - MIN) + "\n", T0);
        assertNull(s.get("single mom"));
        assertEquals(3, s.get("kayla").asks);
        assertEquals("the slow-down stays", 1, s.level(T0));
        for (int i = 0; i < 400; i++) { String w = s.next(T0); if (w == null) break; assertTrue(w, Sweep.auto(w)); }
    }

    // ---------------------------------------------------------------- the pace

    private static long gap(Sweep s, long now) { return s.gapNow(Sweep.FAST_CALLS, false, now); }
    private static void good(Sweep s, int n, long now) { for (int i = 0; i < n; i++) s.clean(now); }

    @Test public void theSearchGetsQuickerStepByStepWhileTikTokAnswers() {
        Sweep s = new Sweep();
        assertEquals(3000, gap(s, T0));
        good(s, Sweep.STEP_CLEAN - 1, T0);
        assertEquals("not before", 3000, gap(s, T0));
        good(s, 1, T0);
        assertEquals(2500, gap(s, T0));
        good(s, Sweep.STEP_CLEAN, T0);
        assertEquals("30 a minute", 2000, gap(s, T0));
        good(s, 10 * Sweep.STEP_CLEAN, T0);
        assertEquals("the last step", 2000, gap(s, T0));
        assertEquals("plenty waits: slow whatever the step", Sweep.AHEAD_GAP_MS, s.gapNow(Sweep.FAST_CALLS, true, T0));
        assertTrue(s.paceText(T0), s.paceText(T0).startsWith("pace step 3 of 3, 30 a minute"));
    }

    @Test public void noStepMakesTheFirstMinuteBusierThanBefore() {
        for (int step = 0; step < Sweep.STEP_GAP_MS.length; step++) {
            int calls = 0;
            for (long t = 0; t < MIN; calls++) t += Sweep.gap(calls, 0, step, false);
            assertTrue("step " + step + ": " + calls, calls >= 29 && calls <= 30);
        }
    }

    @Test public void aStopTakesTheQuickStepsAwayAndTheStepThatMetItIsNotTriedForALongTime() {
        Sweep s = new Sweep();
        good(s, 2 * Sweep.STEP_CLEAN, T0);
        assertEquals(2000, gap(s, T0));
        s.refused(T0);
        s.refused(T0 + 1000);                                              // the same stop, told again at the end of the run
        assertEquals("two slow-downs, as before", 12_000, gap(s, T0 + 1000));
        good(s, 500, T0 + 1000);
        assertEquals("no step while slowed", 12_000, gap(s, T0 + 1000));
        long later = T0 + 3 * DAY;
        assertEquals(3000, gap(s, later));
        good(s, 5 * Sweep.STEP_CLEAN, later);
        assertEquals("one step below the one that met the stop", 2500, gap(s, later));
        good(s, 5 * Sweep.STEP_CLEAN, T0 + 59 * DAY);
        assertEquals(2500, gap(s, T0 + 59 * DAY));
        good(s, Sweep.STEP_CLEAN, T0 + 61 * DAY);
        assertEquals("two months on it may try again", 2000, gap(s, T0 + 61 * DAY));
    }

    @Test public void aStopAtTheSlowestPaceKeepsItThere() {
        Sweep s = new Sweep();
        s.refused(T0);
        good(s, 500, T0 + 2 * DAY);
        assertEquals(3000, gap(s, T0 + 2 * DAY));
        Sweep t = new Sweep();
        good(t, 2 * Sweep.STEP_CLEAN, T0);
        t.refused(T0);
        t.refused(T0 + 2 * DAY);                                           // another stop, now at the slowest pace
        good(t, 500, T0 + 6 * DAY);
        assertEquals(3000, gap(t, T0 + 6 * DAY));
    }

    @Test public void thePaceIsRememberedAndDamageDoesNoHarm() {
        Sweep s = new Sweep();
        good(s, Sweep.STEP_CLEAN + 40, T0);
        assertTrue(s.dirty());
        Sweep t = new Sweep();
        t.parse(s.save(), T0 + MIN);
        assertEquals(2500, gap(t, T0 + MIN));
        good(t, 60, T0 + MIN);
        assertEquals("the 40 before count", 2000, gap(t, T0 + MIN));
        t.refused(T0 + 2 * MIN);
        Sweep u = new Sweep();
        u.parse(t.save(), T0 + 3 * MIN);
        good(u, 5 * Sweep.STEP_CLEAN, T0 + 5 * DAY);
        assertEquals("the cap is remembered", 2500, gap(u, T0 + 5 * DAY));
        for (String bad : new String[]{"#\t0\t0\t99\t-5\t77\t0\n", "#\t0\t0\t99\t9999\t-3\t" + (T0 + 9 * DAY) + "\n", "#\t0\t0\tx\t1\t1\t1\n", "#\t0\t0\t1\n"}) {
            Sweep d = new Sweep();
            d.parse(bad, T0);
            long g = gap(d, T0);
            assertTrue(bad + g, g >= Sweep.FAST_GAP_MS && g <= Sweep.GAP_MS);
            d.clean(T0);
            d.refused(T0);
            d.save();
        }
    }
}
