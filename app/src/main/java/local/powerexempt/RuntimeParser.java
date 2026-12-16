package local.powerexempt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import local.powerexempt.Collector.Sections;
import local.powerexempt.Model.ProcNow;
import local.powerexempt.Model.PushChannel;
import local.powerexempt.Model.Row;
import local.powerexempt.Model.Snapshot;
import local.powerexempt.Model.SvcNow;
import local.powerexempt.Model.UidStats;

/** 应用的运行情况：此刻的进程与服务、冻结与解冻记录、蓝牙扫描登记、小米推送渠道。 */
final class RuntimeParser {

    static final String[][] COMMANDS = {
            {"lru", "dumpsys activity lru"},
            {"services", "dumpsys activity services"},
            {"greezer", "dumpsys greezer"},
            // 通知和蓝牙的完整输出里有通知内容、设备名等，在手机上先截到只剩用得着的行
            {"notif", "dumpsys notification | grep -F -e \"mId='mipush|\" -e 'AppSettings: '"},
            {"btscan", "dumpsys bluetooth_manager | sed -n '/Controlled Background Scanner/,/^Profile:/p'"},
    };

    /** 要在行组装好之后调用：进程、服务和推送渠道直接挂到 snap.rows 上。 */
    static void parse(Sections secs, Snapshot snap, Map<String, Integer> uidOf) {
        parseBluetoothScans(secs.lines("btscan"), snap, uidOf);
        Set<Integer> frozen = parseGreezer(secs.lines("greezer"), snap);
        attach(snap, parseLru(secs.lines("lru"), frozen), parseServices(secs.lines("services")), uidOf);
        parsePush(secs.lines("notif"), snap);
    }

    // ---------- dumpsys bluetooth_manager ----------

    // 扫描统计行以包名和括号内的次数开头。
    private static final Pattern BT_COUNT = Pattern.compile("^\\s+(\\S+) \\((\\d+)\\)\\s*$");
    // 扫描事件包含时间戳、操作类型和包名。
    private static final Pattern BT_PI = Pattern.compile("^(\\S+?)registerPiAndStartScan (\\S+)");

    /** 交给系统代为扫描（PendingIntent）的登记记录，以及在后台发起扫描被系统拒绝的次数（“Controlled Background Scanner”一段）。 */
    private static void parseBluetoothScans(List<String> lines, Snapshot snap, Map<String, Integer> uidOf) {
        boolean inCount = false;
        for (String l : lines) {
            if (l.contains("CallingPackage(Count)")) {
                inCount = true;
                continue;
            }
            Matcher pi = BT_PI.matcher(l.trim());
            if (pi.find()) {
                Integer uid = uidOf.get(pi.group(2));
                if (uid != null) snap.statsOf(uid).btPiScans.add(time(pi.group(1)));
                continue;
            }
            if (!inCount) continue;
            Matcher m = BT_COUNT.matcher(l);
            if (m.find()) {
                Integer uid = uidOf.get(m.group(1));
                if (uid != null) snap.statsOf(uid).btControlled += Integer.parseInt(m.group(2));
            } else {
                inCount = false;
            }
        }
    }

    // ---------- dumpsys greezer ----------

