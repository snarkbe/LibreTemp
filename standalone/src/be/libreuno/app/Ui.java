package be.libreuno.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

import java.util.List;
import java.util.Locale;

/** Colours, fonts and the two custom views, styled after the original BeUno app. */
final class Ui {
    // Palette taken from the original app's compiled XAML (BeUno.dll).
    static final int AMBER = 0xFFE09520, AMBER_LIGHT = 0xFFFFBE58, BACKGROUND = 0xFFEEF2F5, DARK = 0xFF242424,
            TEXT = 0xFF3C3C3C, GREY = 0xFF95989D, BORDER = 0xFFCFD6DD,
            VERY_LOW = 0xFF306AFF, LOW = 0xFF89C2D9, NORMAL = 0xFFA7C957, HIGH = 0xFFFF8FAB, OUT = 0xFFFF3A33;

    static Typeface title, titleSemi, body, bodySemi;

    /**
     * "LIBRE" + amber thermometer + "TEMP": thin grey letters around an amber mark, in the spirit
     * of the original BeUno logo (whose artwork is not shipped).
     */
    static Bitmap wordmark(Context c) {
        int grey = 0xFFE6E6E6, amber = AMBER;
        float cap = 100;  // px; the ImageView scales the bitmap
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(Typeface.create("sans-serif-thin", Typeface.NORMAL));
        tp.setColor(grey);
        Rect r = new Rect();
        tp.setTextSize(100);
        tp.getTextBounds("E", 0, 1, r);
        tp.setTextSize(100f * cap / r.height());
        tp.setLetterSpacing(0.38f);

        // Like the BeUno paper clip, the thermometer overshoots the letters a little; its stroke
        // is the letters' stem width and it sits one letter gap from "E" and from "T".
        float over = cap * 0.12f, capTop = over + 1, base = capTop + cap;
        int H = (int) Math.ceil(base + over + 1);
        Bitmap libre = ink(tp, "LIBRE", H, base), temp = ink(tp, "TEMP", H, base);
        float stroke = Math.max(1.5f, ink(tp, "I", H, base).getWidth());
        float gap = ink(tp, "RE", H, base).getWidth() - ink(tp, "R", H, base).getWidth()
                - ink(tp, "E", H, base).getWidth();  // the logo's own letter gap
        float rb = cap * 0.22f, rt = cap * 0.1f, x0 = libre.getWidth() + gap;
        float cx = x0 + rb + stroke / 2;
        Bitmap out = Bitmap.createBitmap((int) Math.ceil(cx + rb + stroke / 2 + gap) + temp.getWidth(), H,
                Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        cv.drawBitmap(libre, 0, 0, null);
        cv.drawBitmap(temp, out.getWidth() - temp.getWidth(), 0, null);

        float tubeTop = capTop - over + stroke / 2, cy = base + over - stroke / 2 - rb;
        double theta = Math.asin(rt / rb);
        float join = cy - (float) (rb * Math.cos(theta)), deg = (float) Math.toDegrees(theta);
        Path t = new Path();
        t.moveTo(cx - rt, join);
        t.lineTo(cx - rt, tubeTop + rt);
        t.arcTo(new RectF(cx - rt, tubeTop, cx + rt, tubeTop + 2 * rt), 180, 180);
        t.lineTo(cx + rt, join);
        t.arcTo(new RectF(cx - rb, cy - rb, cx + rb, cy + rb), -90 + deg, 360 - 2 * deg);
        t.close();
        Paint ip = new Paint(Paint.ANTI_ALIAS_FLAG);
        ip.setColor(amber);
        ip.setStyle(Paint.Style.STROKE);
        ip.setStrokeWidth(stroke);
        cv.drawPath(t, ip);
        ip.setStrokeWidth(stroke * 1.6f);  // mercury column, up to mid-height
        ip.setStrokeCap(Paint.Cap.ROUND);
        cv.drawLine(cx, cy, cx, capTop + cap * 0.45f, ip);
        ip.setStyle(Paint.Style.FILL);
        cv.drawCircle(cx, cy, rb - stroke * 2.2f, ip);
        return out;
    }

    /** {@code s} drawn on baseline {@code base}, cropped to its ink horizontally. */
    private static Bitmap ink(Paint p, String s, int h, float base) {
        int pad = (int) p.getTextSize();
        Bitmap b = Bitmap.createBitmap((int) Math.ceil(p.measureText(s)) + 2 * pad, h, Bitmap.Config.ARGB_8888);
        new Canvas(b).drawText(s, pad, base, p);
        int w = b.getWidth(), left = w, right = -1;
        int[] col = new int[h];
        for (int x = 0; x < w; x++) {
            b.getPixels(col, 0, 1, x, 0, 1, h);
            for (int a : col) if (Color.alpha(a) > 60) { left = Math.min(left, x); right = x; break; }
        }
        return Bitmap.createBitmap(b, left, 0, right - left + 1, h);
    }

    static void loadFonts(Context c) {
        title = font(c, "Montserrat-Bold", Typeface.DEFAULT_BOLD);
        titleSemi = font(c, "Montserrat-SemiBold", Typeface.DEFAULT_BOLD);
        body = font(c, "SourceSansPro-Regular", Typeface.DEFAULT);
        bodySemi = font(c, "SourceSansPro-SemiBold", Typeface.DEFAULT_BOLD);
    }

    /** Asset font, copied to a file first (works on every Android version), system font as fallback. */
    private static Typeface font(Context c, String name, Typeface fallback) {
        java.io.File f = new java.io.File(c.getCacheDir(), name + ".ttf");
        try {
            if (!f.exists()) {
                try (java.io.InputStream in = c.getAssets().open(name + ".ttf") /* root of assets: aapt2 on Windows writes backslashes in sub-folders */;
                     java.io.OutputStream out = new java.io.FileOutputStream(f)) {
                    byte[] buf = new byte[16384];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                }
            }
            return Typeface.createFromFile(f);
        } catch (Exception e) {
            android.util.Log.w("LibreTemp", "font " + name, e);
            f.delete();
            return fallback;
        }
    }

    // Temperatures are stored, compared, synced and exported in °C; the unit only changes the display.
    static boolean fahrenheit;

    static String unit() { return fahrenheit ? "°F" : "°C"; }

    /** Temperature in °C to the displayed unit. */
    static double toUnit(double celsius) { return fahrenheit ? celsius * 1.8 + 32 : celsius; }

    /** Temperature difference (offset) in °C to the displayed unit, and back: no +32 here. */
    static double deltaToUnit(double celsius) { return fahrenheit ? celsius * 1.8 : celsius; }

    static double deltaFromUnit(double delta) { return fahrenheit ? delta / 1.8 : delta; }

    /** Temperature in °C as text in the displayed unit, e.g. "36.8 °C" or "98.2 °F". */
    static String format(double celsius, int decimals) {
        return String.format(Locale.getDefault(), "%." + decimals + "f %s", toUnit(celsius), unit());
    }

    // Thresholds (°C) from TemperatureReadingViewModel.GetTemperatureStatusCode.
    static int label(double t) {
        if (t < 35.0) return R.string.very_low;
        if (t < 36.5) return R.string.low;
        if (t < 37.8) return R.string.normal;
        if (t < 42.5) return R.string.high;
        return R.string.out_of_range;
    }

    static int color(double t) {
        if (t < 35.0) return VERY_LOW;
        if (t < 36.5) return LOW;
        if (t < 37.8) return NORMAL;
        if (t < 42.5) return HIGH;
        return OUT;
    }

    static GradientDrawable rounded(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private Ui() {}

    /** Round gauge: animated radar while waiting, coloured ring and value after a reading. */
    static final class Gauge extends View {
        static final int IDLE = 0, READING = 1, VALUE = 2, ERROR = 3;

        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), arc = new Paint(Paint.ANTI_ALIAS_FLAG),
                pulse = new Paint(Paint.ANTI_ALIAS_FLAG), big = new Paint(Paint.ANTI_ALIAS_FLAG),
                unit = new Paint(Paint.ANTI_ALIAS_FLAG), small = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final float density;
        private int state = IDLE;
        private double value;
        private final long start = System.currentTimeMillis();

        Gauge(Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(14 * density);
            ring.setColor(BACKGROUND);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeWidth(14 * density);
            arc.setStrokeCap(Paint.Cap.ROUND);
            pulse.setStyle(Paint.Style.STROKE);
            pulse.setStrokeWidth(3 * density);
            big.setTypeface(title);
            big.setColor(DARK);
            big.setTextAlign(Paint.Align.CENTER);
            unit.setTypeface(titleSemi);
            unit.setColor(GREY);
            small.setTypeface(bodySemi);
            small.setColor(GREY);
            small.setTextAlign(Paint.Align.CENTER);
        }

        void setState(int s) { state = s; invalidate(); }

        void setValue(double v) { value = v; state = VALUE; invalidate(); }

        @Override
        protected void onMeasure(int w, int h) {
            int width = MeasureSpec.getSize(w);
            int size = Math.min(width, Math.round(280 * density));
            setMeasuredDimension(width, size);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - 12 * density;
            box.set(cx - r, cy - r, cx + r, cy + r);
            c.drawCircle(cx, cy, r, ring);

            if (state == IDLE || state == READING) {
                // Radar: three rings expanding from the centre, like the app's Lottie "Radar" animation.
                float t = ((System.currentTimeMillis() - start) % 2400) / 2400f;
                for (int i = 0; i < 3; i++) {
                    float p = (t + i / 3f) % 1f;
                    pulse.setColor(state == READING ? AMBER : AMBER_LIGHT);
                    pulse.setAlpha((int) (255 * (1 - p)));
                    c.drawCircle(cx, cy, r * 0.2f + r * 0.75f * p, pulse);
                }
                pulse.setStyle(Paint.Style.FILL);
                pulse.setColor(AMBER);
                pulse.setAlpha(255);
                c.drawCircle(cx, cy, 10 * density, pulse);
                pulse.setStyle(Paint.Style.STROKE);
                postInvalidateOnAnimation();
                return;
            }

            int col = state == ERROR ? OUT : color(value);
            arc.setColor(col);
            float frac = state == ERROR ? 1f : (float) Math.max(0.04, Math.min(1, (value - 34.0) / (42.0 - 34.0)));
            c.drawArc(box, 135, 270 * frac, false, arc);

            if (state == ERROR) {
                big.setTextSize(64 * density);
                c.drawText("!", cx, cy + 22 * density, big);
                return;
            }
            String num = String.format(Locale.getDefault(), "%.1f", toUnit(value));
            big.setTextSize(68 * density);
            unit.setTextSize(24 * density);
            float numW = big.measureText(num), unitW = unit.measureText(unit());
            float maxW = 1.64f * r;
            if (numW + unitW > maxW) { // "100.4" is one digit longer than "38.0"
                float scale = maxW / (numW + unitW);
                big.setTextSize(68 * density * scale);
                unit.setTextSize(24 * density * scale);
                numW = big.measureText(num);
                unitW = unit.measureText(unit());
            }
            float x = cx - (numW + unitW) / 2f;
            big.setTextAlign(Paint.Align.LEFT);
            c.drawText(num, x, cy + 22 * density, big);
            c.drawText(unit(), x + numW + 4 * density, cy - 14 * density, unit);
            big.setTextAlign(Paint.Align.CENTER);
            small.setTextSize(15 * density);
            c.drawText(getContext().getString(R.string.temperature), cx, cy + 52 * density, small);
        }
    }

    /** Line chart of the latest readings (oldest left). */
    static final class Chart extends View {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
                dot = new Paint(Paint.ANTI_ALIAS_FLAG), grid = new Paint(Paint.ANTI_ALIAS_FLAG),
                text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private double[] values = new double[0]; // °C

        Chart(Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(3 * density);
            line.setStrokeJoin(Paint.Join.ROUND);
            line.setColor(AMBER);
            grid.setColor(BACKGROUND);
            grid.setStrokeWidth(density);
            text.setTypeface(body);
            text.setColor(GREY);
            text.setTextSize(12 * density);
        }

        void setValues(List<Double> v) {
            values = new double[v.size()];
            for (int i = 0; i < values.length; i++) values[i] = v.get(i);
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), Math.round(150 * density));
        }

