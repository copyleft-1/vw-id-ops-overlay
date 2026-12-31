package opsdist46;

import de.vw.mib.graphics.Color;
import de.vw.mib.graphics.Color4b;
import de.vw.mib.graphics.Graphics3D;
import de.vw.mib.graphics.Rectangle;
import de.vw.mib.graphics.drawable.DrawableException;
import de.vw.mib.graphics.drawable.image.ImageDrawable;
import de.vw.mib.graphics.image.BufferImage;
import de.vw.mib.graphics.image.ImageFormat;
import de.vw.mib.widgets.models.ContainerModel;
import de.vw.mib.widgets.models.ViewModel;
import de.vw.mib.graphics.font.FontAttribs;
import de.vw.mib.widgets.Container;
import de.vw.mib.widgets.OPS;
import de.vw.mib.widgets.TextArea;
import de.vw.mib.widgets.View;
import de.vw.mib.widgets.models.WidgetModel;
import de.vw.mib.widgets.params.TextAreaParams;
import de.vw.mib.widgets.params.ViewParams;
import de.vw.mib.widgets.params.WidgetParams;
import de.vw.mib.widgets.ui.TextAreaUI;
import de.vw.mib.widgets.ui.ViewUI;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.OutputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Transparent overlay that shows the 8 front/rear PDC distances (cm) on top of
 * the visible OPSMini/OPS widget. Data source: de.vw.mib.widgets.OPS#get_sensorsSegmentValues().
 * Slots: front 0,1,8,9; rear 6,7,14,15.
 */
public final class OpsOverlayAgent46 {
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
    private static String lastLog = "";
    private static final int[] lastFg = {-1, -1, -1, -1, -1, -1, -1, -1};
    private static final int[] cellX = new int[8];
    private static final int[] cellY = new int[8];
    private static final int PILL_W = 44, PILL_H = 34;

