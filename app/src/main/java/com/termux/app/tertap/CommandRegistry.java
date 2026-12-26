package com.termux.app.tertap;

import java.util.*;
import static com.termux.app.tertap.Book.*;

/** Centralized registry of all Tertap commands, aliases, normalization, and ~/rehber metadata. */
final class CommandRegistry {
    enum Category {
        BOOKS("Kitaplar"),
        PAGE_CHAPTER("Sayfa & Bölüm"),
        APPEARANCE("Görünüm"),
        FILE_SESSION("Dosya & Oturum"),
        SHORTCUTS("Kısayollar & İpuçları");

        final String title;
        Category(String title) { this.title = title; }
    }

    interface Action {
        void run(WriterActivity owner, String arg);
    }

    static final class GuideItem {
        final Category category;
        final String display;
        final String description;
        final String insertPrefix;
        final boolean tip;

        private GuideItem(Category category, String display, String description, String insertPrefix, boolean tip) {
            this.category = category;
            this.display = display;
            this.description = description;
            this.insertPrefix = insertPrefix;
            this.tip = tip;
        }

        static GuideItem command(Category category, String display, String description, String insertPrefix) {
            return new GuideItem(category, display, description, insertPrefix, false);
        }

        static GuideItem tip(String text) {
            return new GuideItem(Category.SHORTCUTS, text, "", null, true);
        }
    }

    private static final List<GuideItem> GUIDE_ITEMS = new ArrayList<>();
    private static final Map<String, Action> SINGLE_HANDLERS = new HashMap<>();
    private static final Map<String, Action> MULTI_HANDLERS = new HashMap<>();

