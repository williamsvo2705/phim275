# Phim275

Trình duyệt cho **Android TV / máy chiếu / TV box**: chặn quảng cáo và popup, vượt các trang bắt tắt adblock,
điều khiển hoàn toàn bằng remote.

**Tải về:** https://phim275.vercel.app (trên TV: app *Downloader* → gõ `phim275.vercel.app/tv`)

> Trạng thái: **0.19.2** — đủ tính năng chính. Đã chạy trên máy thật (máy chiếu OnePlus H93A, Android 14, 1,6GB RAM), kể cả trang chủ mới của 0.19, chọn chất lượng theo nút của trang và phần chống đứng hình của 0.19.2 (YanHH3D: xem trọn nhiều tập liền không đứng lần nào, tự sang tập, tua, đổi mức, nhảy qua đoạn mất; thêm máy chủ giả lập trả 429 và ngừng gửi giữa chừng).

## Tính năng

| Nhóm | Chi tiết |
|---|---|
| Nhân trình duyệt | [GeckoView](https://mozilla.github.io/geckoview/) 159 (Firefox) · nhiều tab (tối đa 6, 2 tab trong RAM, tab nền tự giải phóng) · trang lỗi tiếng Việt · tải file vào thư mục Download |
| Chặn quảng cáo | [uBlock Origin](https://github.com/gorhill/uBlock) 1.75.4 tích hợp sẵn · EasyList, EasyPrivacy, uBO filters, AdGuard Mobile, **ABPVN**, Popup Overlays, Annoyances, [bộ lọc riêng Phim275](filters/phim275.txt) |
| Điều khiển uBO từ app | Cầu nối native messaging ([phim275-bridge.js](tools/ublock-bridge/phim275-bridge.js)): bật/tắt chặn theo trang, chọn phần tử để ẩn, xóa tạm phần tử, cập nhật bộ lọc, đếm yêu cầu đã chặn |
| Chặn popup (tầng app) | Chặn tab mới khác tên miền, chặn `intent://` / `market://`, tắt `alert()`, từ chối thông báo đẩy · mở lại popup vừa chặn từ Menu |
| DNS | DNS-over-HTTPS (AdGuard DNS), bật/tắt trong Cài đặt |
| Chuyển khối (mặc định) | Mọi trang web điều khiển kiểu Android TV: ◀▲▶▼ nhảy giữa các khối bấm được (liên kết, nút, ô phim) có viền đỏ, OK = chạm thật vào giữa khối (bấm được cả iframe trình phát) · trang xem phim: tự chọn sẵn trình phát · hộp thoại trong trình phát ("Tiếp tục xem / Xem lại từ đầu") chọn bằng ◀▶ + OK · trang SPA (Next.js/React) đổi nội dung vẫn chọn đúng khối · phím phản hồi nhanh: trang 600 ô phim (11.000 phần tử), giữ phím ◀▶ trung bình 61 ms → 5,6 ms mỗi lần nhảy (emulator, so với 0.18) · extension [tvnav](app/src/main/assets/extensions/tvnav/content.js) |
| Remote | Con trỏ ảo tăng tốc (đổi nhanh ở đầu ☰ Menu) · giữ OK = menu chuột phải (mở link tab mới, bookmark link) · chế độ phím Tab · cuộn đúng khung dưới con trỏ · Back/Giữ Back/Menu · CH+/CH− · tìm kiếm giọng nói |
| Xem tiếp đúng chỗ | Nhớ vị trí video đang xem (cả trong iframe trình phát) theo từng trang → mở lại tự tua tới chỗ cũ, báo "Xem tiếp từ 12:34" · trang chủ "Xem tiếp" có thanh tiến độ + thời gian còn lại · bỏ qua quảng cáo chèn đầu (< 2 phút), xem gần hết thì phát từ đầu · trang có sẵn tính năng xem tiếp riêng thì app tự nhường |
| Tập tiếp theo | Trang xem phim có danh sách tập (hoặc nút "Tập tiếp") → cuối phim hiện thẻ "Tập tiếp theo" (cả khi đang toàn màn hình): OK = xem ngay, Back = ẩn · hết phim tự chuyển sau 10 giây (tắt được trong Cài đặt → Xem phim) · chạy với cả trang SPA (Cobephim/RoPhim) · tập mới tự phát, đang toàn màn hình thì tập mới cũng toàn màn hình |
| Tùy chọn video | Đang xem toàn màn hình bấm ▼ (hoặc Menu), giữ OK trên khối trình phát, hoặc menu chính → "Tùy chọn video": tốc độ 0,5×–2× (mọi trang) · chất lượng Tự động/1080p/720p… khi trình phát có nhiều mức (JW Player, hls.js) · bảng hiện độ phân giải đang phát · **chất lượng theo nút của trang**: trang đặt các nút 1080 / HD / 4K dưới trình phát (mỗi nút một luồng riêng, vd. YanHH3D) → chọn ngay trong mục "Chất lượng", app bấm nút đó hộ, khỏi kéo trang xuống; mức đã chọn (kể cả khi bấm thẳng trên trang) được nhớ theo tên miền, tập sau mở ra là dùng luôn · **nguồn phát / bản dịch**: các nút server, Vietsub/Thuyết minh của trang — đổi xong tự phát lại đúng chỗ đang xem |
| Xem video | Khối video: OK = phát/dừng, **OK × 2 = toàn màn hình** (viền đỏ tự ẩn), Back / OK × 2 để thoát · giữ màn hình sáng khi đang phát · Phím media của remote (Play/Pause, tua ±10s) điều khiển video kể cả trong iframe · toàn màn hình: ◀ ▶ tua, OK dừng/phát, ▲▼ hiện con trỏ · cỡ chữ 100–175% · tua hiện vị trí thật "⏩ 12:40 / 45:12" · giữ ◀ ▶ tua nhanh dần (cộng dồn, tua một lần khi buông) · phím số 0–9 nhảy tới 0%–90% |
| Nhập chữ | Ép hiện bàn phím TV (LeanKey, Gboard…) · ô nhập dự phòng tự bật khi bàn phím không hiện |
| Tiện ích | Bookmark (hiện trên trang chủ), lịch sử, chọn công cụ tìm kiếm (Google, Cốc Cốc, Bing, DuckDuckGo, YouTube), Desktop/Mobile, xóa dữ liệu |
| Báo lỗi | Menu → Báo trang lỗi → mã QR mở GitHub Issue điền sẵn (quét bằng điện thoại) · ghi log crash |
| Tự cập nhật | Kiểm tra `latest.json` mỗi ngày → tải, kiểm SHA-256, cài bằng PackageInstaller |
| Trang chủ | Kiểu ứng dụng xem phim, dựng từ chính lịch sử xem (app không có kho phim riêng): phim đang chọn chiếm nửa trên màn hình — ảnh bìa lấy từ chính trang phim (`og:image`), tên phim đã bỏ phần thừa ("Xem phim… Vietsub HD \| tên trang"), số tập, còn bao nhiêu phút, thanh tiến độ · các hàng **Xem tiếp**, **Phim đã lưu**, **Vừa mở**, **Trang phim** (trang hay mở tự thêm vào), **Tiện ích** · OK trên phim đang xem dở: mở trang → tự phát đúng chỗ → tự vào toàn màn hình (trình phát mượt) · xem xong một tập mà trang có tập kế → thẻ đổi thành tập kế, nhãn "TẬP MỚI" (mở tập kế vài giây rồi thoát thì vẫn mời tập đó) · mỗi bộ phim chỉ chiếm một thẻ, và đã xem xong tới tập sau thì không mời lại tập cũ còn dở từ trước · trang lỗi / trang tìm kiếm không lọt vào danh sách · giữ OK: lưu phim / xóa khỏi Xem tiếp (cả vị trí đang xem) / xóa bookmark · quay lại trang chủ tự làm mới, vừa xem phim nào thì đứng sẵn ở phim đó · Back ở trang phim: lùi trang, hết trang để lùi thì về trang chủ (tới trang chủ mới hỏi thoát) · hiệu ứng chỉ là trượt và mờ dần trên phần tử nhỏ — không làm mờ dần cả khối lớn (GPU yếu phải vẽ nguyên khối ra bộ đệm phụ ở từng khung hình) |
| Khôi phục | Mở lại các tab lần trước khi khởi động (sau cập nhật / khi Android đóng app vì thiếu RAM) |
| Khởi động | Màn hình chờ giữ tới khi trang thật sự lên hình (trang tự báo sau 4 khung vẽ đầu tiên, không dựa vào tín hiệu "đã vẽ" của Gecko vốn báo sớm vài giây) → hết cảnh màn hình trống sau logo · nền chờ cùng màu nền app |
| Box 1GB (chế độ RAM thấp) | Tự bật khi máy < 1,5GB RAM (hoặc bật tay): bộ lọc gọn 9 danh sách, bỏ lọc ẩn phần tử chung, uBO chung process chính, cache ảnh 48MB, tối đa 3 tab · đo trên emulator 1GB: 505MB → 326MB · xem phim lâu: giới hạn bộ đệm video MSE (40MB, máy thường 80MB) nên RAM không tăng dần — process trang sau 5 phút 281MB → 209MB |
| Xem mượt | Gộp bộ vẽ (process GPU) vào process chính: bớt ~200MB RAM · luồng vẽ của Gecko được ưu tiên ngang luồng giao diện (nice −10) khi phát video / vào toàn màn hình · đo trên máy chiếu H93A, Cobephim toàn màn hình: khung trễ 60–100ms giảm từ 3–11 xuống 0–3 mỗi ~5 giây, 0 khung bị bỏ · nhật ký số khung hiện/bỏ mỗi 30 giây (`adb logcat -s Phim275TvNav`) |
| Trình phát mượt | Xem toàn màn hình: nếu trang dùng luồng HLS / MP4 chuẩn, Phim275 lấy luồng của trang (kèm Referer, bản chép playlist có token dùng một lần) và phát bằng ExoPlayer qua lớp video phần cứng của TV — không qua GPU của trình duyệt nên không lệch nhịp 24 hình/giây trên màn 60Hz · OK: phát/dừng · ◀▶ tua · 0–9 nhảy % · ▼ tốc độ, chất lượng, phụ đề, "Dùng trình phát của trang" · Back: về trang đúng chỗ · hết phim → thẻ Tập tiếp theo · playlist trang tự mã hóa rồi giải bằng WebCrypto (vd. Cobephim, #ENC-AESGCM) → lấy bản trang vừa giải mã (chỉ đọc kết quả bắt đầu bằng #EXTM3U) · phụ đề rời của trang (JW Player tracks / thẻ <track>, WebVTT / SRT) hiện lại trong trình phát mượt, ▼ → Phụ đề để đổi / tắt · 4K: giải mã phần cứng 3840x2160 (Cobephim 4K: trình phát của trang bỏ 28% khung, trình phát mượt gần như không bỏ) · mã hóa kiểu khác → giữ trình phát của trang · gần hết tập: thẻ "Tập tiếp theo" ngay trong trình phát (OK xem ngay, hết phim tự chuyển) → mở tập kế, tự vào lại trình phát mượt · lưu vị trí xem mỗi 10 giây · máy < 3GB RAM: giải phóng trang web phía sau khi đang xem (process trang tự tắt, bớt ~150–250MB), nạp lại khi quay về · video > 1440p: đệm 6 giây trước khi phát · gửi lại cookie trang dùng (vd. cf_clearance) đúng máy chủ · đoán nhầm loại luồng (địa chỉ không có đuôi .m3u8 / .mp4) → tự đọc lại theo cách còn lại trước khi chịu thua · đã thử: Cobephim (cả 4K), YanHH3D chạy; AnimeVietsub máy chủ chặn → dùng trình phát của trang · bật/tắt trong Cài đặt → Xem phim |
| Trình phát mượt · giao diện | Lớp điều khiển kiểu ứng dụng xem phim: tên phim · tập · độ phân giải, đồng hồ và "Kết thúc lúc 22:15", thanh tua có bong bóng "−2:00  8:59" + vạch vị trí cũ, biểu tượng dừng / phát giữa màn hình, dòng nhắc phím đổi theo ngữ cảnh · hàng nút (▼ hoặc Menu): **Tập tiếp theo** · **Bỏ qua mở đầu** (+1:25, hiện trong 5 phút đầu của tập ≥ 15 phút) · **Tốc độ** (giữ qua các tập) · **Chất lượng** (các mức trong luồng; trang có nút chất lượng riêng như 1080 / HD / 4K thì liệt kê các nút đó — chọn xong trang đổi nguồn, trình phát mở lại đúng chỗ đang xem, màn hình chờ có Back để thôi) · **Phụ đề** + cỡ chữ (Nhỏ → Rất lớn) · **Âm thanh** (đổi bản thuyết minh / lồng tiếng khi luồng có nhiều bản) + tăng âm lượng +6 / +12 dB cho loa nhỏ · **Khung hình** (vừa khít / phóng to / kéo giãn) · **Hẹn giờ tắt** (15–90 phút hoặc "hết tập này", báo trước 60 giây, OK = xem thêm 30 phút) · **Khác**: khớp tần số quét của màn hình với phim (24 / 25 / 30 hình/giây, tự đo khi luồng không ghi), bảng thông số kỹ thuật (bộ giải mã, bitrate, tốc độ mạng, số khung bị bỏ), xem lại từ đầu, dùng trình phát của trang · tự chuyển 3 tập liền mà không ai bấm remote → hỏi "Bạn vẫn đang xem chứ?" · phím media / CC / Zoom của remote |
| Trình phát mượt · độ bền | Rớt mạng giữa chừng: tự nối lại 4 lần, giãn dần (0,8 → 7 giây), đúng chỗ đang xem; phát ổn 30 giây thì được thử lại từ đầu · chỉ thôi dùng trình phát mượt cho một trang khi nó chưa phát được khung hình nào (trước đây rớt mạng một lần là mất luôn) · tải đủ dữ liệu mà bộ giải mã không ra hình: dựng lại một lần, vẫn kẹt thì trả về trình phát của trang · tua bắt vào khung hình chính theo đúng hướng tua (hình lên nhanh hơn trên máy yếu) · giữ lại 30 giây vừa xem (máy ít RAM: 10 giây) để tua lùi không phải tải lại · nhường tiếng khi ứng dụng khác lên tiếng, tự dừng khi rút loa / tai nghe · dừng quá 5 phút: cho màn hình nghỉ · thoát là trả bộ giải mã ngay cho trang web / tập kế |
| Trình phát mượt · chống đứng hình (0.19.2) | **Đoạn phim "đội lốt ảnh"**: nhiều trang cất đoạn video trên Google Drive / CDN ảnh bằng cách dán một file PNG nhỏ lên đầu mỗi đoạn. Bộ tách luồng của ExoPlayer chỉ chịu được ~376 byte rác; với phần đầu giả 941 byte (YanHH3D "1080+"), phát được hay không tùy lần đọc mạng đầu tiên của đoạn trả về bao nhiêu byte — kết nối TLS còn "nguội" của Google trả ~870 byte → "Cannot find sync byte" → phim đứng như rớt mạng dù mạng nhanh, nối lại rồi lại đứng mỗi lần đệm đầy xong tải tiếp. Giờ phần ảnh giả được bóc trước khi tới bộ tách luồng (chỉ khi phản hồi mở đầu bằng chữ ký ảnh và ngay sau đó là 5 gói TS liên tiếp; mọi thứ khác đi qua nguyên vẹn) · **tải trước**: 5 đoạn kế tiếp tải sẵn ra đĩa bằng 3 kết nối song song — thời gian chờ máy chủ của các đoạn chồng lên nhau thay vì nối đuôi, đệm thực tế ~1 phút mà không tốn thêm RAM, tua trong khoảng đó gần như tức thì; đệm thấp mà đường truyền hẹp thì tự dồn băng thông cho đoạn đang cần; mạng dư sức so với phim (băng thông ≥ 3 lần bitrate) thì cứ tải song song, để một kết nối bị máy chủ bóp chậm không làm cạn đệm lúc mới vào tập · máy chủ im lặng 4 giây → gọi thêm một kết nối, bên nào trả lời trước thì dùng · ngừng gửi giữa chừng 6 giây → nối tiếp từ byte đang dở bằng kết nối mới (nối tiếp hai lần liền vẫn không nhận thêm được gì thì báo lỗi để trình phát tự nạp lại, không chờ vô hạn) · đoạn mất hẳn trên máy chủ (404) → nhảy qua vài giây kèm thông báo, thay vì kẹt cứng (mất cả chuỗi dài / địa chỉ hết hạn thì vẫn báo lỗi) · kho phim giới hạn lượt tải (429 / 5xx — kho Google của YanHH3D thỉnh thoảng làm vậy khi xem liên tục) → chờ rồi xin lại giãn dần, tạm ngưng tải trước vài giây, không dồn dập xin lại; chỉ khi bị từ chối lúc đang mở nhiều kết nối mới lùi về tải trước từng đoạn một · đứng hình nhiều lần ở một mức → gợi ý đổi sang mức chất lượng khác của trang · lúc tự nạp lại, thông báo nói đúng chỗ hỏng (mạng / máy chủ phim / trình phát) thay vì lúc nào cũng "Mạng chập chờn" |
| RAM thấp | Tắt Fission & process dự phòng, uBO chạy process riêng, giải phóng tab nền khi thiếu RAM, tự khôi phục tab bị giết · đang xem phim mà trang bị Android đóng vì thiếu RAM → tự mở lại, tua về chỗ cũ, phát tiếp (giữ toàn màn hình) |

Đo trên emulator Android TV 2GB RAM, bản release, trang 24h.com.vn: **~630MB** tổng RAM của app ·
adblock-tester.com: **100/100**.

## Cấu trúc

```
app/src/main/java/phim275/tv/com/
  MainActivity.kt          giao diện, phím remote, delegate GeckoView (popup, quyền, hộp thoại)
  browser/BrowserRuntime   GeckoRuntime + uBO tích hợp + tinh chỉnh RAM
  browser/SitePolicy       luật chặn popup / chuyển app (thuần Kotlin, có unit test)
  browser/UrlInput         thanh địa chỉ → URL hoặc tìm kiếm
  cursor/                  con trỏ ảo (vẽ, điều khiển, vật lý tăng tốc)
  diag/Diagnostics         bảng chẩn đoán
  player/                  trình phát mượt (ExoPlayer): lớp điều khiển, hàng nút, bảng chọn, thanh tua
  data/HomeFeed            nội dung trang chủ từ lịch sử xem (thuần Kotlin, có unit test)
  data/PlayerPolicy        khung hình, khớp tần số quét, hẹn giờ, thử lại (thuần Kotlin, có unit test)
app/src/main/assets/
  extensions/ublock/       uBlock Origin (đã vá cấu hình — sinh bởi tools/update_ublock.py)
  home/index.html          trang chủ
filters/phim275.txt        bộ lọc riêng (uBO tự cập nhật từ repo này mỗi ngày)
tools/update_ublock.py     tải + vá uBlock Origin
web/                       trang tải trên Vercel
.github/workflows/         phát hành APK khi đẩy tag v*
```

## Build

Yêu cầu: JDK 17, Android SDK (platform `android-37.2`).

```bash
./gradlew :app:testDebugUnitTest      # unit test
./gradlew :app:assembleDebug          # APK debug (mỗi ABI một file)
./gradlew :app:assembleRelease        # APK release (cần khóa ký, xem app/build.gradle.kts)
python tools/update_ublock.py 1.76.0  # nâng uBlock Origin
```

> **Windows, thư mục có dấu tiếng Việt:** `gradlew` không chạy được trên đường dẫn không phải ASCII.
> Tạo ổ ảo rồi build từ đó: `subst P: "D:\đường\dẫn\dự án"` → `cd /d P:\` → `gradlew.bat assembleDebug`.

## Phát hành

1. Tăng `versionName` / `baseVersionCode` trong `app/build.gradle.kts`.
2. `git tag v0.2.0 && git push origin v0.2.0` → GitHub Actions build, ký, tạo Release
   (`phim275-armeabi-v7a.apk`, `phim275-arm64-v8a.apk`, `SHA256SUMS.txt`, `latest.json`).
3. Trang `phim275.vercel.app` luôn trỏ tới Release mới nhất — không cần sửa.

## Giấy phép

Phim275 phát hành theo **GPLv3** (xem [LICENSE](LICENSE)).

- uBlock Origin © Raymond Hill và cộng sự — GPLv3 — https://github.com/gorhill/uBlock
- GeckoView © Mozilla — MPL-2.0 — https://hg.mozilla.org/mozilla-central
- Các danh sách lọc thuộc về tác giả tương ứng (EasyList, AdGuard, ABPVN, …).
