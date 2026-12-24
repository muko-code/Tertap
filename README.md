# Tertap

**Tertap** (`com.tertap.app`), [Termux](https://github.com/termux/termux-app) açık kaynak altyapısı üzerine kurulmuş, dikkat dağıtmayan, klavye odaklı bir Android roman ve öykü yazma uygulamasıdır.

## Neden Tertap ve Neden Termux?
Adı, **Termux**'un *ter* hecesiyle Türkçe **kitap** kelimesinin *tap* hecesinin birleşiminden gelir.

Ağır, karmaşık ve dikkat dağıtan kelime işlemciler yerine terminal sadeliğinde, hızlı, metni kirletmeyen ve yalnızca yazmaya odaklanan bir kitap yazma alanı oluşturmak istedim. Sıfırdan yeni bir arayüz omurgası kurmak yerine, Termux'un yıllardır kendini kanıtlamış sade arayüzünü ve açık kaynak mirasını temel almak en doğru yoldu.

## Geliştirme Süreci
Bu proje, açık kaynaklı Termux altyapısı üzerine **yapay zeka araçlarının desteğiyle** tasarlanıp geliştirilmiştir. Amaç; fikri ve tasarım yönünü belirleyip, yapay zeka yardımıyla hızlıca somut, çalışan ve herkesin kullanabileceği açık kaynaklı bir yazma aracına dönüştürmektir.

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
