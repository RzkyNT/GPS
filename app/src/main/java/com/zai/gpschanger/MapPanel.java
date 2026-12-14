package com.zai.gpschanger;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.preference.PreferenceManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.osmdroid.config.Configuration;
import org.osmdroid.events.MapEventsReceiver;
import org.osmdroid.events.MapListener;
import org.osmdroid.events.ScrollEvent;
import org.osmdroid.events.ZoomEvent;
import org.osmdroid.tileprovider.tilesource.TileSourceFactory;
import org.osmdroid.util.GeoPoint;
import org.osmdroid.views.MapView;
import org.osmdroid.views.overlay.MapEventsOverlay;
import org.osmdroid.views.overlay.Marker;
import org.osmdroid.views.overlay.Polyline;

import java.util.ArrayList;

/**
 * Panel peta interaktif (OpenStreetMap via osmdroid, tanpa API key).
 * UX ramah pengguna: ketuk peta untuk memilih lokasi, geser pin untuk fine-tune,
 * tombol zoom & ikuti, penanda rute A/B, serta penanda posisi simulasi.
 * Pengguna tidak perlu menulis longitude/latitude manual.
 */
public class MapPanel implements Marker.OnMarkerDragListener {

    public interface Listener {
        void onTargetChanged(double lat, double lng);
        void onRoutePointChanged(char which, double lat, double lng);
        void onUserPan();
        void onTapAt(double lat, double lng);
        void onRealLocationTap();  // tombol "ME": ambil posisi asli & pusatkan peta ke sana
        void onFollowTap();        // tombol "◎": ikuti pin simulasi lagi setelah digeser
        void onLongPressAt(double lat, double lng); // tekan lama peta: teleport cepat
    }

    private final Context ctx;
    private final MapView map;
    private final FrameLayout container;
    private final Listener listener;
    private final TextView pickHint;

    private Marker targetMarker, aMarker, bMarker, simMarker, realMarker;
    private Polyline routeLine;   // garis lurus A-B (fallback)
    private Polyline roadLine;    // rute menyusuri jalan (dari OSRM)
    private Button followBtn;
    private boolean programmatic = false;

    public MapPanel(Context c, Listener l) {
        ctx = c;
        listener = l;

        // Wajib sebelum MapView dibuat: konfigurasi osmdroid (user agent + cache)
        try {
            Configuration.getInstance().load(c, PreferenceManager.getDefaultSharedPreferences(c));
        } catch (Exception ignored) {}
        Configuration.getInstance().setUserAgentValue(c.getPackageName());

        map = new MapView(c);
        map.setTileSource(TileSourceFactory.MAPNIK);
        map.setMultiTouchControls(true);
        try {
            map.getZoomController().setVisibility(
                    org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER);
        } catch (Exception ignored) {}
        map.getController().setZoom(15.0);
        map.getController().setCenter(new GeoPoint(Presets.DEFAULT_LAT, Presets.DEFAULT_LNG));
        map.setTilesScaledToDpi(true);

        // Deteksi pan manual oleh pengguna (untuk mematikan mode ikuti)
        map.addMapListener(new MapListener() {
            @Override public boolean onScroll(ScrollEvent event) {
                if (!programmatic && listener != null) listener.onUserPan();
                return false;
            }
            @Override public boolean onZoom(ZoomEvent event) { return false; }
        });

        // Ketuk area kosong peta = pilih titik (target / titik A / titik B sesuai mode)
        map.getOverlays().add(new MapEventsOverlay(new MapEventsReceiver() {
            @Override public boolean singleTapConfirmedHelper(GeoPoint p) {
                if (p != null && listener != null) listener.onTapAt(p.getLatitude(), p.getLongitude());
                return false;
            }
            @Override public boolean longPressHelper(GeoPoint p) {
                // Tekan lama peta = teleport cepat ke titik itu (dengan konfirmasi)
                if (p != null && listener != null)
                    listener.onLongPressAt(p.getLatitude(), p.getLongitude());
                return false;
            }
        }));

        container = new FrameLayout(c);
        container.addView(map, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Tombol zoom & re-center di sisi kanan peta
        container.addView(buildSideButtons(),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));

        // Banner mode pilih titik A/B
        pickHint = new TextView(c);
        pickHint.setTextColor(0xFFFFFFFF);
        pickHint.setTextSize(13);
        pickHint.setTypeface(null, Typeface.BOLD);
        pickHint.setGravity(Gravity.CENTER);
        pickHint.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE64A9EFF);
        bg.setCornerRadius(dp(18));
        pickHint.setBackground(bg);
        pickHint.setVisibility(View.GONE);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hp.topMargin = dp(10);
        container.addView(pickHint, hp);

