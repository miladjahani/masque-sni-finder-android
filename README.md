# MASQUE SNI Finder — اپلیکیشن اندروید (Kotlin + Jetpack Compose)

اپلیکیشن اندرویدی تمام‌فارسی (راست‌به‌چپ با تم تاریک AMOLED نئون‌سبز) برای **پیدا کردن SNI و Endpoint واقعی تونل Cloudflare WARP MASQUE** با **تایید ترافیک لایه ۳ درون تونل** و **اتصال خودکار ضدقطعی (Auto-Failover)**.

## قابلیت‌های کلیدی
- **ثبت‌نام یک‌کلیکی اکانت WARP MASQUE** داخل اپ (تولید کلید ECDSA P-256 + X25519 و گواهی mTLS با BouncyCastle).
- **موتور واقعی ۳ مرحله‌ای HTTP/2 (TCP:443)** در کاتلین خالص:
  1. TLS 1.3 + SNI دلخواه + mTLS + تایید سخت‌گیرانه **SPKI SHA-256 Pin** (جلوگیری از مثبت کاذب MITM/DPI).
  2. درخواست واقعی HTTP/2 Extended CONNECT (`cf-connect-ip`).
  3. ارسال و دریافت واقعی بسته‌های **IPv4 ICMP Echo** و **UDP DNS** درون کپسول‌های RFC 9297.
- **پروب واقعی QUIC v1 Initial (UDP/443)** در کاتلین خالص (بسته رمزنگاری‌شده ۱۲۴۲ بایتی با DCID بیست‌بایتی و SNI دلخواه).
- **تونل زنده + سوییچ خودکار (`MasqueTunnelService`)**: اجرای هسته بومی `usque` (`libusque.so`) روی پروکسی محلی `127.0.0.1:1080`، پایش هر ۱۵ ثانیه روی `/cdn-cgi/trace` و تغییر خودکار SNI/Endpoint/پروتکل در صورت اختلال.
- **خروجی یک‌کلیکی JSON** آماده ایمپورت در **Husi / NekoBox / sing-box**.

## انتشار روی GitHub و دریافت خودکار APK
کافیست در **Termux** یا لینوکس این دو خط را بزنید تا مخزن ساخته شود و **GitHub Actions** فایل نصب **APK** (همراه با هسته‌های `arm64-v8a` و `armeabi-v7a` از `usque`) را خودکار بسازد:

```bash
unzip -o masque_sni_finder_android.zip && cd masque-sni-finder-android
bash publish_to_github.sh masque-sni-finder-android public
```

پس از ~۳ دقیقه، فایل **`MasqueSNIFinder-universal.apk`** در تب **Actions** و بخش **Releases** مخزن شما آماده دانلود و نصب روی گوشی است.
