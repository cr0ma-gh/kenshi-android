package com.winlator.kenshi;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * Vector icons for the touch overlay, drawn with paths on a 24x24 grid (no bitmaps, sharp at
 * any button size). Style: thick worn-bone strokes with square ends, like Kenshi's rough UI.
 */
public abstract class KenshiIcons {
    public static final String EXIT = "exit", SAVE = "save", LOAD = "load", BAG = "bag", CHAR = "char",
        MAP = "map", TECH = "tech", CRAFT = "craft", BUILD = "build", SQUAD = "squad", LIST = "list",
        WINDOW = "window", MENU = "menu", KEYBOARD = "keyboard", EYE = "eye", EYE_OFF = "eye_off",
        PAUSE = "pause", PLAY1 = "play1", PLAY2 = "play2", PLAY3 = "play3", ZOOM_IN = "zoom_in",
        ZOOM_OUT = "zoom_out", SHIFT = "shift", ROT_LEFT = "rot_left", ROT_RIGHT = "rot_right",
        CURSOR = "cursor", TARGET = "target", RMB = "rmb";

    private static final Path path = new Path();
    private static float ox, oy, s;
    private static Canvas c;
    private static Paint st, fl;

    private static float X(float x) { return ox + x * s; }
    private static float Y(float y) { return oy + y * s; }

    private static void line(float x1, float y1, float x2, float y2) {
        c.drawLine(X(x1), Y(y1), X(x2), Y(y2), st);
    }

    /** Polyline (closed if close is true); points as x,y pairs. */
    private static void poly(boolean close, boolean filled, float... p) {
        path.reset();
        path.moveTo(X(p[0]), Y(p[1]));
        for (int i = 2; i < p.length; i += 2) path.lineTo(X(p[i]), Y(p[i + 1]));
        if (close) path.close();
        c.drawPath(path, filled ? fl : st);
    }

    private static void circle(float cx, float cy, float r, boolean filled) {
        c.drawCircle(X(cx), Y(cy), r * s, filled ? fl : st);
    }

    private static void arc(float l, float t, float r, float b, float start, float sweep) {
        c.drawArc(new RectF(X(l), Y(t), X(r), Y(b)), start, sweep, false, st);
    }

