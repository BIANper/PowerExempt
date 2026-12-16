package local.powerexempt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import local.powerexempt.Collector.Sections;
import local.powerexempt.Model.Row;
import local.powerexempt.Model.Snapshot;
import local.powerexempt.Model.Stat;
import local.powerexempt.Model.SystemInfo;
import local.powerexempt.Model.UidStats;

/** 耗电与休眠：batterystats 的按 UID 估算（--usage）和计数器（-c），以及 Doze 的时间参数。 */
final class PowerParser {

    static final String[][] COMMANDS = {
            // 完整的 dumpsys batterystats 有二十多 MB，只取估算段和用得到的几类计数行
            {"usage", "dumpsys batterystats --usage"},
            {"checkin", "dumpsys batterystats -c | grep -E '^9,[0-9]+,l,(bt|pr|wua|blem|kwl|wr|dc|m|nt|awl|wl|jb|sr|wfl|cam|aud|vid|fla|gn|sgt|wsgt|br),'"},
            {"idle_settings", "dumpsys deviceidle | sed -n '/^  Settings:/,/^  Idling history/p'"},
    };

    /**
     * 电池历史里最后一次统计清零之后的第一行：带着那一刻的电量和插拔状态。
     * 要整段导出历史才取得到，比其余命令加起来还慢，而结果只在统计清零后才变：所以不放进每次刷新的脚本，
     * 由调用方在统计起点变了的时候单独跑一次。
     */
    static final String RESET_SCRIPT = "dumpsys batterystats --history | grep -A1 'RESET:TIME' | tail -1";

    // ---------- batterystats --usage ----------

    private static final Pattern CAPACITY = Pattern.compile("Capacity: ([\\d.]+), Computed drain: ([\\d.]+)");
    // 合成示例为 screen: 10 apps: 10 duration: 1h。
    private static final Pattern GLOBAL_COMP = Pattern.compile("^\\s+([a-z_]+): ([\\d.]+) apps: ([\\d.]+)");
    // 合成示例为 UID u0a1: 10 fg: 4 (1m) bg: 6 (2m)。
    private static final Pattern UID_LINE = Pattern.compile("^\\s+UID (\\S+): ([\\d.]+)(.*)$");
    private static final Pattern STATE = Pattern.compile("\\b(fg|bg|fgs|cached): ([\\d.]+)(?: \\(([^)]*)\\))?");
    // 分项行里 cpu=1.2 是总量，cpu:bg=0.8 是某个状态下的量
    private static final Pattern COMP = Pattern.compile("(?<![:\\w])([a-z_]+)=([\\d.]+)");
    private static final Pattern STATE_COMP = Pattern.compile("([a-z_]+):(fg|bg|fgs|cached)=([\\d.]+)");