    static {
        // 1) Kitaplar
        GUIDE_ITEMS.add(GuideItem.command(Category.BOOKS, "yeni <ad>", "Yeni kitap oluşturur", "yeni "));
        GUIDE_ITEMS.add(GuideItem.command(Category.BOOKS, "aç <ad>", "Ad veya sıra no ile kitap açar", "aç "));
        GUIDE_ITEMS.add(GuideItem.command(Category.BOOKS, "kitaplar", "Kitaplık çekmecesini açar", "kitaplar"));
        GUIDE_ITEMS.add(GuideItem.command(Category.BOOKS, "isim <yeni ad>", "Açık kitabın adını değiştirir", "isim "));
        GUIDE_ITEMS.add(GuideItem.command(Category.BOOKS, "yazar <ad>", "Açık kitabın yazarını değiştirir", "yazar "));

        // 2) Sayfa & Bölüm
        GUIDE_ITEMS.add(GuideItem.command(Category.PAGE_CHAPTER, "sayfa", "Sayfa seçici penceresini açar", "sayfa"));
        GUIDE_ITEMS.add(GuideItem.command(Category.PAGE_CHAPTER, "sayfa <no>", "Belirtilen sayfaya gider", "sayfa "));
        GUIDE_ITEMS.add(GuideItem.command(Category.PAGE_CHAPTER, "sayfa sil", "Geçerli sayfayı onay ile siler", "sayfa sil"));
        GUIDE_ITEMS.add(GuideItem.command(Category.PAGE_CHAPTER, "bölüm", "Yeni bölüm sayfası ekler", "bölüm"));
        GUIDE_ITEMS.add(GuideItem.command(Category.PAGE_CHAPTER, "bölüm <ad>", "Başlıklı yeni bölüm sayfası ekler", "bölüm "));

        // 3) Görünüm
        GUIDE_ITEMS.add(GuideItem.command(Category.APPEARANCE, "yazı kitap", "Kitap yazı tipine geçer", "yazı kitap"));
        GUIDE_ITEMS.add(GuideItem.command(Category.APPEARANCE, "yazı sade", "Sade terminal yazı tipine geçer", "yazı sade"));
        GUIDE_ITEMS.add(GuideItem.command(Category.APPEARANCE, "boyut <10-32>", "Yazı boyutunu 10–32 pt ayarlar", "boyut "));
        GUIDE_ITEMS.add(GuideItem.command(Category.APPEARANCE, "hizala yaslı | sol | orta | sağ", "Geçerli paragrafı hizalar", "hizala "));
        GUIDE_ITEMS.add(GuideItem.command(Category.APPEARANCE, "tireleme aç | kapat", "Satır sonu tirelemesini açar/kapatır", "tireleme "));
        GUIDE_ITEMS.add(GuideItem.command(Category.APPEARANCE, "esneklik aç | kapat", "Satır esnekliğini açar/kapatır", "esneklik "));

        // 4) Dosya & Oturum
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "kaydet", "Açık kitabı anında diske kaydeder", "kaydet"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "gönder tertap", "Kitabı .tertap biçiminde paylaşır", "gönder tertap"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "gönder txt", "Kitabı düz metin olarak paylaşır", "gönder txt"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "içe aktar", "Dosyadan kitap içe aktarır", "içe aktar"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "dışa aktar", "Açık kitabı dosya olarak dışa aktarır", "dışa aktar"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "bilgi", "Kitap istatistiklerini ve künyeyi gösterir", "bilgi"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "kılavuz", "Tertap tanıtım kitabını açar", "kılavuz"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "duraklat", "Kitabı kaydedip kitaplığa döner", "duraklat"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "bitir", "Kitabı tamamlandı olarak işaretler", "bitir"));
        GUIDE_ITEMS.add(GuideItem.command(Category.FILE_SESSION, "devam", "Tamamlanmış kitabı düzenlemeye açar", "devam"));

        // 5) Kısayollar & İpuçları
        GUIDE_ITEMS.add(GuideItem.tip("Alt çubuğu yatay kaydırarak Komut~$ ile tuş takımı arasında geçiş yap."));
        GUIDE_ITEMS.add(GuideItem.tip("İki parmakla yazıyı büyütüp küçültebilirsin."));
        GUIDE_ITEMS.add(GuideItem.tip("Türkçe karakter olmadan da (yardim, bolum, gonder) komut yazabilirsin."));

        // Handlers: Help / Guide sheet
        registerSingle(new String[]{"rehber", "yardim", "?"}, (owner, arg) -> owner.openGuideSheet());

        // Handlers: Kitaplar
        registerSingle(new String[]{"yeni"}, (owner, arg) -> owner.createBookCommand(arg));
        registerSingle(new String[]{"ac"}, (owner, arg) -> owner.openBookCommand(arg));
        registerSingle(new String[]{"kitaplar"}, (owner, arg) -> owner.openLibraryDrawer());
        registerSingle(new String[]{"isim", "ad"}, (owner, arg) -> {
            if (!owner.requireBook()) return;
            if (arg.isEmpty()) owner.note("Kitap adı gerekli");
            else if (owner.library.update(owner.book, arg, owner.book.author, false)) {
                owner.library.refresh();
                owner.status();
                owner.note("Ad değiştirildi");
            }
        });
        registerSingle(new String[]{"yazar"}, (owner, arg) -> {
            if (!owner.requireBook()) return;
            if (arg.isEmpty()) owner.note("Yazar adı gerekli");
            else if (owner.library.update(owner.book, owner.book.title, arg, false)) {
                owner.note("Yazar kaydedildi");
            }
        });

        // Handlers: Sayfa & Bölüm
        registerSingle(new String[]{"sayfa"}, (owner, arg) -> {
            if (!owner.requireBook()) return;
            if (arg.isEmpty()) owner.jump();
            else if (normalize(arg).equals("sil")) {
                if (!owner.isBookLocked()) owner.deleteCurrentPage();
            } else {
                owner.go(Integer.parseInt(arg) - 1);
            }
        });
        registerSingle(new String[]{"bolum"}, (owner, arg) -> {
            if (!owner.requireBook() || owner.isBookLocked()) return;
            owner.addPage(arg);
            owner.note("Bölüm eklendi");
        });

        // Handlers: Görünüm
        registerSingle(new String[]{"yazi"}, (owner, arg) -> {
            String opt = normalize(arg);
            if (opt.equals("kitap")) {
                owner.setBookFont(true);
                owner.note("Yazı tipi: kitap");
            } else if (opt.equals("sade") || opt.equals("terminal")) {
                owner.setBookFont(false);
                owner.note("Yazı tipi: sade");
            } else {
                owner.note("yazı kitap / sade / terminal");
            }
        });
        registerSingle(new String[]{"boyut", "punto"}, (owner, arg) -> {
            int n = Integer.parseInt(arg);
            if (n < 10 || n > 32) {
                owner.note("Boyut 10–32 olmalı");
                return;
            }
            owner.zoom(n, owner.hyphens);
            owner.note(n + "pt");
        });
        registerSingle(new String[]{"hizala"}, (owner, arg) -> {
            if (!owner.requireBook() || owner.isBookLocked()) return;
            String opt = normalize(arg);
            Align target;
            if (opt.equals("yasli") || opt.equals("ikiyana") || opt.equals("j")) target = Align.J;
            else if (opt.equals("sol") || opt.equals("sola") || opt.equals("l")) target = Align.L;
            else if (opt.equals("orta") || opt.equals("ortali") || opt.equals("c")) target = Align.C;
            else if (opt.equals("sag") || opt.equals("saga") || opt.equals("r")) target = Align.R;
            else {
                owner.note("hizala yaslı | sol | orta | sağ");
                return;
            }
            owner.alignCurrentParagraph(target);
        });
        registerSingle(new String[]{"tireleme"}, (owner, arg) -> {
            String opt = normalize(arg);
            if (!opt.equals("ac") && !opt.equals("kapat")) {
                owner.note("tireleme aç / kapat");
                return;
            }
            owner.zoom(owner.size, opt.equals("ac"));
            owner.note(owner.hyphens ? "Tireleme açık" : "Tireleme kapalı");
        });
        registerSingle(new String[]{"esneklik"}, (owner, arg) -> {
            String opt = normalize(arg);
            if (!opt.equals("ac") && !opt.equals("kapat")) {
                owner.note("esneklik aç / kapat");
                return;
            }
            owner.setFlexibility(opt.equals("ac"));
            owner.note(owner.flexibility ? "Esneklik açık" : "Esneklik kapalı");
        });

        // Handlers: Dosya & Oturum
        registerSingle(new String[]{"kaydet"}, (owner, arg) -> {
            if (!owner.requireBook()) return;
            if (owner.saves.save(owner.book)) owner.note("Kaydedildi");
        });
        registerSingle(new String[]{"gonder"}, (owner, arg) -> {
            if (!owner.requireBook()) return;
            String opt = normalize(arg);
            if (opt.isEmpty() || opt.equals("tertap")) {
                if (owner.saves.flush()) BookTransfer.shareTertap(owner, owner.book);
            } else if (opt.equals("txt") || opt.equals("metin")) {
                if (owner.saves.flush()) BookTransfer.shareTxt(owner, owner.book);
            } else {
                owner.note("gönder tertap / txt");
            }
        });
        registerMulti(new String[]{"ice aktar"}, (owner, arg) -> owner.startImportBook());
        registerMulti(new String[]{"disa aktar"}, (owner, arg) -> {
            if (!owner.requireBook()) return;
            boolean asTxt = normalize(arg).equals("txt");
            owner.startExportBook(asTxt);
        });
        registerSingle(new String[]{"bilgi"}, (owner, arg) -> {
            if (!owner.requireBook()) return;
            owner.showBookInfo();
        });
        registerSingle(new String[]{"kilavuz"}, (owner, arg) -> owner.openGuideBook());
        registerSingle(new String[]{"duraklat", "kapat"}, (owner, arg) -> {
            if (!owner.requireBook()) return;
            owner.pauseCurrentBook();
        });
        registerSingle(new String[]{"bitir"}, (owner, arg) -> {
            if (!owner.requireBook() || owner.isBookLocked()) return;
            owner.library.metadata(owner.book, true);
        });
        registerSingle(new String[]{"devam"}, (owner, arg) -> {
            if (owner.book == null) {
                Book completed = owner.library.latestCompleted();
                if (completed == null) owner.note("Tamamlanmış kitap yok");
                else owner.resume(completed);
            } else {
                owner.resume(owner.book);
            }
        });
    }

    private CommandRegistry() {}

    private static void registerSingle(String[] names, Action action) {
        for (String name : names) SINGLE_HANDLERS.put(normalize(name), action);
    }

    private static void registerMulti(String[] names, Action action) {
        for (String name : names) MULTI_HANDLERS.put(normalize(name), action);
    }

    static String normalize(String word) {
        if (word == null) return "";
        return word.toLowerCase(WriterActivity.TR)
            .replace('ı', 'i')
            .replace('ö', 'o')
            .replace('ü', 'u')
            .replace('ç', 'c')
            .replace('ğ', 'g')
            .replace('ş', 's');
    }

    static List<GuideItem> itemsFor(Category category) {
        List<GuideItem> result = new ArrayList<>();
        for (GuideItem item : GUIDE_ITEMS) {
            if (item.category == category) result.add(item);
        }
        return result;
    }

    static void execute(WriterActivity owner, String raw) {
        if (raw == null) return;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return;
        String[] parts = trimmed.split("\\s+", 3);
        try {
            if (parts.length >= 2) {
                String twoWord = normalize(parts[0]) + " " + normalize(parts[1]);
                Action multi = MULTI_HANDLERS.get(twoWord);
                if (multi != null) {
                    multi.run(owner, parts.length == 3 ? parts[2].trim() : "");
                    return;
                }
            }
            String[] singleParts = trimmed.split("\\s+", 2);
            String cmd = normalize(singleParts[0]);
            String arg = singleParts.length == 2 ? singleParts[1].trim() : "";
            Action single = SINGLE_HANDLERS.get(cmd);
            if (single != null) {
                single.run(owner, arg);
            } else {
                owner.note("Komutlar için rehber yazın");
            }
        } catch (NumberFormatException e) {
            owner.note("Geçerli bir sayı girin");
        }
    }
}