        @Override
        protected void onDraw(Canvas c) {
            if (values.length < 2) return;
            double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
            for (double celsius : values) { min = Math.min(min, toUnit(celsius)); max = Math.max(max, toUnit(celsius)); }
            min = Math.floor((min - 0.2) * 2) / 2; max = Math.ceil((max + 0.2) * 2) / 2;
            float left = 34 * density, top = 10 * density, right = getWidth() - 8 * density,
                    bottom = getHeight() - 10 * density;
            for (int i = 0; i <= 2; i++) {
                float y = top + (bottom - top) * i / 2f;
                c.drawLine(left, y, right, y, grid);
                c.drawText(String.format(Locale.getDefault(), "%.1f", max - (max - min) * i / 2), 0, y + 4 * density, text);
            }
            Path p = new Path(), area = new Path();
            for (int i = 0; i < values.length; i++) {
                float x = left + (right - left) * i / (values.length - 1);
                float y = (float) (bottom - (toUnit(values[i]) - min) / (max - min) * (bottom - top));
                if (i == 0) { p.moveTo(x, y); area.moveTo(x, bottom); }
                p.lineTo(x, y);
                area.lineTo(x, y);
            }
            area.lineTo(right, bottom);
            area.close();
            fill.setShader(new LinearGradient(0, top, 0, bottom, 0x55FFBE58, 0x00FFBE58, Shader.TileMode.CLAMP));
            c.drawPath(area, fill);
            c.drawPath(p, line);
            for (int i = 0; i < values.length; i++) {
                float x = left + (right - left) * i / (values.length - 1);
                float y = (float) (bottom - (toUnit(values[i]) - min) / (max - min) * (bottom - top));
                dot.setColor(Color.WHITE);
                c.drawCircle(x, y, 4.5f * density, dot);
                dot.setColor(color(values[i]));
                c.drawCircle(x, y, 3f * density, dot);
            }
        }
    }
}
