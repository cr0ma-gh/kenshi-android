package com.winlator.kenshi;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.winlator.renderer.ViewTransformation;
import com.winlator.xserver.Pointer;
import com.winlator.xserver.XKeycode;
import com.winlator.xserver.XServer;

import java.util.ArrayList;

/**
 * Touch overlay designed for Kenshi (RTS-like controls), drawn in a single View for speed.
 *
 * Game area gestures:
 *  - Mode "SEL" (default): tap = left click (select), drag = left drag (box select),
 *    long press = right click (move / attack / interact).
 *  - Mode "ORD": tap = right click, drag = middle-button drag (rotate camera).
 *  - Two fingers: pinch = zoom (mouse wheel), drag = rotate camera (middle-button drag).
 * Left joystick = W/A/S/D camera pan. Buttons send Kenshi's default key bindings.
 */
public class KenshiTouchOverlay extends View {
    public interface Listener {
        void onOpenMenu();
        void onShowKeyboard();
    }

    private enum Action { KEY, STICKY, WHEEL_UP, WHEEL_DOWN, MODE, HIDE, MENU, KEYBOARD }

    private static class Btn {
        final String label;
        final Action action;
        final XKeycode key;
        final RectF rect = new RectF();
        boolean pressed = false;
        boolean latched = false;
        int pointerId = -1;
        boolean visibleWhenHidden = false;

        Btn(String label, Action action, XKeycode key) {
            this.label = label;
            this.action = action;
            this.key = key;
        }
    }

    private static final long LONG_PRESS_MS = 420;
    private static final long WHEEL_REPEAT_MS = 90;

    private final XServer xServer;
    private final ArrayList<Btn> buttons = new ArrayList<>();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ViewTransformation viewTransformation = new ViewTransformation();
    private final float density;
    private float scale = 1.0f;
    private int alpha = 140;
    private boolean overlayHidden = false;
    private boolean orderMode = false;
    private Listener listener;

    // joystick
    private final RectF stickArea = new RectF();
    private float stickCX, stickCY, stickR, knobX, knobY;
    private int stickPointer = -1;
    private boolean keyW, keyA, keyS, keyD;

    // game area pointer state
    private int gamePointer = -1;
    private float downX, downY;
    private long downTime;
    private boolean dragging = false;
    private boolean longPressFired = false;
    private Pointer.Button dragButton = null;
    private final Runnable longPressRunnable = this::onLongPress;

    // two finger gesture
    private int secondPointer = -1;
    private float lastPinchDist;
    private float pinchAccum;
    private boolean middleDown = false;

    private Btn wheelRepeatBtn;
    private final Runnable wheelRepeat = new Runnable() {
        @Override
        public void run() {
            if (wheelRepeatBtn != null && wheelRepeatBtn.pressed) {
                wheel(wheelRepeatBtn.action == Action.WHEEL_UP);
                handler.postDelayed(this, WHEEL_REPEAT_MS);
            }
        }
    };

    private Btn modeBtn;

