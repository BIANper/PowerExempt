package local.powerexempt;

import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import local.powerexempt.ListParser.Hits;
import local.powerexempt.Model.Hit;
import local.powerexempt.Model.Row;
import local.powerexempt.Model.Snapshot;

import static local.powerexempt.Model.STATES;

/**
 * 跑一个脚本收集全部数据（经 Shizuku 以 shell 身份，或经 su 以 root 身份），再解析成列表行。耗电、名单、运行状态、闹钟的命令与解析
 * 分别在 PowerParser、ListParser、RuntimeParser、AlarmParser，这里负责包信息和把它们拼成行。
 */
final class Collector {

    /** 段名与命令：包与 UID 的对应（含已卸载但系统里还留着的）、三方应用、各包的待机分组。 */
    private static final String[][] COMMANDS = {
            {"pkgs", "pm list packages -U"},
            {"pkgs_all", "pm list packages -U -u"},
            {"pkgs3", "pm list packages -3"},
            {"bucket", "am get-standby-bucket"},
    };

    private static final Map<Integer, String> SYSTEM_UIDS = new HashMap<>();

    static {
        SYSTEM_UIDS.put(0, "内核与 root");
        SYSTEM_UIDS.put(1000, "系统（system）");
        SYSTEM_UIDS.put(1001, "通信（radio）");
        SYSTEM_UIDS.put(1002, "蓝牙（bluetooth）");
        SYSTEM_UIDS.put(1010, "WLAN（wifi）");
        SYSTEM_UIDS.put(1013, "媒体（media）");
        SYSTEM_UIDS.put(1021, "GPS（gps）");
        SYSTEM_UIDS.put(1027, "NFC（nfc）");
        SYSTEM_UIDS.put(1036, "日志（logd）");
        SYSTEM_UIDS.put(1041, "音频（audioserver）");
        SYSTEM_UIDS.put(1047, "相机（cameraserver）");
        SYSTEM_UIDS.put(1066, "统计（statsd）");
        SYSTEM_UIDS.put(1073, "网络栈（network_stack）");
        SYSTEM_UIDS.put(2000, "shell");
    }

    // ---------- 采集 ----------

    /** 每条命令的输出前先打印一行“@@段名”，解析时按段名取用。 */
    static String script() {
        StringBuilder sb = new StringBuilder();
        for (String[][] group : new String[][][]{COMMANDS, PowerParser.COMMANDS, ListParser.COMMANDS, RuntimeParser.COMMANDS, AlarmParser.COMMANDS}) {
            for (String[] c : group) sb.append("echo '@@").append(c[0]).append("'\n").append(c[1]).append('\n');
        }
        return sb.toString();
    }

    /** 经 Shizuku 拉起的 shell 服务跑一段脚本，取回全部输出。 */
    static String fetch(IShellService svc, String script) throws RemoteException, IOException {
        return read(new ParcelFileDescriptor.AutoCloseInputStream(svc.run(script)));
    }

    /** 把一个输出流读到头，读完关掉。 */
    static String read(InputStream stream) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(1024 * 1024);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    /** 脚本输出按段名切开。 */
    static final class Sections {
        private final Map<String, List<String>> map = new HashMap<>();

        Sections(String out) {
            List<String> cur = null;
            for (String l : out.split("\n")) {
                if (l.startsWith("@@")) {
                    cur = new ArrayList<>();
                    map.put(l.substring(2).trim(), cur);
                } else if (cur != null) {
                    cur.add(l);
                }
            }
        }

        List<String> lines(String name) {
            return map.getOrDefault(name, Collections.emptyList());
        }

        /** 只有一个值的段，比如 settings get 的输出。 */
        String value(String name) {
            return String.join("", lines(name)).trim();
        }
    }

    // ---------- 解析与组装 ----------

    private static final class Pkgs {
        final Map<Integer, List<String>> byUid = new TreeMap<>();
        final Map<String, Integer> uidOf = new HashMap<>();
        /** 已对当前用户卸载、但系统里还留着的包，只用来给耗电行起名。 */
        final Map<Integer, List<String>> removed = new TreeMap<>();
        final Set<String> thirdParty = new HashSet<>();
        final Map<String, Integer> buckets = new HashMap<>();
    }