    /** 每个 UID 的耗电，同时填整机的容量、总耗电和分项；返回的行还没有包名和标题。 */
    static Map<Integer, Row> parseUsage(Sections secs, Snapshot snap) {
        Map<Integer, Row> rows = new LinkedHashMap<>();
        Row cur = null;
        StringBuilder raw = null;
        int global = 0; // 0 未到 Global，1 在 Global 的分项段，2 已过
        double deviceSum = 0, appsSum = 0;
        for (String l : secs.lines("usage")) {
            if (global == 0 && l.trim().equals("Global")) {
                global = 1;
                continue;
            }
            if (global == 1) {
                Matcher g = GLOBAL_COMP.matcher(l);
                if (g.find()) {
                    double device = Double.parseDouble(g.group(2)), apps = Double.parseDouble(g.group(3));
                    // 单个分项不该大于系统给的总耗电（上面的 Computed drain）。有的机型会在某一项给出离谱的值（见过十多亿 mAh），
                    // 照原样显示、照样计入，只在首页提示里点名，方便对照原始输出
                    if (snap.drain > 0 && device > snap.drain) {
                        snap.warnings.add("系统给的“" + Fmt.comp(g.group(1)) + "”分项是 " + Fmt.num(device)
                                + " mAh，比总耗电 " + Fmt.num(snap.drain) + " mAh 还大，数值异常；首页的“其他”和各分项的合计因此偏大");
                    }
                    snap.sys.globalComps.put(g.group(1), device);
                    snap.sys.globalAppsComps.put(g.group(1), apps);
                    deviceSum += device;
                    appsSum += apps;
                    continue;
                }
                global = 2;
                // 正常时整机各分项的合计和分给应用的合计差不多；系统重新汇总的中途读到的，整机一侧只有最近一小段，
                // 合计还不到应用一侧的一半。看合计而不看单个分项：个别分项两边本来就可能差得远，不能据此报警
                if (appsSum >= 10 && deviceSum < appsSum / 2) snap.warnings.add("系统这一次给出的耗电估算不完整（整机分项远小于各应用合计），多半正在重新汇总，各应用的耗电会偏小；稍后刷新再看");
                double sum = 0;
                for (double v : snap.sys.globalComps.values()) sum += v;
                snap.sys.unitemized = Math.max(0, snap.drain - sum);
            }
            Matcher cap = CAPACITY.matcher(l);
            if (cap.find()) {
                snap.capacity = Double.parseDouble(cap.group(1));
                snap.drain = Double.parseDouble(cap.group(2));
                continue;
            }
            Matcher m = UID_LINE.matcher(l);
            if (m.find()) {
                if (cur != null) cur.raw = raw.toString().trim();
                int uid = Collector.parseUid(m.group(1));
                if (uid < 0) {
                    cur = null;
                    continue;
                }
                cur = rows.computeIfAbsent(uid, snap::newRow);
                cur.total = Double.parseDouble(m.group(2));
                Matcher s = STATE.matcher(m.group(3));
                while (s.find()) {
                    cur.stateMah.put(s.group(1), Double.parseDouble(s.group(2)));
                    if (s.group(3) != null) cur.stateMs.put(s.group(1), Collector.durationMs(s.group(3)));
                }
                raw = new StringBuilder(l.trim()).append('\n');
                continue;
            }
            if (cur == null) continue;
            String t = l.trim();
            if (t.isEmpty()) continue;
            raw.append(t).append('\n');
            if (t.startsWith("(on battery, screen off")) {
                Matcher c = COMP.matcher(t);
                while (c.find()) {
                    double v = Double.parseDouble(c.group(2));
                    cur.screenOff += v;
                    cur.offComps.merge(c.group(1), v, Double::sum);
                }
            } else if (!t.startsWith("(")) {
                Matcher c = COMP.matcher(t);
                while (c.find()) cur.comps.merge(c.group(1), Double.parseDouble(c.group(2)), Double::sum);
                Matcher sc = STATE_COMP.matcher(t);
                while (sc.find()) {
                    cur.stateComps.computeIfAbsent(sc.group(2), k -> new LinkedHashMap<>())
                            .merge(sc.group(1), Double.parseDouble(sc.group(3)), Double::sum);
                }
            }
        }
        if (cur != null) cur.raw = raw.toString().trim();
        detectBluetoothSplit(rows.values(), snap.sys);
        return rows;
    }

    /**
     * 部分系统把蓝牙耗电近乎平均地分给多个 UID（与各自实际扫描量无关）；
     * 三个以上 UID 的蓝牙值相差不到 10% 时视为平均分摊。
     */
    private static void detectBluetoothSplit(Collection<Row> usage, SystemInfo sys) {
        List<Double> v = new ArrayList<>();
        for (Row r : usage) {
            double b = r.comps.getOrDefault("bluetooth", 0.0);
            if (b >= 1) v.add(b);
        }
        if (v.size() < 3) return;
        double max = Collections.max(v), min = Collections.min(v), sum = 0;
        for (double b : v) sum += b;
        if ((max - min) / max < 0.1) {
            sys.btEvenSplit = true;
            sys.btSplitCount = v.size();
            sys.btSplitEach = sum / v.size();
        }
    }

    // ---------- batterystats -c ----------

