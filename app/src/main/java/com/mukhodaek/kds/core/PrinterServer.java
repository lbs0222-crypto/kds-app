package com.mukhodaek.kds.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

/** OKPOS 주방프린터(네트워크 프린터, 기본 9100) 역할. 포트가 막혀 있으면 5초마다 다시 시도 */
class PrinterServer {
    private final Kds kds;
    volatile String error = "";
    private volatile ServerSocket ss;
    private volatile Thread thread;
    private volatile int generation = 0;

    PrinterServer(Kds kds) { this.kds = kds; }

    synchronized void start(final int port, final String bindIp, final int forwardPort) {
        stop();
        final int gen = ++generation;
        error = "";
        Thread t = new Thread(() -> run(gen, port, bindIp, forwardPort), "kds-printer");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    synchronized void stop() {
        generation++;
        ServerSocket s = ss;
        ss = null;
        if (s != null) try { s.close(); } catch (IOException ignored) {}
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private void run(int gen, int port, String bindIp, int forwardPort) {
        while (gen == generation) {
            ServerSocket s = null;
            try {
                s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(InetAddress.getByName(bindIp), port));
            } catch (IOException e) {
                if (s != null) try { s.close(); } catch (IOException ignored) {}
                error = "주문 수신 안 됨: 포트 " + port + "번을 다른 앱(EPRINTER 등)이 쓰고 있어요. "
                        + "그 앱을 강제 중지하면 자동으로 다시 연결돼요.";
                try { Thread.sleep(5000); } catch (InterruptedException ie) { return; }
                continue;
            }
            if (gen != generation) {
                try { s.close(); } catch (IOException ignored) {}
                return;
            }
            ss = s;
            error = "";
            try {
                while (gen == generation && !s.isClosed()) {
                    Socket c = s.accept();
                    handle(c, forwardPort);   // 들어온 순서대로 하나씩 처리
                }
            } catch (IOException e) {
                // 닫힘 → 세대가 같으면 다시 열기
            } finally {
                try { s.close(); } catch (IOException ignored) {}
            }
            if (gen == generation) {
                try { Thread.sleep(1000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private void handle(Socket c, int forwardPort) {
        kds.lastPosTs = System.currentTimeMillis();
        try { kds.lastPosIp = c.getInetAddress().getHostAddress(); } catch (Exception ignored) {}
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try {
            c.setSoTimeout(2000);   // POS가 연결을 안 끊어도 2초 뒤 처리
            InputStream in = c.getInputStream();
            byte[] b = new byte[4096];
            while (true) {
                int r = in.read(b);
                if (r < 0) break;
                buf.write(b, 0, r);
            }
        } catch (SocketTimeoutException ignored) {
        } catch (IOException ignored) {
        } finally {
            try { c.close(); } catch (IOException ignored) {}
        }
        byte[] data = buf.toByteArray();
        if (data.length == 0) return;
        if (forwardPort > 0) {
            try (Socket f = new Socket()) {
                f.connect(new InetSocketAddress("127.0.0.1", forwardPort), 3000);
                OutputStream out = f.getOutputStream();
                out.write(data);
                out.flush();
            } catch (IOException ignored) {}
        }
        try {
            kds.onPrinterData(data);
        } catch (Throwable t) {         // 어떤 오류가 나도 수신은 계속
            kds.lastError = String.valueOf(t);
        }
    }
}
