import com.mukhodaek.kds.core.TicketParser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 시험: 주문서 줄 묶음(파일, 빈 줄로 구분)을 해석해 메뉴 결과를 출력 */
public class WrapTest {
    @SuppressWarnings("unchecked")
    public static void main(String[] a) throws Exception {
        List<String> all = Files.readAllLines(Paths.get(a[0]), StandardCharsets.UTF_8);
        PrintStream out = new PrintStream(new FileOutputStream(a[1]), true, "UTF-8");
        List<String> cur = new ArrayList<>();
        all.add("");
        for (String ln : all) {
            if (ln.isEmpty()) {
                if (!cur.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (Object r : TicketParser.buildOrderLines(cur)) {
                        Map<String, Object> m = (Map<String, Object>) r;
                        if (Boolean.TRUE.equals(m.get("hide"))) continue;
                        Map<String, Object> it = (Map<String, Object>) m.get("item");
                        sb.append(it != null ? it.get("name") + "|" + it.get("qty") : "TXT:" + m.get("text")).append(" ; ");
                    }
                    out.println(sb);
                }
                cur = new ArrayList<>();
            } else cur.add(ln);
        }
    }
}
