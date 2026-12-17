package sk.adskipper;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Čistá logika (bez Android API), ktorá rozhoduje, či prvok obrazovky je tlačidlo
 * „Preskočiť reklamu“. Je zámerne konzervatívna – radšej neťukne vôbec, než aby
 * ťukla na reklamu samotnú (čo by otvorilo stránku inzerenta).
 */
final class SkipMatcher {

    /** Známe resource ID tlačidla v aplikácii YouTube (rôzne verzie). */
    static final String[] KNOWN_VIEW_IDS = {
            "skip_ad_button",
            "modern_skip_ad_text",
            "skip_ad_button_text",
            "skip_ad_text",
            "skip_ad_button_container",
    };

    /** ID obsahujúce tieto slová patria odpočítavaniu pred možnosťou preskočiť – tie ignorujeme. */
    private static final String[] ID_BLOCKLIST = {
            "countdown", "count_down", "timer", "preskip", "pre_skip", "progress", "thumbnail", "image",
    };

    /** Prvky, ktoré YouTube ukazuje iba počas reklamy (overené na zariadení). */
    private static final Set<String> AD_MARKER_IDS = new HashSet<>(Arrays.asList(
            "ad_progress_text", "ad_details_container_layout"
    ));

    /** Prehrávač – tlačidlo na preskočenie je vždy v ňom, nie vo vyhľadávaní, komentároch či chate. */
    private static final Set<String> PLAYER_IDS = new HashSet<>(Arrays.asList(
            "watch_player", "player_overlays"
    ));

    /** Texty, ktoré jednoznačne hovoria o reklame (po normalizácii: malé písmená, bez šípok a ikon). */
    private static final Set<String> AD_LABELS = new HashSet<>(Arrays.asList(
            // angličtina
            "skip ad", "skip ads", "skip survey",
            // slovenčina
            "preskočiť reklamu", "preskočiť reklamy", "preskočiť prieskum",
            // čeština
            "přeskočit reklamu", "přeskočit reklamy", "přeskočit průzkum",
            // nemčina
            "werbung überspringen", "anzeige überspringen", "anzeigen überspringen",
            // maďarčina
            "hirdetés kihagyása", "hirdetések kihagyása",
            // poľština
            "pomiń reklamę", "pomiń reklamy",
            // ukrajinčina / ruština
            "пропустити рекламу", "пропустить рекламу",
            // francúzština / španielčina / taliančina
            "ignorer l'annonce", "ignorer les annonces", "passer l'annonce",
            "omitir anuncio", "omitir anuncios", "saltar anuncio",
            "salta annuncio", "salta annunci"
    ));

    /** Všeobecné slová – samy o sebe nestačia, môžu znamenať aj niečo iné než reklamu. */
    private static final Set<String> GENERIC_LABELS = new HashSet<>(Arrays.asList(
            "skip", "preskočiť", "přeskočit", "überspringen", "kihagyás", "pomiń",
            "пропустити", "пропустить", "ignorer", "omitir", "salta"
    ));

    private SkipMatcher() {}

    /** Je text/contentDescription presne nápis tlačidla „Preskočiť“? */
    static boolean isSkipLabel(CharSequence text) {
        if (text == null) return false;
        String raw = text.toString();
        if (raw.length() > 40 || containsDigit(raw)) return false; // „Preskočiť o 5 s“ ešte nie je tlačidlo
        String normalized = normalize(raw);
        return AD_LABELS.contains(normalized) || GENERIC_LABELS.contains(normalized);
    }

    /**
     * Smieme ťuknúť na prvok nájdený iba podľa textu? Text typu „Skip ad“ musí byť v prehrávači
     * alebo počas reklamy, samotné „Skip“ musí spĺňať oboje.
     */
    static boolean isSkipLabelInContext(CharSequence text, boolean inPlayer, boolean adShowing) {
        if (!isSkipLabel(text)) return false;
        return AD_LABELS.contains(normalize(text.toString()))
                ? inPlayer || adShowing
                : inPlayer && adShowing;
    }

    static boolean isAdMarkerId(String resourceName) {
        return AD_MARKER_IDS.contains(shortId(resourceName));
    }

    static boolean isPlayerId(String resourceName) {
        return PLAYER_IDS.contains(shortId(resourceName));
    }

    /** „com.google.android.youtube:id/skip_ad_button“ → „skip_ad_button“ */
    private static String shortId(String resourceName) {
        if (resourceName == null) return "";
        int idx = resourceName.indexOf(":id/");
        return (idx >= 0 ? resourceName.substring(idx + 4) : resourceName).toLowerCase(Locale.ROOT);
    }

    /** Je resource ID (napr. „com.google.android.youtube:id/skip_ad_button“) tlačidlo na preskočenie? */
    static boolean isSkipViewId(String resourceName) {
        String id = shortId(resourceName);
        for (String blocked : ID_BLOCKLIST) {
            if (id.contains(blocked)) return false;
        }
        for (String known : KNOWN_VIEW_IDS) {
            if (id.equals(known)) return true;
        }
        return id.contains("skip_ad");
    }

    static boolean containsDigit(CharSequence s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isDigit(s.charAt(i))) return true;
        }
        return false;
    }

    static String normalize(String s) {
        String lower = s.toLowerCase(Locale.ROOT)
                .replace(' ', ' ')
                .replace('’', '\'');
        int start = 0;
        int end = lower.length();
        while (start < end && !Character.isLetter(lower.charAt(start))) start++;
        while (end > start && !Character.isLetter(lower.charAt(end - 1))) end--;
        return lower.substring(start, end).replaceAll("\\s+", " ");
    }
}
