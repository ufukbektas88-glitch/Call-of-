# Aile Filmi

Seçtiğin fotoğraf ve videoları tek bir aile filmine çeviren Android uygulaması. Her şey telefonda işlenir;
uygulamanın **internet izni yoktur**, hiçbir şey dışarı gönderilmez.

## Ne yapar
- Fotoğraflar sistemin fotoğraf seçicisinden (Google Fotoğraflar dahil) ya da bir klasörden (sayı sınırı yok) eklenir.
- Çekim tarihine (EXIF / video meta verisi) göre sıralar; yıl değişince ya da uzun boşluktan sonra yeni bölüm açar.
- Yakın kopyaları eler (daha netini tutar) ve bulanıkları ayıklar.
- Bölüm başlık kartları, hafif yakınlaştırma, kararma geçişi, isteğe bağlı müzik (videoların sesi korunur).
- 1080p ya da 4K (H.265) MP4 → `Movies/AileFilmi`; kapak → `Pictures/AileFilmi`;
  YouTube başlığı, açıklaması ve bölüm zaman çizelgesi → `Download/AileFilmi`.

## Sınırlar (dürüst liste)
- Kişiye/yüze/mekâna göre sınıflandırma **yok**; bölümler yalnızca tarihe göre.
- Geçişler kararmadır (çapraz geçiş değil). Bulanık/kopya eşikleri (`Config` içinde) gerçek arşivle ayarlanmadı.
- Müziği kullanıcı seçer (lisans sorumluluğu sende).
- Dışa aktarma sırasında uygulama açık ve ekran yanık kalmalı (arka plan servisi yok). Çok uzun filmler saatler sürer.
- Fotoğraf seçici tek seferde cihaza göre ~100 öğe verebilir; tekrar tekrar ekleyebilir ya da klasör seçebilirsin.

## Derleme
```
cd aile-filmi
./gradlew testDebugUnitTest assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
```
JDK 17+ ve Android SDK 34 gerekir. Debug anahtarıyla imzalıdır; kurmak için "bilinmeyen kaynaklar"a izin ver.
