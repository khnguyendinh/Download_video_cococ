package com.downloader.desktop;

import com.downloader.DownloaderApplication;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Chạy app dạng phần mềm cài trên Windows: dữ liệu để trong %LOCALAPPDATA%, tự mở trình duyệt,
 * có icon ở khay hệ thống, mở lần hai thì chỉ mở lại giao diện chứ không chạy trùng.
 */
@Slf4j
public final class DesktopLauncher {

    static final String APP_NAME = "Video Downloader";
    private static final int FIRST_PORT = 8080;
    private static final int LAST_PORT = 8099;

    private static Path dataDir;
    private static String appUrl;
    private static TrayIcon trayIcon;
    private static ConfigurableApplicationContext context;
    private static YtDlpUpdater updater;

    // Giữ tham chiếu để khoá tồn tại tới khi app thoát
    @SuppressWarnings({"FieldCanBeLocal", "unused"})
    private static FileLock instanceLock;

    private DesktopLauncher() {}

    public static void launch(String[] args) {
        System.setProperty("java.awt.headless", "false");
        JWindow splash = null;
        try {
            dataDir = resolveDataDir();
            Files.createDirectories(dataDir);
            Path portFile = dataDir.resolve("app.port");

            FileChannel channel = FileChannel.open(dataDir.resolve("app.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            instanceLock = channel.tryLock();
            if (instanceLock == null) {
                openRunningInstance(portFile);
                System.exit(0);
            }
            Files.deleteIfExists(portFile);

            splash = showSplash();
            int port = findFreePort();
            appUrl = "http://localhost:" + port;

            Path tools = Paths.get(System.getProperty("app.tools", "tools")).toAbsolutePath();
            updater = new YtDlpUpdater(tools.resolve("yt-dlp.exe"), dataDir.resolve("bin"));
            updater.install();

            context = new SpringApplicationBuilder(DownloaderApplication.class)
                    .headless(false)
                    .run(buildArgs(args, port, tools));

            Files.writeString(portFile, String.valueOf(port));
            installTray();
            splash.dispose();
            openBrowser();
            updater.updateDailyInBackground();
        } catch (Throwable e) {
            log.error("Không khởi động được ứng dụng", e);
            writeStartupError(e);
            if (splash != null) splash.dispose();
            JOptionPane.showMessageDialog(null,
                    "Không khởi động được ứng dụng:\n" + e.getClass().getSimpleName() + ": " + e.getMessage()
                            + "\n\nXem log tại: " + (dataDir == null ? "" : dataDir.resolve("logs")),
                    APP_NAME, JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }
    }

    /** Lỗi xảy ra trước khi Spring bật log ra file thì app.log chưa có gì → ghi riêng (ghi đè mỗi lần) */
    private static void writeStartupError(Throwable e) {
        if (dataDir == null) return;
        StringWriter trace = new StringWriter();
        e.printStackTrace(new PrintWriter(trace));
        try {
            Path logs = Files.createDirectories(dataDir.resolve("logs"));
            Files.writeString(logs.resolve("startup-error.log"), LocalDateTime.now() + "\n" + trace);
        } catch (IOException io) {
            log.warn("Không ghi được startup-error.log: {}", io.getMessage());
        }
    }

    private static Path resolveDataDir() {
        String custom = System.getProperty("app.data");
        if (custom != null && !custom.isBlank()) return Paths.get(custom).toAbsolutePath();
        String local = System.getenv("LOCALAPPDATA");
        Path base = local != null ? Paths.get(local) : Paths.get(System.getProperty("user.home"));
        // Nằm ngoài thư mục cài đặt nên gỡ / nâng cấp app không mất dữ liệu
        return base.resolve("VideoDownloaderData");
    }

    /** Cấu hình riêng cho bản cài đặt, truyền dạng tham số dòng lệnh nên ưu tiên hơn application.yml */
    private static String[] buildArgs(String[] userArgs, int port, Path tools) throws IOException {
        Path driver = tools.resolve("playwright-driver");
        System.setProperty("playwright.cli.dir", driver.toString());

        Map<String, Object> p = new HashMap<>();
        p.put("server.port", port);
        p.put("server.address", "127.0.0.1");
        p.put("app.frontend-url", appUrl);
        p.put("app.cors-origins", appUrl);
        p.put("ytdlp.path", updater.executable());
        p.put("ytdlp.ffmpeg-path", tools.resolve("ffmpeg.exe"));
        p.put("ytdlp.js-runtime", "node:" + driver.resolve("node.exe"));
        p.put("site.profile-dir", dataDir.resolve("browser-profile"));
        p.put("downloader.history-file", dataDir.resolve("download-history.json"));
        p.put("downloader.upload-history-file", dataDir.resolve("upload-history.json"));
        p.put("youtube.credentials-file", findCredentials());
        p.put("youtube.tokens-dir", dataDir.resolve("tokens"));
        p.put("youtube.redirect-uri", appUrl + "/api/upload/oauth2callback");
        // Log cắt ở 100MB hoặc sang ngày mới, nén .gz, giữ 30 ngày
        p.put("logging.file.name", dataDir.resolve("logs").resolve("app.log"));
        p.put("logging.logback.rollingpolicy.max-file-size", "100MB");
        p.put("logging.logback.rollingpolicy.max-history", 30);
        p.put("logging.level.com.downloader", "INFO");

        return Stream.concat(
                p.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()),
                Stream.of(userArgs)).toArray(String[]::new);
    }

    /** Nhận cả tên gốc Google đặt (client_secret_xxx.json) để người dùng không phải đổi tên file */
    private static Path findCredentials() throws IOException {
        try (DirectoryStream<Path> found = Files.newDirectoryStream(dataDir, "client_secret*.json")) {
            for (Path f : found) return f;
        }
        return dataDir.resolve("client_secret.json");
    }

    private static int findFreePort() throws IOException {
        for (int port = FIRST_PORT; port <= LAST_PORT; port++) {
            if (canBind(port, null) && canBind(port, InetAddress.getByName("127.0.0.1"))) return port;
        }
        throw new IOException("Các cổng " + FIRST_PORT + "-" + LAST_PORT + " đều đang bị chiếm");
    }

    private static boolean canBind(int port, InetAddress address) {
        try (ServerSocket ignored = new ServerSocket(port, 1, address)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** App đang chạy rồi → chỉ mở lại giao diện (chờ nếu lần chạy đầu còn đang khởi động) */
    private static void openRunningInstance(Path portFile) throws Exception {
        for (int i = 0; i < 60; i++) {
            if (Files.exists(portFile)) {
                String port = Files.readString(portFile).trim();
                if (!port.isEmpty()) {
                    appUrl = "http://localhost:" + Integer.parseInt(port);
                    openBrowser();
                    return;
                }
            }
            Thread.sleep(500);
        }
    }

    private static void openBrowser() {
        try {
            Desktop.getDesktop().browse(URI.create(appUrl));
        } catch (Exception e) {
            log.warn("Không tự mở được trình duyệt: {}", e.getMessage());
            notify("Hãy tự mở trình duyệt và vào " + appUrl);
        }
    }

    // ─── Giao diện: màn hình chờ + khay hệ thống ─────────────────────────

    private static Image icon() throws IOException {
        try (InputStream in = DesktopLauncher.class.getResourceAsStream("/desktop/icon.png")) {
            return ImageIO.read(in);
        }
    }

    private static JWindow showSplash() throws Exception {
        JWindow window = new JWindow();
        Image image = icon().getScaledInstance(48, 48, Image.SCALE_SMOOTH);
        SwingUtilities.invokeAndWait(() -> {
            JLabel label = new JLabel("Đang khởi động " + APP_NAME + "...", new ImageIcon(image), JLabel.LEFT);
            label.setFont(new Font("Segoe UI", Font.PLAIN, 16));
            label.setIconTextGap(16);
            label.setOpaque(true);
            label.setBackground(Color.WHITE);
            label.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(0xD0D0D0)),
                    BorderFactory.createEmptyBorder(20, 24, 20, 32)));
            window.add(label);
            window.pack();
            window.setLocationRelativeTo(null);
            window.setAlwaysOnTop(true);
            window.setVisible(true);
        });
        return window;
    }

    private static void installTray() throws Exception {
        if (!SystemTray.isSupported()) return;
        PopupMenu menu = new PopupMenu();
        menu.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        menu.add(item("Mở giao diện", DesktopLauncher::openBrowser));
        menu.add(item("Mở thư mục dữ liệu", () -> openPath(dataDir)));
        menu.add(item("Xem log", () -> openPath(dataDir.resolve("logs"))));
        menu.add(item("Cập nhật yt-dlp", () -> {
            notify("Đang kiểm tra bản yt-dlp mới...");
            new Thread(() -> notify(updater.update()), "ytdlp-update").start();
        }));
        menu.addSeparator();
        menu.add(item("Thoát", DesktopLauncher::exit));

        trayIcon = new TrayIcon(icon(), APP_NAME + " - " + appUrl, menu);
        trayIcon.setImageAutoSize(true);
        trayIcon.addActionListener(e -> openBrowser());
        SystemTray.getSystemTray().add(trayIcon);
    }

    private static MenuItem item(String label, Runnable action) {
        MenuItem item = new MenuItem(label);
        item.addActionListener(e -> action.run());
        return item;
    }

    private static void openPath(Path dir) {
        try {
            Desktop.getDesktop().open(dir.toFile());
        } catch (IOException e) {
            log.warn("Không mở được thư mục {}: {}", dir, e.getMessage());
        }
    }

    private static void notify(String message) {
        if (trayIcon != null) trayIcon.displayMessage(APP_NAME, message, TrayIcon.MessageType.INFO);
    }

    private static void exit() {
        if (trayIcon != null) SystemTray.getSystemTray().remove(trayIcon);
        // Chụp danh sách trước khi tắt: tiến trình cha chết rồi thì không lần ra tiến trình con nữa
        List<ProcessHandle> children = ProcessHandle.current().descendants()
                .filter(DesktopLauncher::isWorkerProcess).toList();
        int code = SpringApplication.exit(context);
        children.forEach(ProcessHandle::destroyForcibly);
        System.exit(code);
    }

    /** Chỉ tắt công cụ đang tải / convert, không đụng tới cửa sổ Chrome của người dùng */
    private static boolean isWorkerProcess(ProcessHandle p) {
        String cmd = p.info().command().orElse("").toLowerCase(Locale.ROOT);
        return cmd.endsWith("yt-dlp.exe") || cmd.endsWith("ffmpeg.exe") || cmd.endsWith("node.exe");
    }
}
