package local.powerexempt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import local.powerexempt.Collector.Sections;
import local.powerexempt.Model.Alarm;
import local.powerexempt.Model.Row;
import local.powerexempt.Model.Snapshot;

/**
 * 闹钟服务（dumpsys alarm）：每个包用过哪些闹钟、各触发了多少次、会不会把手机叫醒，以及此刻还排着哪些、什么时候到点。
 * 它的统计从开机算起，和耗电统计（上次充电以来）不是同一个起点，界面上分开写。
 */
final class AlarmParser {

    static final String[][] COMMANDS = {
            // 完整输出有一百多 KB，在手机上先截到只剩：开机时长、各段的标题、排着的闹钟（名称、类型、到点时间）和按包的统计
            {"alarm", "dumpsys alarm | grep -E 'nowELAPSED=|^  [A-Z0-9]|Alarm\\{|^ +(tag|type|whenElapsed)=|running, [0-9]+ wakeups:|wakes [0-9]+ alarms, last|^ +\\*w?alarm\\*:'"},
    };

    private static final String WAKE = "*walarm*:", NO_WAKE = "*alarm*:";

    // 当前开机时长字段为 nowELAPSED，单位是毫秒。
    private static final Pattern NOW = Pattern.compile("nowELAPSED=(\\d+)");
    // 待触发闹钟行的末尾是包名。
    private static final Pattern PENDING = Pattern.compile("^\\s+\\w+ #\\d+: Alarm\\{.* (\\S+)\\}");
    // 窗口与重复间隔示例为 window=+1m repeatInterval=60000。
    private static final Pattern WINDOW = Pattern.compile("\\bwindow=(\\S+)");
    private static final Pattern REPEAT = Pattern.compile("\\brepeatInterval=(\\d+)");
    // 示例字段为 whenElapsed=+1m maxWhenElapsed=+2m。
    private static final Pattern WHEN = Pattern.compile("^\\s+whenElapsed=([+-]?\\S+)");
    // 统计段以 UID 和包名开头，后接运行时长和唤醒次数。
    private static final Pattern STAT_PKG = Pattern.compile("^\\s+\\S+?:(\\S+) \\+\\S+ running, \\d+ wakeups:");
    // 子项依次记录运行时长、唤醒次数、闹钟次数和最近触发时间。
    private static final Pattern STAT = Pattern.compile("^\\s+\\+\\S+ \\d+ wakes (\\d+) alarms, last (\\S+):");

    /** 要在行组装好之后调用：全部闹钟放进 snap.alarms，各包的挂到对应的行上。 */
    static void parse(Sections secs, Snapshot snap) {
        Map<String, Alarm> byKey = new LinkedHashMap<>();
        // 0 其他段，1 排着的闹钟，2 按包的统计
        int section = 0;
        String pkg = null;
        // 排着的一个闹钟要读完三行才完整：名称、类型（窗口与重复间隔）、到点时间
        String tag = null;
        long window = 0, repeat = 0;
        // 统计里一行次数后面跟一行名称
        int count = -1;
        long lastAgo = -1;
        for (String l : secs.lines("alarm")) {
            Matcher now = NOW.matcher(l);
            if (now.find()) {
                snap.sys.uptimeMs = Long.parseLong(now.group(1));
                continue;
            }
            if (l.startsWith("  ") && l.length() > 2 && l.charAt(2) != ' ') {
                // 两格缩进的是各段的标题；统计段里数字 UID 开头的包也是这个缩进，下面按包的那一行来认
                Matcher sp = STAT_PKG.matcher(l);
                if (section == 2 && sp.find()) {
                    pkg = sp.group(1);
                    continue;
                }
                section = l.contains("pending alarms:") ? 1 : l.startsWith("  Alarm Stats:") ? 2 : 0;
                pkg = null;
                continue;
            }
            if (section == 1) {
                Matcher p = PENDING.matcher(l);
                if (p.find()) {
                    pkg = p.group(1);
                    tag = null;
                    continue;
                }
                String t = l.trim();
                if (t.startsWith("tag=")) {
                    tag = t.substring(4);
                } else if (t.startsWith("type=")) {
                    Matcher w = WINDOW.matcher(t), r = REPEAT.matcher(t);
                    window = w.find() ? signedMs(w.group(1)) : 0;
                    repeat = r.find() ? Long.parseLong(r.group(1)) : 0;
                } else if (pkg != null && tag != null) {
                    Matcher when = WHEN.matcher(l);
                    if (!when.find()) continue;
                    Alarm a = alarm(byKey, pkg, tag);
                    long next = signedMs(when.group(1));
                    if (a != null && (a.pending++ == 0 || next < a.nextInMs)) {
                        a.nextInMs = next;
                        a.repeatMs = repeat;
                        a.windowMs = Math.max(0, window);
                    }
                    tag = null;
                }
            } else if (section == 2) {
                Matcher sp = STAT_PKG.matcher(l);
                if (sp.find()) {
                    pkg = sp.group(1);
                    continue;
                }
                Matcher st = STAT.matcher(l);
                if (st.find()) {
                    count = Integer.parseInt(st.group(1));
                    lastAgo = Math.abs(signedMs(st.group(2)));
                } else if (pkg != null && count >= 0) {
                    Alarm a = alarm(byKey, pkg, l.trim());
                    if (a != null) {
                        a.count += count;
                        a.lastAgoMs = a.lastAgoMs < 0 ? lastAgo : Math.min(a.lastAgoMs, lastAgo);
                    }
                    count = -1;
                }
            }
        }
        snap.alarms.addAll(byKey.values());
        // 触发次数多的在前；没触发过、只是排着的按到点的先后
        snap.alarms.sort((a, b) -> a.count != b.count ? Integer.compare(b.count, a.count) : Long.compare(a.nextInMs, b.nextInMs));

        Map<String, List<Alarm>> byPkg = new HashMap<>();
        for (Alarm a : snap.alarms) byPkg.computeIfAbsent(a.pkg, k -> new ArrayList<>()).add(a);
        for (Row r : snap.rows) {
            for (String p : r.pkgs) {
                List<Alarm> mine = byPkg.get(p);
                if (mine != null) r.alarms.addAll(mine);
            }
        }
    }

    /** 同一个包里同名、同类型的闹钟合成一条；tag 不是闹钟的名称（没有那两种前缀）时返回 null。 */
    private static Alarm alarm(Map<String, Alarm> byKey, String pkg, String tag) {
        boolean wake = tag.startsWith(WAKE);
        if (!wake && !tag.startsWith(NO_WAKE)) return null;
        String name = tag.substring((wake ? WAKE : NO_WAKE).length());
        return byKey.computeIfAbsent(pkg + "\n" + tag, k -> new Alarm(pkg, name, wake));
    }

    /** 把带符号的时长（如 +1m、-2s）或 0 换算成毫秒。 */
    private static long signedMs(String s) {
        long ms = Collector.durationMs(s);
        return s.startsWith("-") ? -ms : ms;
    }

    private AlarmParser() {
    }
}
