package sk.adskipper;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SkipMatcherTest {

    @Test
    public void recognisesSkipLabels() {
        assertTrue(SkipMatcher.isSkipLabel("Skip"));
        assertTrue(SkipMatcher.isSkipLabel("Skip ad"));
        assertTrue(SkipMatcher.isSkipLabel("Skip Ads ▶|"));
        assertTrue(SkipMatcher.isSkipLabel("  SKIP ADS  "));
        assertTrue(SkipMatcher.isSkipLabel("Preskočiť"));
        assertTrue(SkipMatcher.isSkipLabel("Preskočiť reklamu"));
        assertTrue(SkipMatcher.isSkipLabel("Přeskočit reklamy"));
        assertTrue(SkipMatcher.isSkipLabel("Werbung überspringen"));
        assertTrue(SkipMatcher.isSkipLabel("Passer l’annonce"));
    }

    @Test
    public void ignoresCountdownAndOtherTexts() {
        assertFalse(SkipMatcher.isSkipLabel(null));
        assertFalse(SkipMatcher.isSkipLabel(""));
        assertFalse(SkipMatcher.isSkipLabel("5"));
        assertFalse(SkipMatcher.isSkipLabel("Skip in 5"));
        assertFalse(SkipMatcher.isSkipLabel("Preskočiť o 3 s"));
        assertFalse(SkipMatcher.isSkipLabel("You can skip ad in 4"));
        assertFalse(SkipMatcher.isSkipLabel("Ad · 0:15"));
        assertFalse(SkipMatcher.isSkipLabel("Visit advertiser"));
        assertFalse(SkipMatcher.isSkipLabel("Skipping rope tutorial for beginners"));
    }

    @Test
    public void recognisesSkipViewIds() {
        assertTrue(SkipMatcher.isSkipViewId("com.google.android.youtube:id/skip_ad_button"));
        assertTrue(SkipMatcher.isSkipViewId("com.google.android.youtube:id/modern_skip_ad_text"));
        assertTrue(SkipMatcher.isSkipViewId("com.google.android.youtube:id/skip_ad_button_v2"));
    }

    @Test
    public void ignoresUnrelatedOrCountdownViewIds() {
        assertFalse(SkipMatcher.isSkipViewId(null));
        assertFalse(SkipMatcher.isSkipViewId("com.google.android.youtube:id/player_view"));
        assertFalse(SkipMatcher.isSkipViewId("com.google.android.youtube:id/skip_ad_countdown"));
        assertFalse(SkipMatcher.isSkipViewId("com.google.android.youtube:id/preskip_skip_ad_timer"));
        assertFalse(SkipMatcher.isSkipViewId("com.google.android.youtube:id/skip_ad_thumbnail"));
    }

    @Test
    public void genericLabelNeedsPlayerAndAd() {
        assertTrue(SkipMatcher.isSkipLabelInContext("Skip", true, true));
        assertFalse(SkipMatcher.isSkipLabelInContext("Skip", false, false)); // vyhľadávanie, dialóg
        assertFalse(SkipMatcher.isSkipLabelInContext("Skip", false, true));  // chat počas reklamy
        assertFalse(SkipMatcher.isSkipLabelInContext("Ignorer", true, false));
    }

    @Test
    public void adLabelNeedsPlayerOrAd() {
        assertTrue(SkipMatcher.isSkipLabelInContext("Skip ad", true, false));
        assertTrue(SkipMatcher.isSkipLabelInContext("Preskočiť reklamu", false, true));
        assertFalse(SkipMatcher.isSkipLabelInContext("Skip ad", false, false)); // návrh vo vyhľadávaní
        assertFalse(SkipMatcher.isSkipLabelInContext("Skip ad in 5", true, true));
        assertFalse(SkipMatcher.isSkipLabelInContext(null, true, true));
    }

    @Test
    public void recognisesAdMarkersAndPlayer() {
        assertTrue(SkipMatcher.isAdMarkerId("com.google.android.youtube:id/ad_progress_text"));
        assertFalse(SkipMatcher.isAdMarkerId("com.google.android.youtube:id/skip_ad_button"));
        assertFalse(SkipMatcher.isAdMarkerId(null));
        assertTrue(SkipMatcher.isPlayerId("com.google.android.youtube:id/player_overlays"));
        // Tento prvok obaľuje celú obrazovku, nielen prehrávač.
        assertFalse(SkipMatcher.isPlayerId("com.google.android.youtube:id/slim_status_bar_player_container"));
        assertFalse(SkipMatcher.isPlayerId(null));
    }
}