    // 历史记录每行顶格以时间开头；输出里其余的统计行不用
    private static final Pattern GZ_TIME = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2}T[\\d:.]+) - (.*)$");
    // FZ 记录包含 UID、PID 列表和冻结原因。
    private static final Pattern GZ_FZ = Pattern.compile("^FZ uid = (\\d+) .*?reason : (.+?) caller");
    // THAW 记录使用相同字段表示解冻。
    private static final Pattern GZ_THAW = Pattern.compile("^THAW uid = (\\d+) .*?reason : (.+?) caller");
    // LM 是启动应用时的批量冻结，IM 后接场景名，方括号内列出 UID。
    private static final Pattern GZ_LIST_FZ = Pattern.compile("^(LM|IM \\w+) FZ \\[\\d+\\] uid = \\[([\\d ]*)\\]");
    // 批量超时解冻以 timeout THAW 标记。
    private static final Pattern GZ_LIST_THAW = Pattern.compile("^(LM|IM)( \\w+)? THAW uid = \\[([\\d ]*)\\]");
    private static final Pattern GZ_DIED = Pattern.compile("^Died uid = (\\d+)");
    private static final Pattern NUMBER = Pattern.compile("\\d+");

    /** 启动或场景结束后的整批解冻，不代表应用被叫醒。 */
    static final String THAW_LAUNCH_END = "启动结束", THAW_SCENE_END = "场景结束";

    /** 冻结历史按 UID 汇总，返回此刻被冻结的进程号。 */
    private static Set<Integer> parseGreezer(List<String> lines, Snapshot snap) {
        Set<Integer> frozen = new HashSet<>();
        for (String l : lines) {
            if (l.startsWith("Frozen processes")) {
                frozen.addAll(numbers(l));
                continue;
            }
            Matcher tm = GZ_TIME.matcher(l);
            if (!tm.find()) continue;
            String when = time(tm.group(1));
            if (snap.sys.freezeFrom.isEmpty()) snap.sys.freezeFrom = when;
            snap.sys.freezeTo = when;
            String ev = tm.group(2).trim();
            Matcher m;
            if ((m = GZ_FZ.matcher(ev)).find()) {
                freeze(snap, Integer.parseInt(m.group(1)), reason(m.group(2), FREEZE_WORDS), when);
            } else if ((m = GZ_THAW.matcher(ev)).find()) {
                thaw(snap, Integer.parseInt(m.group(1)), reason(m.group(2), THAW_WORDS), when);
            } else if ((m = GZ_LIST_FZ.matcher(ev)).find()) {
                String r = m.group(1).equals("LM") ? "启动应用时冻结" : "场景冻结（" + m.group(1).substring(3) + "）";
                for (int uid : numbers(m.group(2))) freeze(snap, uid, r, when);
            } else if ((m = GZ_LIST_THAW.matcher(ev)).find()) {
                String r = m.group(1).equals("LM") ? THAW_LAUNCH_END : THAW_SCENE_END;
                for (int uid : numbers(m.group(3))) thaw(snap, uid, r, when);
            } else if ((m = GZ_DIED.matcher(ev)).find()) {
                snap.statsOf(Integer.parseInt(m.group(1))).deaths++;
            }
        }
        snap.sys.frozenNow = frozen.size();
        return frozen;
    }

    private static void freeze(Snapshot snap, int uid, String reason, String when) {
        UidStats s = snap.statsOf(uid);
        s.freezes++;
        s.freezeReasons.merge(reason, 1, Integer::sum);
        recent(s, when + " 冻结：" + reason);
    }

    private static void thaw(Snapshot snap, int uid, String reason, String when) {
        UidStats s = snap.statsOf(uid);
        s.thaws++;
        s.thawReasons.merge(reason, 1, Integer::sum);
        snap.sys.thawReasons.merge(reason, 1, Integer::sum);
        recent(s, when + " 解冻：" + reason);
    }

    private static void recent(UidStats s, String event) {
        s.recentFreeze.add(0, event);
        if (s.recentFreeze.size() > 10) s.recentFreeze.remove(10);
    }

    private static List<Integer> numbers(String s) {
        List<Integer> r = new ArrayList<>();
        Matcher m = NUMBER.matcher(s);
        while (m.find()) r.add(Integer.parseInt(m.group()));
        return r;
    }

    /** 将 ISO 格式的时间戳缩短为月、日和时分秒。 */
    private static String time(String iso) {
        return iso.length() >= 19 ? iso.substring(5, 10) + " " + iso.substring(11, 19) : iso;
    }

    /** 原因里的关键词与中文说法，按顺序取第一个包含的。 */
    private static final String[][] FREEZE_WORDS = {
            {"repeat", "再次冻结"}, {"from system", "系统冻结"}, {"tobg", "退到后台"}, {"packet", "网络包处理完"},
            {"screen_off", "熄屏"}, {"screen_on", "亮屏"},
    };
    private static final String[][] THAW_WORDS = {
            {"binder", "被其他进程调用"}, {"screen_on", "亮屏"}, {"network", "网络"}, {"net ", "网络"}, {"packet", "网络"},
            {"alarm", "闹钟"}, {"activity", "打开界面"}, {"broadcast", "广播"}, {"provider", "内容提供者被访问"},
            {"service", "服务"}, {"signal", "信号"}, {"ui_bar", "通知或状态栏"},
    };

    /** 常见原因翻成中文，括号里留原文；认不出的只留原文。 */
    private static String reason(String raw, String[][] words) {
        String r = raw.trim(), l = r.toLowerCase(Locale.ROOT);
        for (String[] w : words) if (l.contains(w[0])) return w[1] + "（" + r + "）";
        return r;
    }

    // ---------- dumpsys activity lru / services ----------

    // 进程行末尾为 PID、进程名及用户标识。
    private static final Pattern LRU = Pattern.compile("#\\s*\\d+:\\s+\\S+\\s+(?:\\+\\d+\\s+)?(\\S+)\\s+\\S+\\s+(\\d+):([^/\\s]+)/(\\S+)");
    // ServiceRecord 行包含服务所属的包名和组件。
    private static final Pattern SVC = Pattern.compile("\\* ServiceRecord\\{\\w+ u\\d+ ([^/\\s]+)/(\\S+?)(?: c:(\\S+))?\\}");
    // 只有四个空格缩进的 app=ProcessRecord 行才是服务自己的进程。
    private static final Pattern SVC_APP = Pattern.compile("^    app=ProcessRecord\\{\\w+ \\d+:[^/\\s]+/(\\S+)\\}");
    private static final Pattern SVC_FG = Pattern.compile("isForeground=true.*?types=0x([0-9a-fA-F]+)");
    private static final Pattern SVC_CALLER = Pattern.compile("recentCallingPackage=(\\S+)");
    private static final Pattern SVC_CLIENT = Pattern.compile("Client AppBindRecord\\{\\w+ ProcessRecord\\{\\w+ \\d+:([^/\\s]+)/");

    private static List<ProcNow> parseLru(List<String> lines, Set<Integer> frozen) {
        List<ProcNow> r = new ArrayList<>();
        for (String l : lines) {
            Matcher m = LRU.matcher(l);
            if (!m.find()) continue;
            ProcNow p = new ProcNow();
            p.state = m.group(1);
            p.pid = Integer.parseInt(m.group(2));
            p.name = m.group(3);
            p.uid = Collector.parseUid(m.group(4));
            p.frozen = frozen.contains(p.pid);
            r.add(p);
        }
        return r;
    }

    /** 一条 ServiceRecord 行开始一个服务，其后的几行是它的进程、前台类型、启动方和绑定方。 */
    private static List<SvcNow> parseServices(List<String> lines) {
        List<SvcNow> r = new ArrayList<>();
        SvcNow cur = null;
        for (String l : lines) {
            Matcher m = SVC.matcher(l);
            if (m.find()) {
                cur = new SvcNow();
                cur.pkg = m.group(1);
                cur.name = m.group(2);
                cur.caller = m.group(3) == null ? "" : m.group(3);
                r.add(cur);
                continue;
            }
            if (cur == null) continue;
            if ((m = SVC_APP.matcher(l)).find()) {
                cur.uid = Collector.parseUid(m.group(1));
            } else if ((m = SVC_FG.matcher(l)).find()) {
                cur.foreground = true;
                cur.fgsTypes = fgsTypes(Integer.parseUnsignedInt(m.group(1), 16));
            } else if ((m = SVC_CALLER.matcher(l)).find()) {
                if (cur.caller.isEmpty()) cur.caller = m.group(1);
            } else if ((m = SVC_CLIENT.matcher(l)).find()) {
                if (!cur.clients.contains(m.group(1))) cur.clients.add(m.group(1));
            }
        }
        return r;
    }

    /** 前台服务类型位（ServiceInfo.FOREGROUND_SERVICE_TYPE_*），下标即位号。 */
    private static final String[] FGS_TYPE_NAMES = {"数据同步", "媒体播放", "通话", "定位", "连接设备", "投屏录屏",
            "相机", "麦克风", "健康", "消息", "系统豁免", "短时任务", "文件管理", "媒体处理"};

    private static String fgsTypes(int bits) {
        List<String> r = new ArrayList<>();
        for (int i = 0; i < FGS_TYPE_NAMES.length; i++) if ((bits & (1 << i)) != 0) r.add(FGS_TYPE_NAMES[i]);
        if ((bits & (1 << 30)) != 0) r.add("特殊用途");
        return String.join("、", r);
    }

    /** 进程按进程名、服务按组件包名归到行上；共享 UID 里找不到包的归到“未归属到包”。 */
    private static void attach(Snapshot snap, List<ProcNow> procs, List<SvcNow> svcs, Map<String, Integer> uidOf) {
        Map<Integer, List<Row>> byUid = new HashMap<>();
        for (Row r : snap.rows) byUid.computeIfAbsent(r.uid, k -> new ArrayList<>()).add(r);
        for (ProcNow p : procs) {
            List<Row> rows = byUid.getOrDefault(p.uid, Collections.emptyList());
            List<String> pkgs = new ArrayList<>();
            for (Row r : rows) pkgs.addAll(r.pkgs);
            Row r = pick(rows, Collector.owner(p.name, pkgs));
            if (r != null) r.running.add(p);
        }
        for (SvcNow s : svcs) {
            int uid = s.uid >= 0 ? s.uid : uidOf.getOrDefault(s.pkg, -1);
            Row r = pick(byUid.getOrDefault(uid, Collections.emptyList()), s.pkg);
            if (r != null) r.services.add(s);
        }
    }

    /** 同一 UID 的几行里选包名对得上的；对不上时选“未归属到包”那一行。 */
    private static Row pick(List<Row> rows, String pkg) {
        if (rows.size() <= 1) return rows.isEmpty() ? null : rows.get(0);
        Row rest = null;
        for (Row r : rows) {
            if (r.residual) rest = r;
            else if (r.pkgs.contains(pkg)) return r;
        }
        return rest != null ? rest : rows.get(0);
    }

    // ---------- dumpsys notification ----------

    // 渠道标识示意为 mipush|org.example.demo|1。
    private static final Pattern PUSH_CH = Pattern.compile("mId='mipush\\|([^|']+)\\|([^']*)', mName=([^,]*),.*?mImportance=(-?\\d+)");
    // AppSettings 行包含包名、UID 和通知重要程度。
    private static final Pattern APP_SETTINGS = Pattern.compile("AppSettings: (\\S+) \\(\\d+\\) importance=(\\w+)");

    /** 小米推送渠道（同一渠道在输出里出现多次，按 id 去重，跳过已删除的）与整个应用的通知开关。 */
    private static void parsePush(List<String> lines, Snapshot snap) {
        Map<String, Map<String, PushChannel>> byPkg = new HashMap<>();
        Set<String> off = new HashSet<>();
        for (String l : lines) {
            Matcher m = PUSH_CH.matcher(l);
            if (m.find()) {
                if (l.contains("mDeleted=true")) continue;
                PushChannel c = new PushChannel();
                c.id = m.group(2);
                c.name = m.group(3).trim().replace("...", "…");
                c.importance = Integer.parseInt(m.group(4));
                byPkg.computeIfAbsent(m.group(1), k -> new LinkedHashMap<>()).putIfAbsent(c.id, c);
                continue;
            }
            Matcher a = APP_SETTINGS.matcher(l);
            if (a.find() && a.group(2).equals("NONE")) off.add(a.group(1));
        }
        for (Row r : snap.rows) {
            if (r.residual) continue;
            for (String p : r.pkgs) {
                Map<String, PushChannel> m = byPkg.get(p);
                if (m != null) r.pushChannels.addAll(m.values());
            }
            if (r.pkgs.size() == 1 && off.contains(r.pkgs.get(0))) r.notificationsOff = true;
        }
    }

    private RuntimeParser() {
    }
}
