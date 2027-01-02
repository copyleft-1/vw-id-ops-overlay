package opsdist52;

import de.vw.mib.asl.clientapi.carparking.systemstates.CarParkingSystemStatesAPI;
import de.vw.mib.asl.framework.api.framework.ASLFactoryBase;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import de.vw.mib.graphics.Color;
import de.vw.mib.graphics.Color4b;
import de.vw.mib.graphics.font.FontAttribs;
import de.vw.mib.widgets.Container;
import de.vw.mib.widgets.OPS;
import de.vw.mib.widgets.TextArea;
import de.vw.mib.widgets.View;
import de.vw.mib.widgets.event.PropertyChangedListener;
import de.vw.mib.widgets.models.WidgetModel;
import de.vw.mib.widgets.models.ScreenAreaModel;
import de.vw.mib.widgets.params.TextAreaParams;
import de.vw.mib.widgets.params.ViewParams;
import de.vw.mib.widgets.params.WidgetParams;
import de.vw.mib.widgets.ui.TextAreaUI;
import de.vw.mib.widgets.ui.ViewUI;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Transparent overlay that shows the 8 front/rear PDC distances (cm) on top of
 * the visible OPSMini/OPS widget. Data source: de.vw.mib.widgets.OPS#get_sensorsSegmentValues().
 * Slots: front 0,1,8,9; rear 6,7,14,15.
 */
public final class OpsOverlayAgent52 {
    private static final String LOG = "/tmp/ops-overlay.log";
    private static final int[] SLOTS = {0, 1, 8, 9, 6, 7, 14, 15};
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static volatile Object ed;
    private static volatile Method edInvoke;

    private static View view;
    private static TextArea[] cells = new TextArea[8];
    private static TextArea[] shadowCells = new TextArea[32];
    private static Container mountedParent;
    private static WidgetModel mountedOps;
    private static int mountedW, mountedH, mountedX, mountedY;
    private static volatile View clockView;
    private static TextArea clockText;
    private static Container clockParent;
    private static int clockW, clockH;
    private static int clockOffX, clockOffY;
    private static String clockStr = "";
    private static int clockFg = -1;
    private static String lastLog = "";
    private static final int[] lastFg = {-1, -1, -1, -1, -1, -1, -1, -1};
    private static final long FALLBACK_MS = 30000L;
    private static final Object WAKE_LOCK = new Object();
    private static volatile boolean dirty = true;
    private static volatile long startupFastUntil = 0L;
    private static volatile String generation = "";
    private static boolean sawOps;
    private static volatile boolean parkingActivated;
    private static boolean parkingStateReady;
    private static final CarParkingSystemStatesAPI.Listener.Adapter PARKING_STATE_LISTENER = new CarParkingSystemStatesAPI.Listener.Adapter() {
        public void updateIsParkingActivated(boolean valid, boolean value) {
            if (!valid) return;
            parkingActivated = value;
            log("PARKSTATE IsParkingActivated=" + value + " t=" + System.currentTimeMillis() + "\n");
            markDirty();
        }
    };
    private static final List<WidgetModel> watchedNodes = new ArrayList<WidgetModel>();
    private static final PropertyChangedListener TREE_LISTENER = new PropertyChangedListener() {
        public void propertyChanged(WidgetModel widget, int property) {
            markDirty();
        }
    };

    private static synchronized void ensureParkingStateWatch() {
        if (parkingStateReady) return;
        try {
            Class<?> regCls = Class.forName("de.vw.mib.asl.clientapi.ASLClientAPIRegistry");
            BundleContext bc = ASLFactoryBase.bundleContext;
            if (bc == null) { log("PARKSTATE wait bc\n"); return; }
            ServiceReference ref = bc.getServiceReference(regCls.getName());
            if (ref == null) { log("PARKSTATE wait registry\n"); return; }
            Object reg = bc.getService(ref);
            Method getAPI = regCls.getMethod("getAPI", Class.class, int.class);
            Object api = getAPI.invoke(reg, CarParkingSystemStatesAPI.class, 0);
            if (api == null) { log("PARKSTATE wait api\n"); return; }
            CarParkingSystemStatesAPI papi = (CarParkingSystemStatesAPI) api;
            boolean valid = papi.attributes().isIsParkingActivatedValid();
            boolean value = valid && papi.attributes().getIsParkingActivated();
            parkingActivated = value;
            papi.attributes().subscribeAll(PARKING_STATE_LISTENER);
            parkingStateReady = true;
            log("PARKSTATE subscribed state=" + papi.getAPIState()
                + " valid=" + valid + " parking=" + value + "\n");
        } catch (Throwable t) { log("PARKSTATE ERR " + t + "\n"); }
    }

