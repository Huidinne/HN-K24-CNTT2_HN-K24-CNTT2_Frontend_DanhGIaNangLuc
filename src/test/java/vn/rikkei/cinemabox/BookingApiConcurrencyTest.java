package vn.rikkei.cinemabox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.rikkei.cinemabox.booking.BookingResponse;
import vn.rikkei.cinemabox.common.ApiError;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingApiConcurrencyTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void restoreDatabaseState() {
        jdbcTemplate.update("DELETE FROM bookings WHERE id > 15");
        jdbcTemplate.update("UPDATE bookings SET status = 'CONFIRMED' WHERE id = 1");
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 35 WHERE id = 1");
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 20 WHERE id = 6");
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 8 WHERE id = 7");
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 100 WHERE id = 9");
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 0 WHERE id = 10");
        jdbcTemplate.update("UPDATE showtimes SET available_seats = 40 WHERE id = 14");
    }

    @Test
    void datVeHopLe_standardVaGoldGiam15PhanTram() {
        // STANDARD: showtime 9 giá 80.000, quantity 2 -> 160.000
        ResponseEntity<BookingResponse> standardResp = postBooking(2L, 9L, 2);
        assertEquals(HttpStatus.CREATED, standardResp.getStatusCode());
        BookingResponse standardBody = standardResp.getBody();
        assertNotNull(standardBody);
        assertEquals(160000L, standardBody.totalAmount());
        assertEquals("CONFIRMED", standardBody.status());
        assertNotNull(standardBody.paymentRef());
        assertEquals(98, getAvailableSeats(9L));

        // GOLD: customer 1, showtime 6 giá 110.000, quantity 3 -> 330.000 * 85% = 280.500
        ResponseEntity<BookingResponse> goldResp = postBooking(1L, 6L, 3);
        assertEquals(HttpStatus.CREATED, goldResp.getStatusCode());
        BookingResponse goldBody = goldResp.getBody();
        assertNotNull(goldBody);
        assertEquals(280500L, goldBody.totalAmount());
        assertEquals("CONFIRMED", goldBody.status());
        assertNotNull(goldBody.paymentRef());
        assertEquals(17, getAvailableSeats(6L));
    }

    @Test
    void datVe_duLieuSaiVaKhongTonTai() {
        ResponseEntity<ApiError> invalidQty = postBookingError(2L, 9L, 9);
        assertEquals(HttpStatus.BAD_REQUEST, invalidQty.getStatusCode());
        assertEquals("VALIDATION_FAILED", invalidQty.getBody().error());

        ResponseEntity<ApiError> missingCustomer = postBookingError(9999L, 9L, 1);
        assertEquals(HttpStatus.NOT_FOUND, missingCustomer.getStatusCode());
        assertEquals("NOT_FOUND", missingCustomer.getBody().error());

        ResponseEntity<ApiError> missingShowtime = postBookingError(2L, 9999L, 1);
        assertEquals(HttpStatus.NOT_FOUND, missingShowtime.getStatusCode());
        assertEquals("NOT_FOUND", missingShowtime.getBody().error());
    }

    @Test
    void datVe_dungBangSoGheConLaiVaVuotSoGhe() {
        // Showtime 7 có 8 ghế, giá 90.000 -> đặt đúng 8 ghế (720.000 <= 1.000.000) thành công
        ResponseEntity<BookingResponse> ok = postBooking(2L, 7L, 8);
        assertEquals(HttpStatus.CREATED, ok.getStatusCode());
        assertEquals(0, getAvailableSeats(7L));

        // Đặt thêm 1 ghế -> 409 NOT_ENOUGH_SEATS, dữ liệu không đổi
        ResponseEntity<ApiError> fail = postBookingError(2L, 7L, 1);
        assertEquals(HttpStatus.CONFLICT, fail.getStatusCode());
        assertEquals("NOT_ENOUGH_SEATS", fail.getBody().error());
        assertEquals(0, getAvailableSeats(7L));
    }

    @Test
    void thanhToanBiTuChoi_hoanTacDuLieuVaTra402() {
        // Showtime 14: giá 250.000, available_seats = 40. Customer 2 (STANDARD) đặt 5 vé -> 1.250.000 > 1.000.000 -> từ chối
        int seatsBefore = getAvailableSeats(14L);
        int bookingsBefore = getConfirmedBookingsCount(14L);

        ResponseEntity<ApiError> resp = postBookingError(2L, 14L, 5);

        assertEquals(HttpStatus.PAYMENT_REQUIRED, resp.getStatusCode());
        assertEquals(402, resp.getBody().status());
        assertEquals("PAYMENT_FAILED", resp.getBody().error());
        assertEquals(seatsBefore, getAvailableSeats(14L));
        assertEquals(bookingsBefore, getConfirmedBookingsCount(14L));
    }

    @Test
    void rangBuocCsdl_chanSoGheAm() {
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbcTemplate.update("UPDATE showtimes SET available_seats = -1 WHERE id = 7"));
    }

    @Test
    void huyVe_traLaiGheVaChanHuyLai() {
        // Tạo vé mới trên showtime 9 (100 ghế -> 97 ghế)
        BookingResponse created = postBooking(2L, 9L, 3).getBody();
        assertNotNull(created);
        assertEquals(97, getAvailableSeats(9L));

        // Huỷ vé -> 200 CANCELLED, ghế về 100
        ResponseEntity<BookingResponse> cancelled = restTemplate.postForEntity(
                "/api/bookings/" + created.id() + "/cancel", null, BookingResponse.class);
        assertEquals(HttpStatus.OK, cancelled.getStatusCode());
        assertEquals("CANCELLED", cancelled.getBody().status());
        assertEquals(100, getAvailableSeats(9L));

        // Huỷ lại lần nữa -> 409 INVALID_STATE, ghế giữ nguyên 100
        ResponseEntity<ApiError> secondCancel = restTemplate.postForEntity(
                "/api/bookings/" + created.id() + "/cancel", null, ApiError.class);
        assertEquals(HttpStatus.CONFLICT, secondCancel.getStatusCode());
        assertEquals("INVALID_STATE", secondCancel.getBody().error());
        assertEquals(100, getAvailableSeats(9L));

        // Huỷ vé không tồn tại -> 404 NOT_FOUND
        ResponseEntity<ApiError> notFound = restTemplate.postForEntity(
                "/api/bookings/9999/cancel", null, ApiError.class);
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());
        assertEquals("NOT_FOUND", notFound.getBody().error());
    }

    @Test
    void dongThoiMotSuatChieu_khongBanVuotVaKhongTuChoiNham() throws Exception {
        // Showtime 7: available_seats = 8, price = 90.000. Gửi 15 luồng, mỗi luồng đặt 1 vé.
        int totalRequests = 15;
        int initialSeats = getAvailableSeats(7L);
        assertEquals(8, initialSeats);

        List<Integer> statuses = runConcurrentBookings(List.of(
                requestTask(2L, 7L, 1, totalRequests)));

        long createdCount = statuses.stream().filter(s -> s == 201).count();
        long notEnoughCount = statuses.stream().filter(s -> s == 409).count();

        assertEquals(8, createdCount);
        assertEquals(7, notEnoughCount);
        assertEquals(0, getAvailableSeats(7L));
        assertEquals(8, getNewConfirmedQuantitySum(7L));
        assertEquals(0, countConfirmedWithoutPaymentRef());
    }

    @Test
    void dongThoiHaiSuatChieuLanThanhToanLoi_duLieuVaMaTraVeDung() throws Exception {
        // Showtime 7: 8 ghế, giá 90.000 -> gửi 10 request x 1 vé (8 thành công 201, 2 hết ghế 409)
        // Showtime 14: 40 ghế, giá 250.000:
        //   - 4 request x 5 vé (1.250.000 > 1.000.000 -> luôn đủ ghế nhưng bị từ chối 402 PAYMENT_FAILED)
        //   - 8 request x 4 vé (1.000.000 <= 1.000.000 -> tổng 32 vé, luôn đủ ghế -> 201 CREATED)
        int initial7 = getAvailableSeats(7L);
        int initial14 = getAvailableSeats(14L);
        assertEquals(40, initial14);

        ExecutorService pool = Executors.newFixedThreadPool(22);
        CountDownLatch ready = new CountDownLatch(22);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<String>> tasks = new ArrayList<>();

        for (int i = 0; i < 10; i++) {
            tasks.add(() -> {
                ready.countDown();
                start.await();
                return "S7:" + postBookingRaw(2L, 7L, 1).getStatusCode().value();
            });
        }
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> {
                ready.countDown();
                start.await();
                return "S14_FAIL:" + postBookingRaw(2L, 14L, 5).getStatusCode().value();
            });
        }
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> {
                ready.countDown();
                start.await();
                return "S14_OK:" + postBookingRaw(2L, 14L, 4).getStatusCode().value();
            });
        }

        List<Future<String>> futures = new ArrayList<>();
        for (Callable<String> task : tasks) {
            futures.add(pool.submit(task));
        }
        ready.await();
        start.countDown();

        List<String> results = new ArrayList<>();
        for (Future<String> f : futures) {
            results.add(f.get());
        }
        pool.shutdown();

        assertEquals(8, results.stream().filter("S7:201"::equals).count());
        assertEquals(2, results.stream().filter("S7:409"::equals).count());
        assertEquals(4, results.stream().filter("S14_FAIL:402"::equals).count());
        assertEquals(8, results.stream().filter("S14_OK:201"::equals).count());

        assertEquals(initial7, getAvailableSeats(7L) + getNewConfirmedQuantitySum(7L));
        assertEquals(initial14, getAvailableSeats(14L) + getNewConfirmedQuantitySum(14L));
        assertEquals(0, getAvailableSeats(7L));
        assertEquals(8, getAvailableSeats(14L));
        assertEquals(0, countConfirmedWithoutPaymentRef());
    }

    private record BookingReqSpec(long customerId, long showtimeId, int quantity, int count) {
    }

    private BookingReqSpec requestTask(long customerId, long showtimeId, int quantity, int count) {
        return new BookingReqSpec(customerId, showtimeId, quantity, count);
    }

    private List<Integer> runConcurrentBookings(List<BookingReqSpec> specs) throws Exception {
        int total = specs.stream().mapToInt(BookingReqSpec::count).sum();
        ExecutorService pool = Executors.newFixedThreadPool(total);
        CountDownLatch ready = new CountDownLatch(total);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (BookingReqSpec spec : specs) {
            for (int i = 0; i < spec.count(); i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return postBookingRaw(spec.customerId(), spec.showtimeId(), spec.quantity())
                            .getStatusCode().value();
                }));
            }
        }
        ready.await();
        start.countDown();

        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : futures) {
            statuses.add(f.get());
        }
        pool.shutdown();
        assertTrue(statuses.size() == total);
        return statuses;
    }

    private ResponseEntity<BookingResponse> postBooking(Long customerId, Long showtimeId, Integer quantity) {
        return restTemplate.postForEntity("/api/bookings", jsonEntity(customerId, showtimeId, quantity), BookingResponse.class);
    }

    private ResponseEntity<ApiError> postBookingError(Long customerId, Long showtimeId, Integer quantity) {
        return restTemplate.postForEntity("/api/bookings", jsonEntity(customerId, showtimeId, quantity), ApiError.class);
    }

    private ResponseEntity<String> postBookingRaw(Long customerId, Long showtimeId, Integer quantity) {
        return restTemplate.postForEntity("/api/bookings", jsonEntity(customerId, showtimeId, quantity), String.class);
    }

    private HttpEntity<Map<String, Object>> jsonEntity(Long customerId, Long showtimeId, Integer quantity) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(
                Map.of("customerId", customerId, "showtimeId", showtimeId, "quantity", quantity),
                headers);
    }

    private int getAvailableSeats(Long showtimeId) {
        Integer seats = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = ?", Integer.class, showtimeId);
        return seats == null ? -1 : seats;
    }

    private int getConfirmedBookingsCount(Long showtimeId) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class, showtimeId);
        return cnt == null ? 0 : cnt;
    }

    private int getNewConfirmedQuantitySum(Long showtimeId) {
        Integer sum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM bookings WHERE id > 15 AND showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class, showtimeId);
        return sum == null ? 0 : sum;
    }

    private int countConfirmedWithoutPaymentRef() {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE status = 'CONFIRMED' AND (payment_ref IS NULL OR payment_ref = '')",
                Integer.class);
        return cnt == null ? 0 : cnt;
    }
}
