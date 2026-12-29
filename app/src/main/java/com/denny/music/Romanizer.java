package com.denny.music;

import java.util.HashMap;
import java.util.Map;

/**
 * v1.6.3-beta (Denny): romanisasi offline untuk lirik
 * non-Latin (Korea/Jepang/dll yang tulisannya tidak Denny
 * mengerti), seperti video referensi: baris kecil di bawah
 * baris asli, sweep kata-per-kata mengikuti timing kata
 * yang sama. Murni transliterasi lokal, tanpa jaringan
 * dan tanpa kamus: Hangul + kana wajib jalan; Cyrillic,
 * Greek, Arab, Hebrew, Thai, Indic (Devanagari dkk),
 * Armenian, Georgian sejauh masuk akal. Kanji/Hanzi tanpa
 * kamus dibiarkan apa adanya (kana di sekitarnya tetap
 * diromanisasi). Teks Latin/punctuation/angka diteruskan
 * utuh, jadi lirik Latin biasa tidak berubah sama sekali.
 */
public final class Romanizer {

    private Romanizer() {}

    /** Mode Pengaturan > Bahasa > Romanisasi lirik:
     *  0 Otomatis, 1 Selalu tampil, 2 Sembunyikan.
     *  Disinkronkan SettingsActivity.romanisationMode(). */
    private static volatile int mode = 0;

    public static void setMode(int m) {
        mode = m == 1 || m == 2 ? m : 0;
    }

    public static int getMode() { return mode; }

    /** True bila teks mengandung script yang bisa diromanisasi. */
    public static boolean needsRomanization(String s) {
        if (s == null || mode == 2) return false;
        for (int i = 0; i < s.length(); i++) {
            if (isRomanizable(s.charAt(i))) return true;
        }
        return false;
    }

    private static boolean isRomanizable(char c) {
        return (c >= 0xAC00 && c <= 0xD7A3)          // Hangul syllables
                || (c >= 0x1100 && c <= 0x11FF)      // Hangul jamo
                || (c >= 0x3130 && c <= 0x318F)      // Hangul compat jamo
                || (c >= 0x3040 && c <= 0x30FF)      // Hiragana + Katakana
                || (c >= 0x31F0 && c <= 0x31FF)      // Katakana ext
                || (c >= 0x0400 && c <= 0x04FF)      // Cyrillic
                || (c >= 0x0370 && c <= 0x03FF)      // Greek
                || (c >= 0x0590 && c <= 0x05FF)      // Hebrew
                || (c >= 0x0600 && c <= 0x06FF)      // Arabic
                || (c >= 0x0750 && c <= 0x077F)      // Arabic suppl.
                || (c >= 0x0E00 && c <= 0x0E7F)      // Thai
                || (c >= 0x0900 && c <= 0x0D7F)      // Indic blocks
                || (c >= 0x0530 && c <= 0x058F)      // Armenian
                || (c >= 0x10A0 && c <= 0x10FF);     // Georgian
    }