    /** appLabel 把包名转成应用名；由调用方传入，解析因此可以脱离 Android 环境测试。 */
    static Snapshot parse(String out, Function<String, String> appLabel) {
        Sections secs = new Sections(out);
        Snapshot snap = new Snapshot();
        Pkgs pk = parsePackages(secs);
        if (pk.byUid.isEmpty()) snap.warnings.add("包列表为空");

        Map<Integer, Row> usage = PowerParser.parseUsage(secs, snap);
        if (usage.isEmpty()) snap.warnings.add("没有解析到耗电数据");
        Map<Integer, Map<String, Long>> procCpu = PowerParser.parseCheckin(secs, snap);
        PowerParser.parseIdleSettings(secs, snap.sys);
        Hits hits = ListParser.parse(secs, pk.uidOf.keySet(), pk.buckets, snap.warnings);

        // 有耗电记录或在任一名单里的 UID 才列出
        Set<Integer> uids = new LinkedHashSet<>(usage.keySet());
        for (String p : hits.byPkg.keySet()) uids.add(pk.uidOf.get(p));
        uids.addAll(hits.byUid.keySet());
        for (int uid : uids) {
            if (pk.byUid.getOrDefault(uid, Collections.emptyList()).size() >= 2) {
                splitShared(snap, uid, usage.get(uid), procCpu.getOrDefault(uid, Collections.emptyMap()), pk, hits, appLabel);
            } else {
                snap.rows.add(singleRow(snap, uid, usage.get(uid), pk, hits, appLabel));
            }
        }
        for (Row r : snap.rows) r.hits.sort((a, b) -> a.tag.semantic.compareTo(b.tag.semantic));

        RuntimeParser.parse(secs, snap, pk.uidOf);
        AlarmParser.parse(secs, snap);

        for (Map.Entry<Integer, List<String>> e : pk.byUid.entrySet()) {
            List<String> pkgs = e.getValue();
            snap.uidNames.put(e.getKey(), SYSTEM_UIDS.getOrDefault(e.getKey(),
                    pkgs.get(0) + (pkgs.size() > 1 ? " 等 " + pkgs.size() + " 个包" : "")));
        }
        for (Row r : snap.rows) if (!r.shared()) snap.uidNames.put(r.uid, r.label);
        return snap;
    }

    private static final Pattern PKG_UID = Pattern.compile("^package:(\\S+) uid:(\\d+)");

    private static Pkgs parsePackages(Sections secs) {
        Pkgs pk = new Pkgs();
        for (String l : secs.lines("pkgs")) {
            Matcher m = PKG_UID.matcher(l.trim());
            if (!m.find()) continue;
            int uid = Integer.parseInt(m.group(2));
            pk.uidOf.put(m.group(1), uid);
            pk.byUid.computeIfAbsent(uid, k -> new ArrayList<>()).add(m.group(1));
        }
        for (String l : secs.lines("pkgs_all")) {
            Matcher m = PKG_UID.matcher(l.trim());
            if (m.find() && !pk.uidOf.containsKey(m.group(1))) {
                pk.removed.computeIfAbsent(Integer.parseInt(m.group(2)), k -> new ArrayList<>()).add(m.group(1));
            }
        }
        for (List<String> l : pk.byUid.values()) Collections.sort(l);
        for (List<String> l : pk.removed.values()) Collections.sort(l);
        for (String l : secs.lines("pkgs3")) if (l.startsWith("package:")) pk.thirdParty.add(l.substring(8).trim());
    // 合成示例为 org.example.demo: 10。
        for (String l : secs.lines("bucket")) {
            int i = l.lastIndexOf(':');
            if (i <= 0) continue;
            try {
                pk.buckets.put(l.substring(0, i).trim(), Integer.parseInt(l.substring(i + 1).trim()));
            } catch (NumberFormatException ignored) {
                // 非分组行
            }
        }
        return pk;
    }

