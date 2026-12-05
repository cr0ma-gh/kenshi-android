package com.winlator.kenshi;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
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
 *  - Mode "ORD": tap = right click, drag = rotate camera (orbit).
 *  - Button "TASTO DX": the next tap on the game is a right click (one shot, tap it again to cancel).
 *  - Two fingers: the gesture is recognised once and kept until the fingers lift:
 *    pinch = zoom (mouse wheel), drag together = rotate camera (orbit).
 * Orbit = middle-button drag, sent as relative motion from the centre of the screen with a
 * sensitivity setting; when the pointer gets near the screen edge it is re-centred (button
 * released/pressed again) so the rotation never stops and never jumps.
 * Left joystick = W/A/S/D camera pan. Buttons send Kenshi's default key bindings.
 */
public class KenshiTouchOverlay extends View {
    public interface Listener {
        void onOpenMenu();
        void onShowKeyboard();
    }

    private enum Action { KEY, STICKY, WHEEL_UP, WHEEL_DOWN, MODE, HIDE, MENU, KEYBOARD, RIGHT_CLICK }

    private static class Btn {
        final String label;
        final Action action;
        final XKeycode key;
        String icon;
        String caption;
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

    // two finger gesture: decided once (zoom or orbit), then kept until the fingers lift
    private enum TwoFinger { UNDECIDED, ZOOM, ORBIT }
    private int secondPointer = -1;
    private TwoFinger twoFinger = TwoFinger.UNDECIDED;
    private float startPinchDist, lastPinchDist;
    private float startMidX, startMidY;
    private float pinchAccum;

    // camera orbit (middle-button drag with relative motion)
    private boolean orbiting = false;
    private float orbitLastX, orbitLastY;
    private float orbitAccX, orbitAccY;
    private float cameraSensitivity = 1.0f;
    private boolean invertOrbitY = false;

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
    // "TASTO DX": armed = the next tap on the game is a right click
    private Btn rightClickBtn;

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

    /** Camera rotation speed, 1 = finger movement equals mouse movement. */
    public void setCameraSensitivity(float sensitivity) {
        cameraSensitivity = Math.max(0.2f, Math.min(4.0f, sensitivity));
    }

    public void setInvertOrbitY(boolean invert) {
        invertOrbitY = invert;
    }

    private boolean inputBlocked = false;

