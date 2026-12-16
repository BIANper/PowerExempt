package local.powerexempt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import local.powerexempt.Collector.Sections;
import local.powerexempt.Model.Hit;
import local.powerexempt.Model.Tag;

import static local.powerexempt.Tags.*;

/** 各类豁免与限制名单：每读到一个包在某个名单里，记一条 Hit。 */
final class ListParser {

    static final String[][] COMMANDS = {
            {"idle", "dumpsys deviceidle whitelist"},
            {"idle_removed", "dumpsys deviceidle | sed -n '/Removed from whitelist system apps:/,/Whitelist user apps:/p'"},
            {"autostart", "cmd appops query-op 10008 allow"},
            {"runany", "cmd appops query-op RUN_ANY_IN_BACKGROUND ignore"},
            {"netwl", "cmd netpolicy list restrict-background-whitelist"},
            {"netbl", "cmd netpolicy list restrict-background-blacklist"},
            {"smartpower", "dumpsys smartpower policy | sed -n '/^PackageWhiteList:/,/^InterceptPackageList:/p'"},
            {"immobulus", "settings get secure immobulus_mode_switch_restrict"},
            {"locbypass", "settings get global location_ignore_settings_package_whitelist"},
            {"mipush_sdk", "pm query-receivers --brief -a com.xiaomi.mipush.RECEIVE_MESSAGE"},
    };

    /** 命中的名单：多数按包，后台数据的两个名单按 UID。 */
    static final class Hits {
        final Map<String, List<Hit>> byPkg = new HashMap<>();
        final Map<Integer, List<Hit>> byUid = new HashMap<>();

        List<Hit> ofPkg(String pkg) {
            return byPkg.getOrDefault(pkg, Collections.emptyList());
        }

        List<Hit> ofUid(int uid) {
            return byUid.getOrDefault(uid, Collections.emptyList());
        }
    }

    private static final Pattern PKG_NAME = Pattern.compile("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$");
    // 合成示例为 org.example.demo/.PushReceiver。
    private static final Pattern RECEIVER = Pattern.compile("^\\s*([A-Za-z0-9_.]+)/(\\S+)");

    /** installed 为当前已安装的包，名单里不在其中的条目丢弃；buckets 为各包的待机分组。 */
    static Hits parse(Sections secs, Set<String> installed, Map<String, Integer> buckets, List<String> warnings) {
        List<Hit> hits = new ArrayList<>();
        parseIdle(secs.lines("idle"), hits);
        for (String p : pkgLines(secs.lines("idle_removed"))) hits.add(new Hit(IDLE_REMOVED, p, p));
        for (Map.Entry<String, Integer> e : buckets.entrySet()) {
            if (e.getValue() == 5) hits.add(new Hit(BUCKET_EXEMPT, e.getKey(), "bucket=5"));
            if (e.getValue() == 45) hits.add(new Hit(BUCKET_RESTRICTED, e.getKey(), "bucket=45"));
        }
        for (String p : pkgLines(secs.lines("autostart"))) hits.add(new Hit(AUTOSTART, p, "10008 allow"));
        for (String p : pkgLines(secs.lines("runany"))) hits.add(new Hit(BG_RESTRICTED, p, "RUN_ANY_IN_BACKGROUND ignore"));
        if (!parseSmartPower(secs.lines("smartpower"), installed, hits)) warnings.add("没有读到 SmartPower 名单");
        parseImmobulus(secs.value("immobulus"), installed, hits);
        for (String e : secs.value("locbypass").split(",")) {
            if (!e.trim().isEmpty()) hits.add(new Hit(LOC_BYPASS, e.trim(), e.trim()));
        }
        Set<String> mipush = new HashSet<>();
        for (String l : secs.lines("mipush_sdk")) {
            Matcher m = RECEIVER.matcher(l);
            if (m.find() && mipush.add(m.group(1))) hits.add(new Hit(MIPUSH, m.group(1), "接收器 " + m.group(2)));
        }

        Hits r = new Hits();
        for (Hit h : hits) {
            if (installed.contains(h.pkg)) r.byPkg.computeIfAbsent(h.pkg, k -> new ArrayList<>()).add(h);
        }
        addUidHits(r, NET_WL, secs.lines("netwl"));
        addUidHits(r, NET_BL, secs.lines("netbl"));
        return r;
    }

    /** 字段依次为名单类型（system-excidle、system 或 user）、包名和 UID。 */
    private static void parseIdle(List<String> lines, List<Hit> hits) {
        Set<String> system = new HashSet<>();
        for (String l : lines) {
            String[] f = l.trim().split(",");
            if (f.length >= 2 && "system".equals(f[0])) system.add(f[1]);
        }
        for (String l : lines) {
            String[] f = l.trim().split(",");
            if (f.length < 2) continue;
            // 系统级白名单里的应用必然也在“Doze 除外”名单里，只记前者
            if ("system-excidle".equals(f[0]) && system.contains(f[1])) continue;
            Tag t = "system".equals(f[0]) ? IDLE_SYS : "system-excidle".equals(f[0]) ? IDLE_EXC
                    : "user".equals(f[0]) ? IDLE_USER : null;
            if (t != null) hits.add(new Hit(t, f[1], l.trim()));
        }
    }

