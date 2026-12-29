package com.denny.music;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;

import java.util.List;
import java.util.Locale;

/**
 * Bahasa + wilayah konten YouTube Music (Denny,
 * 2026-12-29), terpisah dari bahasa aplikasi.
 *
 * Pilihan tersimpan di wavebeat_settings:
 *  - contentLanguage: "follow" (ikut bahasa aplikasi,
 *    bawaan), kode bahasa aplikasi, atau "auto"
 *    (otomatis dari lokasi);
 *  - contentRegion: kode negara (bawaan "ID") atau
 *    "auto";
 *  - contentAutoCountry: negara hasil cek lokasi
 *    terakhir (hanya kode negara, bukan koordinat).
 *
 * Lokasi hanya perkiraan (ACCESS_COARSE_LOCATION),
 * diminta hanya saat mode otomatis dipilih, dicek saat
 * mode diaktifkan / aplikasi dibuka, dan tidak dilacak
 * terus-menerus di latar belakang. Bahasa aplikasi
 * tidak pernah berubah karena lokasi. Permintaan
 * pemutaran lagu tidak memakai kelas ini sama sekali.
 */
public final class ContentLocale {

    private ContentLocale() {}

    public static final String FOLLOW = "follow";
    public static final String AUTO = "auto";

    /** Negara pilihan Wilayah konten (kode ISO). */
    public static final String[] COUNTRIES = {
            "ID", "MY", "SG", "BN", "TH", "VN", "PH",
            "JP", "KR", "CN", "TW", "HK", "IN", "AU",
            "NZ", "US", "CA", "GB", "DE", "FR", "NL",
            "ES", "PT", "IT", "BR", "MX", "AR", "CL",
            "CO", "SA", "AE", "EG", "TR", "RU", "ZA"};

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(
                SettingsActivity.PREFS, Context.MODE_PRIVATE);
    }

    private static Context appCtx() {
        return InnerTube.appContext;
    }

    public static String languageChoice(Context ctx) {
        try {
            String v = prefs(ctx).getString(
                    "contentLanguage", FOLLOW);
            if (v == null || v.isEmpty()) return FOLLOW;
            if (FOLLOW.equals(v) || AUTO.equals(v)) return v;
            for (String c : Lang.CODES) if (c.equals(v)) return v;
        } catch (Throwable ignored) {}
        return FOLLOW;
    }

    public static String regionChoice(Context ctx) {
        try {
            String v = prefs(ctx).getString("contentRegion", "ID");
            if (v == null || v.isEmpty()) return "ID";
            if (AUTO.equals(v)) return v;
            for (String c : COUNTRIES) if (c.equals(v)) return v;
        } catch (Throwable ignored) {}
        return "ID";
    }

    public static boolean usesAuto(Context ctx) {
        return AUTO.equals(languageChoice(ctx))
                || AUTO.equals(regionChoice(ctx));
    }

    public static String autoCountry(Context ctx) {
        try {
            String v = prefs(ctx).getString(
                    "contentAutoCountry", "");
            return v == null ? "" : v;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Bahasa utama lazim untuk sebuah negara. */
    public static String languageForCountry(String country) {
        if (country == null) return "id";
        switch (country.toUpperCase(Locale.US)) {
            case "ID": return "id";
            case "MY": case "BN": return "ms";
            case "JP": return "ja";
            case "KR": return "ko";
            case "CN": case "TW": case "HK": return "zh";
            case "IN": return "hi";
            case "ES": case "MX": case "AR": case "CL":
            case "CO": return "es";
            case "PT": case "BR": return "pt";
            case "SA": case "AE": case "EG": return "ar";
            case "SG": case "AU": case "NZ": case "US":
            case "CA": case "GB": case "PH": case "ZA":
                return "en";
            default: return "en";
        }
    }

    /**
     * Kode hl YouTube Music. Basa Jawa/Sunda tidak
     * didukung layanan konten, jadi jatuh ke Bahasa
     * Indonesia (dekat) -- bahasa aplikasi tetap Jawa/
     * Sunda seperti dipilih Denny.
     */
    public static String hl() {
        Context ctx = appCtx();
        if (ctx == null) return "id";
        String choice = languageChoice(ctx);
        String code;
        if (AUTO.equals(choice)) {
            String country = autoCountry(ctx);
            code = country.isEmpty()
                    ? Lang.code(ctx)
                    : languageForCountry(country);
        } else if (FOLLOW.equals(choice)) {
            code = Lang.code(ctx);
        } else {
            code = choice;
        }
        if ("jv".equals(code) || "su".equals(code)) return "id";
        return code;
    }

    /** Kode gl YouTube Music. */
    public static String gl() {
        Context ctx = appCtx();
        if (ctx == null) return "ID";
        String choice = regionChoice(ctx);
        if (AUTO.equals(choice)) {
            String country = autoCountry(ctx);
            return country.isEmpty() ? "ID" : country;
        }
        return choice;
    }

    /** Nama negara dalam bahasa aplikasi terpilih. */
    public static String countryName(Context ctx, String code) {
        try {
            Locale app = new Locale(Lang.code(ctx));
            String name = new Locale("", code)
                    .getDisplayCountry(app);
            return name == null || name.isEmpty() ? code : name;
        } catch (Throwable ignored) {
            return code;
        }
    }

    public static boolean hasLocationPermission(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        return ctx.checkSelfPermission(
                Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Cek negara dari lokasi perkiraan terakhir.
     * Dipanggil saat mode otomatis diaktifkan dan saat
     * aplikasi dibuka; tidak ada pelacakan berkelanjutan.
     * Bila negara berubah: cache konten dibuang dan
     * onChanged dijalankan di thread utama. Izin belum
     * ada / lokasi tidak tersedia -> diam, pilihan
     * manual/bawaan tetap dipakai.
     */
    public static void refreshFromLocation(
            final Context ctx, final Runnable onChanged) {
        try {
            if (ctx == null || !usesAuto(ctx)) return;
            if (!hasLocationPermission(ctx)) return;
            final Context app = ctx.getApplicationContext();
            Ui.io(() -> {
                String country = detectCountry(app);
                if (country == null || country.isEmpty()) return;
                String before = autoCountry(app);
                if (country.equals(before)) return;
                prefs(app).edit()
                        .putString("contentAutoCountry", country)
                        .apply();
                Api.clearContentCaches(app);
                if (onChanged != null) Ui.main(onChanged);
            });
        } catch (Throwable ignored) {}
    }

    private static String detectCountry(Context ctx) {
        try {
            LocationManager lm = (LocationManager)
                    ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return "";
            Location best = null;
            String[] providers = {
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER};
            for (String provider : providers) {
                try {
                    Location loc = lm.getLastKnownLocation(provider);
                    if (loc != null && (best == null
                            || loc.getTime() > best.getTime())) {
                        best = loc;
                    }
                } catch (Throwable ignored) {}
            }
            if (best == null) return "";
            if (!Geocoder.isPresent()) return "";
            Geocoder geo = new Geocoder(ctx, Locale.US);
            List<Address> list = geo.getFromLocation(
                    best.getLatitude(), best.getLongitude(), 1);
            if (list != null && !list.isEmpty()) {
                String code = list.get(0).getCountryCode();
                if (code != null && code.length() == 2) {
                    return code.toUpperCase(Locale.US);
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }
}
