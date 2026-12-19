# Hướng dẫn sử dụng Video Downloader (bản cài trên Windows)

Phần mềm tải video / playlist YouTube, tải video và tài liệu khoá học, upload lên YouTube, chuyển audio thành MP4 và ghép video. Mọi thứ chạy ngay trên máy bạn, không cần Docker, Java, Node.js hay cài thêm công cụ nào.

**Cần có:** Windows 10/11 bản 64-bit, mạng Internet. Riêng tab Khoá học cần Google Chrome hoặc Microsoft Edge.

## 1. Cài đặt

Chọn một trong hai file:

| File | Cách dùng |
|---|---|
| `VideoDownloader-Setup-1.0.2.exe` | Bấm đúp để cài. Windows hỏi quyền quản trị (admin), chọn **Yes**. Cài xong có biểu tượng **VideoDownloader** ngoài Desktop và trong Start Menu. |
| `VideoDownloader-1.0.2-portable.zip` | Không cần cài: giải nén ra rồi bấm `VideoDownloader.exe`. |

> **Bản portable:** đặt ở thư mục có đường dẫn **không dấu tiếng Việt**, ví dụ `D:\VideoDownloader`. Nếu đặt ở `D:\Phần mềm\...` thì app sẽ không mở được.

> **Windows báo "Windows protected your PC":** do phần mềm chưa có chữ ký số. Bấm **More info** → **Run anyway**. Chỉ làm vậy khi bạn nhận file từ nguồn tin cậy.

## 2. Mở và tắt app

- **Mở:** bấm biểu tượng VideoDownloader, chờ vài giây, trình duyệt sẽ tự mở giao diện.
- **Lỡ đóng tab trình duyệt:** app vẫn chạy và vẫn tải tiếp. Bấm lại biểu tượng app để mở lại giao diện.
- **Tắt hẳn:** bấm chuột phải vào biểu tượng mũi tên tải xuống màu xanh ở khay hệ thống (góc phải dưới, cạnh đồng hồ, có thể nằm trong dấu **^**) → **Thoát**. Việc đang tải hoặc đang convert sẽ dừng theo.

Menu chuột phải ở khay hệ thống:

| Mục | Tác dụng |
|---|---|
| Mở giao diện | Mở lại trang trong trình duyệt |
| Mở thư mục dữ liệu | Nơi chứa lịch sử, đăng nhập, log |
| Xem log | Mở thư mục log khi cần tìm lỗi |
| Cập nhật yt-dlp | Lấy bản yt-dlp mới ngay (app cũng tự kiểm tra mỗi ngày một lần khi mở) |
| Thoát | Tắt app |

## 3. Các chức năng

### Tải xuống (YouTube)
1. Nhập **Đường dẫn lưu chung**, ví dụ `D:\Downloads`.
2. Dán link playlist hoặc link video, đặt **Tên Folder**. Bấm nút xem trước để app tự điền tên.
3. Muốn tải nhiều link thì bấm **Thêm playlist**.
4. Bắt đầu tải. Các link chạy lần lượt, video nào lỗi có thể tải lại riêng.

### Khoá học
1. Dán **Link trang bài học** rồi bấm **Mở & lấy danh sách**.
2. Một cửa sổ Chrome riêng mở ra. Lần đầu bạn đăng nhập ở đó, các lần sau app nhớ sẵn.
3. Chọn bài, nhập **Thư mục lưu**, rồi đưa vào hàng đợi tải.

### Tài liệu
Dán link trang tài liệu hoặc link Google Drive / Docs / Sheet, bấm **Lấy danh sách**, chọn file và thư mục lưu. Google Sheet / Slide / Doc tải được dạng Excel / PowerPoint / Word hoặc PDF.

