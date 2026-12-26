package com.termux.app.tertap;

import com.termux.app.tertap.text.TurkishHyphenator;
import com.termux.app.tertap.text.TurkishLineBreaker;
import com.termux.app.tertap.text.TurkishLineBreaker.Line;
import com.termux.app.tertap.text.TurkishLineBreaker.Run;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;

public class TurkishHyphenatorTest {
    private static TurkishHyphenator engine;
    private static TurkishLineBreaker breaker;

    @BeforeClass public static void readAsset() throws Exception {
        File file = new File("src/main/assets/hyph-tr.pat.txt");
        if (!file.exists()) file = new File("app", file.getPath());
        List<String> patterns = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        assertEquals(597, patterns.size());
        for (char letter : "çğıöşü".toCharArray()) assertTrue(patterns.toString().indexOf(letter) >= 0);
        try (InputStream in = new FileInputStream(file)) { engine = new TurkishHyphenator(in); }
        breaker = new TurkishLineBreaker(engine, (s, start, end) -> end - start);
    }

    private void check(String marked) {
        String word = marked.replace("|", "");
        StringBuilder actual = new StringBuilder(word);
        int shift = 0;
        for (int cut : engine.breaks(word)) actual.insert(cut + shift++, '|');
        assertEquals(marked, actual.toString());
    }

    @Test public void boundariesAndPriority() throws Exception {
        TurkishHyphenator sample = new TurkishHyphenator(new StringReader("b1c .ab2c ab3cd. .ab1cd."));
        assertEquals(Collections.singletonList(2), sample.breaks("abcd"));
        assertTrue(sample.breaks("abcde").isEmpty());
        assertEquals(Collections.singletonList(3), sample.breaks("xabcd"));
    }

    @Test public void clusters() {
        check("kar|şı|sın|da|ki");
        check("kır|ta|si|ye|nin");
        check("sı|kış|tır|dı|ğım");
        check("kar|şı|la|şa|bi|le|ce|ği|miz");
        check("ba|şöğ|ret|men");
        check("il|ko|kul");
        check("türk|çe");
        check("tren");
        check("prog|ram");
        check("kon|trol");
        check("KIR|TA|Sİ|YE|NİN");
        check("elek|trik");
    }

    @Test public void edges() {
        check("ara|ba");
        check("uçurt|ma");
        check("ağaç");
        check("mü|da|faa");
        check("\"kır|ta|si|ye|nin,");
        check("(ara|ba)…");
        check("‘ağaç’");
    }

    @Test public void suffix() {
        check("An|ka|ra'|dan");
        check("Ter|tap'a");
        check("İs|tan|bul’|dan");
        assertFalse(TurkishHyphenator.needsHyphen("1996’da", 5));
        assertFalse(engine.breaks("İzmir’e").contains(6));
    }

    private String first(String text, int width, boolean enabled) {
        Line line = breaker.wrap(text, width, 0, enabled).get(0);
        Run end = line.runs.get(line.runs.size() - 1);
        return text.substring(0, end.end) + (end.hyphen ? "-" : "");
    }

    @Test public void longestPrefixAndSeparators() {
        assertEquals("Bir kırta-", first("Bir kırtasiyenin", 10, true));
        assertEquals("Bir", first("Bir kırtasiyenin", 10, false));
        assertEquals("Bir", first("Bir kırtasiyenin", 7, true));
        assertEquals("İstanbul'", first("İstanbul'dan", 9, true));
        assertEquals("İstanbul’", first("İstanbul’dan", 9, true));
        assertEquals("siyah-", first("siyah-beyaz", 6, true));
        assertEquals("Bu elek-", first("Bu elektrik", 8, true));
        assertEquals("Bu", first("Bu ağaç", 6, true));
    }

    @Test public void justificationAndIndent() {
        List<Line> lines = breaker.wrap("bu ev çok iyi", 9, 2, false);
        Line line = lines.get(0);
        assertEquals(2, line.position(0, 9, 'J', false), 0);
        assertEquals(7, line.position(1, 9, 'J', false), 0);
        assertEquals(5, line.position(1, 9, 'L', false), 0);
        assertEquals(6, line.position(1, 9, 'C', false), 0);
        assertEquals(7, line.position(1, 9, 'R', false), 0);
        assertEquals(4, lines.get(1).position(1, 9, 'J', true), 0);
        assertEquals(0, breaker.wrap("abc def", 4, 0, false).get(0).position(0, 4, 'J', false), 0);
    }

    @Test(timeout = 5000) public void fallbackAlwaysAdvances() {
        char[] letters = new char[30000];
        Arrays.fill(letters, 'x');
        String word = new String(letters);
        for (boolean enabled : new boolean[]{true, false}) {
            int pos = 0;
            for (Line line : breaker.wrap(word, 7, 0, enabled)) {
                Run run = line.runs.get(0);
                assertEquals(pos, run.start);
                assertTrue(run.end > pos && run.end <= pos + 7);
                assertFalse(run.hyphen);
                pos = run.end;
            }
            assertEquals(word.length(), pos);
            assertEquals(2, breaker.wrap("🌍a", 0, 0, enabled).size());
        }
    }
}
