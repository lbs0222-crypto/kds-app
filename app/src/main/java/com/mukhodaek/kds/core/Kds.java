package com.mukhodaek.kds.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 주방모니터 본체: 주문 보관 + 주방프린터 수신 + 웹 화면 서버 */
@SuppressWarnings("unchecked")
public class Kds {
    public interface Listener { void onNewOrder(Map<String, Object> order); }

    /** 음성 안내를 실제로 읽어주는 쪽 (안드로이드 TTS). 없으면 화면(브라우저)이 읽음 */
    public interface Speaker {
        boolean speak(String text, float rate);
        String status();   // "ok" 또는 안내 문구
    }

    private final File dir;
    private final String html;
    private final int webPort;
    private final File configFile, ordersFile, itemsFile, bgFile;
    /** 오늘 품목별 수량 {date, orders, menus:{이름: 수량}} — 새벽 5시 기준으로 하루가 바뀜 */
    private Map<String, Object> itemStats;

    private Map<String, Object> config;
    private List<Object> orders = new ArrayList<>();          // 들어온 주문 (모든 태블릿 공통, 12시간 보관)
    /** 태블릿별 상태: dev → {checked: {"주문id:줄번호": true}, done: {"주문id": 완료시각}, seen: 마지막 접속} */
    private Map<String, Object> devices = new LinkedHashMap<>();
    private List<Object> legacyDone = new ArrayList<>();      // 예전 버전에서 완료됐던 주문 id
    private static final long KEEP_MS = 12L * 60 * 60 * 1000;     // 주문 보관 12시간
    private static final long NEW_DEV_HIDE_MS = 60L * 60 * 1000;  // 새 태블릿은 1시간 넘은 주문은 완료로 시작
    private long seq = 1;

    private final PrinterServer printer = new PrinterServer(this);
    private final WebServer web;
    private volatile String localIp = "127.0.0.1";
    private volatile long ipCheckedAt = 0;
    private Listener listener;
    private volatile Speaker speaker;
    volatile long lastPosTs = 0, lastOrderTs = 0;   // 포스에서 마지막으로 신호/주문이 온 때
    volatile String lastPosIp = "";
    volatile String lastError = "";   // 주문서 해석 중 오류 (화면 오류 기록에 표시)

    public Kds(File dir, String html, int webPort) {
        this.dir = dir;
        this.html = html;
        this.webPort = webPort;
        this.configFile = new File(dir, "kds_config.json");
        this.ordersFile = new File(dir, "kds_orders.json");
        this.itemsFile = new File(dir, "kds_item_stats.json");
        this.bgFile = new File(dir, "kds_bg.jpg");   // 대기화면 사진 (태블릿 안에만 저장)
        this.web = new WebServer(this, webPort);
        load();
    }

    public void setListener(Listener l) { this.listener = l; }

    public void setSpeaker(Speaker s) { this.speaker = s; }

    String voiceMode() {
        String m = str(config.get("voice_mode"));
        return m.equals("short") || m.equals("off") ? m : "full";
    }

    float voiceRate() {
        Object r = config.get("voice_rate");
        return r instanceof Number ? ((Number) r).floatValue() : 1f;
    }

    // ───────── 시작 / 종료 ─────────
    public void start() {
        web.start();
        printer.start(port(), bindIp(), forwardPort());
    }

    public void stop() {
        printer.stop();
        web.stop();
    }

    public int port() { return num(config.get("printer_port"), 9100); }
    String bindIp() { Object v = config.get("bind_ip"); return v == null ? "0.0.0.0" : v.toString(); }
    int forwardPort() { return num(config.get("forward_port"), 0); }
    public String printerError() { return printer.error; }
    public int webPort() { return webPort; }

