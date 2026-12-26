package com.termux.app.tertap;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Single data source for the `Komut~$` line: parser (head + alias resolution), exact usage
 * strings, live suggestion strip and the `~/rehber` directory all read from this class,
 * so a new command only has to be declared here (+ one `case` in `WriterActivity.command`).
 *
 * Pure Java (no Android dependency) so it can be unit-tested directly.
 */
final class TertapCommandRegistry {
    private TertapCommandRegistry() {}

    /** `~/rehber` categories in display order. */
    enum Category {
        KITAPLAR("KİTAPLAR"),
        SAYFA_BOLUM("SAYFA & BÖLÜM"),
        GORUNUM("GÖRÜNÜM"),
        DOSYA_OTURUM("DOSYA & OTURUM"),
        KISAYOLLAR("KISAYOLLAR");

        final String label;
        Category(String label) { this.label = label; }
    }

    /** One line of the `~/rehber` directory (also a suggestion-strip candidate). */
    static final class Entry {
        final Category category;
        final String display;
        final String description;
        /** Text placed into `Komut~$`; a trailing space means "takes a parameter". */
        final String fill;
        final boolean suggestable;

        Entry(Category category, String display, String description, String fill, boolean suggestable) {
            this.category = category;
            this.display = display;
            this.description = description;
            this.fill = fill;
            this.suggestable = suggestable;
        }

        boolean parameterized() { return fill.endsWith(" "); }
    }

    /** Result of [parse]: canonical folded head (aliases resolved) and the raw argument text. */
    static final class Parsed {
        final String typed;
        final String head;
        final String arg;

        Parsed(String typed, String head, String arg) {
            this.typed = typed;
            this.head = head;
            this.arg = arg;
        }
    }

    // --------------------------------------------------------------- normalization

