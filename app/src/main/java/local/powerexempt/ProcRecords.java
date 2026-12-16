package local.powerexempt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import local.powerexempt.Model.Row;
import local.powerexempt.Model.Snapshot;

/**
 * 进程的记录，只在应用详情的“运行”页用：系统事件日志里进程的启动与结束，以及此刻每个进程实际占用的内存。
 * 两样各要两三秒，不随每次刷新读，进到“运行”页才读；两条命令互不相干，由调用方同时跑。
 */
final class ProcRecords {

    /**
     * 事件日志整段有十几 MB，在手机上筛：第一条记录（看日志最早到哪一刻），加上进程启动、被结束、退出三种。
     * 时间用 -v epoch（秒，带三位小数），不用依赖手机的时区和年份。
     */
    static final String EVENTS_SCRIPT = "logcat -b events -d -v epoch | sed -n -E '2p; / (am_proc_start|am_kill|am_proc_died) *: /p'";
    /** 紧凑格式里每个进程一行，带 PID 和内存（KB）。 */
    static final String MEMORY_SCRIPT = "dumpsys meminfo -c";

    enum Kind {START, KILL, EXIT}

    /** 一条记录。uid 只有启动记录里有，结束记录靠同一 PID 的启动记录补上，补不上为 -1。 */
    static final class Event {
        final long at;
        final Kind kind;
        final int pid;
        int uid;
        final String proc;
        /** 启动：怎么被拉起的（中文，括号里是系统原文）；结束：原因，同样写法。 */
        final String what;
        /** 启动时拉起的组件的类名（只留最后一段），没有为空。 */
        final String component;

        Event(long at, Kind kind, int pid, int uid, String proc, String what, String component) {
            this.at = at;
            this.kind = kind;
            this.pid = pid;
            this.uid = uid;
            this.proc = proc;
            this.what = what;
            this.component = component;
        }
    }

    /** 记录按时间从早到晚；logFrom 是日志里最早一条（任何种类）的时刻，读不到为 0。 */
    final List<Event> events = new ArrayList<>();
    long logFrom;
    /** PID → 实际占用的内存（PSS，KB）；系统同时给出了 RSS 时也记下。没读到内存时都为空。 */
    final Map<Integer, Long> pssKb = new HashMap<>();
    final Map<Integer, Long> rssKb = new HashMap<>();

    // 事件头依次为秒级时间戳（含三位毫秒）、PID、TID、级别和事件名。
    // 方括号内各列依事件类型而定，字段顺序见 parseEvents。
    private static final Pattern LINE = Pattern.compile("^\\s*(\\d+)\\.(\\d{3})\\s+\\d+\\s+\\d+\\s+\\w\\s+(\\w+)\\s*:\\s*\\[(.*)\\]\\s*$");
    private static final Pattern STAMP = Pattern.compile("^\\s*(\\d+)\\.(\\d{3})\\s");
    /** 被结束后这么久之内的退出记录是同一回事，不再单列。 */
    private static final long EXIT_AFTER_KILL_MS = 60_000;

    /** events 是 EVENTS_SCRIPT 的输出，memory 是 MEMORY_SCRIPT 的；哪一个没读到就传空串。 */
    static ProcRecords parse(String events, String memory) {
        ProcRecords r = new ProcRecords();
        r.parseEvents(events);
        r.parseMemory(memory);
        return r;
    }

    private void parseEvents(String out) {
        Map<Integer, Integer> uidOfPid = new HashMap<>();
        Map<Integer, Long> killedAt = new HashMap<>();
        for (String l : out.split("\n")) {
            Matcher s = STAMP.matcher(l);
            if (!s.find()) continue;
            long at = Long.parseLong(s.group(1)) * 1000 + Long.parseLong(s.group(2));
            if (logFrom == 0 || at < logFrom) logFrom = at;
            Matcher m = LINE.matcher(l);
            if (!m.find()) continue;
            String[] f = m.group(4).split(",");
            try {
                switch (m.group(3)) {
                    case "am_proc_start": { // [0] 用户 [1] PID [2] UID [3] 进程名 [4] 拉起方式 [5…] {包/组件}
                        if (f.length < 5) break;
                        int pid = Integer.parseInt(f[1]), uid = Integer.parseInt(f[2]);
                        uidOfPid.put(pid, uid);
                        String comp = f.length > 5 ? join(f, 5, f.length) : "";
                        events.add(new Event(at, Kind.START, pid, uid, f[3], startHow(f[4].trim()), component(comp)));
                        break;
                    }
                    case "am_kill": { // [0] 用户 [1] PID [2] 进程名 [3] oom_adj [4…倒数第二] 原因 [末] 内存（KB）
                        if (f.length < 5) break;
                        int pid = Integer.parseInt(f[1]);
                        String reason = join(f, 4, f.length > 5 ? f.length - 1 : f.length);
                        killedAt.put(pid, at);
                        events.add(new Event(at, Kind.KILL, pid, uidOfPid.getOrDefault(pid, -1), f[2], killWhy(reason), ""));
                        break;
                    }
                    case "am_proc_died": { // [0] 用户 [1] PID [2] 进程名 [3] oom_adj [4] 进程状态
                        if (f.length < 3) break;
                        int pid = Integer.parseInt(f[1]);
                        Long k = killedAt.get(pid);
                        if (k != null && at - k <= EXIT_AFTER_KILL_MS) break;
                        events.add(new Event(at, Kind.EXIT, pid, uidOfPid.getOrDefault(pid, -1), f[2], "没有记录原因", ""));
                        break;
                    }
                    default:
                        break;
                }
            } catch (NumberFormatException ignored) {
                // 字段和预期不符的行跳过
            }
        }
        events.sort((a, b) -> Long.compare(a.at, b.at));
    }

