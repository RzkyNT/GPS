package com.zai.gpschanger;

import java.util.Random;

/**
 * Kumpulan fungsi geometri GPS dan logika pola pergerakan.
 * Murni Java, tanpa dependensi Android, agar mudah diuji.
 */
public final class SimEngine {

    public static final String MODE_TELEPORT = "Teleport";
    public static final String MODE_RANDOM = "Random";
    public static final String MODE_ROUTE = "Rute";

    public static final String[] PATTERNS = {"Jalan Kaki", "Lari", "Sepeda", "Mobil"};

    private static final double R_EARTH = 6371008.8;

    private SimEngine() {}

    /** Jarak antar dua titik dalam meter (haversine). */
    public static double haversineM(double la1, double lo1, double la2, double lo2) {
        double dLat = Math.toRadians(la2 - la1);
        double dLon = Math.toRadians(lo2 - lo1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * R_EARTH * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }

    /** Arah (bearing) dari titik 1 ke titik 2, dalam derajat 0..360. */
    public static double bearingDeg(double la1, double lo1, double la2, double lo2) {
        double f1 = Math.toRadians(la1), f2 = Math.toRadians(la2);
        double dl = Math.toRadians(lo2 - lo1);
        double y = Math.sin(dl) * Math.cos(f2);
        double x = Math.cos(f1) * Math.sin(f2) - Math.sin(f1) * Math.cos(f2) * Math.cos(dl);
        double deg = Math.toDegrees(Math.atan2(y, x));
        return (deg + 360.0) % 360.0;
    }

    /** Titik tujuan mulai dari (lat,lng) bergerak sejauh distM pada arah bearing (derajat). */
    public static double[] destination(double lat, double lng, double bearing, double distM) {
        double d = distM / R_EARTH;
        double th = Math.toRadians(bearing);
        double f1 = Math.toRadians(lat);
        double l1 = Math.toRadians(lng);
        double f2 = Math.asin(Math.sin(f1) * Math.cos(d) + Math.cos(f1) * Math.sin(d) * Math.cos(th));
        double l2 = l1 + Math.atan2(Math.sin(th) * Math.sin(d) * Math.cos(f1),
                Math.cos(d) - Math.sin(f1) * Math.sin(f2));
        return new double[]{Math.toDegrees(f2), Math.toDegrees(l2)};
    }

    /** Batasi kecepatan 1..120 km/h. */
    public static double clampKmh(double kmh) {
        return Math.max(1.0, Math.min(120.0, kmh));
    }

    /** Kecepatan acak (km/h) sesuai pola pergerakan. */
    public static double patternSpeed(String pattern, Random rnd) {
        double base;
        switch (pattern) {
            case "Lari":     base = 8.0  + rnd.nextDouble() * 7.0;  break; // 8-15
            case "Sepeda":   base = 12.0 + rnd.nextDouble() * 13.0; break; // 12-25
            case "Mobil":    base = 30.0 + rnd.nextDouble() * 55.0; break; // 30-85
            default:         base = 3.0  + rnd.nextDouble() * 3.0;  break; // Jalan kaki 3-6
        }
        return clampKmh(base);
    }

    /** Format durasi detik -> mm:ss atau hh:mm:ss. */
    public static String fmtDuration(long s) {
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (h > 0) return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec);
        return String.format(java.util.Locale.US, "%02d:%02d", m, sec);
    }

    /** Format jarak: meter bila < 1000, kilometer bila >= 1000. */
    public static String fmtDistance(double m) {
        if (m >= 1000) return String.format(java.util.Locale.US, "%.2f km", m / 1000);
        return String.format(java.util.Locale.US, "%.0f m", m);
    }
}
