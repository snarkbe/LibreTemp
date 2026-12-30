package be.libreuno.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.os.Bundle;
import android.os.Vibrator;
import android.provider.Settings;
import android.text.InputType;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Standalone reader: no account needed. History is kept on the phone (SharedPreferences),
 * exportable as CSV, and optionally uploaded to a self-hosted server ({@link SyncClient}).
 */
public class MainActivity extends Activity implements NfcAdapter.ReaderCallback {

    private static final int MAX_HISTORY = 1000, SHOWN_HISTORY = 100, CHART_POINTS = 30;

    private NfcAdapter nfc;
    private SharedPreferences prefs;
    private Ui.Gauge gauge;
    private TextView status, detail, chartTitle, tagline, syncStatus;
    private SyncClient sync;
    private LinearLayout hint, historyBox;
    private TextView hintText;
    private View chartCard;
    private Ui.Chart chart;
    private TextView unitToggle;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Ui.loadFonts(this);
        nfc = NfcAdapter.getDefaultAdapter(this);
        if (nfc == null) { // nothing works without NFC: say so, then close
            new AlertDialog.Builder(this)
                    .setTitle(R.string.app_name)
                    .setMessage(R.string.no_nfc)
                    .setPositiveButton(R.string.close, (d, w) -> finish())
                    .setCancelable(false)
                    .show();
            return;
        }
        prefs = getSharedPreferences("libreuno", MODE_PRIVATE);
        sync = new SyncClient(prefs);
        Ui.fahrenheit = prefs.getBoolean("fahrenheit", false);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BACKGROUND);

        // Dark header with the LibreTemp wordmark.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER_HORIZONTAL);
        darkHeader(header);
        ImageView logo = new ImageView(this);
        logo.setImageBitmap(Ui.wordmark(this));
        logo.setAdjustViewBounds(true);
        header.addView(logo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26)));
        tagline = text(getString(R.string.tagline), 14, Ui.body, Ui.GREY);
        tagline.setPadding(0, dp(10), 0, 0);
        header.addView(tagline);
        page.addView(header);

        // Main card: gauge + status + hint.
        LinearLayout card = card();
        gauge = new Ui.Gauge(this);
        // °C / °F switch in the empty corner beside the round gauge.
        android.widget.FrameLayout dial = new android.widget.FrameLayout(this);
        dial.addView(gauge);
        unitToggle = chip("", v -> {
            Ui.fahrenheit = !Ui.fahrenheit;
            prefs.edit().putBoolean("fahrenheit", Ui.fahrenheit).apply();
            updateUnitToggle();
            refreshReading();
            refreshHistory();
        });
        unitToggle.setPadding(dp(8), dp(4), dp(8), dp(4));
        updateUnitToggle();
        dial.addView(unitToggle, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END));
        card.addView(dial);
        // Tap the gauge: read again the implant still in the NFC field (Android reports a tag only once).
        gauge.setOnClickListener(v -> {
            Tag tag = lastTag;
            if (tag == null) { Toast.makeText(this, R.string.no_tag, Toast.LENGTH_SHORT).show(); return; }
            new Thread(() -> readWith(() -> {
                try { return ImplantReader.read(tag); } catch (Exception e) { lastTag = null; throw e; }
            }, false)).start();
        });
        // Hold the gauge still for SIMULATION_HOLD_MS: read the virtual implant (full NFC protocol, emulated chip).
        Runnable simulate = () -> {
            simulationFired = true;
            gauge.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.simulate_title)
                    .setItems(new CharSequence[]{"BeUno", "VivoKey Thermo"}, (d, which) -> {
                        SimulatedImplant implant = which == 0 ? SimulatedImplant.BEUNO : SimulatedImplant.THERMO;
                        new Thread(() -> readWith(implant::read, true)).start();
                    })
                    .show();
        };
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        gauge.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    simulationFired = false;
                    downX = e.getX();
                    downY = e.getY();
                    v.postDelayed(simulate, SIMULATION_HOLD_MS);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (Math.hypot(e.getX() - downX, e.getY() - downY) > slop) v.removeCallbacks(simulate);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(simulate);
                    return simulationFired; // no tap after a simulated reading
            }
            return false;
        });
        status = text("", 16, Ui.bodySemi, Ui.DARK);
        status.setPadding(dp(18), dp(6), dp(18), dp(6));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.gravity = Gravity.CENTER_HORIZONTAL;
        sp.topMargin = dp(4);
        card.addView(status, sp);
        detail = text("", 13, Ui.body, Ui.GREY);
        detail.setPadding(0, dp(10), 0, 0);
        card.addView(detail);

        hint = new LinearLayout(this);
        hint.setGravity(Gravity.CENTER_VERTICAL);
        hint.setPadding(0, dp(16), 0, 0);
        ImageView phone = new ImageView(this);
        phone.setImageResource(R.drawable.phone);
        phone.setAdjustViewBounds(true);
        hint.addView(phone, new LinearLayout.LayoutParams(dp(56), dp(60)));
        hintText = text(getString(R.string.hint),
                14, Ui.body, Ui.TEXT);
        hintText.setGravity(Gravity.START);
        hintText.setPadding(dp(12), 0, 0, 0);
        hint.addView(hintText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(hint);
        LinearLayout.LayoutParams mainLp = cardParams();
        mainLp.topMargin = -dp(40); // card overlaps the dark header
        page.addView(card, mainLp);

        // Chart card.
        LinearLayout cc = card();
        chartTitle = text(getString(R.string.trend), 16, Ui.titleSemi, Ui.DARK);
        chartTitle.setGravity(Gravity.START);
        chartTitle.setPadding(0, 0, 0, dp(8));
        cc.addView(chartTitle);
        chart = new Ui.Chart(this);
        cc.addView(chart);
        chartCard = cc;
        page.addView(cc, cardParams());

        // History header, then actions on their own row.
        TextView ht = text(getString(R.string.history), 18, Ui.title, Ui.DARK);
        ht.setGravity(Gravity.START);
        ht.setPadding(dp(20), dp(24), dp(20), 0);
        page.addView(ht);
        TextView hh = text(getString(R.string.history_hint), 13, Ui.body, Ui.GREY);
        hh.setGravity(Gravity.START);
        hh.setPadding(dp(20), dp(2), dp(20), dp(8));
        page.addView(hh);
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(dp(14), 0, dp(16), dp(4));
        actions.addView(chip(getString(R.string.offset), v -> editOffset()));
        actions.addView(chip(getString(R.string.export_csv), v -> exportCsv()));
        actions.addView(chip(getString(R.string.clear), v -> confirmClear()));
        actions.addView(chip(getString(R.string.server), v -> serverDialog()));
        page.addView(actions);
        syncStatus = text("", 13, Ui.body, Ui.GREY);
        syncStatus.setGravity(Gravity.START);
        syncStatus.setPadding(dp(22), dp(8), dp(20), 0);
        syncStatus.setOnClickListener(v -> serverDialog());
        page.addView(syncStatus);

        historyBox = new LinearLayout(this);
        historyBox.setOrientation(LinearLayout.VERTICAL);
        historyBox.setPadding(dp(16), 0, dp(16), dp(24));
        page.addView(historyBox);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Ui.BACKGROUND);
        scroll.addView(page);
        // Dark strip behind the (white-icon) status bar, so scrolled content stays readable.
        View scrim = new View(this);
        scrim.setBackgroundColor(Ui.DARK);
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.addView(scroll);
        root.addView(scrim, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.TOP));
        // targetSdk 35+ draws edge-to-edge: pad header under the status bar, list above the nav bar.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            header.setPadding(dp(24), dp(28) + insets.getSystemWindowInsetTop(), dp(24), dp(56));
            page.setPadding(0, 0, 0, insets.getSystemWindowInsetBottom());
            scrim.getLayoutParams().height = insets.getSystemWindowInsetTop();
            scrim.requestLayout();
            return insets;
        });
        setContentView(root);
        refreshHistory();
        idle();
        updateSyncUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (nfc == null) return; // onCreate shows the error; there is no UI
        syncNow();
        if (!nfc.isEnabled()) {
            error(getString(R.string.nfc_off));
            status.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_NFC_SETTINGS)));
            return;
        }
        status.setOnClickListener(null);
        idle();
        Bundle opts = new Bundle();
        opts.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000);
        nfc.enableReaderMode(this, this,
                NfcAdapter.FLAG_READER_NFC_V | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, opts);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (nfc != null) nfc.disableReaderMode(this);
    }

    /** Called on an NFC binder thread. */
    @Override
    public void onTagDiscovered(Tag tag) {
        lastTag = tag;
        readWith(() -> ImplantReader.read(tag), false);
    }

    private interface Reading { ImplantReader.Result run() throws Exception; }

    /** Runs a reading (real tag or simulated implant) off the UI thread, with retries. */
    private void readWith(Reading reading, boolean simulated) {
        runOnUiThread(() -> { current = null; gauge.setState(Ui.Gauge.READING); pill(getString(R.string.reading), Ui.AMBER_LIGHT); });
        ImplantReader.Result r = null;
        String err = null;
        for (int attempt = 0; attempt < 3 && r == null; attempt++) {
            try { r = reading.run(); } catch (Exception e) { err = e.getMessage(); }
        }
        final ImplantReader.Result result = r;
        final String error = err;
        runOnUiThread(() -> {
            if (result == null) {
                error(getString(R.string.read_failed));
                detail.setText(error + "\n" + getString(R.string.retry_hint));
                hint.setVisibility(View.VISIBLE);
            } else onReading(result, simulated);
        });
    }

    @SuppressWarnings("deprecation")
    private void onReading(ImplantReader.Result r, boolean simulated) {
        current = r;
        currentSimulated = simulated;
        refreshReading();
        hintText.setText(simulated ? R.string.hint : R.string.read_again);
        hint.setVisibility(View.VISIBLE);
        Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        if (vib != null) vib.vibrate(80);

        List<String> lines = history();
        lines.add(0, System.currentTimeMillis() + ";" + r.uid + ";" + String.format(Locale.ROOT, "%.4f", r.celsius));
        while (lines.size() > MAX_HISTORY) lines.remove(lines.size() - 1);
        prefs.edit().putString("history", String.join("\n", lines)).apply();
        refreshHistory();
        syncNow();
    }

    /** Shows the current reading, if any, with the offset and unit in use. */
    private void refreshReading() {
        ImplantReader.Result r = current;
        if (r == null) return;
        double shown = r.celsius + offset();
        gauge.setValue(shown);
        pill(getString(Ui.label(shown)), Ui.color(shown));
        detail.setText(getString(R.string.detail, Ui.format(r.celsius, 2),
                offset() != 0 ? getString(R.string.detail_offset, Ui.deltaToUnit(offset())) : "",
                r.model + " " + r.uid + (currentSimulated ? " (" + getString(R.string.simulated) + ")" : "")));
    }

    /** "°C / °F" with the unit in use in dark, the other one in grey. */
    private void updateUnitToggle() {
        SpannableString s = new SpannableString("°C / °F");
        s.setSpan(new ForegroundColorSpan(Ui.GREY), 0, s.length(), 0);
        int at = Ui.fahrenheit ? 5 : 0;
        s.setSpan(new ForegroundColorSpan(Ui.DARK), at, at + 2, 0);
        s.setSpan(new StyleSpan(Typeface.BOLD), at, at + 2, 0);
        unitToggle.setText(s);
        unitToggle.setContentDescription(getString(R.string.unit_toggle, Ui.unit()));
    }

    /** Reading on the dial, null when it shows none (idle, reading, error). UI thread only. */
    private ImplantReader.Result current;
    private boolean currentSimulated;

    /** Last implant seen by the reader, kept to read it again while it stays in the field. */
    private volatile Tag lastTag;

    private static final long SIMULATION_HOLD_MS = 3000;
    private boolean simulationFired;
    private float downX, downY;

    private void idle() {
        current = null;
        gauge.setState(Ui.Gauge.IDLE);
        pill(getString(R.string.ready), Ui.BACKGROUND);
        detail.setText("");
        hintText.setText(R.string.hint);
        hint.setVisibility(View.VISIBLE);
    }

    private void error(String s) {
        current = null;
        gauge.setState(Ui.Gauge.ERROR);
        pill(s, Ui.HIGH);
    }

    private void pill(String s, int color) {
        status.setText(s);
        status.setBackground(Ui.rounded(color, dp(20)));
    }

    private double offset() { return prefs.getFloat("offset", 0f); }

    private List<String> history() {
        List<String> out = new ArrayList<>();
        String h = prefs.getString("history", "");
        if (!h.isEmpty()) Collections.addAll(out, h.split("\n"));
        return out;
    }

    private void refreshHistory() {
        historyBox.removeAllViews();
        List<String> all = history();
        List<Double> points = new ArrayList<>();
        DateFormat time = DateFormat.getTimeInstance(DateFormat.SHORT);
        for (int i = 0; i < all.size(); i++) {
            String[] p = all.get(i).split(";");
            double t = Double.parseDouble(p[2]) + offset();
            long when = Long.parseLong(p[0]);
            if (i < CHART_POINTS) points.add(0, t);
            if (i < SHOWN_HISTORY) historyBox.addView(historyRow(all.get(i), when, t, time));
        }
        if (all.isEmpty()) {
            TextView empty = text(getString(R.string.no_readings), 14, Ui.body, Ui.GREY);
            empty.setPadding(0, dp(16), 0, 0);
            historyBox.addView(empty);
        }
        chart.setValues(points);
        chartCard.setVisibility(points.size() >= 2 ? View.VISIBLE : View.GONE);
        chartTitle.setText(getString(R.string.trend_n, points.size()));
    }

    /** Short relative time, localised through string resources. */
    private String ago(long when) {
        long min = (System.currentTimeMillis() - when) / 60000;
        if (min < 1) return getString(R.string.just_now);
        if (min < 60) return getString(R.string.min_ago, min);
        if (min < 24 * 60) return getString(R.string.h_ago, min / 60);
        long days = min / (24 * 60);
        return days == 1 ? getString(R.string.yesterday) : getString(R.string.days_ago, days);
    }

    private View historyRow(String line, long when, double t, DateFormat time) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        row.setBackground(Ui.rounded(Color.WHITE, dp(16)));

        View dot = new View(this);
        dot.setBackground(Ui.rounded(Ui.color(t), dp(6)));
        row.addView(dot, new LinearLayout.LayoutParams(dp(12), dp(12)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, 0, 0);
        TextView d = text(ago(when), 15, Ui.bodySemi, Ui.DARK);
        d.setGravity(Gravity.START);
        if (SimulatedImplant.isSimulated(line)) {
            // Make clear this reading does not come from a real implant.
            LinearLayout top = new LinearLayout(this);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(d);
            TextView badge = text(getString(R.string.simulated_badge), 11, Ui.bodySemi, Ui.DARK);
            badge.setPadding(dp(8), dp(1), dp(8), dp(1));
            badge.setBackground(Ui.rounded(Ui.AMBER_LIGHT, dp(8)));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.leftMargin = dp(8);
            top.addView(badge, bp);
            texts.addView(top);
        } else texts.addView(d);
        TextView sub = text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(when)) + " · "
                + time.format(new Date(when)) + " · " + getString(Ui.label(t)), 13, Ui.body, Ui.GREY);
        sub.setGravity(Gravity.START);
        texts.addView(sub);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        row.addView(text(Ui.format(t, 1), 18, Ui.titleSemi, Ui.DARK));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);
        row.setOnLongClickListener(v -> { confirmDelete(line, when, t); return true; });
        return row;
    }

    private void editOffset() {
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        String before = String.format(Locale.ROOT, "%.2f", Ui.deltaToUnit(offset()));
        in.setText(before);
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.offset_title, Ui.unit()))
                .setMessage(R.string.offset_msg)
                .setView(in)
                .setPositiveButton("OK", (d, w) -> {
                    String typed = in.getText().toString();
                    if (typed.equals(before)) return; // keep the exact value, not its rounding in this unit
                    try {
                        float delta = Float.parseFloat(typed.replace(',', '.'));
                        prefs.edit().putFloat("offset", (float) Ui.deltaFromUnit(delta)).apply();
                        refreshReading();
                        refreshHistory();
                    } catch (NumberFormatException ignored) { }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void exportCsv() {
        StringBuilder csv = new StringBuilder("date_iso;implant_uid;sensor_c;offset_c;simulated\n");
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ROOT);
        for (String l : history()) {
            String[] p = l.split(";");
            csv.append(iso.format(new Date(Long.parseLong(p[0])))).append(';').append(p[1]).append(';')
               .append(p[2]).append(';').append(String.format(Locale.ROOT, "%.4f", offset())).append(';')
               .append(SimulatedImplant.isSimulated(l)).append('\n');
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, getString(R.string.export_subject));
        send.putExtra(Intent.EXTRA_TEXT, csv.toString());
        startActivity(Intent.createChooser(send, getString(R.string.export)));
    }

    private void confirmDelete(String line, long when, double t) {
        String what = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(when))
                + " · " + Ui.format(t, 1);
        new AlertDialog.Builder(this)
                .setMessage(getString(sync.enabled() ? R.string.delete_confirm_sync : R.string.delete_confirm, what))
                .setPositiveButton(R.string.delete, (d, w) -> {
                    List<String> lines = history();
                    lines.remove(line);
                    prefs.edit().putString("history", String.join("\n", lines)).apply();
                    sync.forget(line);
                    refreshHistory();
                    syncNow();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setMessage(R.string.clear_confirm)
                .setPositiveButton(R.string.clear, (d, w) -> {
                    prefs.edit().remove("history").apply();
                    refreshHistory();
                    idle();
                    updateSyncUi();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---- optional sync to a self-hosted server

    /** Uploads pending readings in the background; no-op when no server is configured. */
    private void syncNow() {
        if (!sync.enabled()) { updateSyncUi(); return; }
        List<String> snapshot = history();
        new Thread(() -> {
            try { sync.syncPending(snapshot); } catch (Exception ignored) { /* shown via lastError() */ }
            runOnUiThread(this::updateSyncUi);
        }).start();
    }

    private void updateSyncUi() {
        if (!sync.enabled()) {
            tagline.setText(R.string.tagline);
            syncStatus.setVisibility(View.GONE);
            return;
        }
        tagline.setText(getString(R.string.tagline_sync, sync.host()));
        int pending = sync.pendingCount(history());
        String err = sync.lastError();
        syncStatus.setText(err != null ? getString(R.string.sync_error, sync.host(), err)
                : pending > 0 ? getString(R.string.sync_pending, sync.host(), pending)
                : getString(R.string.sync_ok, sync.host()));
        syncStatus.setTextColor(err != null ? Ui.HIGH : Ui.GREY);
        syncStatus.setVisibility(View.VISIBLE);
    }

    private void serverDialog() {
        if (sync.enabled()) {
            long last = sync.lastSync();
            String when = last == 0 ? getString(R.string.sync_never) : getString(R.string.sync_last,
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(last)));
            new AlertDialog.Builder(this)
                    .setTitle(R.string.server_title)
                    .setMessage(getString(R.string.server_connected, sync.url(), sync.email(), when))
                    .setPositiveButton(R.string.sync_now, (d, w) -> syncNow())
                    .setNeutralButton(R.string.disconnect, (d, w) -> { sync.disable(); updateSyncUi(); })
                    .setNegativeButton(R.string.close, null)
                    .show();
            return;
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(4), dp(20), 0);
        EditText url = field(R.string.url_hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText email = field(R.string.email, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText password = field(R.string.password, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(url);
        form.addView(email);
        form.addView(password);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.server_title)
                .setMessage(R.string.server_msg)
                .setView(form)
                .setPositiveButton(R.string.connect, null)  // set below so a failure keeps the dialog open
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnShowListener(di -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            v.setEnabled(false);
            String u = url.getText().toString(), e = email.getText().toString(), p = password.getText().toString();
            new Thread(() -> {
                String error = null;
                try { sync.signIn(u, e, p); } catch (Exception ex) { error = ex.getMessage(); }
                final String fail = error;
                runOnUiThread(() -> {
                    v.setEnabled(true);
                    if (fail != null) { dialog.setMessage(getString(R.string.connect_failed, fail)); return; }
                    dialog.dismiss();
                    syncNow();
                });
            }).start();
        }));
        dialog.show();
    }

    private EditText field(int hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true); // before setInputType: setSingleLine resets the password masking
        e.setInputType(type);
        return e;
    }

    // ---- view helpers
    private TextView text(String s, int sp, Typeface tf, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTypeface(tf);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private TextView chip(String s, View.OnClickListener l) {
        TextView c = text(s, 13, Ui.bodySemi, Ui.TEXT);
        c.setPadding(dp(12), dp(6), dp(12), dp(6));
        android.graphics.drawable.GradientDrawable bg = Ui.rounded(Color.WHITE, dp(16));
        bg.setStroke(dp(1), Ui.BORDER);
        c.setBackground(bg);
        c.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        c.setLayoutParams(lp);
        return c;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(20), dp(20), dp(20));
        c.setBackground(Ui.rounded(Color.WHITE, dp(24)));
        c.setElevation(dp(4));
        return c;
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(16), dp(16), 0);
        return lp;
    }

    private void darkHeader(View v) {
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Ui.DARK);
        float r = dp(32);
        bg.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        v.setBackground(bg);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
