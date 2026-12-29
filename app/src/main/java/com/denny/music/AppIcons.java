package com.denny.music;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

/**
 * Opsi ikon aplikasi (Denny, 2026-12-28): halaman di
 * Pengaturan -> Tampilan sesuai mock yang disetujui.
 * Setiap pilihan adalah activity-alias launcher dengan
 * ikonnya sendiri; tepat satu alias aktif pada satu waktu.
 * MainActivity sendiri bukan launcher lagi supaya komponen
 * aslinya tidak pernah dinonaktifkan (intent eksplisit ke
 * MainActivity dari Pengaturan/pemutar tetap jalan), alias
 * Default aktif dari awal menggantikannya.
 */
public final class AppIcons {

    public static final String PREF_KEY = "appIcon";
    public static final String DEFAULT_KEY = "default";

    /** Satu pilihan ikon: kunci, nama tampil, alias, res. */
    public static final class Option {
        public final String key;
        public final String label;
        public final String alias;
        public final int iconRes;

        Option(String key, String label, String alias, int iconRes) {
            this.key = key;
            this.label = label;
            this.alias = alias;
            this.iconRes = iconRes;
        }
    }

    /** Satu section di halaman ikon, persis mock Denny. */
    public static final class Section {
        public final String title;
        public final String subtitleId;
        public final String subtitleEn;
        public final Option[] options;

        Section(String title, String subtitleId, String subtitleEn,
                Option[] options) {
            this.title = title;
            this.subtitleId = subtitleId;
            this.subtitleEn = subtitleEn;
            this.options = options;
        }
    }

    public static final Section[] SECTIONS = {
        new Section("Style",
                "Tampilan ikon di layar utama",
                "How the icon looks on the home screen",
                new Option[]{
                    new Option("default", "Default", ".IconDefault",
                            R.mipmap.ic_icon_default),
                    new Option("light_3d", "Light 3D", ".IconLight3d",
                            R.mipmap.ic_icon_light_3d),
                    new Option("dark_3d", "Dark 3D", ".IconDark3d",
                            R.mipmap.ic_icon_dark_3d),
                    new Option("red", "Red", ".IconRed",
                            R.mipmap.ic_icon_red),
                    new Option("monet", "Monet", ".IconMonet",
                            R.mipmap.ic_icon_monet),
                    new Option("fluffy", "Fluffy", ".IconFluffy",
                            R.mipmap.ic_icon_fluffy),
                    new Option("neon", "Neon", ".IconNeon",
                            R.mipmap.ic_icon_neon),
                    new Option("retro", "Retro", ".IconRetro",
                            R.mipmap.ic_icon_retro),
                    new Option("creamy", "Creamy", ".IconCreamy",
                            R.mipmap.ic_icon_creamy),
                    new Option("glass", "Glass", ".IconGlass",
                            R.mipmap.ic_icon_glass),
                    new Option("hologram", "Hologram", ".IconHologram",
                            R.mipmap.ic_icon_hologram),
                    new Option("chrome", "Chrome", ".IconChrome",
                            R.mipmap.ic_icon_chrome),
                }),
        new Section("Background berwarna",
                "Ramai dengan bintang dan titik cahaya",
                "Busy with stars and light dots",
                new Option[]{
                    new Option("biru_malam", "Biru Malam", ".IconBiruMalam",
                            R.mipmap.ic_icon_biru_malam),
                    new Option("tosca", "Tosca", ".IconTosca",
                            R.mipmap.ic_icon_tosca),
                    new Option("merah_anggur", "Merah Anggur",
                            ".IconMerahAnggur",
                            R.mipmap.ic_icon_merah_anggur),
                    new Option("hijau_zamrud", "Hijau Zamrud",
                            ".IconHijauZamrud",
                            R.mipmap.ic_icon_hijau_zamrud),
                    new Option("biru_langit", "Biru Langit",
                            ".IconBiruLangit",
                            R.mipmap.ic_icon_biru_langit),
                    new Option("ungu_plum", "Ungu Plum", ".IconUnguPlum",
                            R.mipmap.ic_icon_ungu_plum),
                    new Option("koral_senja", "Koral Senja",
                            ".IconKoralSenja",
                            R.mipmap.ic_icon_koral_senja),
                    new Option("abu_gelap", "Abu Gelap", ".IconAbuGelap",
                            R.mipmap.ic_icon_abu_gelap),
                    new Option("emas_madu", "Emas Madu", ".IconEmasMadu",
                            R.mipmap.ic_icon_emas_madu),
                }),
        new Section("Simple polos",
                "Background polos, tanpa hiasan",
                "Plain background, no decorations",
                new Option[]{
                    new Option("pink_polos", "Pink Polos", ".IconPinkPolos",
                            R.mipmap.ic_icon_pink_polos),
                    new Option("biru_polos", "Biru Polos", ".IconBiruPolos",
                            R.mipmap.ic_icon_biru_polos),
                    new Option("tosca_polos", "Tosca Polos",
                            ".IconToscaPolos",
                            R.mipmap.ic_icon_tosca_polos),
                    new Option("ungu_polos", "Ungu Polos", ".IconUnguPolos",
                            R.mipmap.ic_icon_ungu_polos),
                    new Option("hijau_polos", "Hijau Polos",
                            ".IconHijauPolos",
                            R.mipmap.ic_icon_hijau_polos),
                    new Option("oranye_polos", "Oranye Polos",
                            ".IconOranyePolos",
                            R.mipmap.ic_icon_oranye_polos),
                    new Option("merah_polos", "Merah Polos",
                            ".IconMerahPolos",
                            R.mipmap.ic_icon_merah_polos),
                    new Option("biru_tua_polos", "Biru Tua Polos",
                            ".IconBiruTuaPolos",
                            R.mipmap.ic_icon_biru_tua_polos),
                    new Option("abu_gelap_polos", "Abu Gelap Polos",
                            ".IconAbuGelapPolos",
                            R.mipmap.ic_icon_abu_gelap_polos),
                }),
        new Section("Musim",
                "Ramai dengan hiasan musim",
                "Busy with seasonal decorations",
                new Option[]{
                    new Option("semi", "Semi", ".IconSemi",
                            R.mipmap.ic_icon_semi),
                    new Option("panas", "Panas", ".IconPanas",
                            R.mipmap.ic_icon_panas),
                    new Option("gugur", "Gugur", ".IconGugur",
                            R.mipmap.ic_icon_gugur),
                    new Option("dingin", "Dingin", ".IconDingin",
                            R.mipmap.ic_icon_dingin),
                    new Option("hujan", "Hujan", ".IconHujan",
                            R.mipmap.ic_icon_hujan),
                    new Option("tropis", "Tropis", ".IconTropis",
                            R.mipmap.ic_icon_tropis),
                    new Option("aurora", "Aurora", ".IconAurora",
                            R.mipmap.ic_icon_aurora),
                    new Option("pelangi", "Pelangi", ".IconPelangi",
                            R.mipmap.ic_icon_pelangi),
                    new Option("berkabut", "Berkabut", ".IconBerkabut",
                            R.mipmap.ic_icon_berkabut),
                }),
    };