### YouTube Upload
Lần đầu cần có file OAuth của Google (xem [mục 4](#4-bật-tính-năng-youtube-upload)). Sau khi đăng nhập Google, nhập thư mục chứa video, bấm **Quét**, chọn video và upload. Video được đăng ở chế độ riêng tư (Private).

### Convert MP4
Chọn 1 ảnh nền và một hoặc nhiều file audio. File `.mp4` có cùng tên và nằm cùng thư mục với file audio.

### Ghép video
1. Bấm **Thêm video**, chọn ít nhất 2 video.
2. Sắp xếp thứ tự, có thể bấm **Sắp xếp theo thời gian**.
3. Đặt tên file tổng (không bắt buộc) rồi ghép. File tổng nằm cùng thư mục với video đầu tiên.

Mặc định app ghép thẳng nên rất nhanh và giữ nguyên chất lượng. Nếu các video khác độ phân giải hoặc codec thì chọn **Encode lại** (chậm hơn).

## 4. Bật tính năng YouTube Upload

Bộ cài không kèm file này vì đây là thông tin bí mật của từng người. Các tab khác không cần nó.

1. Vào <https://console.cloud.google.com/>, tạo project và bật **YouTube Data API v3**.
2. Tạo **OAuth 2.0 Client ID**, chọn loại **Desktop app**, rồi tải file JSON về.
3. Chuột phải biểu tượng ở khay hệ thống → **Mở thư mục dữ liệu**, chép file `client_secret_....json` vào đó (không cần đổi tên).
4. **Thoát** app rồi mở lại, vào tab **YouTube Upload** để đăng nhập.

## 5. Dữ liệu nằm ở đâu

Tất cả nằm trong thư mục dưới đây (dán vào thanh địa chỉ của File Explorer):

```
%LOCALAPPDATA%\VideoDownloaderData
```

| Tên | Nội dung |
|---|---|
| `download-history.json`, `upload-history.json` | Lịch sử tải / upload |
| `browser-profile\` | Đăng nhập trang khoá học |
| `tokens\`, `client_secret*.json` | Đăng nhập Google |
| `bin\yt-dlp.exe` | Công cụ tải video |
| `logs\` | File log |

> **Không gửi cho người khác** `browser-profile`, `tokens` và `client_secret*.json`: ai có các file này có thể dùng được tài khoản của bạn.

Gỡ hoặc cài bản mới không làm mất thư mục này. Muốn chuyển từ bản chạy bằng source code sang, tắt app rồi chép `download-history.json`, `upload-history.json`, `tokens\`, `browser-profile\` trong `backend\` và file `client_secret_*.json` trong `backend\src\main\resources\` vào đây.

## 6. Khi app bị lỗi: xem log

Chuột phải biểu tượng ở khay hệ thống → **Xem log**, hoặc mở `%LOCALAPPDATA%\VideoDownloaderData\logs`.

| File | Khi nào xem |
|---|---|
| `app.log` | App mở được nhưng tải / ghép / convert / upload bị lỗi |
| `startup-error.log` | Bấm mở app mà báo không khởi động được (chỉ có khi từng bị lỗi này) |
| `app.log.<ngày>.<số>.gz` | Log các ngày trước |

Mở `app.log` bằng Notepad, kéo xuống cuối và tìm (Ctrl+F) chữ `ERROR` hoặc `WARN`. Log sang file mới mỗi ngày hoặc khi quá 100MB, và tự xoá sau 30 ngày. Khi nhờ người khác xem lỗi, gửi `app.log` là đủ. Lưu ý log có ghi tên video, đường dẫn thư mục và email đăng nhập trang khoá học.

### Lỗi thường gặp

| Hiện tượng | Cách xử lý |
|---|---|
| Bấm biểu tượng mà không có gì xảy ra | Nếu dùng bản portable, chuyển sang thư mục có đường dẫn không dấu |
| Video YouTube đang tải được bỗng lỗi hàng loạt | Khay hệ thống → **Cập nhật yt-dlp**, rồi tải lại |
| Trình duyệt không tự mở | Rê chuột vào biểu tượng ở khay hệ thống để xem địa chỉ, thường là `http://localhost:8080` |
| Tab Upload báo chưa có credentials | Làm theo [mục 4](#4-bật-tính-năng-youtube-upload) và nhớ mở lại app |
| Video ghép xong bị hỏng hình / tiếng | Ghép lại với **Encode lại** |
| Không tìm thấy Chrome/Edge | Cài Google Chrome |

## 7. Cập nhật và gỡ cài đặt

- **Cập nhật:** thoát app, rồi chạy file Setup của phiên bản mới.
- **Gỡ:** Settings → Apps → Installed apps → **VideoDownloader** → Uninstall. Muốn xoá sạch thì xoá thêm thư mục dữ liệu ở [mục 5](#5-dữ-liệu-nằm-ở-đâu).

---

## Dành cho người phát triển: tự build file `.exe`

Cần JDK 21, Maven, Node.js 18+ và Internet. Script tự tải yt-dlp và WiX (có kiểm tra SHA256), không cài gì vào máy.

```powershell
powershell -ExecutionPolicy Bypass -File packaging\build-exe.ps1 -Version 1.0.2
```

Kết quả nằm trong `dist\`. Mỗi lần phát hành phải **tăng `-Version`** (ví dụ `1.0.3`) thì Windows mới hiểu là bản nâng cấp. Thư mục `dist\` không được commit vì file quá lớn.
