<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="app/src/main/res/drawable-night/logo.png">
    <img src="app/src/main/res/drawable/logo.png" alt="Arkive logosu" width="160">
  </picture>
</p>

<h1 align="center">Arkive</h1>

<p align="center">Dosyalarınızı saklayan, özetleyen ve sorduğunuzda bulan Android bulut depolama uygulaması.</p>

Arkive'e belge, fotoğraf, video ve ses kaydı yükleyebilir, bunları uygulamadan çıkmadan açabilirsiniz. Yapay zeka
belgeleri ve ses kayıtlarını kısa bir paragrafta özetler; "köpek olan fotoğraflar" ya da "bu hafta yüklenenler" gibi
soruları asistan yanıtlar. Yapay zeka modelleri telefonda ve kendi sunucunuzda çalışır, dosyalar dışarıdaki bir yapay
zeka servisine gönderilmez.

Bu depo Android uygulamasıdır. Sunucu tarafı: **[Arkive-Backend](https://github.com/EmrAYD/Arkive-Backend)**

<!--
Ekran görüntüleri: resimleri docs/ekranlar klasörüne koyup bu bölümü yorumdan çıkarın.

## Ekran görüntüleri

| Ana sayfa | Yapay zeka özeti | Asistan |
|---|---|---|
| <img src="docs/ekranlar/ana-sayfa.png" width="220"> | <img src="docs/ekranlar/ozet.png" width="220"> | <img src="docs/ekranlar/asistan.png" width="220"> |
-->

## Özellikler

**Dosyalar**

- İç içe klasörler; klasörlere renk, emoji ve favori işareti
- Başka uygulamalardan "Paylaş > Arkive" ile yükleme
- Uygulama içinde ön izleme: PDF, Word, Excel, PowerPoint, OpenDocument, RTF, EPUB, resim, video, ses ve metin
  dosyaları; parolalı Office belgeleri de açılır
- Dosya adında ve belgenin içinde arama
- Saklama süresi ayarlanabilen çöp kutusu
- Sunucuya ulaşılamadığında telefondaki son listeyi gösterme

**Yapay zeka**

- Belgelerin tek paragraflık özeti: telefonda, sunucuda ya da dosyaya göre ikisinden uygun olanında
- Ses kayıtlarının yazıya çevrilip özetlenmesi (sunucuda)
- Özetlerin telefonda çalışan doğal bir Türkçe sesle okunması
- Dosyalar hakkında soru sorulabilen asistan; fotoğraf, PDF sayfası ve video karesi içinde ne olduğuna göre de arar

**Genel**

- E-posta ya da Google hesabıyla giriş
- Türkçe ve İngilizce arayüz; özet dili ayrıca seçilir
- Açık ve koyu tema

## Nasıl çalışır

```mermaid
flowchart LR
    App["Arkive uygulaması"] -->|"giriş"| FB["Firebase Authentication"]
    App -->|"klasörler, arama, özet, asistan"| API["Arkive-Backend"]
    App -->|"dosya yükleme ve indirme"| S3["Dosya deposu (RustFS)"]
    App --- L["Telefondaki modeller: Gemma 4 E2B, EMA Lightning"]
    API --- S["Sunucudaki modeller: Gemma 4 26B, Whisper, EmbeddingGemma 2"]
```

Özetin nerede çıkarılacağı Profil > Ayarlar'dan seçilir:

| Ayar | Ne olur |
|---|---|
| Yerel | Dosya telefondan çıkmadan özetlenir. En çok 10 MB ve 20 sayfa kadar metin |
| Bulut | Bütün özetler sunucudaki modelle çıkarılır |
| Yerel + Bulut | Küçük ve metin ağırlıklı dosyalar telefonda, büyük ya da görselli olanlar ve ses kayıtları sunucuda |

Telefondaki özet için en az 6 GB bellek ve 64 bit işlemci gerekir. Model (yaklaşık 2,5 GB) uygulamanın içinden bir kez
indirilir. Samsung Galaxy S23 FE'de 24 Türkçe belge ortalama 31 saniyede özetlendi.

## Kurulum

### Gereksinimler

- Android Studio'nun güncel sürümü (Android SDK 37)
- Android 7.0 (API 24) ya da üstü telefon veya emülatör
- Bir Firebase projesi
- Çalışan bir [Arkive-Backend](https://github.com/EmrAYD/Arkive-Backend)

### 1. Depoyu indirin

```powershell
git clone https://github.com/EmrAYD/Arkive.git
```

Klasörü Android Studio'da açın.

### 2. Firebase'i bağlayın

1. [Firebase konsolunda](https://console.firebase.google.com) `com.eayd.arkive` paket adıyla bir Android uygulaması
   ekleyin. Google ile giriş için imza parmak izini (SHA-1) de girin; `.\gradlew signingReport` bunu yazar.
2. Authentication bölümünde **E-posta/Şifre** ve **Google** ile girişi açın.
3. `google-services.json` dosyasını indirip `app/` klasörüne koyun.

### 3. Sunucu adresini yazın

Ana klasördeki `local.properties` dosyasına şu satırları ekleyin:

```properties
api.base.url=http://10.0.2.2:8000
google.web.client.id=WEB_ISTEMCI_KIMLIGI.apps.googleusercontent.com
```

- `10.0.2.2` emülatörden bilgisayara ulaşan adrestir. Gerçek telefonda bilgisayarın yerel IP adresini yazın, ör.
  `http://192.168.1.20:8000`.
- Web istemci kimliği Firebase'de Google ile giriş ayarının içindedir.

`google-services.json` ve `local.properties` depoya eklenmez, her geliştirici kendininkini oluşturur.

### 4. Çalıştırın

Android Studio'da **Run** düğmesine basın ya da:

```powershell
.\gradlew installDebug
```

> [!NOTE]
> Uygulama geliştirme kolaylığı için şifresiz HTTP bağlantısına izin verir. Yayımlamadan önce sunucu HTTPS'e
> taşınmalı ve bu izin kapatılmalıdır.

## Planlar

| | Ücretsiz | Plus |
|---|---|---|
| Toplam depolama | 100 MB | 20 GB |
| Dosya başına | 10 MB | 2 GB |
| Yapay zeka özeti | 3 dosya, yalnızca telefonda | Sınırsız, telefonda ve sunucuda |

Uygulama deneme sürümüdür: gerçek ödeme alınmaz, Plus'a geçiş ücretsiz denenir.

## Kullanılan teknolojiler

| Alan | Teknoloji |
|---|---|
| Dil ve arayüz | Kotlin, Jetpack Compose, Material 3 |
| Mimari | MVVM; ViewModel, StateFlow, Navigation Compose |
| Ağ | Retrofit, OkHttp |
| Giriş | Firebase Authentication, Credential Manager |
| Telefonda özet | LiteRT-LM ile Gemma 4 E2B |
| Seslendirme | ONNX Runtime ile EMA Lightning |
| PDF metni | PdfBox-Android |

Office, OpenDocument ve EPUB dosyalarının ön izlemesi hazır bir kütüphane kullanmaz; okuyucuları bu depoda yazılmıştır.

## Proje yapısı

```
app/src/main/
├── assets/ema/              Türkçe ses modeli
├── assets/fonts/            Ön izlemede kullanılan yazı tipleri
└── java/com/eayd/arkive/
    ├── ai/                  Özetleme, seslendirme, model indirme
    ├── assistant/           Asistanın soruları anlayan kuralları
    ├── data/                Sunucu bağlantısı, yükleme, indirme, ayarlar
    ├── doc/                 Belge okuyucuları ve sayfa çizimi
    ├── i18n/                Türkçe ve İngilizce metinler
    ├── navigation/          Ekranlar arası geçiş
    ├── screens/             Ekranlar
    ├── ui/                  Ortak bileşenler ve tema
    ├── utils/               Yardımcı işlevler
    └── viewmodel/           Ekranların durumu
```

## Testler

```powershell
.\gradlew testDebugUnitTest
```

Birim testleri bilgisayarda çalışır; telefon, sunucu ya da model gerekmez.

## Üçüncü taraf bileşenler

- **EMA Lightning** (Türkçe ses modeli), Apache License 2.0: [NOTICE.txt](app/src/main/assets/ema/NOTICE.txt)
- **Yazı tipleri** (Carlito, Caladea, Liberation): [OFL.txt](app/src/main/assets/fonts/OFL.txt)

## Proje hakkında

Arkive, Düzce Üniversitesi'nde BM401 dersi kapsamında hazırlanan bitirme projesidir.

- **Hazırlayanlar:** Mehmet Emre Aydoğdu, Eylül İpek Aydın