    /** Locale-independent Turkish lower-casing; always length-preserving (safe for index math). */
    static String lowerTr(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == 'I') sb.append('ı');
            else if (c == 'İ') sb.append('i');
            else sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    /** Length-preserving ASCII fold of an already lower-cased string (ı→i, ö→o, ü→u, ç→c, ş→s, ğ→g…). */
    static String foldChars(String lower) {
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            switch (c) {
                case 'ı': case 'î': sb.append('i'); break;
                case 'ö': sb.append('o'); break;
                case 'ü': case 'û': sb.append('u'); break;
                case 'ç': sb.append('c'); break;
                case 'ş': sb.append('s'); break;
                case 'ğ': sb.append('g'); break;
                case 'â': sb.append('a'); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    /** NFC + Turkish lower + ASCII fold: `Bölüm`, `BOLUM`, `bölüm` → `bolum`; `IŞIK`/`ışık`/`isik` → `isik`. */
    static String fold(String text) {
        if (text == null) return "";
        return foldChars(lowerTr(Normalizer.normalize(text, Normalizer.Form.NFC)));
    }

    // --------------------------------------------------------------- command table

    private static final Map<String, String> ALIASES = new HashMap<>();
    private static final Set<String> HEADS = new HashSet<>(Arrays.asList(
        "rehber", "yardim", "kilavuz", "yeni", "ac", "kitaplar", "sil", "boyut", "punto", "yazi", "font",
        "tireleme", "esneklik", "noktalama", "ice", "disa", "kaydet", "kapat", "duraklat", "bitir", "devam", "git",
        "sayfa", "sonraki", "onceki", "bolum", "bul", "degistir", "hizala", "isim", "ad", "yazar",
        "gonder", "paylas", "bilgi", "istatistik"));
    private static final Map<String, String> USAGE = new HashMap<>();

    static {
        ALIASES.put("k", "kaydet");
        ALIASES.put("s", "sayfa");
        ALIASES.put("b", "bolum");
        ALIASES.put("?", "rehber");

        USAGE.put("yeni", "yeni <ad>");
        USAGE.put("ac", "aç <ad>");
        USAGE.put("sil", "sil <kitap>");
        USAGE.put("boyut", "boyut <10-32>");
        USAGE.put("punto", "boyut <10-32>");
        USAGE.put("yazi", "yazı kitap/sade");
        USAGE.put("font", "yazı kitap/sade");
        USAGE.put("tireleme", "tireleme aç/kapat");
        USAGE.put("esneklik", "esneklik aç/kapat");
        USAGE.put("noktalama", "noktalama aç/kapat");
        USAGE.put("ice", "içe aktar");
        USAGE.put("disa", "dışa aktar [pdf/png [no]]");
        USAGE.put("git", "git <sayfa no>");
        USAGE.put("sayfa", "sayfa <no>/yeni/sil");
        USAGE.put("bolum", "bölüm <ad>/yeni <ad>");
        USAGE.put("bul", "bul <metin>");
        USAGE.put("degistir", "değiştir <eski> > <yeni>");
        USAGE.put("hizala", "hizala yaslı/sol/orta/sağ");
        USAGE.put("isim", "isim <yeni ad>");
        USAGE.put("ad", "isim <yeni ad>");
        USAGE.put("yazar", "yazar <ad>");
        USAGE.put("gonder", "gönder tertap/txt/pdf/png [no]");
        USAGE.put("paylas", "gönder tertap/txt/pdf/png [no]");
    }

    static boolean isKnownHead(String head) { return HEADS.contains(head); }

    /** Exact syntax for [head] (`isim <yeni ad>`), or null when the command takes no parameters. */
    static String usage(String head) { return USAGE.get(head); }

    /** Message shown for missing / invalid parameters, e.g. `kullanım: isim <yeni ad>`. */
    static String usageMessage(String head) {
        String u = USAGE.get(head);
        return u == null ? "kullanım: rehber" : "kullanım: " + u;
    }

    /** Splits a (quote-stripped) command line into head + argument, resolving exact-token aliases. */
    static Parsed parse(String clean) {
        String[] parts = clean.trim().split("\\s+", 2);
        String typed = parts[0];
        String head = fold(typed);
        String alias = ALIASES.get(head);
        if (alias != null) head = alias;
        return new Parsed(typed, head, parts.length == 2 ? parts[1].trim() : "");
    }

    // --------------------------------------------------------------- directory

    private static final List<Entry> ENTRIES;
    private static final List<String> TIPS = Collections.unmodifiableList(Arrays.asList(
        "Alt çubuğu yatay kaydırarak Komut~$ ile tuş takımı arasında geç.",
        "İki parmakla yazıyı büyütüp küçültebilirsin.",
        "Türkçe karakter olmadan da (yardim, bolum, gonder) komut yazabilirsin."));

    static {
        List<Entry> list = new ArrayList<>();
        Category c = Category.KITAPLAR;
        list.add(new Entry(c, "yeni <ad>", "Yeni kitap oluştur ve aç", "yeni ", true));
        list.add(new Entry(c, "aç <ad>", "Kayıtlı kitabı aç", "aç ", true));
        list.add(new Entry(c, "kitaplar", "Kitap listesi", "kitaplar", true));
        list.add(new Entry(c, "sil <kitap>", "Kitabı sil (iki adımlı onay)", "sil ", true));
        list.add(new Entry(c, "isim <yeni ad>", "Açık kitabın adını değiştir", "isim ", true));
        list.add(new Entry(c, "yazar <ad>", "Yazar adını belirle", "yazar ", true));

        c = Category.SAYFA_BOLUM;
        list.add(new Entry(c, "sayfa", "Sayfa listesi", "sayfa", true));
        list.add(new Entry(c, "sayfa <no>", "Sayfaya git", "sayfa ", true));
        list.add(new Entry(c, "sayfa yeni", "Yeni sayfa ekle ve git", "sayfa yeni", true));
        list.add(new Entry(c, "sayfa sil", "Bu sayfayı sil", "sayfa sil", true));
        list.add(new Entry(c, "sonraki", "Sonraki sayfa", "sonraki", true));
        list.add(new Entry(c, "önceki", "Önceki sayfa", "önceki", true));
        list.add(new Entry(c, "bölüm", "Bölüm listesi", "bölüm", true));
        list.add(new Entry(c, "bölüm <ad>", "Bölüme atla", "bölüm ", true));
        list.add(new Entry(c, "bölüm yeni <ad>", "Bu sayfaya # başlık ekle", "bölüm yeni ", true));
        list.add(new Entry(c, "bul <metin>", "Kitapta ara · tekrar bul: sonraki", "bul ", true));
        list.add(new Entry(c, "değiştir <eski> > <yeni>", "Tümünü değiştir", "değiştir ", true));

        c = Category.GORUNUM;
        list.add(new Entry(c, "yazı kitap", "Kitap yazı tipi (Roboto Serif)", "yazı kitap", true));
        list.add(new Entry(c, "yazı sade", "Sade terminal yazı tipi", "yazı sade", true));
        list.add(new Entry(c, "boyut <10-32>", "Yazı boyutu (ör. boyut 16)", "boyut ", true));
        list.add(new Entry(c, "hizala yaslı/sol/orta/sağ", "Paragraf hizalaması", "hizala ", true));
        list.add(new Entry(c, "tireleme aç/kapat", "Türkçe tireleme", "tireleme ", true));
        list.add(new Entry(c, "esneklik aç/kapat", "Harf esnekliği", "esneklik ", true));
        list.add(new Entry(c, "noktalama aç/kapat", "Otomatik Türkçe noktalama", "noktalama ", true));

        c = Category.DOSYA_OTURUM;
        list.add(new Entry(c, "kaydet", "Hemen kaydet", "kaydet", true));
        list.add(new Entry(c, "gönder tertap", "Paylaş (.tertap)", "gönder tertap", true));
        list.add(new Entry(c, "gönder txt", "Paylaş (düz metin .txt)", "gönder txt", true));
        list.add(new Entry(c, "gönder pdf", "Kitabı A5 PDF paylaş", "gönder pdf", true));
        list.add(new Entry(c, "gönder png [no]", "300 DPI A5 sayfa PNG paylaş", "gönder png", true));
        list.add(new Entry(c, "içe aktar", "Dosyadan .tertap kitabı al", "içe aktar", true));
        list.add(new Entry(c, "dışa aktar", "Kitabı cihaza .tertap olarak kaydet", "dışa aktar", true));
        list.add(new Entry(c, "dışa aktar pdf", "Kitabı A5 PDF kaydet", "dışa aktar pdf", true));
        list.add(new Entry(c, "dışa aktar png [no]", "300 DPI A5 sayfa PNG kaydet", "dışa aktar png", true));
        list.add(new Entry(c, "bilgi", "Kelime, sayfa ve kitap bilgisi", "bilgi", true));
        list.add(new Entry(c, "kılavuz", "Tanıtım kitabını aç", "kılavuz", true));
        list.add(new Entry(c, "duraklat", "Oturumu duraklat, masaya dön", "duraklat", true));
        list.add(new Entry(c, "bitir", "Kitabı tamamlandı işaretle", "bitir", true));
        list.add(new Entry(c, "devam", "Tamamlanan kitabı düzenlemeye aç", "devam", true));
        list.add(new Entry(c, "rehber", "Bu dizini aç (yardım)", "rehber", true));

        c = Category.KISAYOLLAR;
        list.add(new Entry(c, "k", "kaydet", "k", false));
        list.add(new Entry(c, "s <no>", "sayfa <no>", "s ", false));
        list.add(new Entry(c, "b <ad>", "bölüm <ad>", "b ", false));
        list.add(new Entry(c, "?", "rehber", "?", false));
        ENTRIES = Collections.unmodifiableList(list);
    }

    static List<Entry> entries() { return ENTRIES; }

    static List<String> tips() { return TIPS; }

    /** Categories that actually contain entries, in display order. */
    static List<Category> categories() { return Arrays.asList(Category.values()); }

    static List<Entry> entriesOf(Category category) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : ENTRIES) if (e.category == category) out.add(e);
        return out;
    }

