package com.termux.app.tertap;

import com.termux.app.tertap.text.TurkishHyphenator;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public class TurkishHyphenatorTest {
    private void check(String marked) {
        String word = marked.replace("|", "");
        StringBuilder actual = new StringBuilder(word);
        int shift = 0;
        for (int cut : TurkishHyphenator.syllables(word)) actual.insert(cut + shift++, '|');
        assertEquals(marked, actual.toString());
    }

    @Test public void clusters() {
        check("türk|çe");
        check("il|ko|kul");
        check("ba|şöğ|ret|men");
        check("kar|şı|la|şa|bi|le|ce|ği|miz");
        check("tren");
        check("prog|ram");
        check("KONT|ROL");
    }

    @Test public void edges() {
        check("a|ra|ba");
        check("mü|da|fa|a");
        assertEquals(Arrays.asList(3), TurkishHyphenator.breaks("araba"));
        assertEquals(Arrays.asList(2, 4), TurkishHyphenator.breaks("müdafaa"));
        assertTrue(TurkishHyphenator.breaks("tren").isEmpty());
    }

    @Test public void suffix() {
        check("An|ka|ra'|dan");
        assertFalse(TurkishHyphenator.needsHyphen("Ankara'dan", 7));
        assertFalse(TurkishHyphenator.needsHyphen("1996’da", 5));
        assertTrue(TurkishHyphenator.needsHyphen("ilkokul", 2));
        assertFalse(TurkishHyphenator.breaks("İzmir’e").contains(6));
    }
}
