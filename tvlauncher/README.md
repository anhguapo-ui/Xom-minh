# TV Gọn – launcher tối giản cho tivi Android

Màn hình chính chỉ có vài ô ứng dụng thật to (mặc định YouTube và TV360), đồng hồ, ngày dương và âm lịch, ảnh nền gia đình chuyển dần. Dùng remote; không cần mạng.

- **Ô Karaoke**: mở SmartTube (hoặc YouTube) ở trang tìm "karaoke". Tự thêm lên màn hình chính khi tivi có SmartTube/YouTube; bật tắt trong menu phụ huynh.
- **Menu phụ huynh**: bấm nút ▲ (LÊN) 3 lần liền → chọn ứng dụng trên màn hình chính, ảnh nền gia đình, tất cả ứng dụng, cài đặt tivi.
- **Gửi ảnh từ điện thoại qua WiFi**: menu phụ huynh → Ảnh nền gia đình → Gửi ảnh từ điện thoại. Tivi hiện một địa chỉ (ví dụ `192.168.1.25:8080/4821`); mở địa chỉ đó trên trình duyệt điện thoại cùng WiFi, bấm Chọn ảnh. Máy chủ nhận ảnh chỉ chạy khi hộp thoại đang mở.
- **Ảnh nền gia đình từ USB**: chép ảnh vào thư mục `AnhNen` trên USB, cắm vào tivi, vào menu phụ huynh → Ảnh nền gia đình → Lấy ảnh. Ảnh được chép vào bộ nhớ riêng của app trên tivi (không lên mạng, không nằm trong repo); rút USB ra được.

- **Tự mở khi bật tivi**, và chế độ **Giữ màn hình chính** (dịch vụ trợ năng): khi màn hình chính cũ của tivi hiện lên thì tự mở TV Gọn. Bật bằng ADB:
  `settings put secure enabled_accessibility_services app.tvgon/app.tvgon.HomeGuardService` rồi `settings put secure accessibility_enabled 1`.

## Tải APK
https://github.com/anhguapo-ui/Xom-minh/releases/download/tvgon-latest/TvGon.apk
