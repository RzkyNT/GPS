package com.zai.gpschanger;

/**
 * Katalog lokasi populer (koordinat landmark publik yang diketahui).
 * Tujuannya: pengguna TIDAK PERLU mengisi longitude/latitude manual.
 */
public final class Presets {

    public static class Place {
        public final String name;
        public final double lat, lng;
        public Place(String n, double la, double lo) { name = n; lat = la; lng = lo; }
    }

    /** Lokasi Indonesia yang paling sering dipakai untuk pengujian. */
    public static final Place[] POPULAR = {
        new Place("Monas, Jakarta",      -6.1754, 106.8272),
        new Place("Bundaran HI, Jakarta",-6.1952, 106.8235),
        new Place("Kota Tua, Jakarta",   -6.1329, 106.8133),
        new Place("Bandung",             -6.9218, 107.6070),
        new Place("Yogyakarta",          -7.7829, 110.3671),
        new Place("Semarang",            -6.9932, 110.4203),
        new Place("Surabaya",            -7.2553, 112.7517),
        new Place("Kuta, Bali",          -8.7186, 115.1686),
        new Place("Ubud, Bali",          -8.5069, 115.2625),
        new Place("Medan",                3.5897,  98.6738),
        new Place("Makassar",            -5.1390, 119.4181),
        new Place("Palembang",           -2.9989, 104.7645),
    };

    /** Ibu kota / kota besar dunia untuk pengujian lintas zona waktu. */
    public static final Place[] WORLD = {
        new Place("Singapura",            1.2830, 103.8608),
        new Place("Kuala Lumpur",         3.1578, 101.7117),
        new Place("Bangkok",             13.7563, 100.5018),
        new Place("Tokyo",               35.6595, 139.7005),
        new Place("Seoul",               37.4979, 127.0276),
        new Place("Dubai",               25.1972,  55.2744),
        new Place("London",              51.5007,  -0.1246),
        new Place("Paris",               48.8584,   2.2945),
        new Place("New York",            40.7580, -73.9855),
        new Place("Mekkah",              21.4225,  39.8262),
        new Place("Sydney",             -33.8568, 151.2153),
    };

    /** Posisi awal aplikasi (Monas, Jakarta). */
    public static final double DEFAULT_LAT = -6.1754;
    public static final double DEFAULT_LNG = 106.8272;

    private Presets() {}
}
