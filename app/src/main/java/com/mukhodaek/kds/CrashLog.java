package com.mukhodaek.kds;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 오류 기록을 파일(crash.txt)로 남김 → 설정 화면 '최근 앱 오류 기록'에 표시 */
final class CrashLog {
    private CrashLog() {}

    static void write(Context ctx, String title, Throwable t) {
        try {
            StringWriter sw = new StringWriter();
            if (t != null) t.printStackTrace(new PrintWriter(sw));
            String trace = sw.toString();
            if (trace.length() > 2200) trace = trace.substring(0, 2200);
            String text = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(new Date())
                    + " · " + title + "\n"
                    + "기기: " + Build.MANUFACTURER + " " + Build.MODEL + " / Android " + Build.VERSION.RELEASE + "\n"
                    + trace;
            File f = new File(ctx.getFilesDir(), "crash.txt");
            try (FileOutputStream out = new FileOutputStream(f, false)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }
}
