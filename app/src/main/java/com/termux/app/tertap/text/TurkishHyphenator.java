package com.termux.app.tertap.text;

import java.util.ArrayList;
import java.util.List;

/** UTF-16 offsets in the original word. No layout characters enter the manuscript. */
public final class TurkishHyphenator {
    private TurkishHyphenator() {}

    private static boolean apostrophe(char c) {
        return c == '\'' || c == '’' || c == 'ʼ';
    }

    public static boolean needsHyphen(String word, int offset) {
        return !apostrophe(word.charAt(offset - 1));
    }

    public static List<Integer> syllables(String word) {
        List<Integer> cuts = new ArrayList<>();
        int previous = -1;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (apostrophe(c)) {
                if (i > 0 && i + 1 < word.length()) cuts.add(i + 1);
                previous = -1;
            } else if ("aeıioöuüâîûAEIİOÖUÜÂÎÛ".indexOf(c) >= 0) {
                // A vowel in hiatus stands alone. Otherwise only the final consonant
                // joins the next vowel, including across a compound boundary.
                if (previous >= 0) cuts.add(Math.max(previous + 1, i - 1));
                previous = i;
            }
        }
        return cuts;
    }

    public static List<Integer> breaks(String word) {
        List<Integer> result = new ArrayList<>();
        for (int cut : syllables(word)) {
            int left = cut - (needsHyphen(word, cut) ? 0 : 1);
            if (left >= 2 && word.length() - cut >= 2) result.add(cut);
        }
        return result;
    }
}