    /**
     * 紧凑格式里“oom,native,…”开头一块：较新的系统先给一块 RSS、再给一块 PSS，较早的只有 PSS 一块。
     * 所以有两块时第一块是 RSS；最后一块总是 PSS。进程行是“proc,分组,进程名,PID,KB,…”，进程名可能含逗号。
     */
    private void parseMemory(String out) {
        List<Map<Integer, Long>> blocks = new ArrayList<>();
        Map<Integer, Long> cur = null;
        for (String l : out.split("\n")) {
            String t = l.trim();
            if (t.startsWith("oom,native,")) {
                cur = new HashMap<>();
                blocks.add(cur);
            } else if (cur != null && t.startsWith("proc,")) {
                String[] f = t.split(",");
                // 从后往前数：…,PID,KB,交换分区,标记
                if (f.length < 7) continue;
                try {
                    cur.put(Integer.parseInt(f[f.length - 4]), Long.parseLong(f[f.length - 3]));
                } catch (NumberFormatException ignored) {
                    // 不是进程行
                }
            }
        }
        if (blocks.isEmpty()) return;
        pssKb.putAll(blocks.get(blocks.size() - 1));
        if (blocks.size() >= 2) rssKb.putAll(blocks.get(0));
    }

    /** 这一行的记录，新的在前：独占 UID 的按 UID 认；共享 UID 的再按进程名归到包；只知道进程名的按包名认。 */
    List<Event> of(Snapshot snap, Row r) {
        List<String> uidPkgs = new ArrayList<>();
        for (Row o : snap.rows) if (o.uid == r.uid) uidPkgs.addAll(o.pkgs);
        List<Event> l = new ArrayList<>();
        for (Event e : events) {
            if (e.uid >= 0) {
                if (e.uid != r.uid) continue;
                if (r.shared()) {
                    String owner = Collector.owner(e.proc, uidPkgs);
                    if (r.residual ? owner != null : owner == null || !r.pkgs.contains(owner)) continue;
                }
            } else if (r.pkgs.isEmpty() || Collector.owner(e.proc, r.pkgs) == null) {
                continue;
            }
            l.add(e);
        }
        Collections.reverse(l);
        return l;
    }

    /** 此刻这个进程实际占用的内存（KB），没读到为 -1。 */
    long pss(int pid) {
        Long v = pssKb.get(pid);
        return v == null ? -1 : v;
    }

    /** 拉起方式的中文说法，括号里留系统原文。 */
    static String startHow(String type) {
        String zh;
        if (type.contains("activity")) zh = "打开界面";
        else if (type.equals("bound-service")) zh = "服务被绑定";
        else if (type.equals("started-service") || type.equals("service")) zh = "服务被启动";
        else if (type.equals("broadcast")) zh = "收到广播";
        else if (type.equals("content provider")) zh = "数据接口被读取";
        else if (type.equals("backup")) zh = "备份";
        else if (type.equals("restart")) zh = "被系统重启";
        else return type;
        return zh + "（" + type + "）";
    }

    /** 原因里的关键词与中文说法，按顺序取第一个包含的；小写比较。 */
    private static final String[][] KILL_WORDS = {
            {"swipeupclean", "上滑清理"}, {"lockscreenclean", "锁屏清理"}, {"autoidlekill", "空闲清理"},
            {"killduetopackageupdate", "应用更新"}, {"isolated not needed", "隔离进程用完"},
            {"empty #", "空进程太多，被回收"}, {"cached #", "缓存进程太多，被回收"}, {"too many background", "后台进程太多"},
            {"from process", "被其他进程结束"}, {"from pid", "被其他进程结束"}, {"umms", "系统内存管理"},
            {"excessive cpu", "后台占用 CPU 过多"}, {"remove task", "任务被移除"}, {"depends on provider", "依赖的进程结束了"},
            {"crash", "崩溃"}, {"user request", "用户结束"},
    };

    /** 结束原因：去掉“stop 包名 due to ”的前缀，常见的翻成中文，括号里留原文；认不出的只留原文。 */
    static String killWhy(String reason) {
        String r = reason.trim();
        Matcher m = STOP_PREFIX.matcher(r);
        if (m.find()) r = r.substring(m.end()).trim();
        String l = r.toLowerCase(Locale.ROOT);
        for (String[] w : KILL_WORDS) if (l.contains(w[0])) return w[1] + "（" + r + "）";
        return r;
    }

    private static final Pattern STOP_PREFIX = Pattern.compile("^stop \\S+ due to ");

    /** {包/.类名} → 类名最后一段；拿不到就空。 */
    private static String component(String raw) {
        String s = raw.trim();
        if (s.startsWith("{")) s = s.substring(1);
        if (s.endsWith("}")) s = s.substring(0, s.length() - 1);
        int slash = s.indexOf('/');
        if (slash < 0) return "";
        String cls = s.substring(slash + 1);
        int dot = cls.lastIndexOf('.');
        return dot >= 0 ? cls.substring(dot + 1) : cls;
    }

    private static String join(String[] f, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) sb.append(',');
            sb.append(f[i]);
        }
        return sb.toString();
    }

    /** starts 为 true 时是各种拉起方式的次数，否则是各种结束原因（含没有记录原因的退出）的次数；多的在前。 */
    static Map<String, Integer> counts(List<Event> events, boolean starts) {
        Map<String, Integer> m = new HashMap<>();
        for (Event e : events) if ((e.kind == Kind.START) == starts) m.merge(e.what, 1, Integer::sum);
        List<Map.Entry<String, Integer>> l = new ArrayList<>(m.entrySet());
        l.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        Map<String, Integer> r = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : l) r.put(e.getKey(), e.getValue());
        return r;
    }
}