    // 进程名带引号、可能含逗号，单独用正则取
    private static final Pattern PROC_CPU = Pattern.compile("^9,(\\d+),l,pr,\"(.*)\",(\\d+),(\\d+),");

    /**
     * 行格式“9,uid,l,类型,字段…”，下标从 0 数。填统计时长、唤醒、蓝牙扫描、实测放电和休眠时长，
     * 各 UID 的流量与网络唤醒、唤醒锁、作业、硬件使用，以及整机的信号、亮度分布；
     * 返回每个 UID 各进程的 CPU 时间（毫秒），用于拆分共享 UID。
     */
    static Map<Integer, Map<String, Long>> parseCheckin(Sections secs, Snapshot snap) {
        Map<Integer, Map<String, Long>> procCpu = new HashMap<>();
        SystemInfo sys = snap.sys;
        for (String l : secs.lines("checkin")) {
            String t = l.trim();
            Matcher m = PROC_CPU.matcher(t);
            if (m.find()) {
                long ms = Long.parseLong(m.group(3)) + Long.parseLong(m.group(4));
                procCpu.computeIfAbsent(Integer.parseInt(m.group(1)), k -> new HashMap<>()).merge(m.group(2), ms, Long::sum);
                continue;
            }
            String[] f = t.split(",");
            try {
                int uid = Integer.parseInt(f[1]);
                switch (f[3]) {
                    case "bt": // [5] 用电池时长 [9] 统计开始时刻 [10] 其中熄屏时长
                        snap.onBatteryMs = Long.parseLong(f[5]);
                        snap.startClock = Long.parseLong(f[9]);
                        snap.screenOffMs = Long.parseLong(f[10]);
                        break;
                    case "wua": { // 唤醒闹钟：名称，末字段是次数
                        UidStats s = snap.statsOf(uid);
                        int n = Integer.parseInt(f[f.length - 1]);
                        s.wakeupAlarms += n;
                        if (n > 0) s.alarmTags.merge(join(f, 4, f.length - 1).replace("*walarm*:", ""), n, Integer::sum);
                        break;
                    }
                    case "blem": { // 蓝牙扫描：[5] 次数 [7] 实际扫描时长 [8] 其中后台 [9] 结果数
                        UidStats s = snap.statsOf(uid);
                        s.btScans = Integer.parseInt(f[5]);
                        s.btScanMs = Long.parseLong(f[7]);
                        s.btScanBgMs = Long.parseLong(f[8]);
                        s.btResults = Integer.parseInt(f[9]);
                        break;
                    }
                    case "kwl": // 内核唤醒锁：名称，时长，次数，后面还有当前与最长持有时长两项不用
                        sys.kernelWakelocks.add(nameMsCount(f, 2));
                        break;
                    case "wr": // 唤醒原因：名称，时长，次数
                        sys.wakeReasons.add(nameMsCount(f, 0));
                        break;
                    case "dc": // [5] 电量百分比的降幅；电量计实测放电（mAh）：[8] 总 [9] 熄屏 [11] 息屏显示 [12] 浅休眠 [13] 深休眠
                        sys.dischargePct = Integer.parseInt(f[5]);
                        sys.dischargeMah = Double.parseDouble(f[8]);
                        sys.screenOffMah = Double.parseDouble(f[9]);
                        sys.screenDozeMah = Double.parseDouble(f[11]);
                        sys.lightDozeMah = Double.parseDouble(f[12]);
                        sys.deepDozeMah = Double.parseDouble(f[13]);
                        break;
                    case "nt": { // 流量（字节）：[4][5] 移动收发 [6][7] Wi-Fi 收发 [8][9] 移动收发的包数 [12][13] 移动射频工作的时长（微秒）与次数
                        // [16][17] 被移动数据、Wi-Fi 的数据包叫醒的次数 [18]–[21] 同 [4]–[7]，只算应用在后台时
                        UidStats s = snap.statsOf(uid);
                        s.mobileBytes = Long.parseLong(f[4]) + Long.parseLong(f[5]);
                        s.mobilePackets = Long.parseLong(f[8]) + Long.parseLong(f[9]);
                        s.wifiBytes = Long.parseLong(f[6]) + Long.parseLong(f[7]);
                        s.mobileActiveMs = Long.parseLong(f[12]) / 1000;
                        s.mobileActiveCount = Integer.parseInt(f[13]);
                        s.mobileWakeups = Integer.parseInt(f[16]);
                        s.wifiWakeups = Integer.parseInt(f[17]);
                        s.mobileBgBytes = Long.parseLong(f[18]) + Long.parseLong(f[19]);
                        s.wifiBgBytes = Long.parseLong(f[20]) + Long.parseLong(f[21]);
                        break;
                    }
                    case "awl": { // 部分唤醒锁合计：[4] 时长 [5] 其中在后台
                        UidStats s = snap.statsOf(uid);
                        s.wakelockMs = Long.parseLong(f[4]);
                        s.wakelockBgMs = Long.parseLong(f[5]);
                        break;
                    }
                    case "wl": { // 一把唤醒锁：名称后面是全屏、部分、后台部分、窗口四组各六个字段；部分那组的第 3、6 个是次数和实际持有的时长
                        int p = f.length - 18;
                        if (!"p".equals(f[p + 1])) break;
                        long ms = Long.parseLong(f[p + 5]);
                        if (ms > 0) snap.statsOf(uid).wakelocks.add(new Stat(join(f, 4, f.length - 24), ms, Integer.parseInt(f[p + 2])));
                        break;
                    }
                    case "jb": { // 后台作业：名称，时长，次数，后面两项是其中在后台的
                        Stat job = nameMsCount(f, 2);
                        if (job.count > 0) snap.statsOf(uid).jobs.add(job);
                        break;
                    }
                    case "sr": // 传感器：[4] 编号 [5] 时长 [6] 次数；编号各机型不同，只认固定的 -10000（GPS）
                        if ("-10000".equals(f[4])) {
                            UidStats s = snap.statsOf(uid);
                            s.gpsMs = Long.parseLong(f[5]);
                            s.gpsCount = Integer.parseInt(f[6]);
                        }
                        break;
                    case "wfl": { // Wi-Fi：[7] 扫描次数 [12] 实际扫描时长
                        UidStats s = snap.statsOf(uid);
                        s.wifiScans = Integer.parseInt(f[7]);
                        s.wifiScanMs = Long.parseLong(f[12]);
                        break;
                    }
                    case "cam": { // 相机：时长，次数
                        UidStats s = snap.statsOf(uid);
                        s.cameraMs = Long.parseLong(f[4]);
                        s.cameraCount = Integer.parseInt(f[5]);
                        break;
                    }
                    case "aud":
                        snap.statsOf(uid).audioMs = Long.parseLong(f[4]);
                        break;
                    case "vid":
                        snap.statsOf(uid).videoMs = Long.parseLong(f[4]);
                        break;
                    case "fla":
                        snap.statsOf(uid).flashlightMs = Long.parseLong(f[4]);
                        break;
                    case "gn": // 整机流量（字节）：[4][5] 移动收发 [6][7] Wi-Fi 收发 [8][9] 移动收发的包数
                        sys.mobileBytes = Long.parseLong(f[4]) + Long.parseLong(f[5]);
                        sys.wifiBytes = Long.parseLong(f[6]) + Long.parseLong(f[7]);
                        sys.mobilePackets = Long.parseLong(f[8]) + Long.parseLong(f[9]);
                        break;
                    case "sgt": // 移动网络信号从弱到强五档各停留多久
                        sys.signalMs = longs(f, 4);
                        break;
                    case "wsgt": // Wi-Fi 信号，同上
                        sys.wifiSignalMs = longs(f, 4);
                        break;
                    case "br": // 亮屏时屏幕亮度从暗到亮五档各停留多久
                        sys.brightnessMs = longs(f, 4);
                        break;
                    case "m": // 杂项：[7] 部分唤醒锁合计 [8] 移动射频工作时长 [11] 省电模式时长 [13][14] 深休眠时长与次数 [17] 移动射频工作次数 [19][20] 浅休眠
                        sys.wakelockMs = Long.parseLong(f[7]);
                        sys.mobileActiveMs = Long.parseLong(f[8]);
                        sys.mobileActiveCount = Integer.parseInt(f[17]);
                        sys.powerSaveMs = Long.parseLong(f[11]);
                        sys.deepIdleMs = Long.parseLong(f[13]);
                        sys.deepIdleCount = Integer.parseInt(f[14]);
                        sys.lightIdleMs = Long.parseLong(f[19]);
                        sys.lightIdleCount = Integer.parseInt(f[20]);
                        break;
                    default:
                        break;
                }
            } catch (RuntimeException ignored) {
                // 字段数或格式与预期不符时跳过该行
            }
        }
        sys.wakeReasons.sort((a, b) -> Integer.compare(b.count, a.count));
        sys.kernelWakelocks.sort((a, b) -> Long.compare(b.ms, a.ms));
        for (UidStats s : snap.uidStats.values()) {
            s.wakelocks.sort((a, b) -> Long.compare(b.ms, a.ms));
            s.jobs.sort((a, b) -> Long.compare(b.ms, a.ms));
        }
        return procCpu;
    }