    /** 独占 UID 的包，或没有包的 UID（系统进程、已卸载的应用）。 */
    private static Row singleRow(Snapshot snap, int uid, Row usage, Pkgs pk, Hits hits, Function<String, String> appLabel) {
        Row r = usage != null ? usage : snap.newRow(uid);
        List<String> pkgs = pk.byUid.getOrDefault(uid, Collections.emptyList());
        List<String> removed = pk.removed.get(uid);
        r.hits.addAll(hits.ofUid(uid));
        for (String p : pkgs) fillPackage(r, p, pk, hits);
        r.pkgs.addAll(pkgs.isEmpty() && removed != null ? removed : pkgs);
        r.label = label(uid, pkgs, removed, appLabel);
        return r;
    }

    private static String label(int uid, List<String> pkgs, List<String> removed, Function<String, String> appLabel) {
        String sys = SYSTEM_UIDS.get(uid);
        if (sys != null) return sys;
        if (!pkgs.isEmpty()) return appLabel.apply(pkgs.get(0));
        if (removed != null) {
            String first = appLabel.apply(removed.get(0));
            return (removed.size() == 1 ? first : first + " 等 " + removed.size() + " 个包") + "（已卸载）";
        }
        // 应用 UID 的后五位在 10000–19999；其余是系统原生服务等，不是卸载留下的
        int appId = uid % 100000;
        return (appId >= 10000 && appId < 20000 ? "已卸载的应用" : "系统进程") + "（uid " + uid + "）";
    }

    private static void fillPackage(Row r, String p, Pkgs pk, Hits hits) {
        if (pk.thirdParty.contains(p)) r.thirdParty = true;
        Integer b = pk.buckets.get(p);
        if (b != null) r.buckets.put(p, b);
        r.hits.addAll(hits.ofPkg(p));
    }

    /**
     * 共享 UID 按包拆成多行：按各包进程的 CPU 时间占比分摊这个 UID 的 CPU 耗电；
     * 不对应任何包的进程（原生守护进程等）和屏幕、蓝牙等非 CPU 耗电放进一行“未归属到包”。
     */
    private static void splitShared(Snapshot snap, int uid, Row u, Map<String, Long> procs,
                                    Pkgs pk, Hits hits, Function<String, String> appLabel) {
        List<String> pkgs = pk.byUid.get(uid);
        List<Hit> uidHits = hits.ofUid(uid);
        Map<String, Map<String, Long>> byPkg = new HashMap<>();
        Map<String, Long> other = new LinkedHashMap<>();
        long allMs = 0, otherMs = 0;
        for (Map.Entry<String, Long> e : procs.entrySet()) {
            allMs += e.getValue();
            String owner = owner(e.getKey(), pkgs);
            if (owner == null) {
                other.put(e.getKey(), e.getValue());
                otherMs += e.getValue();
            } else {
                byPkg.computeIfAbsent(owner, k -> new LinkedHashMap<>()).put(e.getKey(), e.getValue());
            }
        }
        double cpu = u == null ? 0 : u.comps.getOrDefault("cpu", 0.0);
        double cpuOff = u == null ? 0 : u.offComps.getOrDefault("cpu", 0.0);
        double sum = 0, sumOff = 0;
        Map<String, Double> sumState = new HashMap<>();
        for (String p : pkgs) {
            // 没有耗电数据时只列出在名单里的包
            if (u == null && uidHits.isEmpty() && hits.ofPkg(p).isEmpty()) continue;
            Row r = snap.newRow(uid);
            r.pkgs.add(p);
            r.sharedCount = pkgs.size();
            r.uidRow = u;
            Map<String, Long> mine = byPkg.getOrDefault(p, Collections.emptyMap());
            r.procs.putAll(sortByValue(mine));
            for (long ms : mine.values()) r.cpuMs += ms;
            r.uidCpuMs = allMs;
            double share = allMs > 0 ? (double) r.cpuMs / allMs : 0;
            r.total = cpu * share;
            r.screenOff = cpuOff * share;
            if (r.total > 0) r.comps.put("cpu", r.total);
            for (String st : STATES) {
                double v = cpu > 0 ? r.total * stateCpu(u, st) / cpu : 0;
                r.stateMah.put(st, v);
                if (v > 0) r.stateComps.computeIfAbsent(st, k -> new LinkedHashMap<>()).put("cpu", v);
                sumState.merge(st, v, Double::sum);
            }
            sum += r.total;
            sumOff += r.screenOff;
            r.hits.addAll(uidHits);
            fillPackage(r, p, pk, hits);
            r.label = appLabel.apply(p);
            snap.rows.add(r);
        }
        if (u == null) return;
        Row rest = snap.newRow(uid);
        rest.residual = true;
        rest.sharedCount = pkgs.size();
        rest.uidRow = u;
        rest.total = Math.max(0, u.total - sum);
        rest.screenOff = Math.max(0, u.screenOff - sumOff);
        for (Map.Entry<String, Double> e : u.comps.entrySet()) {
            double v = e.getValue();
            if ("cpu".equals(e.getKey()) && allMs > 0) v = v * otherMs / allMs;
            if (v > 0) rest.comps.put(e.getKey(), v);
        }
        for (String st : STATES) {
            double split = sumState.getOrDefault(st, 0.0);
            rest.stateMah.put(st, Math.max(0, u.state(st) - split));
            Map<String, Double> sc = new LinkedHashMap<>(u.stateComps.getOrDefault(st, Collections.emptyMap()));
            if (sc.containsKey("cpu")) sc.put("cpu", Math.max(0, sc.get("cpu") - split));
            if (!sc.isEmpty()) rest.stateComps.put(st, sc);
        }
        rest.stateMs.putAll(u.stateMs);
        rest.procs.putAll(sortByValue(other));
        rest.cpuMs = otherMs;
        rest.uidCpuMs = allMs;
        rest.hits.addAll(uidHits);
        rest.label = SYSTEM_UIDS.getOrDefault(uid, "uid " + uid) + " · 未归属到包";
        if (rest.total > 0.0005) snap.rows.add(rest);
    }

