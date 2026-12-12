package com.mukhodaek.kds.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 태블릿 화면(웹뷰)과 다른 기기가 접속하는 아주 작은 웹 서버 (기본 8080) */
class WebServer {
    private final Kds kds;
    private final int port;
    private volatile ServerSocket ss;
    private volatile boolean running;
    private final ExecutorService pool = Executors.newFixedThreadPool(8);

    WebServer(Kds kds, int port) {
        this.kds = kds;
        this.port = port;
    }

    void start() {
        running = true;
        Thread t = new Thread(this::loop, "kds-web");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        ServerSocket s = ss;
        if (s != null) try { s.close(); } catch (IOException ignored) {}
    }

    private void loop() {
        while (running) {
            try (ServerSocket s = new ServerSocket()) {
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(port));
                ss = s;
                while (running) {
                    final Socket c = s.accept();
                    pool.execute(() -> handle(c));
                }
            } catch (IOException e) {
                if (!running) return;
                try { Thread.sleep(2000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private void handle(Socket c) {
        try {
            c.setSoTimeout(15000);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int state = 0;
            while (head.size() < 65536) {
                int b = in.read();
                if (b < 0) break;
                head.write(b);
                if (b == '\r' && (state == 0 || state == 2)) state++;
                else if (b == '\n' && (state == 1 || state == 3)) state++;
                else state = 0;
                if (state == 4) break;
            }
            String h = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] lines = h.split("\r\n");
            if (lines.length == 0 || lines[0].isEmpty()) { c.close(); return; }
            String[] first = lines[0].split(" ");
            if (first.length < 2) { c.close(); return; }
            String method = first[0].toUpperCase(Locale.ROOT);
            String path = first[1];
            String query = "";
            int q = path.indexOf('?');
            if (q >= 0) {
                query = path.substring(q + 1);
                path = path.substring(0, q);
            }
            int len = 0;
            for (int i = 1; i < lines.length; i++) {
                int k = lines[i].indexOf(':');
                if (k > 0 && lines[i].substring(0, k).trim().equalsIgnoreCase("content-length")) {
                    try { len = Integer.parseInt(lines[i].substring(k + 1).trim()); } catch (Exception ignored) {}
                }
            }
            String body = "";
            byte[] raw = new byte[0];
            if (len > 0 && len < 10_000_000) {   // 사진 업로드 때문에 10MB까지
                byte[] bb = new byte[len];
                int off = 0;
                while (off < len) {
                    int r = in.read(bb, off, len - off);
                    if (r < 0) break;
                    off += r;
                }
                raw = off == len ? bb : java.util.Arrays.copyOf(bb, off);
                body = new String(raw, StandardCharsets.UTF_8);
            }
            Kds.Resp resp;
            if (method.equals("GET") || method.equals("HEAD")) resp = kds.get(path, query);
            else if (method.equals("POST") && path.equals("/api/bg")) resp = kds.postBinary(path, raw);
            else if (method.equals("POST")) resp = kds.post(path, query, body);
            else resp = Kds.notFound();
            OutputStream out = c.getOutputStream();
            String status = resp.status == 200 ? "200 OK" : resp.status + " Not Found";
            String hdr = "HTTP/1.1 " + status + "\r\n"
                    + "Content-Type: " + resp.type + "\r\n"
                    + "Content-Length: " + resp.body.length + "\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
            if (!method.equals("HEAD")) out.write(resp.body);
            out.flush();
        } catch (Exception ignored) {
        } finally {
            try { c.close(); } catch (IOException ignored) {}
        }
    }
}
