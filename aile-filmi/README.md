# Aile Filmi

Telefondaki fotoğraf ve videolardan, **seçim yapmana gerek kalmadan** tek bir aile filmi hazırlayan Android uygulaması.
Her şey telefonda işlenir. Uygulamanın **internet izni yoktur**; hiçbir şey dışarı gönderilmez.

## v6 yenilikleri

- **Eski yıllar artık filmden düşmüyor.** Seçim yıl kotalarıyla yapılır: her yıl, fotoğraf sayısının 0,4. kuvveti oranında pay alır,
  kalite karşılaştırması yıl içinde yapılır. Eski telefonların düşük çözünürlüklü kareleri yeni yılların net kareleriyle yarışmaz.
  Videolar ve video kolajları da yıllara dengeli seçilir (önceden hepsi tek yıldan gelebiliyordu).
- **Arşiv raporu:** her yıl için kaç fotoğraf bulundu, kaçı klasör/çözünürlük/bulanıklık/benzerlik/kişi yüzünden elendi, kaçı filme girdi.
  "Bu yıl neden yok?" sorusuna açık cevap verir (ör. "2014: telefonda neredeyse hiç fotoğraf yok → büyük olasılıkla yalnızca bulutta").
  Kaydet/paylaş: İndirilenler/AileFilmi.
- **40 bin fotoğraflık arşivler:** ilk çözümleme yıllara serpiştirilmiş sırayla yapılır (önce her yıldan bir kısmı), kalan süre gösterilir;
  "Eldekilerle devam" ile çözümlenenlerle hemen plan yapılır, kalanlar sonraki taramada kaldığı yerden sürer.
- **Yüzlerce film türü:** sınırsız yıl özeti, her ay (40+ kare), "Geçmiş yıllarda bugün", kişi × yıl ("Elif · 2017 — 3 yaşında"),
  bebeklik, mevsim × yıl, yıl yıl video kolajları, "Her yıldan en güzel 12 an". 16 yıllık 40 bin karelik denemede 383 film türü çıktı.
  Film türü arama kutusu.
- **10 filtre** (Sıcak yaz, Serin, Pastel, Dramatik, Film eklendi), **6 yazı stili** (Klasik, Modern, Zarif, Neşeli, Minimal, Sinema),
  **film süresi** seçimi (1–30 dk ya da otomatik).
- **Yapay zekâ:** "✦ Sihirli film" tek dokunuşla en uygun film türünü seçer (tek kişi → onun hikâyesi; birden çok çocuk → "Çocuklarımız büyüyor";
  çok yıllı arşiv → "Yıl yıl ailemiz"), görünümü ayarlar, plan bitince filmi kendisi oluşturur.
  Bölüm kartlarına ML Kit sahne etiketlerinden alt yazı yazılır ("Deniz · Doğum günü · 42 anı").

## v5 yenilikleri

- **Eksik eski fotoğraflar:** WhatsApp/Telegram/Instagram klasörleri artık varsayılan olarak taranır; İndirilenler, Takeout, Restored, Bluetooth hiçbir zaman dışlanmaz. En küçük kenar sınırı 600 piksele indi.
- **Dosya adından tarih** (`Dates`): `IMG-20230514-WA0012.jpg`, `PXL_…`, `VID_…`, `WhatsApp Image 2023-05-14 at …`, epoch ms vb. EXIF'i silinmiş ve dosya tarihi "indirme günü" olan fotoğraflar doğru yıla yerleşir; eski önbellek kayıtları da yeniden çözümlenmeden düzeltilir.
- **İzin uyarısı:** Android 14'te "yalnızca seçilen fotoğraflar" izni verildiyse uyarı ve "izni yeniden iste / ayarları aç" düğmeleri. Plan ekranında yıl yıl tanı: bulunan / seçili kişili / filme giren; boş yıllar için uyarı.
- **Yüz tanıma:** yaşla bölünen grupların bağlanması (`People.link`): aynı karede birlikte görünen gruplar asla bağlanmaz (kardeşler), bir yıldan uzun boşlukta bağlanmaz; zaman sınırındaki yüzler yakınsa bağlanır. "Bu da Elif mi?" önerileri ve tek dokunuşla birleştirme. Küçük yüzler 100 pikselin altında yüksek çözünürlükten yeniden imzalanır.
- **Tasarım:** koyu, kartlı arayüz; yuvarlak yüzler, kapak resimli film türü kartları, biçim (16:9 / 9:16 Reels-Shorts / 1:1), 5 filtre (Doğal, Sinematik, Canlı, Nostaljik, Siyah-beyaz), sabit alt eylem çubuğu.

