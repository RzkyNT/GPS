package com.zai.gpschanger;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Foreground service yang menjalankan simulasi lokasi via Android Mock Location Provider.
 * Mode: Teleport, Random movement, dan Rute A -> B.
 * Rute A->B bisa MENYUSURI JALAN ASLI (daftar titik dari OSRM) atau garis lurus
 * sebagai fallback bila rute jalan tidak tersedia.
 */
public class MockLocationService extends Service {

    public static final String CH_ID = "gps_sim_channel";
    public static final int NOTIF_ID = 1;
    public static final String ACTION_STOP = "com.zai.gpschanger.STOP";
    public static final String ACTION_PAUSE = "com.zai.gpschanger.PAUSE";

    public static final int STATUS_IDLE = 0;
    public static final int STATUS_RUNNING = 1;
    public static final int STATUS_PAUSED = 2;

    /** Snapshot status yang dikirim ke Activity. */
    public static class Snapshot {
        public int status;
        public String mode;
        public double lat, lng, speedKmh, bearingDeg, accuracyM, altitudeM;
        public double distanceM;
        public long elapsedS;
        public double routeProgress; // 0..1, -1 bila bukan mode rute
        public boolean hasVerify;
        public double verifyLat, verifyLng;
        public String mockError;
        public boolean mockCapable;
        // Posisi asli perangkat (bukan simulasi) — untuk ditampilkan di peta
        public boolean hasReal;
        public double realLat, realLng;
        public boolean grabbingReal;  // true saat sedang mengambil posisi asli
        public boolean routeOnRoad;   // true bila rute mengikuti jalan (bukan garis lurus)
    }

    public interface UpdateListener {
        void onUpdate(Snapshot s);
    }

    public class LocalBinder extends Binder {
        public MockLocationService getService() { return MockLocationService.this; }
    }

    private final Random rnd = new Random();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final IBinder binder = new LocalBinder();
    private android.content.SharedPreferences prefs;

    // Status umum
    private int status = STATUS_IDLE;
    private String mode = SimEngine.MODE_TELEPORT;
    private double lat = -6.2, lng = 106.8167;
    private double bearing = 0, speedKmh = 0;
    private double altitude = 15, accuracy = 5;
    private double distanceTotal = 0;
    private long startedAt = 0;
    private String mockError = null;

    // Konfigurasi random
    private double centerLat = -6.2, centerLng = 106.8167;
    private double radiusM = 500;
    private String pattern = "Jalan Kaki";
    private long intervalMs = 1000;
    private double targetSpeedKmh = 0;
    private long nextRetargetAt = 0;

    // Konfigurasi rute
    private double aLat, aLng, bLat, bLng;
    private double abBearing = 0, routeTotalM = 0, routeTraveledM = 0;
    private double routeSpeedKmh = 40;
    private boolean loop = false;
    // Rute menyusuri jalan (dari OSRM). Null = garis lurus.
    private List<double[]> roadPts = null;      // {lat,lng} berurutan
    private double[] roadCum = null;            // jarak kumulatif antar titik (m)
    private boolean roadDir = true;             // arah loop: true = A->B, false = B->A

    // Internal
    private long lastTickAt = 0;
    private long lastNotifAt = 0;
    private long lastSaveAt = 0;
    private PowerManager.WakeLock wakeLock;
    private LocationManager lm;
    private final List<String> activeProviders = new ArrayList<>();
    private boolean providerActive = false;
    private boolean mockCapable = false;
    private LocationListener verifyListener;
    private boolean hasVerify = false;
    private double verifyLat = 0, verifyLng = 0;
    private UpdateListener listener;