    /** 输出里每行一个包名，其余行（标题、空行）忽略。 */
    private static List<String> pkgLines(List<String> lines) {
        List<String> r = new ArrayList<>();
        for (String l : lines) {
            String p = l.trim();
            if (PKG_NAME.matcher(p).matches()) r.add(p);
        }
        return r;
    }

    /** 冒号后是空格分隔的 UID 列表，空名单用 none 表示。 */
    private static void addUidHits(Hits r, Tag tag, List<String> lines) {
        for (String l : lines) {
            int i = l.indexOf(':');
            if (i < 0) continue;
            for (String t : l.substring(i + 1).trim().split("\\s+")) {
                if (!t.matches("\\d+")) continue;
                int uid = Integer.parseInt(t);
                r.byUid.computeIfAbsent(uid, k -> new ArrayList<>()).add(new Hit(tag, "uid " + uid, "uid " + uid));
            }
        }
    }

    // 行首为进程名，括号内为 UID 和 PID，后面列出豁免类型。
    private static final Pattern SP_ENTRY = Pattern.compile(
            "^\\s+(\\S+?)(?:\\(u:\\d+(?:, p:\\d+)?\\))?\\s+\\{([^}]*)\\}\\s+\\{([^}]*)\\}");

    /**
     * dumpsys smartpower policy：顶格的是段名，缩进的是条目“名称 {来源} {豁免类别}”；
     * 返回是否读到了条目。
     */
    private static boolean parseSmartPower(List<String> lines, Set<String> installed, List<Hit> hits) {
        String part = "";
        boolean any = false;
        for (String l : lines) {
            if (!l.startsWith(" ")) {
                part = l.trim();
                continue;
            }
            any = true;
            String t = l.trim();
            if (part.startsWith("BroadcastProcessWhiteList")) {
                String owner = broadcastOwner(t, installed);
                if (owner != null) hits.add(new Hit(SP_BROADCAST, owner, t));
                continue;
            }
            Matcher m = SP_ENTRY.matcher(l);
            if (!m.find()) continue;
            String name = m.group(1);
            String source = "来源：" + trimList(m.group(2));
            List<String> actions = Arrays.asList(trimList(m.group(3)).split(",\\s*"));
            if (part.startsWith("PackageWhiteList")) {
                if (actions.contains("hibernation")) hits.add(new Hit(SP_HIBERNATION, name, source));
                if (actions.contains("screenon")) hits.add(new Hit(SP_SCREENON, name, source));
                if (actions.contains("alarm")) hits.add(new Hit(SP_ALARM, name, source));
                if (actions.contains("service")) hits.add(new Hit(SP_SERVICE, name, source));
                if (actions.contains("provider")) hits.add(new Hit(SP_PROVIDER, name, source));
            } else if (part.startsWith("ProcessWhiteList")) {
                String owner = Collector.owner(name, installed);
                if (owner != null) hits.add(new Hit(SP_PROC, owner, name + "（" + source + "）"));
            } else if (part.startsWith("UidWhiteList") || part.startsWith("PidWhiteList")) {
                String owner = Collector.owner(name, installed);
                if (owner != null) hits.add(new Hit(SP_DYNAMIC, owner, t));
            }
        }
        return any;
    }

    /** “default, ” → “default”。 */
    private static String trimList(String s) {
        String t = s.trim();
        while (t.endsWith(",")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    /**
     * 条目是“进程名 + 广播动作”直接拼接（如 org.example.demoandroid.intent.action.SCREEN_OFF），
     * 取能匹配上的最长包名。
     */
    private static String broadcastOwner(String entry, Set<String> installed) {
        String best = null;
        for (String p : installed) {
            if (!entry.startsWith(p) || entry.length() == p.length()) continue;
            String rest = entry.substring(p.length());
            boolean ok = rest.startsWith(":") || rest.startsWith("android.") || rest.startsWith("com.")
                    || rest.startsWith(p);
            if (ok && (best == null || p.length() > best.length())) best = p;
        }
        return best;
    }

    /** 格式 enable_<开关>_allowlist_<包>_…_wakeuplist_<包>_…；按下划线切，包名带下划线的认不出。 */
    private static void parseImmobulus(String v, Set<String> installed, List<Hit> hits) {
        Tag cur = null;
        for (String t : v.split("_")) {
            if ("allowlist".equals(t)) {
                cur = FREEZE_ALLOW;
            } else if ("wakeuplist".equals(t)) {
                cur = FREEZE_WAKE;
            } else if (cur != null && installed.contains(t)) {
                hits.add(new Hit(cur, t, cur == FREEZE_ALLOW ? "allowlist" : "wakeuplist"));
            }
        }
    }

    private ListParser() {
    }
}
