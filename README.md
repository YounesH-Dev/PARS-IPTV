# PARS IPTV (v1.1.0)

اپلیکیشن اندروید (اندروید ۱۲ به بالا) برای پخش زنده شبکه‌های فارسی، دقیقاً بر اساس فایل `IR_IPTV_final.m3u` بدون هیچ‌گونه تغییر یا دستکاری در شبکه‌ها، دسته‌بندی‌ها، لوگوها یا لینک‌های پخش.

## ویژگی‌ها
- سازگار با اندروید ۱۲ به بالا (`minSdk = 31`, `targetSdk = 35`)
- خواندن مستقیم فایل `app/src/main/assets/IR_IPTV_final.m3u` بدون تغییر
- موتور پخش حرفه‌ای **Media3 ExoPlayer** با پشتیبانی کامل از HLS (`.m3u8`)
- **تقویت واقعی و تمیز صدا (Audio Boost)** ویژه گوشی‌های با اسپیکر ضعیف با استفاده از `DynamicsProcessing` (افزایش گین تا `+15 dB` همراه با اکولایزر شفافیت گفتار، کمپرسور سه‌باندی و لیمیتر `-1 dB` برای جلوگیری از خش‌خش) با فالبک خودکار به `LoudnessEnhancer`
- **راهنمای برنامه‌ها (EPG)** برای ۴ شبکه خبری: ایران اینترنشنال، بی‌بی‌سی فارسی، صدای آمریکا و سیمای آزادی (با دریافت زنده از منابع موجود + امکان وارد کردن لینک XMLTV دلخواه در پنجره EPG)
- نمایش لوگوی شبکه‌ها با پشتیبانی از PNG، JPG و SVG
- فیلتر دسته‌بندی‌ها، جستجوی فوری، تمام‌صفحه افقی، تغییر نسبت تصویر و تصویر در تصویر (PiP)
- بیلد خودکار فایل APK از طریق **GitHub Actions**

## آپلود روی گیت‌هاب و دریافت فایل APK

```bash
git init
git add .
git commit -m "Update PARS IPTV v1.1.0: EPG + Clean Audio Boost"
git branch -M main
git remote add origin https://github.com/YounesH-Dev/PARS-IPTV.git
git push -u origin main
```

پس از Push، در گیت‌هاب وارد تب **Actions** شوید و از ورک‌فلو **Build PARS IPTV APK** فایل `PARS-IPTV-APK` را از بخش **Artifacts** دانلود کنید.
