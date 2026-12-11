package sk.adskipper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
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
    /** Po ťuknutí chvíľu počkáme, nech YouTube stihne reklamu zavrieť. */
    private static final long CLICK_COOLDOWN_MS = 1500;
    /** Ak tlačidlo po ťuknutí stále svieti, ďalší pokus spravíme gestom (fyzické ťuknutie). */
    private static final long RETRY_WINDOW_MS = 6000;
    /** Ťuknutia v rámci tohto okna rátame ako jednu reklamu. */
    private static final long SAME_AD_WINDOW_MS = 8000;
    /** Poistka proti obrovským stromom. */
    private static final int MAX_NODES = 3000;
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
    private static final long REOPEN_FIND_DELAY_MS = 900;
    private static final long REOPEN_FIND_RETRY_MS = 500;
    private static final int REOPEN_FIND_TRIES = 4;
    /** Po opätovnom otvorení chvíľu nehľadáme reklamu (stará môže ešte svietiť v miniprehrávači). */
    private static final long REOPEN_GRACE_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable scanTask = () -> {
        scanScheduled = false;
        scan();
    };
    private final Runnable trailingScanTask = this::scan;

    private boolean scanScheduled;
    private long lastScanAt;
    private long lastClickAt = -CLICK_COOLDOWN_MS;
    private long lastCountedAt = -SAME_AD_WINDOW_MS;

    /** Popis dlaždice videa, na ktorú používateľ naposledy ťukol. */
    private String tileKey;
    private long tileClickedAt;
    private int reopenAttempts;
    private boolean reopenInProgress;
    private long reopenedAt = -REOPEN_GRACE_MS;
    private int findTriesLeft;
    private final Runnable findTileTask = this::findAndOpenTile;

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
            if (YOUTUBE.contentEquals(pkg)) onClicked(event);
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
        if (!Prefs.isEnabled(this) || now - lastClickAt < CLICK_COOLDOWN_MS) return;

        // Úvod videa: reklamu nepreskakujeme, video zavrieme a otvoríme znova.
        // Preskakujeme len reklamy počas behu videa (alebo keď už znova otvoriť nejde).
        if (reopenInProgress) return;
        if (inStartPhase(now)) {
            if (now - reopenedAt < REOPEN_GRACE_MS) return;
            if (maybeReopen(now)) return;
        }

        for (AccessibilityNodeInfo root : targetRoots()) {
            AccessibilityNodeInfo skip;
            try {
                skip = findSkipNode(root);
            } catch (RuntimeException e) {
                // Strom sa môže počas prehľadávania zmeniť – skúsime pri ďalšej udalosti.
                Log.w(TAG, "Chyba pri prehľadávaní", e);
                continue;
            }
            if (skip == null) continue;

            boolean retry = now - lastClickAt < RETRY_WINDOW_MS;
            if (click(root, skip, retry)) {
                lastClickAt = SystemClock.uptimeMillis();
                onSkipped();
                return;
            }
        }
    }

    /** Sme ešte v úvode videa otvoreného ťuknutím, keď ešte môžeme skúsiť otvoriť ho znova? */
    private boolean inStartPhase(long now) {
        return tileKey != null && Prefs.reopenOnAd(this)
                && now - tileClickedAt <= REOPEN_WINDOW_MS
                && reopenAttempts < MAX_REOPEN_ATTEMPTS;
    }

    // ------------------------------------------------------------------
    // Znova otvoriť video, keď začne reklama
    // ------------------------------------------------------------------

    /** Zapamätá si dlaždicu videa, na ktorú používateľ (alebo my) ťukol. */
    private void onClicked(AccessibilityEvent event) {
        String key = clickKey(event);
        if (!AdMatcher.isTileKey(key)) return;
        if (!key.equals(tileKey)) reopenAttempts = 0; // iné video → počítame odznova
        tileKey = key;
        tileClickedAt = SystemClock.uptimeMillis();
    }

    private static String clickKey(AccessibilityEvent event) {
        AccessibilityNodeInfo source = event.getSource();
        if (source != null) {
            String key = nodeKey(source);
            if (key != null) return key;
        }
        if (event.getContentDescription() != null) return event.getContentDescription().toString().trim();
        if (!event.getText().isEmpty()) return TextUtils.join(" ", event.getText()).trim();
        return null;
    }

    private static String nodeKey(AccessibilityNodeInfo node) {
        CharSequence key = node.getContentDescription();
        if (TextUtils.isEmpty(key)) key = node.getText();
        return TextUtils.isEmpty(key) ? null : key.toString().trim();
    }

    /** Ak v úvode videa beží reklama, stlačí Späť a naplánuje opätovné otvorenie. */
    private boolean maybeReopen(long now) {
        if (reopenInProgress || !inStartPhase(now) || now - reopenedAt < REOPEN_GRACE_MS) return false;

        AccessibilityNodeInfo adNode = null;
        for (AccessibilityNodeInfo root : targetRoots()) {
            if (!YOUTUBE.contentEquals(root.getPackageName())) continue;
            try {
                adNode = findAdIndicator(root);
            } catch (RuntimeException e) {
                Log.w(TAG, "Chyba pri hľadaní reklamy", e);
            }
            if (adNode != null) break;
        }
        if (adNode == null) return false;

        reopenAttempts++;
        reopenInProgress = true;
        Log.i(TAG, "Reklama " + describe(adNode) + " → zatváram video (pokus "
                + reopenAttempts + "/" + MAX_REOPEN_ATTEMPTS + ")");
        if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
            reopenInProgress = false;
            return false;
        }
        findTriesLeft = REOPEN_FIND_TRIES;
        handler.postDelayed(findTileTask, REOPEN_FIND_DELAY_MS);
        return true;
    }

    /** Po stlačení Späť nájde tú istú dlaždicu a ťukne na ňu. */
    private void findAndOpenTile() {
        String key = tileKey;
        for (AccessibilityNodeInfo root : targetRoots()) {
            if (!YOUTUBE.contentEquals(root.getPackageName())) continue;
            AccessibilityNodeInfo tile;
            try {
                tile = findTile(root, key);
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
                tileClickedAt = now;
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
        Log.i(TAG, "Dlaždicu videa sa nepodarilo nájsť – vzdávam to");
        tileKey = null;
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

    private static AccessibilityNodeInfo findTile(AccessibilityNodeInfo root, String key) {
        if (key == null) return null;
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_NODES) {
            AccessibilityNodeInfo node = queue.poll();
            if (node.isVisibleToUser() && key.equals(nodeKey(node))) return node;
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return null;
    }

    private List<AccessibilityNodeInfo> targetRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            for (AccessibilityWindowInfo window : getWindows()) {
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null && isTarget(root.getPackageName())) roots.add(root);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "getWindows zlyhalo", e);
        }
        if (roots.isEmpty()) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && isTarget(root.getPackageName())) roots.add(root);
        }
        return roots;
    }

    private static boolean isTarget(CharSequence pkg) {
        return pkg != null && TARGET_PACKAGES.contains(pkg.toString());
    }

    private static AccessibilityNodeInfo findSkipNode(AccessibilityNodeInfo root) {
        // 1) Rýchla cesta – známe ID tlačidla.
        String pkg = root.getPackageName().toString();
        for (String id : SkipMatcher.KNOWN_VIEW_IDS) {
            List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(pkg + ":id/" + id);
            if (found == null) continue;
            for (AccessibilityNodeInfo node : found) {
                if (isUsable(node)) return node;
            }
        }

        // 2) Prehľadanie stromu – podľa ID obsahujúceho „skip_ad“ alebo podľa textu tlačidla.
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited++ < MAX_NODES) {
            AccessibilityNodeInfo node = queue.poll();
            if (isSkipCandidate(node) && isUsable(node)) return node;
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return null;
    }

    private static boolean isSkipCandidate(AccessibilityNodeInfo node) {
        return SkipMatcher.isSkipViewId(node.getViewIdResourceName())
                || SkipMatcher.isSkipLabel(node.getText())
                || SkipMatcher.isSkipLabel(node.getContentDescription());
    }

    /** Viditeľné, povolené a bez odpočítavania (číslice = ešte sa nedá preskočiť). */
    private static boolean isUsable(AccessibilityNodeInfo node) {
        return node.isVisibleToUser()
                && node.isEnabled()
                && !SkipMatcher.containsDigit(node.getText())
                && !SkipMatcher.containsDigit(node.getContentDescription());
    }

    private boolean click(AccessibilityNodeInfo root, AccessibilityNodeInfo node, boolean preferGesture) {
        Rect screen = new Rect();
        root.getBoundsInScreen(screen);

        if (!preferGesture) {
            AccessibilityNodeInfo target = node;
            for (int i = 0; i < 4 && target != null && !target.isClickable(); i++) {
                target = target.getParent();
            }
            if (target != null && target.isClickable() && isSmall(target, screen)
                    && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Log.i(TAG, "Preskočené (ACTION_CLICK) " + describe(node));
                return true;
            }
        }

        if (!isSmall(node, screen)) return false;
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        if (b.isEmpty()) return false;

        Path path = new Path();
        path.moveTo(b.exactCenterX(), b.exactCenterY());
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 60))
                .build();
        boolean ok = dispatchGesture(gesture, null, null);
        Log.i(TAG, "Preskočené (gesto, ok=" + ok + ") " + describe(node));
        return ok;
    }

    private static boolean isSmall(AccessibilityNodeInfo node, Rect screen) {
        if (screen.isEmpty()) return true;
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        return b.width() <= screen.width() * MAX_WIDTH_FRACTION
                && b.height() <= screen.height() * MAX_HEIGHT_FRACTION;
    }

    private static String describe(AccessibilityNodeInfo node) {
        return "[id=" + node.getViewIdResourceName()
                + ", text=" + node.getText()
                + ", desc=" + node.getContentDescription() + "]";
    }

    private void onSkipped() {
        long now = SystemClock.uptimeMillis();
        if (now - lastCountedAt < SAME_AD_WINDOW_MS) return; // opakovaný pokus na tú istú reklamu
        lastCountedAt = now;
        Prefs.incrementSkipCount(this);
        if (Prefs.showToast(this)) {
            Toast.makeText(this, R.string.toast_skipped, Toast.LENGTH_SHORT).show();
        }
    }
}
