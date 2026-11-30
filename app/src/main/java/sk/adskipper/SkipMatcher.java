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

    /** Presné texty tlačidla (po normalizácii: malé písmená, bez šípok a ikon na okrajoch). */
    private static final Set<String> LABELS = new HashSet<>(Arrays.asList(
            // angličtina
            "skip", "skip ad", "skip ads", "skip survey",
            // slovenčina
            "preskočiť", "preskočiť reklamu", "preskočiť reklamy", "preskočiť prieskum",
            // čeština
            "přeskočit", "přeskočit reklamu", "přeskočit reklamy", "přeskočit průzkum",
            // nemčina
            "überspringen", "werbung überspringen", "anzeige überspringen", "anzeigen überspringen",
            // maďarčina
            "kihagyás", "hirdetés kihagyása", "hirdetések kihagyása",
            // poľština
            "pomiń", "pomiń reklamę", "pomiń reklamy",
            // ukrajinčina / ruština
            "пропустити", "пропустити рекламу", "пропустить", "пропустить рекламу",
            // francúzština / španielčina / taliančina
            "ignorer", "ignorer l'annonce", "ignorer les annonces", "passer l'annonce",
            "omitir", "omitir anuncio", "omitir anuncios", "saltar anuncio",
            "salta", "salta annuncio", "salta annunci"
    ));

    private SkipMatcher() {}

    /** Je text/contentDescription presne nápis tlačidla „Preskočiť“? */
    static boolean isSkipLabel(CharSequence text) {
        if (text == null) return false;
        String raw = text.toString();
        if (raw.length() > 40 || containsDigit(raw)) return false; // „Preskočiť o 5 s“ ešte nie je tlačidlo
        String normalized = normalize(raw);
        return !normalized.isEmpty() && LABELS.contains(normalized);
    }

    /** Je resource ID (napr. „com.google.android.youtube:id/skip_ad_button“) tlačidlo na preskočenie? */
    static boolean isSkipViewId(String resourceName) {
        if (resourceName == null || resourceName.isEmpty()) return false;
        int idx = resourceName.indexOf(":id/");
        String id = (idx >= 0 ? resourceName.substring(idx + 4) : resourceName).toLowerCase(Locale.ROOT);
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