    /** True when [filter] (already typed in the rehber filter row) matches [entry] (TR/ASCII-folded substring). */
    static boolean matchesFilter(Entry entry, String filter) {
        String q = fold(filter).trim();
        if (q.isEmpty()) return true;
        return fold(entry.display + " " + entry.description).contains(q);
    }

    // --------------------------------------------------------------- suggestions

    /**
     * Live suggestions for the text typed so far: folded prefix matches first, then substring
     * matches, at most [max]; entries that already equal the typed text are skipped.
     */
    static List<Entry> suggest(String input, int max) {
        List<Entry> out = new ArrayList<>();
        if (input == null) return out;
        String q = fold(input).replaceAll("\\s+", " ");
        int lead = 0;
        while (lead < q.length() && q.charAt(lead) == ' ') lead++;
        q = q.substring(lead);
        if (q.isEmpty()) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (int pass = 0; pass < 2 && out.size() < max; pass++) {
            for (Entry e : ENTRIES) {
                if (!e.suggestable || out.size() >= max) continue;
                String key = fold(e.display);
                boolean hit = pass == 0 ? key.startsWith(q) : (!key.startsWith(q) && key.contains(q));
                if (!hit || fold(e.fill).equals(q) || !seen.add(e.display)) continue;
                out.add(e);
            }
        }
        return out;
    }
}