    /** 从第 from 个字段到行尾都是整数。 */
    private static long[] longs(String[] f, int from) {
        long[] v = new long[f.length - from];
        for (int i = 0; i < v.length; i++) v[i] = Long.parseLong(f[from + i]);
        return v;
    }

    /** 名称（可能含逗号）后面依次是时长、次数；skip 是次数之后不用的字段数。 */
    private static Stat nameMsCount(String[] f, int skip) {
        int n = f.length - skip;
        return new Stat(join(f, 4, n - 2), Long.parseLong(f[n - 2]), Integer.parseInt(f[n - 1]));
    }

    /** 名称里可能有逗号，把 [from, to) 的字段拼回去并去掉两端引号。 */
    private static String join(String[] f, int from, int to) {
        String s = String.join(",", Arrays.copyOfRange(f, from, to));
        return s.length() > 1 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }

    // ---------- 统计从哪里算起 ----------

    // 重置后第一条记录带有日期、时间、三位数电量和充电状态。
    private static final Pattern RESET_LINE = Pattern.compile("^\\s*(\\d\\d-\\d\\d \\d\\d:\\d\\d):\\d\\d\\.\\d+ (\\d{1,3}) (.*)$");

    /**
     * 统计开始那一刻的电量和插拔状态，out 是 RESET_SCRIPT 的输出。历史里那一行和统计开始的时刻不一定落在同一分钟里，前后差一分钟以内都算对上
     * （按时刻本身比，跨零点、跨月也对）；对不上（历史被截断，或清零不是这一次）就不取。
     */
    static void parseReset(String out, Snapshot snap) {
        for (String l : out.split("\n")) {
            Matcher m = RESET_LINE.matcher(l);
            if (!m.find()) continue;
            String at = m.group(1);
            boolean same = false;
            for (long shift = -60_000; shift <= 60_000; shift += 60_000) same |= at.equals(Fmt.clock(snap.startClock + shift));
            if (!same) continue;
            snap.startLevel = Integer.parseInt(m.group(2));
            snap.startUnplugged = m.group(3).contains("plug=none");
        }
    }

    // ---------- dumpsys deviceidle ----------

    // 例：    idle_to=+1h0m0s0ms
    private static final Pattern IDLE_SETTING = Pattern.compile("^\\s+(\\w+)=\\+([0-9hms]+)$");

    static void parseIdleSettings(Sections secs, SystemInfo sys) {
        for (String l : secs.lines("idle_settings")) {
            Matcher m = IDLE_SETTING.matcher(l);
            if (m.find()) sys.idleSettings.put(m.group(1), Collector.durationMs(m.group(2)));
        }
    }

    private PowerParser() {
    }
}