    private static void markDirty() {
        dirty = true;
        synchronized (WAKE_LOCK) { WAKE_LOCK.notifyAll(); }
    }

    public static void agentmain(String args, Instrumentation inst) {
        generation = String.valueOf(System.currentTimeMillis());
        System.setProperty("opsdist.generation", generation);
        startupFastUntil = System.currentTimeMillis() + 120000L;
        log("AGENTMAIN start args=" + args + " gen=" + generation + "\n");
        if (!STARTED.compareAndSet(false, true)) return;
        try {
            ThreadGroup g = Thread.currentThread().getThreadGroup();
            while (g != null && g.getParent() != null) g = g.getParent();
            if (g != null) {
                Thread[] arr = new Thread[256];
                int n = g.enumerate(arr, true);
                for (int i = 0; i < n; i++) {
                    final Thread th = arr[i];
                    if (th == null || th == Thread.currentThread()) continue;
                    String nm = th.getName();
                    if (nm != null && nm.startsWith("opsdist-")) {
                        /* Legacy builds have no generation check; stop them off the attach thread
                           so a slow safepoint can never block the new worker from starting. */
                        Thread k = new Thread(new Runnable() { public void run() {
                            try { th.stop(); } catch (Throwable ignore) {}
                        } }, "opsstop");
                        k.setDaemon(true);
                        k.start();
                    }
                }
            }
        } catch (Throwable t) {
            log("AGENTMAIN stopold err " + t + "\n");
        }
        try {
            Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "opsdist-52");
            t.setDaemon(true);
            t.start();
            log("AGENTMAIN started thread\n");
            ensureParkingStateWatch();
        } catch (Throwable t) {
            log("AGENTMAIN thread failed " + t + "\n");
        }
    }

    private static void loop() {
        try {
            while (true) {
                if (!generation.equals(System.getProperty("opsdist.generation"))) return;
                if (ed == null || edInvoke == null) {
                    resolveEd();
                    if (ed == null || edInvoke == null) {
                        Thread.sleep(500L);
                        continue;
                    }
                }
                if (!parkingStateReady) ensureParkingStateWatch();
                synchronized (WAKE_LOCK) {
                    while (!dirty) WAKE_LOCK.wait();
                }
                dirty = false;
                final String[] out = new String[1];
                final CountDownLatch latch = new CountDownLatch(1);
                try {
                    edInvoke.invoke(ed, new Runnable() {
                        public void run() {
                            try { out[0] = tick(); }
                            catch (Throwable t) { out[0] = "ERR " + t; }
                            finally { latch.countDown(); }
                        }
                    });
                    latch.await(2, TimeUnit.SECONDS);
                } catch (Throwable t) {
                    out[0] = "POSTERR " + t;
                }
                String s = out[0] == null ? "NOUI" : out[0];
                if (!s.equals(lastLog)) {
                    lastLog = s;
                    log("---- " + new SimpleDateFormat("HH:mm:ss.SSS").format(new Date()) + "\n" + s + "\n");
                }
                if ("screen=null".equals(s) || "NOUI".equals(s) || "ops=none".equals(s)) {
                    Thread.sleep(100L);
                    markDirty();
                }
            }
        } catch (Throwable t) {
            log("LOOPERR " + t + "\n");
        }
    }

    private static String tick() {
        Container screen = screen();
        if (screen == null) {
            detach();
            detachClock();
            return "screen=null";
        }
        ensureTreeWatch(screen);
        removeOldOverlays(screen);
        OpsInfo info = findOps(screen);
        boolean parking = isParkingVisible(screen);
        if (!parking) sawOps = false;
        else if (info != null) sawOps = true;
        boolean showClock = parking && parkingActivated && (info != null || !sawOps);
        ensureClock(screen, showClock);
        if (showClock) updateClock();
        if (!parking || info == null) {
            detach();
            return !parking ? "parking_hidden" : "ops=none";
        }
        int[] vals = info.ops.get_sensorsSegmentValues();
        int w = info.ops.get_width();
        int h = info.ops.get_height();
        Container host = findRootChild(screen, "ScreenAreaParking");
        if (host == null) host = info.parent;
        int lx = info.ops.getAbsX() - host.getAbsX();
        int ly = info.ops.getAbsY() - host.getAbsY();

        if (view == null || mountedParent != host || mountedOps != info.ops
                || mountedX != lx || mountedY != ly || mountedW != w || mountedH != h || !attached()) {
            detach();
            mount(host, lx, ly, w, h);
        }
        update(vals);
        return "OPS " + info.ops.get_name() + " host=" + host.get_name()
                + " bounds=" + lx + "," + ly + "," + w + "x" + h + " vals=" + arr(vals);
    }

    private static void removeOldOverlays(Container c) {
        WidgetModel[] kids = c.getChildren();
        if (kids == null) return;
        boolean changed = false;
        ArrayList<WidgetModel> keep = new ArrayList<WidgetModel>();
        for (int i = 0; i < kids.length; i++) {
            WidgetModel k = kids[i];
            if (k == null) continue;
            if (k != view && k != clockView) {
                String nm = k.get_name();
                if (nm != null && (nm.startsWith("OpsDist.Overlay") || nm.startsWith("OpsDist.Clock"))) {
                    changed = true;
                    continue;
                }
            }
            keep.add(k);
            if (k != view && k != clockView && k instanceof Container) removeOldOverlays((Container) k);
        }
        if (changed) {
            c.setChildren(keep.toArray(new WidgetModel[keep.size()]));
            try { c.invalidate(); c.repaint(); } catch (Throwable ignore) {}
        }
    }
    private static final class OpsInfo {
        Container parent;
        OPS ops;
        int depth;
    }

    private static OpsInfo findOps(Container screen) {
        List<OpsInfo> found = new ArrayList<OpsInfo>();
        walk(screen, true, 0, found);
        if (found.isEmpty()) return null;
        // Prefer OPSMini (CarLife fullscreen auto-OPS card), otherwise the largest visible OPS.
        OpsInfo best = null;
        for (OpsInfo oi : found) {
            String nm = oi.ops.get_name();
            if (nm != null && nm.indexOf("Mini") >= 0) return oi;
        }
        for (OpsInfo oi : found) {
            if (best == null || oi.ops.get_width() * oi.ops.get_height() > best.ops.get_width() * best.ops.get_height()) best = oi;
        }
        return best;
    }

    private static void walk(WidgetModel w, boolean ancestorsVisible, int depth, List<OpsInfo> out) {
        if (w == null || depth > 40) return;
        if (w == view || w == clockView) return;
        boolean vis = ancestorsVisible && w.is_visible() && w.isPaintable() && w.getAbsAlpha() > 0;
        if (w instanceof OPS && vis) {
            Container parent = null;
            // Parent is needed; filled by caller through stack. Handled in walkChildren.
        }
        if (w instanceof Container) {
            Container c = (Container) w;
            WidgetModel[] kids = c.getChildren();
            if (kids != null) {
                for (int i = 0; i < kids.length; i++) {
                    WidgetModel k = kids[i];
                    if (k == null || k == view || k == clockView) continue;
                    boolean kv = vis && k.is_visible() && k.isPaintable() && k.getAbsAlpha() > 0;
                    if (k instanceof OPS && kv) {
                        OpsInfo oi = new OpsInfo();
                        oi.parent = c;
                        oi.ops = (OPS) k;
                        oi.depth = depth;
                        out.add(oi);
                    }
                    if (k instanceof Container) walk(k, vis, depth + 1, out);
                }
            }
        }
    }

    /** 监听所有 OPS 实例及其祖先容器：OPS 从隐藏变可见、所在 ScreenArea 显示/重建都会发属性事件，不靠轮询。 */
    private static void ensureTreeWatch(Container screen) {
        List<WidgetModel> found = new ArrayList<WidgetModel>();
        collectWatch(screen, new ArrayList<WidgetModel>(), found, 0);
        if (found.size() == watchedNodes.size()) {
            boolean same = true;
            for (int i = 0; i < found.size(); i++) {
                if (found.get(i) != watchedNodes.get(i)) { same = false; break; }
            }
            if (same) return;
        }
        for (int i = 0; i < watchedNodes.size(); i++) {
            try { watchedNodes.get(i).removePropertyChangedListener(TREE_LISTENER); } catch (Throwable ignore) {}
        }
        watchedNodes.clear();
        for (int i = 0; i < found.size(); i++) {
            WidgetModel wm = found.get(i);
            watchedNodes.add(wm);
            try { wm.addPropertyChangedListener(TREE_LISTENER); } catch (Throwable ignore) {}
        }
    }

    private static void collectWatch(WidgetModel w, List<WidgetModel> chain, List<WidgetModel> out, int depth) {
        if (w == null || depth > 40 || w == view || w == clockView) return;
        if (depth == 0 && !out.contains(w)) out.add(w);
        try {
            String wn = w.get_name();
            if (wn != null && (wn.indexOf("ScreenArea") >= 0 || wn.indexOf("OPS") >= 0 || wn.indexOf("CARLIFE") >= 0)) {
                if (!out.contains(w)) out.add(w);
            }
        } catch (Throwable ignore) {}
        if (w instanceof OPS) {
            if (!out.contains(w)) out.add(w);
            for (int i = 0; i < chain.size(); i++) {
                WidgetModel a = chain.get(i);
                if (!out.contains(a)) out.add(a);
            }
        }
        if (!(w instanceof Container)) return;
        WidgetModel[] kids = ((Container) w).getChildren();
        if (kids == null) return;
        chain.add(w);
        for (int i = 0; i < kids.length; i++) {
            WidgetModel k = kids[i];
            if (k != null && k != view) collectWatch(k, chain, out, depth + 1);
        }
        chain.remove(chain.size() - 1);
    }

    private static void mount(Container parent, int lx, int ly, int w, int h) {
        boolean mini = w <= 420;
        int marginX = mini ? 4 : 24;
        int gap = mini ? 4 : 12;
        int cellW = (w - marginX * 2 - gap * 3) / 4;
        int cellH = mini ? 36 : 48;
        int fontSize = mini ? 27 : 36;
        int topY = mini ? 3 : 8;
        int bottomY = h - cellH - (mini ? 27 : 10);
        if (cellW <= 0) cellW = 40;

        ViewParams vp = new ViewParams();
        geometry(vp, lx, ly, w, h);
        vp.backgroundType = 0;
        vp.colorBackground = WidgetParams.DEFAULT_COLOR_BLACK_TRANSPARENT;
        vp.opaque = false;
        vp.covering = false;
        vp.touchForwardingMode = 3; // concurrent: transparent overlay must not steal OPS touches
        View v = new View();
        v.init(vp, "OpsDist.Overlay48", -1);
        v.setUI(new ViewUI());

        TextArea[] ts = new TextArea[8];
        TextArea[] sh = new TextArea[32];
        boolean landscape = w > h && w >= 800;
        int lw = 160, lh = 48, lgap = 80;
        int ltop = (h - (4 * lh + 3 * lgap)) / 2;
        int lxFront = 72, lxRear = w - lw - 256;
        for (int i = 0; i < 8; i++) {
            int col = i % 4;
            int row = i / 4;
            int x;
            int y;
            int cw;
            int ch;
            if (landscape) {
                boolean front = i < 4;
                int slot = front ? 3 - i : 7 - i;
                x = front ? lxFront : lxRear;
                if (slot == 0 || slot == 3) x += front ? 40 : -28; // front corners 12px further toward the car
                if (front && (slot == 1 || slot == 2)) x += 12; // front middle pair 1/4 body toward the car
                y = ltop + slot * (lh + lgap);
                if (!front && slot == 3) y -= 24; // rear bottom corner up half a body
                if (front && slot == 0) y -= 24; // front top corner up half a body
                cw = lw;
                ch = lh;
            } else {
                x = marginX + col * (cellW + gap);
                y = row == 0 ? topY : bottomY;
                if (col == 0) x = 4;
                if (col == 3) x = w - cellW - 4;
                if (row == 1) {
                    if (col == 0 || col == 3) y -= 82; // rear side corners closer to the body
                    else y -= 72; // rear center two move up two rows into the fan area
                } else if (col == 0 || col == 3) {
                    y += 65; // front corner radars: 7px up (1/5 body) in mini
                } else if (mini) {
                    y += 6; // front middle pair: down 18 then up 12 (net +6)
                }
                cw = cellW;
                ch = cellH;
            }
            int boxX = x;
            int boxW = cw;
            if (landscape) {
                boxW = 90;
                boxX = x + cw / 2 + 21 - boxW; // keep units digit fixed at old centered right edge
            } else if (mini) {
                boxW = 64;
                boxX = x + cw / 2 + 16 - boxW;
            }
            TextAreaParams tp = new TextAreaParams();
            geometry(tp, boxX, y, boxW, ch);
            tp.font = new FontAttribs("VWTextCarUI-Bold.ttf", landscape ? 36 : fontSize);
            tp.colorBackground = WidgetParams.DEFAULT_COLOR_BLACK_TRANSPARENT;
            tp.colorForeground = color(0x222222);
            tp.text = "";
            tp.alignmentVertical = 1;
            tp.alignmentHorizontal = 2;
            tp.visualLineCount = 1;
            TextArea ta = new TextArea();
            ta.init(tp, "OpsDist.Cell" + i, -1);
            ta.setUI(new TextAreaUI());
            ta.set_text("");
            ts[i] = ta;
            int[][] offs = {{-2, 0}, {2, 0}, {0, -2}, {0, 2}};
            for (int d = 0; d < 4; d++) {
                TextAreaParams sp = new TextAreaParams();
                geometry(sp, boxX + offs[d][0], y + offs[d][1], boxW, ch);
                sp.font = new FontAttribs("VWTextCarUI-Bold.ttf", landscape ? 36 : fontSize);
                sp.colorBackground = WidgetParams.DEFAULT_COLOR_BLACK_TRANSPARENT;
                sp.colorForeground = color(0x101010);
                sp.text = "";
                sp.alignmentVertical = 1;
                sp.alignmentHorizontal = 2;
                sp.visualLineCount = 1;
                TextArea st = new TextArea();
                st.init(sp, "OpsDist.Shadow" + i + "_" + d, -1);
                st.setUI(new TextAreaUI());
                st.set_text("");
                sh[i * 4 + d] = st;
            }
        }
        WidgetModel[] kids = new WidgetModel[40];
        for (int k = 0; k < 32; k++) kids[k] = sh[k];
        for (int k = 0; k < 8; k++) kids[32 + k] = ts[k];
        v.setChildren(kids);

        WidgetModel[] old = parent.getChildren();
        WidgetModel[] next = new WidgetModel[old.length + 1];
        System.arraycopy(old, 0, next, 0, old.length);
        next[old.length] = v;
        parent.setChildren(next);
        v.init();
        v.activate();
        v.invalidate();
        parent.invalidate();
        v.repaint();

        view = v;
        cells = ts;
        shadowCells = sh;
        for (int i = 0; i < 8; i++) lastFg[i] = -1;
        mountedParent = parent;
        mountedOps = null;
        mountedX = lx; mountedY = ly; mountedW = w; mountedH = h;
    }

    /** 左侧常驻区时间：挂在 ScreenAreaMainBar 内，按 ScreenAreaParking 显隐同步显示/隐藏。 */
    private static void ensureClock(Container screen, boolean show) {
        Container mainBar = findRootChild(screen, "ScreenAreaMainBar");
        Container parking = findRootChild(screen, "ScreenAreaParking");
        if (mainBar == null || parking == null) {
            detachClock();
            return;
        }
        int sw = mainBar.get_width();
        int sh = mainBar.get_height();
        if (sw < 120 || sw > 320) sw = 195;
        if (sh < 300) sh = 700;
        if (clockView == null || clockParent != mainBar || clockW != sw || clockH != sh || !attachedClock()) {
            detachClock();
            log("CLOCK mount mainBar abs=" + mainBar.getAbsX() + "," + mainBar.getAbsY()
                    + " wh=" + sw + "x" + sh + "\n");
            mountClock(mainBar, 0, 0, sw, sh);
        }
        if (clockView != null && clockView.is_visible() != show) {
            clockView.set_visible(show);
            try { clockView.invalidate(); clockView.repaint(); } catch (Throwable ignore) {}
            if (clockParent != null) try { clockParent.invalidate(); clockParent.repaint(); } catch (Throwable ignore) {}
        }
    }

    private static boolean isParkingVisible(Container screen) {
        Container parking = findRootChild(screen, "ScreenAreaParking");
        return parking != null && parking.is_visible() && parking.isPaintable() && parking.getAbsAlpha() > 0
                && ((ScreenAreaModel) parking).is_viewAttached();
    }

    private static Container findRootChild(Container screen, String name) {
        WidgetModel[] kids = screen.getChildren();
        if (kids == null) return null;
        for (int i = 0; i < kids.length; i++) {
            WidgetModel k = kids[i];
            if (k instanceof Container && name.equals(k.get_name())) return (Container) k;
        }
        return null;
    }

    private static void mountClock(Container host, int ox, int oy, int sw, int sh) {
        ViewParams vp = new ViewParams();
        geometry(vp, ox, oy, sw, sh);
        vp.backgroundType = 0;
        vp.colorBackground = WidgetParams.DEFAULT_COLOR_BLACK_TRANSPARENT;
        vp.opaque = false;
        vp.covering = false;
        vp.touchForwardingMode = 3;
        View v = new View();
        v.init(vp, "OpsDist.Clock", -1);
        v.setUI(new ViewUI());

        TextAreaParams tp = new TextAreaParams();
        geometry(tp, 0, 116, sw, 60);
        tp.font = new FontAttribs("VWTextCarUI-Bold.ttf", 36);
        tp.colorBackground = WidgetParams.DEFAULT_COLOR_BLACK_TRANSPARENT;
        tp.colorForeground = color(0x222222);
        tp.text = "";
        tp.alignmentVertical = 1;
        tp.alignmentHorizontal = 1;
        tp.visualLineCount = 1;
        TextArea ta = new TextArea();
        ta.init(tp, "OpsDist.ClockText", -1);
        ta.setUI(new TextAreaUI());
        ta.set_text("");
        v.setChildren(new WidgetModel[]{ta});

        WidgetModel[] old = host.getChildren();
        WidgetModel[] next = new WidgetModel[old.length + 1];
        System.arraycopy(old, 0, next, 0, old.length);
        next[old.length] = v;
        host.setChildren(next);
        v.init();
        v.activate();
        v.invalidate();
        host.invalidate();
        v.repaint();

        clockView = v;
        clockText = ta;
        clockParent = host;
        clockW = sw;
        clockH = sh;
        clockOffX = ox;
        clockOffY = oy;
        clockStr = "";
    }

    private static void updateClock() {
        if (clockText == null || clockView == null) return;
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm");
        fmt.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        String t = fmt.format(new Date());
        int fg = Color.getDayNightMode() == Color.DayNightMode.DAY ? 0x222222 : 0xD4D4D4;
        boolean changed = false;
        if (clockFg != fg) {
            clockFg = fg;
            clockText.set_colorForeground(color(fg));
            changed = true;
        }
        if (!t.equals(clockStr)) {
            clockStr = t;
            clockText.set_text(t);
            changed = true;
        }
        if (changed) {
            clockView.invalidate();
            clockView.repaint();
        }
    }

    private static boolean attachedClock() {
        if (clockView == null || clockParent == null || clockParent.getChildren() == null) return false;
        for (WidgetModel m : clockParent.getChildren()) if (m == clockView) return true;
        return false;
    }

    private static void detachClock() {
        View v = clockView;
        Container p = clockParent;
        clockView = null;
        clockText = null;
        clockParent = null;
        clockW = 0;
        clockH = 0;
        clockOffX = 0;
        clockOffY = 0;
        clockStr = "";
        clockFg = -1;
        if (v == null) return;
        try {
            if (v.is_activated()) {
                v.repaint();
                v.deActivate();
            }
        } catch (Throwable ignore) {}
        if (p != null && p.getChildren() != null) {
            WidgetModel[] old = p.getChildren();
            List<WidgetModel> keep = new ArrayList<WidgetModel>();
            for (WidgetModel m : old) if (m != v) keep.add(m);
            if (keep.size() != old.length) {
                p.setChildren(keep.toArray(new WidgetModel[keep.size()]));
                try { p.repaint(); } catch (Throwable ignore) {}
            }
        }
        try { v.deInit(); } catch (Throwable ignore) {}
    }

    private static void update(int[] vals) {
        if (view == null || cells == null) return;
        boolean changed = false;
        for (int i = 0; i < 8; i++) {
            int v = vals != null && SLOTS[i] < vals.length ? vals[SLOTS[i]] : 0;
            boolean has = v > 0;
            String text = has ? String.valueOf(v) : "";
            int fg = !has ? 0x66CCFF : (v <= 30 ? 0xFF6060 : (v <= 60 ? 0xFFB020 : 0x45E08A));
            if (cells[i] == null) continue;
            if (!text.equals(cells[i].get_text())) { cells[i].set_text(text); changed = true; }
            for (int d = 0; d < 4; d++) {
                TextArea sc = shadowCells != null ? shadowCells[i * 4 + d] : null;
                if (sc != null && !text.equals(sc.get_text())) sc.set_text(text);
            }
            if (has && lastFg[i] != fg) {
                cells[i].set_colorForeground(color(fg));
                lastFg[i] = fg;
                changed = true;
            }
        }
        if (changed) {
            view.invalidate();
            view.repaint();
        }
    }

    private static boolean attached() {
        if (view == null || mountedParent == null || mountedParent.getChildren() == null) return false;
        for (WidgetModel m : mountedParent.getChildren()) if (m == view) return true;
        return false;
    }

    private static void detach() {
        if (view == null) return;
        View v = view;
        Container p = mountedParent;
        view = null;
        cells = null;
        shadowCells = null;
        mountedParent = null;
        mountedOps = null;
        try {
            if (v.is_activated()) {
                v.repaint();
                v.deActivate();
            }
        } catch (Throwable ignore) {}
        if (p != null && p.getChildren() != null) {
            WidgetModel[] old = p.getChildren();
            List<WidgetModel> keep = new ArrayList<WidgetModel>();
            for (WidgetModel m : old) if (m != v) keep.add(m);
            if (keep.size() != old.length) {
                p.setChildren(keep.toArray(new WidgetModel[keep.size()]));
                try { p.repaint(); } catch (Throwable ignore) {}
            }
        }
        try { v.deInit(); } catch (Throwable ignore) {}
    }

    private static void geometry(WidgetParams p, int x, int y, int w, int h) {
        p.x = x; p.y = y; p.width = w; p.height = h;
        p.visible = true; p.enabled = true;
        p.availableInVariant = true; p.layoutable = false;
    }

    private static Color color(int rgb) {
        return new Color(new Color4b((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF));
    }

    private static String arr(int[] a) {
        if (a == null) return "null";
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < 8; i++) {
            if (i > 0) b.append(',');
            b.append(SLOTS[i] < a.length ? a[SLOTS[i]] : -1);
        }
        return b.append(']').toString();
    }

    private static Container screen() {
        try {
            Object bc = staticField("de.vw.mib.widgets.internal.ServiceManager", "bundleContext");
            if (bc == null) bc = staticField("de.vw.mib.asl.framework.internal.framework.ServiceManager", "bundleContext");
            if (bc == null) return null;
            Object ref = call(bc, "getServiceReference", "de.vw.mib.desktop.DesktopManager");
            if (ref == null) return null;
            Object dm = call(bc, "getService", ref);
            try {
                Object s = call(dm, "getScreen");
                return s instanceof Container ? (Container) s : null;
            } finally {
                try { call(bc, "ungetService", ref); } catch (Throwable ignore) {}
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static void resolveEd() {
        try {
            Object d = staticField("de.vw.mib.widgets.internal.ServiceManager", "eventDispatcher");
            if (d == null) d = staticField("de.vw.mib.asl.framework.internal.framework.ServiceManager", "eventDispatcher");
            if (d == null) return;
            for (Method m : d.getClass().getMethods()) {
                if (!"invoke".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 1 && pt[0].isAssignableFrom(Runnable.class)) {
                    try { m.setAccessible(true); } catch (Throwable ignore) {}
                    edInvoke = m; ed = d; return;
                }
            }
        } catch (Throwable ignore) {}
    }

    private static Object staticField(String cls, String name) {
        try {
            Class<?> c = Class.forName(cls, true, ClassLoader.getSystemClassLoader());
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object call(Object t, String m, Object... a) {
        if (t == null) return null;
        try {
            for (Method x : t.getClass().getMethods()) {
                if (!x.getName().equals(m) || x.getParameterTypes().length != a.length) continue;
                try { x.setAccessible(true); } catch (Throwable ignore) {}
                return x.invoke(t, a);
            }
        } catch (Throwable ignore) {}
        return null;
    }

    private static synchronized void log(String s) {
        OutputStream o = null;
        try { o = new FileOutputStream(LOG, true); o.write(s.getBytes("UTF-8")); }
        catch (Throwable ignore) {}
        finally { if (o != null) try { o.close(); } catch (Throwable ignore) {} }
    }
}




