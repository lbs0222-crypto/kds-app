package com.mukhodaek.kds.core;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** OKPOS 주방프린터 출력(ESC/POS) → 주문서 줄 목록 해석 (파이썬 버전과 같은 규칙) */
public final class TicketParser {
    private TicketParser() {}

    /** 정규식 만들기: \s 에 전각 공백(\u3000)·줄바꿈 없는 공백(\u00A0)도 포함.
     *  (안드로이드는 UNICODE_CHARACTER_CLASS 옵션을 지원하지 않아서 직접 넣음) */
    static Pattern rx(String re) {
        StringBuilder sb = new StringBuilder();
        boolean inClass = false;
        for (int i = 0; i < re.length(); i++) {
            char c = re.charAt(i);
            if (c == '\\' && i + 1 < re.length()) {
                char n = re.charAt(i + 1);
                if (n == 's') sb.append(inClass ? "\\s\\u00A0\\u3000" : "[\\s\\u00A0\\u3000]");
                else sb.append(c).append(n);
                i++;
                continue;
            }
            if (c == '[' && !inClass) inClass = true;
            else if (c == ']' && inClass) inClass = false;
            sb.append(c);
        }
        return Pattern.compile(sb.toString());
    }

    // ── ESC/POS 명령 파라미터 길이 ──
    private static final Map<Integer, Integer> ESC = new HashMap<>();
    private static final Map<Integer, Integer> GS = new HashMap<>();
    private static final Map<Integer, Integer> FS = new HashMap<>();

    static {
        int[][] esc = {{0x40, 0}, {0x32, 0}, {0x3C, 0}, {0x69, 0}, {0x6D, 0},
                {0x21, 1}, {0x45, 1}, {0x2D, 1}, {0x61, 1}, {0x64, 1}, {0x4A, 1}, {0x4D, 1},
                {0x47, 1}, {0x33, 1}, {0x74, 1}, {0x52, 1}, {0x56, 1}, {0x7B, 1}, {0x20, 1},
                {0x24, 2}, {0x5C, 2}, {0x70, 3}, {0x63, 2}};
        for (int[] e : esc) ESC.put(e[0], e[1]);
        int[][] gs = {{0x21, 1}, {0x42, 1}, {0x48, 1}, {0x66, 1}, {0x68, 1}, {0x77, 1}, {0x61, 1},
                {0x4C, 2}, {0x57, 2}, {0x24, 2}, {0x50, 2}};
        for (int[] e : gs) GS.put(e[0], e[1]);
        int[][] fs = {{0x26, 0}, {0x2E, 0}, {0x21, 1}, {0x43, 1}, {0x57, 1}, {0x53, 2}};
        for (int[] e : fs) FS.put(e[0], e[1]);
    }

    private static Charset cp949() {
        String[] names = {"x-windows-949", "MS949", "windows-949", "EUC-KR"};
        for (String n : names) {
            try { return Charset.forName(n); } catch (Exception ignored) {}
        }
        return Charset.forName("UTF-8");
    }

    private static final Charset CP949 = cp949();

    private static int b(byte[] raw, int i) { return raw[i] & 0xFF; }

