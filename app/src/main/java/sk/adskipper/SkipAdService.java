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

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable scanTask = () -> {
        scanScheduled = false;
        scan();
    };
    private final Runnable trailingScanTask = this::scan;
    /** Kontrola po ťuknutí – prebehne, aj keď YouTube medzitým nepošle žiadnu udalosť. */
    private final Runnable followUpTask = this::scan;
    private final TapTracker tracker = new TapTracker();

    private boolean scanScheduled;
    private long lastScanAt;
    /** Dôvody odmietnutia, ktoré sme od poslednej preskočenej reklamy už zapísali do logu. */
    private final Set<String> loggedRejections = new HashSet<>();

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
        long settle = tracker.settleRemaining(now);
        if (settle > 0) {
            scheduleFollowUp(settle);
            return;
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

    private void scheduleFollowUp(long delayMs) {
        handler.removeCallbacks(followUpTask);
        handler.postDelayed(followUpTask, delayMs);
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

    private void onSkipped() {
        Log.i(TAG, "Preskočené – tlačidlo po ťuknutí zmizlo");
        loggedRejections.clear();
        Prefs.incrementSkipCount(this);
        if (Prefs.showToast(this)) {
            Toast.makeText(this, R.string.toast_skipped, Toast.LENGTH_SHORT).show();
        }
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
