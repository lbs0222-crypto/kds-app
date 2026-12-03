package com.mukhodaek.kds.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 주문 → 음성 안내 문장 (화면 쪽 buildAnnounce 와 같은 규칙)
 *  예) "테이블 7번. 숙성회 1개, 공기밥 2개" / "취소. 기본 7번. 매운탕(대) 1개" */
@SuppressWarnings("unchecked")
public final class Announce {
    private Announce() {}

    private static final Pattern PLACE = Pattern.compile("^(.+?)-(\\D*)(\\d+)$");   // 기본-7 → 테이블 7번, 기본-포장1 → 포장 1번

    static String placeName(String t) {
        if (t == null) return "";
        Matcher m = PLACE.matcher(t);
        return m.matches() ? (m.group(2).isEmpty() ? "테이블" : m.group(2)) + " " + m.group(3) + "번" : t;   // 테이블 7번, 포장 1번
    }

    private static String menuText(List<Map<String, Object>> list) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(6, list.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(", ");
            Map<String, Object> it = list.get(i);
            sb.append(Kds.str(it.get("name"))).append(' ').append(Kds.num(it.get("qty"), 1)).append("개");
        }
        if (list.size() > 6) sb.append(", 외 ").append(list.size() - 6).append("개");
        return sb.toString();
    }

    private static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(". ");
            sb.append(p);
        }
        return sb.toString();
    }

    public static String build(Map<String, Object> order, String mode) {
        boolean full = !"short".equals(mode);
        String place = placeName(Kds.str(order.get("table")));
        String type = Kds.str(order.get("type"));
        List<Object> lines = (List<Object>) order.get("lines");
        List<Map<String, Object>> items = new ArrayList<>();
        List<Map<String, Object>> extra = new ArrayList<>();
        boolean req = false;
        for (Object o : lines) {
            Map<String, Object> l = (Map<String, Object>) o;
            if (Kds.truthy(l.get("hide"))) continue;
            Object it = l.get("item");
            if (it instanceof Map) {
                if (!Kds.truthy(((Map<String, Object>) it).get("voided"))) items.add((Map<String, Object>) it);
            }
            else if (Kds.truthy(l.get("check")) && !Kds.truthy(l.get("cancel"))) {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("name", l.get("text"));
                x.put("qty", 1L);
                extra.add(x);
            }
            if (Kds.truthy(l.get("req"))) req = true;
        }
        if ("cancel".equals(type)) {
            List<Map<String, Object>> c = new ArrayList<>();
            for (Map<String, Object> it : items) if (Kds.truthy(it.get("cancel"))) c.add(it);
            return join("취소", place, full ? menuText(c) : "");
        }
        List<Map<String, Object>> cook = new ArrayList<>();
        for (Map<String, Object> it : items) if (!Kds.truthy(it.get("cancel"))) cook.add(it);
        boolean allAdd = !cook.isEmpty();
        for (Map<String, Object> it : cook) if (!"추가".equals(Kds.str(it.get("kind")))) { allAdd = false; break; }
        String head = "takeout".equals(type) ? "포장 주문" : (allAdd ? "추가 주문" : "");   // 새 주문은 멘트 없이
        List<Map<String, Object>> all = new ArrayList<>(cook);
        all.addAll(extra);
        return join(head, place, full ? menuText(all) : "", req ? "요청사항 있어요" : "");
    }

    public static String sample(String mode) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("type", "table");
        o.put("table", "기본-7");
        List<Object> lines = new ArrayList<>();
        lines.add(TicketParser.buildOrderLines(java.util.Arrays.asList("숙성회 1 신규", "공기밥 2 신규")).get(0));
        lines.add(TicketParser.buildOrderLines(java.util.Arrays.asList("공기밥 2 신규")).get(0));
        o.put("lines", lines);
        return build(o, mode);
    }
}
