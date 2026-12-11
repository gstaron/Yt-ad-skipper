package sk.adskipper;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Čistá logika (bez Android API) pre funkciu „znova otvoriť video, keď začne reklama“:
 * rozpozná, že v prehrávači práve beží reklama, a či je ťuknutý prvok dlaždica videa.
 */
final class AdMatcher {

    /** Časti resource ID, ktoré má prehrávač YouTube len počas reklamy. */
    private static final String[] AD_ID_PARTS = {
            "ad_badge", "ad_progress", "ad_countdown", "ad_attribution", "ad_cta",
            "skip_ad", "preskip", "visit_advertiser", "player_learn_more",
    };

    /** Presné texty odznaku reklamy (po normalizácii). */
    private static final Set<String> AD_LABELS = new HashSet<>(Arrays.asList(
            "ad", "ads", "sponsored", "visit advertiser",
            "reklama", "sponzorované", "navštíviť inzerenta",
            "sponzorováno", "navštívit inzerenta",
            "anzeige", "gesponsert",
            "hirdetés", "szponzorált",
            "sponsorowane",
            "реклама", "спонсорство",
            "annonce", "sponsorisé",
            "anuncio", "patrocinado",
            "annuncio", "sponsorizzato"
    ));

    /** Dlaždica videa má dlhý popis (názov, kanál, dĺžka…); tlačidlá prehrávača krátky. */
    static final int MIN_TILE_KEY_LENGTH = 20;
    private static final int MAX_TILE_KEY_LENGTH = 600;

    private AdMatcher() {}

    static boolean isAdViewId(String resourceName) {
        if (resourceName == null || resourceName.isEmpty()) return false;
        int idx = resourceName.indexOf(":id/");
        String id = (idx >= 0 ? resourceName.substring(idx + 4) : resourceName).toLowerCase(Locale.ROOT);
        for (String part : AD_ID_PARTS) {
            if (id.contains(part)) return true;
        }
        return false;
    }

    /** „Ad“, „Sponzorované“, „Ad · 0:15“, „Reklama 1 z 2“… – odznak reklamy v prehrávači. */
    static boolean isAdLabel(CharSequence text) {
        if (text == null || text.length() > 40) return false;
        String normalized = SkipMatcher.normalize(text.toString());
        if (AD_LABELS.contains(normalized)) return true;
        // „Ad · 0:15“ / „Reklama 1 z 2“ → prvé slovo pred číslom alebo bodkou
        String head = normalized.split("[\\s·•:]+", 2)[0];
        return !head.equals(normalized) && AD_LABELS.contains(head)
                && SkipMatcher.containsDigit(normalized);
    }

    /** Popisy tlačidla, ktoré zavrie miniprehrávač (po normalizácii). */
    private static final Set<String> MINI_CLOSE_LABELS = new HashSet<>(Arrays.asList(
            "close minimized player", "close miniplayer", "close mini player",
            "zavrieť minimalizovaný prehrávač", "zavrieť miniprehrávač",
            "zavřít minimalizovaný přehrávač", "zavřít minipřehrávač"
    ));

    /** Je prvok tlačidlo „Zavrieť“ miniprehrávača? Podľa popisu, alebo podľa ID (mini…close). */
    static boolean isMiniPlayerClose(CharSequence desc, String resourceName) {
        if (desc != null && desc.length() <= 60
                && MINI_CLOSE_LABELS.contains(SkipMatcher.normalize(desc.toString()))) {
            return true;
        }
        if (resourceName == null) return false;
        int idx = resourceName.indexOf(":id/");
        String id = (idx >= 0 ? resourceName.substring(idx + 4) : resourceName).toLowerCase(Locale.ROOT);
        return id.contains("mini") && (id.contains("close") || id.contains("dismiss"));
    }

    /** Je popis ťuknutého prvku dosť konkrétny, aby sme podľa neho dlaždicu neskôr našli? */
    static boolean isTileKey(CharSequence key) {
        if (key == null) return false;
        String s = key.toString().trim();
        return s.length() >= MIN_TILE_KEY_LENGTH && s.length() <= MAX_TILE_KEY_LENGTH
                && !isAdLabel(s) && !SkipMatcher.isSkipLabel(s);
    }
}
