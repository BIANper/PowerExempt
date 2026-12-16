package local.powerexempt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 解析结果的数据结构；不依赖 Android，可以脱离手机测试。 */
final class Model {

    /** 进程状态在 batterystats 里的写法，与 STATE_NAMES 一一对应。 */
    static final String[] STATES = {"fg", "bg", "fgs", "cached"};
    static final String[] STATE_NAMES = {"前台", "后台", "前台服务", "缓存"};

    /**
     * 语义：危险（红）、注意（橙）、中性（灰）、安全（绿）；用在标签上依次是强豁免、一般豁免、只说明能力、受限。
     * 声明顺序即展示时的先后。
     */
    enum Semantic {DANGER, CAUTION, NEUTRAL, SAFE}

    /** 标签：应用在某个机制下的状态；group 是标签类型。 */
    static final class Tag {
        final String name;
        final String group;
        final Semantic semantic;
        /** 一两句话说明作用，详情页里显示在标签下面。 */
        final String desc;
        /** 来源、怎么查、怎么改，点标签或看说明页时显示。 */
        final String more;

        Tag(String name, String group, Semantic semantic, String desc, String more) {
            this.name = name;
            this.group = group;
            this.semantic = semantic;
            this.desc = desc;
            this.more = more;
        }
    }

    /** 一个包命中的某条名单，raw 是名单里的原始条目。 */
    static final class Hit {
        final Tag tag;
        final String pkg;
        final String raw;

        Hit(Tag tag, String pkg, String raw) {
            this.tag = tag;
            this.pkg = pkg;
            this.raw = raw;
        }
    }

    /** 列表行此刻的运行状态，由进程与服务推出。 */
    enum Status {
        NONE(""), TOP("前台"), FGS("前台服务"), FROZEN("已冻结"), BACKGROUND("后台运行"), CACHED("缓存");

        final String label;

        Status(String label) {
            this.label = label;
        }
    }

    /**
     * 列表里的一行：独占 UID 的包、共享 UID 里的一个包、共享 UID 未归属到包的部分，
     * 或没有包的系统 UID。
     */
    static final class Row {
        final int uid;
        /** 整个 UID 的唤醒、蓝牙、冻结统计；同一 UID 拆出的各行共用一份。 */
        final UidStats stats;
        final List<String> pkgs = new ArrayList<>();
        String label;
        boolean thirdParty;

        /** 耗电（mAh）：总计与熄屏期间，以及各自按分项（cpu、screen 等）的构成。 */
        double total, screenOff;
        final Map<String, Double> comps = new LinkedHashMap<>();
        final Map<String, Double> offComps = new LinkedHashMap<>();
        /** 按进程状态（键见 STATES）：耗电、其中各分项、处在该状态的时长（毫秒）。 */
        final Map<String, Double> stateMah = new HashMap<>();
        final Map<String, Map<String, Double>> stateComps = new LinkedHashMap<>();
        final Map<String, Long> stateMs = new LinkedHashMap<>();
        /** batterystats --usage 里这个 UID 的原文。 */
        String raw = "";

        /** 命中的名单，按标签的语义从强豁免到受限排；buckets 是各包的待机分组。 */
        final List<Hit> hits = new ArrayList<>();
        final Map<String, Integer> buckets = new LinkedHashMap<>();

        /** 共享 UID 拆出来的行：sharedCount 为共用该 UID 的包数，uidRow 是整个 UID 的耗电。 */
        int sharedCount;
        Row uidRow;
        /** 共享 UID 里不对应任何包的进程与非 CPU 耗电。 */
        boolean residual;
        /** 本行各进程的 CPU 时间（毫秒）及合计，uidCpuMs 是整个 UID 的合计。 */
        final Map<String, Long> procs = new LinkedHashMap<>();
        long cpuMs, uidCpuMs;

        /** 此刻在运行的进程与服务。 */
        final List<ProcNow> running = new ArrayList<>();
        final List<SvcNow> services = new ArrayList<>();
        /** 通过小米推送下发通知时建立的渠道；notificationsOff 表示整个应用的通知被关掉。 */
        final List<PushChannel> pushChannels = new ArrayList<>();
        boolean notificationsOff;
        /** 闹钟服务里本行各包的闹钟（按包记，共享 UID 的各行各有各的），触发次数多的在前。 */
        final List<Alarm> alarms = new ArrayList<>();

        private String key;

        Row(int uid, UidStats stats) {
            this.uid = uid;
            this.stats = stats;
        }

        /** 行在列表里的标识。解析完成后才会取，取过一次就记着：列表滚动时每一帧都要用到各行的标识。 */
        String key() {
            if (key == null) key = uid + "/" + (residual ? "*" : pkgs.isEmpty() ? "" : pkgs.get(0));
            return key;
        }

        boolean shared() {
            return sharedCount > 1;
        }

        /** 耗电是按进程 CPU 时间从共享 UID 里估算出来的。 */
        boolean estimated() {
            return uidRow != null;
        }

        /** UID 级统计只在独占 UID 的行和“未归属到包”行上展示，避免同一数字重复出现。 */
        boolean ownsUidStats() {
            return !shared() || residual;
        }