    private AppIcons() {}

    public static Option find(String key) {
        if (key != null) {
            for (Section s : SECTIONS) {
                for (Option o : s.options) {
                    if (o.key.equals(key)) return o;
                }
            }
        }
        return SECTIONS[0].options[0];
    }

    // Cache singkat keadaan alias: halaman ikon memanggil
    // currentKey berkali-kali, membaca 39 komponen tiap
    // panggilan adalah IPC berulang di main thread.
    private static String cachedKey;
    private static long cachedAtMs;

    private static int aliasState(PackageManager pm, String pkg,
                                  Option o) {
        try {
            return pm.getComponentEnabledSetting(
                    new ComponentName(pkg, pkg + o.alias));
        } catch (Throwable t) {
            return PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        }
    }

    private static boolean aliasEnabled(PackageManager pm,
                                        String pkg, Option o) {
        int state = aliasState(pm, pkg, o);
        if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            return true;
        }
        // DEFAULT mengikuti manifest: hanya alias Default
        // yang enabled=true di manifest.
        return state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                && DEFAULT_KEY.equals(o.key);
    }

    /**
     * Kunci ikon yang SEBENARNYA aktif di launcher,
     * dibaca dari keadaan activity-alias, bukan hanya
     * pref. Pref bisa basi (restore sebagian, apply
     * gagal di tengah, ikon diganti dari luar): halaman
     * pilihan harus menandai ikon yang benar-benar
     * tampil di layar utama. Pref diselaraskan diam-diam
     * ke keadaan sebenarnya (state saja, gambar ikon/
     * logo tidak diubah).
     */
    public static synchronized String currentKey(Context ctx) {
        if (ctx == null) return DEFAULT_KEY;
        long now = System.currentTimeMillis();
        if (cachedKey != null && now - cachedAtMs < 2000) {
            return cachedKey;
        }
        String prefKey;
        try {
            prefKey = find(ctx.getSharedPreferences(
                    SettingsActivity.PREFS, Context.MODE_PRIVATE)
                    .getString(PREF_KEY, DEFAULT_KEY)).key;
        } catch (Throwable t) {
            prefKey = DEFAULT_KEY;
        }
        String actual = null;
        try {
            PackageManager pm = ctx.getPackageManager();
            String pkg = ctx.getPackageName();
            java.util.List<String> enabled =
                    new java.util.ArrayList<>();
            for (Section sec : SECTIONS) {
                for (Option o : sec.options) {
                    if (aliasEnabled(pm, pkg, o)) enabled.add(o.key);
                }
            }
            if (enabled.contains(prefKey)) actual = prefKey;
            else if (!enabled.isEmpty()) actual = enabled.get(0);
        } catch (Throwable ignored) {}
        if (actual == null) actual = prefKey;
        if (!actual.equals(prefKey)) {
            try {
                ctx.getSharedPreferences(SettingsActivity.PREFS,
                        Context.MODE_PRIVATE).edit()
                        .putString(PREF_KEY, actual).apply();
            } catch (Throwable ignored) {}
        }
        cachedKey = actual;
        cachedAtMs = now;
        return actual;
    }

    public static String currentLabel(Context ctx) {
        return find(currentKey(ctx)).label;
    }

    /**
     * Ganti ikon launcher ke pilihan ini. Alias baru
     * diaktifkan DULU, baru alias lain dinonaktifkan, jadi
     * tidak pernah ada momen tanpa ikon launcher.
     * DONT_KILL_APP: aplikasi yang sedang jalan (termasuk
     * pemutar) tidak dimatikan. Beberapa launcher butuh
     * beberapa saat untuk menyegarkan ikon di layar utama.
     *
     * Hanya komponen yang keadaannya benar-benar berubah
     * yang di-toggle (dulu 39 IPC setComponentEnabledSetting
     * berurutan di main thread walau 37 di antaranya sudah
     * nonaktif). Gagal di tengah: keadaan sebelumnya
     * dipulihkan sebisa mungkin, pref tidak ditulis.
     */
    public static synchronized boolean apply(Context ctx,
                                             Option choice) {
        if (ctx == null || choice == null) return false;
        PackageManager pm;
        String pkg;
        String previousKey;
        try {
            pm = ctx.getPackageManager();
            pkg = ctx.getPackageName();
            cachedKey = null;
            previousKey = currentKey(ctx);
        } catch (Throwable t) {
            return false;
        }
        try {
            if (!aliasEnabled(pm, pkg, choice)) {
                pm.setComponentEnabledSetting(
                        new ComponentName(pkg, pkg + choice.alias),
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP);
            }
            for (Section sec : SECTIONS) {
                for (Option o : sec.options) {
                    if (o.key.equals(choice.key)) continue;
                    if (aliasState(pm, pkg, o)
                            == PackageManager
                                    .COMPONENT_ENABLED_STATE_DISABLED) {
                        continue;
                    }
                    pm.setComponentEnabledSetting(
                            new ComponentName(pkg, pkg + o.alias),
                            PackageManager
                                    .COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP);
                }
            }
            ctx.getSharedPreferences(SettingsActivity.PREFS,
                    Context.MODE_PRIVATE).edit()
                    .putString(PREF_KEY, choice.key).apply();
            cachedKey = choice.key;
            cachedAtMs = System.currentTimeMillis();
            return true;
        } catch (Throwable t) {
            // Pulihkan ikon sebelumnya supaya tidak ada dua
            // ikon / ikon salah yang tertinggal.
            try {
                Option prev = find(previousKey);
                if (!prev.key.equals(choice.key)) {
                    pm.setComponentEnabledSetting(
                            new ComponentName(pkg, pkg + prev.alias),
                            PackageManager
                                    .COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP);
                    pm.setComponentEnabledSetting(
                            new ComponentName(pkg, pkg + choice.alias),
                            PackageManager
                                    .COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP);
                }
            } catch (Throwable ignored) {}
            cachedKey = null;
            return false;
        }
    }
}