    public KenshiTouchOverlay(Context context, XServer xServer) {
        super(context);
        this.xServer = xServer;
        density = context.getResources().getDisplayMetrics().density;
        setFocusable(false);
        stroke.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        createButtons();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setButtonScale(float scale) {
        this.scale = Math.max(0.6f, Math.min(1.6f, scale));
        requestLayout();
        layoutButtons(getWidth(), getHeight());
        invalidate();
    }

    public void setOpacity(float opacity) {
        alpha = (int)(Math.max(0.1f, Math.min(1.0f, opacity)) * 255);
        invalidate();
    }

    public boolean isOverlayHidden() {
        return overlayHidden;
    }

    public void setOverlayHidden(boolean hidden) {
        releaseAll();
        overlayHidden = hidden;
        invalidate();
    }

    private void add(String label, Action action, XKeycode key) {
        buttons.add(new Btn(label, action, key));
    }

    private void createButtons() {
        // top bar (Kenshi default bindings)
        add("ESC", Action.KEY, XKeycode.KEY_ESC);
        add("SALVA", Action.KEY, XKeycode.KEY_F5);
        add("CARICA", Action.KEY, XKeycode.KEY_F9);
        add("INV", Action.KEY, XKeycode.KEY_I);
        add("PERS", Action.KEY, XKeycode.KEY_C);
        add("MAPPA", Action.KEY, XKeycode.KEY_M);
        add("TECH", Action.KEY, XKeycode.KEY_T);
        add("CRAFT", Action.KEY, XKeycode.KEY_Y);
        add("COSTR", Action.KEY, XKeycode.KEY_B);
        add("TUTTI", Action.KEY, XKeycode.KEY_GRAVE);
        add("TAB", Action.KEY, XKeycode.KEY_TAB);
        add("UI", Action.KEY, XKeycode.KEY_F7);
        Btn menu = new Btn("☰", Action.MENU, null); menu.visibleWhenHidden = true; buttons.add(menu);
        add("⌨", Action.KEYBOARD, null);
        Btn hide = new Btn("◱", Action.HIDE, null); hide.visibleWhenHidden = true; buttons.add(hide);

        // squad members
        add("1", Action.KEY, XKeycode.KEY_1);
        add("2", Action.KEY, XKeycode.KEY_2);
        add("3", Action.KEY, XKeycode.KEY_3);
        add("4", Action.KEY, XKeycode.KEY_4);
        add("5", Action.KEY, XKeycode.KEY_5);

        // camera rotation above joystick
        add("⟲ Q", Action.KEY, XKeycode.KEY_Q);
        add("E ⟳", Action.KEY, XKeycode.KEY_E);

        // right cluster
        add("PAUSA", Action.KEY, XKeycode.KEY_SPACE);
        add("▶", Action.KEY, XKeycode.KEY_F2);
        add("▶▶", Action.KEY, XKeycode.KEY_F3);
        add("▶▶▶", Action.KEY, XKeycode.KEY_F4);
        add("ZOOM+", Action.WHEEL_UP, null);
        add("ZOOM−", Action.WHEEL_DOWN, null);
        add("SHIFT", Action.STICKY, XKeycode.KEY_SHIFT_L);
        add("CTRL", Action.STICKY, XKeycode.KEY_CTRL_L);
        add("ALT", Action.KEY, XKeycode.KEY_ALT_L);
        modeBtn = new Btn("SEL", Action.MODE, null);
        buttons.add(modeBtn);
    }

    private Btn find(String label) {
        for (Btn b : buttons) if (b.label.equals(label)) return b;
        return null;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        layoutButtons(w, h);
    }

    private void layoutButtons(int w, int h) {
        if (w <= 0 || h <= 0) return;
        float u = 40 * density * scale;      // base unit
        float gap = 5 * density * scale;
        float top = gap;

        // top bar: from the left
        String[] topBar = {"ESC", "SALVA", "CARICA", "INV", "PERS", "MAPPA", "TECH", "CRAFT", "COSTR", "TUTTI", "TAB", "UI"};
        float bw = u * 1.35f;
        float bh = u * 0.8f;
        float x = gap + 4 * density;
        for (String l : topBar) {
            find(l).rect.set(x, top, x + bw, top + bh);
            x += bw + gap;
        }
        // top right: hide, keyboard, menu
        float rx = w - gap - 4 * density;
        find("◱").rect.set(rx - bh, top, rx, top + bh); rx -= bh + gap;
        find("⌨").rect.set(rx - bh, top, rx, top + bh); rx -= bh + gap;
        find("☰").rect.set(rx - bh, top, rx, top + bh);

        // numbers 1..5 on the left edge, vertically centered
        float ny = top + bh + gap * 3;
        for (int i = 1; i <= 5; i++) {
            find(String.valueOf(i)).rect.set(gap + 4 * density, ny, gap + 4 * density + u * 0.85f, ny + u * 0.75f);
            ny += u * 0.75f + gap;
        }

        // joystick bottom-left
        stickR = u * 1.45f;
        stickCX = gap * 3 + stickR + u * 1.0f;
        stickCY = h - gap * 3 - stickR;
        stickArea.set(stickCX - stickR * 1.25f, stickCY - stickR * 1.25f, stickCX + stickR * 1.25f, stickCY + stickR * 1.25f);
        knobX = stickCX; knobY = stickCY;

        float qy = stickCY - stickR * 1.25f - gap - u * 0.8f;
        find("⟲ Q").rect.set(stickCX - stickR, qy, stickCX - gap / 2, qy + u * 0.8f);
        find("E ⟳").rect.set(stickCX + gap / 2, qy, stickCX + stickR, qy + u * 0.8f);

        // right cluster (bottom-right), grid of 3 columns
        float cw = u * 1.45f, ch = u * 0.95f;
        float right = w - gap * 3;
        float bottom = h - gap * 3;
        float c3 = right - cw, c2 = c3 - gap - cw, c1 = c2 - gap - cw;
        float r4 = bottom - ch, r3 = r4 - gap - ch, r2 = r3 - gap - ch, r1 = r2 - gap - ch;

        find("PAUSA").rect.set(c1, r4, c2 + cw, r4 + ch);
        find("SEL").rect.set(c3, r4, c3 + cw, r4 + ch);
        find("ZOOM+").rect.set(c3, r3, c3 + cw, r3 + ch);
        find("ZOOM−").rect.set(c3, r2, c3 + cw, r2 + ch);
        find("SHIFT").rect.set(c1, r3, c1 + cw, r3 + ch);
        find("CTRL").rect.set(c2, r3, c2 + cw, r3 + ch);
        find("ALT").rect.set(c3, r1, c3 + cw, r1 + ch);
        find("▶").rect.set(c1, r2, c1 + cw * 0.66f, r2 + ch);
        find("▶▶").rect.set(c1 + cw * 0.66f + gap, r2, c2 + cw * 0.33f, r2 + ch);
        find("▶▶▶").rect.set(c2 + cw * 0.33f + gap, r2, c2 + cw, r2 + ch);
    }

    // ---- drawing -------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        text.setTextSize(13 * density * scale);
        stroke.setStrokeWidth(1.5f * density);
        float radius = 8 * density * scale;

        for (Btn b : buttons) {
            if (overlayHidden && !b.visibleWhenHidden) continue;
            boolean active = b.pressed || b.latched || (b.action == Action.MODE && orderMode);
            fill.setColor(active ? Color.argb(alpha, 230, 160, 60) : Color.argb((int)(alpha * 0.55f), 20, 20, 20));
            stroke.setColor(Color.argb(alpha, 230, 220, 200));
            canvas.drawRoundRect(b.rect, radius, radius, fill);
            canvas.drawRoundRect(b.rect, radius, radius, stroke);
            text.setColor(Color.argb(Math.min(255, alpha + 80), 255, 255, 255));
            String label = b.action == Action.MODE ? (orderMode ? "ORD" : "SEL") : b.label;
            if (overlayHidden && b.action == Action.HIDE) label = "◳";
            canvas.drawText(label, b.rect.centerX(), b.rect.centerY() - (text.descent() + text.ascent()) / 2, text);
        }

        if (!overlayHidden) {
            fill.setColor(Color.argb((int)(alpha * 0.35f), 20, 20, 20));
            canvas.drawCircle(stickCX, stickCY, stickR, fill);
            stroke.setColor(Color.argb(alpha, 230, 220, 200));
            canvas.drawCircle(stickCX, stickCY, stickR, stroke);
            fill.setColor(Color.argb(alpha, 230, 160, 60));
            canvas.drawCircle(knobX, knobY, stickR * 0.42f, fill);
            text.setColor(Color.argb(Math.min(255, alpha + 60), 255, 255, 255));
            text.setTextSize(11 * density * scale);
            canvas.drawText("W", stickCX, stickCY - stickR * 0.7f, text);
            canvas.drawText("S", stickCX, stickCY + stickR * 0.82f, text);
            canvas.drawText("A", stickCX - stickR * 0.78f, stickCY + 4 * density, text);
            canvas.drawText("D", stickCX + stickR * 0.78f, stickCY + 4 * density, text);
        }
    }

