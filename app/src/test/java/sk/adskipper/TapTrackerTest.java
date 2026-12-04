package sk.adskipper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TapTrackerTest {

    private final TapTracker tracker = new TapTracker();

    @Test
    public void firstTapIsImmediateEvenRightAfterBoot() {
        assertEquals(0, tracker.settleRemaining(0));
        assertEquals(0, tracker.retryRemaining(0));
        assertFalse(tracker.preferGesture());
    }

    @Test
    public void countsOnlyWhenButtonDisappearsAfterTap() {
        assertFalse(tracker.onButtonGone(1000)); // nič sme neťukli
        tracker.onTap(2000);
        assertEquals(TapTracker.SETTLE_MS, tracker.settleRemaining(2000));
        assertTrue(tracker.onButtonGone(3500));
        assertFalse(tracker.onButtonGone(3700)); // tú istú reklamu nerátame dvakrát
    }

    @Test
    public void countsTwoAdsShortlyAfterEachOther() {
        tracker.onTap(1000);
        assertTrue(tracker.onButtonGone(2500));
        assertEquals(0, tracker.retryRemaining(2600));
        tracker.onTap(6000);
        assertTrue(tracker.onButtonGone(7500));
    }

    @Test
    public void doesNotCountButtonThatDisappearedMuchLater() {
        tracker.onTap(1000);
        assertFalse(tracker.onButtonGone(1000 + TapTracker.CONFIRM_WINDOW_MS + 1));
        assertFalse(tracker.preferGesture()); // ďalšia reklama začína odznova
    }

    @Test
    public void alternatesMethodsAndSlowsDownWhenButtonIgnoresTaps() {
        long now = 1000;
        for (int i = 0; i < TapTracker.FAST_ATTEMPTS; i++) {
            assertEquals(0, tracker.retryRemaining(now));
            assertEquals(i % 2 == 1, tracker.preferGesture());
            tracker.onTap(now);
            now += TapTracker.SETTLE_MS;
        }
        assertEquals(0, tracker.settleRemaining(now)); // zmiznutie tlačidla sledujeme ďalej
        assertEquals(TapTracker.SLOW_RETRY_MS - TapTracker.SETTLE_MS, tracker.retryRemaining(now));
    }
}