## Nasıl çalışır
1. **Tara ve çözümle:** Galerideki tüm fotoğraf ve videolar (izinle) ve fotoğraf seçicisiyle eklenen Google Fotoğraflar öğeleri taranır.
   Her dosya bir kez çözümlenir: netlik, kopya izi, ML Kit etiketleri, yüzler ve her yüzün **kimlik imzası**.
   Videolardan 3–8 örnek kare alınır. Sonuçlar kalıcı önbellektedir (`files/cozumleme.bin`); sonraki taramalarda yalnızca yeni dosyalar işlenir.
2. **Ele:** Bulanık, karanlık ya da parlak kareler, kopyalar, ekran görüntüleri ve belgeler atılır.
3. **Kişiler:** Yüzler kişilere gruplanır ve "Kişiler" bölümünde yüz resimleriyle listelenir.
   - Dokun: kişiyi filme kat ya da çıkar. Basılı tut: ad ve doğum tarihi ver ya da "yabancı — gizle".
   - Aynı çocuğun bebeklik ve sonraki yüzleri ayrı gruplandıysa ikisine **aynı adı ver**; tek kişi olarak birleşir.
   - İlk açılışta aile tahmin edilir: birçok farklı günde tekrar tekrar görünen yüzler seçili gelir.
   - **Filme yalnızca seçili kişilerin olduğu kareler girer.** Büyük yabancı yüzlerin çoğunlukta olduğu kareler elenir; arka plandaki küçük yüzler sayılmaz.
     Ailenin olduğu günlerden birkaç kişisiz "ortam" karesi (pasta, manzara) az sayıda katılabilir (ayarlardan kapatılabilir).
4. **Film türü:** Arşive ve seçili kişilere göre ~50 film türü üretilir. Malzemesi yetmeyen tür listelenmez.
   - Genel: dönem dönem, yıl yıl, karışık, konu konu, en güzel 100 an, 1 dakikalık özet, hızlı klip, uzun sinematik versiyon, son 12 ay, ilk yıllarımız, geçmiş yıllarda bu ay, gülümseyen yüzler.
   - Her adlı kişi için:
     - "Elif'in hikâyesi": doğumdan bugüne, yaş yaş bölümler ("İlk günler", "İlk 3 ay", "2 yaşında"…)
     - ilk yılı ay ay
     - doğum günleri (her yaş günü bir bölüm)
     - yıl yıl, gülüşleri, son bir yılı, 1 dakikalık klip, video kolajı
   - Birlikte: hep birlikte, çocuklarımız büyüyor (yaşlarıyla), her ikili için "Elif ve Zeynep".
   - Özel günler: doğum günleri ve kutlamalar, Ramazan ve Kurban bayramları (Hicri takvimle), yılbaşı, okul ve 23 Nisan, Anneler/Babalar Günü, düğünler.
   - Mevsimler ve yerler: yaz tatilleri, deniz ve havuz, kar ve kış, bahar, sonbahar, doğa ve geziler, hayvan dostlar, oyun ve spor, sofralar.
   - Yıl özetleri: her yıl için "2023 yılımız".
   - **Video kolajları:** videolardan **5–6 saniyelik en güzel anlar** (seçili kişilerin göründüğü, yüzün büyük, gülümsediği, net örnek kareye göre).
     Tüm aile için en çok 100 video, kişi başına, kahkahalar, son 12 ay, 1 dakikalık. Müzik baskındır; videoların sesi arkada kalır.
