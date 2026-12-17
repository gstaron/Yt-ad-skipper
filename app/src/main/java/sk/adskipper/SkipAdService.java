package sk.adskipper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Služba prístupnosti, ktorá v aplikácii YouTube čaká na tlačidlo „Preskočiť“ a keď sa
 * objaví, ťukne naň. Reklamu neblokuje – kým YouTube tlačidlo nezobrazí, nedeje sa nič.
 */
public class SkipAdService extends AccessibilityService {

    private static final String TAG = "YTSkip";

    static final Set<String> TARGET_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.android.youtube",
            "com.google.android.apps.youtube.music"
    ));

    /** Najkratší odstup medzi dvoma prehľadaniami obrazovky. */
    private static final long MIN_SCAN_INTERVAL_MS = 200;
    /** Ešte jedno prehľadanie chvíľu po poslednej zmene (tlačidlo sa môže objaviť animáciou). */
    private static final long TRAILING_SCAN_DELAY_MS = 700;
    /** Poistka proti obrovským stromom. */
    private static final int MAX_NODES = 3000;
    /** Koľko prvkov vnútri tlačidla prezrieme pri hľadaní odpočítavania. */
    private static final int MAX_BUTTON_NODES = 40;
    /** O koľko úrovní vyššie môže byť klikateľný prvok, ktorému text tlačidla patrí. */
    private static final int MAX_PARENT_STEPS = 4;
    /** Ťukáme len na malé prvky – nikdy nie na celý prehrávač (to by otvorilo reklamu). */
    private static final float MAX_WIDTH_FRACTION = 0.6f;
    private static final float MAX_HEIGHT_FRACTION = 0.35f;

    // --- Znova otvoriť video, keď začne reklama (voliteľné) ---
    static final String YOUTUBE = "com.google.android.youtube";
    /** Reklamu rátame k ťuknutiu na dlaždicu len ak sa objaví do tohto času. */
    private static final long REOPEN_WINDOW_MS = 15000;
    /** Najviac toľkokrát video zavrieme a otvoríme; potom necháme reklamu bežať. */
    static final int MAX_REOPEN_ATTEMPTS = 10;
    /** Po stlačení Späť počkáme, kým sa ukáže zoznam videí. */
    private static final long REOPEN_FIND_DELAY_MS = 600;
    private static final long REOPEN_FIND_RETRY_MS = 500;
    private static final int REOPEN_FIND_TRIES = 4;
    /** Po opätovnom otvorení chvíľu nehľadáme reklamu (stará môže ešte svietiť v miniprehrávači). */
    private static final long REOPEN_GRACE_MS = 800;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable scanTask = () -> {
        scanScheduled = false;
        scan();
    };
    private final Runnable trailingScanTask = this::scan;
    /** V úvode videa kontrolujeme pravidelne – nečakáme, kým YouTube pošle udalosť. */
    private static final long START_POLL_MS = 300;
    private final Runnable pollTask = this::scan;
    /** Na celej obrazovke nikdy nestláčame Späť (zrušilo by celú obrazovku) – len preskakujeme. */
    private static final float FULLSCREEN_MIN_HEIGHT_FRACTION = 0.85f;
    private boolean fullscreenLogged;

    /** Kontrola po ťuknutí – prebehne, aj keď YouTube medzitým nepošle žiadnu udalosť. */
    private final Runnable followUpTask = this::scan;
    private final TapTracker tracker = new TapTracker();

    private boolean scanScheduled;
    private long lastScanAt;
    /** Dôvody odmietnutia, ktoré sme od poslednej preskočenej reklamy už zapísali do logu. */
    private final Set<String> loggedRejections = new HashSet<>();

    /** Názov videa (začiatok popisu dlaždice), ktoré otvárame znova. */
    private String tileTitle;
    private int reopenAttempts;
    private boolean reopenInProgress;
    private long reopenedAt = -REOPEN_GRACE_MS;
    private int findTriesLeft;
    private final Runnable findTileTask = this::findAndOpenTile;
    /** Po Späť ostane video v miniprehrávači – najprv ho treba zavrieť, inak sa len zväčší. */
    private boolean miniPlayerHandled;
    private int closeTriesLeft;
    private static final int MINI_CLOSE_TRIES = 5;
    private static final long MINI_CLOSE_RETRY_MS = 400;
    /** Po zavretí miniprehrávača počkáme, kým zmizne, a až potom ťukneme na dlaždicu. */
    private static final long AFTER_MINI_CLOSE_MS = 500;
    /**
     * Niekedy (napr. pri videách „Mix“) prvé Späť prehrávač nezmenší – zavrie len niečo iné.
     * Ak je prehrávač po chvíli stále na celej obrazovke, stlačíme Späť znova.
     */
    private static final int EXTRA_BACK_PRESSES = 2;
    private int extraBacksLeft;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Log.i(TAG, "Služba pripojená");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || !Prefs.isEnabled(this)) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !TARGET_PACKAGES.contains(pkg.toString())) return;

        if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            return;
        }


        if (!scanScheduled) {
            scanScheduled = true;
            long wait = Math.max(0, lastScanAt + MIN_SCAN_INTERVAL_MS - SystemClock.uptimeMillis());
            handler.postDelayed(scanTask, wait);
        }
        handler.removeCallbacks(trailingScanTask);
        handler.postDelayed(trailingScanTask, TRAILING_SCAN_DELAY_MS);
    }

    @Override
    public void onInterrupt() {
        // nič
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void scan() {
        long now = SystemClock.uptimeMillis();
        lastScanAt = now;
        if (!Prefs.isEnabled(this)) {
            tracker.reset();
            return;
        }
        trackNavigation(now);
        trackFullscreen();
        long settle = tracker.settleRemaining(now);
        if (settle > 0) {
            scheduleFollowUp(settle);
            return;
        }

        // Úvod videa: reklamu nepreskakujeme, video zavrieme a otvoríme znova.
        // Preskakujeme len reklamy počas behu videa (alebo keď už znova otvoriť nejde).
        if (reopenInProgress) return;
        if (inStartPhase(now)) {
            handler.removeCallbacks(pollTask);
            handler.postDelayed(pollTask, START_POLL_MS);
            if (now - reopenedAt < REOPEN_GRACE_MS) return;
            if (maybeReopen(now)) return;
        }

        List<TargetWindow> windows = targetWindows();
        if (windows.isEmpty()) return; // YouTube nie je na obrazovke – nevieme, či tlačidlo zmizlo

        boolean buttonGone = true;
        for (TargetWindow window : windows) {
            try {
                for (Candidate candidate : findCandidates(window.root)) {
                    buttonGone = false;
                    long wait = tracker.retryRemaining(now);
                    if (wait > 0) {
                        scheduleFollowUp(wait);
                        return;
                    }
                    rememberFullscreenAtSkip(now);
                    if (tap(window, candidate, tracker.preferGesture())) {
                        tracker.onTap(SystemClock.uptimeMillis());
                        scheduleFollowUp(TapTracker.SETTLE_MS);
                        return;
                    }
                }
            } catch (RuntimeException e) {
                // Strom sa môže počas prehľadávania zmeniť – skúsime pri ďalšej udalosti.
                Log.w(TAG, "Chyba pri prehľadávaní", e);
                buttonGone = false;
            }
        }
        if (buttonGone && tracker.onButtonGone(now)) onSkipped();
    }

    /** Pred ťuknutím na Skip: bolo video pred reklamou na celej obrazovke? Po reklame ju vrátime. */
    private void rememberFullscreenAtSkip(long now) {
        boolean wasFullscreen = isFullscreen() || fullscreenBeforeAd
                || now - lastContentFullscreenAt <= FULLSCREEN_MEMORY_MS;
        Log.d(TAG, "Skip tlačidlo: celáObrazovka=" + wasFullscreen
                + " startPhase=" + inStartPhase(now)
                + " prehrávač=" + onWatchPage + " názov=" + tileTitle
                + " odOtvorenia=" + (now - watchOpenedAt) + "ms"
                + " pokusy=" + reopenAttempts
                + " reopenPref=" + Prefs.reopenOnAd(this));
        if (wasFullscreen) fullscreenBeforeAd = true;
    }

    private void scheduleFollowUp(long delayMs) {
        handler.removeCallbacks(followUpTask);
        handler.postDelayed(followUpTask, delayMs);
    }

    /** Sme ešte v úvode videa, keď sa oplatí skúsiť ho otvoriť znova? */
    private boolean inStartPhase(long now) {
        return onWatchPage && Prefs.reopenOnAd(this)
                && now - watchOpenedAt <= REOPEN_WINDOW_MS
                && reopenAttempts < MAX_REOPEN_ATTEMPTS;
    }

    // ------------------------------------------------------------------
    // Znova otvoriť video, keď začne reklama.
    // YouTube pri ťuknutí na dlaždicu neposiela TYPE_VIEW_CLICKED, preto sledujeme
    // zoznam (dlaždice) a prehrávač (watch_player) a video spárujeme podľa názvu.
    // ------------------------------------------------------------------

    /** Plný prehrávač: aspoň polovica šírky a aspoň takáto časť výšky (miniprehrávač nie). */
    // Na šírku zaberá prehrávač ~70 % šírky (vpravo súvisiace videá); miniprehrávač ~30 %.
    private static final float WATCH_MIN_WIDTH_FRACTION = 0.5f;
    private static final float WATCH_MIN_HEIGHT_FRACTION = 0.2f;
    private static final int MAX_REMEMBERED_TILES = 40;
    /** Prehrávač otvorený do tohto času po našom ťuknutí je náš pokus, nie nové video. */
    private static final long OWN_REOPEN_WINDOW_MS = 6000;

    /** Popisy dlaždíc videí, ktoré boli naposledy vidieť v zozname. */
    private final List<String> lastTiles = new ArrayList<>();
    private boolean onWatchPage;
    private long watchOpenedAt = -REOPEN_WINDOW_MS;
    private long ownReopenAt = -OWN_REOPEN_WINDOW_MS;

    private List<AccessibilityNodeInfo> youtubeRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        for (AccessibilityNodeInfo r : targetRoots()) {
            if (YOUTUBE.contentEquals(r.getPackageName())) roots.add(r);
        }
        return roots;
    }

    private void trackNavigation(long now) {
        List<AccessibilityNodeInfo> roots = youtubeRoots();
        if (roots.isEmpty()) return;
        try {
            boolean watch = false;
            for (AccessibilityNodeInfo r : roots) watch |= !fullPlayers(r).isEmpty();
            if (!watch) {
                if (onWatchPage) Log.d(TAG, "Prehrávač zatvorený/zmenšený");
                onWatchPage = false;
                List<String> tiles = new ArrayList<>();
                for (AccessibilityNodeInfo r : roots) tiles.addAll(collectTiles(r));
                if (!tiles.isEmpty()) {
                    lastTiles.clear();
                    lastTiles.addAll(tiles);
                }
                return;
            }
            if (onWatchPage) return;
            onWatchPage = true;
            watchOpenedAt = now;
            boolean own = now - ownReopenAt <= OWN_REOPEN_WINDOW_MS;
            if (!own) {
                reopenAttempts = 0; // video otvoril používateľ → počítame odznova
                tileTitle = null;
            }
            fullscreenLogged = false;
            Log.i(TAG, "Prehrávač otvorený (celáObrazovka=" + isFullscreen() + ", " + (own ? "náš pokus " + reopenAttempts : "nové video")
                    + ", dlaždíc v pamäti " + lastTiles.size() + ")");
        } catch (RuntimeException e) {
            Log.w(TAG, "Chyba pri sledovaní navigácie", e);
        }
    }

    /** Prehrávač na celej obrazovke: watch_player takmer na celú výšku, alebo viditeľný fullscreen kontajner. */
    private boolean isFullscreen() {
        try {
            for (AccessibilityNodeInfo root : youtubeRoots()) {
                Rect screen = new Rect();
                root.getBoundsInScreen(screen);
                if (screen.isEmpty()) continue;
                for (String id : new String[]{"watch_player", "fullscreen_mode_container"}) {
                    List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(YOUTUBE + ":id/" + id);
                    if (nodes == null) continue;
                    for (AccessibilityNodeInfo n : nodes) {
                        if (!n.isVisibleToUser()) continue;
                        Rect b = new Rect();
                        n.getBoundsInScreen(b);
                        if (b.height() >= screen.height() * FULLSCREEN_MIN_HEIGHT_FRACTION) return true;
                    }
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Chyba pri zisťovaní celej obrazovky", e);
        }
        return false;
    }

    /** Viditeľné uzly watch_player v plnej veľkosti. */
    private static List<AccessibilityNodeInfo> fullPlayers(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> result = new ArrayList<>();
        List<AccessibilityNodeInfo> players =
                root.findAccessibilityNodeInfosByViewId(YOUTUBE + ":id/watch_player");
        if (players == null) return result;
        Rect screen = new Rect();
        root.getBoundsInScreen(screen);
        for (AccessibilityNodeInfo p : players) {
            if (!p.isVisibleToUser()) continue;
            Rect b = new Rect();
            p.getBoundsInScreen(b);
            if (screen.isEmpty()
                    || (b.width() >= screen.width() * WATCH_MIN_WIDTH_FRACTION
                    && b.height() >= screen.height() * WATCH_MIN_HEIGHT_FRACTION)) {
                result.add(p);
            }
        }
        return result;
    }

    /** Viditeľné klikateľné dlaždice videí: dlhý popis „Názov - dĺžka - kanál - …“. */
    private static List<String> collectTiles(AccessibilityNodeInfo root) {
        List<String> tiles = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_NODES && tiles.size() < MAX_REMEMBERED_TILES) {
            AccessibilityNodeInfo node = queue.poll();
            String key = nodeKey(node);
            if (node.isClickable() && node.isVisibleToUser() && key != null
                    && AdMatcher.isTileKey(key) && key.contains(" - ")
                    && !AdMatcher.isAdLabel(key.split(" - ", 2)[0])) {
                tiles.add(key);
                continue; // deti dlaždice nás nezaujímajú
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return tiles;
    }

    /**
     * Názov práve otvoreného videa: text na obrazovke prehrávača, ktorým začína popis
     * niektorej zapamätanej dlaždice („Názov - …“). Pri viacerých zhodách berieme
     * najvyššie položený text – názov je nad zoznamom súvisiacich videí.
     */
    private String findOpenedTitle(AccessibilityNodeInfo root) {
        if (lastTiles.isEmpty()) return null;
        String best = null;
        int bestTop = Integer.MAX_VALUE;
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_NODES) {
            AccessibilityNodeInfo node = queue.poll();
            if (node.isVisibleToUser()) {
                for (CharSequence cs : new CharSequence[]{node.getText(), node.getContentDescription()}) {
                    if (TextUtils.isEmpty(cs)) continue;
                    String t = cs.toString().trim();
                    if (t.length() < 3 || !isTileTitle(t)) continue;
                    Rect b = new Rect();
                    node.getBoundsInScreen(b);
                    if (b.top < bestTop) {
                        best = t;
                        bestTop = b.top;
                    }
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return best;
    }

    private boolean isTileTitle(String title) {
        String prefix = title + " - ";
        for (String tile : lastTiles) {
            if (tile.startsWith(prefix)) return true;
        }
        return false;
    }

    private static String nodeKey(AccessibilityNodeInfo node) {
        CharSequence key = node.getContentDescription();
        if (TextUtils.isEmpty(key)) key = node.getText();
        return TextUtils.isEmpty(key) ? null : key.toString().trim();
    }

    /** Ak v úvode videa beží v prehrávači reklama, stlačí Späť a naplánuje opätovné otvorenie. */
    private boolean maybeReopen(long now) {
        if (reopenInProgress || !inStartPhase(now) || now - reopenedAt < REOPEN_GRACE_MS) return false;

        List<AccessibilityNodeInfo> roots = youtubeRoots();
        AccessibilityNodeInfo adNode = null;
        try {
            for (AccessibilityNodeInfo root : roots) {
                for (AccessibilityNodeInfo player : fullPlayers(root)) {
                    adNode = findAdIndicator(player);
                    if (adNode != null) break;
                }
                if (adNode != null) break;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Chyba pri hľadaní reklamy", e);
        }
        if (adNode == null) return false;

        if (isFullscreen() || fullscreenBeforeAd) {
            if (!fullscreenLogged) Log.i(TAG, "Reklama na celej obrazovke – Späť nestláčam, len preskočím");
            fullscreenLogged = true;
            return false;
        }

        if (tileTitle == null) {
            for (AccessibilityNodeInfo root : roots) {
                try {
                    tileTitle = findOpenedTitle(root);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Chyba pri hľadaní názvu", e);
                }
                if (tileTitle != null) break;
            }
            if (tileTitle == null) {
                // Názov sa možno ešte len načítava – skúsime pri ďalšej zmene obrazovky.
                Log.d(TAG, "Reklama v úvode, ale názov videa zatiaľ neviem spárovať s dlaždicou");
                return false;
            }
        }

        reopenAttempts++;
        reopenInProgress = true;
        Log.i(TAG, "Reklama " + describe(adNode) + " v úvode „" + tileTitle
                + "“ → zatváram video (pokus " + reopenAttempts + "/" + MAX_REOPEN_ATTEMPTS + ")");
        if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
            reopenInProgress = false;
            return false;
        }
        findTriesLeft = REOPEN_FIND_TRIES;
        closeTriesLeft = MINI_CLOSE_TRIES;
        extraBacksLeft = EXTRA_BACK_PRESSES;
        miniPlayerHandled = false;
        handler.postDelayed(findTileTask, REOPEN_FIND_DELAY_MS);
        return true;
    }

    /** Tlačidlo „Zavrieť“ miniprehrávača (popis ako „Close minimized player“). */
    private static AccessibilityNodeInfo findMiniPlayerClose(AccessibilityNodeInfo root) {
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_NODES) {
            AccessibilityNodeInfo node = queue.poll();
            if (node.isVisibleToUser() && AdMatcher.isMiniPlayerClose(
                    node.getContentDescription(), node.getViewIdResourceName())) {
                return node;
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return null;
    }

    /** Krok 1 po Späť: zavrieť miniprehrávač. Vráti true, ak sa ťuklo (ďalší krok neskôr). */
    private boolean closeMiniPlayer() {
        for (AccessibilityNodeInfo root : youtubeRoots()) {
            AccessibilityNodeInfo close;
            try {
                close = findMiniPlayerClose(root);
            } catch (RuntimeException e) {
                Log.w(TAG, "Chyba pri hľadaní miniprehrávača", e);
                continue;
            }
            if (close == null) continue;
            AccessibilityNodeInfo target = close;
            for (int i = 0; i < 3 && target != null && !target.isClickable(); i++) {
                target = target.getParent();
            }
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Log.i(TAG, "Miniprehrávač zavretý " + describe(close));
                return true;
            }
        }
        return false;
    }

    private boolean playerStillFull() {
        try {
            for (AccessibilityNodeInfo root : youtubeRoots()) {
                if (!fullPlayers(root).isEmpty()) return true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Chyba pri kontrole prehrávača", e);
        }
        return false;
    }

    /** Po stlačení Späť zavrie miniprehrávač, nájde dlaždicu s tým istým názvom a ťukne na ňu. */
    private void findAndOpenTile() {
        if (!miniPlayerHandled) {
            if (closeMiniPlayer()) {
                miniPlayerHandled = true;
                handler.postDelayed(findTileTask, AFTER_MINI_CLOSE_MS);
                return;
            }
            // Po ~1,3 s by už mal byť prehrávač zmenšený; ak nie je, Späť nezabralo.
            if (closeTriesLeft <= MINI_CLOSE_TRIES - 2 && extraBacksLeft > 0 && playerStillFull()
                    && performGlobalAction(GLOBAL_ACTION_BACK)) {
                extraBacksLeft--;
                closeTriesLeft = MINI_CLOSE_TRIES;
                Log.i(TAG, "Prehrávač je stále na celej obrazovke → ešte raz Späť");
                handler.postDelayed(findTileTask, REOPEN_FIND_DELAY_MS);
                return;
            }
            if (--closeTriesLeft > 0) {
                handler.postDelayed(findTileTask, MINI_CLOSE_RETRY_MS);
                return;
            }
            // Bez zavretia miniprehrávača by sa video len zväčšilo a reklama bežala ďalej.
            Log.i(TAG, "Miniprehrávač sa nepodarilo zavrieť – vzdávam to");
            lastDumpAt = -10000;
            dumpTree("miniprehrávač nenájdený");
            reopenAttempts = MAX_REOPEN_ATTEMPTS;
            reopenInProgress = false;
            return;
        }
        String title = tileTitle;
        for (AccessibilityNodeInfo root : youtubeRoots()) {
            AccessibilityNodeInfo tile;
            try {
                tile = findTile(root, title);
            } catch (RuntimeException e) {
                Log.w(TAG, "Chyba pri hľadaní dlaždice", e);
                continue;
            }
            if (tile == null) continue;
            AccessibilityNodeInfo target = tile;
            for (int i = 0; i < 4 && target != null && !target.isClickable(); i++) {
                target = target.getParent();
            }
            if (target != null && target.isClickable()
                    && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                long now = SystemClock.uptimeMillis();
                reopenedAt = now;
                ownReopenAt = now;
                reopenInProgress = false;
                Log.i(TAG, "Video znova otvorené (pokus " + reopenAttempts + ")");
                if (Prefs.showToast(this)) {
                    Toast.makeText(this, getString(R.string.toast_reopened,
                            reopenAttempts, MAX_REOPEN_ATTEMPTS), Toast.LENGTH_SHORT).show();
                }
                return;
            }
        }
        if (--findTriesLeft > 0) {
            handler.postDelayed(findTileTask, REOPEN_FIND_RETRY_MS);
            return;
        }
        Log.i(TAG, "Dlaždicu „" + title + "“ sa nepodarilo nájsť – vzdávam to");
        lastDumpAt = -10000;
        dumpTree("dlaždica nenájdená");
        reopenAttempts = MAX_REOPEN_ATTEMPTS; // pre toto video už neskúšame
        reopenInProgress = false;
    }

    private static AccessibilityNodeInfo findAdIndicator(AccessibilityNodeInfo root) {
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_NODES) {
            AccessibilityNodeInfo node = queue.poll();
            if (node.isVisibleToUser()
                    && (AdMatcher.isAdViewId(node.getViewIdResourceName())
                    || AdMatcher.isAdLabel(node.getText())
                    || AdMatcher.isAdLabel(node.getContentDescription()))) {
                return node;
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo findTile(AccessibilityNodeInfo root, String title) {
        if (title == null) return null;
        String prefix = title + " - ";
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_NODES) {
            AccessibilityNodeInfo node = queue.poll();
            String k = nodeKey(node);
            if (node.isVisibleToUser() && node.isClickable() && k != null && k.startsWith(prefix)) return node;
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return null;
    }

    private List<TargetWindow> targetWindows() {
        List<TargetWindow> result = new ArrayList<>();
        try {
            for (AccessibilityWindowInfo window : getWindows()) {
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null && isTarget(root.getPackageName())) {
                    result.add(new TargetWindow(window.getId(), root));
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "getWindows zlyhalo", e);
        }
        if (result.isEmpty()) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && isTarget(root.getPackageName())) {
                result.add(new TargetWindow(root.getWindowId(), root));
            }
        }
        return result;
    }

    private List<AccessibilityNodeInfo> targetRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        for (TargetWindow window : targetWindows()) roots.add(window.root);
        return roots;
    }

    private static boolean isTarget(CharSequence pkg) {
        return pkg != null && TARGET_PACKAGES.contains(pkg.toString());
    }

    /** Všetky tlačidlá, na ktoré sa dá bezpečne ťuknúť, od najistejšieho. */
    private List<Candidate> findCandidates(AccessibilityNodeInfo root) {
        List<Candidate> result = new ArrayList<>();
        Rect screen = new Rect();
        root.getBoundsInScreen(screen);

        // 1) Rýchla cesta – známe ID tlačidla.
        String pkg = root.getPackageName().toString();
        for (String id : SkipMatcher.KNOWN_VIEW_IDS) {
            List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(pkg + ":id/" + id);
            if (found == null) continue;
            for (AccessibilityNodeInfo node : found) addIfUsable(result, node, screen);
        }
        if (!result.isEmpty()) return result;

        // 2) Prehľadanie stromu – podľa ID obsahujúceho „skip_ad“ alebo podľa textu tlačidla.
        List<Visit> labelled = new ArrayList<>();
        boolean adShowing = false;
        ArrayDeque<Visit> queue = new ArrayDeque<>();
        queue.add(new Visit(root, false));
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_NODES) {
            Visit visit = queue.poll();
            AccessibilityNodeInfo node = visit.node;
            String id = node.getViewIdResourceName();
            if (SkipMatcher.isSkipViewId(id)) {
                addIfUsable(result, node, screen);
            } else if (SkipMatcher.isSkipLabel(node.getText())
                    || SkipMatcher.isSkipLabel(node.getContentDescription())) {
                labelled.add(visit);
            }
            if (SkipMatcher.isAdMarkerId(id) && node.isVisibleToUser()) adShowing = true;

            boolean inPlayer = visit.inPlayer || SkipMatcher.isPlayerId(id);
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(new Visit(child, inPlayer));
            }
        }
        // Či beží reklama, vieme až po prejdení celého stromu.
        for (Visit visit : labelled) {
            AccessibilityNodeInfo node = visit.node;
            if (SkipMatcher.isSkipLabelInContext(node.getText(), visit.inPlayer, adShowing)
                    || SkipMatcher.isSkipLabelInContext(node.getContentDescription(), visit.inPlayer, adShowing)) {
                addIfUsable(result, node, screen);
            }
        }
        return result;
    }

    private void addIfUsable(List<Candidate> result, AccessibilityNodeInfo node, Rect screen) {
        if (!node.isVisibleToUser() || !node.isEnabled() || node.isEditable()) return;

        AccessibilityNodeInfo target = node;
        for (int i = 0; i < MAX_PARENT_STEPS && target != null && !target.isClickable(); i++) {
            target = target.getParent();
        }
        if (target == null || !target.isClickable()) {
            logRejection("nie je klikateľné", node);
        } else if (!isSmall(target, screen)) {
            // Dotyk by dostal veľký prvok (napr. celý prehrávač) a otvoril by reklamu.
            logRejection("klikateľný prvok je príliš veľký", node);
        } else if (hasCountdown(node) || hasDigit(target)) {
            logRejection("ešte beží odpočítavanie", node);
        } else {
            result.add(new Candidate(node, target));
        }
    }

    /** Číslica v tlačidle alebo v čomkoľvek viditeľnom vnútri neho = ešte sa nedá preskočiť. */
    private static boolean hasCountdown(AccessibilityNodeInfo button) {
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(button);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_BUTTON_NODES) {
            AccessibilityNodeInfo node = queue.poll();
            // „Reklama 1 z 2“ nie je odpočítavanie.
            if (SkipMatcher.isAdMarkerId(node.getViewIdResourceName())) continue;
            if (hasDigit(node)) return true;
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null && child.isVisibleToUser()) queue.add(child);
            }
        }
        return false;
    }

    private static boolean hasDigit(AccessibilityNodeInfo node) {
        return SkipMatcher.containsDigit(node.getText())
                || SkipMatcher.containsDigit(node.getContentDescription());
    }

    private boolean tap(TargetWindow window, Candidate candidate, boolean preferGesture) {
        if (preferGesture) return tapByGesture(window, candidate) || tapByAction(candidate);
        return tapByAction(candidate) || tapByGesture(window, candidate);
    }

    private boolean tapByAction(Candidate candidate) {
        if (!candidate.target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false;
        Log.i(TAG, "Ťuknutie (ACTION_CLICK) " + describe(candidate.node));
        return true;
    }

    private boolean tapByGesture(TargetWindow window, Candidate candidate) {
        Rect bounds = new Rect();
        candidate.node.getBoundsInScreen(bounds);
        Rect screen = new Rect();
        window.root.getBoundsInScreen(screen);
        int x = bounds.centerX();
        int y = bounds.centerY();
        // Záporné súradnice by zhodili službu (StrokeDescription vyhodí výnimku).
        if (bounds.isEmpty() || x < 0 || y < 0 || !screen.contains(x, y)) return false;
        if (!isOnTop(window.id, x, y)) return false;

        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 60))
                .build();
        if (!dispatchGesture(gesture, null, null)) return false;
        Log.i(TAG, "Ťuknutie (gesto) " + describe(candidate.node));
        return true;
    }

    /** Gesto dostane to, čo je navrchu – overíme, že okno YouTube na danom mieste nič neprekrýva. */
    private boolean isOnTop(int windowId, int x, int y) {
        List<AccessibilityWindowInfo> windows = getWindows();
        AccessibilityWindowInfo own = null;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getId() == windowId) own = window;
        }
        if (own == null) return false;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getLayer() > own.getLayer() && covers(window, x, y)) return false;
        }
        return true;
    }

    private static boolean covers(AccessibilityWindowInfo window, int x, int y) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Region region = new Region();
            window.getRegionInScreen(region);
            return region.contains(x, y);
        }
        Rect bounds = new Rect();
        window.getBoundsInScreen(bounds);
        return bounds.contains(x, y);
    }

    private static boolean isSmall(AccessibilityNodeInfo node, Rect screen) {
        if (screen.isEmpty()) return true;
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        return b.width() <= screen.width() * MAX_WIDTH_FRACTION
                && b.height() <= screen.height() * MAX_HEIGHT_FRACTION;
    }

    /** Každý dôvod zapíšeme raz za reklamu, aby sa log nezahltil. */
    private void logRejection(String reason, AccessibilityNodeInfo node) {
        String message = reason + " [id=" + node.getViewIdResourceName() + "]";
        if (loggedRejections.add(message)) Log.i(TAG, "Neťukám: " + message);
    }

    private static String describe(AccessibilityNodeInfo node) {
        return "[id=" + node.getViewIdResourceName()
                + ", text=" + node.getText()
                + ", desc=" + node.getContentDescription() + "]";
    }

    // ------------------------------------------------------------------
    // DIAGNOSTIKA: výpis stromu prístupnosti do logu
    // ------------------------------------------------------------------

    private long lastDumpAt = -10000;

    private void dumpTree(String reason) {
        long now = SystemClock.uptimeMillis();
        if (now - lastDumpAt < 3000) return;
        lastDumpAt = now;
        int n = 0;
        for (AccessibilityNodeInfo root : targetRoots()) {
            if (!YOUTUBE.contentEquals(root.getPackageName())) continue;
            Log.d(TAG, "STROM begin (" + reason + ")");
            try {
                n = dumpNode(root, 0, n);
            } catch (RuntimeException e) {
                Log.w(TAG, "STROM chyba", e);
            }
            Log.d(TAG, "STROM end, uzlov=" + n);
        }
    }

    private static int dumpNode(AccessibilityNodeInfo node, int depth, int n) {
        if (node == null || n >= 600) return n;
        n++;
        CharSequence d = node.getContentDescription();
        CharSequence t = node.getText();
        String id = node.getViewIdResourceName();
        if (id != null || !TextUtils.isEmpty(d) || !TextUtils.isEmpty(t) || node.isClickable()) {
            Rect b = new Rect();
            node.getBoundsInScreen(b);
            String cls = node.getClassName() == null ? "?" : node.getClassName().toString();
            cls = cls.substring(cls.lastIndexOf('.') + 1);
            Log.d(TAG, "N" + depth + " " + cls
                    + (id != null ? " id=" + id.substring(id.indexOf('/') + 1) : "")
                    + (node.isClickable() ? " CLICK" : "")
                    + (node.isVisibleToUser() ? "" : " hidden")
                    + " " + b.toShortString()
                    + (TextUtils.isEmpty(d) ? "" : " desc=" + trim(d))
                    + (TextUtils.isEmpty(t) ? "" : " text=" + trim(t)));
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            n = dumpNode(node.getChild(i), depth + 1, n);
        }
        return n;
    }

    private static String trim(CharSequence s) {
        String v = s.toString().replace('\n', ' ');
        return v.length() > 150 ? v.substring(0, 150) + "…" : v;
    }

    // ------------------------------------------------------------------
    // Návrat na celú obrazovku po preskočení reklamy.
    // ------------------------------------------------------------------

    private static final long RESTORE_FULLSCREEN_DELAY_MS = 1000;
    private static final long RESTORE_FULLSCREEN_STEP_MS = 800;
    /** YouTube zruší celú obrazovku niekedy skôr, než reklamu v prehrávači vidíme – toľko spätne to berieme. */
    private static final long FULLSCREEN_MEMORY_MS = 3000;
    /** Dve ťuknutia na video rýchlo po sebe by ho posunuli o 10 s – medzi nimi aspoň toľko. */
    private static final long MIN_TAP_GAP_MS = 1500;
    private final Runnable restoreFullscreenTask = this::restoreFullscreen;
    private int fullscreenStep;
    /** Kedy bolo video naposledy na celej obrazovke bez reklamy. */
    private long lastContentFullscreenAt = -100_000;
    /** Bolo video na celej obrazovke, keď začala reklama? Po reklame ju vrátime. */
    private boolean fullscreenBeforeAd;
    /** Je v prehrávači práve reklama (podľa posledného prehľadania)? */
    private boolean adActive;
    private long lastTapAt = -100_000;
    private Boolean loggedFullscreen;

    private static final long FULLSCREEN_LOST_CHECK_MS = 1500;
    /** Diagnostika: celá obrazovka sa vypla bez rozpoznanej reklamy – čo je v prehrávači? */
    private final Runnable fullscreenLostTask = () -> {
        if (!onWatchPage || isFullscreen()) return;
        boolean ad = adShowing();
        Log.d(TAG, "Celá obrazovka vypnutá, o chvíľu reklama=" + ad + (ad ? "" : ", uzly prehrávača:"));
        if (!ad) logPlayerNodes();
    };

    private void scheduleRestore() {
        fullscreenStep = 0;
        handler.removeCallbacks(restoreFullscreenTask);
        handler.postDelayed(restoreFullscreenTask, RESTORE_FULLSCREEN_DELAY_MS);
    }

    /** Je v prehrávači reklama? Pri chybe vráti posledný známy stav. */
    private boolean adShowing() {
        try {
            for (AccessibilityNodeInfo root : youtubeRoots()) {
                for (AccessibilityNodeInfo player : fullPlayers(root)) {
                    if (findAdIndicator(player) != null) return true;
                }
            }
        } catch (RuntimeException e) {
            return adActive;
        }
        return false;
    }

    /**
     * Sleduje celú obrazovku a začiatok/koniec reklamy. Keď reklama skončí (preskočená, alebo sama)
     * a pred ňou bolo video na celej obrazovke, vráti ju.
     */
    private void trackFullscreen() {
        if (!onWatchPage) {
            loggedFullscreen = null;
            adActive = false;
            fullscreenBeforeAd = false;
            lastContentFullscreenAt = -100_000;
            handler.removeCallbacks(restoreFullscreenTask);
            return;
        }
        long now = SystemClock.uptimeMillis();
        boolean fs = isFullscreen();
        boolean ad = adShowing();
        if (loggedFullscreen == null || loggedFullscreen != fs) {
            Log.i(TAG, "Celá obrazovka " + (fs ? "ZAP" : "VYP") + (ad ? " (počas reklamy)" : ""));
            if (Boolean.TRUE.equals(loggedFullscreen) && !fs && !ad) {
                handler.removeCallbacks(fullscreenLostTask);
                handler.postDelayed(fullscreenLostTask, FULLSCREEN_LOST_CHECK_MS);
            }
            loggedFullscreen = fs;
        }
        if (fs && !ad) lastContentFullscreenAt = now;
        if (ad && !adActive) {
            fullscreenBeforeAd = fullscreenBeforeAd || fs || now - lastContentFullscreenAt <= FULLSCREEN_MEMORY_MS;
            handler.removeCallbacks(restoreFullscreenTask);
            Log.i(TAG, "Reklama začala (celá obrazovka pred ňou=" + fullscreenBeforeAd + ")");
        } else if (!ad && adActive) {
            Log.i(TAG, "Reklama skončila" + (fullscreenBeforeAd ? " – vrátim celú obrazovku" : ""));
            if (fullscreenBeforeAd) scheduleRestore();
        }
        adActive = ad;
    }

    /** Popisy tlačidla, ktoré zapne celú obrazovku (po normalizácii). */
    private static final Set<String> ENTER_FULLSCREEN_LABELS = new HashSet<>(Arrays.asList(
            "enter full screen", "enter fullscreen", "full screen", "fullscreen",
            "celá obrazovka", "zapnúť celú obrazovku", "režim celej obrazovky",
            "celá obrazovka zapnutá", "na celou obrazovku", "celá obrazovka (f)", "full screen (f)"
    ));

    /** Popis tlačidla, ktoré celú obrazovku naopak vypne – na také neťukáme. */
    private static boolean isExitLabel(String normalized) {
        return normalized.contains("exit") || normalized.contains("ukonč")
                || normalized.contains("zavr") || normalized.contains("opusti");
    }

    /**
     * Krok 0: tlačidlo celej obrazovky; ak nie je vidieť ovládanie, jedno ťuknutie na video (mimo stredu),
     * aby sa ukázalo. Krok 1: znova tlačidlo; ak ho nenájde, zapíše do logu, čo v prehrávači je.
     * Krok 2: potiahnutie po videu nahor. Krok 3: už len kontrola.
     */
    private void restoreFullscreen() {
        if (isFullscreen()) {
            Log.i(TAG, fullscreenStep == 0 ? "Celá obrazovka zostala zapnutá"
                    : "Celá obrazovka obnovená (po kroku " + (fullscreenStep - 1) + ")");
            fullscreenBeforeAd = false;
            return;
        }
        if (!onWatchPage) {
            fullscreenBeforeAd = false;
            return;
        }
        if (adShowing()) {
            // Ďalšia reklama za sebou – na reklamu neťukáme, vrátime to, keď skončí.
            Log.i(TAG, "Ešte beží reklama – celú obrazovku vrátim po nej");
            adActive = true;
            return;
        }
        if (fullscreenStep > 2) {
            Log.i(TAG, "Celú obrazovku sa nepodarilo obnoviť");
            fullscreenBeforeAd = false;
            return;
        }
        String what = "nič nenájdené";
        try {
            if (fullscreenStep == 0) {
                if (clickFullscreenButton()) what = "tlačidlo";
                else if (tapToShowControls()) what = "ťuknutie na video";
            } else if (fullscreenStep == 1) {
                if (clickFullscreenButton()) what = "tlačidlo";
                else logPlayerNodes();
            } else {
                if (swipeUpOnPlayer()) what = "potiahnutie nahor";
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Chyba pri obnove celej obrazovky", e);
        }
        Log.i(TAG, "Obnovujem celú obrazovku – krok " + fullscreenStep + " (" + what + ")");
        fullscreenStep++;
        handler.postDelayed(restoreFullscreenTask, RESTORE_FULLSCREEN_STEP_MS);
    }

    private boolean clickFullscreenButton() {
        for (AccessibilityNodeInfo root : youtubeRoots()) {
            ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
            queue.add(root);
            int visited = 0;
            while (!queue.isEmpty() && visited++ < MAX_NODES) {
                AccessibilityNodeInfo node = queue.poll();
                CharSequence desc = node.getContentDescription();
                String norm = desc == null ? null : SkipMatcher.normalize(desc.toString());
                String id = node.getViewIdResourceName();
                boolean byDesc = norm != null && desc.length() <= 40 && ENTER_FULLSCREEN_LABELS.contains(norm);
                boolean byId = id != null && id.endsWith(":id/fullscreen_button")
                        && (norm == null || !isExitLabel(norm));
                if ((byDesc || byId) && node.isVisibleToUser()) {
                    AccessibilityNodeInfo target = node;
                    for (int i = 0; i < 3 && target != null && !target.isClickable(); i++) {
                        target = target.getParent();
                    }
                    if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        Log.i(TAG, "Ťukám na tlačidlo celej obrazovky " + describe(node));
                        return true;
                    }
                    Rect b = new Rect();
                    node.getBoundsInScreen(b);
                    if (!b.isEmpty() && tapAt(b.centerX(), b.centerY())) {
                        Log.i(TAG, "Ťukám (gestom) na tlačidlo celej obrazovky " + describe(node));
                        return true;
                    }
                }
                for (int i = 0; i < node.getChildCount(); i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) queue.add(child);
                }
            }
        }
        return false;
    }

    /** Bounds prehrávača v okne (alebo null). */
    private Rect playerBounds() {
        for (AccessibilityNodeInfo root : youtubeRoots()) {
            for (AccessibilityNodeInfo player : fullPlayers(root)) {
                Rect b = new Rect();
                player.getBoundsInScreen(b);
                if (!b.isEmpty() && b.left >= 0 && b.top >= 0) return b;
            }
        }
        return null;
    }

    private boolean tapAt(float x, float y) {
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 50))
                .build();
        return dispatchGesture(gesture, null, null);
    }

    /**
     * Jedno ťuknutie na video ukáže ovládanie (aj tlačidlo celej obrazovky). Ťukáme pod stred, aby sme
     * netrafili Play/Pauza, a len raz – dve rýchle ťuknutia by video posunuli o 10 s.
     */
    private boolean tapToShowControls() {
        long now = SystemClock.uptimeMillis();
        if (now - lastTapAt < MIN_TAP_GAP_MS) return false;
        Rect b = playerBounds();
        if (b == null || !tapAt(b.centerX(), b.top + b.height() * 0.65f)) return false;
        lastTapAt = now;
        return true;
    }

    /** V YouTube potiahnutie po videu nahor zapne celú obrazovku. */
    private boolean swipeUpOnPlayer() {
        Rect b = playerBounds();
        if (b == null) return false;
        Path path = new Path();
        path.moveTo(b.centerX(), b.top + b.height() * 0.75f);
        path.lineTo(b.centerX(), b.top + b.height() * 0.15f);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 400))
                .build();
        return dispatchGesture(gesture, null, null);
    }

    /** Diagnostika: čo je v prehrávači, keď tlačidlo celej obrazovky nenájdeme. */
    private void logPlayerNodes() {
        int logged = 0;
        for (AccessibilityNodeInfo root : youtubeRoots()) {
            for (AccessibilityNodeInfo player : fullPlayers(root)) {
                ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
                queue.add(player);
                int visited = 0;
                while (!queue.isEmpty() && visited++ < MAX_NODES && logged < 80) {
                    AccessibilityNodeInfo node = queue.poll();
                    if (node.getViewIdResourceName() != null || node.getContentDescription() != null) {
                        Rect b = new Rect();
                        node.getBoundsInScreen(b);
                        Log.d(TAG, "  uzol " + describe(node) + " klik=" + node.isClickable()
                                + " vid=" + node.isVisibleToUser() + " " + b.toShortString());
                        logged++;
                    }
                    for (int i = 0; i < node.getChildCount(); i++) {
                        AccessibilityNodeInfo child = node.getChild(i);
                        if (child != null) queue.add(child);
                    }
                }
            }
        }
        if (logged == 0) Log.d(TAG, "  prehrávač nenájdený");
    }

    private void onSkipped() {
        Log.i(TAG, "Preskočené – tlačidlo po ťuknutí zmizlo");
        loggedRejections.clear();
        Prefs.incrementSkipCount(this);
        if (Prefs.showToast(this)) {
            Toast.makeText(this, R.string.toast_skipped, Toast.LENGTH_SHORT).show();
        }
        // Ak sme reklamu v prehrávači nerozpoznali, prechod „reklama skončila“ nepríde – vrátime ju teraz.
        if (fullscreenBeforeAd && !adActive) scheduleRestore();
    }

    private static final class TargetWindow {
        final int id;
        final AccessibilityNodeInfo root;

        TargetWindow(int id, AccessibilityNodeInfo root) {
            this.id = id;
            this.root = root;
        }
    }

    /** Nájdené tlačidlo a klikateľný prvok, ktorému patrí (často ten istý). */
    private static final class Candidate {
        final AccessibilityNodeInfo node;
        final AccessibilityNodeInfo target;

        Candidate(AccessibilityNodeInfo node, AccessibilityNodeInfo target) {
            this.node = node;
            this.target = target;
        }
    }

    private static final class Visit {
        final AccessibilityNodeInfo node;
        final boolean inPlayer;

        Visit(AccessibilityNodeInfo node, boolean inPlayer) {
            this.node = node;
            this.inPlayer = inPlayer;
        }
    }

}
