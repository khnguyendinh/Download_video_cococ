package com.downloader;

import com.downloader.desktop.DesktopLauncher;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync
public class DownloaderApplication {
    public static void main(String[] args) {
        // Bản cài đặt .exe chạy với -Dapp.desktop=true; chạy bằng mvn / java -jar thì như cũ
        if (Boolean.getBoolean("app.desktop")) {
            DesktopLauncher.launch(args);
        } else {
            SpringApplication.run(DownloaderApplication.class, args);
        }
    }
}
