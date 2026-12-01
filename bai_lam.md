# Bài làm CinemaBox – Database + Backend

Họ tên: Dinh Quang Huy
Mã sinh viên: HN-PTIT-006
Lớp:HN-K24-CNTT2

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/bookings/{id}
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

- Sử dụng khoá bi quan (`@Lock(LockModeType.PESSIMISTIC_WRITE)`) thông qua `ShowtimeRepository.findByIdForUpdate(showtimeId)` (`SELECT ... FOR UPDATE`) bên trong phương thức `@Transactional` của `BookingService.createBooking`, kết hợp ràng buộc cấp CSDL `CONSTRAINT ck_showtimes_available_seats CHECK (available_seats >= 0)` trong `schema.sql`.
- Lý do chọn: Khi nhiều request đặt vé vào cùng một suất chiếu, các giao dịch được tuần tự hoá theo từng hàng suất chiếu (khác suất chiếu vẫn chạy song song), tránh đọc nhầm số ghế cũ và tránh trường hợp request thanh toán lỗi giữ tạm ghế làm request hợp lệ khác bị trả nhầm `409 NOT_ENOUGH_SEATS`.
- Kiểm chứng: Chạy test đa luồng `BookingApiConcurrencyTest.dongThoiMotSuatChieu_khongBanVuotVaKhongTuChoiNham` (15 luồng đồng thời vào suất chiếu 8 ghế) và `dongThoiHaiSuatChieuLanThanhToanLoi_duLieuVaMaTraVeDung` (22 luồng trên 2 suất chiếu lẫn request vượt hạn mức 1.000.000đ); tất cả đều trả đúng mã HTTP và khớp công thức `ghế ban đầu = ghế còn lại + tổng vé CONFIRMED mới`.

### Cách bạn hoàn tác khi thanh toán lỗi

- `BookingService.createBooking` chạy trong một transaction `@Transactional`. Sau khi trừ `available_seats` trên entity `Showtime`, hệ thống gọi `PaymentGateway.charge(customerId, totalAmount)`.
- Khi cổng thanh toán từ chối và ném `PaymentFailedException` (một `RuntimeException`), Spring tự động rollback toàn bộ transaction: thay đổi `available_seats` không được commit và không có bản ghi `bookings` nào được lưu; sau đó `GlobalExceptionHandler` bắt `PaymentFailedException` và trả về HTTP `402 PAYMENT_FAILED` theo chuẩn `ApiError`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

Lớp `vn.rikkei.cinemabox.BookingApiConcurrencyTest` (`src/test/java/vn/rikkei/cinemabox/BookingApiConcurrencyTest.java`):
1. `datVeHopLe_standardVaGoldGiam15PhanTram`: kiểm tra `POST /api/bookings` trả `201`, trừ đúng `available_seats`, khách `GOLD` được giảm 15% làm tròn xuống, có `paymentRef`.
2. `datVe_duLieuSaiVaKhongTonTai`: kiểm tra `quantity` ngoài `[1..8]` trả `400 VALIDATION_FAILED`, `customerId` hoặc `showtimeId` không tồn tại trả `404 NOT_FOUND`.
3. `datVe_dungBangSoGheConLaiVaVuotSoGhe`: kiểm tra đặt vừa đủ số ghế còn lại thành công (`201`, còn 0 ghế) và đặt vượt số ghế trả `409 NOT_ENOUGH_SEATS`, dữ liệu không đổi.
4. `thanhToanBiTuChoi_hoanTacDuLieuVaTra402`: kiểm tra tổng tiền > 1.000.000đ bị từ chối trả `402 PAYMENT_FAILED`, ghế giữ nguyên và không có vé `CONFIRMED` mới.
5. `rangBuocCsdl_chanSoGheAm`: kiểm tra ràng buộc `ck_showtimes_available_seats` trong `schema.sql` chặn cập nhật `available_seats < 0`.
6. `huyVe_traLaiGheVaChanHuyLai`: kiểm tra `POST /api/bookings/{id}/cancel` chuyển trạng thái sang `CANCELLED`, trả lại ghế, huỷ lại trả `409 INVALID_STATE`, id không tồn tại trả `404 NOT_FOUND`.
7. `dongThoiMotSuatChieu_khongBanVuotVaKhongTuChoiNham`: 15 luồng đặt đồng thời vào 1 suất 8 ghế -> đúng 8 `201`, 7 `409`, tổng vé khớp số ghế.
8. `dongThoiHaiSuatChieuLanThanhToanLoi_duLieuVaMaTraVeDung`: 22 luồng đặt đồng thời vào 2 suất chiếu lẫn request lỗi thanh toán -> đúng số lượng `201`/`409`/`402` và dữ liệu nhất quán.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Thiết kế API đặt vé `POST /api/bookings`, huỷ vé `POST /api/bookings/{id}/cancel` và mã lỗi chuẩn theo đề | Gợi ý tạo `CreateBookingRequest`, `BookingResponse`, `NotEnoughSeatsException` (409 `NOT_ENOUGH_SEATS`), `InvalidStateException` (409 `INVALID_STATE`) và handler cho `PaymentFailedException` (402 `PAYMENT_FAILED`) | Giữ và kiểm tra đối chiếu từng tên trường JSON, công thức giảm 15% `(rawAmount * 85L) / 100L` làm tròn xuống |
| 2 | Cách xử lý đồng thời khi nhiều người đặt cùng lúc và hoàn tác khi `PaymentGateway.charge` lỗi | Gợi ý dùng `@Lock(LockModeType.PESSIMISTIC_WRITE)` trên `ShowtimeRepository` và `BookingRepository` trong `@Transactional`, thêm `CHECK (available_seats >= 0)` vào `schema.sql` | Giữ; chọn khoá bi quan thay vì trừ ghế lạc quan ngoài transaction để tránh request lỗi thanh toán giữ ghế tạm gây `409` nhầm cho request hợp lệ. Đã kiểm chứng bằng test đa luồng `BookingApiConcurrencyTest` |
| 3 | Viết test JUnit 5 cho tình huống lỗi thanh toán, ràng buộc CSDL và đặt vé đồng thời | Sinh lớp `BookingApiConcurrencyTest` dùng `TestRestTemplate` và `CountDownLatch`; lần chạy đầu kịch bản 2 suất chiếu chọn 10 ghế cho showtime 14 nên thứ tự luồng khiến 1 request 5 vé rơi vào `409` thay vì `402` | Sửa test `dongThoiHaiSuatChieuLanThanhToanLoi_duLieuVaMaTraVeDung` giữ `available_seats = 40` để mọi request lỗi thanh toán luôn đủ ghế khi kiểm tra và trả `402` ổn định; chạy `./gradlew test` xanh 10/10 test |
