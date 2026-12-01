package com.mukhodaek.kds;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;

import com.mukhodaek.kds.core.Kds;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** 화면이 꺼져 있어도 주방프린터 주문을 계속 받는 백그라운드 서비스 */
public class KdsService extends Service {
    public static final int WEB_PORT = 8080;
    private static final String CHANNEL = "kds_running";
    private static Kds kds;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private volatile String ttsStatus = "음성 준비 중이에요. 잠시 후 다시 눌러 주세요.";
    private final Handler main = new Handler(Looper.getMainLooper());

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, KdsService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) {
        }
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, KdsService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        goForeground();
        if (kds == null) {
            kds = new Kds(getFilesDir(), loadHtml(), WEB_PORT);
            kds.start();
        }
        setupVoice();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kds:receiver");
            wakeLock.acquire();
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kds:wifi");
            wifiLock.acquire();
        } catch (Exception ignored) {
        }
    }

    /** 태블릿에 들어 있는 한국어 음성(TTS)으로 주문을 읽어줌 */
    private void setupVoice() {
        try {
            tts = new TextToSpeech(getApplicationContext(), status -> {
                if (status != TextToSpeech.SUCCESS) {
                    ttsStatus = "이 태블릿에서는 음성 기능을 쓸 수 없어요.";
                    return;
                }
                int r = tts.setLanguage(Locale.KOREAN);
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    ttsStatus = "태블릿에 한국어 음성이 없어요. 설정 → 일반 → 텍스트 음성 변환에서 한국어를 설치해 주세요.";
                } else {
                    ttsReady = true;
                    ttsStatus = "ok";
                }
            });
        } catch (Exception e) {
            ttsStatus = "이 태블릿에서는 음성 기능을 쓸 수 없어요.";
        }
        if (kds != null) {
            kds.setSpeaker(new Kds.Speaker() {
                @Override
                public boolean speak(String text, float rate) {
                    if (!ttsReady || tts == null || text == null || text.isEmpty()) return false;
                    final float r = (rate < 0.5f || rate > 2f) ? 1f : rate;
                    // 화면 알림음(딩동댕)이 먼저 울리고 나서 읽도록 살짝 늦게
                    main.postDelayed(() -> {
                        try {
                            tts.setSpeechRate(r);
                            tts.speak(text, TextToSpeech.QUEUE_ADD, null, "kds" + System.nanoTime());
                        } catch (Throwable t) {
                            CrashLog.write(KdsService.this, "음성 재생 오류", t);
                        }
                    }, 900);
                    return true;
                }

                @Override
                public String status() {
                    return ttsStatus;
                }
            });
        }
    }

    private void goForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "주방모니터 실행 중", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification n = nb.setContentTitle("주방모니터 실행 중")
                .setContentText("주문을 받고 있어요 · 눌러서 화면 열기")
                .setSmallIcon(R.drawable.ic_stat)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    private String loadHtml() {
        try (InputStream in = getAssets().open("index.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int r;
            while ((r = in.read(b)) > 0) out.write(b, 0, r);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "<h1>index.html 없음</h1>";
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        try {
            if (tts != null) tts.shutdown();
        } catch (Exception ignored) {
        }
        if (kds != null) {
            kds.stop();
            kds = null;
        }
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