    /**
     * Romanisasi satu teks/kata. Bila hasil tidak mengandung
     * huruf Latin sama sekali (mis. murni kanji), kembalikan
     * teks asli supaya pemanggil bisa menyembunyikan baris
     * romanisasi yang duplikat.
     */
    public static String romanize(String s) {
        if (s == null || s.isEmpty()) return s == null ? "" : s;
        if (!needsRomanization(s)) return s;
        StringBuilder out = new StringBuilder(s.length() * 2);
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            // Thai preposed vowels (เ แ โ ใ ไ) ditulis sebelum
            // konsonan tapi dibaca sesudahnya: tukar urutannya.
            if (c >= 0x0E40 && c <= 0x0E44 && i + 1 < s.length()
                    && isThaiConsonant(s.charAt(i + 1))) {
                out.append(thaiConsonant(s.charAt(i + 1)));
                out.append(THAI_PREPOSED[c - 0x0E40]);
                i += 2;
                continue;
            }
            // Greek digraphs (modern pronunciation).
            if ((c >= 0x0370 && c <= 0x03FF) && i + 1 < s.length()) {
                String dg = GREEK_DIGRAPHS.get(s.substring(i, i + 2)
                        .toLowerCase(java.util.Locale.ROOT));
                if (dg != null) {
                    out.append(matchCase(c, dg));
                    i += 2;
                    continue;
                }
            }
            // Kana digraphs (きゃ, しゅ, ちゃ, ... + small vowels).
            if (isKana(c) && i + 1 < s.length() && isSmallKana(s.charAt(i + 1))) {
                String dg = KANA.get(s.substring(i, i + 2));
                if (dg != null) {
                    out.append(dg);
                    i += 2;
                    continue;
                }
            }
            // Sokuon っ/ッ: gandakan konsonan kana berikutnya.
            if ((c == 0x3063 || c == 0x30C3) && i + 1 < s.length()) {
                String next = kanaRoman(s, i + 1);
                if (next != null && !next.isEmpty()
                        && !"aeioun".contains(next.substring(0, 1))) {
                    out.append(next.charAt(0));
                }
                i++;
                continue;
            }
            // Long vowel mark ー: ulangi vokal terakhir.
            if (c == 0x30FC) {
                for (int j = out.length() - 1; j >= 0; j--) {
                    char v = out.charAt(j);
                    if ("aeiou".indexOf(v) >= 0) { out.append(v); break; }
                    if (Character.isLetter(v)) break;
                }
                i++;
                continue;
            }
            String r = charRoman(s, i, out);
            if (r != null) {
                out.append(r);
            } else {
                out.append(c);
            }
            i++;
        }
        String result = out.toString();
        boolean hasLatin = false;
        for (int j = 0; j < result.length(); j++) {
            char c = result.charAt(j);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                hasLatin = true;
                break;
            }
        }
        return hasLatin ? result : s;
    }

    /** True bila romanisasi layak ditampilkan (beda dari asli). */
    public static boolean shouldShow(String original, String romanized) {
        if (original == null || romanized == null) return false;
        if (!needsRomanization(original)) return false;
        // Selalu tampil: baris romanisasi tetap keluar
        // selama hasilnya mengandung huruf Latin.
        if (mode == 1) {
            for (int i = 0; i < romanized.length(); i++) {
                char c = romanized.charAt(i);
                if ((c >= 'a' && c <= 'z')
                        || (c >= 'A' && c <= 'Z')) return true;
            }
            return false;
        }
        String a = original.replaceAll("\\s+", "");
        String b = romanized.replaceAll("\\s+", "");
        return !a.equalsIgnoreCase(b);
    }

    // ---- per-character dispatch -------------------------------------------

    private static String charRoman(String s, int i, StringBuilder outSoFar) {
        char c = s.charAt(i);
        if (c >= 0xAC00 && c <= 0xD7A3) return hangulSyllable(c);
        if (c >= 0x3130 && c <= 0x318F) {
            String r = COMPAT_JAMO.get(c);
            return r == null ? "" : r;
        }
        if (c >= 0x1100 && c <= 0x11FF) return jamo(c);
        if (isKana(c)) {
            String r = KANA.get(String.valueOf(c));
            return r == null ? "" : r;
        }
        if (c >= 0x0400 && c <= 0x04FF) {
            String r = CYRILLIC.get(Character.toLowerCase(c));
            return r == null ? "" : matchCase(c, r);
        }
        if (c >= 0x0370 && c <= 0x03FF) {
            String r = GREEK.get(Character.toLowerCase(c));
            return r == null ? "" : matchCase(c, r);
        }
        if (c >= 0x0590 && c <= 0x05FF) {
            String r = HEBREW.get(c);
            return r == null ? "" : r;
        }
        if ((c >= 0x0600 && c <= 0x06FF) || (c >= 0x0750 && c <= 0x077F)) {
            return arabic(s, i, outSoFar);
        }
        if (c >= 0x0E00 && c <= 0x0E7F) return thai(c);
        if (c >= 0x0900 && c <= 0x0D7F) return indic(s, i);
        if (c >= 0x0530 && c <= 0x058F) {
            String r = ARMENIAN.get(Character.toLowerCase(c));
            return r == null ? "" : matchCase(c, r);
        }
        if (c >= 0x10A0 && c <= 0x10FF) {
            String r = GEORGIAN.get(Character.toLowerCase(c));
            return r == null ? "" : r;
        }
        return null; // Latin, punctuation, kanji/Hanzi, dll: apa adanya
    }

    private static String matchCase(char src, String roman) {
        if (roman.isEmpty() || !Character.isUpperCase(src)) return roman;
        return Character.toUpperCase(roman.charAt(0)) + roman.substring(1);
    }

    // ---- Hangul -------------------------------------------------------------

    private static final String[] CHO = {
            "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss",
            "", "j", "jj", "ch", "k", "t", "p", "h"};
    private static final String[] JUNG = {
            "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa",
            "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i"};
    private static final String[] JONG = {
            "", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "l",
            "l", "l", "p", "l", "m", "p", "p", "t", "t", "ng", "t",
            "t", "k", "t", "p", "t"};

    private static String hangulSyllable(char c) {
        int idx = c - 0xAC00;
        int cho = idx / (21 * 28);
        int jung = (idx % (21 * 28)) / 28;
        int jong = idx % 28;
        return CHO[cho] + JUNG[jung] + JONG[jong];
    }

    private static String jamo(char c) {
        if (c >= 0x1100 && c <= 0x1112) return CHO[c - 0x1100];
        if (c >= 0x1161 && c <= 0x1175) return JUNG[c - 0x1161];
        if (c >= 0x11A8 && c <= 0x11C2) return JONG[c - 0x11A7];
        return "";
    }

    private static final Map<Character, String> COMPAT_JAMO = new HashMap<>();
    static {
        String pairs = "ㄱg ㄲkk ㄳk ㄴn ㄵn ㄶn ㄷd ㄸtt ㄹr ㄺk ㄻm ㄼl ㄽl ㄾl "
                + "ㄿp ㅀl ㅁm ㅂb ㅃpp ㅄp ㅅs ㅆss ㅇng ㅈj ㅉjj ㅊch ㅋk ㅌt ㅍp ㅎh "
                + "ㅏa ㅐae ㅑya ㅒyae ㅓeo ㅔe ㅕyeo ㅖye ㅗo ㅘwa ㅙwae ㅚoe ㅛyo "
                + "ㅜu ㅝwo ㅞwe ㅟwi ㅠyu ㅡeu ㅢui ㅣi";
        for (String p : pairs.split(" ")) {
            COMPAT_JAMO.put(p.charAt(0), p.substring(1));
        }
    }

    // ---- Kana ---------------------------------------------------------------

    private static boolean isKana(char c) {
        return (c >= 0x3041 && c <= 0x3096)
                || (c >= 0x30A1 && c <= 0x30FA)
                || (c >= 0x31F0 && c <= 0x31FF);
    }

    private static boolean isSmallKana(char c) {
        return "ゃゅょぁぃぅぇぉャュョァィゥェォ".indexOf(c) >= 0;
    }

    private static String kanaRoman(String s, int i) {
        if (i >= s.length() || !isKana(s.charAt(i))) return null;
        if (i + 1 < s.length() && isSmallKana(s.charAt(i + 1))) {
            String dg = KANA.get(s.substring(i, i + 2));
            if (dg != null) return dg;
        }
        return KANA.get(String.valueOf(s.charAt(i)));
    }

    private static final Map<String, String> KANA = new HashMap<>();
    static {
        String[][] rows = {
                {"あいうえお", "a i u e o"},
                {"かきくけこ", "ka ki ku ke ko"},
                {"さしすせそ", "sa shi su se so"},
                {"たちつてと", "ta chi tsu te to"},
                {"なにぬねの", "na ni nu ne no"},
                {"はひふへほ", "ha hi fu he ho"},
                {"まみむめも", "ma mi mu me mo"},
                {"やゆよ", "ya yu yo"},
                {"らりるれろ", "ra ri ru re ro"},
                {"わゐゑをん", "wa i e wo n"},
                {"がぎぐげご", "ga gi gu ge go"},
                {"ざじずぜぞ", "za ji zu ze zo"},
                {"だぢづでど", "da ji zu de do"},
                {"ばびぶべぼ", "ba bi bu be bo"},
                {"ぱぴぷぺぽ", "pa pi pu pe po"},
                {"ぁぃぅぇぉゃゅょゎ", "a i u e o ya yu yo wa"},
                {"アイウエオ", "a i u e o"},
                {"カキクケコ", "ka ki ku ke ko"},
                {"サシスセソ", "sa shi su se so"},
                {"タチツテト", "ta chi tsu te to"},
                {"ナニヌネノ", "na ni nu ne no"},
                {"ハヒフヘホ", "ha hi fu he ho"},
                {"マミムメモ", "ma mi mu me mo"},
                {"ヤユヨ", "ya yu yo"},
                {"ラリルレロ", "ra ri ru re ro"},
                {"ワヰヱヲン", "wa i e wo n"},
                {"ガギグゲゴ", "ga gi gu ge go"},
                {"ザジズゼゾ", "za ji zu ze zo"},
                {"ダヂヅデド", "da ji zu de do"},
                {"バビブベボ", "ba bi bu be bo"},
                {"パピプペポ", "pa pi pu pe po"},
                {"ァィゥェォャュョヮ", "a i u e o ya yu yo wa"},
                {"ヴヵヶ", "vu ka ke"},
        };
        for (String[] row : rows) {
            String[] rom = row[1].split(" ");
            for (int i = 0; i < row[0].length() && i < rom.length; i++) {
                KANA.put(String.valueOf(row[0].charAt(i)), rom[i]);
            }
        }
        String digraphs = "きゃkya きゅkyu きょkyo しゃsha しゅshu しょsho "
                + "ちゃcha ちゅchu ちょcho にゃnya にゅnyu にょnyo "
                + "ひゃhya ひゅhyu ひょhyo みゃmya みゅmyu みょmyo "
                + "りゃrya りゅryu りょryo ぎゃgya ぎゅgyu ぎょgyo "
                + "じゃja じゅju じょjo ぢゃja ぢゅju ぢょjo "
                + "びゃbya びゅbyu びょbyo ぴゃpya ぴゅpyu ぴょpyo "
                + "キャkya キュkyu キョkyo シャsha シュshu ショsho "
                + "チャcha チュchu チョcho ニャnya ニュnyu ニョnyo "
                + "ヒャhya ヒュhyu ヒョhyo ミャmya ミュmyu ミョmyo "
                + "リャrya リュryu リョryo ギャgya ギュgyu ギョgyo "
                + "ジャja ジュju ジョjo ヂャja ヂュju ヂョjo "
                + "ビャbya ビュbyu ビョbyo ピャpya ピュpyu ピョpyo "
                + "ファfa フィfi フェfe フォfo ウィwi ウェwe ウォwo "
                + "ヴァva ヴィvi ヴェve ヴォvo ティti ディdi トゥtu ドゥdu "
                + "ツァtsa ツィtsi ツェtse ツォtso チェche シェshe ジェje";
        for (String p : digraphs.split(" ")) {
            KANA.put(p.substring(0, 2), p.substring(2));
        }
    }

    // ---- Cyrillic / Greek / Hebrew / Armenian / Georgian -------------------

    private static Map<Character, String> table(String pairs) {
        Map<Character, String> m = new HashMap<>();
        for (String p : pairs.split(" ")) {
            if (p.length() >= 2) m.put(p.charAt(0), p.substring(1));
        }
        return m;
    }

    private static final Map<Character, String> CYRILLIC = table(
            "аa бb вv гg дd еe ёyo жzh зz иi йy кk лl мm нn оo пp рr сs "
            + "тt уu фf хkh цts чch шsh щshch ъ' ыy ь' эe юyu яya "
            + "єye іi їyi ґg ђdj ћc џdz љlj њnj ѓgj ќkj ўw ѕdz ъ' "
            + "қq ғgh ңng үu ұu һh әa өo җzh ҡq ҥng ҫs ҭt ҵts ҷch Ҹch");

    private static final Map<Character, String> GREEK = table(
            "αa βv γg δd εe ζz ηi θth ιi κk λl μm νn ξx οo πp ρr σs ςs "
            + "τt υy φf χkh ψps ωo άa έe ήi ίi όo ύy ώo ϊi ϋy ΐi ΰy");

    private static final Map<String, String> GREEK_DIGRAPHS = new HashMap<>();
    static {
        String[][] dg = {
                {"ου", "ou"}, {"ει", "i"}, {"οι", "i"}, {"αι", "e"},
                {"αυ", "av"}, {"ευ", "ev"}, {"μπ", "b"}, {"ντ", "d"},
                {"γκ", "g"}, {"τσ", "ts"}, {"τζ", "tz"}, {"γγ", "ng"},
        };
        for (String[] p : dg) GREEK_DIGRAPHS.put(p[0], p[1]);
    }

    private static final Map<Character, String> HEBREW = table(
            "א' בb גg דd הh וv זz חkh טt יy כk ךkh לl מm םm נn ןn "
            + "סs ע' פp ףf צts ץts קk רr שsh תt "
            + "ְe ֱe ֲa ֳo ִi ֵe ֶe ַa ָa ֹo ֻu ּ ֿ");

    private static final Map<Character, String> ARMENIAN = table(
            "աa բb գg դd եe զz էe ըy թt ժzh իi լl խkh ծts կk հh "
            + "ձdz ղgh ճch մm յy նn շsh ոo չch պp ջj ռr սs վv տt "
            + "րr ցts ւv փp քq օo ֆf ևyev");

    private static final Map<Character, String> GEORGIAN = table(
            "აa ბb გg დd ეe ვv ზz თt იi კk' ლl მm ნn ოo პp' ჟzh რr "
            + "სs ტt' უu ფp ქk ღgh ყq' შsh ჩch ცts ძdz წts' ჭch' ხkh ჯj ჰh");

    // ---- Arabic ---------------------------------------------------------------

    private static String arabic(String s, int i, StringBuilder outSoFar) {
        char c = s.charAt(i);
        switch (c) {
            case 0x064B: case 0x064C: return "n";   // tanwin (approx)
            case 0x064D: return "n";
            case 0x064E: return "a";                // fatha
            case 0x064F: return "u";                // damma
            case 0x0650: return "i";                // kasra
            case 0x0651: // shadda: double previous consonant
                for (int j = outSoFar.length() - 1; j >= 0; j--) {
                    char p = outSoFar.charAt(j);
                    if (Character.isLetter(p)) return String.valueOf(p);
                }
                return "";
            case 0x0652: case 0x0640: return "";    // sukun, tatweel
            case 0x0670: return "a";
            default:
                String r = ARABIC.get(c);
                return r == null ? "" : r;
        }
    }

    private static final Map<Character, String> ARABIC = table(
            "اa بb تt ثth جj حh خkh دd ذdh رr زz سs شsh صs ضd طt ظz "
            + "ع' غgh فf قq كk لl مm نn هh وw يy ةa ىa آaa أa إi ؤw "
            + "ئy ء' پp چch گg ڤv ژzh ڭng ںn ھh ےe یy کk");

    // ---- Thai -----------------------------------------------------------------

    private static final String[] THAI_PREPOSED = {"e", "ae", "o", "ai", "ai"};

    private static boolean isThaiConsonant(char c) {
        return c >= 0x0E01 && c <= 0x0E2E;
    }

    private static String thaiConsonant(char c) {
        String r = THAI.get(c);
        return r == null ? "" : r;
    }

    private static String thai(char c) {
        // Tone marks + silencer + misc marks: drop.
        if ((c >= 0x0E48 && c <= 0x0E4B) || c == 0x0E4C || c == 0x0E4D
                || c == 0x0E4E || c == 0x0E2F || c == 0x0E46) return "";
        if (c >= 0x0E50 && c <= 0x0E59) return String.valueOf(c - 0x0E50);
        String r = THAI.get(c);
        return r == null ? "" : r;
    }

    private static final Map<Character, String> THAI = table(
            "กk ขkh ฃkh คkh ฅkh ฆkh งng จch ฉch ชch ซs ฌch ญy ฎd ฏt "
            + "ฐth ฑth ฒth ณn ดd ตt ถth ทth ธth นn บb ปp ผph ฝf พph ฟf "
            + "ภph มm ยy รr ลl วw ศs ษs สs หh ฬl อo ฮh "
            + "ะa ัa าa ำam ิi ีi ึue ืue ุu ูu ฤrue ฦlue ็o ่ ้ ๊ ๋");

    // ---- Indic (shared block layout: Devanagari..Malayalam) ------------------
    // Blok Indic berbagi tata letak offset yang sama, jadi satu
    // tabel offset berlaku untuk Devanagari, Bengali, Gurmukhi,
    // Gujarati, Oriya, Tamil, Telugu, Kannada, Malayalam.
    // Konsonan membawa vokal bawaan "a" kecuali diikuti matra
    // (tanda vokal) atau virama (penghilang vokal).

    private static String indic(String s, int i) {
        char c = s.charAt(i);
        int base = (c / 0x80) * 0x80;
        int off = c - base;
        if (off >= 0x66 && off <= 0x6F) return String.valueOf(off - 0x66);
        String cons = INDIC_CONS.get(off);
        if (cons != null) {
            // Lihat karakter berikutnya dalam blok yang sama.
            if (i + 1 < s.length()) {
                char n = s.charAt(i + 1);
                int nOff = n - base;
                if (n >= base && n < base + 0x80) {
                    if (nOff == 0x4D) return cons;          // virama
                    String matra = INDIC_MATRA.get(nOff);
                    if (matra != null) return cons + matra;
                }
            }
            return cons + "a";
        }
        String vowel = INDIC_VOWEL.get(off);
        if (vowel != null) return vowel;
        // Matra/virama sudah ditangani bersama konsonan sebelumnya.
        if (INDIC_MATRA.containsKey(off) || off == 0x4D) return "";
        if (off == 0x02 || off == 0x01) return "n";        // anusvara
        if (off == 0x03) return "h";                        // visarga
        if (off == 0x3C || off == 0x3D) return "";          // nukta, avagraha
        return "";
    }

    private static Map<Integer, String> offsetTable(String pairs) {
        Map<Integer, String> m = new HashMap<>();
        for (String p : pairs.split(" ")) {
            int colon = p.indexOf(':');
            if (colon > 0) {
                m.put(Integer.parseInt(p.substring(0, colon), 16),
                        p.substring(colon + 1));
            }
        }
        return m;
    }

    private static final Map<Integer, String> INDIC_CONS = offsetTable(
            "15:k 16:kh 17:g 18:gh 19:ng 1A:ch 1B:chh 1C:j 1D:jh 1E:ny "
            + "1F:t 20:th 21:d 22:dh 23:n 24:t 25:th 26:d 27:dh 28:n "
            + "2A:p 2B:ph 2C:b 2D:bh 2E:m 2F:y 30:r 31:rr 32:l 33:ll "
            + "34:zh 35:v 36:sh 37:sh 38:s 39:h 58:q 59:kh 5A:gh 5B:z "
            + "5C:rr 5D:rr 5E:f 5F:y");
    private static final Map<Integer, String> INDIC_VOWEL = offsetTable(
            "05:a 06:aa 07:i 08:ii 09:u 0A:uu 0B:ri 0C:li 0D:e 0E:e "
            + "0F:e 10:ai 11:o 12:o 13:o 14:au 60:ri 61:li");
    private static final Map<Integer, String> INDIC_MATRA = offsetTable(
            "3E:aa 3F:i 40:ii 41:u 42:uu 43:ri 44:ri 46:e 47:e 48:ai "
            + "4A:o 4B:o 4C:au 62:li 63:li");
}