    private static double stateCpu(Row u, String st) {
        return u.stateComps.getOrDefault(st, Collections.emptyMap()).getOrDefault("cpu", 0.0);
    }

    private static Map<String, Long> sortByValue(Map<String, Long> m) {
        List<Map.Entry<String, Long>> l = new ArrayList<>(m.entrySet());
        l.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        Map<String, Long> r = new LinkedHashMap<>();
        for (Map.Entry<String, Long> e : l) r.put(e.getKey(), e.getValue());
        return r;
    }

    // ---------- 各解析器共用 ----------

    /** 进程名归属到哪个包：同名、去掉 :后缀同名、或以“包名.”开头（取最长的包名）。 */
    static String owner(String proc, Collection<String> candidates) {
        if ("system".equals(proc)) return candidates.contains("android") ? "android" : null;
        if (candidates.contains(proc)) return proc;
        int colon = proc.indexOf(':');
        if (colon > 0 && candidates.contains(proc.substring(0, colon))) return proc.substring(0, colon);
        String best = null;
        for (String p : candidates) {
            if (p.indexOf('.') > 0 && proc.startsWith(p + ".") && (best == null || p.length() > best.length())) best = p;
        }
        return best;
    }

    private static final Pattern DURATION = Pattern.compile("(\\d+)(d|h|ms|m|s)");

    /** “1h 24m 3s 710ms” → 毫秒。 */
    static long durationMs(String s) {
        long ms = 0;
        Matcher m = DURATION.matcher(s);
        while (m.find()) {
            long v = Long.parseLong(m.group(1));
            switch (m.group(2)) {
                case "d": ms += v * 86_400_000L; break;
                case "h": ms += v * 3_600_000L; break;
                case "m": ms += v * 60_000L; break;
                case "s": ms += v * 1000L; break;
                default: ms += v; break;
            }
        }
        return ms;
    }

    private static final Pattern UID_TOKEN = Pattern.compile("^u(\\d+)([ai])(\\d+)$");

    /** u0a158 → 10158，u10a5 → 1010005，u0i3 → 99003，纯数字原样；认不出返回 -1。 */
    static int parseUid(String tok) {
        Matcher m = UID_TOKEN.matcher(tok);
        if (m.find()) {
            int user = Integer.parseInt(m.group(1));
            int base = "a".equals(m.group(2)) ? 10000 : 99000;
            return user * 100000 + base + Integer.parseInt(m.group(3));
        }
        try {
            return Integer.parseInt(tok);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private Collector() {
    }
}
