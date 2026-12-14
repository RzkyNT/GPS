package com.zai.gpschanger;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.TextView;

/**
 * Panduan & utilitas untuk mengaktifkan "aplikasi lokasi palsu" (mock location app).
 *
 * Kenapa aplikasi bisa tidak muncul di daftar?
 * Android hanya menampilkan aplikasi yang MENGDECLARASIKAN izin
 * android.permission.ACCESS_MOCK_LOCATION di AndroidManifest.xml.
 * v1.0 lupa menyatakannya -> aplikasi tidak terlihat di daftar.
 * v2.0 sudah menyatakannya, sehingga GPS Changer muncul di daftar pilihan.
 */
public final class MockStatus {

    private MockStatus() {}

    /** Buka langsung halaman Developer Options (fallback: halaman Settings utama). */
    public static void openDevOptions(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        } catch (Exception e) {
            try { a.startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Exception ignored) {}
        }
    }

    /**
     * True bila aplikasi dikecualikan dari optimasi baterai.
     * Tanpa pengecualian ini, banyak HP (Xiaomi, Oppo, Vivo, Samsung, dst.)
     * menghentikan service latar belakang setelah beberapa menit.
     */
    public static boolean isBatteryOptimizationIgnored(Context c) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
    }

    /** Minta pengecualian optimasi baterai lewat dialog sistem. */
    public static void requestIgnoreBattery(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + a.getPackageName())));
        } catch (Exception e) {
            try { a.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception ignored) {}
        }
    }

    /** Dialog panduan langkah demi langkah (termasuk catatan khusus merek HP). */
    public static void showGuide(Activity a) {
        String steps =
            "1. Buka Setelan > Tentang Ponsel > ketuk \"Nomor Bentukan / Build Number\" 7x "
            + "sampai muncul \"Anda sekarang menjadi pengembang\".\n\n"
            + "2. Buka Setelan > Opsi Pengembang (Developer Options).\n"
            + "   - Xiaomi/Redmi/POCO: Setelan > Setelan Tambahan > Opsi Pengembang\n"
            + "   - Oppo/Vivo/Realme: Setelan > Setelan Tambahan > Developer Options\n"
            + "   - Samsung: langsung di Setelan (carinya lewat pencarian setelan)\n\n"
            + "3. Gulir ke bawah, cari \"Pilih aplikasi lokasi palsu\" / \"Select mock location app\".\n\n"
            + "4. Pilih: GPS Changer.\n\n"
            + "5. Kembali ke aplikasi ini, status akan berubah menjadi HIJAU (SIAP). "
            + "Bila belum, tekan tombol CEK ULANG.\n\n"
            + "Catatan:\n"
            + "- GPS Changer v2.0 sudah menyatakan izin ACCESS_MOCK_LOCATION sehingga WAJIB "
            + "muncul di daftar. Jika Anda masih memakai v1.0, hapus dulu lalu instal v2.0.\n"
            + "- Bila daftar kosong: pastikan Opsi Pengembang aktif dan aplikasi terinstal "
            + "sebagai APK biasa (bukan di profil kerja/kloning).";

        TextView tv = new TextView(a);
        tv.setText(steps);
        tv.setTextColor(0xFFEDEFF3);
        tv.setTextSize(14);
        tv.setPadding(dp(a, 20), dp(a, 16), dp(a, 20), dp(a, 8));

        new AlertDialog.Builder(a)
            .setTitle("Cara aktifkan lokasi palsu")
            .setView(tv)
            .setPositiveButton("BUKA PENGATURAN", (d, w) -> openDevOptions(a))
            .setNegativeButton("TUTUP", null)
            .show();
    }

    private static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }
}