    // ---- input ---------------------------------------------------------------------------

    private Btn hitButton(float x, float y) {
        for (Btn b : buttons) {
            if (overlayHidden && !b.visibleWhenHidden) continue;
            if (b.rect.contains(x, y)) return b;
        }
        return null;
    }

    private Btn buttonForPointer(int pointerId) {
        for (Btn b : buttons) if (b.pointerId == pointerId) return b;
        return null;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        int pid = event.getPointerId(index);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = event.getX(index), y = event.getY(index);
                Btn b = hitButton(x, y);
                if (b != null) {
                    pressButton(b, pid);
                    return true;
                }
                if (overlayHidden) {
                    // let the standard touchpad below handle the touches
                    return action != MotionEvent.ACTION_DOWN;
                }
                if (stickPointer == -1 && stickArea.contains(x, y)) {
                    stickPointer = pid;
                    updateStick(x, y);
                    return true;
                }
                if (gamePointer == -1) {
                    startGameTouch(pid, x, y);
                }
                else if (secondPointer == -1) {
                    startTwoFinger(event, pid);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                for (int i = 0; i < event.getPointerCount(); i++) {
                    int id = event.getPointerId(i);
                    float x = event.getX(i), y = event.getY(i);
                    if (id == stickPointer) updateStick(x, y);
                }
                if (gamePointer != -1) moveGameTouch(event);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                Btn b = buttonForPointer(pid);
                if (b != null) releaseButton(b);
                if (pid == stickPointer) {
                    stickPointer = -1;
                    knobX = stickCX; knobY = stickCY;
                    setWASD(false, false, false, false);
                    invalidate();
                }
                if (pid == secondPointer || (pid == gamePointer && secondPointer != -1)) {
                    endTwoFinger();
                    if (pid == gamePointer) gamePointer = -1;
                }
                else if (pid == gamePointer) {
                    endGameTouch(event.getX(index), event.getY(index));
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                return true;
        }
        return true;
    }

    private void haptic() {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    private void pressButton(Btn b, int pid) {
        b.pointerId = pid;
        b.pressed = true;
        haptic();
        switch (b.action) {
            case KEY:
                xServer.injectKeyPress(b.key);
                break;
            case STICKY:
                b.latched = !b.latched;
                if (b.latched) xServer.injectKeyPress(b.key); else xServer.injectKeyRelease(b.key);
                break;
            case WHEEL_UP:
            case WHEEL_DOWN:
                wheelRepeatBtn = b;
                wheel(b.action == Action.WHEEL_UP);
                handler.postDelayed(wheelRepeat, WHEEL_REPEAT_MS * 3);
                break;
            case MODE:
                orderMode = !orderMode;
                break;
            case HIDE:
                setOverlayHidden(!overlayHidden);
                break;
            case MENU:
                if (listener != null) listener.onOpenMenu();
                break;
            case KEYBOARD:
                if (listener != null) listener.onShowKeyboard();
                break;
        }
        invalidate();
    }

    private void releaseButton(Btn b) {
        if (b.action == Action.KEY) xServer.injectKeyRelease(b.key);
        if (b == wheelRepeatBtn) {
            handler.removeCallbacks(wheelRepeat);
            wheelRepeatBtn = null;
        }
        b.pressed = false;
        b.pointerId = -1;
        invalidate();
    }

    private void wheel(boolean up) {
        Pointer.Button button = up ? Pointer.Button.BUTTON_SCROLL_UP : Pointer.Button.BUTTON_SCROLL_DOWN;
        xServer.injectPointerButtonPress(button);
        xServer.injectPointerButtonRelease(button);
    }

    private void updateStick(float x, float y) {
        float dx = x - stickCX, dy = y - stickCY;
        float len = (float)Math.hypot(dx, dy);
        float max = stickR * 0.75f;
        if (len > max) { dx = dx / len * max; dy = dy / len * max; }
        knobX = stickCX + dx; knobY = stickCY + dy;
        float dead = stickR * 0.22f;
        if (len < dead) {
            setWASD(false, false, false, false);
        }
        else {
            double angle = Math.toDegrees(Math.atan2(-dy, dx)); // 0 = right, 90 = up
            if (angle < 0) angle += 360;
            boolean right = angle < 67.5 || angle > 292.5;
            boolean up = angle > 22.5 && angle < 157.5;
            boolean left = angle > 112.5 && angle < 247.5;
            boolean down = angle > 202.5 && angle < 337.5;
            setWASD(up, left, down, right);
        }
        invalidate();
    }

    private void setWASD(boolean w, boolean a, boolean s, boolean d) {
        if (w != keyW) { keyW = w; key(XKeycode.KEY_W, w); }
        if (a != keyA) { keyA = a; key(XKeycode.KEY_A, a); }
        if (s != keyS) { keyS = s; key(XKeycode.KEY_S, s); }
        if (d != keyD) { keyD = d; key(XKeycode.KEY_D, d); }
    }

    private void key(XKeycode keycode, boolean down) {
        if (down) xServer.injectKeyPress(keycode); else xServer.injectKeyRelease(keycode);
    }

    // ---- game area: mouse emulation -------------------------------------------------------

    private int[] toScreen(float x, float y) {
        int sw = xServer.screenInfo.width, sh = xServer.screenInfo.height;
        if (xServer.getRenderer() != null && xServer.getRenderer().isFullscreen()) {
            return new int[]{(int)(x * sw / getWidth()), (int)(y * sh / getHeight())};
        }
        viewTransformation.update(getWidth(), getHeight(), sw, sh);
        int sx = (int)((x - viewTransformation.viewOffsetX) / viewTransformation.aspect);
        int sy = (int)((y - viewTransformation.viewOffsetY) / viewTransformation.aspect);
        return new int[]{Math.max(0, Math.min(sw - 1, sx)), Math.max(0, Math.min(sh - 1, sy))};
    }

    private void movePointer(float x, float y) {
        int[] p = toScreen(x, y);
        xServer.injectPointerMove(p[0], p[1]);
    }

    private void startGameTouch(int pid, float x, float y) {
        gamePointer = pid;
        downX = x; downY = y;
        downTime = System.currentTimeMillis();
        dragging = false;
        longPressFired = false;
        dragButton = null;
        movePointer(x, y);
        if (!orderMode) handler.postDelayed(longPressRunnable, LONG_PRESS_MS);
    }

    private void onLongPress() {
        if (gamePointer == -1 || dragging || secondPointer != -1) return;
        longPressFired = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        click(Pointer.Button.BUTTON_RIGHT);
    }

    private void click(Pointer.Button button) {
        xServer.injectPointerButtonPress(button);
        handler.postDelayed(() -> xServer.injectPointerButtonRelease(button), 30);
    }

    private void moveGameTouch(MotionEvent event) {
        int i = event.findPointerIndex(gamePointer);
        if (i < 0) return;
        float x = event.getX(i), y = event.getY(i);

        if (secondPointer != -1) {
            int j = event.findPointerIndex(secondPointer);
            if (j < 0) return;
            float x2 = event.getX(j), y2 = event.getY(j);
            float dist = (float)Math.hypot(x2 - x, y2 - y);
            float diff = dist - lastPinchDist;
            lastPinchDist = dist;
            pinchAccum += diff;
            float step = 28 * density;
            while (pinchAccum > step) { wheel(true); pinchAccum -= step; }
            while (pinchAccum < -step) { wheel(false); pinchAccum += step; }
            if (Math.abs(diff) < 4 * density) {
                // midpoint drag rotates the camera (middle mouse drag)
                float mx = (x + x2) / 2, my = (y + y2) / 2;
                if (!middleDown) {
                    xServer.injectPointerButtonPress(Pointer.Button.BUTTON_MIDDLE);
                    middleDown = true;
                }
                movePointer(mx, my);
            }
            return;
        }

        if (longPressFired) return;
        float slop = 12 * density;
        if (!dragging && Math.hypot(x - downX, y - downY) > slop) {
            dragging = true;
            handler.removeCallbacks(longPressRunnable);
            dragButton = orderMode ? Pointer.Button.BUTTON_MIDDLE : Pointer.Button.BUTTON_LEFT;
            xServer.injectPointerButtonPress(dragButton);
        }
        movePointer(x, y);
    }

    private void endGameTouch(float x, float y) {
        handler.removeCallbacks(longPressRunnable);
        if (dragButton != null) {
            movePointer(x, y);
            xServer.injectPointerButtonRelease(dragButton);
            dragButton = null;
        }
        else if (!longPressFired) {
            click(orderMode ? Pointer.Button.BUTTON_RIGHT : Pointer.Button.BUTTON_LEFT);
        }
        gamePointer = -1;
        dragging = false;
        longPressFired = false;
    }

    private void startTwoFinger(MotionEvent event, int pid) {
        handler.removeCallbacks(longPressRunnable);
        if (dragButton != null) {
            xServer.injectPointerButtonRelease(dragButton);
            dragButton = null;
        }
        secondPointer = pid;
        int i = event.findPointerIndex(gamePointer), j = event.findPointerIndex(pid);
        if (i >= 0 && j >= 0) {
            lastPinchDist = (float)Math.hypot(event.getX(j) - event.getX(i), event.getY(j) - event.getY(i));
        }
        pinchAccum = 0;
        dragging = true; // no click on release
    }

    private void endTwoFinger() {
        if (middleDown) {
            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_MIDDLE);
            middleDown = false;
        }
        secondPointer = -1;
    }

    public void releaseAll() {
        handler.removeCallbacks(longPressRunnable);
        handler.removeCallbacks(wheelRepeat);
        for (Btn b : buttons) {
            if (b.pressed && b.action == Action.KEY) xServer.injectKeyRelease(b.key);
            b.pressed = false;
            b.pointerId = -1;
        }
        setWASD(false, false, false, false);
        if (dragButton != null) { xServer.injectPointerButtonRelease(dragButton); dragButton = null; }
        endTwoFinger();
        stickPointer = -1;
        gamePointer = -1;
        knobX = stickCX; knobY = stickCY;
        invalidate();
    }
}