    /** While blocked, touches are swallowed and nothing reaches the game (Kenshi start-up). */
    public void setInputBlocked(boolean blocked) {
        if (blocked) releaseAll();
        inputBlocked = blocked;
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

    private Btn add(String label, Action action, XKeycode key) {
        Btn b = new Btn(label, action, key);
        buttons.add(b);
        return b;
    }

    private Btn add(String label, String icon, String caption, Action action, XKeycode key) {
        Btn b = add(label, action, key);
        b.icon = icon;
        b.caption = caption;
        return b;
    }

    private void createButtons() {
        // top bar (Kenshi default bindings)
        add("ESC", KenshiIcons.EXIT, "ESC", Action.KEY, XKeycode.KEY_ESC);
        add("SALVA", KenshiIcons.SAVE, "SALVA", Action.KEY, XKeycode.KEY_F5);
        add("CARICA", KenshiIcons.LOAD, "CARICA", Action.KEY, XKeycode.KEY_F9);
        add("INV", KenshiIcons.BAG, "INVENT.", Action.KEY, XKeycode.KEY_I);
        add("PERS", KenshiIcons.CHAR, "PERSON.", Action.KEY, XKeycode.KEY_C);
        add("MAPPA", KenshiIcons.MAP, "MAPPA", Action.KEY, XKeycode.KEY_M);
        add("TECH", KenshiIcons.TECH, "RICERCA", Action.KEY, XKeycode.KEY_T);
        add("CRAFT", KenshiIcons.CRAFT, "CRAFT", Action.KEY, XKeycode.KEY_Y);
        add("COSTR", KenshiIcons.BUILD, "COSTRUISCI", Action.KEY, XKeycode.KEY_B);
        add("TUTTI", KenshiIcons.SQUAD, "TUTTI", Action.KEY, XKeycode.KEY_GRAVE);
        add("TAB", KenshiIcons.LIST, "TAB", Action.KEY, XKeycode.KEY_TAB);
        add("UI", KenshiIcons.WINDOW, "UI", Action.KEY, XKeycode.KEY_F7);
        add("☰", KenshiIcons.MENU, null, Action.MENU, null).visibleWhenHidden = true;
        add("⌨", KenshiIcons.KEYBOARD, null, Action.KEYBOARD, null);
        add("◱", KenshiIcons.EYE_OFF, null, Action.HIDE, null).visibleWhenHidden = true;

        // squad members
        for (int i = 1; i <= 5; i++) add(String.valueOf(i), Action.KEY, XKeycode.valueOf("KEY_" + i));

        // camera rotation above joystick
        add("⟲ Q", KenshiIcons.ROT_LEFT, "Q", Action.KEY, XKeycode.KEY_Q);
        add("E ⟳", KenshiIcons.ROT_RIGHT, "E", Action.KEY, XKeycode.KEY_E);

        // right cluster
        add("PAUSA", KenshiIcons.PAUSE, "PAUSA", Action.KEY, XKeycode.KEY_SPACE);
        add("▶", KenshiIcons.PLAY1, null, Action.KEY, XKeycode.KEY_F2);
        add("▶▶", KenshiIcons.PLAY2, null, Action.KEY, XKeycode.KEY_F3);
        add("▶▶▶", KenshiIcons.PLAY3, null, Action.KEY, XKeycode.KEY_F4);
        add("ZOOM+", KenshiIcons.ZOOM_IN, null, Action.WHEEL_UP, null);
        add("ZOOM−", KenshiIcons.ZOOM_OUT, null, Action.WHEEL_DOWN, null);
        add("SHIFT", KenshiIcons.SHIFT, "SHIFT", Action.STICKY, XKeycode.KEY_SHIFT_L);
        add("CTRL", Action.STICKY, XKeycode.KEY_CTRL_L);
        add("ALT", Action.KEY, XKeycode.KEY_ALT_L);
        modeBtn = add("SEL", KenshiIcons.CURSOR, "SELEZ.", Action.MODE, null);
        rightClickBtn = add("DX", KenshiIcons.RMB, "TASTO DX", Action.RIGHT_CLICK, null);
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
        float bh = u * 0.95f;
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
        find("DX").rect.set(c1, r1, c2 + cw, r1 + ch);
        find("▶").rect.set(c1, r2, c1 + cw * 0.66f, r2 + ch);
        find("▶▶").rect.set(c1 + cw * 0.66f + gap, r2, c2 + cw * 0.33f, r2 + ch);
        find("▶▶▶").rect.set(c2 + cw * 0.33f + gap, r2, c2 + cw, r2 + ch);
    }

    // ---- drawing -------------------------------------------------------------------------

    // Kenshi-like palette: dark leather/rust panels, worn bone lines, rust-orange highlight
    private static final int PANEL = Color.rgb(34, 27, 20);
    private static final int BONE = Color.rgb(222, 206, 172);
    private static final int RUST = Color.rgb(184, 98, 40);
    private final Path shape = new Path();
    private final Typeface captionFont = Typeface.create("sans-serif-condensed", Typeface.BOLD);

    private static int withAlpha(int color, int a) {
        return Color.argb(Math.max(0, Math.min(255, a)), Color.red(color), Color.green(color), Color.blue(color));
    }

    /** Rectangle with cut corners (chamfers). */
    private void chamfer(RectF r, float cut) {
        cut = Math.min(cut, Math.min(r.width(), r.height()) / 3);
        shape.reset();
        shape.moveTo(r.left + cut, r.top);
        shape.lineTo(r.right - cut, r.top);
        shape.lineTo(r.right, r.top + cut);
        shape.lineTo(r.right, r.bottom - cut);
        shape.lineTo(r.right - cut, r.bottom);
        shape.lineTo(r.left + cut, r.bottom);
        shape.lineTo(r.left, r.bottom - cut);
        shape.lineTo(r.left, r.top + cut);
        shape.close();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (inputBlocked) {
            float oldSize = text.getTextSize();
            Paint.Align oldAlign = text.getTextAlign();
            int oldColor = text.getColor();
            text.setTextSize(13 * density);
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(withAlpha(BONE, 200));
            canvas.drawText("Avvio in corso · i comandi si attivano al menu", getWidth() / 2f, getHeight() - 18 * density, text);
            text.setTextSize(oldSize);
            text.setTextAlign(oldAlign);
            text.setColor(oldColor);
            return;
        }
        float cut = 7 * density * scale;
        float inset = 2.5f * density * scale;
        RectF inner = new RectF();

        for (Btn b : buttons) {
            if (overlayHidden && !b.visibleWhenHidden) continue;
            boolean active = b.pressed || b.latched || (b.action == Action.MODE && orderMode);
            RectF r = b.rect;

            // panel + double border (outer bone line, faint inner line)
            chamfer(r, cut);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(active ? withAlpha(RUST, alpha) : withAlpha(PANEL, (int)(alpha * 0.8f)));
            canvas.drawPath(shape, fill);
            stroke.setStrokeWidth(1.6f * density);
            stroke.setColor(withAlpha(BONE, alpha));
            canvas.drawPath(shape, stroke);
            inner.set(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset);
            chamfer(inner, cut - inset * 0.6f);
            stroke.setStrokeWidth(0.8f * density);
            stroke.setColor(withAlpha(BONE, (int)(alpha * 0.35f)));
            canvas.drawPath(shape, stroke);

            int fg = active ? withAlpha(Color.rgb(250, 240, 220), Math.min(255, alpha + 90)) : withAlpha(BONE, Math.min(255, alpha + 90));
            String icon = b.icon;
            String caption = b.caption;
            if (b.action == Action.MODE) {
                icon = orderMode ? KenshiIcons.TARGET : KenshiIcons.CURSOR;
                caption = orderMode ? "ORDINI" : "SELEZ.";
            }
            if (b.action == Action.HIDE && overlayHidden) icon = KenshiIcons.EYE;

            if (icon != null) {
                float captionSize = 8.5f * density * scale;
                boolean withCaption = caption != null && r.height() > 30 * density * scale;
                float iconSize = Math.min(r.width(), r.height()) * (withCaption ? 0.5f : 0.62f);
                float iconCY = withCaption ? r.top + r.height() * 0.4f : r.centerY();
                stroke.setColor(fg);
                fill.setColor(fg);
                KenshiIcons.draw(canvas, icon, r.centerX(), iconCY, iconSize, stroke, fill);
                if (withCaption) {
                    text.setTypeface(captionFont);
                    text.setTextSize(captionSize);
                    text.setLetterSpacing(0.06f);
                    text.setColor(fg);
                    float maxW = r.width() - 2 * inset;
                    while (text.measureText(caption) > maxW && text.getTextSize() > 5 * density) text.setTextSize(text.getTextSize() - 0.5f * density);
                    canvas.drawText(caption, r.centerX(), r.bottom - inset - 3 * density * scale, text);
                }
            }
            else {
                text.setTypeface(captionFont);
                text.setLetterSpacing(0.04f);
                text.setTextSize(14 * density * scale);
                text.setColor(fg);
                canvas.drawText(b.label, r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2, text);
            }
        }

        if (!overlayHidden) drawStick(canvas);
    }

    private void drawStick(Canvas canvas) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(withAlpha(PANEL, (int)(alpha * 0.55f)));
        canvas.drawCircle(stickCX, stickCY, stickR, fill);
        stroke.setStrokeWidth(1.6f * density);
        stroke.setColor(withAlpha(BONE, alpha));
        canvas.drawCircle(stickCX, stickCY, stickR, stroke);
        stroke.setStrokeWidth(0.8f * density);
        stroke.setColor(withAlpha(BONE, (int)(alpha * 0.35f)));
        canvas.drawCircle(stickCX, stickCY, stickR * 0.9f, stroke);

        // direction notches (W/A/S/D), lit while the key is held
        float t = stickR * 0.11f, d = stickR * 0.72f;
        boolean[] on = {keyW, keyD, keyS, keyA};
        for (int i = 0; i < 4; i++) {
            double a = Math.toRadians(-90 + i * 90);
            float px = stickCX + (float)Math.cos(a) * d, py = stickCY + (float)Math.sin(a) * d;
            float tx = (float)Math.cos(a), ty = (float)Math.sin(a);
            shape.reset();
            shape.moveTo(px + tx * t * 1.4f, py + ty * t * 1.4f);
            shape.lineTo(px - ty * t * 1.3f - tx * t * 0.6f, py + tx * t * 1.3f - ty * t * 0.6f);
            shape.lineTo(px + ty * t * 1.3f - tx * t * 0.6f, py - tx * t * 1.3f - ty * t * 0.6f);
            shape.close();
            fill.setColor(on[i] ? withAlpha(RUST, Math.min(255, alpha + 60)) : withAlpha(BONE, (int)(alpha * 0.8f)));
            canvas.drawPath(shape, fill);
        }

        // knob: rust disc with a bone ring
        float kr = stickR * 0.4f;
        fill.setColor(withAlpha(RUST, alpha));
        canvas.drawCircle(knobX, knobY, kr, fill);
        stroke.setStrokeWidth(1.6f * density);
        stroke.setColor(withAlpha(BONE, alpha));
        canvas.drawCircle(knobX, knobY, kr, stroke);
        canvas.drawCircle(knobX, knobY, kr * 0.45f, stroke);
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
        if (inputBlocked) return true;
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
            case RIGHT_CLICK:
                b.latched = !b.latched;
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
        if (!orderMode && !rightClickBtn.latched) handler.postDelayed(longPressRunnable, LONG_PRESS_MS);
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
            float mx = (x + x2) / 2, my = (y + y2) / 2;

            if (twoFinger == TwoFinger.UNDECIDED) {
                float pinch = Math.abs(dist - startPinchDist);
                float pan = (float)Math.hypot(mx - startMidX, my - startMidY);
                if (pinch > 22 * density && pinch > pan) {
                    twoFinger = TwoFinger.ZOOM;
                    lastPinchDist = dist;
                    pinchAccum = 0;
                }
                else if (pan > 14 * density) {
                    twoFinger = TwoFinger.ORBIT;
                    beginOrbit(mx, my);
                }
                return;
            }
            if (twoFinger == TwoFinger.ZOOM) {
                pinchAccum += dist - lastPinchDist;
                lastPinchDist = dist;
                float step = 26 * density;
                while (pinchAccum > step) { wheel(true); pinchAccum -= step; }
                while (pinchAccum < -step) { wheel(false); pinchAccum += step; }
            }
            else updateOrbit(mx, my);
            return;
        }

