# Android Auto cho Car Home (bản thử nghiệm 0.1)

App này nhận Android Auto từ điện thoại và vẽ vào khung Android Auto 3 cỡ (Nhỏ / Vừa / Toàn màn hình) của
**Car Home** — màn hình chính cho đầu Android 1920×720 trên xe BAIC U5 Plus (mã Car Home: https://github.com/legiatien/car-home).

Dựa trên **Open Headunit 4.1.0-beta3** (https://github.com/andreknieriem/open-headunit, commit `3ca2b70`),
phát hành theo **GNU AGPL-3.0** như bản gốc — xem `LICENSE` và `COPYRIGHT_MICHAEL_REID_GPLv3AFFERO.txt`.
Toàn bộ công sức nhận Android Auto là của các tác giả Open Headunit / Headunit Revived.

## Phần đã sửa (nhánh `carhome`)

- `applicationId` = `vn.carhome.aa`, tên app "Android Auto", phiên bản 0.1 (versionCode 127).
- `carhome/CarHomeLinkService.kt` (mới): Car Home nối qua Messenger (quyền `vn.carhome.carplay.permission.LINK`,
  chỉ app cùng khoá ký), gửi Surface để vẽ hình Android Auto, đặt cỡ khung (inset theo 1920×720), chuyển chạm.
- `aap/AapService.kt`: khi Car Home đang giữ khung thì không mở màn chiếu toàn màn hình riêng.
- `AndroidManifest.xml`: khai báo dịch vụ trên; đổi tên quyền NAVIGATION_UPDATE để cài song song được với Open Headunit gốc.
- `app/build.gradle.kts`: không dựng C/C++; dùng các thư viện `.so` dựng sẵn lấy từ APK chính thức 4.1.0-beta3
  (`app/src/main/jniLibs/armeabi-v7a`, `x86`). Mã C/C++ của chúng vẫn ở `app/src/main/cpp` (không đổi).
- Tên app trong các tệp `strings.xml` đổi thành "Android Auto".

## Dựng

JDK 21 + Android SDK 36: `./gradlew assembleGithubRelease`. Kho không chứa khoá ký nào.

Tên Android Auto là nhãn hiệu của Google; app này không liên quan tới Google.