        double state(String s) {
            return stateMah.getOrDefault(s, 0.0);
        }

        /** 后台合计 = 后台 + 前台服务 + 缓存。 */
        double background() {
            return state("bg") + state("fgs") + state("cached");
        }

        /** 不分前后台的部分，主要是屏幕。 */
        double stateless() {
            return Math.max(0, total - state("fg") - background());
        }

        boolean hasTag(Tag t) {
            for (Hit h : hits) if (h.tag == t) return true;
            return false;
        }

        /** 命中的名单种类，每种一次，顺序同 hits。 */
        List<Tag> tags() {
            List<Tag> l = new ArrayList<>();
            for (Hit h : hits) if (!l.contains(h.tag)) l.add(h.tag);
            return l;
        }

        int foregroundServices() {
            int n = 0;
            for (SvcNow s : services) if (s.foreground) n++;
            return n;
        }

        Status status() {
            if (running.isEmpty()) return Status.NONE;
            boolean active = false, allFrozen = true;
            for (ProcNow p : running) {
                if (p.state.equals("TOP") || p.state.equals("TPSL")) return Status.TOP;
                if (!p.frozen) allFrozen = false;
                if (!p.cached()) active = true;
            }
            if (foregroundServices() > 0) return Status.FGS;
            if (allFrozen) return Status.FROZEN;
            return active ? Status.BACKGROUND : Status.CACHED;
        }
    }

    /** 整个 UID 的统计：唤醒闹钟、蓝牙实际使用、冻结与解冻。 */
    static final class UidStats {
        int wakeupAlarms;
        final Map<String, Integer> alarmTags = new LinkedHashMap<>();
        /** 蓝牙扫描：次数、实际扫描时长与其中后台时长（毫秒）、扫描结果数。 */
        int btScans;
        long btScanMs, btScanBgMs;
        int btResults;
        /**
         * 交给系统代为扫描（PendingIntent）的注册时间，以及在后台发起扫描被系统拒绝的次数。
         * 后者是 HyperOS 蓝牙服务的检查（HyperScanController.isAllowToScan，云控开关 checkForeground）：
         * 应用不在前台、也没有前台服务时发起扫描，直接返回不允许，扫描不会开始。
         */
        final List<String> btPiScans = new ArrayList<>();
        int btControlled;
        /** 流量（字节，收发合计）：移动数据、Wi-Fi，以及其中应用在后台时的量。 */
        long mobileBytes, wifiBytes, mobileBgBytes, wifiBgBytes;
        /** 手机在休眠中被发给它的网络数据叫醒的次数，分移动数据和 Wi-Fi。 */
        int mobileWakeups, wifiWakeups;
        /** 移动网络的射频因为它的数据而工作的时长（毫秒）和次数。 */
        long mobileActiveMs;
        int mobileActiveCount;
        /** 经移动数据收发的数据包数（收发合计）：系统大致按它分摊整机的移动网络耗电。 */
        long mobilePackets;
        /** 持有部分唤醒锁（让 CPU 在熄屏后不睡）的时长（毫秒）与其中在后台的；wakelocks 是按名称的时长和次数，久的在前。 */
        long wakelockMs, wakelockBgMs;
        final List<Stat> wakelocks = new ArrayList<>();
        /** 系统调度的后台作业：名称、运行时长、次数，久的在前。 */
        final List<Stat> jobs = new ArrayList<>();
        /** 用到的硬件：时长（毫秒）与次数。 */
        long gpsMs, wifiScanMs, cameraMs, audioMs, videoMs, flashlightMs;
        int gpsCount, wifiScans, cameraCount;
        int freezes, thaws, deaths;
        final Map<String, Integer> freezeReasons = new LinkedHashMap<>();
        final Map<String, Integer> thawReasons = new LinkedHashMap<>();
        /** 最近的冻结/解冻事件，新的在前。 */
        final List<String> recentFreeze = new ArrayList<>();
    }

    /** 此刻在运行的进程；state 是系统进程状态缩写，如 TOP、FGS、CEM。 */
    static final class ProcNow {
        int pid, uid;
        String name, state;
        boolean frozen;

        /** 留在内存里待复用、正常不该再干活的进程。 */
        boolean cached() {
            return state.equals("CAC") || state.equals("CACC") || state.equals("CRE") || state.equals("CEM");
        }
    }

    /** 此刻存在的服务：是否前台服务及类型，由谁启动、被谁绑定。 */
    static final class SvcNow {
        int uid = -1;
        String pkg, name, fgsTypes = "", caller = "";
        boolean foreground;
        final List<String> clients = new ArrayList<>();
    }

    /** 小米推送渠道：id、被系统截断的名称、重要性（0=已关，1 最低 … 4 紧急）。 */
    static final class PushChannel {
        String id, name;
        int importance;
    }

    /** 名称、累计时长（毫秒）、次数。 */
    static final class Stat {
        final String name;
        final long ms;
        final int count;

        Stat(String name, long ms, int count) {
            this.name = name;
            this.ms = ms;
            this.count = count;
        }
    }

