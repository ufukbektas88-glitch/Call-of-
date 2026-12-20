# Aile Filmi

Telefondaki fotoğraf ve videolardan, **seçim yapmana gerek kalmadan** tek bir aile filmi hazırlayan Android uygulaması.
Her şey telefonda işlenir; uygulamanın **internet izni yoktur**, hiçbir şey dışarı gönderilmez.

## Nasıl çalışır
1. **Tara:** Galerideki tüm fotoğraf/videolar (izinle) listelenir. Ekran görüntüleri, mesajlaşma ve indirilen klasörleri varsayılan olarak dışarıda tutulur.
2. **Ele:** Bulanık, aşırı karanlık/parlak ve kopya kareler atılır; ekran görüntüsü/fiş/belge gibi görüntüler cihaz üstü ML Kit ile ayıklanır.
3. **Puanla ve seç:** Netlik, pozlama, çözünürlük, yüz, gülümseme, göz açıklığı ve özel gün payı puanlanır. Olaylara (zaman kümeleri) göre dengeli seçilir:
   büyük bir olay filmi doldurmaz, küçük olaylar atlanmaz. Otomatik hedef: uygun fotoğrafların %25'i, **en az 100**, en çok 300.
4. **Kategorilere ayır:** Aile, çocuklar, kutlamalar, tatil/deniz, geziler, doğa, hayvanlar, yemek, spor, günlük. Kategoriler ayarlardan açılıp kapatılır.
5. **Bölümlere böl:** Zamana göre (yıl/dönem) ya da kategoriye göre.
6. **Müzik:** Bölümün havasına göre otomatik (neşeli, duygusal, huzurlu, nostaljik; eski dönemler nostaljik). Müzikler `tools/make_music.py` ile üretilmiş özgün besteler, telif sorunu yoktur.
   İstersen kendi müziğini seç ya da müziksiz yap.
7. **Kur:** Dikey/kare fotoğraflar bulanık arka plana sığdırılır, yatay fotoğraflar yüze odaklı doldurulur; olay başında tarih yazısı, bölüm kartları, kapak.
8. **Çıktı:** 1080p ya da 4K (H.265) MP4 → `Movies/AileFilmi`; kapak → `Pictures/AileFilmi`; YouTube başlığı/açıklaması/bölüm zaman çizelgesi → `Download/AileFilmi`.

İşlemler ön plan servisinde çalışır; ekran kapansa da sürer.

## Sınırlar (dürüst liste)
- **Gerçek bir telefonda ya da emülatörde çalıştırılmadı.** Doğrulananlar: mantık (birim testler), kare tasarımı (masaüstünde gerçek Canvas ile),
  derleme. Doğrulanamayanlar: Media3 Transformer ile dışa aktarma, ML Kit'in cihazdaki çıktıları, izin akışı, 4K desteği. İlk denemeyi küçük bir arşivle yap.
- Yalnızca **telefonda bulunan** dosyalar taranır. Google Fotoğraflar'da yalnızca bulutta duran (telefondan silinmiş) fotoğraflara erişilemez.
- Kategori/etiket tespiti ML Kit'in genel modeliyle yapılır; yanlış sınıflama olabilir. Bulanıklık/kopya eşikleri (`Config`) gerçek arşivlerle ayarlanmadı.
- Müzikler sentezlenmiş; orkestra kaydı kalitesinde değildir. Beğenmezsen "Kendi müziğim"i seç.
- Yüz *tanıma* (kimin kim olduğu) yok; yalnızca yüz sayısı/gülümseme/göz açıklığı kullanılır.
- Geçişler kararmadır (çapraz geçiş değil).
- Android 14'te "yalnızca seçtiğim fotoğraflar" izni verilirse yalnızca onlar taranır.

## Derleme
```
cd aile-filmi
./gradlew testDebugUnitTest assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
python3 tools/make_music.py                 # müzikleri yeniden üretir (numpy, scipy, ffmpeg)
AF_SAMPLES=/foto/klasoru ./gradlew testDebugUnitTest --tests '*RendererTest*'   # kareleri app/build/render-test/real'e yazar
```
JDK 17+ ve Android SDK 34 gerekir. Debug anahtarıyla imzalıdır; kurmak için "bilinmeyen kaynaklar"a izin ver.
