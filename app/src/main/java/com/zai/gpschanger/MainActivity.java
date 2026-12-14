package com.zai.gpschanger;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * GPS Changer v2.1 — UI ramah pengguna:
 * - Peta interaktif: ketuk peta / geser pin untuk memilih lokasi (tanpa isi koordinat manual)
 * - Pencarian tempat & alamat (Geocoder bawaan Android)
 * - Chip lokasi populer (Monas, Bali, Singapura, dst.)
 * - Panduan & status "aplikasi lokasi palsu" di dalam aplikasi
 * - Tiga mode: Teleport, Random, Rute A->B
 */
public class MainActivity extends Activity implements ServiceConnection,
        MockLocationService.UpdateListener, MapPanel.Listener {

    // ---------- Warna tema dark ----------
    private static final int C_BG      = 0xFF0F1115;
    private static final int C_CARD    = 0xFF1A1D24;
    private static final int C_CARD2   = 0xFF20242E;
    private static final int C_TXT     = 0xFFEDEFF3;
    private static final int C_SUB     = 0xFF9AA0AC;
    private static final int C_GREEN   = 0xFF22D07A;
    private static final int C_BLUE    = 0xFF4A9EFF;
    private static final int C_RED     = 0xFFFF5A5F;
    private static final int C_ORANGE  = 0xFFFF9F2A;
    private static final int C_GREEN_TINT = 0x3322D07A; // hijau transparan utk chip terpilih

    // ---------- State ----------
    private MockLocationService svc;
    private boolean bound = false;
    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private double tgtLat = Presets.DEFAULT_LAT, tgtLng = Presets.DEFAULT_LNG;
    private Double aLat, aLng, bLat, bLng;
    private String pickMode = null; // "A", "B", atau null
    private String lastAddr = "";
    private boolean follow = true;
    private int tab = 0; // 0=teleport 1=random 2=rute

    // Konfigurasi random
    private double radiusM = 500;
    private String pattern = "Jalan Kaki";
    private long intervalMs = 1000;
    // Konfigurasi rute
    private double speedKmh = 40;
    private boolean loopRoute = false;

    // Rute menyusuri jalan (road-following via OSRM)
    private List<double[]> roadPts = null;  // titik-titik jalan A->B
    private boolean followRoad = true;      // ceklis "ikuti jalan"
    private boolean fetchingRoad = false;
    private int roadReqId = 0;              // penjaga: buang hasil fetch usang

    private double realLat = 0, realLng = 0;
    private boolean hasReal = false;

    // ---------- View ----------
    private MapPanel mapPanel;
    private LinearLayout banner;
    private TextView tvPill, tvAddr, tvCoord, tvBannerTitle, tvBannerText;
    private EditText etSearch;
    private LinearLayout searchResults, cardTeleport, cardRandom, cardRoute, statsCard;
    private LinearLayout favRow, presetRow;
    private TextView tvRadiusVal, tvPatternVal, tvIntervalVal, tvSpeedVal;
    private TextView tvALabel, tvBLabel, tvRouteInfo;
    private TextView tvRoadStatus;
    private TextView tvStCoord, tvStSpeed, tvStDist, tvStDur, tvStBear, tvStAcc, tvStVerify;
    private TextView tvStReal, tvStProg;
    private ProgressBar routeProgress;
    private Button btnPause;
    private Button btnBattery;
    private EditText etLat, etLng;
    private LinearLayout manualBox;
    private boolean manualVisible = false;
    private Runnable pendingSearch;

    private static final String[] RADIUS_OPTS = {"100 m", "500 m", "1 km", "5 km"};
    private static final double[] RADIUS_VALS = {100, 500, 1000, 5000};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("gpschanger", Context.MODE_PRIVATE);
        tgtLat = Double.longBitsToDouble(prefs.getLong("tgtLat", Double.doubleToLongBits(tgtLat)));
        tgtLng = Double.longBitsToDouble(prefs.getLong("tgtLng", Double.doubleToLongBits(tgtLng)));
        tab = prefs.getInt("tab", 0);
        radiusM = Double.longBitsToDouble(prefs.getLong("radius", Double.doubleToLongBits(radiusM)));
        pattern = prefs.getString("pattern", pattern);
        intervalMs = prefs.getLong("interval", intervalMs);
        speedKmh = Double.longBitsToDouble(prefs.getLong("speed", Double.doubleToLongBits(speedKmh)));
        loopRoute = prefs.getBoolean("loop", false);
        followRoad = prefs.getBoolean("followRoad", true);
        aLat = loadOpt("aLat"); aLng = loadOpt("aLng");
        bLat = loadOpt("bLat"); bLng = loadOpt("bLng");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        setContentView(root);

        buildHeader(root);
        buildBanner(root);
        buildSearch(root);
        buildMapZone(root);
        buildPresetChips(root);
        buildFavorites(root);
        buildBottom(root);

        bindService(new Intent(this, MockLocationService.class), this, Context.BIND_AUTO_CREATE);
        requestNeededPermissions();
        requestReal();
        showWhatsNewOnce();
    }

    @Override protected void onResume() {
        super.onResume();
        mapPanel.onResume(); probeMock();
        if (btnBattery != null) {
            btnBattery.setText(MockStatus.isBatteryOptimizationIgnored(this)
                    ? "BATERAI \u2713" : "BATERAI");
        }
    }
    @Override protected void onPause() { super.onPause(); mapPanel.onPause(); }
    @Override protected void onDestroy() {
        super.onDestroy();
        if (bound) { unbindService(this); bound = false; }
    }

    // ================= UI =================

    private void buildHeader(LinearLayout root) {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(16), dp(12), dp(16), dp(8));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = text("GPS CHANGER", 18, C_TXT, true);
        TextView s = text("Pemindah lokasi GPS — pilih di peta, tanpa koordinat manual", 11, C_SUB, false);
        col.addView(t); col.addView(s);
        h.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvPill = text("CEK...", 11, C_TXT, true);
        pill(tvPill, 0xFF555B66, 0xFFEDEFF3);
        h.addView(tvPill);
        root.addView(h);
    }

    private void buildBanner(LinearLayout root) {
        banner = cardContainer(C_CARD);
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout m = new LinearLayout(this);
        m.setOrientation(LinearLayout.VERTICAL);

        tvBannerTitle = text("\u26A0  GPS Changer belum aktif sebagai aplikasi lokasi palsu", 13, C_ORANGE, true);
        tvBannerText = text(
                "Tanpa ini, simulasi tidak bisa dijalankan. Aplikasi v2.1 sudah muncul di daftar "
              + "\"Pilih aplikasi lokasi palsu\". Ketuk CARA AKTIFKAN untuk langkah lengkap.", 11, C_SUB, false);
        m.addView(tvBannerTitle);
        m.addView(tvBannerText);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button b1 = miniBtn("CARA AKTIFKAN", C_ORANGE);
        b1.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { MockStatus.showGuide(MainActivity.this); }
        });
        Button b2 = miniBtn("BUKA PENGATURAN", C_BLUE);
        b2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { MockStatus.openDevOptions(MainActivity.this); }
        });
        Button b3 = miniBtn("CEK ULANG", 0xFF555B66);
        b3.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { probeMock(); }
        });
        row.addView(b1); row.addView(b2); row.addView(b3);
        m.addView(row, margin(0, dp(8), 0, 0));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2A2113);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x55FF9F2A);
        banner.setBackground(bg);
        banner.addView(m);
        root.addView(banner, margin(dp(14), dp(2), dp(14), dp(4)));
    }

    private void buildSearch(LinearLayout root) {
        LinearLayout wrap = cardContainer(C_CARD);
        wrap.setPadding(dp(12), dp(10), dp(12), dp(10));
        etSearch = new EditText(this);
        etSearch.setHint("Cari tempat, alamat, atau kota\u2026 (contoh: Monas)");
        etSearch.setHintTextColor(C_SUB);
        etSearch.setTextColor(C_TXT);
        etSearch.setTextSize(14);
        etSearch.setMaxLines(1);
        etSearch.setBackground(null);
        etSearch.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(C_CARD2);
        sbg.setCornerRadius(dp(12));
        etSearch.setBackground(sbg);
        wrap.addView(etSearch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        searchResults = new LinearLayout(this);
        searchResults.setOrientation(LinearLayout.VERTICAL);
        searchResults.setVisibility(View.GONE);
        wrap.addView(searchResults, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(wrap, margin(dp(14), dp(4), dp(14), dp(6)));

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (pendingSearch != null) ui.removeCallbacks(pendingSearch);
                final String q = s.toString().trim();
                if (q.length() < 3) { searchResults.setVisibility(View.GONE); return; }
                pendingSearch = new Runnable() {
                    @Override public void run() { runSearch(q); }
                };
                ui.postDelayed(pendingSearch, 600);
            }
        });
    }

    private void runSearch(final String q) {
        if (!Geocoder.isPresent()) { toast("Geocoder tidak tersedia di perangkat ini"); return; }
        new Thread(new Runnable() {
            @Override public void run() {
                List<android.location.Address> found = null;
                try {
                    Geocoder g = new Geocoder(MainActivity.this, Locale.getDefault());
                    found = g.getFromLocationName(q, 5);
                } catch (Exception e) { found = null; }
                final List<android.location.Address> res = found;
                ui.post(new Runnable() {
                    @Override public void run() { showSearchResults(q, res); }
                });
            }
        }).start();
    }

    private void showSearchResults(String q, List<android.location.Address> res) {
        searchResults.removeAllViews();
        String cur = etSearch.getText().toString().trim();
        if (cur.length() < 3 || !cur.equals(q) || res == null) { searchResults.setVisibility(View.GONE); return; }
        if (res.isEmpty()) {
            searchResults.addView(text("Tidak ditemukan. Coba nama tempat lain.", 12, C_SUB, false));
            searchResults.setVisibility(View.VISIBLE);
            return;
        }
        for (final android.location.Address ad : res) {
            String main = ad.getFeatureName() != null ? ad.getFeatureName() : "";
            StringBuilder extra = new StringBuilder();
            if (ad.getLocality() != null) extra.append(ad.getLocality());
            if (ad.getAdminArea() != null) {
                if (extra.length() > 0) extra.append(", ");
                extra.append(ad.getAdminArea());
            }
            if (ad.getCountryName() != null) {
                if (extra.length() > 0) extra.append(", ");
                extra.append(ad.getCountryName());
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            TextView a = text(main, 13, C_TXT, true);
            TextView b = text(extra.length() > 0 ? extra.toString() : "koordinat tersedia", 11, C_SUB, false);
            row.addView(a); row.addView(b);
            GradientDrawable rb = new GradientDrawable();
            rb.setColor(C_CARD2);
            rb.setCornerRadius(dp(10));
            row.setBackground(rb);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.topMargin = dp(6);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    double la = ad.getLatitude(), lo = ad.getLongitude();
                    if (ad.hasLatitude() && ad.hasLongitude()) chooseLocation(la, lo, main);
                    hideSearchResults();
                }
            });
            searchResults.addView(row, rp);
        }
        searchResults.setVisibility(View.VISIBLE);
    }

    private void hideSearchResults() { searchResults.setVisibility(View.GONE); }

    private void buildMapZone(LinearLayout root) {
        mapPanel = new MapPanel(this, this);
        mapPanel.setTarget(tgtLat, tgtLng, false);

        LinearLayout zone = new LinearLayout(this);
        zone.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams zp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        zp.setMargins(dp(14), 0, dp(14), 0);
        zone.addView(mapPanel.getView(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Overlay strip: alamat terbaca + koordinat kecil di bawah peta
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.VERTICAL);
        strip.setBackgroundColor(0xE615171C);
        strip.setPadding(dp(12), dp(6), dp(12), dp(6));
        tvAddr = text(lastAddr.isEmpty() ? "Ketuk peta untuk memilih lokasi" : lastAddr, 13, C_TXT, true);
        tvAddr.setMaxLines(1);
        tvAddr.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvCoord = text(fmtCoord(tgtLat, tgtLng), 10, C_SUB, false);
        strip.addView(tvAddr);
        strip.addView(tvCoord);
        FrameLayout holder = new FrameLayout(this);
        holder.addView(zone, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        holder.addView(strip, sp);

        GradientDrawable zb = new GradientDrawable();
        zb.setCornerRadius(dp(14));
        holder.setBackground(zb);
        zb.setColor(0xFF1A1D24);
        holder.setClipToOutline(true);

        root.addView(holder, zp);
    }

    private void buildPresetChips(LinearLayout root) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetRow.setPadding(dp(14), dp(6), dp(14), dp(2));
        for (final Presets.Place p : Presets.POPULAR) {
            presetRow.addView(chip(p.name, false, new View.OnClickListener() {
                @Override public void onClick(View v) { chooseLocation(p.lat, p.lng, p.name); }
            }));
        }
        for (int i = 0; i < 4 && i < Presets.WORLD.length; i++) {
            final Presets.Place p = Presets.WORLD[i];
            presetRow.addView(chip(p.name, false, new View.OnClickListener() {
                @Override public void onClick(View v) { chooseLocation(p.lat, p.lng, p.name); }
            }));
        }
        hs.addView(presetRow);
        root.addView(hs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void buildFavorites(LinearLayout root) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        favRow = new LinearLayout(this);
        favRow.setOrientation(LinearLayout.HORIZONTAL);
        favRow.setPadding(dp(14), dp(2), dp(14), dp(4));
        refreshFavChips();
        hs.addView(favRow);
        root.addView(hs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void refreshFavChips() {
        favRow.removeAllViews();
        TextView lbl = text("Favorit:", 12, C_SUB, true);
        favRow.addView(lbl, margin(0, dp(8), dp(8), 0));
        JSONArray arr = loadFavs();
        if (arr.length() == 0) {
            TextView hint = text("belum ada — simpan lewat tab Teleport", 12, C_SUB, false);
            favRow.addView(hint, margin(0, dp(8), 0, 0));
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            try {
                final JSONObject o = arr.getJSONObject(i);
                favRow.addView(chip(o.getString("n"), false, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        try {
                            chooseLocation(o.getDouble("la"), o.getDouble("lo"), o.getString("n"));
                        } catch (Exception ignored) {}
                    }
                }, new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View v) {
                        confirmDeleteFav(o);
                        return true;
                    }
                }));
            } catch (Exception ignored) {}
        }
    }

    private void confirmDeleteFav(final JSONObject o) {
        try {
            new AlertDialog.Builder(this)
                .setMessage("Hapus favorit \"" + o.getString("n") + "\"?")
                .setPositiveButton("HAPUS", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        JSONArray arr = loadFavs();
                        JSONArray n = new JSONArray();
                        try {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject x = arr.getJSONObject(i);
                                if (x.getLong("ts") != o.getLong("ts")) n.put(x);
                            }
                        } catch (Exception ignored) {}
                        prefs.edit().putString("favs", n.toString()).apply();
                        refreshFavChips();
                    }
                })
                .setNegativeButton("BATAL", null)
                .show();
        } catch (Exception ignored) {}
    }

    // ---------- Panel bawah: tabs + kartu konfigurasi + statistik ----------

    private void buildBottom(LinearLayout root) {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(4), dp(14), dp(14));
        sv.addView(col);

        LinearLayout tabsRow = new LinearLayout(this);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"TELEPORT", "RANDOM", "RUTE A\u2192B"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setTextSize(13);
            b.setTypeface(null, Typeface.BOLD);
            b.setTextColor(C_TXT);
            b.setPadding(0, 0, 0, 0);
            b.setMinHeight(0);
            b.setMinWidth(0);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            b.setBackground(bg);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { setTab(idx); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            tabsRow.addView(b, lp);
            if (i == 0) markTab(b, true); else markTab(b, false);
            if (i == 0) tabBtn0 = b; else if (i == 1) tabBtn1 = b; else tabBtn2 = b;
        }
        col.addView(tabsRow, margin(0, dp(4), 0, dp(6)));

        cardTeleport = buildTeleportCard(col);
        cardRandom = buildRandomCard(col);
        cardRoute = buildRouteCard(col);
        statsCard = buildStatsCard(col);

        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(336));
        root.addView(sv, bp);
        setTab(tab);
    }

    private Button tabBtn0, tabBtn1, tabBtn2;

    private void markTab(Button b, boolean on) {
        GradientDrawable bg = (GradientDrawable) b.getBackground();
        bg.setColor(on ? C_GREEN_TINT : 0x00000000);
        bg.setStroke(dp(1), on ? C_GREEN : 0x44FFFFFF);
        b.setTextColor(on ? C_GREEN : C_SUB);
    }

    private void setTab(int idx) {
        tab = idx;
        prefs.edit().putInt("tab", idx).apply();
        cardTeleport.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        cardRandom.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        cardRoute.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        markTab(tabBtn0, idx == 0);
        markTab(tabBtn1, idx == 1);
        markTab(tabBtn2, idx == 2);
        if (idx == 2) updateRouteInfo();
    }

    private LinearLayout buildTeleportCard(LinearLayout parent) {
        LinearLayout c = card(null, parent);
        c.addView(text("1. Pilih lokasi: ketuk peta, geser pin hijau, cari tempat, atau pakai chip lokasi.\n"
                + "2. Tekan tombol hijau di bawah.", 11, C_SUB, false));
        Button big = bigBtn("TELEPORT KE LOKASI INI", C_GREEN);
        big.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doTeleport(); }
        });
        c.addView(big, margin(0, dp(8), 0, dp(4)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button bFav = miniBtn("SIMPAN FAVORIT", C_BLUE);
        bFav.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveFavDialog(); }
        });
        Button bMan = miniBtn("INPUT MANUAL \u25BE", 0xFF555B66);
        bMan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleManual(); }
        });
        btnBattery = miniBtn(MockStatus.isBatteryOptimizationIgnored(this) ? "BATERAI \u2713" : "BATERAI",
                MockStatus.isBatteryOptimizationIgnored(this) ? C_GREEN : 0xFF555B66);
        btnBattery.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (MockStatus.isBatteryOptimizationIgnored(MainActivity.this)) {
                    toast("Optimasi baterai sudah dimatikan \u2014 simulasi tahan di latar");
                } else {
                    MockStatus.requestIgnoreBattery(MainActivity.this);
                }
            }
        });
        row.addView(bFav); row.addView(bMan); row.addView(btnBattery);
        c.addView(row);

        manualBox = new LinearLayout(this);
        manualBox.setOrientation(LinearLayout.VERTICAL);
        manualBox.setVisibility(View.GONE);
        TextView m = text("Masukkan koordinat langsung (untuk pengguna mahir):", 11, C_SUB, false);
        manualBox.addView(m, margin(0, dp(8), 0, dp(4)));
        LinearLayout inputs = new LinearLayout(this);
        inputs.setOrientation(LinearLayout.HORIZONTAL);
        etLat = inputField("Latitude, contoh: -6.1754");
        etLng = inputField("Longitude, contoh: 106.8272");
        inputs.addView(etLat, margin(0, 0, dp(6), 0));
        inputs.addView(etLng);
        manualBox.addView(inputs);
        Button apply = miniBtn("TERAPKAN KOORDINAT", 0xFF555B66);
        apply.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { applyManual(); }
        });
        manualBox.addView(apply, margin(0, dp(6), 0, 0));
        c.addView(manualBox);
        return c;
    }

    private void toggleManual() {
        manualVisible = !manualVisible;
        manualBox.setVisibility(manualVisible ? View.VISIBLE : View.GONE);
        if (manualVisible) { etLat.setText(fmt5(tgtLat)); etLng.setText(fmt5(tgtLng)); }
    }

    private void applyManual() {
        try {
            double la = Double.parseDouble(etLat.getText().toString().trim().replace(",", "."));
            double lo = Double.parseDouble(etLng.getText().toString().trim().replace(",", "."));
            if (la < -90 || la > 90 || lo < -180 || lo > 180) throw new NumberFormatException();
            chooseLocation(la, lo, "Koordinat manual");
        } catch (Exception e) {
            toast("Format koordinat tidak valid");
        }
    }

    private LinearLayout buildRandomCard(LinearLayout parent) {
        LinearLayout c = card("RANDOM MOVEMENT", parent);
        c.addView(text("GPS bergerak acak di dalam area lingkaran dengan pusat = pin hijau.", 11, C_SUB, false));

        c.addView(text("Radius area", 12, C_TXT, true), margin(0, dp(8), 0, dp(4)));
        LinearLayout rRow = new LinearLayout(this);
        rRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = chip(RADIUS_OPTS[i], false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    radiusM = RADIUS_VALS[idx];
                    prefs.edit().putLong("radius", Double.doubleToLongBits(radiusM)).apply();
                    highlightRadius();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            rRow.addView(b, lp);
            radiusBtns[i] = b;
        }
        c.addView(rRow);
        highlightRadius();

        c.addView(text("Pola pergerakan (kecepatan otomatis)", 12, C_TXT, true), margin(0, dp(10), 0, dp(4)));
        LinearLayout pRow = new LinearLayout(this);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < SimEngine.PATTERNS.length; i++) {
            final String pat = SimEngine.PATTERNS[i];
            Button b = chip(pat, false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    pattern = pat;
                    prefs.edit().putString("pattern", pat).apply();
                    highlightPattern();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            pRow.addView(b, lp);
            patternBtns[i] = b;
        }
        c.addView(pRow);
        highlightPattern();

        tvIntervalVal = labelValueRow(c, "Interval pergerakan", fmt1s(intervalMs));
        SeekBar sb = new SeekBar(this);
        sb.setMax(45); // 0.5s .. 5.0s (step 0.1)
        sb.setProgress((int) ((intervalMs - 500) / 100));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                intervalMs = 500 + p * 100L;
                if (tvIntervalVal != null) tvIntervalVal.setText(fmt1s(intervalMs));
                prefs.edit().putLong("interval", intervalMs).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        c.addView(sb, margin(0, dp(2), 0, dp(4)));

        Button big = bigBtn("MULAI RANDOM DI SINI", C_GREEN);
        big.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doStartRandom(); }
        });
        c.addView(big, margin(0, dp(8), 0, 0));
        return c;
    }

    private Button[] radiusBtns = new Button[4];
    private Button[] patternBtns = new Button[4];

    /** Baris label kiri + nilai hijau kanan; ditambahkan ke parent; label nilai dikembalikan. */
    private TextView labelValueRow(LinearLayout parent, String k, String v) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        TextView a = text(k, 12, C_TXT, true);
        TextView b = text(v, 12, C_GREEN, true);
        r.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(b);
        parent.addView(r, margin(0, dp(6), 0, dp(2)));
        return b;
    }

    private void highlightRadius() {
        for (int i = 0; i < 4; i++) {
            GradientDrawable bg = (GradientDrawable) radiusBtns[i].getBackground();
            boolean on = RADIUS_VALS[i] == radiusM;
            bg.setColor(on ? C_GREEN_TINT : C_CARD2);
            bg.setStroke(dp(1), on ? C_GREEN : 0x33FFFFFF);
            radiusBtns[i].setTextColor(on ? C_GREEN : C_TXT);
        }
    }

    private void highlightPattern() {
        for (int i = 0; i < SimEngine.PATTERNS.length; i++) {
            GradientDrawable bg = (GradientDrawable) patternBtns[i].getBackground();
            boolean on = SimEngine.PATTERNS[i].equals(pattern);
            bg.setColor(on ? C_GREEN_TINT : C_CARD2);
            bg.setStroke(dp(1), on ? C_GREEN : 0x33FFFFFF);
            patternBtns[i].setTextColor(on ? C_GREEN : C_TXT);
        }
    }

    private LinearLayout buildRouteCard(LinearLayout parent) {
        LinearLayout c = card("RUTE A \u2192 B", parent);
        c.addView(text("Pilih dua titik di peta. GPS akan MENYUSURI JALAN asli (via OSRM) \u2014 "
                + "bukan garis lurus. Bila internet gagal, otomatis fallback garis lurus.", 11, C_SUB, false));

        tvALabel = text("A: belum dipilih", 12, C_BLUE, true);
        c.addView(tvALabel, margin(0, dp(6), 0, 0));
        tvBLabel = text("B: belum dipilih", 12, C_RED, true);
        c.addView(tvBLabel, margin(0, dp(2), 0, 0));

        LinearLayout row = new LinearLayout(this);
        Button bA = miniBtn("PILIH TITIK A", C_BLUE);
        bA.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePick("A"); }
        });
        Button bB = miniBtn("PILIH TITIK B", C_RED);
        bB.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePick("B"); }
        });
        Button bMy = miniBtn("A = POSISIKU", 0xFF555B66);
        bMy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasReal) { toast("Posisi asli belum terbaca \u2014 aktifkan GPS dan beri izin lokasi"); return; }
                setRoutePoint('A', realLat, realLng);
            }
        });
        row.addView(bA); row.addView(bB); row.addView(bMy);
        c.addView(row, margin(0, dp(8), 0, 0));

        LinearLayout row2 = new LinearLayout(this);
        Button bSwap = miniBtn("TUKAR A\u2194B", 0xFF555B66);
        bSwap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Double t = aLat; aLat = bLat; bLat = t;
                t = aLng; aLng = bLng; bLng = t;
                // Balik urutan titik jalan juga (hemat: tanpa fetch ulang)
                if (roadPts != null) java.util.Collections.reverse(roadPts);
                mapPanel.setRoadPolyline(roadPts);
                persistRoute(); mapPanel.setRoute(aLat, aLng, bLat, bLng); updateRouteInfo();
            }
        });
        Button bClear = miniBtn("HAPUS RUTE", 0xFF555B66);
        bClear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                aLat = aLng = bLat = bLng = null;
                roadPts = null;
                roadReqId++; // batalkan hasil fetch yang masih dalam perjalanan
                mapPanel.clearRoute(); mapPanel.setRoadPolyline(null);
                if (tvRoadStatus != null) tvRoadStatus.setText("");
                persistRoute(); updateRouteInfo();
            }
        });
        row2.addView(bSwap); row2.addView(bClear);
        c.addView(row2);

        tvSpeedVal = labelValueRow(c, "Kecepatan", (int) speedKmh + " km/h");
        SeekBar sb = new SeekBar(this);
        sb.setMax(119); // 1..120
        sb.setProgress((int) speedKmh - 1);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                speedKmh = p + 1;
                if (tvSpeedVal != null) tvSpeedVal.setText((int) speedKmh + " km/h");
                prefs.edit().putLong("speed", Double.doubleToLongBits(speedKmh)).apply();
                updateRouteInfo();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        c.addView(sb, margin(0, dp(2), 0, dp(4)));

        final CheckBox cbRoad = new CheckBox(this);
        cbRoad.setText("Ikuti jalan (susur rute jalan asli)");
        cbRoad.setTextColor(C_TXT);
        cbRoad.setTextSize(12);
        cbRoad.setChecked(followRoad);
        cbRoad.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                followRoad = on;
                prefs.edit().putBoolean("followRoad", on).apply();
                if (on) fetchRoad(false); else {
                    roadPts = null;
                    mapPanel.setRoadPolyline(null);
                    updateRouteInfo();
                }
            }
        });
        c.addView(cbRoad);

        tvRoadStatus = text("", 11, C_BLUE, false);
        c.addView(tvRoadStatus, margin(0, dp(2), 0, 0));

        final CheckBox cb = new CheckBox(this);
        cb.setText("Loop: ulangi terus perjalanan bolak-balik");
        cb.setTextColor(C_TXT);
        cb.setTextSize(12);
        cb.setChecked(loopRoute);
        cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                loopRoute = on;
                prefs.edit().putBoolean("loop", on).apply();
            }
        });
        c.addView(cb);

        tvRouteInfo = text("", 12, C_SUB, false);
        c.addView(tvRouteInfo, margin(0, dp(4), 0, 0));

        Button big = bigBtn("MULAI RUTE", C_GREEN);
        big.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doStartRoute(); }
        });
        c.addView(big, margin(0, dp(8), 0, 0));

        updateRouteLabels();
        updateRouteInfo();
        // Ambil rute jalan awal bila A & B sudah tersimpan dari sesi lalu
        if (aLat != null && bLat != null && followRoad) fetchRoad(false);
        return c;
    }

    private void togglePick(String which) {
        if (pickMode != null && pickMode.equals(which)) {
            pickMode = null;
            mapPanel.setPickHint(null);
            return;
        }
        pickMode = which;
        mapPanel.setPickHint("Ketuk peta untuk menempatkan TITIK " + which
                + " \u2014 tekan tombol " + which + " lagi untuk batal");
    }

    private void setRoutePoint(char which, double la, double lo) {
        if (which == 'A') { aLat = la; aLng = lo; } else { bLat = la; bLng = lo; }
        persistRoute();
        mapPanel.setRoute(aLat, aLng, bLat, bLng);
        updateRouteLabels();
        updateRouteInfo();
        // Titik berubah -> ambil ulang rute jalan (dgn sedikit penundaan anti-spam)
        if (followRoad) fetchRoad(true);
    }

    private void persistRoute() {
        SharedPreferences.Editor e = prefs.edit();
        putOpt(e, "aLat", aLat); putOpt(e, "aLng", aLng);
        putOpt(e, "bLat", bLat); putOpt(e, "bLng", bLng);
        e.apply();
    }

    private void updateRouteLabels() {
        tvALabel.setText(aLat == null ? "A: belum dipilih" : "A: " + fmtCoord(aLat, aLng));
        tvBLabel.setText(bLat == null ? "B: belum dipilih" : "B: " + fmtCoord(bLat, bLng));
    }

    private void updateRouteInfo() {
        if (tvRouteInfo == null) return;
        if (aLat == null || bLat == null) {
            tvRouteInfo.setText("Jarak: \u2014");
            return;
        }
        // Bila rute jalan tersedia, pakai panjang rute jalan (lebih akurat)
        boolean onRoad = roadPts != null && roadPts.size() >= 2;
        double d = onRoad ? RouteFetcher.pathLengthM(roadPts)
                : SimEngine.haversineM(aLat, aLng, bLat, bLng);
        double etaH = d / 1000.0 / Math.max(1, speedKmh);
        long etaS = (long) (etaH * 3600);
        tvRouteInfo.setText("Jarak " + (onRoad ? "(jalan): " : ": ") + SimEngine.fmtDistance(d)
                + "  \u00B7  estimasi: " + SimEngine.fmtDuration(etaS)
                + (loopRoute ? "  \u00B7  LOOP aktif" : ""));
    }

    // ================= Rute jalan (OSRM) =================

    /**
     * Ambil rute jalan A->B dari OSRM. delayed=true -> tunggu 400 ms dulu
     * (menghindari request beruntun saat pengguna menyeret pin).
     */
    private void fetchRoad(boolean delayed) {
        if (aLat == null || bLat == null || !followRoad) return;
        final int req = ++roadReqId;
        final double aLa = aLat, aLo = aLng, bLa = bLat, bLo = bLng;
        fetchingRoad = true;
        if (tvRoadStatus != null) tvRoadStatus.setText("Mengambil rute jalan\u2026");
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                RouteFetcher.fetch(aLa, aLo, bLa, bLo, ui, new RouteFetcher.Callback() {
                    @Override public void onResult(RouteFetcher.RoadRoute route, String error) {
                        if (req != roadReqId) return; // hasil usang, A/B sudah diganti
                        fetchingRoad = false;
                        if (route != null && route.points.size() >= 2) {
                            roadPts = route.points;
                            if (tvRoadStatus != null) tvRoadStatus.setText("");
                            mapPanel.setRoadPolyline(roadPts);
                            if (svc != null && svc.getStatus() != MockLocationService.STATUS_IDLE
                                    && svc.getMode().equals(SimEngine.MODE_ROUTE)) {
                                svc.applyRoadRoute(roadPts); // perbarui rute berjalan
                            }
                            toast("Rute jalan siap: " + SimEngine.fmtDistance(route.distanceM));
                        } else {
                            roadPts = null;
                            mapPanel.setRoadPolyline(null);
                            if (tvRoadStatus != null) tvRoadStatus.setText(
                                    "Gagal ambil rute jalan (" + (error != null ? error : "?")
                                            + ") \u2014 pakai garis lurus");
                        }
                        updateRouteInfo();
                    }
                });
            }
        }, delayed ? 400 : 0);
    }

    private LinearLayout buildStatsCard(LinearLayout parent) {
        LinearLayout c = card("STATUS SIMULASI", parent);
        c.setVisibility(View.GONE);
        tvStCoord = text("\u2014", 13, C_TXT, true);
        c.addView(tvStCoord);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r1 = new LinearLayout(this);
        LinearLayout r2 = new LinearLayout(this);
        tvStSpeed = statCell(r1, "Kecepatan");
        tvStDist = statCell(r1, "Jarak");
        tvStDur = statCell(r2, "Durasi");
        tvStBear = statCell(r2, "Arah");
        grid.addView(r1); grid.addView(r2);
        c.addView(grid, margin(0, dp(6), 0, 0));
        tvStAcc = text("Akurasi: 5 m", 11, C_SUB, false);
        c.addView(tvStAcc);
        // Jarak posisi ASLI vs posisi simulasi (pengingat seberapa jauh "kita pindah")
        tvStReal = text("Posisi ASLI: \u2014", 11, C_BLUE, false);
        c.addView(tvStReal, margin(0, dp(2), 0, 0));
        tvStVerify = text("", 11, C_SUB, false);
        c.addView(tvStVerify);
        // Teks progres rute di bawah bar progres
        tvStProg = text("", 11, C_GREEN, false);
        c.addView(tvStProg, margin(0, dp(2), 0, 0));

        routeProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        routeProgress.getProgressDrawable().setColorFilter(C_GREEN, android.graphics.PorterDuff.Mode.SRC_IN);
        routeProgress.setMax(1000);
        c.addView(routeProgress, margin(0, dp(6), 0, 0));

        LinearLayout row = new LinearLayout(this);
        btnPause = miniBtn("JEDA", C_ORANGE);
        btnPause.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (svc != null) svc.togglePause(); }
        });
        Button stop = miniBtn("HENTIKAN SIMULASI", C_RED);
        stop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (svc != null) svc.stopAll(); }
        });
        row.addView(btnPause); row.addView(stop);
        c.addView(row, margin(0, dp(8), 0, 0));
        c.addView(text("Simulasi tetap berjalan di latar walau aplikasi ditutup \u2014 kendali lewat "
                + "notifikasi (JEDA / HENTIKAN).", 10, C_SUB, false), margin(0, dp(4), 0, 0));
        return c;
    }

    private TextView statCell(LinearLayout row, String label) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = text("\u2014", 14, C_TXT, true);
        TextView l = text(label, 10, C_SUB, false);
        cell.addView(v); cell.addView(l);
        row.addView(cell);
        return v;
    }

    // ================= Aksi utama =================

    private void chooseLocation(double la, double lo, String name) {
        pickMode = null;
        mapPanel.setPickHint(null);
        tgtLat = la; tgtLng = lo;
        lastAddr = name != null ? name : "";
        prefs.edit().putLong("tgtLat", Double.doubleToLongBits(la))
              .putLong("tgtLng", Double.doubleToLongBits(lo)).apply();
        mapPanel.setTarget(la, lo, true);
        tvAddr.setText(lastAddr.isEmpty() ? "Lokasi terpilih" : lastAddr);
        tvCoord.setText(fmtCoord(la, lo));
        reverseGeocode(la, lo);
    }

    private void doTeleport() {
        ensureServiceStarted();
        if (svc != null) {
            svc.teleport(tgtLat, tgtLng);
            follow = true;
            toast("Teleport: " + (lastAddr.isEmpty() ? fmtCoord(tgtLat, tgtLng) : lastAddr));
            maybeBatteryPrompt();
            // Bila simulasi RUTE sedang berjalan, titik awal pindah ke lokasi baru:
            // ambil ulang rute jalan dari titik baru ke B lalu pasang ke service.
            if (svc.getMode().equals(SimEngine.MODE_ROUTE) && bLat != null && followRoad) {
                aLat = tgtLat; aLng = tgtLng;
                persistRoute();
                mapPanel.setRoute(aLat, aLng, bLat, bLng);
                updateRouteLabels();
                fetchRoad(false);
            }
        }
    }

    private void doStartRandom() {
        ensureServiceStarted();
        if (svc != null) {
            if (svc.startRandom(tgtLat, tgtLng, radiusM, pattern, intervalMs)) {
                follow = true;
                toast("Random " + pattern + " dimulai (radius " + fmtRadius(radiusM) + ")");
                maybeBatteryPrompt();
            } else {
                String err = svc.lastError();
                toast(err != null ? err : "Gagal memulai simulasi");
            }
        }
    }

    private void doStartRoute() {
        if (aLat == null || bLat == null) {
            toast("Pilih titik A dan B dulu (ketuk peta)");
            return;
        }
        ensureServiceStarted();
        if (svc != null) {
            // Bila "ikuti jalan" aktif tetapi rute jalan belum terambil, coba ambil
            // dulu (sinkron singkat sudah dilakukan di fetchRoad sebelumnya).
            boolean ok = svc.startRoute(aLat, aLng, bLat, bLng, speedKmh, loopRoute, roadPts);
            if (ok) {
                follow = true;
                String mode = roadPts != null ? "menyusuri jalan" : "garis lurus";
                toast("Rute A\u2192B dimulai (" + mode + ") \u00B7 " + (int) speedKmh + " km/h");
                maybeBatteryPrompt();
                if (followRoad && roadPts == null) fetchRoad(false); // fallback: coba lagi
            } else {
                String err = svc.lastError();
                toast(err != null ? err : "Gagal memulai rute");
            }
        }
    }

    private void ensureServiceStarted() {
        try { startService(new Intent(this, MockLocationService.class)); } catch (Exception ignored) {}
    }

    /**
     * Sekali saja: bila optimasi baterai belum dimatikan, tawarkan saat simulasi
     * pertama kali dimulai. Tanpa pengecualian ini banyak HP mematikan simulasi
     * di latar belakang setelah beberapa menit.
     */
    private void maybeBatteryPrompt() {
        if (prefs.getBoolean("batPrompted", false)) return;
        prefs.edit().putBoolean("batPrompted", true).apply();
        if (MockStatus.isBatteryOptimizationIgnored(this)) return;
        new AlertDialog.Builder(this)
            .setTitle("Izinkan berjalan di latar belakang")
            .setMessage("Agar simulasi GPS tetap berjalan walau aplikasi ditutup atau layar mati, "
                    + "matikan optimasi baterai untuk GPS Changer.\n\nTanpa ini, beberapa HP "
                    + "(Xiaomi, Oppo, Vivo, Samsung, dll.) bisa menghentikan simulasi di latar.")
            .setPositiveButton("MATIKAN SEKARANG", (d, w) -> MockStatus.requestIgnoreBattery(this))
            .setNegativeButton("NANTI", null)
            .show();
    }

    /** Info "apa yang baru" v2.3 \u2014 tampil sekali saja setelah update. */
    private void showWhatsNewOnce() {
        if (prefs.getBoolean("whatsNew23", false)) return;
        prefs.edit().putBoolean("whatsNew23", true).apply();
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Baru di v2.3")
                    .setMessage("\u2022 Simulasi tetap berjalan di latar walau aplikasi ditutup "
                            + "\u2014 kendali lewat notifikasi: JEDA/LANJUTKAN & HENTIKAN.\n"
                            + "\u2022 Bila sistem membunuh proses, simulasi otomatis dipulihkan "
                            + "dari posisi terakhir.\n"
                            + "\u2022 Tombol \u25CE di peta: ikuti pin simulasi lagi setelah menggeser peta.\n"
                            + "\u2022 Tekan lama peta: teleport cepat ke titik itu.\n"
                            + "\u2022 Jarak posisi asli \u2194 simulasi tampil di kartu status.\n"
                            + "\u2022 Perbaikan: membuka ulang aplikasi saat simulasi berjalan "
                            + "tidak lagi mematikan mock GPS.")
                    .setPositiveButton("MENGERTI", null)
                    .show();
            }
        }, 900);
    }

    private void probeMock() {
        if (svc != null) svc.probeMock();
    }

    // ================= Service callbacks =================

    @Override public void onServiceConnected(ComponentName name, IBinder service) {
        svc = ((MockLocationService.LocalBinder) service).getService();
        svc.setListener(this);
        bound = true;
        svc.probeMock();
    }

    @Override public void onServiceDisconnected(ComponentName name) { svc = null; bound = false; }

    @Override
    public void onUpdate(MockLocationService.Snapshot s) {
        // Banner & pill mengikuti status mock location + status latar belakang
        if (s.status != MockLocationService.STATUS_IDLE) {
            banner.setVisibility(View.GONE);
            pill(tvPill, 0xFF1E3B2B, C_GREEN);
            tvPill.setText("AKTIF DI LATAR");
        } else if (s.mockCapable) {
            banner.setVisibility(View.GONE);
            pill(tvPill, 0xFF1E2A3B, C_BLUE);
            tvPill.setText("SIAP \u2713");
        } else {
            banner.setVisibility(View.VISIBLE);
            pill(tvPill, 0xFF3B1E1E, C_RED);
            tvPill.setText("MOCK OFF");
        }
        mapPanel.setFollowActive(follow && s.status != MockLocationService.STATUS_IDLE);

        // Posisi ASLI: gabungkan dari listener lokal & service (jaga yang terbaru)
        boolean realNow = hasReal || s.hasReal;
        if (realNow) {
            // service selalu mengirim nilai terakhirnya; pakai yang tersedia
            double rla = s.hasReal ? s.realLat : realLat;
            double rlo = s.hasReal ? s.realLng : realLng;
            realLat = rla; realLng = rlo; hasReal = true;
            mapPanel.setRealPosition(rla, rlo);
        }

        boolean running = s.status != MockLocationService.STATUS_IDLE;
        statsCard.setVisibility(running ? View.VISIBLE : View.GONE);
        if (!running) {
            mapPanel.setSimPosition(null, null);
            return;
        }
        tvStCoord.setText(fmtCoord(s.lat, s.lng));
        tvStSpeed.setText(String.format(Locale.US, "%.1f km/h", s.speedKmh));
        tvStDist.setText(SimEngine.fmtDistance(s.distanceM));
        tvStDur.setText(SimEngine.fmtDuration(s.elapsedS));
        tvStBear.setText(String.format(Locale.US, "%.0f\u00B0", s.bearingDeg));
        tvStAcc.setText("Akurasi: " + (int) s.accuracyM + " m");
        // Posisi ASLI + jaraknya ke posisi simulasi
        if (hasReal) {
            double dj = SimEngine.haversineM(realLat, realLng, s.lat, s.lng);
            tvStReal.setText("Posisi ASLI: " + fmtCoord(realLat, realLng)
                    + "  \u00B7  jarak " + SimEngine.fmtDistance(dj));
        } else {
            tvStReal.setText("Posisi ASLI: belum terbaca \u2014 ketuk ME di peta");
        }
        // Baris info bawah kartu status: posisi asli + verifikasi mock
        StringBuilder sb = new StringBuilder();
        if (s.grabbingReal) sb.append("Mengambil posisi asli\u2026 (mock jeda beberapa detik)");
        else if (hasReal) sb.append("Posisi ASLI: ").append(fmtCoord(realLat, realLng));
        if (s.mockError != null) {
            if (sb.length() > 0) sb.append("  \u00B7  ");
            sb.append(s.mockError);
        } else if (s.hasVerify) {
            if (sb.length() > 0) sb.append("  \u00B7  ");
            sb.append("Mock GPS: ").append(fmtCoord(s.verifyLat, s.verifyLng));
        }
        tvStVerify.setText(sb.toString());

        if (s.routeProgress >= 0) {
            routeProgress.setVisibility(View.VISIBLE);
            routeProgress.setProgress((int) (s.routeProgress * 1000));
            tvStProg.setVisibility(View.VISIBLE);
            tvStProg.setText("Rute: " + (int) (s.routeProgress * 100) + "% tempuh"
                    + (s.routeOnRoad ? " (menyusuri jalan)" : ""));
        } else {
            routeProgress.setVisibility(View.GONE);
            tvStProg.setVisibility(View.GONE);
        }

        btnPause.setText(s.status == MockLocationService.STATUS_PAUSED ? "LANJUTKAN" : "JEDA");

        mapPanel.setSimPosition(s.lat, s.lng);
        if (follow) mapPanel.centerSim(s.lat, s.lng);
    }

    // ================= MapPanel.Listener =================

    @Override public void onTargetChanged(double lat, double lng) {
        tgtLat = lat; tgtLng = lng;
        prefs.edit().putLong("tgtLat", Double.doubleToLongBits(lat))
              .putLong("tgtLng", Double.doubleToLongBits(lng)).apply();
        tvCoord.setText(fmtCoord(lat, lng));
        reverseGeocode(lat, lng);
    }

    @Override public void onRoutePointChanged(char which, double lat, double lng) {
        setRoutePoint(which, lat, lng);
    }

    @Override public void onUserPan() { follow = false; }
    /** Tombol "ME" di peta: ambil posisi asli, tandai, dan pusatkan peta ke sana. */
    @Override public void onRealLocationTap() {
        if (svc != null) svc.grabRealLocation();
        if (hasReal) {
            mapPanel.centerReal(realLat, realLng);
            toast("Posisi asli: " + fmtCoord(realLat, realLng));
        } else {
            toast("Mengambil posisi GPS asli\u2026 tunggu beberapa detik");
        }
    }

    /** Tombol \u25CE di peta: kembalikan mode ikuti pin simulasi setelah pengguna menggeser peta. */
    @Override public void onFollowTap() {
        follow = true;
        mapPanel.setFollowActive(true);
        if (svc != null && svc.getStatus() != MockLocationService.STATUS_IDLE) {
            MockLocationService.Snapshot s = svc.snapshot();
            mapPanel.centerSim(s.lat, s.lng);
        }
        toast("Peta mengikuti pin simulasi lagi");
    }

    /** Tekan lama peta: tawarkan teleport cepat ke titik itu (dengan konfirmasi). */
    @Override public void onLongPressAt(double lat, double lng) {
        if (pickMode != null) {
            // Tekan lama saat mode pilih titik A/B juga berlaku memilih titik
            char w = pickMode.equals("A") ? 'A' : 'B';
            pickMode = null;
            mapPanel.setPickHint(null);
            setRoutePoint(w, lat, lng);
            return;
        }
        final double la = lat, lo = lng;
        new AlertDialog.Builder(this)
            .setTitle("Teleport ke sini?")
            .setMessage(fmtCoord(la, lo))
            .setPositiveButton("TELEPORT", (d, w) -> {
                chooseLocation(la, lo, null);
                doTeleport();
            })
            .setNegativeButton("BATAL", null)
            .show();
    }

    @Override public void onTapAt(double lat, double lng) {
        if (pickMode != null) {
            char w = pickMode.equals("A") ? 'A' : 'B';
            pickMode = null;
            mapPanel.setPickHint(null);
            setRoutePoint(w, lat, lng);
        } else {
            chooseLocation(lat, lng, null);
        }
    }

    // ================= Geocoder balik =================

    private void reverseGeocode(final double la, final double lo) {
        if (!Geocoder.isPresent()) return;
        new Thread(new Runnable() {
            @Override public void run() {
                String addr = null;
                try {
                    Geocoder g = new Geocoder(MainActivity.this, Locale.getDefault());
                    List<android.location.Address> r = g.getFromLocation(la, lo, 1);
                    if (r != null && !r.isEmpty()) {
                        android.location.Address a = r.get(0);
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i <= Math.min(3, a.getMaxAddressLineIndex()); i++) {
                            if (sb.length() > 0) sb.append(", ");
                            sb.append(a.getAddressLine(i));
                        }
                        addr = sb.length() > 0 ? sb.toString() : null;
                    }
                } catch (Exception e) { addr = null; }
                final String f = addr;
                ui.post(new Runnable() {
                    @Override public void run() {
                        // Selalu mutakhirkan alamat dengan hasil geocoder (lebih akurat)
                        if (f != null) tvAddr.setText(f);
                    }
                });
            }
        }).start();
    }

    // ================= Favorit =================

    private JSONArray loadFavs() {
        try { return new JSONArray(prefs.getString("favs", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    private void saveFavDialog() {
        final EditText et = new EditText(this);
        et.setHint("Nama favorit (contoh: Kantor)");
        et.setTextColor(C_TXT);
        et.setHintTextColor(C_SUB);
        et.setText(lastAddr.isEmpty() ? "Titik " + (loadFavs().length() + 1) : lastAddr);
        new AlertDialog.Builder(this)
            .setTitle("Simpan favorit")
            .setView(et)
            .setPositiveButton("SIMPAN", new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int w) {
                    try {
                        JSONArray arr = loadFavs();
                        JSONObject o = new JSONObject();
                        o.put("n", et.getText().toString().trim());
                        o.put("la", tgtLat);
                        o.put("lo", tgtLng);
                        o.put("ts", System.currentTimeMillis());
                        arr.put(o);
                        while (arr.length() > 20) {
                            JSONArray n = new JSONArray();
                            for (int i = 1; i < arr.length(); i++) n.put(arr.get(i));
                            arr = n;
                        }
                        prefs.edit().putString("favs", arr.toString()).apply();
                        refreshFavChips();
                        toast("Favorit tersimpan");
                    } catch (Exception ignored) {}
                }
            })
            .setNegativeButton("BATAL", null)
            .show();
    }

    // ================= Izin & GPS asli =================

    private void requestNeededPermissions() {
        ArrayList<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty())
            requestPermissions(need.toArray(new String[0]), 10);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] g) {
        if (code == 10) requestReal();
    }

    private boolean realRegistered = false;

    private void requestReal() {
        if (realRegistered) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, new LocationListener() {
                @Override public void onLocationChanged(Location l) {
                    // Abaikan lokasi mock (dari simulasi sendiri) supaya variabel
                    // "real" benar-benar berisi posisi ASLI perangkat.
                    boolean isMock = Build.VERSION.SDK_INT >= 31 ? l.isMock() : l.isFromMockProvider();
                    if (isMock) return;
                    hasReal = true; realLat = l.getLatitude(); realLng = l.getLongitude();
                    mapPanel.setRealPosition(realLat, realLng);
                }
                @Override public void onStatusChanged(String p, int s, Bundle e) {}
                @Override public void onProviderEnabled(String p) {}
                @Override public void onProviderDisabled(String p) {}
            });
            realRegistered = true;
        } catch (Exception ignored) {}
    }

    // ================= Util UI =================

    private LinearLayout cardContainer(int color) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(14));
        c.setBackground(bg);
        return c;
    }

    /** Kartu berjudul (null = tanpa judul). Sudah otomatis ditambahkan ke parent. */
    private LinearLayout card(String title, LinearLayout parent) {
        LinearLayout c = cardContainer(C_CARD);
        if (title != null && title.length() > 0)
            c.addView(text(title, 13, C_GREEN, true), margin(0, 0, 0, dp(6)));
        parent.addView(c, margin(0, dp(4), 0, 0));
        return c;
    }

    private TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }

    private Button chip(String label, boolean on, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTextColor(on ? C_GREEN : C_TXT);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinHeight(0);
        b.setMinWidth(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(on ? C_GREEN_TINT : C_CARD2);
        bg.setCornerRadius(dp(17));
        bg.setStroke(dp(1), on ? C_GREEN : 0x33FFFFFF);
        b.setBackground(bg);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        lp.setMargins(dp(0), 0, dp(6), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private Button chip(String label, boolean on, View.OnClickListener l, View.OnLongClickListener ll) {
        Button b = chip(label, on, l);
        b.setOnLongClickListener(ll);
        return b;
    }

    private Button miniBtn(String label, int color) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(color);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinHeight(0);
        b.setMinWidth(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x22000000);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x44FFFFFF);
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        lp.setMargins(0, 0, dp(6), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private Button bigBtn(String label, int color) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(0xFF0B0E12);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinWidth(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(14));
        b.setBackground(bg);
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        return b;
    }

    private EditText inputField(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(C_SUB);
        e.setTextColor(C_TXT);
        e.setTextSize(13);
        e.setMaxLines(1);
        e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD2);
        bg.setCornerRadius(dp(10));
        e.setBackground(bg);
        e.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return e;
    }

    private void pill(TextView t, int bgColor, int fgColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(12));
        t.setBackground(bg);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        t.setTextColor(fgColor);
    }

    private LinearLayout.LayoutParams margin(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(l, t, r, b);
        return p;
    }

    private String fmtCoord(double la, double lo) {
        return String.format(Locale.US, "%.5f, %.5f", la, lo);
    }

    private String fmt5(double v) {
        return String.format(Locale.US, "%.5f", v);
    }

    private String fmt1s(long ms) {
        return String.format(Locale.US, "%.1f detik", ms / 1000.0);
    }

    private String fmtRadius(double m) {
        if (m >= 1000) return String.format(Locale.US, "%.0f km", m / 1000);
        return String.format(Locale.US, "%.0f m", m);
    }

    private Double loadOpt(String key) {
        if (!prefs.contains(key)) return null;
        return Double.longBitsToDouble(prefs.getLong(key, 0));
    }

    private void putOpt(SharedPreferences.Editor e, String key, Double v) {
        if (v == null) e.remove(key);
        else e.putLong(key, Double.doubleToLongBits(v));
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
