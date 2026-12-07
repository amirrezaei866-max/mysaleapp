# پروژهٔ اسکنر (ScannerApp)

نسخهٔ اول: باز کردن دوربین، عکس‌گرفتن، ذخیرهٔ عکس در گالری.

## مشخصات ساخت

| مورد | مقدار |
|---|---|
| زبان | Kotlin |
| سیستم ساخت | Gradle (Kotlin DSL) |
| دوربین | CameraX 1.3.4 |
| ذخیره‌سازی | MediaStore |
| حداقل اندروید | 7.0 (API 24) |
| هدف | Android 14 (API 34) |
| خروجی | APK مستقل |

## ساختار پروژه

```
ScannerApp/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/scanner/app/MainActivity.kt
        └── res/
            ├── layout/activity_main.xml
            ├── drawable/capture_button_bg.xml
            ├── drawable/ic_launcher.xml
            └── values/strings.xml, themes.xml
```

## نکات مهم

1. **حداقل نسخه** در `app/build.gradle.kts` با `minSdk = 24` تعیین شده. برای تغییر، همین مقدار را عوض کنید.
2. **ذخیره در گالری**: روی اندروید 10+ عکس در `Pictures/Scanner` ذخیره می‌شود و نیازی به اجازهٔ حافظه نیست. روی اندروید 9 و پایین‌تر اجازهٔ `WRITE_EXTERNAL_STORAGE` درخواست می‌شود.
3. **گریدل رَپر**: فایل `gradle-wrapper.jar` باینری است و در این بسته نیست. Code on the Go خودش رَپر را می‌سازد؛ اگر لازم شد یک‌بار `gradle wrapper` را اجرا کنید یا پروژه را در Code on the Go باز کنید.
4. **توسعهٔ آینده**: کد طوری چیده شده که افزودن OCR، بارکد/QR (ML Kit) و Intent برای اشتراک‌گذاری با برنامه‌های دیگر ساده باشد — فقط به `MainActivity` یا یک Activity جدید اضافه می‌شود.

## ساخت APK — سه راه

نکتهٔ کلیدی: **APK باید با یک ابزار ساخت (Gradle + Android SDK) ساخته شود**، نه با Code on the Go به‌صورت اجباری. Code on the Go فقط یک محیط کدنویسی است؛ برنامهٔ نهایی هیچ وابستگی‌ای به آن ندارد. پس سه گزینه دارید:

### راه ۱ — روی گوشی با Code on the Go (یا Termux)
```bash
./gradlew assembleDebug
# خروجی: app/build/outputs/apk/debug/app-debug.apk
```

### راه ۲ — روی کامپیوتر (Windows / Linux / macOS)
پیش‌نیاز: JDK 17 + Android SDK (یا فقط Android Studio).
```bash
./gradlew assembleDebug
```
سپس `app-debug.apk` را به گوشی منتقل و نصب کنید.

### راه ۳ — بدون نصب هیچ چیز: GitHub Actions (رایگان)
فایل `.github/workflows/build.yml` از قبل آماده است. کافی است:
1. یک مخزن (repo) در GitHub بسازید و محتوای این پوشه را آپلود کنید.
2. به تب **Actions** بروید و workflow «Build APK» را اجرا کنید.
3. از بخش **Artifacts** فایل `ScannerApp-debug-apk` را دانلود کنید → همان APK نهایی است.

## نصب روی گوشی

1. APK را به گوشی منتقل کنید.
2. اگر پیام «نصب از منابع ناشناس» آمد، اجازه دهید.
3. نصب و اجرا — دوربین باز می‌شود و عکس در گالری (`Pictures/Scanner`) ذخیره می‌شود.

> برای نسخهٔ Release امضاشده (قابل انتشار در Play Store) باید کلید امضا بسازید؛ برای استفادهٔ شخصی همان `app-debug.apk` کافی و قابل نصب است.