    /**
     * 闹钟服务里的一个闹钟（同一个包里按名称和是否唤醒合并）。闹钟服务从开机算起，和耗电统计不是同一个起点。
     * count 是开机以来触发的次数，lastAgoMs 是上一次触发距今多久（没触发过为 -1）；
     * 此刻排着时 pending 大于 0（同名的可能排着好几个）：nextInMs 是最近一个距今多久触发（已到点还没发出时为负），
     * repeatMs 是重复的间隔（0 为一次性），windowMs 是系统可以把它往后推多久（0 为准时）。
     */
    static final class Alarm {
        final String pkg, name;
        /** 到点时把休眠中的手机叫醒；否则等手机醒着时再顺带触发。 */
        final boolean wakeup;
        int count;
        long lastAgoMs = -1;
        int pending;
        long nextInMs, repeatMs, windowMs;

        Alarm(String pkg, String name, boolean wakeup) {
            this.pkg = pkg;
            this.name = name;
            this.wakeup = wakeup;
        }
    }

    /** 整机层面的数据：实测放电、休眠、耗电分项、唤醒原因、蓝牙分摊、冻结记录、信号与亮度的分布。 */
    static final class SystemInfo {
        /** 电量计实测（mAh）：总放电、熄屏、息屏显示、浅度与深度休眠期间。 */
        double dischargeMah, screenOffMah, screenDozeMah, lightDozeMah, deepDozeMah;
        /** 同一段时间里系统显示的电量百分比掉了多少（状态栏的口径，和按 mAh 算的不严格一致）。 */
        int dischargePct;
        long deepIdleMs, lightIdleMs, powerSaveMs;
        int deepIdleCount, lightIdleCount;
        /** 系统估算的整机耗电分项（mAh），以及不在任何分项里的部分。 */
        final Map<String, Double> globalComps = new LinkedHashMap<>();
        double unitemized;
        /** 各分项分给应用的合计（mAh）：系统输出里每个分项后面的“apps:”。 */
        final Map<String, Double> globalAppsComps = new LinkedHashMap<>();
        /** 唤醒原因按次数降序，内核唤醒锁按持有时长降序。 */
        final List<Stat> wakeReasons = new ArrayList<>();
        final List<Stat> kernelWakelocks = new ArrayList<>();
        /** 蓝牙耗电被平均分给多个 UID 时为 true。 */
        boolean btEvenSplit;
        int btSplitCount;
        double btSplitEach;
        /** 冻结记录覆盖的时间范围、此刻被冻结的进程数、整机的解冻原因计数。 */
        String freezeFrom = "", freezeTo = "";
        int frozenNow;
        final Map<String, Integer> thawReasons = new LinkedHashMap<>();
        /** Doze 时间参数（毫秒），键为 dumpsys deviceidle Settings 里的名称。 */
        final Map<String, Long> idleSettings = new LinkedHashMap<>();
        /** 各档停留的时长（毫秒），从弱到强五档：移动网络信号、Wi-Fi 信号；从暗到亮五档：亮屏时的屏幕亮度。没读到时为空。 */
        long[] signalMs = {}, wifiSignalMs = {}, brightnessMs = {};
        /** 整机流量（字节，收发合计），以及经移动数据收发的数据包数。 */
        long mobileBytes, wifiBytes, mobilePackets;
        /** 移动网络射频处在工作状态的时长（毫秒）和次数。 */
        long mobileActiveMs;
        int mobileActiveCount;
        /** 所有应用持有部分唤醒锁的合计时长（毫秒，同时持有的不重复算）。 */
        long wakelockMs;
        /** 开机多久了（毫秒，含休眠）：闹钟服务的统计从开机算起。没读到为 0。 */
        long uptimeMs;
    }

    static final class Snapshot {
        final List<Row> rows = new ArrayList<>();
        final SystemInfo sys = new SystemInfo();
        /** 每个 UID 的统计（含没有出现在列表里的 UID），以及 UID 的显示名。 */
        final Map<Integer, UidStats> uidStats = new HashMap<>();
        final Map<Integer, String> uidNames = new HashMap<>();
        /** 电池容量与系统估算的总耗电（mAh）。 */
        double capacity, drain;
        /** 用电池的时长、其中熄屏的时长（毫秒），以及统计开始的时刻。 */
        long onBatteryMs, screenOffMs, startClock;
        /**
         * 统计开始那一刻的电量百分比，没读到为 -1；startUnplugged 表示那一刻是刚拔下充电器。
         * 系统的耗电统计不是从充到 100% 算起：拔下充电器、且当时电量较高时清零重来，所以这里不一定是 100。
         */
        int startLevel = -1;
        boolean startUnplugged;
        final List<String> warnings = new ArrayList<>();
        /** 闹钟服务里的全部闹钟；各行自己的那些在 Row.alarms。 */
        final List<Alarm> alarms = new ArrayList<>();

        UidStats statsOf(int uid) {
            return uidStats.computeIfAbsent(uid, k -> new UidStats());
        }

        Row newRow(int uid) {
            return new Row(uid, statsOf(uid));
        }
    }

    private Model() {
    }
}
