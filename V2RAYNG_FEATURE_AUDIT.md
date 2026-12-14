# تطبیق امکانات v2rayNG 2.4.6 با GasRelay VPN

این سند بر اساس سورس مرجع ارسالی کاربر، به‌ویژه `MainDrawer.kt` و `SettingsActivity.kt` تهیه شده است. هدف، ثبت دقیق قابلیت‌های منتقل‌شده و مرزهای سازگاری Xray است؛ گزینهٔ غیرفعال یا توضیحی به‌عنوان قابلیت فعال محسوب نمی‌شود.

## منوی همبرگری — ۱۰ مقصد مرجع

| مقصد در v2rayNG | پیاده‌سازی GasRelay | وضعیت |
|---|---|---|
| Subscriptions | افزودن، ویرایش، حذف، به‌روزرسانی تکی/گروهی، User-Agent و زمان‌بندی خودکار با WorkManager | فعال |
| Per-app proxy | انتخاب برنامه‌ها در دو حالت allow-list و bypass-list و اعمال با `VpnService.Builder` | فعال |
| Routing | مستقیم‌کردن LAN، قوانین سفارشی دامنه/IP، GeoSite و GeoIP | فعال؛ وابسته به فایل Geo برای قواعد Geo |
| User assets | دانلود، واردکردن از دستگاه و حذف `geoip.dat` و `geosite.dat` | فعال |
| Settings | هشت گروه تنظیمات مطابق دسته‌بندی مرجع | ترکیبی؛ قابلیت‌های قابل‌پشتیبانی فعال، موارد فاقد معادل Xray غیرفعال/اطلاع‌رسانی |
| Promotion | اشتراک‌گذاری معرفی برنامه | فعال |
| Logcat | مشاهده، تازه‌سازی و پاک‌کردن خروجی ذخیره‌شدهٔ فرایند Xray | فعال؛ لاگ‌های Android Logcat عمومی نیست |
| Check update | بررسی آخرین GitHub Release برای مخزن واردشده | فعال برای بررسی؛ دانلود و نصب خودکار APK انجام نمی‌شود |
| Backup/restore | خروجی و بازیابی پروفایل‌ها، گروه‌ها، اشتراک‌ها و تنظیمات GasRelay | فعال؛ فقط قالب پشتیبان GasRelay |
| About | معرفی موتور، پل TUN و توضیح مجوزها | فعال |

## تنظیمات — ۸ گروه مرجع

| گروه SettingsActivity مرجع | گزینه‌های منتقل‌شده/قابل‌استفاده | محدودیت یا تفاوت |
|---|---|---|
| UI | نمایش تأخیر، تأیید حذف، دو ستونه، نمایش گروه‌ها | رنگ پویا، تغییر زبان و حالت روشن/تیره در این نسخه غیرفعال‌اند؛ شاخص نمایش، latency است نه نرخ لحظه‌ای ترافیک |
| VPN | IPv6، ترجیح IPv6، Bypass LAN، آدرس رابط، MTU | FakeDNS، DNS محلی مستقل و append HTTP proxy در این معماری پیاده‌سازی نشده‌اند |
| Core | DNS سرور/داخلی، host mapping، log level، domain strategy، sniffing و routeOnly، SOCKS port/auth/UDP/sharing | گزینه‌های parallel/stale/region DNS و Hysteria port hopping معادل مستقیم در این نسخه ندارند |
| Mux | فعال‌سازی، concurrency، XUDP concurrency و سیاست QUIC | به outboundهای غیرخام که از مدل GasRelay ساخته می‌شوند اعمال می‌شود؛ پروفایل raw ارسالی تنظیمات خودش را حفظ می‌کند |
| Fragment | گروه و توضیح سازگاری | Fragment در این نسخه به Xray متصل نیست و گزینه‌ها غیرفعال‌اند |
| Observatory | نمونه‌برداری دوره‌ای TCP و انتخاب پروفایل با کمترین latency اخیر | این پیاده‌سازی معادل HTTP health probe، Least Load یا Observatory داخلیِ کامل v2rayNG نیست |
| Advanced | اتصال خودکار پس از بوت، تنظیمات VPN سیستم، حذف ناموفق‌ها و مرتب‌سازی پس از تست گروهی | URL-based proxied delay test، concurrency واقعی تست و API نمایش IP خروجی منتقل نشده‌اند |
| Mode | حالت Android `VpnService` | Root mode و LAN root sharing پیاده‌سازی نشده‌اند |

## مدیریت پروفایل

- ورود لینک از کلیپ‌بورد، ورودی دستی و فایل متنی/JSON.
- ورود Xray JSON: outboundهای سازگار استخراج می‌شوند؛ سیاست کامل inbound/routing فایل اصلی عیناً جایگزین پیکربندی GasRelay نمی‌شود.
- ورود QR از تصویر انتخاب‌شده از دستگاه؛ اسکن زنده با دوربین موجود نیست.
- تغییر نام، ویرایش JSON پیکربندی Xray، کپی لینک اصلی، حذف، انتخاب و جابه‌جایی گروه.
- تست گروهی latency از طریق TCP connect به endpoint؛ این سنجه تست سرعت دانلود یا health check از داخل تونل نیست.
- پشتیبانی parser برای VLESS، VMess، Trojan، Shadowsocks، SOCKS و HTTP، و outboundهای خام Xray از همین خانواده‌ها به‌علاوه WireGuard در صورت پشتیبانی باینری Xray انتخاب‌شده.

## خارج از دامنه یا هنوز پیاده‌سازی‌نشده

- Hysteria2 و TUIC: توسط موتور انتخاب‌شدهٔ Xray این پروژه پشتیبانی نمی‌شوند و نباید به‌عنوان پروفایل قابل‌اتصال پذیرفته شوند.
- اسکن زنده QR با دوربین، سنجش سرعت واقعی، تأخیر URL از داخل پروکسی، HTTP Least-Load، Fragment، FakeDNS، Root Mode، نصب خودکار به‌روزرسانی APK و ترجمه/پوسته‌های چندگانه.
- واردکردن تنظیمات کامل یک فایل Xray به‌عنوان جایگزین کل پیکربندی برنامه؛ فقط outboundهای پشتیبانی‌شده وارد می‌شوند.

## مبنای بررسی

- سورس محلی ارسالی: `v2rayNG-2.4.6/V2rayNG/app/src/main/java/com/v2ray/ang/ui/mobile/main/component/MainDrawer.kt`
- سورس محلی ارسالی: `v2rayNG-2.4.6/V2rayNG/app/src/main/java/com/v2ray/ang/ui/mobile/SettingsActivity.kt`
- پیاده‌سازی GasRelay در `app/src/main/java/com/hosein/gasvpn/` و `app/src/main/java/hev/htproxy/`.