    public static void agentmain(String args, Instrumentation inst) {
        if (!STARTED.compareAndSet(false, true)) return;
        try {
            for (Thread th : Thread.getAllStackTraces().keySet()) {
                if (th == null || th == Thread.currentThread()) continue;
                String nm = th.getName();
                if (nm != null && nm.startsWith("opsdist-")) {
                    try { th.stop(); } catch (Throwable ignore) {}
                }
            }
        } catch (Throwable ignore) {}
        Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "opsdist-46");
        t.setDaemon(true);
        t.start();
    }

    private static void loop() {
        try {
            resolveEd();
            int n = 0;
            while (n++ < 200000) {
                final String[] out = new String[1];
                if (ed != null && edInvoke != null) {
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
                }
                String s = out[0] == null ? "NOUI" : out[0];
                if (!s.equals(lastLog)) {
                    lastLog = s;
                    log("---- " + new SimpleDateFormat("HH:mm:ss.SSS").format(new Date()) + "\n" + s + "\n");
                }
                Thread.sleep(250L);
            }
        } catch (Throwable t) {
            log("LOOPERR " + t + "\n");
        }
    }

    private static String tick() {
        Container screen = screen();
        if (screen == null) {
            detach();
            return "screen=null";
        }
        removeOldOverlays(screen);
        OpsInfo info = findOps(screen);
        if (info == null) {
            detach();
            return "ops=none";
        }
        int[] vals = info.ops.get_sensorsSegmentValues();
        int w = info.ops.get_width();
        int h = info.ops.get_height();
        int lx = info.ops.getAbsX() - info.parent.getAbsX();
        int ly = info.ops.getAbsY() - info.parent.getAbsY();

        if (view == null || mountedParent != info.parent || mountedOps != info.ops
                || mountedX != lx || mountedY != ly || mountedW != w || mountedH != h || !attached()) {
            detach();
            mount(info.parent, lx, ly, w, h);
        }
        update(vals);
        return "OPS " + info.ops.get_name() + " parent=" + info.parent.get_name()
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
            if (k != view) {
                String nm = k.get_name();
                if (nm != null && nm.startsWith("OpsDist.Overlay")) { changed = true; continue; }
            }
            keep.add(k);
            if (k != view && k instanceof Container) removeOldOverlays((Container) k);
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
        if (w == view) return;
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
                    if (k == null || k == view) continue;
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
        v.init(vp, "OpsDist.Overlay46", -1);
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
            cellX[i] = x + cw / 2;
            cellY[i] = y + ch / 2;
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
            tp.text = "--";
            tp.alignmentVertical = 1;
            tp.alignmentHorizontal = 2;
            tp.visualLineCount = 1;
            TextArea ta = new TextArea();
            ta.init(tp, "OpsDist.Cell" + i, -1);
            ta.setUI(new TextAreaUI());
            ta.set_text("--");
            ts[i] = ta;
            int[][] offs = {{-2, 0}, {2, 0}, {0, -2}, {0, 2}};
            for (int d = 0; d < 4; d++) {
                TextAreaParams sp = new TextAreaParams();
                geometry(sp, boxX + offs[d][0], y + offs[d][1], boxW, ch);
                sp.font = new FontAttribs("VWTextCarUI-Bold.ttf", landscape ? 36 : fontSize);
                sp.colorBackground = WidgetParams.DEFAULT_COLOR_BLACK_TRANSPARENT;
                sp.colorForeground = color(0x101010);
                sp.text = "--";
                sp.alignmentVertical = 1;
                sp.alignmentHorizontal = 2;
                sp.visualLineCount = 1;
                TextArea st = new TextArea();
                st.init(sp, "OpsDist.Shadow" + i + "_" + d, -1);
                st.setUI(new TextAreaUI());
                st.set_text("--");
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

    private static void update(int[] vals) {
        if (view == null || cells == null) return;
        boolean changed = false;
        for (int i = 0; i < 8; i++) {
            int v = vals != null && SLOTS[i] < vals.length ? vals[SLOTS[i]] : 0;
            String text = v > 0 ? String.valueOf(v) : "--";
            int fg = v <= 0 ? 0x66CCFF : (v <= 30 ? 0xFF6060 : (v <= 60 ? 0xFFB020 : 0x45E08A));
            if (cells[i] == null) continue;
            if (!text.equals(cells[i].get_text())) { cells[i].set_text(text); changed = true; }
            for (int d = 0; d < 4; d++) {
                TextArea sc = shadowCells != null ? shadowCells[i * 4 + d] : null;
                if (sc != null && !text.equals(sc.get_text())) sc.set_text(text);
            }
            if (lastFg[i] != fg) {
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

    static final class PillUI extends ViewUI {
        private ImageDrawable pill;
        private BufferImage image;

        private static BufferImage makePill() {
            int w = PILL_W, h = PILL_H;
            ByteBuffer bb = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
            float r = 10f;
            float x0 = r, y0 = r, x1 = w - r, y1 = h - r;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    float cov = 0f;
                    for (int sy = 0; sy < 4; sy++) {
                        for (int sx = 0; sx < 4; sx++) {
                            float px = x + (sx + 0.5f) / 4f;
                            float py = y + (sy + 0.5f) / 4f;
                            float dx = Math.max(Math.max(x0 - px, 0f), px - x1);
                            float dy = Math.max(Math.max(y0 - py, 0f), py - y1);
                            float dist = (float) Math.sqrt(dx * dx + dy * dy) - r;
                            // inside rounded rect if px is within [0,w]x[0,h] and corner distance <= r
                            boolean inside;
                            if (px < r || px > w - r) {
                                float cx = px < r ? r : w - r;
                                float cy = py < r ? r : (py > h - r ? h - r : py);
                                inside = (px - cx) * (px - cx) + (py - cy) * (py - cy) <= r * r;
                            } else if (py < r || py > h - r) {
                                float cx = px < r ? r : (px > w - r ? w - r : px);
                                float cy = py < r ? r : h - r;
                                inside = (px - cx) * (px - cx) + (py - cy) * (py - cy) <= r * r;
                            } else inside = true;
                            if (inside) cov += 0.0625f;
                        }
                    }
                    int a = 0, rr = 0, gg = 0, bbv = 0;
                    if (cov > 0f) {
                        float edge = Math.max(Math.abs(x + 0.5f - w / 2f) / (w / 2f), Math.abs(y + 0.5f - h / 2f) / (h / 2f));
                        float border = edge > 0.86f ? 1f : 0f;
                        rr = (int) (16 + border * 90);
                        gg = (int) (20 + border * 110);
                        bbv = (int) (28 + border * 135);
                        a = (int) ((215 + border * 10) * cov);
                    }
                    bb.put((byte) rr).put((byte) gg).put((byte) bbv).put((byte) a);
                }
            }
            bb.flip();
            return new BufferImage(0x4F50534450494C4CL, bb, ImageFormat.COLOR_RGBA8, w, h);
        }

        private void ensurePill(Graphics3D g) throws DrawableException {
            if (pill == null) {
                image = makePill();
                pill = g.getDrawableManager().createImageDrawable();
                pill.setImage(image);
                pill.setSourceWidth(PILL_W);
                pill.setSourceHeight(PILL_H);
                pill.setDestinationWidth(PILL_W);
                pill.setDestinationHeight(PILL_H);
                pill.setColor(Color4b.WHITE);
            }
        }

        protected void paintContent(Graphics3D g, ViewModel vm, ContainerModel cm, Rectangle r1, Rectangle r2, boolean b, float alpha, int flags) {
            try {
                ensurePill(g);
                for (int i = 0; i < 8; i++) {
                    if (cellX[i] == 0 && cellY[i] == 0) continue;
                    pill.setDestinationWidth(PILL_W);
                    pill.setDestinationHeight(PILL_H);
                    pill.setAlpha(alpha);
                    pill.draw(cellX[i] - PILL_W / 2f, cellY[i] - PILL_H / 2f);
                }
            } catch (Throwable ignore) {}
            super.paintContent(g, vm, cm, r1, r2, b, alpha, flags);
        }

        public void deInit() {
            if (pill != null) { try { pill.dispose(); } catch (Throwable ignore) {} pill = null; }
            if (image != null) { try { image.dispose(); } catch (Throwable ignore) {} image = null; }
            super.deInit();
        }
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