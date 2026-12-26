# Privacy Policy — PixelEdge / गोपनीयता नीति — PixelEdge

*Last updated: December 24, 2026 / अंतिम अद्यतन: 24 दिसंबर 2026*

---

## English

### 1. Overview
PixelEdge is an offline-first photo editor. All photo editing, RAW decoding, lens correction, and AI-assisted image processing happen directly on your device. PixelEdge does not have user accounts, developer-operated servers, analytics trackers, crash-reporting SDKs, or advertising SDKs.

### 2. Data We Collect
**PixelEdge itself does not collect, upload, sell, or share any personal data or photos with the developer or third parties.**

Your photos, edits, recipes (`.pxe`), ratings, flags, albums, export history, custom presets, and imported lens profiles remain solely on your device unless you explicitly export or share a file using Android's system share sheet or file picker.

### 3. On-Device Processing & Bundled Components
All image processing runs locally on your phone or tablet:
- **Photo & RAW decoding:** Standard Android decoders, pure-Kotlin DNG/TIFF parsers, and (when built with native support) **LibRaw 0.22.3** (`libraw.so`).
- **Lens corrections:** Bundled offline **Lensfun** XML database plus any lens profile XML files you choose to import locally.
- **Bundled ML models:** **MediaPipe Selfie Segmenter** (subject masking) and, when included in the build, **NAFNet-GoPro-width32** (motion deblur) and **Real-ESRGAN General x4v3** (upscaling). All run locally on-device with no cloud inference.
- **Google ML Kit Face Detection (`16.1.7`):** Used locally on-device to detect face regions for portrait adjustments.

### 4. Android Permissions & Transitive Library Permissions
PixelEdge directly declares only the storage/media permissions needed to browse and edit your photo library:
- `READ_MEDIA_IMAGES` and `READ_MEDIA_VISUAL_USER_SELECTED` (Android 13+) / `READ_EXTERNAL_STORAGE` (Android 12 and below, `maxSdkVersion="32"`) — to display photos in the in-app gallery and load files you select.
- Editing, importing, and saving files also work via Android's **Photo Picker** and **Storage Access Framework (SAF)** where applicable.

**Important disclosure on transitive permissions merged by third-party dependencies:**
PixelEdge's own code makes **no** network requests, runs **no** background sync services, and does **not** download models at runtime. However, the following permissions are currently merged into the release manifest automatically by upstream Google libraries:
- `android.permission.INTERNET` — merged by `com.google.android.datatransport:transport-backend-cct:2.3.3` (transitive dependency of Google ML Kit Face Detection `16.1.7`). ML Kit's transport library can be configured by Google Play services/ML Kit for diagnostic telemetry subject to Google's ML Kit Terms of Service.
- `android.permission.ACCESS_NETWORK_STATE`, `android.permission.FOREGROUND_SERVICE`, `android.permission.FOREGROUND_SERVICE_DATA_SYNC`, `android.permission.WAKE_LOCK`, `android.permission.RECEIVE_BOOT_COMPLETED` — merged by `androidx.work:work-runtime:2.9.1`, `com.google.android.play:asset-delivery:2.3.0`, and `com.google.ai.edge.litert:litert-api:2.4.1`. PixelEdge does not schedule network jobs or run foreground data-sync services of its own.

*(If a future release removes those transitive permissions via manifest rules, this policy will be updated accordingly.)*

### 5. Local Storage & Backups
- **Local app storage:** Non-destructive project drafts, ratings, flags, albums, export history, settings, custom presets, and imported lens profiles are stored locally using **Room** and **DataStore**.
- **Cloud backups:** Disabled (`backup_rules.xml` and `data_extraction_rules.xml` exclude all app domains from Android cloud backup).
- **Device-to-device transfer:** Local wired/wireless Android device transfer is allowed for the app database (`database`) and DataStore preferences (`file/datastore`) when you move to a new device.
- **Exported files:** Saved only where you choose (e.g., Pictures/MediaStore or an SAF destination).

### 6. Data Retention & Deletion
Because PixelEdge stores everything locally on your device, you control your data at all times:
- Delete albums, drafts, presets, or imported lens profiles directly inside the app.
- Clear all app data via **Android Settings → Apps → PixelEdge → Storage → Clear storage**, or uninstall the app to remove all local app data.

### 7. Children's Privacy
PixelEdge does not knowingly collect personal information from children or any other users.

