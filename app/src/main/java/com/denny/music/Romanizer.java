package com.denny.music;

import java.text.Normalizer;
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
        return (c >= 0xAC00 && c <= 0xD7A3)          // Hangul
                || (c >= 0x1100 && c <= 0x11FF)
                || (c >= 0x3130 && c <= 0x318F)
                || (c >= 0xA960 && c <= 0xA97F)
                || (c >= 0xD7B0 && c <= 0xD7FF)
                || (c >= 0x3040 && c <= 0x30FF)      // kana
                || (c >= 0x31F0 && c <= 0x31FF)
                || (c >= 0xFF66 && c <= 0xFF9F)      // halfwidth kana
                || (c >= 0x0400 && c <= 0x04FF)      // Cyrillic
                || (c >= 0x0500 && c <= 0x052F)
                || (c >= 0x1C80 && c <= 0x1C8F)
                || (c >= 0x0370 && c <= 0x03FF)      // Greek
                || (c >= 0x1F00 && c <= 0x1FFF)      // Greek ext
                || (c >= 0x0590 && c <= 0x05FF)      // Hebrew
                || (c >= 0xFB1D && c <= 0xFB4F)
                || (c >= 0x0600 && c <= 0x06FF)      // Arabic
                || (c >= 0x0750 && c <= 0x077F)
                || (c >= 0x08A0 && c <= 0x08FF)
                || (c >= 0xFB50 && c <= 0xFDFF)
                || (c >= 0xFE70 && c <= 0xFEFF)
                || (c >= 0x0E00 && c <= 0x0E7F)      // Thai
                || (c >= 0x0E80 && c <= 0x0EFF)      // Lao
                || (c >= 0x0900 && c <= 0x0D7F)      // Indic
                || (c >= 0x0D80 && c <= 0x0DFF)      // Sinhala
                || (c >= 0x0530 && c <= 0x058F)      // Armenian
                || (c >= 0xFB13 && c <= 0xFB17)
                || (c >= 0x10A0 && c <= 0x10FF)      // Georgian
                || (c >= 0x1C90 && c <= 0x1CBF)
                || (c >= 0x2D00 && c <= 0x2D2F)
                || (c >= 0x1000 && c <= 0x109F)      // Myanmar
                || (c >= 0x1780 && c <= 0x17FF)      // Khmer
                || (c >= 0x0F00 && c <= 0x0FFF);     // Tibetan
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
        String lastKana = "";
        while (i < s.length()) {
            char c = s.charAt(i);
            // Hangul: satu kata utuh supaya aturan bunyi
            // antar-suku-kata bekerja (mega#18).
            if (c >= 0xAC00 && c <= 0xD7A3) {
                int j = i;
                while (j < s.length()
                        && s.charAt(j) >= 0xAC00
                        && s.charAt(j) <= 0xD7A3) j++;
                out.append(hangulWord(s.substring(i, j)));
                i = j;
                continue;
            }
            // Thai/Lao preposed + vokal majemuk (A13).
            int thaiUsed = thaiSyllable(s, i, out);
            if (thaiUsed > 0) { i += thaiUsed; continue; }
            // Greek digraph konteks posisi/tonos (A15).
            int greekUsed = greekDigraph(s, i, out);
            if (greekUsed > 0) { i += greekUsed; continue; }
            // Armenian digraph + awal kata.
            int armUsed = armenianAt(s, i, out);
            if (armUsed > 0) { i += armUsed; continue; }
            // Kana digraph.
            if (isKana(c) && i + 1 < s.length()
                    && isSmallKana(s.charAt(i + 1))) {
                String dg = KANA.get(s.substring(i, i + 2));
                if (dg != null) {
                    out.append(dg);
                    lastKana = dg;
                    i += 2;
                    continue;
                }
            }
            // Sokuon: sebelum ch menjadi t (matcha).
            if ((c == 0x3063 || c == 0x30C3) && i + 1 < s.length()) {
                String next = kanaRoman(s, i + 1);
                if (next != null && !next.isEmpty()
                        && !"aeioun".contains(
                                next.substring(0, 1))) {
                    out.append(next.startsWith("ch")
                            ? 't' : next.charAt(0));
                }
                i++;
                continue;
            }
            // Long vowel mark: vokal terakhir (pindai terbatas).
            if (c == 0x30FC) {
                for (int j = out.length() - 1;
                        j >= 0 && j >= out.length() - 8; j--) {
                    char v = out.charAt(j);
                    if ("aeiou".indexOf(v) >= 0) {
                        out.append(v);
                        break;
                    }
                    if (Character.isLetter(v)) break;
                }
                i++;
                continue;
            }
            // Tanda ulang kana.
            if (c == 0x309D || c == 0x309E || c == 0x30FD
                    || c == 0x30FE) {
                out.append(lastKana);
                i++;
                continue;
            }
            // Partikel kana: は/へ di akhir segmen = wa/e,
            // を = o, ん sebelum labial = m.
            if (c == 0x306F || c == 0x30CF || c == 0x3078
                    || c == 0x30D8) {
                boolean segmentEnd = i + 1 >= s.length()
                        || !isKana(s.charAt(i + 1));
                boolean segmentStart = i == 0
                        || !isKana(s.charAt(i - 1));
                if (segmentEnd && !segmentStart) {
                    out.append(c == 0x306F || c == 0x30CF
                            ? "wa" : "e");
                    lastKana = c == 0x306F || c == 0x30CF
                            ? "wa" : "e";
                    i++;
                    continue;
                }
            }
            if (c == 0x3093 || c == 0x30F3) {
                String next = i + 1 < s.length()
                        ? kanaRoman(s, i + 1) : null;
                if (next != null && !next.isEmpty()
                        && "bpm".indexOf(next.charAt(0)) >= 0) {
                    out.append('m');
                    lastKana = "m";
                    i++;
                    continue;
                }
            }
            String r = charRoman(s, i, out);
            if (r != null) {
                out.append(r);
                if (isKana(c) && !r.isEmpty()) lastKana = r;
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

    // ---- Hangul bunyi antar-suku-kata -----------------------------

    private static String hangulWord(String word) {
        int n = word.length();
        int[] cho = new int[n];
        int[] jung = new int[n];
        int[] jong = new int[n];
        for (int i = 0; i < n; i++) {
            int idx = word.charAt(i) - 0xAC00;
            cho[i] = idx / (21 * 28);
            jung[i] = (idx % (21 * 28)) / 28;
            jong[i] = idx % 28;
        }
        String[] choR = new String[n];
        String[] jongR = new String[n];
        for (int i = 0; i < n; i++) {
            choR[i] = CHO[cho[i]];
            jongR[i] = JONG[jong[i]];
        }
        // Jong ganda: [sisa, pindah]
        int[][] dbl = {{3, 1, 9}, {5, 4, 12}, {6, 4, 18},
                {9, 8, 1}, {10, 8, 6}, {11, 8, 7}, {12, 8, 9},
                {13, 8, 16}, {14, 8, 17}, {15, 8, 18},
                {18, 17, 9}};
        for (int i = 0; i + 1 < n; i++) {
            int j = jong[i];
            int nextCho = cho[i + 1];
            if (j == 0) continue;
            if (nextCho == 11) {
                // Liaison ke suku kata bervokal awal.
                if (j == 21) continue; // ng tetap
                int[] pair = null;
                for (int[] d : dbl) if (d[0] == j) pair = d;
                if (pair != null) {
                    jongR[i] = JONG[pair[1]];
                    choR[i + 1] = CHO[pair[2]];
                } else {
                    int movedCho = jongToCho(j);
                    // Palatalisasi ㄷ/ㅌ + 이 -> ji/chi.
                    if ((j == 7 || j == 25) && jung[i + 1] == 20) {
                        choR[i + 1] = j == 7 ? "j" : "ch";
                    } else if (movedCho >= 0) {
                        choR[i + 1] = CHO[movedCho];
                    }
                    jongR[i] = "";
                }
                continue;
            }
            // Nasalisasi sebelum ㄴ/ㅁ.
            if (nextCho == 2 || nextCho == 6) {
                if (j == 1 || j == 2 || j == 24) jongR[i] = "ng";
                else if (j == 7 || j == 19 || j == 20
                        || j == 22 || j == 23 || j == 25) {
                    jongR[i] = "n";
                } else if (j == 17 || j == 26) jongR[i] = "m";
                if (j == 8 && nextCho == 2) {
                    jongR[i] = "l";
                    choR[i + 1] = "l";
                }
                continue;
            }
            if (j == 4 && nextCho == 5) {
                jongR[i] = "l";
                choR[i + 1] = "l";
                continue;
            }
            // Aspirasi dengan ㅎ.
            if (nextCho == 18) {
                if (j == 1 || j == 24) {
                    jongR[i] = ""; choR[i + 1] = "k";
                } else if (j == 7 || j == 25) {
                    jongR[i] = ""; choR[i + 1] = "t";
                } else if (j == 17 || j == 26) {
                    jongR[i] = ""; choR[i + 1] = "p";
                } else if (j == 22 || j == 23) {
                    jongR[i] = ""; choR[i + 1] = "ch";
                }
                continue;
            }
            if (j == 27) { // ㅎ akhir + konsonan
                if (nextCho == 0) choR[i + 1] = "k";
                else if (nextCho == 3) choR[i + 1] = "t";
                else if (nextCho == 7) choR[i + 1] = "p";
                else if (nextCho == 12) choR[i + 1] = "ch";
                if (nextCho == 0 || nextCho == 3
                        || nextCho == 7 || nextCho == 12) {
                    jongR[i] = "";
                }
                continue;
            }
            // Tensifikasi sesudah jong obstruent.
            if (j == 1 || j == 7 || j == 17 || j == 24
                    || j == 25 || j == 26) {
                if (nextCho == 0) choR[i + 1] = "kk";
                else if (nextCho == 3) choR[i + 1] = "tt";
                else if (nextCho == 7) choR[i + 1] = "pp";
                else if (nextCho == 9) choR[i + 1] = "ss";
                else if (nextCho == 12) choR[i + 1] = "jj";
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(choR[i]).append(JUNG[jung[i]])
                    .append(jongR[i]);
        }
        return sb.toString();
    }

    private static int jongToCho(int jong) {
        switch (jong) {
            case 1: case 24: return 0;
            case 4: return 2;
            case 7: case 19: case 20: case 25: return 3;
            case 8: return 5;
            case 16: return 6;
            case 17: case 26: return 7;
            case 22: case 23: return 12;
            case 27: return 18;
            default: return -1;
        }
    }

    // ---- Thai/Lao vokal majemuk -------------------------------------

    private static int thaiSyllable(String s, int i,
                                    StringBuilder out) {
        char c = s.charAt(i);
        boolean lao = c >= 0x0EC0 && c <= 0x0EC4;
        boolean thai = c >= 0x0E40 && c <= 0x0E44;
        if (!thai && !lao) return 0;
        int base = lao ? 0x0E80 : 0x0E00;
        int v = c - (lao ? 0x0EC0 : 0x0E40); // e ae o ai ai
        if (i + 1 >= s.length()) return 0;
        char c1 = s.charAt(i + 1);
        if (!isThaiConsonant(c1) && !(lao && c1 >= 0x0E81
                && c1 <= 0x0EAE)) return 0;
        String cons = lao ? laoConsonant(c1) : thaiConsonant(c1);
        if (cons.isEmpty()) return 0;
        int used = 2;
        // Kluster ร/ล/ว sesudah konsonan pertama.
        if (i + 2 < s.length()) {
            char c2 = s.charAt(i + 2);
            if (c2 == 0x0E23 || c2 == 0x0E25 || c2 == 0x0E27
                    || c2 == 0x0EA3 || c2 == 0x0EA5
                    || c2 == 0x0EA7) {
                String second = lao ? laoConsonant(c2)
                        : thaiConsonant(c2);
                if (!second.isEmpty()) {
                    cons += second;
                    used = 3;
                }
            }
        }
        int next = i + used;
        char after = next < s.length() ? s.charAt(next) : 0;
        String vowel;
        if (v == 0 && (after == 0x0E32 || after == 0x0EB2)) {
            vowel = "ao"; used++;              // เขา khao
        } else if (v == 0 && (after == 0x0E37
                || after == 0x0EB7)) {
            vowel = "uea"; used++;
            if (next + 1 < s.length()
                    && (s.charAt(next + 1) == 0x0E2D
                        || s.charAt(next + 1) == 0x0EAD)) used++;
        } else if (v == 0 && (after == 0x0E35
                || after == 0x0EB5)) {
            vowel = "ia"; used++;
            if (next + 1 < s.length()
                    && (s.charAt(next + 1) == 0x0E30
                        || s.charAt(next + 1) == 0x0EB0)) used++;
        } else if (v == 0 && (after == 0x0E47
                || after == 0x0EC7)) {
            vowel = "e"; used++;               // เป็น pen
        } else if (v == 2 && (after == 0x0E30
                || after == 0x0EB0)) {
            vowel = "o"; used++;
        } else {
            vowel = THAI_PREPOSED[v];
        }
        // Nada sesudah vokal majemuk dibuang di sini.
        int toneAt = i + used;
        if (toneAt < s.length()) {
            char t = s.charAt(toneAt);
            if ((t >= 0x0E48 && t <= 0x0E4B)
                    || (t >= 0x0EC8 && t <= 0x0ECB)) used++;
        }
        out.append(cons).append(vowel);
        return used;
    }

    // ---- Greek digraph konteks ---------------------------------------

    private static char greekBase(char c) {
        String d = Normalizer.normalize(String.valueOf(c),
                Normalizer.Form.NFD);
        return Character.toLowerCase(d.charAt(0));
    }

    private static int greekDigraph(String s, int i,
                                    StringBuilder out) {
        char c = s.charAt(i);
        boolean greek = (c >= 0x0370 && c <= 0x03FF)
                || (c >= 0x1F00 && c <= 0x1FFF);
        if (!greek || i + 1 >= s.length()) return 0;
        char c2 = s.charAt(i + 1);
        boolean greek2 = (c2 >= 0x0370 && c2 <= 0x03FF)
                || (c2 >= 0x1F00 && c2 <= 0x1FFF);
        if (!greek2) return 0;
        String pair = "" + greekBase(c) + greekBase(c2);
        boolean initial = i == 0
                || !Character.isLetter(s.charAt(i - 1));
        String r = null;
        switch (pair) {
            case "ου": r = "ou"; break;
            case "ει": case "οι": case "υι": r = "i"; break;
            case "αι": r = "e"; break;
            case "αυ": case "ευ": case "ηυ": {
                char after = i + 2 < s.length()
                        ? greekBase(s.charAt(i + 2)) : 0;
                boolean voiceless = "κπστφχθξψ".indexOf(after) >= 0
                        || after == 0;
                String head = pair.charAt(0) == 'α' ? "a"
                        : pair.charAt(0) == 'ε' ? "e" : "i";
                r = head + (voiceless ? "f" : "v");
                break;
            }
            case "μπ": r = initial ? "b" : "mp"; break;
            case "ντ": r = initial ? "d" : "nd"; break;
            case "γκ": r = initial ? "g" : "ngk"; break;
            case "γγ": r = "ng"; break;
            case "τσ": r = "ts"; break;
            case "τζ": r = "tz"; break;
            default: break;
        }
        if (r == null) return 0;
        out.append(matchCase(c, r));
        return 2;
    }

    // ---- Armenian ------------------------------------------------------

    private static int armenianAt(String s, int i,
                                  StringBuilder out) {
        char c = s.charAt(i);
        if (c < 0x0530 || c > 0x058F) return 0;
        boolean initial = i == 0
                || !Character.isLetter(s.charAt(i - 1));
        if (i + 1 < s.length()) {
            String pair = ("" + c + s.charAt(i + 1))
                    .toLowerCase(java.util.Locale.ROOT);
            if (pair.equals("ու")) {
                out.append(matchCase(c, "u"));
                return 2;
            }
            if (pair.equals("եւ") || pair.equals("և")) {
                out.append(matchCase(c, "yev"));
                return 2;
            }
        }
        char low = Character.toLowerCase(c);
        if (initial && low == 'ե') {
            out.append(matchCase(c, "ye"));
            return 1;
        }
        if (initial && low == 'ո') {
            out.append(matchCase(c, "vo"));
            return 1;
        }
        return 0;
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
        String a = original.replaceAll("[\\s\\u00A0\\u2000-\\u200A\\u202F]+", "");
        String b = romanized.replaceAll("[\\s\\u00A0\\u2000-\\u200A\\u202F]+", "");
        return !a.equalsIgnoreCase(b);
    }

    // ---- per-character dispatch -------------------------------------------

    private static String charRoman(String s, int i,
                                    StringBuilder outSoFar) {
        char c = s.charAt(i);
        if (c >= 0xAC00 && c <= 0xD7A3) return hangulSyllable(c);
        if (c >= 0x3130 && c <= 0x318F) {
            String r = COMPAT_JAMO.get(c);
            return r; // null = diteruskan apa adanya (A11)
        }
        if (c >= 0x1100 && c <= 0x11FF) {
            String r = jamo(c);
            return r.isEmpty() ? null : r;
        }
        if (c >= 0xA960 && c <= 0xA97F) {
            int idx = c - 0xA960;
            return idx < CHO.length ? CHO[idx] : null;
        }
        if (isKana(c)) {
            if (c == 0x3092 || c == 0x30F2) return "o"; // を
            String r = KANA.get(String.valueOf(c));
            return r;
        }
        if (c >= 0xFF66 && c <= 0xFF9F) {
            String full = Normalizer.normalize(
                    String.valueOf(c), Normalizer.Form.NFKC);
            if (full.length() == 1 && isKana(full.charAt(0))) {
                if (full.charAt(0) == 0x3092
                        || full.charAt(0) == 0x30F2) return "o";
                return KANA.get(full);
            }
            if (c == 0xFF70) return null; // ｰ ditangani ー? teruskan
            return null;
        }
        if ((c >= 0x0400 && c <= 0x052F)
                || (c >= 0x1C80 && c <= 0x1C8F)) {
            if (c >= 0x0483 && c <= 0x0489) return ""; // combining
            String r = CYRILLIC.get(Character.toLowerCase(c));
            return r == null ? null : matchCase(c, r);
        }
        if ((c >= 0x0370 && c <= 0x03FF)
                || (c >= 0x1F00 && c <= 0x1FFF)) {
            String r = GREEK.get(greekBase(c));
            return r == null ? null : matchCase(c, r);
        }
        if ((c >= 0x0590 && c <= 0x05FF)
                || (c >= 0xFB1D && c <= 0xFB4F)) {
            if (c >= 0x0591 && c <= 0x05BD
                    || c == 0x05BF || c >= 0x05C1 && c <= 0x05C2
                    || c >= 0x05C4 && c <= 0x05C7) return "";
            String r = HEBREW.get(c);
            if (r == null && c >= 0xFB1D) {
                String d = Normalizer.normalize(
                        String.valueOf(c), Normalizer.Form.NFKC);
                if (d.length() >= 1) r = HEBREW.get(d.charAt(0));
            }
            return r;
        }
        if ((c >= 0x0600 && c <= 0x06FF)
                || (c >= 0x0750 && c <= 0x077F)
                || (c >= 0x08A0 && c <= 0x08FF)
                || (c >= 0xFB50 && c <= 0xFDFF)
                || (c >= 0xFE70 && c <= 0xFEFF)) {
            return arabic(s, i, outSoFar);
        }
        if (c >= 0x0E00 && c <= 0x0E7F) return thaiAt(s, i);
        if (c >= 0x0E80 && c <= 0x0EFF) return lao(c);
        if (c >= 0x0900 && c <= 0x0D7F) return indic(s, i);
        if (c >= 0x0D80 && c <= 0x0DFF) return sinhala(s, i);
        if ((c >= 0x0530 && c <= 0x058F)
                || (c >= 0xFB13 && c <= 0xFB17)) {
            if (c >= 0xFB13) {
                String d = Normalizer.normalize(
                        String.valueOf(c), Normalizer.Form.NFKC);
                StringBuilder sb = new StringBuilder();
                for (char dch : d.toCharArray()) {
                    String r = ARMENIAN.get(
                            Character.toLowerCase(dch));
                    if (r == null) return null;
                    sb.append(r);
                }
                return sb.toString();
            }
            String r = ARMENIAN.get(Character.toLowerCase(c));
            return r == null ? null : matchCase(c, r);
        }
        if ((c >= 0x10A0 && c <= 0x10FF)
                || (c >= 0x1C90 && c <= 0x1CBF)
                || (c >= 0x2D00 && c <= 0x2D2F)) {
            char base = c;
            boolean capital = false;
            if (c >= 0x1C90 && c <= 0x1CBF) {
                base = (char) (c - 0xBC0);
                capital = true;
            } else if (c >= 0x10A0 && c <= 0x10C5) {
                base = (char) (c + 0x30);
                capital = true;
            } else if (c >= 0x2D00 && c <= 0x2D2F) {
                base = (char) (c - 0x1C30);
            }
            String r = GEORGIAN.get(base);
            return r == null ? null
                    : capital ? matchCase('A', r) : r;
        }
        if (c >= 0x1000 && c <= 0x109F) return myanmar(c);
        if (c >= 0x1780 && c <= 0x17FF) return khmer(s, i);
        if (c >= 0x0F00 && c <= 0x0FFF) return tibetan(c);
        return null;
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
                + "ツァtsa ツィtsi ツェtse ツォtso チェche シェshe ジェje "
                + "テュtyu デュdyu フュfyu クァkwa グァgwa スィsi "
                + "ズィzi ウゥwu ヴュvyu キェkye ギェgye";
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
            + "қq ғgh ңng үu ұu һh әa өo җzh ҡq ҥng ҫs ҭt ҵts ҷch Ҹch "
            + "јj ѕdz џdz љlj њnj ћc ђdj ъ' ыy ь' эe "
            + "Ґg Ғgh Җzh Ҙz Қq Ңng Үu Ұu Һh Әa Өo");

    private static final Map<Character, String> GREEK = table(
            "αa βv γg δd εe ζz ηi θth ιi κk λl μm νn ξx οo πp ρr σs ςs "
            + "τt υi φf χkh ψps ωo άa έe ήi ίi όo ύi ώo ϊi ϋy ΐi ΰy");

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

    private static String arabic(String s, int i,
                                 StringBuilder outSoFar) {
        char c = s.charAt(i);
        // Angka Arab-Indic diteruskan sebagai digit (A11).
        if (c >= 0x0660 && c <= 0x0669) {
            return String.valueOf(c - 0x0660);
        }
        if (c >= 0x06F0 && c <= 0x06F9) {
            return String.valueOf(c - 0x06F0);
        }
        switch (c) {
            case 0x064B: return "an";
            case 0x064C: return "un";
            case 0x064D: return "in";
            case 0x064E: return "a";
            case 0x064F: return "u";
            case 0x0650: return "i";
            case 0x0651: {
                // Shadda menggandakan KONSONAN sebelumnya,
                // bukan vokal terakhir (A12).
                for (int j = outSoFar.length() - 1;
                        j >= 0 && j >= outSoFar.length() - 10; j--) {
                    char pch = outSoFar.charAt(j);
                    if ("aeiou' ".indexOf(pch) >= 0) continue;
                    if (Character.isLetter(pch)) {
                        String unit = String.valueOf(pch);
                        if (j > 0 && pch == 'h'
                                && "kstdg".indexOf(
                                        outSoFar.charAt(j - 1)) >= 0) {
                            unit = outSoFar.substring(j - 1, j + 1);
                        }
                        // Vokal harakat sudah tertulis sebelum
                        // shadda: sisipkan gandaan sebelum
                        // vokal itu (muhammad, bukan muhamamd).
                        int len = outSoFar.length();
                        if (len > 0 && "aeiou".indexOf(
                                outSoFar.charAt(len - 1)) >= 0
                                && j < len - 1) {
                            outSoFar.insert(len - 1, unit);
                            return "";
                        }
                        return unit;
                    }
                    break;
                }
                return "";
            }
            case 0x0652: case 0x0640: return "";
            case 0x0670: return "a";
            default: break;
        }
        if (c >= 0x064B && c <= 0x065F) return "";
        if (c >= 0x0610 && c <= 0x061A) return null;
        // Hamza carrier + harakat: vokal dari harakat saja.
        if ((c == 0x0623 || c == 0x0625 || c == 0x0624
                || c == 0x0626)
                && i + 1 < s.length()
                && s.charAt(i + 1) >= 0x064B
                && s.charAt(i + 1) <= 0x0652) {
            return "";
        }
        if (c == 0x0627 && i > 0 && s.charAt(i - 1) == 0x064B) {
            return "";
        }
        String r = ARABIC.get(c);
        if (r != null) return r;
        if (c >= 0xFB50) {
            String d = Normalizer.normalize(
                    String.valueOf(c), Normalizer.Form.NFKC);
            StringBuilder sb = new StringBuilder();
            for (char dch : d.toCharArray()) {
                String dr = ARABIC.get(dch);
                if (dr == null) return null;
                sb.append(dr);
            }
            return sb.toString();
        }
        return null; // tanda baca/karakter lain apa adanya
    }

    private static final Map<Character, String> ARABIC = table(
            "اa بb تt ثth جj حh خkh دd ذdh رr زz سs شsh صs ضd طt ظz "
            + "ع' غgh فf قq كk لl مm نn هh وw يy ةa ىa آaa أa إi ؤw "
            + "ئy ء' پp چch گg ڤv ژzh ڭng ںn ھh ےe یy کk "
            + "ٹt ڈd ڑr ړr ږzh ښkh ڜs ڝs ڞs ڟt ڠgh ڡf ڢf ڣf "
            + "ڤv ڥf ڦp ڧq ڨq کk ګg ڬg ڭng ڮg ںn ڰg ڱng ڲng "
            + "ڳg ڴg ڵl ڶl ڷl ڸl ٹt ٻb ټt ٿth ڀb ځj ڂj ڃj ڄj");

    // ---- Thai -----------------------------------------------------------------

    private static final String[] THAI_PREPOSED = {"e", "ae", "o", "ai", "ai"};

    private static boolean isThaiConsonant(char c) {
        return c >= 0x0E01 && c <= 0x0E2E;
    }

    private static String thaiConsonant(char c) {
        String r = THAI.get(c);
        return r;
    }

    private static String thaiAt(String s, int i) {
        char c = s.charAt(i);
        // Konsonan akhir kata bunyi final Thai.
        if (isThaiConsonant(c)
                && (i + 1 >= s.length()
                    || !isThaiConsonant(s.charAt(i + 1))
                        && !(s.charAt(i + 1) >= 0x0E30
                            && s.charAt(i + 1) <= 0x0E4E))
                && i > 0) {
            String fin = THAI_FINAL.get(c);
            // Hanya bila sebelumnya ada vokal (bukan awal
            // suku kata tanpa vokal tertulis).
            char prev = s.charAt(i - 1);
            if (fin != null && ((prev >= 0x0E30 && prev <= 0x0E4E)
                    || isThaiConsonant(prev))) {
                return fin;
            }
        }
        return thai(c);
    }

    private static final Map<Character, String> THAI_FINAL = table(
            "กk ขk คk ฆk งng จt ชt ซt ฌt ฎt ฏt ฐt ฑt ฒt ดt ตt "
            + "ถt ทt ธt ศt ษt สt บp ปp พp ฟp ภp รn ลn ฬn ณn นn "
            + "มm ยy วw อo");

    private static String laoConsonant(char c) {
        String r = LAO.get(c);
        return r == null ? "" : r;
    }

    private static String lao(char c) {
        if ((c >= 0x0EC8 && c <= 0x0ECB) || c == 0x0ECC) return "";
        if (c >= 0x0ED0 && c <= 0x0ED9) {
            return String.valueOf(c - 0x0ED0);
        }
        String r = LAO.get(c);
        return r;
    }

    private static final Map<Character, String> LAO = table(
            "ກk ຂkh ຄkh \u0E87ng ຈch ສs ຊs ຍy ດd ຕt ຖth ທth ນn ບb ປp "
            + "ຜph ຝf ພph ຟf ມm ຢy ຣr ລl ວw ຫh ອo ຮh "
            + "ະa ັa າa ຳam ິi ີi ຶue ືue ຸu ູu ົo");

    private static String sinhala(String s, int i) {
        char c = s.charAt(i);
        if (c >= 0x0DE6 && c <= 0x0DEF) {
            return String.valueOf(c - 0x0DE6);
        }
        String cons = SINHALA_CONS.get(c);
        if (cons != null) {
            if (i + 1 < s.length()) {
                char n = s.charAt(i + 1);
                if (n == 0x0DCA) return cons;
                String matra = SINHALA_MATRA.get(n);
                if (matra != null) return cons + matra;
            }
            return cons + "a";
        }
        String v = SINHALA_VOWEL.get(c);
        if (v != null) return v;
        if (SINHALA_MATRA.containsKey(c) || c == 0x0DCA) return "";
        if (c == 0x0D82) return "n";
        if (c == 0x0D83) return "h";
        return null;
    }

    private static final Map<Character, String> SINHALA_CONS = table(
            "කk ඛkh ගg ඝgh ඞng ඟng චch ඡch ජj ඣjh ඤny ඥny ටt ඨth "
            + "ඩd ඪdh ණn තt ථth දd ධdh නn පp ඵph බb භbh මm යy රr "
            + "ලl වw ශsh ෂsh සs හh ළl ෆf");
    private static final Map<Character, String> SINHALA_VOWEL = table(
            "අa ආaa ඇae ඈae ඉi ඊii උu ඌuu ඍri ඎri එe ඒe ඓai "
            + "ඔo ඕo ඖau");
    private static final Map<Character, String> SINHALA_MATRA = table(
            "ාaa ැae ෑae ිi ීii ුu ූuu ෘri ෙe ේe ෛai ොo ෝo ෞau");

    private static String myanmar(char c) {
        if (c >= 0x1040 && c <= 0x1049) {
            return String.valueOf(c - 0x1040);
        }
        String r = MYANMAR.get(c);
        return r;
    }

    private static final Map<Character, String> MYANMAR = table(
            "ကk ခkh ဂg ဃgh ငng စs ဆs ဇz ဈz ဉny ညny ဋt ဌth ဍd "
            + "ဎdh ဏn တt ထth ဒd ဓdh နn ပp ဖph ဗb ဘbh မm ယy ရr "
            + "လl ဝw \u101Eth ဟh ဠl အa "
            + "ာa ိi ီi ုu ူu ေe ဲe ဳo ဴo ဵo ံn ့' း' ္' ်'");

    private static String khmer(String s, int i) {
        char c = s.charAt(i);
        if (c >= 0x17E0 && c <= 0x17E9) {
            return String.valueOf(c - 0x17E0);
        }
        String cons = KHMER_CONS.get(c);
        if (cons != null) {
            if (i + 1 < s.length()) {
                String matra = KHMER_MATRA.get(s.charAt(i + 1));
                if (matra != null) return cons + matra;
                if (s.charAt(i + 1) == 0x17D2) return cons;
            }
            return cons + "a";
        }
        String v = KHMER_VOWEL.get(c);
        if (v != null) return v;
        if (KHMER_MATRA.containsKey(c) || c == 0x17D2
                || c == 0x17C9 || c == 0x17CA) return "";
        return null;
    }

    private static final Map<Character, String> KHMER_CONS = table(
            "កk ខkh គk ឃkh ងng ចch ឆch ជch ឈch ញny ដd ឋth ឌd "
            + "ឍdh ណn តt ថth ទt ធdh នn បb ផph ពp ភph មm យy រr "
            + "លl វv សs ហh ឡl អa");
    private static final Map<Character, String> KHMER_VOWEL = table(
            "ឥi ឦii ឧu ឨu ឩuu ឪau ឫri ឬri ឭli ឮli ឯe ឰai "
            + "ឱo ឲo ឳau");
    private static final Map<Character, String> KHMER_MATRA = table(
            "ាa ិi ីi ឹue ឺue ុu ូu ួua ើoe ឿue ៀia េe ែae "
            + "ៃai ោo ៅau ំm ះh ៈa");

    private static String tibetan(char c) {
        if (c >= 0x0F20 && c <= 0x0F29) {
            return String.valueOf(c - 0x0F20);
        }
        String r = TIBETAN.get(c);
        return r;
    }

    private static final Map<Character, String> TIBETAN = table(
            "ཀk ཁkh གg ངng ཅch ཆch ཇj ཉny ཏt ཐth དd ནn པp "
            + "ཕph བb མm ཙts ཚts ཛdz ཝw ཞzh ཟz འ' ཡy རr ལl "
            + "ཤsh སs ཧh ཨa ཱaa ིi ཱིii ུu ཱུuu ྲri ྀri ེe ཻe "
            + "ོo ཽo ྂn ྃn");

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
        if (off >= 0x66 && off <= 0x6F) {
            return String.valueOf(off - 0x66);
        }
        // Chillu Malayalam (offset 7A-7F blok Malayalam).
        if (base == 0x0D00 && off >= 0x7A && off <= 0x7F) {
            String[] chillu = {"nn", "n", "r", "l", "ll", "k"};
            return chillu[off - 0x7A];
        }
        String cons = INDIC_CONS.get(off);
        if (cons != null) {
            int j = i + 1;
            // Nukta mengubah konsonan dan tidak memutus
            // matra sesudahnya (A14).
            if (j < s.length() && s.charAt(j) - base == 0x3C
                    && s.charAt(j) >= base
                    && s.charAt(j) < base + 0x80) {
                String nukta = nuktaCons(off);
                if (nukta != null) cons = nukta;
                j++;
            }
            if (j < s.length()) {
                char n = s.charAt(j);
                int nOff = n - base;
                if (n >= base && n < base + 0x80) {
                    if (nOff == 0x4D) return cons;
                    String matra = INDIC_MATRA.get(nOff);
                    if (matra != null) return cons + matra;
                }
            }
            return cons + "a";
        }
        String vowel = INDIC_VOWEL.get(off);
        if (vowel != null) return vowel;
        if (INDIC_MATRA.containsKey(off) || off == 0x4D) return "";
        if (off == 0x02 || off == 0x01) return "n";
        if (off == 0x03) return "h";
        if (off == 0x3C || off == 0x3D) return "";
        return null;
    }

    private static String nuktaCons(int off) {
        switch (off) {
            case 0x15: return "q";
            case 0x16: return "kh";
            case 0x17: return "gh";
            case 0x1C: return "z";
            case 0x21: return "r";
            case 0x22: return "rh";
            case 0x2B: return "f";
            case 0x2F: return "y";
            default: return null;
        }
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
