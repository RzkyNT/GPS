package com.zai.gpschanger;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Mengambil rute jalan (road-following) dari layanan OSRM public demo.
 * Titik A & B dikirim sebagai koordinat, balasan berisi deretan titik
 * yang MENYUSURI JALAN ASLI (geometry), sehingga simulasi tidak lagi
 * bergerak garis lurus/teleport sembarang.
 *
 * Endpoint: https://router.project-osrm.org/route/v1/driving/{lonA},{latA};{lonB},{latB}
 * Catatan: server demo OSRM gratis, tanpa API key, ada batas pemakaian wajar.
 */
public final class RouteFetcher {

    private static final String BASE =
            "https://router.project-osrm.org/route/v1/driving/";
    private static final int TIMEOUT_MS = 15000;

    /** Hasil fetch rute. */
    public static class RoadRoute {
        public final List<double[]> points; // {lat, lng} berurutan menyusuri jalan
        public final double distanceM;      // panjang rute jalan (meter)
        public final double durationS;      // estimasi waktu tempuh nyata (detik)
        public RoadRoute(List<double[]> pts, double dist, double dur) {
            points = pts; distanceM = dist; durationS = dur;
        }
    }

    public interface Callback {
        /** Dipanggil di thread utama (Handler utama). route null = gagal. */
        void onResult(RoadRoute route, String error);
    }

    private RouteFetcher() {}

    /** Ambil rute jalan; kerja di thread baru, hasil lewat callback di main thread. */
    public static void fetch(final double aLat, final double aLng,
                             final double bLat, final double bLng,
                             final android.os.Handler main, final Callback cb) {
        new Thread(new Runnable() {
            @Override public void run() {
                RoadRoute route = null;
                String err = null;
                try {
                    route = fetchSync(aLat, aLng, bLat, bLng);
                    if (route == null) err = "Rute jalan tidak tersedia";
                } catch (Exception e) {
                    err = e.getMessage() != null ? e.getMessage() : "Kesalahan jaringan";
                }
                final RoadRoute r = route;
                final String e2 = err;
                main.post(new Runnable() {
                    @Override public void run() { cb.onResult(r, e2); }
                });
            }
        }).start();
    }

    /** Versi sinkron (dipanggil dari thread background). */
    public static RoadRoute fetchSync(double aLat, double aLng,
                                      double bLat, double bLng) throws Exception {
        String url = BASE + fmt(aLng) + "," + fmt(aLat) + ";" + fmt(bLng) + "," + fmt(bLat)
                + "?overview=full&geometries=geojson&alternatives=false&steps=false";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setRequestProperty("User-Agent", "GPSChanger/2.3");
        c.setRequestProperty("Accept", "application/json");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new Exception("Server rute: HTTP " + code);
            BufferedReader rd = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = rd.readLine()) != null) sb.append(line);
            rd.close();
            return parse(sb.toString(), aLat, aLng, bLat, bLng);
        } finally {
            c.disconnect();
        }
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.US, "%.6f", v);
    }

    /** Parse balasan OSRM (GeoJSON geometry: [lon, lat]). */
    private static RoadRoute parse(String json, double aLat, double aLng,
                                   double bLat, double bLng) throws Exception {
        JSONObject root = new JSONObject(json);
        String code = root.optString("code", "");
        JSONArray routes = root.optJSONArray("routes");
        if (!"Ok".equals(code) || routes == null || routes.length() == 0)
            throw new Exception("Tidak ada rute jalan (kode: " + code + ")");

        JSONObject r = routes.getJSONObject(0);
        JSONObject geo = r.getJSONObject("geometry");
        JSONArray coords = geo.getJSONArray("coordinates");
        if (coords.length() < 2) throw new Exception("Rute jalan terlalu pendek");

        List<double[]> pts = new ArrayList<>();
        // Titik A asli ditambahkan di depan agar simulasi mulai tepat dari pin A
        pts.add(new double[]{aLat, aLng});
        for (int i = 0; i < coords.length(); i++) {
            JSONArray p = coords.getJSONArray(i); // [lon, lat]
            double lo = p.getDouble(0), la = p.getDouble(1);
            double[] prev = pts.get(pts.size() - 1);
            // buang titik duplikat berurutan (jarak < 1 m) agar tabel jarak bersih
            if (SimEngine.haversineM(prev[0], prev[1], la, lo) < 1.0) continue;
            pts.add(new double[]{la, lo});
        }
        // Pastikan ujungnya tepat di titik B
        double[] last = pts.get(pts.size() - 1);
        if (SimEngine.haversineM(last[0], last[1], bLat, bLng) > 2.0)
            pts.add(new double[]{bLat, bLng});

        if (pts.size() < 2) throw new Exception("Rute jalan tidak valid");
        double dist = r.optDouble("distance", pathLengthM(pts));
        double dur = r.optDouble("duration", 0);
        return new RoadRoute(pts, dist, dur);
    }

    /** Panjang total lintasan titik (meter). */
    public static double pathLengthM(List<double[]> pts) {
        double sum = 0;
        for (int i = 1; i < pts.size(); i++) {
            sum += SimEngine.haversineM(pts.get(i - 1)[0], pts.get(i - 1)[1],
                    pts.get(i)[0], pts.get(i)[1]);
        }
        return sum;
    }
}