    /**
     * Draws icon into the square of side size centered at (cx, cy). stroke and fill must
     * already have their color; the stroke width is set here.
     */
    public static void draw(Canvas canvas, String icon, float cx, float cy, float size, Paint stroke, Paint fill) {
        c = canvas;
        st = stroke;
        fl = fill;
        s = size / 24f;
        ox = cx - size / 2;
        oy = cy - size / 2;
        Paint.Cap oldCap = st.getStrokeCap();
        Paint.Join oldJoin = st.getStrokeJoin();
        float oldWidth = st.getStrokeWidth();
        st.setStrokeWidth(Math.max(1.5f, 2.1f * s));
        st.setStrokeCap(Paint.Cap.SQUARE);
        st.setStrokeJoin(Paint.Join.MITER);

        switch (icon) {
            case EXIT:
                poly(false, false, 14, 7, 14, 3, 4, 3, 4, 21, 14, 21, 14, 17);
                line(9, 12, 20, 12);
                poly(false, false, 17, 8.5f, 20.5f, 12, 17, 15.5f);
                break;
            case SAVE:
                poly(false, false, 3, 14, 3, 20, 21, 20, 21, 14);
                line(12, 3, 12, 14);
                poly(false, false, 7.5f, 10, 12, 14.5f, 16.5f, 10);
                break;
            case LOAD:
                poly(false, false, 3, 14, 3, 20, 21, 20, 21, 14);
                line(12, 15, 12, 4);
                poly(false, false, 7.5f, 8, 12, 3.5f, 16.5f, 8);
                break;
            case BAG:
                poly(true, false, 5, 9, 19, 9, 20, 21, 4, 21);
                poly(false, false, 9, 9, 9, 5, 15, 5, 15, 9);
                line(4.6f, 14, 19.4f, 14);
                poly(true, true, 10.5f, 12.5f, 13.5f, 12.5f, 13.5f, 16.5f, 10.5f, 16.5f);
                break;
            case CHAR:
                circle(12, 7.5f, 4, false);
                path.reset();
                path.moveTo(X(3.5f), Y(21));
                path.cubicTo(X(4), Y(13.5f), X(20), Y(13.5f), X(20.5f), Y(21));
                c.drawPath(path, st);
                break;
            case MAP:
                poly(true, false, 3, 6, 9, 4, 15, 6, 21, 4, 21, 18, 15, 20, 9, 18, 3, 20);
                line(9, 4, 9, 18);
                line(15, 6, 15, 20);
                break;
            case TECH:
                poly(false, false, 10, 3, 10, 9.5f, 4.5f, 20.5f, 19.5f, 20.5f, 14, 9.5f, 14, 3);
                line(8.5f, 3, 15.5f, 3);
                poly(true, true, 7, 15.5f, 17, 15.5f, 19.2f, 20, 4.8f, 20);
                break;
            case CRAFT:
                line(4, 20.5f, 13.5f, 11);
                poly(true, true, 20.0f, 12.5f, 16.5f, 16.0f, 8.0f, 7.5f, 11.5f, 4.0f);
                break;
            case BUILD:
                poly(false, false, 2.5f, 11.5f, 12, 3, 21.5f, 11.5f);
                poly(false, false, 5, 9.5f, 5, 21, 19, 21, 19, 9.5f);
                poly(false, false, 10, 21, 10, 15, 14, 15, 14, 21);
                break;
            case SQUAD:
                circle(6.5f, 10, 2.5f, false);
                circle(17.5f, 10, 2.5f, false);
                circle(12, 7, 3, true);
                arc(1.5f, 14, 11.5f, 24, 200, 140);
                arc(12.5f, 14, 22.5f, 24, 200, 140);
                path.reset();
                path.moveTo(X(5.5f), Y(21));
                path.cubicTo(X(6), Y(11.5f), X(18), Y(11.5f), X(18.5f), Y(21));
                path.close();
                c.drawPath(path, fl);
                break;
            case LIST:
                for (int i = 0; i < 3; i++) {
                    float y = 6 + i * 6;
                    poly(true, true, 3, y - 1.5f, 6, y - 1.5f, 6, y + 1.5f, 3, y + 1.5f);
                    line(9, y, 21, y);
                }
                break;
            case WINDOW:
                poly(true, false, 3, 4, 21, 4, 21, 20, 3, 20);
                line(3, 8.5f, 21, 8.5f);
                poly(true, true, 5, 11, 10, 11, 10, 18, 5, 18);
                break;
            case MENU:
                line(4, 6, 20, 6);
                line(4, 12, 20, 12);
                line(4, 18, 20, 18);
                break;
            case KEYBOARD:
                poly(true, false, 2, 6, 22, 6, 22, 18, 2, 18);
                for (int i = 0; i < 5; i++) {
                    circle(5 + i * 3.5f, 10, 0.9f, true);
                    if (i < 4) circle(6.75f + i * 3.5f, 13, 0.9f, true);
                }
                line(8, 15.5f, 16, 15.5f);
                break;
            case EYE:
            case EYE_OFF:
                path.reset();
                path.moveTo(X(2), Y(12));
                path.quadTo(X(12), Y(2), X(22), Y(12));
                path.quadTo(X(12), Y(22), X(2), Y(12));
                path.close();
                c.drawPath(path, st);
                circle(12, 12, 3.2f, true);
                if (icon.equals(EYE_OFF)) line(4, 20, 20, 4);
                break;
            case PAUSE:
                poly(true, true, 6, 4, 10, 4, 10, 20, 6, 20);
                poly(true, true, 14, 4, 18, 4, 18, 20, 14, 20);
                break;
            case PLAY1:
                poly(true, true, 7, 4, 19, 12, 7, 20);
                break;
            case PLAY2:
                poly(true, true, 2, 5, 12, 12, 2, 19);
                poly(true, true, 12, 5, 22, 12, 12, 19);
                break;
            case PLAY3:
                poly(true, true, 0, 6, 8, 12, 0, 18);
                poly(true, true, 8, 6, 16, 12, 8, 18);
                poly(true, true, 16, 6, 24, 12, 16, 18);
                break;
            case ZOOM_IN:
            case ZOOM_OUT:
                circle(10, 10, 6.5f, false);
                line(15, 15, 21, 21);
                line(7, 10, 13, 10);
                if (icon.equals(ZOOM_IN)) line(10, 7, 10, 13);
                break;
            case SHIFT:
                poly(true, false, 12, 3, 21, 12, 16, 12, 16, 20, 8, 20, 8, 12, 3, 12);
                break;
            case ROT_LEFT:
                // counter-clockwise: arrowhead at the open end, on the left, pointing down
                arc(4, 4, 20, 20, 200, 290);
                poly(true, true, 1.2f, 7.8f, 7.8f, 7.8f, 4.5f, 12.8f);
                break;
            case ROT_RIGHT:
                arc(4, 4, 20, 20, 340, -290);
                poly(true, true, 16.2f, 7.8f, 22.8f, 7.8f, 19.5f, 12.8f);
                break;
            case CURSOR:
                poly(true, true, 5, 2.5f, 5, 19, 9.5f, 15, 12.5f, 21.5f, 15, 20.5f, 12, 14, 18, 14);
                break;
            case RMB:
                // mouse with the right button filled
                c.drawRoundRect(new RectF(X(5.5f), Y(2.5f), X(18.5f), Y(21.5f)), 6 * s, 6 * s, st);
                line(5.5f, 10, 18.5f, 10);
                line(12, 2.5f, 12, 10);
                poly(true, true, 13.2f, 3.8f, 15, 3.8f, 17.2f, 6, 17.2f, 8.8f, 13.2f, 8.8f);
                break;
            case TARGET:
                circle(12, 12, 7, false);
                circle(12, 12, 1.6f, true);
                line(12, 1.5f, 12, 7);
                line(12, 17, 12, 22.5f);
                line(1.5f, 12, 7, 12);
                line(17, 12, 22.5f, 12);
                break;
        }

        st.setStrokeWidth(oldWidth);
        st.setStrokeCap(oldCap);
        st.setStrokeJoin(oldJoin);
        c = null;
    }
}