    // Posisi asli & pengambilan posisi asli (real location)
    private boolean hasReal = false;
    private double realLat = 0, realLng = 0;
    private LocationListener realListener;
    private boolean grabbingReal = false;
    private boolean restoreAfterGrab = false;
    private final Runnable grabTimeout = new Runnable() {
        @Override public void run() { finishGrabReal(); }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override public void run() {
            tick();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    public IBinder onBind(Intent intent) { return binder; }

    @Override
    public void onCreate() {
        super.onCreate();
        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        prefs = getSharedPreferences("gpschanger", Context.MODE_PRIVATE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopAll();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_PAUSE.equals(intent.getAction())) {
            // Tombol JEDA/LANJUTKAN dari notifikasi (layanan sudah foreground)
            togglePause();
            return START_STICKY;
        }
        startForegroundTyped(buildNotification(
                intent == null ? "Memulihkan simulasi di latar..." : "Menyiapkan simulasi..."));
        if (intent == null) {
            // Layanan dihidupkan ulang oleh sistem setelah proses dibunuh
            // (START_STICKY): pulihkan simulasi terakhir agar lokasi palsu
            // tidak mati mendadak saat aplikasi sudah ditutup.
            restoreFromPrefs();
        }
        return START_STICKY;
    }

    // ---------- API untuk Activity ----------

    public void setListener(UpdateListener l) {
        listener = l;
        if (l != null) notifyListener();
    }

    public boolean probeMock() {
        // PENTING: jangan pernah sentuh test provider saat simulasi berjalan —
        // add/removeTestProvider di tengah simulasi akan MENGHAPUS mock GPS yang
        // sedang aktif (bug v2.2: membuka ulang aplikasi mematikan mock GPS).
        if (status != STATUS_IDLE || providerActive) {
            mockCapable = true;
            mockError = null;
            notifyListener();
            return mockCapable;
        }
        try {
            try { lm.removeTestProvider(LocationManager.GPS_PROVIDER); } catch (Exception ignored) {}
            lm.addTestProvider(LocationManager.GPS_PROVIDER, false, false, false, false,
                    true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE);
            lm.removeTestProvider(LocationManager.GPS_PROVIDER);
            mockCapable = true;
            mockError = null;
        } catch (SecurityException se) {
            mockCapable = false;
            mockError = "Belum diizinkan sebagai mock location app";
        } catch (Exception e) {
            mockCapable = false;
            mockError = e.getMessage();
        }
        notifyListener();
        return mockCapable;
    }

    public boolean isMockCapable() { return mockCapable; }

    public void teleport(double nLat, double nLng) {
        captureLastReal();
        if (!enableMock()) return;
        lat = nLat; lng = nLng; bearing = 0; speedKmh = 0;
        pushLocation();
        if (status == STATUS_IDLE) {
            // Teleport saat tidak ada simulasi: aktifkan provider mock dan tahan posisi
            mode = SimEngine.MODE_TELEPORT;
            distanceTotal = 0;
            startedAt = System.currentTimeMillis();
            lastTickAt = System.currentTimeMillis();
            status = STATUS_RUNNING;
            beginRun();
        } else {
            if (SimEngine.MODE_RANDOM.equals(mode)) {
                centerLat = nLat; centerLng = nLng;
            }
            if (SimEngine.MODE_ROUTE.equals(mode)) {
                // Teleport saat rute berjalan: pindahkan titik awal ke posisi baru.
                // Titik-titik jalan baru akan dipasang lewat applyRoadRoute() oleh UI.
                aLat = nLat; aLng = nLng;
                if (roadPts != null) {
                    // Paksa fallback garis lurus dulu agar gerakan tetap halus
                    // sampai rute jalan baru selesai diambil.
                    roadPts = null; roadCum = null;
                }
                routeTotalM = SimEngine.haversineM(aLat, aLng, bLat, bLng);
                abBearing = SimEngine.bearingDeg(aLat, aLng, bLat, bLng);
                routeTraveledM = 0;
                roadDir = true;
                bearing = abBearing;
                saveRoadPts(); // roadPts dikosongkan -> hapus simpanan
            }
        }
        saveState();
        notifyListener();
    }

    public boolean startRandom(double cLat, double cLng, double radius, String pat, long interval) {
        captureLastReal();
        if (!enableMock()) return false;
        mode = SimEngine.MODE_RANDOM;
        centerLat = cLat; centerLng = cLng;
        radiusM = Math.max(20, radius);
        pattern = pat;
        intervalMs = Math.max(300, interval);
        lat = cLat; lng = cLng;
        bearing = rnd.nextDouble() * 360;
        speedKmh = 0;
        targetSpeedKmh = SimEngine.patternSpeed(pattern, rnd);
        distanceTotal = 0;
        routeTraveledM = 0;
        startedAt = System.currentTimeMillis();
        lastTickAt = System.currentTimeMillis();
        nextRetargetAt = lastTickAt + intervalMs * 2;
        status = STATUS_RUNNING;
        beginRun();
        saveState();
        return true;
    }

    public boolean startRoute(double nALat, double nALng, double nBLat, double nBLng,
                              double speed, boolean lp, List<double[]> road) {
        double d = (road != null && road.size() >= 2)
                ? RouteFetcher.pathLengthM(road)
                : SimEngine.haversineM(nALat, nALng, nBLat, nBLng);
        if (d < 5) { mockError = "Titik A dan B terlalu berdekatan (min. 5 m)"; notifyListener(); return false; }
        captureLastReal();
        if (!enableMock()) return false;
        mode = SimEngine.MODE_ROUTE;
        aLat = nALat; aLng = nALng; bLat = nBLat; bLng = nBLng;
        roadPts = (road != null && road.size() >= 2) ? road : null;
        buildRoadCum();
        routeTotalM = d;
        routeTraveledM = 0;
        roadDir = true;
        routeSpeedKmh = SimEngine.clampKmh(speed);
        loop = lp;
        lat = aLat; lng = aLng;
        bearing = roadPts != null ? segmentBearing(0) : SimEngine.bearingDeg(aLat, aLng, bLat, bLng);
        speedKmh = 0;
        targetSpeedKmh = routeSpeedKmh;
        distanceTotal = 0;
        startedAt = System.currentTimeMillis();
        lastTickAt = System.currentTimeMillis();
        status = STATUS_RUNNING;
        beginRun();
        saveRoadPts();
        saveState();
        return true;
    }

    /** Ganti titik-titik rute jalan saat simulasi rute sedang berjalan (mis. setelah teleport). */
    public void applyRoadRoute(List<double[]> road) {
        if (!SimEngine.MODE_ROUTE.equals(mode) || road == null || road.size() < 2) return;
        roadPts = road;
        buildRoadCum();
        routeTotalM = RouteFetcher.pathLengthM(road);
        routeTraveledM = 0;
        roadDir = true;
        speedKmh = 0;
        double[] p0 = road.get(0);
        lat = p0[0]; lng = p0[1];
        bearing = segmentBearing(0);
        pushLocation();
        saveRoadPts();
        saveState();
        notifyListener();
    }

    /** Bangun tabel jarak kumulatif untuk interpolasi sepanjang rute jalan. */
    private void buildRoadCum() {
        if (roadPts == null) { roadCum = null; return; }
        roadCum = new double[roadPts.size()];
        roadCum[0] = 0;
        for (int i = 1; i < roadPts.size(); i++) {
            roadCum[i] = roadCum[i - 1] + SimEngine.haversineM(
                    roadPts.get(i - 1)[0], roadPts.get(i - 1)[1],
                    roadPts.get(i)[0], roadPts.get(i)[1]);
        }
        routeTotalM = roadCum[roadCum.length - 1];
    }

    /** Bearing segmen ke-i (arah berjalan dari titik i ke i+1). */
    private double segmentBearing(int i) {
        if (roadPts == null || roadPts.size() < 2) return abBearing;
        int a = Math.min(i, roadPts.size() - 2);
        return SimEngine.bearingDeg(roadPts.get(a)[0], roadPts.get(a)[1],
                roadPts.get(a + 1)[0], roadPts.get(a + 1)[1]);
    }

    /** Interpolasi posisi pada jarak m sepanjang rute jalan (A->B). */
    private double[] roadPosAt(double m) {
        // cari segmen: cum[i] <= m <= cum[i+1]
        int lo = 0, hi = roadCum.length - 1;
        while (lo < hi - 1) {
            int mid = (lo + hi) / 2;
            if (roadCum[mid] <= m) lo = mid; else hi = mid;
        }
        double segLen = roadCum[lo + 1] - roadCum[lo];
        double t = segLen > 0 ? (m - roadCum[lo]) / segLen : 0;
        double[] p1 = roadPts.get(lo), p2 = roadPts.get(lo + 1);
        return new double[]{ p1[0] + (p2[0] - p1[0]) * t, p1[1] + (p2[1] - p1[1]) * t, lo };
    }

    public void togglePause() {
        if (status == STATUS_RUNNING) {
            status = STATUS_PAUSED;
            speedKmh = 0;
            updateNotification("Dijeda - " + coordText());
        } else if (status == STATUS_PAUSED) {
            lastTickAt = System.currentTimeMillis();
            status = STATUS_RUNNING;
            updateNotification("Simulasi berjalan - " + coordText());
        }
        saveState();
        notifyListener();
    }

    public void stopAll() {
        handler.removeCallbacks(tickRunnable);
        if (verifyListener != null) {
            try { lm.removeUpdates(verifyListener); } catch (Exception ignored) {}
        }
        if (realListener != null) {
            try { lm.removeUpdates(realListener); } catch (Exception ignored) {}
        }
        handler.removeCallbacks(grabTimeout);
        grabbingReal = false;
        for (String p : activeProviders) {
            try { lm.removeTestProvider(p); } catch (Exception ignored) {}
        }
        activeProviders.clear();
        providerActive = false;
        // Hapus state tersimpan: pengguna memang berhenti, jangan dipulihkan lagi
        prefs.edit().remove("simState").remove("roadPts").apply();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        status = STATUS_IDLE;
        speedKmh = 0;
        stopForeground(true);
        stopSelf();
        notifyListener();
    }

    public Snapshot snapshot() {
        Snapshot s = new Snapshot();
        s.status = status;
        s.mode = mode;
        s.lat = lat; s.lng = lng;
        s.speedKmh = speedKmh;
        s.bearingDeg = bearing;
        s.accuracyM = accuracy;
        s.altitudeM = altitude;
        s.distanceM = distanceTotal;
        s.elapsedS = startedAt > 0 ? (System.currentTimeMillis() - startedAt) / 1000 : 0;
        s.routeProgress = (SimEngine.MODE_ROUTE.equals(mode) && routeTotalM > 0)
                ? Math.min(1.0, routeTraveledM / routeTotalM) : -1;
        s.hasVerify = hasVerify;
        s.verifyLat = verifyLat; s.verifyLng = verifyLng;
        s.mockError = mockError;
        s.mockCapable = mockCapable;
        s.hasReal = hasReal;
        s.realLat = realLat; s.realLng = realLng;
        s.grabbingReal = grabbingReal;
        s.routeOnRoad = SimEngine.MODE_ROUTE.equals(mode) && roadPts != null;
        return s;
    }

    /** Pesan kesalahan terakhir (untuk toast di UI). */
    public String lastError() { return mockError; }

    /** Status simulasi saat ini (untuk UI memeriksa mode/service berjalan). */
    public int getStatus() { return status; }

    /** Mode simulasi saat ini (Teleport / Random / Rute). */
    public String getMode() { return mode; }

    // ---------- Mesin simulasi ----------

    private void beginRun() {
        if (wakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GPSChanger:sim");
        }
        try { if (!wakeLock.isHeld()) wakeLock.acquire(); } catch (Exception ignored) {}
        startVerifyListener();
        handler.removeCallbacks(tickRunnable);
        handler.post(tickRunnable);
        updateNotification("Simulasi berjalan - " + coordText());
        notifyListener();
    }

    private void startVerifyListener() {
        if (verifyListener == null) {
            verifyListener = new LocationListener() {
                @Override public void onLocationChanged(Location l) {
                    if (l != null) { hasVerify = true; verifyLat = l.getLatitude(); verifyLng = l.getLongitude(); }
                    notifyListener();
                }
                @Override public void onStatusChanged(String p, int st, android.os.Bundle ex) {}
                @Override public void onProviderEnabled(String p) {}
                @Override public void onProviderDisabled(String p) {}
            };
        }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, verifyListener);
        } catch (SecurityException se) {
            mockError = "Izin lokasi belum diberikan ke aplikasi";
        }
    }