### 8. Changes to This Policy
If PixelEdge adds online features, removes or changes third-party libraries, or modifies its permission usage in a future version, this policy and the last-updated date will be updated before release.

### 9. Contact
For privacy questions or feedback, contact: **[Insert developer contact email]**

---

## हिंदी (Hindi)

### 1. परिचय
PixelEdge एक ऑफ़लाइन-फ़र्स्ट फ़ोटो एडिटर है। फ़ोटो एडिटिंग, RAW डिकोडिंग, लेंस करेक्शन और AI आधारित प्रोसेसिंग पूरी तरह आपके डिवाइस पर ही होती है। PixelEdge में कोई यूज़र अकाउंट, डेवलपर सर्वर, एनालिटिक्स ट्रैकर, क्रैश-रिपोर्टिंग SDK या विज्ञापन SDK नहीं है।

### 2. हम कौन-सा डेटा एकत्र करते हैं
**PixelEdge स्वयं डेवलपर या किसी तीसरे पक्ष के साथ आपका कोई भी व्यक्तिगत डेटा या फ़ोटो एकत्र, अपलोड, बेचता या साझा नहीं करता।**

आपकी फ़ोटो, एडिट्स, रेसिपी (`.pxe`), रेटिंग्स, फ़्लैग्स, एल्बम, एक्सपोर्ट हिस्ट्री, कस्टम प्रीसेट्स और इम्पोर्ट किए गए लेंस प्रोफ़ाइल केवल आपके डिवाइस पर रहते हैं, जब तक कि आप स्वयं Android के शेयर शीट या फ़ाइल पिकर के माध्यम से किसी फ़ाइल को एक्सपोर्ट या शेयर न करें।

### 3. डिवाइस पर प्रोसेसिंग और शामिल घटक
सभी इमेज प्रोसेसिंग आपके फ़ोन या टैबलेट पर स्थानीय रूप से होती है:
- **फ़ोटो और RAW डिकोडिंग:** Android के मानक डिकोडर, pure-Kotlin DNG/TIFF पार्सर, और (नेटिव सपोर्ट वाली बिल्ड में) **LibRaw 0.22.3** (`libraw.so`)।
- **लेंस करेक्शन:** ऐप में शामिल ऑफ़लाइन **Lensfun** XML डेटाबेस और आपके द्वारा स्थानीय रूप से इम्पोर्ट की गई XML लेंस प्रोफ़ाइल फ़ाइलें।
- **शामिल ML मॉडल:** **MediaPipe Selfie Segmenter** (सब्जेक्ट मास्किंग) और, बिल्ड में शामिल होने पर, **NAFNet-GoPro-width32** (मोशन डीब्लर) तथा **Real-ESRGAN General x4v3** (अपस्केलिंग)। सभी बिना किसी क्लाउड सर्वर के आपके डिवाइस पर ही चलते हैं।
- **Google ML Kit Face Detection (`16.1.7`):** पोर्ट्रेट एडजस्टमेंट के लिए चेहरे के क्षेत्र पहचानने हेतु आपके डिवाइस पर स्थानीय रूप से उपयोग किया जाता है।

### 4. Android अनुमतियाँ (Permissions) और थर्ड-पार्टी लाइब्रेरी अनुमतियाँ
PixelEdge सीधे केवल आपकी फ़ोटो लाइब्रेरी ब्राउज़ और एडिट करने के लिए आवश्यक अनुमतियाँ माँगता है:
- `READ_MEDIA_IMAGES` और `READ_MEDIA_VISUAL_USER_SELECTED` (Android 13+) / `READ_EXTERNAL_STORAGE` (Android 12 और उससे पहले, `maxSdkVersion="32"`) — ऐप गैलरी में फ़ोटो दिखाने और आपके द्वारा चुनी गई फ़ाइलों को खोलने के लिए।
- जहाँ लागू हो, वहाँ फ़ाइलें खोलने और सेव करने के लिए Android के **Photo Picker** और **Storage Access Framework (SAF)** का भी उपयोग किया जा सकता है।

