# 주방모니터 (KDS) 안드로이드 앱

OKPOS 주방프린터 출력을 태블릿에서 직접 받아 주문서로 보여주는 앱입니다.

- 포스 주방프린터 설정: **태블릿 IP / 포트 9100**
- 태블릿을 켜면 주문 받기가 자동으로 시작됩니다.
- 같은 와이파이의 다른 기기: `http://태블릿IP:8080`

## 설치
[최신 APK 다운로드](https://github.com/lbs0222-crypto/kds-app/releases/latest/download/kds.apk)

## 구조
- `app/src/main/java/com/mukhodaek/kds/core` : 주문서 해석, 주방프린터 수신, 웹 서버 (순수 자바)
- `app/src/main/assets/index.html` : 주문 화면
- `tools/DesktopMain.java` : 컴퓨터에서 핵심 기능 시험용