        if (longPressFired) return;
        float slop = 12 * density;
        if (!dragging && Math.hypot(x - downX, y - downY) > slop) {
            dragging = true;
            handler.removeCallbacks(longPressRunnable);
            if (orderMode) {
                beginOrbit(x, y);
            }
            else {
                dragButton = Pointer.Button.BUTTON_LEFT;
                xServer.injectPointerButtonPress(dragButton);
            }
        }
        if (orbiting) updateOrbit(x, y);
        else movePointer(x, y);
    }

    // ---- camera orbit ----------------------------------------------------------------------

    private void beginOrbit(float touchX, float touchY) {
        if (orbiting) return;
        orbiting = true;
        orbitLastX = touchX;
        orbitLastY = touchY;
        orbitAccX = orbitAccY = 0;
        recenterPointer();
        xServer.injectPointerButtonPress(Pointer.Button.BUTTON_MIDDLE);
    }

    private void recenterPointer() {
        xServer.injectPointerMove(xServer.screenInfo.width / 2, xServer.screenInfo.height / 2);
    }

    private void updateOrbit(float touchX, float touchY) {
        if (!orbiting) return;
        // finger pixels -> game pixels, times the sensitivity
        float k = cameraSensitivity * xServer.screenInfo.width / Math.max(1, getWidth()) * 1.3f;
        orbitAccX += (touchX - orbitLastX) * k;
        orbitAccY += (touchY - orbitLastY) * k * (invertOrbitY ? -1 : 1);
        orbitLastX = touchX;
        orbitLastY = touchY;
        int dx = (int)orbitAccX, dy = (int)orbitAccY;
        if (dx == 0 && dy == 0) return;
        orbitAccX -= dx;
        orbitAccY -= dy;

        // relative to where the pointer is now (the game may warp it), so no jumps
        int sw = xServer.screenInfo.width, sh = xServer.screenInfo.height;
        int px = xServer.pointer.getX() + dx, py = xServer.pointer.getY() + dy;
        int marginX = sw / 8, marginY = sh / 8;
        if (px < marginX || px > sw - marginX || py < marginY || py > sh - marginY) {
            // near the edge: re-grab from the centre so the rotation can continue
            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_MIDDLE);
            recenterPointer();
            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_MIDDLE);
            px = sw / 2 + dx;
            py = sh / 2 + dy;
        }
        xServer.injectPointerMove(px, py);
    }

    private void endOrbit() {
        if (!orbiting) return;
        orbiting = false;
        xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_MIDDLE);
    }

    private void endGameTouch(float x, float y) {
        handler.removeCallbacks(longPressRunnable);
        if (orbiting) {
            endOrbit();
        }
        else if (dragButton != null) {
            movePointer(x, y);
            xServer.injectPointerButtonRelease(dragButton);
            dragButton = null;
        }
        else if (!longPressFired) {
            boolean right = orderMode || rightClickBtn.latched;
            if (rightClickBtn.latched) {
                rightClickBtn.latched = false;
                invalidate();
            }
            click(right ? Pointer.Button.BUTTON_RIGHT : Pointer.Button.BUTTON_LEFT);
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
        endOrbit();
        secondPointer = pid;
        twoFinger = TwoFinger.UNDECIDED;
        int i = event.findPointerIndex(gamePointer), j = event.findPointerIndex(pid);
        if (i >= 0 && j >= 0) {
            float x1 = event.getX(i), y1 = event.getY(i), x2 = event.getX(j), y2 = event.getY(j);
            startPinchDist = lastPinchDist = (float)Math.hypot(x2 - x1, y2 - y1);
            startMidX = (x1 + x2) / 2;
            startMidY = (y1 + y2) / 2;
        }
        pinchAccum = 0;
        dragging = true; // no click on release
    }

    private void endTwoFinger() {
        endOrbit();
        secondPointer = -1;
        twoFinger = TwoFinger.UNDECIDED;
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
