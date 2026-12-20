# B1 Tải app về cài

Tải file `VideoDownloader-Setup-....exe` ở đây: https://github.com/khnguyendinh/Download_video_cococ/releases/latest

Chưa có file đăng nhập Google (client_secret_....json) do chưa có key  ở B3 


# B2 tạo app ở google api để cho phép upload video

Làm lần đầu mất khoảng 10 phút, miễn phí, không cần thẻ. Giao diện Google hay đổi nên tên nút có thể hơi khác.

## Phần 1: Tạo key trên Google

**1. Tạo project**
- Vào https://console.cloud.google.com/projectcreate, đăng nhập Gmail.
- **Project name**: nhập tên, ví dụ `upload-youtube` → **Create**.
- Đợi vài giây rồi **chọn đúng project vừa tạo** ở thanh trên cùng. Các bước sau đều làm trong project này.

**2. Bật YouTube API**
- Vào https://console.cloud.google.com/apis/library/youtube.googleapis.com
- Bấm **Enable**.

**3. Khai báo app**
- Vào https://console.cloud.google.com/auth/overview → **Get started**.
- **App Information**: nhập tên app (đừng có chữ "YouTube" hay "Google") và chọn email của bạn.
- **Audience**: chọn **External**.
- **Contact Information**: nhập email của bạn.
- Tick đồng ý điều khoản → **Create**.

vào mục **Branding** để mà cấu hình nữa là xong .

**4. Chuyển sang chạy chính thức**
- Menu trái → **Audience** → **Publish app** → **Confirm**.  Publish nhé
- Trạng thái phải là **In production**. Nếu để **Testing** thì cứ 7 ngày phải đăng nhập lại.

Vướng bước nào thì chụp màn hình gửi tôi, nhớ **che phần Client secret**.

# B3 tải key về

**5. Tạo và tải key**
- Menu trái → **Clients** → **Create client**.
- **Application type**: chọn **Desktop app** → đặt tên → **Create**.
- Bấm **Download JSON** **ngay trong cửa sổ vừa hiện**, vì đóng lại rồi có thể không tải lại được secret.

Bạn sẽ có file `client_secret_....json`.

## Phần 2: Đưa key vào app (bản cài `.exe`)

1. Chuột phải biểu tượng app ở khay hệ thống → **Mở thư mục dữ liệu**.
2. Nếu đang có key cũ: cất file `client_secret` cũ sang `MyKey`, rồi **thoát app** và đổi tên thư mục `tokens` thành tên khác, vì phiên đăng nhập cũ không dùng được với key mới.
3. Chép file mới vào **ngay thư mục này**, không để trong `tokens`.
4. Mở lại app → tab **YouTube Upload** → chọn tài khoản và đúng kênh cần upload.
5. Google báo **"Google hasn't verified this app"** là bình thường, vì app do chính bạn tạo. Bấm **Advanced → Go to ...** → cho phép **tất cả** quyền YouTube.

Tài khoản Google đã kết nối. Vậy là dùng key được rồi nhé. 

## Lưu ý

- **Video có thể bị khoá ở chế độ Private:** Google áp dụng việc này với video upload qua project chưa được kiểm duyệt (audit). Hãy **upload thử 1 video** và đổi sang Public trước khi up hàng loạt. Nếu bị khoá thì phải gửi đơn xin audit cho Google.
- **Giới hạn:** tối đa 100 video/ngày mỗi project. Đừng tạo nhiều project để lách giới hạn, Google cấm việc này và có thể khoá API.
- **Sao lưu:** chép key vào `MyKey`, không gửi cho ai.


# B4 tạo playlist ở youtube, nơi sẽ upload lên

Vào https://studio.youtube.com rồi tự tạo playlist trên kênh của bạn.

# B5 Tải video về

Vào http://localhost:8080/

Đang tải rồi nhé,

# B6 tải xong thì upload lên nhé

Hiện tải xong 1 file rồi , tôi demo upload lên luôn nhé.

vào tab http://localhost:8080/upload

đang up lên rồi nhé,

Upload done, đợi 10p để youtube nó xử lý nhé keke.

DONE ....

