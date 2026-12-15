# 2026-12-15-baseline: baseline 300 request mỗi giây với api và worker tách riêng

Đo lại baseline của `2026-10-08-baseline` trên `main` tại `0b8fc81`, sau khi ứng dụng tách thành hai vai trò api và worker. Cùng kịch bản, cùng máy.

- Ngày chạy: 2026-12-15. Lượt 1: 09:10 đến 09:16. Lượt 2: 09:16 đến 09:22. Lượt 3: 09:22 đến 09:29
- Máy: laptop, Intel Core i7-11800H, 8 nhân / 16 luồng, 7 GB RAM, 4 GB swap, SSD NVMe, Ubuntu 26.04 LTS, kernel 7.0.0-48-generic, governor `powersave`
- Docker: Engine 29.7.2, Compose 5.5.0, compose project `ledgerly-bench` (volume mới, database trống trước lượt 1). Không container nào bị giới hạn CPU hay RAM
  - `postgres:18-alpine` (PostgreSQL 18.7), cấu hình mặc định của image: `shared_buffers=128MB`, `synchronous_commit=on`
  - `apache/kafka:4.3.1`, một broker KRaft, topic `ledgerly.transfers.v1` 3 partition
  - `redis:8-alpine` (token bucket của rate limit)
  - `grafana/otel-lgtm:0.35.0`
  - Ứng dụng nối tới PostgreSQL, Kafka và Redis qua cổng publish của Docker, tức qua `docker-proxy`
- JDK: Temurin 25.0.5.1+2 LTS. Cùng một jar `ledger-app-1.0.0.jar` chạy hai lần, `java -jar` ngoài Docker:
  - api: `LEDGERLY_ROLES=api`, `taskset -c 0,1 java -Xmx512m`, cổng 8080. Quota mỗi user nâng lên `LEDGERLY_RATELIMIT_USERS_LIMIT=100000`, `..._PER=1s`, `..._BURST=100000` vì một user gửi mọi request. Rate limit vẫn chạy (mỗi request một lần gọi Redis), chỉ không từ chối
  - worker: `LEDGERLY_ROLES=worker`, `java -Xmx256m`, không ghim, cổng 8082, xuất metric dưới tên service `ledger-worker`. Relay outbox (200 ms, lô 100) và ghi notification chạy ở đây
- **Khác với 2026-10-08:** ở lô tháng 10 relay chạy trong process được ghim 2 nhân, consumer ghi vào database `notification` riêng. Ở lô này relay ở worker (không ghim), notification nằm trong database `ledger`. Request vẫn qua xác thực JWT như trước, và thêm rate limit qua Redis. `server_p99_ms`, CPU, SQL và pool trong `server-metrics.json` chỉ của api
- Observability: `SPRING_PROFILES_ACTIVE=observability`, `MANAGEMENT_TRACING_SAMPLING_PROBABILITY=0.1`
- Dữ liệu: **không xóa giữa các lượt**. Mỗi lượt thêm 1.000 ví và khoảng 102.700 giao dịch chuyển tiền. 5% request lặp `Idempotency-Key`
- Bộ sinh tải: k6 v2.3.0 (`grafana/k6:2.3.0`, `--network host`), cùng máy
- Kịch bản: `constant-arrival-rate` 300 request mỗi giây, warm-up 60 giây, đo 300 giây
- Chạy bằng `COMPOSE_PROJECT=ledgerly-bench perf/run-baseline.sh 2026-12-15-baseline 300 3`
- Những thứ khác chạy trên máy: VS Code (có extension Java và Gradle, khoảng 1 GB) và công cụ điều khiển bài đo. Chrome đã đóng. Swap dùng 1,4 GB trước lượt 1, tăng lên 2,9 GB sau lượt 3 (lô tháng 10: 1,2 đến 1,3 GB)

Trạng thái từng lượt:

| Lượt | Dùng được | p50 | p95 | p99 | max | Ghi chú |
|:-:|:-:|--:|--:|--:|--:|---|
| 1 | Có | 2,62 ms | 8,54 ms | 30,65 ms | 358,72 ms | Mọi threshold đạt |
| 2 | Có | 2,66 ms | 7,71 ms | 24,70 ms | 191,36 ms | Mọi threshold đạt |
| 3 | Có | 2,63 ms | 8,71 ms | 25,14 ms | 808,33 ms | Mọi threshold đạt |

Trung vị ba lượt (request `transfer`, pha đo, đo ở k6): p50 2,63 ms, p95 8,54 ms, p99 25,14 ms. Cả ba lượt:
0 lượt bị bỏ, 0% lỗi, số giao dịch = số event = số notification, không event nào chưa publish, hai script bất biến không trả dòng nào.
