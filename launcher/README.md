# CarDash – launcher cho màn hình Android ô tô

Màn hình chính kiểu bảng điều khiển xe, ưu tiên màn dọc: bản đồ nền tối có chấm vị trí và tốc độ GPS, thẻ "Hôm nay" (thời tiết, ngày, lịch âm), thẻ nhạc, thanh dock ghim 8 app và lưới toàn bộ ứng dụng. Dùng cá nhân, không phụ thuộc thư viện ngoài.

Bản đồ dùng ô ảnh OpenStreetMap, thời tiết dùng Open-Meteo; cả hai miễn phí, không cần khoá, cần có mạng.

## Lấy file APK
Link tải trực tiếp bản mới nhất: https://github.com/anhguapo-ui/Xom-minh/releases/download/cardash-latest/CarDash.apk

Mỗi lần đẩy code vào thư mục `launcher/`, GitHub Actions tự build và cập nhật file ở link trên. Mọi bản build ký cùng một khoá (`keystore/cardash.jks`) nên cài bản mới đè lên bản cũ được.

## Cách dùng
- **Bản đồ**: kéo để xem chỗ khác, nút +/− để phóng, chạm để mở Google Maps. Dòng chuyến đi (phút · km) chỉ tính khi CarDash đang hiện; nhấn giữ để đặt lại.
- **Nút Play (đỏ)**: mặc định mở thẳng app YouTube toàn màn hình. Kiểu "YouTube trong CarDash": video chiếm khung lớn, bản đồ thu vào chỗ thẻ thời tiết (thời tiết tạm ẩn); chạm bản đồ nhỏ hoặc Back để về. Nhấn giữ nút Play để chọn: YouTube ngay trong CarDash (mặc định), app video ngoài (LibreTube → NewPipe → SmartTube, chọn được) ở cửa sổ nổi (thử nghiệm, cần bật `settings put global enable_freeform_support 1` và `settings put global force_resizable_activities 1` qua ADB rồi khởi động lại), hoặc app đó toàn màn hình.
- **Bản đồ khi mất mạng**: những chỗ đã xem được lưu lâu dài trên máy (tối đa ~300 MB); chỗ chưa có thì vẽ lưới, luôn có vệt đường đã đi, mũi tên hướng xe, vòng la bàn B/Đ/N/T và dòng chữ "Mất mạng · hướng Đông Bắc 45°". Chạm bản đồ khi mất mạng mở Organic Maps (nếu đã cài và tải bản đồ Việt Nam) để chỉ đường không cần mạng.
- **Trợ lý giọng nói**: nút micro ở góc trên phải bản đồ (hoặc nút giọng nói trên vô lăng nếu máy cho chọn CarDash). Nói tiếng Việt để chỉ đường, mở app, tìm video YouTube, điều khiển nhạc, hỏi đáp. Cần dán khoá Gemini trong Cài đặt; chưa có khoá thì chỉ hiểu vài lệnh đơn giản. Nhấn giữ nút micro để gõ chữ thay cho nói.
- **Nút lưới ở đầu dock**: chuyển giữa trang tổng quan và lưới ứng dụng; nhấn giữ để mở Cài đặt.
- **Nhấn giữ một app trong lưới**: ghim vào dock, ẩn, xem thông tin, gỡ cài đặt.
- **Ô có dấu +**: chạm để chọn app; nhấn giữ ô đã có app để đổi hoặc bỏ.
- **Cài đặt**: chọn ảnh nền, màu nhấn, bản đồ xoay theo hướng xe hay giữ hướng Bắc, và chỉnh lề trên/dưới nếu thanh điều khiển của xe che mất nội dung.
- **Thẻ nhạc nhiều nguồn**: vuốt ngang (hoặc chạm dòng tên nguồn) để đổi: Nhạc trong máy (bộ nhớ, thẻ nhớ, USB; chạm tên bài để chọn bài, nhấn giữ nút phát để bật/tắt ngẫu nhiên) → Bluetooth (app nhạc BT của đầu xe; chọn tay trong Cài đặt nếu đoán sai) → YouTube Music → app khác nếu đang phát. Nguồn nào vừa bắt đầu phát thì thẻ tự chuyển sang. Muốn hiện tên bài của Bluetooth / YouTube Music thì cấp quyền truy cập thông báo.

## Build trên máy
Cần JDK 17 và Android SDK (platform 34): `./gradlew assembleRelease`, APK nằm ở `app/build/outputs/apk/release/`.
- **Chia đôi màn hình** (màn Android 8 độ: bấm nút đa nhiệm ở góc trên phải, giữ thanh của app kéo lên trên): CarDash ở nửa dưới tự đổi sang bố cục gọn (bản đồ bên trái, dòng giờ/thời tiết và thẻ nhạc bên phải). Nút Play, chạm bản đồ, ô Tìm kiếm mở app vào nửa trên; mặc định nút Play dùng kiểu chia đôi (nhấn giữ để đổi). Lệnh tự chia đôi là lệnh nội bộ của Android, máy không cho thì app mở toàn màn hình.
- **Navitel**: nếu đã cài thì là app chỉ đường mặc định (chạm bản đồ, Tìm kiếm, "chỉ đường tới…" bằng giọng nói). Đổi trong Cài đặt → "Chạm bản đồ mở".
