package com.mukhodaek.kds;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** 주문 화면: 전체화면 + 화면 꺼짐 방지 + 웹뷰로 주문서 표시 */
public class MainActivity extends Activity {
    private String URL = "http://127.0.0.1:" + KdsService.WEB_PORT + "/?app=1";
    private WebView web;
    private android.webkit.ValueCallback<Uri[]> fileCallback;   // 대기화면 사진 고르기
    private static final int PICK_PHOTO = 42;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        KdsService.start(this);
        // 태블릿마다 체크/완료를 따로 저장: 이 기기 고유 ID를 화면 주소에 붙임
        try {
            String aid = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
            if (aid != null && !aid.isEmpty()) URL += "&dev=a" + aid.replaceAll("[^A-Za-z0-9]", "");
        } catch (Exception ignored) {
        }

        createWebView();
        handler.postDelayed(() -> web.loadUrl(URL), 700);
        hideSystemUi();
        handler.postDelayed(this::askPermissionsOnce, 2500);
    }

    /** 주문 화면(웹뷰) 만들기. 웹뷰가 죽으면 앱을 끄지 않고 새로 만듦 */
    @SuppressLint("SetJavaScriptEnabled")
    private void createWebView() {
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#1d3b45"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);   // 터치 없이도 알림음
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setTextZoom(100);
        web.setWebChromeClient(new WebChromeClient() {   // 알림창(alert/confirm) 표시 + 사진 고르기
            @Override
            public boolean onShowFileChooser(WebView v, android.webkit.ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("image/*");
                    startActivityForResult(Intent.createChooser(i, "대기화면 사진 고르기"), PICK_PHOTO);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) handler.postDelayed(() -> { if (web != null) web.loadUrl(URL); }, 1500);
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                CrashLog.write(MainActivity.this, "화면(웹뷰) 오류로 화면을 다시 띄움 (crash=" + detail.didCrash() + ")", null);
                try {
                    if (web != null) {
                        ((android.view.ViewGroup) web.getParent()).removeView(web);
                        web.destroy();
                    }
                } catch (Exception ignored) {
                }
                web = null;
                handler.postDelayed(() -> {
                    createWebView();
                    handler.postDelayed(() -> { if (web != null) web.loadUrl(URL); }, 500);
                }, 300);
                return true;   // 앱은 계속 실행
            }
        });
        setContentView(web);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_PHOTO && fileCallback != null) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) result = new Uri[]{data.getData()};
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        KdsService.start(this);
        hideSystemUi();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemUi() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    /** 처음 한 번: 알림 권한, 배터리 최적화 제외, 재부팅 시 화면 자동 열기(다른 앱 위에 표시) */
    private void askPermissionsOnce() {
        SharedPreferences p = getSharedPreferences("kds", MODE_PRIVATE);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName()) && !p.getBoolean("asked_battery", false)) {
            p.edit().putBoolean("asked_battery", true).apply();
            new AlertDialog.Builder(this)
                    .setTitle("앱이 꺼지지 않게 설정")
                    .setMessage("영업 중에 앱이 저절로 꺼지지 않도록 '배터리 사용량 최적화'에서 빼야 해요.\n\n다음 화면에서 [허용]을 눌러 주세요.")
                    .setPositiveButton("다음", (d, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception ignored) {
                        }
                    })
                    .setNegativeButton("나중에", null)
                    .show();
            return;
        }
        if (!Settings.canDrawOverlays(this) && !p.getBoolean("asked_overlay", false)) {
            p.edit().putBoolean("asked_overlay", true).apply();
            new AlertDialog.Builder(this)
                    .setTitle("태블릿 켜면 화면 자동으로 열기")
                    .setMessage("태블릿을 껐다 켰을 때 주문 화면이 저절로 열리게 하려면 '다른 앱 위에 표시'를 허용해야 해요.\n\n다음 화면에서 [주방모니터]를 찾아 켜 주세요. (안 해도 주문 받기는 자동으로 시작돼요)")
                    .setPositiveButton("다음", (d, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception ignored) {
                        }
                    })
                    .setNegativeButton("나중에", null)
                    .show();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        new AlertDialog.Builder(this)
                .setTitle("주방모니터 종료")
                .setMessage("완전히 종료하면 주문을 받을 수 없어요.\n\n화면만 닫고 주문은 계속 받으려면 [화면만 닫기]를 누르세요.")
                .setPositiveButton("화면만 닫기", (d, w) -> moveTaskToBack(true))
                .setNegativeButton("완전히 종료", (d, w) -> {
                    KdsService.stop(this);
                    finishAndRemoveTask();
                })
                .setNeutralButton("취소", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
