package sk.adskipper;

/**
 * Čistá logika (bez Android API): kedy smieme ťuknúť znova a kedy reklamu rátame ako preskočenú.
 * Preskočená je až vtedy, keď tlačidlo po ťuknutí naozaj zmizne. Časy sú v milisekundách.
 */
final class TapTracker {

    /** Po ťuknutí chvíľu počkáme, nech YouTube stihne reklamu zavrieť. */
    static final long SETTLE_MS = 1500;
    /** Po toľkých neúspešných pokusoch spomalíme, aby sme neťukali donekonečna. */
    static final int FAST_ATTEMPTS = 4;
    static final long SLOW_RETRY_MS = 10_000;
    /** Ak tlačidlo zmizne neskôr, nebolo to naším ťuknutím. */
    static final long CONFIRM_WINDOW_MS = 4000;

    /** Počet ťuknutí na práve zobrazené tlačidlo; 0 = na nič nečakáme. */
    private int attempts;
    private long lastTapAt;

    /** Koľko ešte počkať, kým má zmysel pozrieť sa, či tlačidlo zmizlo. */
    long settleRemaining(long now) {
        return attempts == 0 ? 0 : Math.max(0, lastTapAt + SETTLE_MS - now);
    }

    /** Koľko ešte počkať pred ďalším ťuknutím na tlačidlo, ktoré stále svieti. */
    long retryRemaining(long now) {
        if (attempts == 0) return 0;
        long delay = attempts >= FAST_ATTEMPTS ? SLOW_RETRY_MS : SETTLE_MS;
        return Math.max(0, lastTapAt + delay - now);
    }

    /** Pokusy striedame: kliknutie cez prístupnosť, gesto, kliknutie… */
    boolean preferGesture() {
        return attempts % 2 == 1;
    }

    void onTap(long now) {
        attempts++;
        lastTapAt = now;
    }

    /** Tlačidlo na obrazovke nie je. Vráti true, ak zmizlo vďaka ťuknutiu (= jedna preskočená reklama). */
    boolean onButtonGone(long now) {
        boolean skipped = attempts > 0 && now - lastTapAt <= CONFIRM_WINDOW_MS;
        reset();
        return skipped;
    }

    void reset() {
        attempts = 0;
    }
}