    // ---------- Posisi ASLI perangkat ----------

    /**
     * Ambil posisi ASLI perangkat untuk ditampilkan di peta (perbandingan
     * dengan posisi simulasi). Saat test provider aktif, aliran GPS sistem
     * digantikan oleh data mock, jadi untuk membaca GPS asli kita harus:
     * 1) menghentikan injeksi sementara, 2) melepas test provider,
     * 3) membaca beberapa pembaruan GPS asli, 4) memasang kembali test provider.
     * Aplikasi lain akan melihat posisi asli beberapa detik selama proses ini.
     */
    public void grabRealLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            mockError = "Izin lokasi belum diberikan";
            notifyListener();
            return;
        }
        // Hentikan injeksi mock sementara
        restoreAfterGrab = providerActive;
        if (providerActive) {
            handler.removeCallbacks(tickRunnable);
            for (String p : activeProviders) {
                try { lm.removeTestProvider(p); } catch (Exception ignored) {}
            }
            activeProviders.clear();
            providerActive = false;
        }
        if (realListener != null) {
            try { lm.removeUpdates(realListener); } catch (Exception ignored) {}
        }
        final int[] pending = {2}; // GPS + NETWORK
        realListener = new LocationListener() {
            @Override public void onLocationChanged(Location l) {
                if (l != null && !isMockLocation(l)) {
                    hasReal = true;
                    realLat = l.getLatitude();
                    realLng = l.getLongitude();
                    pending[0] = 0;
                    notifyListener();
                    finishGrabReal();
                }
            }
            @Override public void onStatusChanged(String p, int st, android.os.Bundle ex) {}
            @Override public void onProviderEnabled(String p) {}
            @Override public void onProviderDisabled(String p) {}
        };
        grabbingReal = true;
        try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500, 0f, realListener); }
        catch (Exception ignored) {}
        try { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 500, 0f, realListener); }
        catch (Exception ignored) { pending[0] = 1; }
        // Pengaman: pulihkan keadaan paling lambat 12 detik
        handler.removeCallbacks(grabTimeout);
        handler.postDelayed(grabTimeout, 12000);
        notifyListener();
    }

    /** Pulihkan injeksi mock setelah pengambilan posisi asli selesai. */
    private void finishGrabReal() {
        if (realListener != null) {
            try { lm.removeUpdates(realListener); } catch (Exception ignored) {}
            realListener = null;
        }
        handler.removeCallbacks(grabTimeout);
        grabbingReal = false;
        if (restoreAfterGrab && status != STATUS_IDLE) {
            enableMock();
            pushLocation();
            handler.removeCallbacks(tickRunnable);
            handler.post(tickRunnable);
            lastTickAt = System.currentTimeMillis();
        }
        restoreAfterGrab = false;
        notifyListener();
    }

    /** Cek apakah Location berasal dari mock (tergantung versi Android). */
    private static boolean isMockLocation(Location l) {
        if (Build.VERSION.SDK_INT >= 31) return l.isMock();
        return l.isFromMockProvider();
    }

    // ---------- Ketahanan latar belakang (persist & pulihkan) ----------

    /**
     * Baca posisi ASLI terakhir perangkat (last known location) SEBELUM mock
     * diaktifkan — instan, tanpa menunggu fix GPS. Hasilnya otomatis tampil
     * sebagai pin biru di peta dan jarak asli-simulasi di kartu status.
     */
    private void captureLastReal() {
        if (hasReal) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        String[] provs = {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused"};
        for (String p : provs) {
            try {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && !isMockLocation(l)) {
                    hasReal = true;
                    realLat = l.getLatitude();
                    realLng = l.getLongitude();
                    return;
                }
            } catch (Exception ignored) {}
        }
    }

    /** Simpan state simulasi ringan (tanpa titik jalan) tiap beberapa detik. */
    private void saveState() {
        if (status == STATUS_IDLE) return;
        try {
            JSONObject o = new JSONObject();
            o.put("st", status);
            o.put("mode", mode);
            o.put("lat", lat);
            o.put("lng", lng);
            o.put("spd", speedKmh);
            o.put("brg", bearing);
            o.put("dist", distanceTotal);
            o.put("t0", startedAt);
            if (SimEngine.MODE_RANDOM.equals(mode)) {
                o.put("cLat", centerLat);
                o.put("cLng", centerLng);
                o.put("rad", radiusM);
                o.put("pat", pattern);
                o.put("itv", intervalMs);
            } else if (SimEngine.MODE_ROUTE.equals(mode)) {
                o.put("aLat", aLat);
                o.put("aLng", aLng);
                o.put("bLat", bLat);
                o.put("bLng", bLng);
                o.put("rspd", routeSpeedKmh);
                o.put("loop", loop);
                o.put("trav", routeTraveledM);
                o.put("dir", roadDir);
                o.put("abB", abBearing);
                o.put("roadOn", roadPts != null);
            }
            prefs.edit().putString("simState", o.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** Simpan titik-titik rute jalan (sekali per perubahan rute, bukan tiap tick). */
    private void saveRoadPts() {
        try {
            if (roadPts == null) {
                prefs.edit().remove("roadPts").apply();
                return;
            }
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < roadPts.size(); i++) {
                double[] p = roadPts.get(i);
                if (i > 0) sb.append(',');
                sb.append('[')
                  .append(String.format(java.util.Locale.US, "%.6f", p[0])).append(',')
                  .append(String.format(java.util.Locale.US, "%.6f", p[1])).append(']');
            }
            sb.append(']');
            prefs.edit().putString("roadPts", sb.toString()).apply();
        } catch (Exception ignored) {}
    }

    /**
     * Pulihkan simulasi terakhir setelah layanan dihidupkan ulang oleh sistem
     * (START_STICKY). Pengguna sudah menutup aplikasi, tapi lokasi palsu tetap
     * berjalan dari posisi terakhir yang tersimpan.
     */
    private void restoreFromPrefs() {
        try {
            String js = prefs.getString("simState", null);
            if (js == null) {
                // Tidak ada simulasi tersimpan: tidak perlu bertahan hidup
                updateNotification("Tidak ada simulasi aktif");
                handler.postDelayed(new Runnable() {
                    @Override public void run() { stopSelf(); }
                }, 1500);
                return;
            }
            JSONObject o = new JSONObject(js);
            int st = o.optInt("st", STATUS_IDLE);
            if (st == STATUS_IDLE) { stopAll(); return; }
            mode = o.optString("mode", SimEngine.MODE_TELEPORT);
            lat = o.optDouble("lat", -6.2);
            lng = o.optDouble("lng", 106.8167);
            speedKmh = o.optDouble("spd", 0);
            bearing = o.optDouble("brg", 0);
            distanceTotal = o.optDouble("dist", 0);
            startedAt = o.optLong("t0", System.currentTimeMillis());
            if (SimEngine.MODE_RANDOM.equals(mode)) {
                centerLat = o.optDouble("cLat", lat);
                centerLng = o.optDouble("cLng", lng);
                radiusM = o.optDouble("rad", 500);
                pattern = o.optString("pat", "Jalan Kaki");
                intervalMs = o.optLong("itv", 1000);
                targetSpeedKmh = SimEngine.patternSpeed(pattern, rnd);
            } else if (SimEngine.MODE_ROUTE.equals(mode)) {
                aLat = o.optDouble("aLat", lat);
                aLng = o.optDouble("aLng", lng);
                bLat = o.optDouble("bLat", lat);
                bLng = o.optDouble("bLng", lng);
                routeSpeedKmh = o.optDouble("rspd", 40);
                loop = o.optBoolean("loop", false);
                routeTraveledM = o.optDouble("trav", 0);
                roadDir = o.optBoolean("dir", true);
                abBearing = o.optDouble("abB", 0);
                roadPts = null;
                if (o.optBoolean("roadOn", false)) {
                    String rj = prefs.getString("roadPts", null);
                    if (rj != null) {
                        JSONArray arr = new JSONArray(rj);
                        List<double[]> pts = new ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONArray p = arr.getJSONArray(i);
                            pts.add(new double[]{p.getDouble(0), p.getDouble(1)});
                        }
                        if (pts.size() >= 2) roadPts = pts;
                    }
                }
                if (roadPts != null && !roadDir) java.util.Collections.reverse(roadPts);
                buildRoadCum();
                targetSpeedKmh = routeSpeedKmh;
            }
            if (!enableMock()) { stopAll(); return; }
            status = st; // STATUS_RUNNING atau STATUS_PAUSED
            lastTickAt = System.currentTimeMillis();
            nextRetargetAt = lastTickAt + intervalMs * 2;
            beginRun();
            mockError = null;
            notifyListener();
        } catch (Exception e) {
            mockError = e.getMessage();
            stopAll();
        }
    }

    /**
     * Mendaftarkan test provider untuk GPS, NETWORK, dan (Android 12+) FUSED.
     * Banyak aplikasi pelacak membaca lokasi gabungan (fused) yang mencampur
     * GPS + WiFi + tower seluler, sehingga hanya men-spoof GPS saja tidak cukup.
     */
    private boolean enableMock() {
        try {
            activeProviders.clear();
            List<String> wanted = new ArrayList<>();
            wanted.add(LocationManager.GPS_PROVIDER);
            wanted.add(LocationManager.NETWORK_PROVIDER);
            if (Build.VERSION.SDK_INT >= 31) wanted.add("fused"); // LocationManager.FUSED_PROVIDER
            for (String p : wanted) {
                try {
                    try { lm.removeTestProvider(p); } catch (Exception ignored) {}
                    lm.addTestProvider(p, false, false, false, false,
                            true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE);
                    lm.setTestProviderEnabled(p, true);
                    activeProviders.add(p);
                } catch (Exception pe) {
                    // Satu provider tidak tersedia di perangkat ini -> lanjutkan ke provider lain
                }
            }
            if (activeProviders.isEmpty()) throw new Exception("Tidak ada provider yang bisa diambil alih");
            providerActive = true;
            mockCapable = true;
            mockError = null;
            return true;
        } catch (SecurityException se) {
            mockCapable = false;
            mockError = "Belum diizinkan sebagai mock location app. Buka Developer Options lalu pilih GPS Changer sebagai mock location app.";
            notifyListener();
            return false;
        } catch (Exception e) {
            mockError = e.getMessage();
            notifyListener();
            return false;
        }
    }

    /** Menyuntikkan koordinat terkini ke semua test provider yang aktif. */
    private void pushLocation() {
        if (!providerActive) return;
        long now = System.currentTimeMillis();
        for (String p : activeProviders) {
            Location l = new Location(p);
            l.setLatitude(lat);
            l.setLongitude(lng);
            l.setAltitude(altitude);
            l.setAccuracy((float) accuracy);
            l.setSpeed((float) (speedKmh / 3.6));
            l.setBearing((float) bearing);
            l.setTime(now);
            l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            // Data akurasi tambahan (API 26+): banyak aplikasi pelacak
            // memeriksa kelengkapan field ini sebelum menerima lokasi.
            if (Build.VERSION.SDK_INT >= 26) {
                l.setVerticalAccuracyMeters((float) (3 + rnd.nextDouble() * 4));
                l.setSpeedAccuracyMetersPerSecond((float) (0.5 + rnd.nextDouble() * 1.5));
                l.setBearingAccuracyDegrees((float) (5 + rnd.nextDouble() * 10));
            }
            try { lm.setTestProviderLocation(p, l); } catch (Exception ignored) {}
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        if (status == STATUS_RUNNING) {
            advanceSimulation(now);
        }
        // Tetap dorong posisi terakhir walau dijeda, agar aplikasi lain terus
        // menerima lokasi palsu (bukan kehilangan sinyal GPS).
        pushLocation();
        // Simpan state tiap 5 detik: bila proses dibunuh sistem, simulasi
        // dipulihkan otomatis saat layanan dihidupkan ulang (START_STICKY).
        if (status != STATUS_IDLE && now - lastSaveAt > 5000) {
            lastSaveAt = now;
            saveState();
        }
        if (status == STATUS_RUNNING && now - lastNotifAt > 2000)
            updateNotification(notifText());
    }

    private void advanceSimulation(long now) {
        double dt = Math.min(5.0, (now - lastTickAt) / 1000.0);
        if (dt <= 0) return;
        lastTickAt = now;

        if (SimEngine.MODE_RANDOM.equals(mode)) {
            // Retarget kecepatan & arah secara berkala (random speed + random route)
            if (now >= nextRetargetAt) {
                targetSpeedKmh = SimEngine.patternSpeed(pattern, rnd);
                bearing = (bearing + (rnd.nextDouble() - 0.5) * 70 + 360) % 360;
                nextRetargetAt = now + intervalMs * 2;
            } else {
                bearing = (bearing + (rnd.nextDouble() - 0.5) * 25 + 360) % 360;
            }
            double sp = rampSpeed(dt, targetSpeedKmh);
            double step = sp * dt;
            double[] dest = SimEngine.destination(lat, lng, bearing, step);
            // Jaga tetap di dalam radius: balik arah ke pusat
            if (SimEngine.haversineM(dest[0], dest[1], centerLat, centerLng) > radiusM) {
                double back = SimEngine.bearingDeg(dest[0], dest[1], centerLat, centerLng);
                bearing = (back + (rnd.nextDouble() - 0.5) * 60 + 360) % 360;
                dest = SimEngine.destination(lat, lng, bearing, step);
            }
            distanceTotal += SimEngine.haversineM(lat, lng, dest[0], dest[1]);
            lat = dest[0]; lng = dest[1];

        } else if (SimEngine.MODE_ROUTE.equals(mode)) {
            double sp = rampSpeed(dt, routeSpeedKmh);
            routeTraveledM += sp * dt;
            if (roadPts != null) {
                // ---- Menyusuri jalan (road-following) ----
                if (loop) {
                    // Bolak-balik: A->B lalu B->A berulang, tetap menyusuri jalan
                    if (routeTraveledM >= routeTotalM) {
                        routeTraveledM = routeTraveledM % routeTotalM;
                        roadDir = !roadDir;
                        reverseRoadPts();
                    }
                } else if (routeTraveledM >= routeTotalM) {
                    routeTraveledM = routeTotalM;
                    double[] end = roadPts.get(roadPts.size() - 1);
                    lat = end[0]; lng = end[1];
                    speedKmh = 0;
                    distanceTotal = routeTotalM;
                    stopAll();
                    return;
                }
                double[] p = roadPosAt(routeTraveledM);
                distanceTotal += sp * dt;
                lat = p[0]; lng = p[1];
                bearing = segmentBearing((int) p[2]);
            } else {
                // ---- Fallback: garis lurus A->B ----
                abBearing = SimEngine.bearingDeg(aLat, aLng, bLat, bLng);
                if (loop) {
                    // Bolak-balik garis lurus
                    if (routeTraveledM >= routeTotalM) {
                        routeTraveledM = routeTraveledM % routeTotalM;
                        roadDir = !roadDir;
                    }
                    double m = roadDir ? routeTraveledM : routeTotalM - routeTraveledM;
                    double[] p = SimEngine.destination(aLat, aLng, abBearing, m);
                    distanceTotal += sp * dt;
                    lat = p[0]; lng = p[1];
                    bearing = roadDir ? abBearing : (abBearing + 180) % 360;
                } else {
                    if (routeTraveledM >= routeTotalM) {
                        routeTraveledM = routeTotalM;
                        distanceTotal = routeTotalM;
                        double[] end = SimEngine.destination(aLat, aLng, abBearing, routeTotalM);
                        lat = end[0]; lng = end[1];
                        speedKmh = 0;
                        stopAll();
                        return;
                    }
                    double[] p = SimEngine.destination(aLat, aLng, abBearing, routeTraveledM);
                    distanceTotal += sp * dt;
                    lat = p[0]; lng = p[1];
                    bearing = abBearing;
                }
            }

        } else {
            // Teleport: posisi diam
            speedKmh = 0;
        }
        // Variasi kecil akurasi & elevasi agar terlihat realistis
        accuracy = 4 + rnd.nextDouble() * 5;
        altitude = 12 + rnd.nextDouble() * 8;
        notifyListener();
    }

    /** Simulasi akselerasi (2.5 m/s2) dan deselerasi (3.5 m/s2). */
    private double rampSpeed(double dt, double targetKmh) {
        double target = targetKmh / 3.6;
        double cur = speedKmh / 3.6;
        double diff = target - cur;
        double maxUp = 2.5 * dt, maxDown = 3.5 * dt;
        double nv = cur + Math.max(-maxDown, Math.min(maxUp, diff));
        if (nv < 0) nv = 0;
        speedKmh = nv * 3.6;
        return speedKmh;
    }

    private void reverseRoadPts() {
        if (roadPts == null) return;
        java.util.Collections.reverse(roadPts);
        buildRoadCum();
    }

    private String statusText() {
        if (SimEngine.MODE_RANDOM.equals(mode)) return "Random (" + pattern + ")";
        if (SimEngine.MODE_ROUTE.equals(mode)) return "Rute A-B";
        return "Teleport";
    }

    /** Teks notifikasi: mode + koordinat + progres rute bila mode rute. */
    private String notifText() {
        String t = statusText() + " - " + coordText();
        if (SimEngine.MODE_ROUTE.equals(mode) && routeTotalM > 0) {
            int pct = (int) (routeTraveledM / routeTotalM * 100.0);
            if (pct < 0) pct = 0;
            if (pct > 100) pct = 100;
            t += String.format(java.util.Locale.US, "  \u00B7  %d%% (%s / %s)", pct,
                    SimEngine.fmtDistance(routeTraveledM), SimEngine.fmtDistance(routeTotalM));
        }
        return t;
    }

    private String coordText() {
        return String.format(java.util.Locale.US, "%.5f, %.5f", lat, lng);
    }

    private void notifyListener() {
        if (listener == null) return;
        final Snapshot s = snapshot();
        handler.post(new Runnable() {
            @Override public void run() { if (listener != null) listener.onUpdate(s); }
        });
    }

    // ---------- Notifikasi foreground ----------

    private void startForegroundTyped(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            // Fallback tanpa tipe lokasi agar service tidak crash
            try { startForeground(NOTIF_ID, n); } catch (Exception ignored) {}
        }
    }

    private Notification buildNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH_ID, "Simulasi GPS",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Status simulasi lokasi");
        nm.createNotificationChannel(ch);

        PendingIntent contentPi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopPi = PendingIntent.getService(this, 1,
                new Intent(this, MockLocationService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pausePi = PendingIntent.getService(this, 2,
                new Intent(this, MockLocationService.class).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Action stopAction = new Notification.Action.Builder(
                (android.graphics.drawable.Icon) null, "HENTIKAN", stopPi).build();
        Notification.Action pauseAction = new Notification.Action.Builder(
                (android.graphics.drawable.Icon) null,
                status == STATUS_PAUSED ? "LANJUTKAN" : "JEDA", pausePi).build();

        Notification.Builder b = new Notification.Builder(this, CH_ID)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("GPS Changer aktif di latar")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(contentPi)
                .addAction(pauseAction)
                .addAction(stopAction);
        if (startedAt > 0 && status != STATUS_IDLE) {
            // Durasi simulasi berjalan tampil langsung di notifikasi
            b.setWhen(startedAt).setUsesChronometer(true);
        }
        return b.build();
    }

    private void updateNotification(String text) {
        lastNotifAt = System.currentTimeMillis();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        try { nm.notify(NOTIF_ID, buildNotification(text)); } catch (Exception ignored) {}
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tickRunnable);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        // Bila layanan dimusnahkan tanpa stopAll (mis. sistem), pastikan test
        // provider dilepas agar GPS perangkat kembali normal. State tetap
        // tersimpan: saat layanan dihidupkan ulang (START_STICKY), simulasi
        // dipulihkan otomatis dari posisi terakhir.
        if (providerActive) {
            for (String p : activeProviders) {
                try { lm.removeTestProvider(p); } catch (Exception ignored) {}
            }
            activeProviders.clear();
            providerActive = false;
        }
        super.onDestroy();
    }
}
