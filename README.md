# Trình duyệt (nhẹ, giao diện tối, tối đa 2 tab) cho Android 7+ — bản 2.0

Dùng WebView có sẵn của hệ thống, không thư viện ngoài.

## Tính năng
- Tối đa 2 tab. Mở tab thứ 3 thì hỏi đóng tab nào.
- Tìm kiếm bằng Google từ thanh địa chỉ ở trên.
- Lịch sử (300 mục mới nhất), xem và xóa trong menu.
- Chặn quảng cáo theo tên miền (danh sách có sẵn + tự thêm tên miền), chặn popup tự bật.
- Giao diện app luôn tối. Nền web chỉnh Sáng/Tối trong menu (Tối dùng bộ lọc đảo màu,
  video toàn màn hình không bị đảo màu).
- Kéo trang xuống khi đang ở đầu trang để tải lại.
- Video toàn màn hình tự xoay ngang, giữ sáng màn hình.
- Userscript (kiểu Tampermonkey cơ bản): dán mã hoặc chọn file .js.
  Hỗ trợ @name, @match, @include, @exclude, GM_addStyle, GM_log,
  GM_getValue/GM_setValue/GM_deleteValue, GM_openInTab, unsafeWindow.
  Chưa hỗ trợ GM_xmlhttpRequest. Script chạy khi trang tải xong, chỉ ở khung chính.
- Chế độ Máy tính / Điện thoại, xóa cache và cookie.
- Có thể đặt làm trình duyệt mở link từ app khác.

## Mới ở bản 2.0
### Tự bỏ tab nền khi thiếu RAM
- App kiểm tra RAM mỗi 10 giây, khi mở tab mới, và khi hệ thống báo thiếu bộ nhớ (onTrimMemory).
- Thiếu RAM thì hủy WebView của tab nền, chỉ giữ địa chỉ và tiêu đề. Tab đó ghi "(ngủ)" trong danh sách tab,
  bấm vào thì tải lại trang.
- Bật/tắt trong menu: "Tự bỏ tab nền khi thiếu RAM". Muốn nhạy hơn thì tăng MEM_MARGIN trong MainActivity.java.
- Khi mở trình phát video, tab nền cũng được bỏ để dành RAM.

### Trình phát video
- Sau khi mở trang, nếu phát hiện video dài từ 5 phút trở lên thì hiện nút "▶ Mở trình phát" ở góc dưới phải.
- Bấm nút: mở toàn màn hình, xoay ngang, chỉ hiện video (không hiện trang web).
- Nút: phát/tạm dừng, lùi/tiến 10 giây, thanh tua, chọn tốc độ phát (0.5x đến 2x), nút xoay ngang/dọc, nút thoát.
- Chạm 1 lần: ẩn/hiện nút. Chạm đúp bên trái/phải: lùi/tiến 10 giây (chạm liên tiếp thì cộng dồn).
- Vuốt lên/xuống ở nửa phải màn hình: chỉnh âm lượng (không có chỉnh độ sáng).
- Nhấn giữ: tăng tốc 2x, thả ra về tốc độ cũ.
- Menu "Mở trình phát video": mở video mới nhất bắt được, kể cả video dưới 5 phút (dùng khi nút không tự hiện).
- Cách phát hiện: bắt các link .m3u8/.mp4/.webm... mà trang tải (kể cả trong iframe) rồi đo độ dài,
  đồng thời script trong trang báo thẻ video dài hơn 300 giây. Trình phát dùng MediaPlayer của hệ thống.

## Giới hạn
- Không phát được nội dung DRM (Netflix, Disney+...). Phim trên web thường (mp4, HLS) chạy bình thường.
- Chất lượng hiển thị phụ thuộc phiên bản Android System WebView trên máy.
- Trình phát chỉ phát được link mp4/webm và HLS (.m3u8) mà MediaPlayer của Android hỗ trợ. Video chạy bằng
  DASH (.mpd), HLS dạng fMP4 hoặc nguồn blob không có link mạng đi kèm thì không mở được trong trình phát.
- Video trong iframe khác tên miền: nút hiện khi bắt được link .m3u8/.mp4 và đo được độ dài. Trang có thể
  vẫn tự phát tiếng ở nền, nếu vậy hãy tạm dừng ở trang trước khi bấm nút.

## Build
Upload lên GitHub (nhớ có .github/workflows/build.yml), chạy workflow "Build APK",
tải file ở mục Artifacts.
