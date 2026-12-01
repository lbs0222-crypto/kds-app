package com.mukhodaek.kds;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/** 태블릿을 켜거나 앱이 업데이트되면 주문 받기를 자동으로 시작 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        KdsService.start(ctx);
        // '다른 앱 위에 표시'가 허용돼 있으면 주문 화면도 자동으로 열기
        if (Settings.canDrawOverlays(ctx)) {
            try {
                Intent i = new Intent(ctx, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {
            }
        }
    }
}
