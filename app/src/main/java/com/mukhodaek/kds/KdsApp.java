package com.mukhodaek.kds;

import android.app.Application;

/** 앱이 비정상 종료되면 이유를 기록해 둠 (다음에 켰을 때 설정 화면에서 확인) */
public class KdsApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            CrashLog.write(this, "앱 종료 오류 (" + thread.getName() + ")", e);
            if (prev != null) prev.uncaughtException(thread, e);
        });
    }
}