    // ───────── 저장 ─────────
    private synchronized void load() {
        dir.mkdirs();
        Object c = readJson(configFile);
        config = c instanceof Map ? (Map<String, Object>) c : new LinkedHashMap<String, Object>();
        if (!config.containsKey("bind_ip")) config.put("bind_ip", "0.0.0.0");
        if (!config.containsKey("printer_port")) config.put("printer_port", 9100L);
        if (!config.containsKey("menu_prices")) config.put("menu_prices", new LinkedHashMap<String, Object>());
        Object o = readJson(ordersFile);
        if (o instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) o;
            if (m.get("orders") instanceof List) orders = (List<Object>) m.get("orders");
            if (m.get("devices") instanceof Map) devices = (Map<String, Object>) m.get("devices");
            if (m.get("legacy_done") instanceof List) legacyDone = (List<Object>) m.get("legacy_done");
            if (m.get("completed") instanceof List) {          // 예전 형식 → 완료 주문도 목록에 합치고 '예전 완료'로 표시
                for (Object x : (List<Object>) m.get("completed")) {
                    orders.add(x);
                    legacyDone.add(id(x));
                }
                sortOrders();
            }
        }
        long max = 0;
        for (Object x : orders) max = Math.max(max, id(x));
        seq = max + 1;
        Object is = readJson(itemsFile);
        itemStats = is instanceof Map ? (Map<String, Object>) is : null;
    }

    private static Object readJson(File f) {
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            return Json.parse(new String(buf, 0, off, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeJson(File f, Object data) {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(Json.stringify(data).getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            return;
        }
        if (!tmp.renameTo(f)) {
            f.delete();
            tmp.renameTo(f);
        }
    }

    private void saveOrders() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orders", orders);
        m.put("devices", devices);
        m.put("legacy_done", legacyDone);
        writeJson(ordersFile, m);
    }

    // ───────── 오늘 품목별 집계 ─────────
    static String businessDay() {   // 새벽 5시 전 주문은 전날 영업으로
        return new SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(new Date(System.currentTimeMillis() - 5L * 60 * 60 * 1000));
    }

    private Map<String, Object> items() {
        String day = businessDay();
        if (itemStats == null || !day.equals(str(itemStats.get("date")))) {
            itemStats = new LinkedHashMap<>();
            itemStats.put("date", day);
            itemStats.put("orders", 0L);
            itemStats.put("menus", new LinkedHashMap<String, Object>());
        }
        return itemStats;
    }

    /** 새 주문서의 메뉴를 품목별 수량에 더하고, 취소 메뉴는 뺌 */
    private void recordItems(List<Object> sLines) {
        Map<String, Object> st = items();
        Map<String, Object> menus = (Map<String, Object>) st.get("menus");
        boolean hasNew = false;
        for (Object r : sLines) {
            Map<String, Object> it = (Map<String, Object>) ((Map<String, Object>) r).get("item");
            if (it == null) continue;
            String name = str(it.get("name"));
            long q = ((Number) it.get("qty")).longValue();
            long cur = menus.get(name) instanceof Number ? ((Number) menus.get(name)).longValue() : 0;
            if (truthy(it.get("cancel"))) {
                cur = Math.max(0, cur - q);
            } else {
                cur += q;
                hasNew = true;
            }
            menus.put(name, cur);
        }
        if (hasNew) st.put("orders", ((Number) st.get("orders")).longValue() + 1);
        writeJson(itemsFile, st);
    }

    /** 오래된 주문 정리 (12시간, 최대 400건) */
    private void prune() {
        long cut = System.currentTimeMillis() - KEEP_MS;
        Iterator<Object> it = orders.iterator();
        while (it.hasNext()) {
            Object ts = ((Map<String, Object>) it.next()).get("created_ts");
            if (ts instanceof Number && ((Number) ts).longValue() < cut) it.remove();
        }
        while (orders.size() > 400) orders.remove(0);
        java.util.Set<String> alive = new java.util.HashSet<>();
        for (Object x : orders) alive.add(String.valueOf(id(x)));
        for (Object d : devices.values()) {
            Map<String, Object> st = (Map<String, Object>) d;
            ((Map<String, Object>) st.get("done")).keySet().retainAll(alive);
            Iterator<String> ck = ((Map<String, Object>) st.get("checked")).keySet().iterator();
            while (ck.hasNext()) if (!alive.contains(ck.next().split(":")[0])) ck.remove();
        }
        List<Object> keepLegacy = new ArrayList<>();
        for (Object x : legacyDone) if (alive.contains(String.valueOf(((Number) x).longValue()))) keepLegacy.add(x);
        legacyDone = keepLegacy;
    }

    static String devId(String query) {
        if (query != null) {
            for (String kv : query.split("&")) {
                if (kv.startsWith("dev=")) {
                    String v = kv.substring(4).replaceAll("[^A-Za-z0-9_-]", "");
                    if (!v.isEmpty()) return v.length() > 40 ? v.substring(0, 40) : v;
                }
            }
        }
        return "default";
    }

    /** 태블릿 상태 가져오기. 처음 보는 태블릿은 1시간 넘은 주문·예전 완료 주문을 완료로 두고 시작 */
    private Map<String, Object> dev(String id) {
        Map<String, Object> st = (Map<String, Object>) devices.get(id);
        if (st == null) {
            st = new LinkedHashMap<>();
            Map<String, Object> done = new LinkedHashMap<>();
            long now = System.currentTimeMillis();
            java.util.Set<Long> legacy = new java.util.HashSet<>();
            for (Object x : legacyDone) legacy.add(((Number) x).longValue());
            for (Object x : orders) {
                Object ts = ((Map<String, Object>) x).get("created_ts");
                boolean old = ts instanceof Number && ((Number) ts).longValue() < now - NEW_DEV_HIDE_MS;
                if (old || legacy.contains(id(x))) done.put(String.valueOf(id(x)), now);
            }
            st.put("checked", new LinkedHashMap<String, Object>());
            st.put("done", done);
            devices.put(id, st);
        }
        st.put("seen", System.currentTimeMillis());
        return st;
    }

    private static Map<String, Object> doneMap(Map<String, Object> st) { return (Map<String, Object>) st.get("done"); }

    private static Map<String, Object> checkedMap(Map<String, Object> st) { return (Map<String, Object>) st.get("checked"); }

    /** 이 태블릿 기준 체크 상태를 넣은 주문 복사본 */
    private static Map<String, Object> viewOf(Map<String, Object> order, Map<String, Object> st) {
        Map<String, Object> v = new LinkedHashMap<>(order);
        List<Object> lines = new ArrayList<>();
        int i = 0;
        String oid = String.valueOf(id(order));
        Map<String, Object> ck = checkedMap(st);
        for (Object l : (List<Object>) order.get("lines")) {
            Map<String, Object> c = new LinkedHashMap<>((Map<String, Object>) l);
            c.put("checked", ck.containsKey(oid + ":" + i));
            lines.add(c);
            i++;
        }
        v.put("lines", lines);
        Object d = doneMap(st).get(oid);
        if (d instanceof Number) {
            long ts = ((Number) d).longValue();
            v.put("done_ts", ts);
            v.put("done_time", new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date(ts)));
        }
        return v;
    }

    /** 이 태블릿에서 완료한 주문 (최근 완료가 앞, 최대 20건) */
    private List<Map<String, Object>> doneList(Map<String, Object> st) {
        List<Map<String, Object>> l = new ArrayList<>();
        Map<String, Object> done = doneMap(st);
        for (Object x : orders) if (done.containsKey(String.valueOf(id(x)))) l.add((Map<String, Object>) x);
        Collections.sort(l, (a, b) -> Long.compare(
                ((Number) done.get(String.valueOf(id(b)))).longValue(), ((Number) done.get(String.valueOf(id(a)))).longValue()));
        return l.size() > 20 ? l.subList(0, 20) : l;
    }

    // ───────── 도우미 ─────────
    static int num(Object v, int def) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) try { return Integer.parseInt(((String) v).trim()); } catch (Exception ignored) {}
        return def;
    }

    static long id(Object order) { return ((Number) ((Map<String, Object>) order).get("id")).longValue(); }

    static String str(Object v) { return v == null ? "" : v.toString(); }

    static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof String) return !((String) v).isEmpty();
        return true;
    }

    private static String nowTime() { return new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date()); }

    // ───────── 주문 처리 ─────────
    void onPrinterData(byte[] data) {
        List<String> lines;
        try {
            lines = TicketParser.cleanEscpos(data);
        } catch (Throwable e) {
            lastError = "주문서 해석 오류: " + e;
            return;
        }
        if (lines.isEmpty()) return;
        lastOrderTs = System.currentTimeMillis();
        Map<String, Object> order;
        synchronized (this) {
            List<Object> sLines = TicketParser.buildOrderLines(lines);
            String type = TicketParser.detectOrderType(lines, sLines);
            String[] meta = TicketParser.extractMeta(lines);
            order = new LinkedHashMap<>();
            order.put("id", seq);
            order.put("type", type);
            order.put("table", meta[0]);
            order.put("order_no", meta[1]);
            order.put("time", nowTime());
            order.put("created_ts", System.currentTimeMillis());
            order.put("lines", sLines);
            orders.add(order);
            seq++;
            applyCancelToOriginal(order);
            try { recordItems(sLines); } catch (Exception ignored) {}
            prune();
            saveOrders();
        }
        Listener l = listener;
        if (l != null) l.onNewOrder(order);
        Speaker sp = speaker;
        String mode = voiceMode();
        if (sp != null && !mode.equals("off")) {
            try { sp.speak(Announce.build(order, mode), voiceRate()); } catch (Exception ignored) {}
        }
    }

    /** 취소 메뉴가 오면 같은 주문번호(없으면 같은 테이블) 카드에서 그 메뉴를 '취소됨'으로 표시 */
    private void applyCancelToOriginal(Map<String, Object> neo) {
        String no = str(neo.get("order_no")), table = str(neo.get("table"));
        for (Object ro : (List<Object>) neo.get("lines")) {
            Map<String, Object> it = (Map<String, Object>) ((Map<String, Object>) ro).get("item");
            if (it == null || !truthy(it.get("cancel"))) continue;
            long remain = ((Number) it.get("qty")).longValue();
            for (int k = orders.size() - 2; k >= 0; k--) {
                Map<String, Object> o = (Map<String, Object>) orders.get(k);
                boolean same = (!no.isEmpty() && no.equals(str(o.get("order_no"))))
                        || (no.isEmpty() && !table.isEmpty() && table.equals(str(o.get("table"))));
                if (!same) continue;
                if (str(neo.get("table")).isEmpty() && !str(o.get("table")).isEmpty()) {
                    neo.put("table", o.get("table"));   // 취소 전표에 테이블이 없으면 원래 주문 것으로
                }
                for (Object rr : (List<Object>) o.get("lines")) {
                    if (remain <= 0) break;
                    Map<String, Object> t = (Map<String, Object>) ((Map<String, Object>) rr).get("item");
                    if (t != null && str(t.get("name")).equals(str(it.get("name")))
                            && !truthy(t.get("cancel")) && !truthy(t.get("voided"))) {
                        long q = ((Number) t.get("qty")).longValue();
                        if (q <= remain) {
                            remain -= q;
                            t.put("voided", true);
                        } else {
                            t.put("qty", q - remain);
                            remain = 0;
                        }
                    }
                }
                if (remain <= 0) break;
            }
        }
    }

    private synchronized void addTestOrder(String type) {
        List<String> lines = new ArrayList<>();
        if ("takeout".equals(type)) Collections.addAll(lines, "[포장]", "물회 2", "모듬회(중) 1", "공기밥 추가 1");
        else Collections.addAll(lines, "[테이블 3]", "광어회(대) 1", "매운탕 1", "공기밥 추가 2");
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("id", seq);
        order.put("type", "takeout".equals(type) ? "takeout" : "table");
        order.put("table", "");
        order.put("order_no", "");
        order.put("time", nowTime());
        order.put("created_ts", System.currentTimeMillis());
        order.put("lines", TicketParser.buildOrderLines(lines));
        orders.add(order);
        seq++;
        saveOrders();
    }

    /** 앱이 비정상 종료됐을 때 남긴 기록 (설정 화면에 표시) */
    String readCrash() {
        File f = new File(dir, "crash.txt");
        if (!f.exists()) return "";
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 3000)];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8) : "";
        } catch (Exception e) {
            return "";
        }
    }

    // ───────── IP ─────────
    public String localIp() {
        long now = System.currentTimeMillis();
        if (now - ipCheckedAt > 30000) {
            ipCheckedAt = now;
            localIp = detectIp();
        }
        return localIp;
    }

    static String detectIp() {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(InetAddress.getByName("8.8.8.8"), 80);
            InetAddress a = s.getLocalAddress();
            if (a != null && !a.isAnyLocalAddress() && !a.isLoopbackAddress()) return a.getHostAddress();
        } catch (Exception ignored) {}
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return "127.0.0.1";
    }

    // ───────── 웹 요청 처리 ─────────
    public static final class Resp {
        public final int status;
        public final String type;
        public final byte[] body;

        Resp(int status, String type, byte[] body) {
            this.status = status;
            this.type = type;
            this.body = body;
        }
    }

    static Resp json(Object o) { return new Resp(200, "application/json; charset=utf-8", Json.stringify(o).getBytes(StandardCharsets.UTF_8)); }

    static Resp notFound() { return new Resp(404, "application/json; charset=utf-8", "{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8)); }

    public Resp get(String path) { return get(path, ""); }

    public Resp get(String path, String query) {
        if (path.equals("/") || path.equals("/index.html")) {
            return new Resp(200, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8));
        }
        if (path.equals("/api/orders")) {
            String ip = localIp();
            synchronized (this) {
                Map<String, Object> st = dev(devId(query));
                Map<String, Object> done = doneMap(st);
                List<Object> view = new ArrayList<>();
                for (Object x : orders) {
                    if (!done.containsKey(String.valueOf(id(x)))) view.add(viewOf((Map<String, Object>) x, st));
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("orders", view);
                m.put("completed_count", (long) doneList(st).size());
                m.put("device", devId(query));
                m.put("printer_error", printer.error);
                m.put("printer_port_now", (long) port());
                m.put("last_pos_ts", lastPosTs);
                m.put("last_pos_ip", lastPosIp);
                m.put("last_order_ts", lastOrderTs);
                m.put("server_now", System.currentTimeMillis());
                m.put("local_ip", ip);
                m.put("web_port", (long) webPort);
                m.put("bind_ip", config.get("bind_ip"));
                m.put("printer_port", config.get("printer_port"));
                m.put("menu_prices", config.get("menu_prices"));
                m.put("bg_ver", bgFile.exists() ? bgFile.lastModified() : 0L);
                m.put("voice_mode", voiceMode());
                m.put("voice_rate", Math.round(voiceRate() * 10) / 10.0);
                Speaker sp = speaker;
                m.put("voice_status", sp == null ? "" : sp.status());
                String crash = readCrash();
                if (!lastError.isEmpty()) crash = lastError + (crash.isEmpty() ? "" : "\n\n" + crash);
                m.put("last_crash", crash);
                return json(m);
            }
        }
        if (path.equals("/bg.jpg")) {
            if (!bgFile.exists()) return notFound();
            try (InputStream in = new FileInputStream(bgFile)) {
                byte[] b = new byte[(int) bgFile.length()];
                int off = 0;
                while (off < b.length) {
                    int r = in.read(b, off, b.length - off);
                    if (r < 0) break;
                    off += r;
                }
                return new Resp(200, "image/jpeg", b);
            } catch (IOException e) {
                return notFound();
            }
        }
        if (path.equals("/api/items")) {
            synchronized (this) { return json(items()); }
        }
        if (path.equals("/api/completed")) {
            synchronized (this) {
                Map<String, Object> st = dev(devId(query));
                List<Object> out = new ArrayList<>();
                for (Map<String, Object> x : doneList(st)) out.add(viewOf(x, st));
                return json(out);
            }
        }
        return notFound();
    }

    public Resp post(String path, String body) { return post(path, "", body); }

    public Resp post(String path, String query, String body) {
        Map<String, Object> data;
        try {
            Object o = Json.parse(body == null || body.isEmpty() ? "{}" : body);
            data = o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<String, Object>();
        } catch (Exception e) {
            data = new LinkedHashMap<>();
        }
        boolean restartPrinter = false;
        synchronized (this) {
            switch (path) {
                case "/api/toggle":
                case "/api/check": {   // 이 태블릿에서만 체크
                    Map<String, Object> st = dev(devId(query));
                    String key = num(data.get("id"), -1) + ":" + num(data.get("idx"), -1);
                    Map<String, Object> ck = checkedMap(st);
                    boolean val = path.equals("/api/toggle") ? !ck.containsKey(key) : truthy(data.get("checked"));
                    if (val) ck.put(key, true);
                    else ck.remove(key);
                    saveOrders();
                    break;
                }
                case "/api/done": {    // 이 태블릿에서만 완료
                    Map<String, Object> st = dev(devId(query));
                    doneMap(st).put(String.valueOf(num(data.get("id"), -1)), System.currentTimeMillis());
                    saveOrders();
                    break;
                }
                case "/api/restore": {
                    Map<String, Object> st = dev(devId(query));
                    Object ids = data.get("ids");
                    if (ids instanceof List) {
                        for (Object x : (List<Object>) ids) doneMap(st).remove(String.valueOf(num(x, -1)));
                        saveOrders();
                    }
                    break;
                }
                case "/api/undo": {
                    Map<String, Object> st = dev(devId(query));
                    List<Map<String, Object>> l = doneList(st);
                    if (!l.isEmpty()) {
                        doneMap(st).remove(String.valueOf(id(l.get(0))));
                        saveOrders();
                    }
                    break;
                }
                case "/api/config": {
                    int oldPort = port();
                    String oldBind = bindIp();
                    config.put("bind_ip", data.get("bind_ip") == null ? "0.0.0.0" : data.get("bind_ip").toString());
                    config.put("printer_port", (long) num(data.get("printer_port"), 9100));
                    Object mp = data.get("menu_prices");
                    config.put("menu_prices", mp instanceof Map ? mp : new LinkedHashMap<String, Object>());
                    String vm = str(data.get("voice_mode"));
                    if (vm.equals("full") || vm.equals("short") || vm.equals("off")) config.put("voice_mode", vm);
                    if (data.get("voice_rate") instanceof Number) config.put("voice_rate", ((Number) data.get("voice_rate")).doubleValue());
                    writeJson(configFile, config);
                    restartPrinter = oldPort != port() || !oldBind.equals(bindIp());
                    break;
                }
                case "/api/bg/clear":
                    bgFile.delete();
                    break;
                case "/api/items/reset":
                    itemStats = null;
                    writeJson(itemsFile, items());
                    break;
                case "/api/clear_crash":
                    new File(dir, "crash.txt").delete();
                    lastError = "";
                    break;
                case "/api/voice_test": {
                    Speaker sp = speaker;
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("ok", true);
                    r.put("speaker", sp != null);
                    if (sp != null) {
                        String mode = str(data.get("mode"));
                        float rate = data.get("rate") instanceof Number ? ((Number) data.get("rate")).floatValue() : voiceRate();
                        try {
                            sp.speak(Announce.sample(mode.isEmpty() ? "full" : mode), rate);
                            r.put("status", sp.status());
                        } catch (Throwable t) {
                            r.put("status", "음성 오류: " + t);
                        }
                    }
                    return json(r);
                }
                case "/api/test":
                    addTestOrder(str(data.get("type")));
                    break;
                case "/api/stats/reset":
                    break;
                default:
                    return notFound();
            }
        }
        if (restartPrinter) printer.start(port(), bindIp(), forwardPort());
        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("ok", true);
        return json(ok);
    }

    /** 대기화면 사진 저장 (JPG만) */
    public Resp postBinary(String path, byte[] body) {
        Map<String, Object> r = new LinkedHashMap<>();
        if (!path.equals("/api/bg")) return notFound();
        if (body == null || body.length < 4 || (body[0] & 0xFF) != 0xFF || (body[1] & 0xFF) != 0xD8) {
            r.put("ok", false);
            r.put("error", "jpg only");
            return json(r);
        }
        File tmp = new File(dir, "kds_bg.jpg.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(body);
        } catch (IOException e) {
            r.put("ok", false);
            r.put("error", "save");
            return json(r);
        }
        bgFile.delete();
        tmp.renameTo(bgFile);
        r.put("ok", true);
        r.put("bg_ver", bgFile.lastModified());
        return json(r);
    }

    private void sortOrders() {
        Collections.sort(orders, (a, b) -> Long.compare(id(a), id(b)));
    }
}