        // Atribusi OpenStreetMap (wajib menurut ketentuan tile OSM)
        TextView att = new TextView(c);
        att.setText("\u00A9 OpenStreetMap contributors");
        att.setTextColor(0x99000000);
        att.setTextSize(10);
        FrameLayout.LayoutParams ap = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        ap.leftMargin = dp(8);
        ap.bottomMargin = dp(4);
        container.addView(att, ap);
    }

    private LinearLayout buildSideButtons() {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);

        Button zi = sideBtn("+");
        zi.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { map.getController().zoomIn(); }
        });
        Button zo = sideBtn("\u2212");
        zo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { map.getController().zoomOut(); }
        });
        Button rc = sideBtn("\u25C9");
        rc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { centerOnTarget(); }
        });
        // Tombol posisi ASLI: ambil GPS asli perangkat, tandai di peta, pusatkan ke sana
        Button me = sideBtn("ME");
        me.setTextSize(13);
        me.setTextColor(0xFF4A9EFF);
        me.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (listener != null) listener.onRealLocationTap(); }
        });

        // Tombol IKUTI: setelah pengguna menggeser peta sendiri, kembalikan mode
        // ikuti agar peta terus mengikuti pin simulasi yang bergerak.
        followBtn = sideBtn("\u25CE");
        followBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (listener != null) listener.onFollowTap(); }
        });

        col.addView(zi); col.addView(zo); col.addView(rc); col.addView(followBtn); col.addView(me);
        return col;
    }

    /** Tandai tombol ikuti aktif (hijau) / nonaktif (abu) sesuai mode ikuti. */
    public void setFollowActive(boolean on) {
        if (followBtn != null) followBtn.setTextColor(on ? 0xFF22D07A : 0xFF9AA0AC);
    }

    private Button sideBtn(String label) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setTextSize(16);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(0xFFEDEFF3);
        b.setAllCaps(false);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(dp(44));
        b.setMinHeight(dp(44));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xD91A1D24);
        bg.setCornerRadius(dp(22));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    // ---------- Penanda ----------

    private Marker makeMarker(String title, int color, String letter) {
        return makeMarker(title, color, letter, true);
    }

    private Marker makeMarker(String title, int color, String letter, boolean draggable) {
        Marker m = new Marker(map);
        m.setPosition(new GeoPoint(0, 0));
        m.setIcon(dotIcon(color, letter));
        m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER);
        m.setDraggable(draggable);
        if (draggable) m.setOnMarkerDragListener(this);
        m.setTitle(title);
        map.getOverlays().add(m);
        return m;
    }

    /** Ikon lingkaran berwarna (opsional huruf) — digambar sendiri, tanpa dependensi resource. */
    private android.graphics.drawable.Drawable dotIcon(int color, String letter) {
        int d = dp(26);
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(d, d,
                android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas cv = new android.graphics.Canvas(bmp);
        float r = d / 2f, cx = r, cy = r;
        android.graphics.Paint p = new android.graphics.Paint();
        p.setAntiAlias(true);
        p.setColor(color);
        cv.drawCircle(cx, cy, r - dp(2), p);
        android.graphics.Paint w = new android.graphics.Paint();
        w.setAntiAlias(true);
        w.setColor(0xFFFFFFFF);
        w.setStyle(android.graphics.Paint.Style.STROKE);
        w.setStrokeWidth(dp(2.5f));
        cv.drawCircle(cx, cy, r - dp(2), w);
        if (letter != null) {
            android.graphics.Paint t = new android.graphics.Paint();
            t.setAntiAlias(true);
            t.setColor(0xFFFFFFFF);
            t.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            t.setTextSize(d * 0.48f);
            t.setTextAlign(android.graphics.Paint.Align.CENTER);
            float ty = cy - (t.ascent() + t.descent()) / 2f;
            cv.drawText(letter, cx, ty, t);
        }
        return new android.graphics.drawable.BitmapDrawable(ctx.getResources(), bmp);
    }

    /** Pindahkan pin target (lokasi yang akan dipakai untuk teleport/random). */
    public void setTarget(double la, double lo, boolean center) {
        if (targetMarker == null) targetMarker = makeMarker("Target", 0xFF22D07A, null);
        targetMarker.setPosition(new GeoPoint(la, lo));
        if (center) centerOn(la, lo);
    }

    public void centerOnTarget() {
        if (targetMarker != null) centerOn(targetMarker.getPosition().getLatitude(),
                targetMarker.getPosition().getLongitude());
    }

    /** Pusatkan peta ke posisi simulasi (mode ikuti, tanpa animasi agar tidak berat). */
    public void centerSim(double la, double lo) {
        programmatic = true;
        map.getController().setCenter(new GeoPoint(la, lo));
        map.invalidate();
        map.postDelayed(new Runnable() {
            @Override public void run() { programmatic = false; }
        }, 400);
    }

    private void centerOn(double la, double lo) {
        programmatic = true;
        map.getController().animateTo(new GeoPoint(la, lo));
        map.postDelayed(new Runnable() {
            @Override public void run() { programmatic = false; }
        }, 800);
    }

    /** Gambar/mutakhirkan rute A->B di peta. Null = titik belum dipilih. */
    public void setRoute(Double aLa, Double aLo, Double bLa, Double bLo) {
        if (aLa != null && aLo != null) {
            if (aMarker == null) aMarker = makeMarker("Titik A", 0xFF4A9EFF, "A");
            aMarker.setPosition(new GeoPoint(aLa, aLo));
        }
        if (bLa != null && bLo != null) {
            if (bMarker == null) bMarker = makeMarker("Titik B", 0xFFFF5A5F, "B");
            bMarker.setPosition(new GeoPoint(bLa, bLo));
        }
        if (aLa != null && bLa != null) {
            if (routeLine == null) {
                routeLine = new Polyline(map);
                routeLine.setColor(0xFF22D07A);
                routeLine.setWidth(9f);
                map.getOverlays().add(routeLine);
            }
            ArrayList<GeoPoint> pts = new ArrayList<>();
            pts.add(new GeoPoint(aLa, aLo));
            pts.add(new GeoPoint(bLa, bLo));
            routeLine.setPoints(pts);
            map.invalidate();
        }
    }

    public void clearRoute() {
        if (aMarker != null) { map.getOverlays().remove(aMarker); aMarker = null; }
        if (bMarker != null) { map.getOverlays().remove(bMarker); bMarker = null; }
        if (routeLine != null) { map.getOverlays().remove(routeLine); routeLine = null; }
        if (roadLine != null) { map.getOverlays().remove(roadLine); roadLine = null; }
        map.invalidate();
    }

    /**
     * Gambar rute menyusuri jalan (daftar titik hasil OSRM). Null = hapus.
     * Digambar tebal warna hijau muda; garis lurus A-B tetap tampil tipis
     * sebagai pembanding.
     */
    public void setRoadPolyline(java.util.List<double[]> pts) {
        if (roadLine != null) { map.getOverlays().remove(roadLine); roadLine = null; }
        if (pts == null || pts.size() < 2) { map.invalidate(); return; }
        roadLine = new Polyline(map);
        roadLine.setColor(0xFF7BE382);
        roadLine.setWidth(11f);
        ArrayList<GeoPoint> gpts = new ArrayList<>();
        for (double[] p : pts) gpts.add(new GeoPoint(p[0], p[1]));
        roadLine.setPoints(gpts);
        map.getOverlays().add(roadLine);
        map.invalidate();
    }

    /** Penanda posisi simulasi (lingkaran oranye). Null lat = sembunyikan. */
    public void setSimPosition(Double la, Double lo) {
        if (la == null || lo == null) {
            if (simMarker != null) { map.getOverlays().remove(simMarker); simMarker = null; }
            map.invalidate();
            return;
        }
        if (simMarker == null) {
            simMarker = new Marker(map);
            simMarker.setPosition(new GeoPoint(la, lo));
            simMarker.setIcon(dotIcon(0xFFFF9F2A, null));
            simMarker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER);
            simMarker.setTitle("Posisi simulasi");
            map.getOverlays().add(simMarker);
        }
        simMarker.setPosition(new GeoPoint(la, lo));
        map.invalidate();
    }

    /** Penanda posisi ASLI perangkat (lingkaran biru). Null lat = sembunyikan. */
    public void setRealPosition(Double la, Double lo) {
        if (la == null || lo == null) {
            if (realMarker != null) { map.getOverlays().remove(realMarker); realMarker = null; }
            map.invalidate();
            return;
        }
        if (realMarker == null) {
            realMarker = new Marker(map);
            realMarker.setPosition(new GeoPoint(la, lo));
            realMarker.setIcon(dotIcon(0xFF35C4F0, null));
            realMarker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER);
            realMarker.setTitle("Posisi asli perangkat");
            map.getOverlays().add(realMarker);
        }
        realMarker.setPosition(new GeoPoint(la, lo));
        map.invalidate();
    }

    /** Pusatkan peta ke posisi asli (tanpa animasi berat). */
    public void centerReal(double la, double lo) {
        programmatic = true;
        map.getController().setCenter(new GeoPoint(la, lo));
        map.invalidate();
        map.postDelayed(new Runnable() {
            @Override public void run() { programmatic = false; }
        }, 400);
    }

    // ---------- Interaksi ----------

    @Override public void onMarkerDrag(Marker m) {
        GeoPoint p = m.getPosition();
        if (m == targetMarker && listener != null) listener.onTargetChanged(p.getLatitude(), p.getLongitude());
        else if (m == aMarker && listener != null) listener.onRoutePointChanged('A', p.getLatitude(), p.getLongitude());
        else if (m == bMarker && listener != null) listener.onRoutePointChanged('B', p.getLatitude(), p.getLongitude());
    }

    @Override public void onMarkerDragStart(Marker m) { }

    @Override public void onMarkerDragEnd(Marker m) { onMarkerDrag(m); }

    public void setPickHint(String text) {
        if (text == null) { pickHint.setVisibility(View.GONE); }
        else { pickHint.setText(text); pickHint.setVisibility(View.VISIBLE); }
    }

    public View getView() { return container; }

    public MapView getMap() { return map; }

    public void onResume() { map.onResume(); }
    public void onPause() { map.onPause(); }

    private int dp(float v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }
}
