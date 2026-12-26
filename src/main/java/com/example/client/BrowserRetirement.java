package com.example.client;

import com.example.MiningQwQMod;
import de.keksuccino.rinku.RinkuBrowser;

import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * A cancelled transfer can outlive the request to create its native view.
 * Calling close(true) before JCEF finishes creation can synchronously re-enter
 * CloseBrowser from notifyBrowserCreated, inside CEF's CreateInternal. Keep
 * only the view pending, never the transfer, its bridge, or its permissions.
 */
public final class BrowserRetirement {
    private static final Pending<RinkuBrowser> RETIRED = new Pending<>();

    private BrowserRetirement() {}

    public static void retire(RinkuBrowser browser, boolean navigated) {
        // A response from the local bridge proves creation has already returned.
        if (navigated && valid(browser)) close(browser);
        else RETIRED.add(browser);
    }

    static void drain() {
        if (!RETIRED.empty()) RETIRED.drain(System.nanoTime(), BrowserRetirement::valid, BrowserRetirement::close);
    }

    private static boolean valid(RinkuBrowser browser) {
        try {
            return browser.isValid();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static void close(RinkuBrowser browser) {
        try {
            browser.close(true);
        } catch (RuntimeException | LinkageError failure) {
            MiningQwQMod.LOGGER.warn("[StageLink] Browser cleanup failed ({})",failure.getClass().getSimpleName());
        }
    }

    // Client thread only. JCEF owns a strong reference during creation and
    // while the native view is open. Do not keep a failed creation alive.
    static final class Pending<T> {
        private final WeakHashMap<T,Long> views = new WeakHashMap<>();

        boolean empty() { return views.isEmpty(); }
        void add(T view) { views.putIfAbsent(view,null); }

        void drain(long now, Predicate<T> valid, Consumer<T> release) {
            for (var it=views.entrySet().iterator(); it.hasNext();) {
                var item=it.next();
                T view=item.getKey();
                if (view==null || !valid.test(view)) {
                    item.setValue(null);
                    continue;
                }
                // isValid can first become true while creation is still on
                // the stack. Do not count catch-up ticks as separate frames.
                if (item.getValue()==null) item.setValue(now);
                else if (now-item.getValue()>=16_666_667L) {
                    it.remove();
                    release.accept(view);
                }
            }
        }
    }
}