    public static List<String> cleanEscpos(byte[] raw) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int i = 0, n = raw.length;
        while (i < n) {
            int c = b(raw, i);
            if (c == 0x1B && i + 1 < n) {
                int cmd = b(raw, i + 1);
                if (cmd == 0x2A && i + 4 < n) {
                    int m = b(raw, i + 2), dots = b(raw, i + 3) + b(raw, i + 4) * 256;
                    i += 5 + dots * ((m == 32 || m == 33) ? 3 : 1);
                } else {
                    Integer p = ESC.get(cmd);
                    i += 2 + (p == null ? 1 : p);
                }
            } else if (c == 0x1D && i + 1 < n) {
                int cmd = b(raw, i + 1);
                if (cmd == 0x56) {
                    int m = i + 2 < n ? b(raw, i + 2) : 0;
                    i += (m == 65 || m == 66) ? 4 : 3;
                } else if (cmd == 0x76 && i + 7 < n) {
                    int xl = b(raw, i + 4), xh = b(raw, i + 5), yl = b(raw, i + 6), yh = b(raw, i + 7);
                    i += 8 + (xl + xh * 256) * (yl + yh * 256);
                } else if (cmd == 0x28 && i + 4 < n) {
                    i += 5 + b(raw, i + 3) + b(raw, i + 4) * 256;
                } else if (cmd == 0x6B && i + 2 < n) {
                    int m = b(raw, i + 2);
                    if (m <= 6) {
                        int j = -1;
                        for (int k = i + 3; k < n; k++) if (raw[k] == 0) { j = k; break; }
                        i = j != -1 ? j + 1 : n;
                    } else {
                        i += 4 + (i + 3 < n ? b(raw, i + 3) : 0);
                    }
                } else {
                    Integer p = GS.get(cmd);
                    i += 2 + (p == null ? 1 : p);
                }
            } else if (c == 0x1C && i + 1 < n) {
                Integer p = FS.get(b(raw, i + 1));
                i += 2 + (p == null ? 1 : p);
            } else if (c == 0x0A || c >= 0x20) {
                out.write(c);
                i++;
            } else {
                i++;
            }
        }
        String text = new String(out.toByteArray(), CP949).replace("\uFFFD", "");
        List<String> lines = new ArrayList<>();
        for (String ln : text.split("\n")) {
            String t = strip(ln);
            if (!t.isEmpty()) lines.add(t);
        }
        return lines;
    }

    // ── 문자열 도우미 ──
    static boolean isWs(char c) { return Character.isWhitespace(c) || Character.isSpaceChar(c); }

    public static String strip(String s) {
        int a = 0, z = s.length();
        while (a < z && isWs(s.charAt(a))) a++;
        while (z > a && isWs(s.charAt(z - 1))) z--;
        return s.substring(a, z);
    }

    static final Pattern WS_RUN = rx("\\s+");

    static String collapse(String s) { return strip(WS_RUN.matcher(s).replaceAll(" ")); }

    static int toInt(String s) {
        String t = s.replace(",", "");
        boolean neg = t.startsWith("-");
        String digits = neg ? t.substring(1) : t;
        if (digits.isEmpty()) return 0;
        if (digits.length() > 9) return neg ? -1_000_000_000 : 1_000_000_000;
        int v = Integer.parseInt(digits);
        return neg ? -v : v;
    }

    static boolean containsAny(String s, String[] words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    // ── 규칙 ──
    static final String[] TAKEOUT = {"포장", "테이크아웃", "TAKEOUT", "Takeout", "배달", "배민", "쿠팡", "요기요", "땡겨요"};
    static final String[] IGNORE = {"테이블", "포장", "배달", "주문", "합계", "총액", "결제", "승인", "매장", "전화",
            "일시", "영수증", "---", "===", "부가세", "카드", "현금", "POS", "담당"};
    static final String[] INFO = {"테이블", "포장", "배달", "주문", "일시", "영수증", "번호", "POS", "담당", "합계", "총액", "총계", "총수량", "총금액",
            "수량", "구분", "결제", "승인", "전화", "주소", "요청", "---", "===", "***", "###", "매장", "No.", "NO."};

    static final Pattern CANCEL_MARK = rx("[\\[\\(<【]?\\s*(?:취소|CANCEL|Cancel)\\s*[\\]\\)>】]?");
    static final Pattern OKPOS_ITEM = rx("^(.+?)\\s+(-?\\d{1,3})\\s+(신규|추가|취소|변경|반품|서비스|포장|배달)$");   // 취소 전표는 -1 처럼 마이너스
    static final Pattern ITEM_PRICE = rx("^(.+?)\\s+(-?\\d+)\\s*(?:개|EA|ea)?\\s+(-?[\\d,]+)\\s*원?$");
    static final Pattern ITEM_QTY = rx("^(.+?)\\s+(-?\\d+)\\s*(?:개|EA|ea)?$");
    static final Pattern NUMSYM = rx("[\\d\\s:/.\\-#]+");
    static final Pattern INFO_SYM = rx("[\\d\\s:/.\\-#*=_~()\\[\\]]+");
    static final Pattern[] LOOSE = {
            rx("^(\\d{1,2})\\s*(?:개|EA|ea)?\\s+(.+)$"),
            rx("^(.+?)\\s*[xX×*]\\s*(\\d{1,2})\\s*(?:개|EA|ea)?$"),
            rx("^(.+?)\\s*(\\d{1,2})\\s*(?:개|EA|ea)$")};
    static final int[][] LOOSE_IDX = {{2, 1}, {1, 2}, {1, 2}};
    static final Pattern LOOSE_BAD_NAME = rx("[\\d\\s,원]+");
    static final Pattern TABLE_LINE = rx("^([^\\s\\[\\]:]{1,10}-[^\\s\\[\\]:\\d]{0,6}\\d{1,4})$");   // 기본-7, 기본-포장1
    static final Pattern DATE_LIKE = rx("^\\d{4}[-./]\\d{1,2}");
    static final Pattern ORDER_NO = rx("주문\\s*번호\\]?\\s*:?\\s*(\\d+)");
    static final Pattern SEP_LINE = rx("[\\-=*_~.#\\s]+");
    static final Pattern DATE_LINE = rx("\\d{4}[-./]\\d{1,2}[-./]\\d{1,2}.*");
    static final Pattern REQ = rx("요청|메모|비고|특이|참고|※|빼고|빼주|덜\\s|많이|추가로|따로");

    static Map<String, Object> item(String name, int qty, int amount, boolean cancel, String kind) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("qty", (long) qty);
        m.put("amount", (long) amount);
        m.put("cancel", cancel);
        if (kind != null) m.put("kind", kind);
        return m;
    }

    static Map<String, Object> parseLineItem(String line) {
        Matcher m = OKPOS_ITEM.matcher(line);
        if (m.matches()) {
            int q = toInt(m.group(2));
            if (strip(m.group(1)).length() >= 1 && Math.abs(q) > 0 && Math.abs(q) < 1000) {
                String kind = m.group(3);
                return item(strip(m.group(1)), Math.abs(q), 0, kind.equals("취소") || kind.equals("반품") || q < 0, kind);
            }
        }
        boolean isCancel = CANCEL_MARK.matcher(line).find();
        if (isCancel) line = collapse(CANCEL_MARK.matcher(line).replaceAll(" "));
        if (containsAny(line, IGNORE)) return null;
        m = ITEM_PRICE.matcher(line);
        if (m.matches()) {
            String name = strip(m.group(1));
            int q = toInt(m.group(2));
            int amt = Math.abs(toInt(m.group(3)));
            if (name.length() >= 2 && Math.abs(q) > 0 && Math.abs(q) < 100)
                return item(name, Math.abs(q), amt, isCancel || q < 0, null);
        }
        m = ITEM_QTY.matcher(line);
        if (m.matches()) {
            String name = strip(m.group(1));
            int q = toInt(m.group(2));
            if (name.length() >= 2 && Math.abs(q) > 0 && Math.abs(q) < 100 && !NUMSYM.matcher(name).matches())
                return item(name, Math.abs(q), 0, isCancel || q < 0, null);
        }
        return null;
    }

    static boolean isInfoLine(String line) {
        if (containsAny(line, INFO)) return true;
        if (INFO_SYM.matcher(line).matches()) return true;
        return line.length() < 2;
    }

    static Map<String, Object> parseLoose(String line) {
        boolean isCancel = CANCEL_MARK.matcher(line).find();
        String s = collapse(CANCEL_MARK.matcher(line).replaceAll(" "));
        for (int k = 0; k < LOOSE.length; k++) {
            Matcher m = LOOSE[k].matcher(s);
            if (!m.matches()) continue;
            String name = m.group(LOOSE_IDX[k][0]);
            if (strip(name).length() >= 2 && !LOOSE_BAD_NAME.matcher(name).matches()) {
                int q = toInt(m.group(LOOSE_IDX[k][1]));
                if (q > 0 && q < 100) return item(strip(name), q, 0, isCancel, null);
            }
        }
        return null;
    }

    static boolean shouldHide(String line) {
        String compact = line.replace(" ", "");
        return compact.equals("[주문서]") || compact.equals("주문서") || compact.startsWith("메뉴명")
                || ORDER_NO.matcher(line).find() || TABLE_LINE.matcher(line).matches()
                || SEP_LINE.matcher(line).matches() || DATE_LINE.matcher(line).matches();
    }

    /** [테이블 이름, 주문번호] */
    public static String[] extractMeta(List<String> lines) {
        String table = "", orderNo = "";
        for (String ln : lines) {
            if (table.isEmpty() && TABLE_LINE.matcher(ln).matches() && !DATE_LIKE.matcher(ln).find()) table = ln;
            Matcher m = ORDER_NO.matcher(ln);
            if (orderNo.isEmpty() && m.find()) orderNo = m.group(1);
        }
        return new String[]{table, orderNo};
    }

    static final Pattern QTY_KIND_ONLY = rx("^(-?\\d{1,3})\\s+(신규|추가|취소|변경|반품|서비스|포장|배달)$");   // 포장 주문은 구분에 '포장'
    static final Pattern KIND_ONLY = rx("^(신규|추가|취소|변경|반품|서비스)$");

    static final String[] STRICT_INFO = {"테이블", "주문", "일시", "영수증", "번호", "POS", "담당", "합계", "총액", "결제", "승인", "전화", "주소"};
    static final String[] MARKER_LINES = {"포장", "[포장]", "매장", "[매장]", "배달", "[배달]", "테이크아웃"};

    /** OKPOS 주방주문서 형식인지 (메뉴 줄이 '이름 수량 구분'으로 끝남) */
    static boolean isOkposFormat(List<String> lines) {
        for (String l : lines) {
            if (OKPOS_ITEM.matcher(l).matches() || QTY_KIND_ONLY.matcher(l).matches()) return true;
            if (l.contains("수량") && l.contains("구분")) return true;
        }
        return false;
    }

    /** 수량/구분이 없는 이름 조각인지 (머리글·요청사항·메뉴 줄은 제외) */
    static boolean isFragment(String ln, boolean okpos, boolean inBody) {
        if (shouldHide(ln) || REQ.matcher(ln).find() || OKPOS_ITEM.matcher(ln).matches()) return false;
        if (okpos) {   // OKPOS 형식: '수량 구분'으로 안 끝나는 줄 = 이름 조각 (예: "새우튀김 5", "포장용 초장")
            if (ln.contains(":")) return false;
            String compact = ln.replace(" ", "");
            for (String m : MARKER_LINES) if (compact.equals(m)) return false;
            return inBody || !containsAny(ln, STRICT_INFO);   // '메뉴명' 머리줄 아래는 전부 메뉴 영역
        }
        return !(isInfoLine(ln) || parseLineItem(ln) != null || parseLoose(ln) != null);
    }

    /** 메뉴 이름이 길어서 여러 줄로 찍힌 것을 한 줄로 합침
     *  "무늬오징어소금김밥" + "2 신규"         → "무늬오징어소금김밥 2 신규"
     *  "오늘의산지직송곰치탕" + "(지리) 1 추가" → "오늘의산지직송곰치탕(지리) 1 추가" */
    static List<String> mergeWrapped(List<String> lines) {
        boolean okpos = isOkposFormat(lines);
        List<String> out = new ArrayList<>();
        boolean inBody = false;
        for (String ln : lines) {
            if (ln.replace(" ", "").startsWith("메뉴명")) inBody = true;
            if (!out.isEmpty() && (QTY_KIND_ONLY.matcher(ln).matches() || KIND_ONLY.matcher(ln).matches())
                    && isFragment(out.get(out.size() - 1), okpos, inBody)) {
                out.set(out.size() - 1, out.get(out.size() - 1) + " " + ln);
                continue;
            }
            if (OKPOS_ITEM.matcher(ln).matches()) {
                int k = 0;
                while (k < 2 && out.size() > k && isFragment(out.get(out.size() - 1 - k), okpos, inBody)) k++;
                if (k > 0) {
                    StringBuilder head = new StringBuilder();
                    for (int j = out.size() - k; j < out.size(); j++) head.append(out.get(j));
                    for (int j = 0; j < k; j++) out.remove(out.size() - 1);
                    ln = head + ln;
                }
            }
            out.add(ln);
        }
        return out;
    }

    public static List<Object> buildOrderLines(List<String> lines) {
        List<Object> out = new ArrayList<>();
        for (String ln : mergeWrapped(lines)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("text", ln);
            if (shouldHide(ln)) {
                row.put("item", null);
                row.put("checked", false);
                row.put("hide", true);
                out.add(row);
                continue;
            }
            Map<String, Object> it = parseLineItem(ln);
            boolean info = isInfoLine(ln);
            if (it == null && !info) it = parseLoose(ln);
            row.put("item", it);
            row.put("checked", false);
            if (it == null && REQ.matcher(ln).find()) {
                row.put("req", true);
                out.add(row);
                continue;
            }
            if (it == null && !info) {
                row.put("check", true);
                row.put("cancel", CANCEL_MARK.matcher(ln).find());
            }
            out.add(row);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public static String detectOrderType(List<String> lines, List<Object> sLines) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object r : sLines) {
            Object it = ((Map<String, Object>) r).get("item");
            if (it != null) items.add((Map<String, Object>) it);
        }
        if (!items.isEmpty()) {
            boolean all = true;
            for (Map<String, Object> it : items) if (!Boolean.TRUE.equals(it.get("cancel"))) { all = false; break; }
            if (all) return "cancel";
            for (Map<String, Object> it : items) {          // 구분 칸이 '포장'
                String k = String.valueOf(it.get("kind"));
                if (k.equals("포장") || k.equals("배달")) return "takeout";
            }
        }
        StringBuilder sb = new StringBuilder();   // 메뉴 이름(예: 포장용 초장)은 빼고 판단
        for (Object r : sLines) {
            Map<String, Object> m = (Map<String, Object>) r;
            if (m.get("item") == null) sb.append(m.get("text")).append(' ');
        }
        if (containsAny(sb.toString(), TAKEOUT)) return "takeout";
        return "table";
    }
}
