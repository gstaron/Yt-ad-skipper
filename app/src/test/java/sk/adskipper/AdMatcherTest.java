package sk.adskipper;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AdMatcherTest {

    @Test
    public void recognisesAdViewIds() {
        assertTrue(AdMatcher.isAdViewId("com.google.android.youtube:id/ad_progress_text"));
        assertTrue(AdMatcher.isAdViewId("com.google.android.youtube:id/player_ad_badge"));
        assertTrue(AdMatcher.isAdViewId("com.google.android.youtube:id/skip_ad_button"));
        assertTrue(AdMatcher.isAdViewId("com.google.android.youtube:id/modern_skip_ad_text"));
        assertFalse(AdMatcher.isAdViewId(null));
        assertFalse(AdMatcher.isAdViewId("com.google.android.youtube:id/player_view"));
        assertFalse(AdMatcher.isAdViewId("com.google.android.youtube:id/thread_header"));
        assertFalse(AdMatcher.isAdViewId("com.google.android.youtube:id/load_more"));
    }

    @Test
    public void recognisesAdLabels() {
        assertTrue(AdMatcher.isAdLabel("Ad"));
        assertTrue(AdMatcher.isAdLabel("Sponzorované"));
        assertTrue(AdMatcher.isAdLabel("Sponsored"));
        assertTrue(AdMatcher.isAdLabel("Ad · 0:15"));
        assertTrue(AdMatcher.isAdLabel("Reklama 1 z 2"));
        assertFalse(AdMatcher.isAdLabel(null));
        assertFalse(AdMatcher.isAdLabel("Adam"));
        assertFalse(AdMatcher.isAdLabel("Add to queue"));
        assertFalse(AdMatcher.isAdLabel("Reklama na Kofolu – najlepšie reklamy 90. rokov"));
    }

    @Test
    public void recognisesMiniPlayerClose() {
        assertTrue(AdMatcher.isMiniPlayerClose("Close minimized player", null));
        assertTrue(AdMatcher.isMiniPlayerClose("Zavrieť minimalizovaný prehrávač", null));
        assertTrue(AdMatcher.isMiniPlayerClose(null, "com.google.android.youtube:id/mini_player_close_button"));
        assertFalse(AdMatcher.isMiniPlayerClose("Close", null));
        assertFalse(AdMatcher.isMiniPlayerClose("More options", "com.google.android.youtube:id/menu_item_view"));
    }

    @Test
    public void tileKeysNeedLongDescription() {
        assertTrue(AdMatcher.isTileKey("Ako upiecť chlieb – Kanál Pekár – 12 minút – Prehrať video"));
        assertFalse(AdMatcher.isTileKey("Pozastaviť video"));
        assertFalse(AdMatcher.isTileKey("Skip ad"));
        assertFalse(AdMatcher.isTileKey(null));
    }
}