5. **Seç:** Her kare netlik, pozlama, yüz, gülümseme ve seçili kişi sayısına göre puanlanır.
   Seçim olaylara göre dengelidir: büyük bir olay filmi doldurmaz.
6. **Yıllar:** İstemediğin yılları çıkarabilirsin.
7. **Müzik:** Her bölümün havasına göre otomatik seçilir: neşeli, duygusal, huzurlu ya da nostaljik.
   Müzikler `tools/make_music.py` ile üretilmiş özgün bestelerdir (48 kHz, -15 LUFS); telif sorunu yoktur. İstersen kendi müziğini seç ya da müziksiz yap.

## Yüz tanıma modeli
- Model: dlib'in yüz tanıma ResNet'i. Ağırlıklar `@vladmandic/face-api` paketinden alındı (MIT; dlib modeli CC0).
- `tools/facenet/convert.py` ağı TensorFlow'da yeniden kurar ve TFLite'a çevirir (`assets/models/facenet.tflite`, float16, 11 MB). Ağda 271 milyon çarpma-toplama vardır.
- Doğrulama:
  - Çıktı, face-api.js'nin tarayıcıdaki çıktısıyla aynıdır (en büyük fark 0.00001; float16 sürümde 0.0002).
  - Hizalama: ML Kit'in 5 noktasından (gözler, burun tabanı, ağız köşeleri) dlib'in 150×150 çipine benzerlik dönüşümü kullanılır (`Align.kt`, `FaceNet.chip`).
  - Gruplama, 22 kişinin 88 gerçek yüz imzasıyla test edilir (küçültülmüş, aynalanmış, karartılmış kopyalar).
    Kesinlik ve duyarlılık %100'dür. Testin "farklı" saydığı iki yüzü algoritma birleştirdi; gözle bakınca aynı kadın oldukları görüldü.

## Google Fotoğraflar
- Telefona yedeklenmiş ya da indirilmiş öğeler galeridedir ve otomatik taranır.
- Yalnızca bulutta duranlar için "Google Fotoğraflar'dan / buluttan ekle" düğmesi Android'in fotoğraf seçicisini açar. Bulut hesabı seçicide görünür.
  Seçilenler kalıcı olarak eklenir; düğme tekrar tekrar kullanılabilir.
- Google, Mart 2025'ten beri üçüncü taraf uygulamaların tüm Google Fotoğraflar kitaplığını kendiliğinden okumasına izin vermiyor. Bu yüzden tam otomatik bulut taraması mümkün değil.
  Tüm bulut arşivi için: Google Fotoğraflar'da seçip "İndir" ya da Google Takeout ile indirip telefona aç. İnen her şey otomatik taranır.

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
  - Doğrulanamayanlar: MediaCodec ve EGL'nin telefondaki davranışı, video çözme ve döndürme, ML Kit'in cihazdaki çıktıları, TFLite'ın cihazdaki çalışması.
- Yüz tanıma:
  - Gerçek bir aile arşivinde denenmedi.
  - Bebek yüzleri ve çok küçük, yandan ya da bulanık yüzler zor tanınır. Aynı çocuk yaşlara göre birden çok gruba ayrılabilir; aynı ad verilince birleşir.
  - Kardeşler birbirine çok benziyorsa karışabilir.
- İlk çözümleme büyük arşivde uzun sürer (binlerce fotoğrafta onlarca dakika). Sonuçlar saklanır.
- Bulutta duran Google Fotoğraflar öğeleri yalnızca seçiciyle elle eklenebilir (Google'ın kısıtı).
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