**थर्ड-पार्टी लाइब्रेरी द्वारा जोड़ी गई अनुमतियों का स्पष्ट खुलासा:**
PixelEdge का अपना कोड **कोई** नेटवर्क रिक्वेस्ट नहीं करता, **कोई** बैकग्राउंड सिंक सर्विस नहीं चलाता, और रनटाइम पर कोई मॉडल डाउनलोड नहीं करता। हालाँकि, निम्नलिखित अनुमतियाँ वर्तमान में अपस्ट्रीम Google लाइब्रेरी द्वारा रिलीज़ मेनिफ़ेस्ट में स्वतः जुड़ जाती हैं:
- `android.permission.INTERNET` — `com.google.android.datatransport:transport-backend-cct:2.3.3` (Google ML Kit Face Detection `16.1.7` की ट्रांज़िटिव डिपेंडेंसी) द्वारा जोड़ी गई। ML Kit की ट्रांसपोर्ट लाइब्रेरी Google की ML Kit सेवा की शर्तों के अधीन डायग्नोस्टिक टेलीमेट्री भेजने में सक्षम हो सकती है।
- `android.permission.ACCESS_NETWORK_STATE`, `android.permission.FOREGROUND_SERVICE`, `android.permission.FOREGROUND_SERVICE_DATA_SYNC`, `android.permission.WAKE_LOCK`, `android.permission.RECEIVE_BOOT_COMPLETED` — `androidx.work:work-runtime:2.9.1`, `com.google.android.play:asset-delivery:2.3.0`, और `com.google.ai.edge.litert:litert-api:2.4.1` द्वारा जोड़ी गई। PixelEdge स्वयं कोई नेटवर्क जॉब या फ़ोरग्राउंड डेटा-सिंक सर्विस नहीं चलाता।

*(यदि भविष्य के किसी रिलीज़ में इन अनुमतियों को मेनिफ़ेस्ट नियमों द्वारा हटाया जाता है, तो यह नीति तदनुसार अपडेट की जाएगी।)*

### 5. स्थानीय स्टोरेज और बैकअप
- **ऐप का स्थानीय स्टोरेज:** नॉन-डिस्ट्रक्टिव प्रोजेक्ट ड्राफ़्ट, रेटिंग्स, फ़्लैग्स, एल्बम, एक्सपोर्ट हिस्ट्री, सेटिंग्स, कस्टम प्रीसेट्स और इम्पोर्ट किए गए लेंस प्रोफ़ाइल **Room** और **DataStore** के माध्यम से स्थानीय रूप से सेव रहते हैं।
- **क्लाउड बैकअप:** बंद है (`backup_rules.xml` और `data_extraction_rules.xml` सभी ऐप डोमेन को Android क्लाउड बैकअप से बाहर रखते हैं)।
- **डिवाइस-टू-डिवाइस ट्रांसफ़र:** नए डिवाइस पर जाते समय ऐप के डेटाबेस (`database`) और DataStore सेटिंग्स (`file/datastore`) का स्थानीय ट्रांसफ़र अनुमत है।
- **एक्सपोर्ट की गई फ़ाइलें:** केवल वहीं सेव होती हैं जहाँ आप चुनते हैं (जैसे Pictures/MediaStore या SAF फ़ोल्डर)।

### 6. डेटा रखना और हटाना
चूँकि PixelEdge सभी डेटा आपके डिवाइस पर ही रखता है, आपका डेटा हमेशा आपके नियंत्रण में रहता है:
- ऐप के भीतर से एल्बम, ड्राफ़्ट, प्रीसेट्स या इम्पोर्ट किए गए लेंस प्रोफ़ाइल हटाए जा सकते हैं।
- **Android Settings → Apps → PixelEdge → Storage → Clear storage** से सभी ऐप डेटा साफ़ करें, या ऐप अनइंस्टॉल करके पूरा स्थानीय डेटा हटा दें।

### 7. बच्चों की गोपनीयता
PixelEdge जानबूझकर बच्चों या किसी भी अन्य उपयोगकर्ता से व्यक्तिगत जानकारी एकत्र नहीं करता।

### 8. नीति में बदलाव
यदि भविष्य में PixelEdge ऑनलाइन फ़ीचर जोड़ता है, थर्ड-पार्टी लाइब्रेरी बदलता है, या अनुमतियों में बदलाव करता है, तो रिलीज़ से पहले इस नीति और अंतिम अद्यतन तिथि को अपडेट किया जाएगा।

### 9. संपर्क करें
गोपनीयता से जुड़े किसी भी प्रश्न या सुझाव के लिए संपर्क करें: **[Insert developer contact email]**
