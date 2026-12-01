import com.mukhodaek.kds.core.Kds;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 컴퓨터에서 앱 핵심 기능을 시험하는 실행기 (앱 빌드에는 포함되지 않음)
 *  사용법: java DesktopMain <index.html> <저장폴더> [웹포트] */
public class DesktopMain {
    public static void main(String[] args) throws Exception {
        String html = new String(Files.readAllBytes(new File(args[0]).toPath()), StandardCharsets.UTF_8);
        int webPort = args.length > 2 ? Integer.parseInt(args[2]) : 8080;
        Kds kds = new Kds(new File(args[1]), html, webPort);
        kds.setListener(o -> System.out.println("[주문 수신] #" + ((Number) o.get("id")).longValue() + " (" + o.get("type") + ")"));
        final java.io.PrintStream voiceLog = new java.io.PrintStream(new java.io.FileOutputStream(new File(args[1], "voice.log"), true), true, "UTF-8");
        kds.setSpeaker(new Kds.Speaker() {   // 시험용: 소리 대신 파일에 기록
            public boolean speak(String text, float rate) { voiceLog.println("[" + rate + "] " + text); return true; }
            public String status() { return "ok"; }
        });
        kds.start();
        System.out.println("KDS desktop test: web " + webPort + ", printer " + kds.port());
        Thread.sleep(Long.MAX_VALUE);
    }
}
