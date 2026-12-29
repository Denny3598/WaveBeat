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
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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

    private static final java.util.concurrent.atomic.AtomicInteger
            REFRESH_GEN = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.ExecutorService
            LOC_EXEC = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "wavebeat-loc");
                t.setDaemon(true); return t;
            });
    public static String[] countriesSorted(Context ctx) {
        String[] out = COUNTRIES.clone();
        java.text.Collator col = java.text.Collator.getInstance(
                new Locale(Lang.code(ctx)));
        java.util.Arrays.sort(out, (a, b) -> col.compare(
                countryName(ctx, a), countryName(ctx, b)));
        return out;
    }
    public static boolean contentHlFallsBack(Context ctx) {
        String c = languageChoice(ctx);
        String code = FOLLOW.equals(c) ? Lang.code(ctx)
                : AUTO.equals(c) ? languageForCountry(autoCountry(ctx))
                : c;
        return "jv".equals(code) || "su".equals(code);
    }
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
            if (v == null || !v.matches("[A-Za-z]{2}")) return "";
            return v.toUpperCase(Locale.US);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Umur negara otomatis terakhir (ms), -1 bila belum ada. */
    public static long autoCountryAgeMs(Context ctx) {
        try {
            long at = prefs(ctx).getLong(
                    "contentAutoCountryAt", 0);
            if (at <= 0 || autoCountry(ctx).isEmpty()) return -1;
            return Math.max(0, System.currentTimeMillis() - at);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** Negara otomatis dianggap lama sesudah 7 hari. */
    public static boolean autoCountryStale(Context ctx) {
        long age = autoCountryAgeMs(ctx);
        return age < 0 || age > 7L * 24 * 60 * 60 * 1000;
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
            case "TH": return "th";
            case "VN": return "vi";
            case "DE": return "de";
            case "FR": return "fr";
            case "NL": return "nl";
            case "IT": return "it";
            case "TR": return "tr";
            case "RU": return "ru";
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
     * Cek negara dari lokasi perkiraan SAAT INI (bukan hanya
     * lokasi terakhir yang bisa sangat lama): minta lokasi
     * terkini sekali dengan batas waktu, jatuh ke lokasi
     * terakhir hanya bila umurnya <= 6 jam. Dipanggil saat
     * mode otomatis diaktifkan dan saat aplikasi dibuka;
     * tidak ada pelacakan berkelanjutan. Negara berubah ->
     * cache konten dibuang + onChanged di thread utama.
     * Izin ditolak / lokasi gagal -> onChanged tetap
     * dijalankan supaya label UI menunjukkan fallback
     * manual/bawaan, bukan tetap mengaku otomatis.
     */
    public static void refreshFromLocation(
            final Context ctx, final Runnable onChanged) {
        try {
            if (ctx == null || !usesAuto(ctx)) return;
            final Context app = ctx.getApplicationContext();
            if (!hasLocationPermission(ctx)) {
                if (onChanged != null) Ui.main(onChanged);
                return;
            }
            final int gen = REFRESH_GEN.incrementAndGet();
            Ui.io(() -> {
                String country = detectCountry(app);
                if (gen != REFRESH_GEN.get() || !usesAuto(app)) return;
                if (country == null || country.isEmpty()) {
                    if (onChanged != null) Ui.main(onChanged);
                    return;
                }
                if (gen != REFRESH_GEN.get() || !usesAuto(app)) return;
                String before = autoCountry(app);
                prefs(app).edit()
                        .putString("contentAutoCountry", country)
                        .putLong("contentAutoCountryAt",
                                System.currentTimeMillis())
                        .apply();
                if (!country.equals(before)) {
                    Api.clearContentCaches(app);
                }
                if (onChanged != null) Ui.main(onChanged);
            });
        } catch (Throwable ignored) {}
    }

    private static String detectCountry(Context ctx) {
        Location loc = currentLocation(ctx);
        if (loc == null) return "";
        try {
            if (!Geocoder.isPresent()) return "";
            Geocoder geo = new Geocoder(ctx, Locale.US);
            List<Address> list = geo.getFromLocation(
                    loc.getLatitude(), loc.getLongitude(), 1);
            if (list != null && !list.isEmpty()) {
                String code = list.get(0).getCountryCode();
                if (code != null && code.length() == 2) {
                    return code.toUpperCase(Locale.US);
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /** Lokasi perkiraan terkini sekali (maks ~8 detik). */
    private static Location currentLocation(Context ctx) {
        try {
            LocationManager lm = (LocationManager)
                    ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            String[] providers = {
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER};
            // Lokasi terakhir yang masih segar boleh dipakai.
            Location best = null;
            for (String provider : providers) {
                try {
                    if (!lm.isProviderEnabled(provider)) continue;
                    Location loc = lm.getLastKnownLocation(provider);
                    if (loc != null && (best == null
                            || loc.getTime() > best.getTime())) {
                        best = loc;
                    }
                } catch (Throwable ignored) {}
            }
            long now = System.currentTimeMillis();
            if (best != null && now - best.getTime()
                    <= 30L * 60 * 1000) {
                return best;
            }
            // Minta lokasi saat ini sekali, dengan batas waktu.
            for (String provider : providers) {
                try {
                    if (!lm.isProviderEnabled(provider)) continue;
                    Location fresh = requestOnce(lm, provider);
                    if (fresh != null) return fresh;
                } catch (Throwable ignored) {}
            }
            // Terakhir: lokasi lama hanya bila <= 6 jam;
            // lebih lama dari itu jangan dipercaya (negara
            // bisa sudah berubah) -> fallback manual/bawaan.
            if (best != null && now - best.getTime()
                    <= 6L * 60 * 60 * 1000) {
                return best;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Location requestOnce(LocationManager lm,
                                        String provider) {
        final AtomicReference<Location> ref =
                new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                CancellationSignal cancel = new CancellationSignal();
                lm.getCurrentLocation(provider, cancel,
                        LOC_EXEC,
                        loc -> {
                            ref.set(loc);
                            latch.countDown();
                        });
                if (!latch.await(8, TimeUnit.SECONDS)) {
                    cancel.cancel();
                    return null;
                }
            } else {
                final android.location.LocationListener listener =
                        new android.location.LocationListener() {
                    @Override
                    public void onLocationChanged(Location loc) {
                        ref.set(loc);
                        latch.countDown();
                    }
                    @Override
                    public void onProviderDisabled(String p) {
                        latch.countDown();
                    }
                    @Override
                    public void onProviderEnabled(String p) {}
                    @Override
                    @Deprecated
                    public void onStatusChanged(String p,
                            int status, android.os.Bundle extras) {}
                };
                Handler main = new Handler(Looper.getMainLooper());
                main.post(() -> {
                    try {
                        lm.requestLocationUpdates(provider, 0, 0,
                                listener, Looper.getMainLooper());
                    } catch (Throwable t) {
                        latch.countDown();
                    }
                });
                latch.await(8, TimeUnit.SECONDS);
                main.post(() -> {
                    try { lm.removeUpdates(listener); }
                    catch (Throwable ignored) {}
                });
            }
        } catch (Throwable ignored) {}
        return ref.get();
    }
}
