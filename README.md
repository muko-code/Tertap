# Tertap

**Tertap** (`com.tertap.app`), [Termux](https://github.com/termux/termux-app) açık kaynak altyapısı üzerine kurulmuş, dikkat dağıtmayan, klavye odaklı bir Android roman ve öykü yazma uygulamasıdır.

## Neden Tertap?
Adı, **Termux**'un *ter* hecesiyle Türkçe **kitap** kelimesinin *tap* hecesinin birleşiminden gelir. Amaç, ağır ve karmaşık kelime işlemciler yerine terminal sadeliğinde, hızlı, metni kirletmeyen ve yalnızca yazmaya odaklanan bir kitap yazma alanı sunmaktır.

## Öne Çıkan Özellikler
- **Terminal estetiği:** Termux'un saf siyah zeminli, sade arayüz ve çekmece yapısı.
- **Kart tabanlı sayfalar:** İhtiyaca göre uzayan sayfalar, bölüm ve alt başlık desteği.
- **Türkçe tireleme motoru:** `hyph-tr` desenleri ve Knuth–Liang algoritmasıyla TDK kurallarına uygun satır sonu heceleme (ham metni bozmadan).
- **Komut Satırı (`~ $`):** Alt barı sağa kaydırarak açılan komut satırıyla hızlı gezinme, kayıt, renk ve biçimlendirme kontrolü.

## Lisans ve Açık Kaynak Bildirimi
Bu proje, **[termux/termux-app](https://github.com/termux/termux-app)** deposu temel alınarak geliştirilmiş açık kaynaklı bir türevdir.

- Ana uygulama, Termux ile uyumlu olarak **GNU General Public License v3.0 (GPLv3 only)** lisansı altında dağıtılmaktadır.
- `terminal-view` ve `terminal-emulator` modülleri **Apache 2.0** lisansına tabidir.
- `termux-shared` modülüne ilişkin istisnalar için `termux-shared/LICENSE.md` dosyasına bakabilirsiniz.

