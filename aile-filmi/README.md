# Aile Filmi

Telefondaki fotoğraf ve videolardan, **seçim yapmana gerek kalmadan** tek bir aile filmi hazırlayan Android uygulaması.
Her şey telefonda işlenir. Uygulamanın **internet izni yoktur**; hiçbir şey dışarı gönderilmez.

## Nasıl çalışır
1. **Tara:** Galerideki tüm fotoğraf ve videolar (izinle) listelenir. Ekran görüntüleri, mesajlaşma ve indirilenler klasörleri varsayılan olarak dışarıda tutulur.
2. **Ele:** Bulanık, aşırı karanlık ya da parlak kareler ve kopyalar atılır. Ekran görüntüsü, fiş ve belge gibi görüntüler cihaz üstü ML Kit ile ayıklanır.
3. **Puanla ve seç:** Her fotoğraf netlik, pozlama, çözünürlük, yüz, gülümseme, göz açıklığı ve özel gün payına göre puanlanır.
   Seçim olaylara (zaman kümelerine) göre dengeli yapılır: büyük bir olay filmi doldurmaz, küçük olaylar atlanmaz.
   Otomatik hedef, uygun fotoğrafların %25'idir; **en az 100**, en çok 300.
4. **Kategorilere ayır:** Aile, çocuklar, kutlamalar, tatil/deniz, geziler, doğa, hayvanlar, yemek, spor, günlük.
5. **Yıllar:** Planda her yıl, fotoğraf sayısıyla birlikte listelenir. İstemediğin yılları çıkarabilirsin.
6. **Bölüm düzeni:**
   - Dönemlere göre
   - **Yıllara göre:** her yıl bir bölüm, büyük yıl kartıyla
   - Kategorilere göre
   - **Karışık:** yıllar harmanlanır, bölümler havaya göre kurulur; aynı yıl mümkünse art arda gelmez.

   5 anıdan küçük bölümler en yakın komşusuna katılır.
7. **Müzik:** Her bölümün havasına göre otomatik seçilir: neşeli, duygusal, huzurlu ya da nostaljik (eski dönemler nostaljik çalar).
   Müzikler `tools/make_music.py` ile üretilmiş özgün bestelerdir (48 kHz, -15 LUFS); telif sorunu yoktur. İstersen kendi müziğini seç ya da müziksiz yap.

## Video motoru (kendi motorumuz)
Media3 Transformer bazı cihazlarda kodlayıcıya uygunsuz ayar gönderiyordu (High profil, Seviye 6, en yüksek çalışma hızı) ve
`ERROR_CODE_ENCODING_FAILED` hatası alınıyordu. Film artık uygulamanın kendi motoruyla üretiliyor:

- **Kesmeler müziğin vuruşuna oturur** (`Timeline.kt`).
  - Çekim süreleri vuruş katlarıdır.
  - Geçişler kesmeye ortalanır.
  - Hava değişince yeni parça cümle başında, tam kesmede girer; iki parça çapraz geçişle bağlanır.
- **OpenGL geçişleri** (`Shaders.kt`): çapraz geçiş, yakınlaşarak geçiş (ışınsal bulanıklıkla), bulanık geçiş, hareket bulanıklıklı kayma,
  yumuşak çapraz silme, yüze odaklı iris açılışı, ışık sızması, siyaha kararma. Üç üslup var: Zarif, Dinamik ve Klasik.
  Aynı gösterişli geçiş art arda gelmez.
- **Sinematik görünüm:** hafif S eğrisi, sıcak ton, vinyet, film greni ve isteğe bağlı 2.39:1 sinema bantları.
- **Ken Burns:** yüze doğru yakınlaşma ya da uzaklaşma ve yatay kaydırma, sırayla.
- **Canlı yazılar:** Başlık, yıl kartı, tarih ve künye ayrı katmanlardır; yumuşak belirme, yükselme ve ölçeklenmeyle girer.
- **Videolar:** kare kare GL dokusuna çözülür; dikey videolar bulanık arka planla gösterilir.
  Video açılamazsa ondan alınmış bir kare gösterilir.
- **Ses mikseri** (`AudioMixer.kt`):
  - Videoların kendi sesi korunur; o sırada müzik otomatik olarak kısılır.
  - Rampalar tıkırtısızdır.
  - Ses bir sınırlayıcıdan geçer ve AAC 192 kbps olarak kodlanır.
- **Kodlayıcı yedekleri** (`VideoEncoder.kt`): Her yapılandırma önce kısa bir deneme kodlamasıyla sınanır. Sıra şöyledir:
  1. Donanım H.264 (varsayılan profil)
  2. Baseline/4.1
  3. H.265
  4. Yazılım H.264
  5. 720p

  4K istenip desteklenmezse 1080p'ye inilir. Kodlama sırasında hata olursa bir sonraki yapılandırmayla yeniden başlanır.
  Hiçbiri olmazsa eski basit moda (Media3, kodlayıcı varsayılanları) geçilir.
- **Hata raporu:** Hata olursa `Download/AileFilmi/aile-filmi-hata-*.txt` yazılır: denenen kodlayıcılar, cihaz bilgisi ve yığın izi.
  Uygulamadaki "Hata raporunu paylaş" düğmesiyle gönderilebilir.

## Çıktı
- 1080p ya da 4K MP4 → `Movies/AileFilmi`
- Kapak resmi → `Pictures/AileFilmi`
- YouTube başlığı, açıklaması ve bölüm zaman çizelgesi → `Download/AileFilmi`

İşlemler ön plan servisinde çalışır; ekran kapansa da sürer.

## Sınırlar (dürüst liste)
- **Yeni motor gerçek bir telefonda henüz çalıştırılmadı.**
  - Doğrulananlar:
    - zaman çizelgesi, vuruş hizası, müzik planı, yeniden örnekleme ve sınırlayıcı (birim testleri)
    - kare ve yazı tasarımı (gerçek Canvas)
    - gölgelendiricilerin derlenmesi (glslangValidator)
    - geçişlerin görüntüsü (aynı GLSL kodu tarayıcıda WebGL ile çizildi)
  - Doğrulanamayanlar: MediaCodec ve EGL'nin telefondaki davranışı, video çözme ve döndürme, ML Kit'in cihazdaki çıktıları.
- Yalnızca **telefonda bulunan** dosyalar taranır. Google Fotoğraflar'da yalnızca bulutta duran fotoğraflara erişilemez.
- Kategori ve etiket tespiti genel bir modelle yapılır; yanlış sınıflama olabilir.
- Müzikler sentezlenmiştir. Beğenmezsen "Kendi müziğim"i seç.
- HDR (10 bit) videolar ton eşlemesi yapılmadan çizilir; soluk görünebilir.

## Derleme
```
cd aile-filmi
./gradlew testDebugUnitTest assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
python3 tools/make_music.py                 # müzikleri yeniden üretir (numpy, scipy, ffmpeg)
AF_SAMPLES=/foto/klasoru ./gradlew testDebugUnitTest --tests '*RendererTest*'   # kareleri app/build/render-test/real'e yazar
AF_DEMO=/tmp/demo.json ./gradlew testDebugUnitTest --tests '*DemoExportTest*'   # örnek zaman çizelgesini dışa aktarır
```
JDK 17+ ve Android SDK 34 gerekir. APK debug anahtarıyla imzalıdır; kurmak için "bilinmeyen kaynaklar"a izin ver.
