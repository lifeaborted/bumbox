// src/main/java/com/customdiscs/services/LocalOAuthServer.java
package com.customdiscs.services;

import com.sun.net.httpserver.HttpServer;
import net.minecraft.Util;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class LocalOAuthServer {
    public static CompletableFuture<String> awaitYandexToken(String clientId) throws IOException {
        CompletableFuture<String> future = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();

        server.createContext("/callback", ex -> {
            String html = "<html><body><script>" +
                "const p=new URLSearchParams(location.hash.slice(1));" +
                "fetch('/token?value='+encodeURIComponent(p.get('access_token')||'')).then(()=>window.close());" +
                "</script>Авторизация завершена, можно вернуться в Minecraft.</body></html>";
            byte[] b = html.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });

        server.createContext("/token", ex -> {
            String q = ex.getRequestURI().getRawQuery();
            String raw = (q != null && q.startsWith("value=")) ? q.substring(6) : "";
            String token = URLDecoder.decode(raw, StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, 0);
            ex.close();
            server.stop(0);
            future.complete(token);
        });

        server.start();
        // Автозакрытие сервера через 3 минуты, если пользователь закрыл браузер
        CompletableFuture.delayedExecutor(3, TimeUnit.MINUTES).execute(() -> {
            if (!future.isDone()) {
                server.stop(0);
                future.complete("");
            }
        });

        String url = "https://oauth.yandex.ru/authorize?response_type=token&client_id=" + clientId
            + "&redirect_uri=http://127.0.0.1:" + port + "/callback";
        Util.getPlatform().openUri(url);
        return future;
    }
}
