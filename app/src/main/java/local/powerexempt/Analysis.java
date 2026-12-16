package local.powerexempt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import local.powerexempt.Model.Hit;
import local.powerexempt.Model.Row;
import local.powerexempt.Model.Semantic;
import local.powerexempt.Model.Snapshot;
import local.powerexempt.Model.Stat;
import local.powerexempt.Model.SystemInfo;
import local.powerexempt.Model.Tag;
import local.powerexempt.Model.UidStats;

/**
 * 从一次读取的数据里推出来的折算与对照：平均电流、占比、排名，以及“带什么标签”和“实际发生了什么”摆在一起。
 * 只做算术和归类，句子里只陈述数字，不写“偏高”“应该”这类判断：多少算多，各人的标准不一样。
 * 不依赖 Android，可以脱离手机测试。
 */
final class Analysis {

    // ---------- 整机 ----------

    /** 一个时段：时长和电量计在这段时间里实测的放电量。 */
    static final class Span {
        final String name;
        final long ms;
        final double mah;

        Span(String name, long ms, double mah) {
            this.name = name;
            this.ms = ms;
            this.mah = mah;
        }

        double mA() {
            return Fmt.mA(mah, ms);
        }

        /** “10 小时 3 分 · 323 mAh · 平均 32.1 mA”。 */
        String detail() {
            return Fmt.duration(ms) + " · " + Fmt.num(mah) + " mAh · 平均 " + Fmt.num(mA()) + " mA";
        }
    }

    /** 唤醒来源的一类和它的次数；reasons 是归到这一类的原始记录，次数多的在前。 */
    static final class Source {
        final String name;
        int count;
        final List<Stat> reasons = new ArrayList<>();

        Source(String name) {
            this.name = name;
        }
    }

    /** 按豁免程度分的一组三方应用：个数，后台与熄屏耗电（不含系统均摊的蓝牙），唤醒闹钟与解冻次数。 */
    static final class Group {
        final String name;
        int apps, alarms, thaws;
        double background, screenOff;
        /** 组里后台耗电最多的几个应用，写成“名称 12.3”。 */
        final List<String> top = new ArrayList<>();

        Group(String name) {
            this.name = name;
        }
    }

    static final class Device {
        /** 电量计实测的亮屏、熄屏两段；没有实测数据时为 null，phases 也是空的。 */
        Span on, off;
        /** 熄屏再分：深度休眠、浅度休眠、没进入休眠（熄屏合计减去两种休眠，减不出来时没有这一段）。 */
        final List<Span> phases = new ArrayList<>();
        String onOffNote = "", phaseNote = "";

        /** 内核记录的唤醒：总次数、其中准备挂起时被打断的次数、按来源归类（次数降序）。 */
        int wakeups, aborted;
        final List<Source> sources = new ArrayList<>();
        String wakeNote = "";
        /** 各 UID 的唤醒闹钟合计。 */
        int alarms;
        String alarmNote = "";

        /** 系统的估算覆盖了多少实测放电。 */
        String coverageNote = "";

        /** 三方应用按豁免程度分组；没有三方应用时为空。 */
        final List<Group> groups = new ArrayList<>();
        String groupNote = "";
    }

    static Device device(Snapshot s) {
        Device d = new Device();
        SystemInfo y = s.sys;

        if (y.dischargeMah > 0 && s.onBatteryMs > 0) {
            d.on = new Span("亮屏", s.onBatteryMs - s.screenOffMs, y.dischargeMah - y.screenOffMah);
            d.off = new Span("熄屏", s.screenOffMs, y.screenOffMah);
            d.onOffNote = "熄屏占 " + Fmt.pct(d.off.ms, s.onBatteryMs) + " 的时间，用掉 " + Fmt.pct(d.off.mah, y.dischargeMah) + " 的电。"
                    + (s.capacity > 0
                    ? "按这段时间的平均，亮屏每小时用掉电池容量的 " + hourly(d.on, s.capacity) + "，熄屏每小时 " + hourly(d.off, s.capacity) + "。"
                    : "");
            phases(d, s);
        }
        wakeups(d, s);
        coverage(d, s);
        groups(d, s);
        return d;
    }

    /** 这个时段每小时用掉电池容量的百分之几。 */
    private static String hourly(Span span, double capacity) {
        double v = 100 * span.mA() / capacity;
        return String.format(Locale.ROOT, v >= 10 ? "%.0f%%" : v >= 1 ? "%.1f%%" : "%.2f%%", v);
    }

    private static void phases(Device d, Snapshot s) {
        SystemInfo y = s.sys;
        if (y.deepIdleMs <= 0 && y.lightIdleMs <= 0) return;
        Span deep = new Span("深度休眠", y.deepIdleMs, y.deepDozeMah);
        Span light = new Span("浅度休眠", y.lightIdleMs, y.lightDozeMah);
        d.phases.add(deep);
        d.phases.add(light);
        StringBuilder note = new StringBuilder("深度休眠占熄屏时长的 ").append(Fmt.pct(deep.ms, d.off.ms))
                .append("、熄屏放电的 ").append(Fmt.pct(deep.mah, d.off.mah)).append("。");
        // 两种休眠都只在熄屏时发生，熄屏里剩下的就是没进入休眠的部分；计数不同步时可能减成负数，那就不列
        long restMs = d.off.ms - deep.ms - light.ms;
        double restMah = d.off.mah - deep.mah - light.mah;
        if (restMs > 0 && restMah >= 0) {
            Span rest = new Span("没进入休眠", restMs, restMah);
            d.phases.add(rest);
            if (deep.mA() > 0 && rest.mA() > 0) {
                note.append("没进入休眠的 ").append(Fmt.duration(rest.ms)).append("里平均 ").append(Fmt.num(rest.mA()))
                        .append(" mA，是深度休眠时的 ").append(Fmt.num(rest.mA() / deep.mA())).append(" 倍。");
            }
        }
        d.phaseNote = note.toString();
    }

    private static void wakeups(Device d, Snapshot s) {
        Map<String, Source> bySource = new LinkedHashMap<>();
        for (Stat w : s.sys.wakeReasons) {
            if (w.count <= 0) continue;
            d.wakeups += w.count;
            if (aborted(w.name)) d.aborted += w.count;
            Source source = bySource.computeIfAbsent(wakeSource(w.name), Source::new);
            source.count += w.count;
            source.reasons.add(w);
        }
        d.sources.addAll(bySource.values());
        d.sources.sort((a, b) -> Integer.compare(b.count, a.count));
        if (d.wakeups > 0) {
            StringBuilder note = new StringBuilder();
            if (s.screenOffMs > 0) {
                note.append("熄屏的 ").append(Fmt.duration(s.screenOffMs)).append("里，内核记录到 ").append(Fmt.count(d.wakeups))
                        .append(" 次唤醒，平均每小时 ").append(Fmt.num(perHour(d.wakeups, s.screenOffMs)))
                        .append(" 次，约每 ").append(Fmt.duration(s.screenOffMs / d.wakeups)).append("一次");
            } else {
                note.append("内核记录到 ").append(Fmt.count(d.wakeups)).append(" 次唤醒");
            }
            if (d.aborted > 0) note.append("；其中 ").append(Fmt.count(d.aborted)).append(" 次是准备挂起时被打断，没睡成");
            d.wakeNote = note.append("。").toString();
        }

        for (UidStats u : s.uidStats.values()) d.alarms += u.wakeupAlarms;
        if (d.alarms > 0) {
            d.alarmNote = "应用和系统用闹钟唤醒手机共 " + Fmt.count(d.alarms) + " 次"
                    + (s.screenOffMs > 0 ? "，按熄屏时长折算平均每小时 " + Fmt.num(perHour(d.alarms, s.screenOffMs)) + " 次" : "") + "。";
        }
    }

    private static double perHour(int count, long ms) {
        return count / (ms / 3_600_000.0);
    }

    /** 准备挂起时被打断的记录：手机没睡成，不是睡着后被叫醒。 */
    static boolean aborted(String reason) {
        return reason.regionMatches(true, 0, "Abort:", 0, 6);
    }

    static final String SOURCE_OTHER = "其他";

    /** 唤醒原因归到哪一类硬件；名称各家芯片不同，这里按常见的关键字认，认不出的归“其他”。 */
    static String wakeSource(String reason) {
        String l = reason.toLowerCase(Locale.ROOT);
        if (has(l, "wf_wake", "wlan", "wifi", "hif tx", "rx worker")) return "Wi-Fi";
        if (has(l, "bt_", "bluetooth", "btif")) return "蓝牙";
        if (has(l, "rtc", "alarmtimer", "timerfd")) return "定时器";
        if (has(l, "sh_data", "sensor", "ssc", "fp_irq", "fp_wakesrc")) return "传感器";
        if (has(l, "approuter", "cldma", "dpmaif", "ccci", "modem", "rmnet", "qmi")) return "基带";
        if (has(l, "dpu", "dsi", "disp")) return "显示";
        return SOURCE_OTHER;
    }

    private static boolean has(String s, String... words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    private static void coverage(Device d, Snapshot s) {
        StringBuilder note = new StringBuilder();
        double itemized = 0;
        for (double v : s.sys.globalComps.values()) itemized += v;
        if (s.drain > 0 && itemized > 0) {
            note.append("系统估算的总耗电 ").append(Fmt.num(s.drain)).append(" mAh 里，").append(Fmt.num(itemized)).append(" mAh（")
                    .append(Fmt.pct(itemized, s.drain)).append("）归到了具体分项，其余 ").append(Fmt.num(s.sys.unitemized))
                    .append(" mAh 没有归属。");
        }
        double appsOff = 0;
        for (Row r : s.rows) appsOff += r.screenOff;
        if (d.off != null && d.off.mah > 0) {
            note.append("熄屏期间电量计实测放电 ").append(Fmt.num(d.off.mah)).append(" mAh，列表里各项的熄屏估算加起来 ")
                    .append(Fmt.num(appsOff)).append(" mAh，相当于其中的 ").append(Fmt.pct(appsOff, d.off.mah)).append("。");
        }
        d.coverageNote = note.toString();
    }

    private static void groups(Device d, Snapshot s) {
        Group strong = new Group("带强豁免（红色标签）"), weak = new Group("只带一般豁免（橙色标签）"), none = new Group("不带豁免");
        Map<Group, List<Row>> members = new LinkedHashMap<>();
        for (Group g : new Group[]{strong, weak, none}) members.put(g, new ArrayList<>());
        int apps = 0;
        double total = 0;
        for (Row r : s.rows) {
            if (!r.thirdParty) continue;
            Group g = none;
            for (Hit h : r.hits) {
                if (h.tag.semantic == Semantic.DANGER) {
                    g = strong;
                    break;
                }
                if (h.tag.semantic == Semantic.CAUTION) g = weak;
            }
            double bg = background(r, s.sys);
            g.apps++;
            g.background += bg;
            g.screenOff += screenOff(r, s.sys);
            if (r.ownsUidStats()) {
                g.alarms += r.stats.wakeupAlarms;
                g.thaws += r.stats.thaws;
            }
            members.get(g).add(r);
            apps++;
            total += bg;
        }
        if (apps == 0) return;
        for (Map.Entry<Group, List<Row>> e : members.entrySet()) {
            List<Row> rows = e.getValue();
            rows.sort((a, b) -> Double.compare(background(b, s.sys), background(a, s.sys)));
            for (Row r : rows.subList(0, Math.min(3, rows.size()))) {
                double bg = background(r, s.sys);
                if (bg >= 0.05) e.getKey().top.add(r.label + " " + Fmt.num(bg));
            }
            d.groups.add(e.getKey());
        }
        d.groupNote = "三方应用 " + apps + " 个，后台耗电合计 " + Fmt.num(total) + " mAh"
                + (s.sys.btEvenSplit ? "（不含系统均摊的蓝牙）" : "") + "。按带的标签分成三组，看后台耗电落在哪一组。";
    }

    // ---------- 时间线 ----------

    /** 时间线上一个窗口里，熄屏时 CPU 醒了多久、被叫醒得多频繁，写成一句话。 */
    static String awake(History.Scope s) {
        if (s.offMs <= 0) return "这段时间里屏幕一直亮着。";
        StringBuilder b = new StringBuilder("熄屏的 ").append(Fmt.duration(s.offMs)).append("里，CPU 醒着 ")
                .append(Fmt.shortDuration(s.awakeMs)).append("，占 ").append(Fmt.pct(s.awakeMs, s.offMs));
        if (s.wakeups > 0) {
            b.append("；从睡着被叫醒 ").append(Fmt.count(s.wakeups)).append(" 次，平均每 ")
                    .append(Fmt.duration(s.offMs / s.wakeups)).append("一次，每次醒 ").append(Fmt.shortDuration(s.awakeMs / s.wakeups)).append("左右。");
        } else if (s.awakeMs > 0) {
            b.append("；中间没有睡下去过，所以没有被叫醒的记录。");
        } else {
            b.append("。");
        }
        return b.toString();
    }

    /** 内核记下的唤醒原因有多少条、其中多少条其实是没睡成。 */
    static String reasons(History.Scope s) {
        return "内核记下 " + Fmt.count(s.reasons) + " 条唤醒原因"
                + (s.aborted > 0 ? "，其中 " + Fmt.count(s.aborted) + " 条是准备挂起时被打断，没睡成" : "") + "。";
    }

    /** 系统记的亮屏原因写成看得懂的说法；认不出的原样返回。 */
    static String screenWake(String reason) {
        String u = reason.toUpperCase(Locale.ROOT);
        if (u.contains("PLUGGED")) return "插上或拔下充电器";
        if (has(u, "FINGERPRINT", "BIOMETRIC", "FACE")) return "指纹或人脸解锁";
        if (u.contains(":POWER")) return "电源键";
        if (has(u, "LID", "FOLD")) return "展开或合上";
        if (has(u, "GESTURE", "DOUBLE_TAP", "LIFT", "PICK", "TILT")) return "抬起或双击";
        if (has(u, "SCREEN_ON_FLAG", "TURN_SCREEN_ON", "TURNSCREENON")) return "应用要求亮屏";
        if (has(u, "NOTIFICATION")) return "通知";
        return reason;
    }

    /** 五档时长里最弱（最暗）的 low 档合计占多少，写成“12%”；没有数据返回空串。 */
    static String lowShare(long[] bins, int low) {
        long sum = 0, part = 0;
        for (int i = 0; i < bins.length; i++) {
            sum += bins[i];
            if (i < low) part += bins[i];
        }
        return sum <= 0 ? "" : Fmt.pct(part, sum);
    }

    // ---------- 首页的其他维度 ----------

    /** 应用在某个分项上的耗电不到这么多（界面上显示成 0.00）就当它没有这一项。 */
    static final double COMP_MIN = 0.005;

    /**
     * 一个耗电分项：整机的估算、其中熄屏期间的、分到了这一项的有几项、其中耗电最多的几个（写成“名称 12.3”）。
     * 有的分项系统只算整机的量、不分给应用（比如息屏显示），这时 apps 为 0。
     */
    static final class Comp {
        final String key;
        final double mah;
        double screenOff;
        int apps;
        final List<String> top = new ArrayList<>();

        Comp(String key, double mah) {
            this.key = key;
            this.mah = mah;
        }
    }

    /** 按硬件分项看：系统给的整机分项，耗电多的在前；不足 0.05 mAh 的不列。 */
    static List<Comp> components(Snapshot s) {
        List<Comp> l = new ArrayList<>();
        for (Map.Entry<String, Double> e : s.sys.globalComps.entrySet()) {
            if (e.getValue() < 0.05) continue;
            Comp c = new Comp(e.getKey(), e.getValue());
            // 熄屏期间的分项只有整个 UID 的：共享 UID 拆出来的各行共用一份，只算一次
            Set<Row> counted = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Row r : s.rows) {
                Row u = r.uidRow != null ? r.uidRow : r;
                if (counted.add(u)) c.screenOff += u.offComps.getOrDefault(c.key, 0.0);
            }
            List<Row> rows = new ArrayList<>(s.rows);
            rows.sort((a, b) -> Double.compare(b.comps.getOrDefault(c.key, 0.0), a.comps.getOrDefault(c.key, 0.0)));
            for (Row r : rows) if (r.comps.getOrDefault(c.key, 0.0) >= COMP_MIN) c.apps++;
            for (Row r : rows.subList(0, Math.min(3, rows.size()))) {
                double v = r.comps.getOrDefault(c.key, 0.0);
                if (v >= 0.05) c.top.add(r.label + " " + Fmt.num(v));
            }
            l.add(c);
        }
        l.sort((a, b) -> Double.compare(b.mah, a.mah));
        return l;
    }

    /** 带某个标签的那些项合在一起：项数，后台与熄屏耗电（不含系统均摊的蓝牙），后台耗电最多的几个。 */
    static final class TagUse {
        final Tag tag;
        int rows;
        double background, screenOff;
        final List<String> top = new ArrayList<>();

        TagUse(Tag tag) {
            this.tag = tag;
        }
    }

    /** 按省电机制看：一套机制（标签类型）下每个标签的 TagUse，没有任何项带的标签不列，一个都没有的机制不列。顺序同 Tags.byGroup。 */
    static Map<String, List<TagUse>> mechanismUse(Snapshot s) {
        Map<String, List<TagUse>> m = new LinkedHashMap<>();
        for (Map.Entry<String, List<Tag>> g : Tags.byGroup().entrySet()) {
            List<TagUse> uses = new ArrayList<>();
            for (Tag t : g.getValue()) {
                TagUse u = new TagUse(t);
                List<Row> rows = new ArrayList<>();
                for (Row r : s.rows) {
                    if (!r.hasTag(t)) continue;
                    rows.add(r);
                    u.rows++;
                    u.background += background(r, s.sys);
                    u.screenOff += screenOff(r, s.sys);
                }
                if (u.rows == 0) continue;
                rows.sort((a, b) -> Double.compare(background(b, s.sys), background(a, s.sys)));
                for (Row r : rows.subList(0, Math.min(3, rows.size()))) {
                    double bg = background(r, s.sys);
                    if (bg >= 0.05) u.top.add(r.label + " " + Fmt.num(bg));
                }
                uses.add(u);
            }
            if (!uses.isEmpty()) m.put(g.getKey(), uses);
        }
        return m;
    }

    // ---------- 单个应用 ----------

    /** 系统把蓝牙耗电平均分给多个应用时，这一行分到的那份（与实际用量无关）；否则为 0。 */
    static double splitBluetooth(Row r, SystemInfo sys) {
        return sys.btEvenSplit ? r.comps.getOrDefault("bluetooth", 0.0) : 0;
    }

    /** 各后台状态（后台、前台服务、缓存）下各分项的耗电合计。 */
    static Map<String, Double> backgroundComps(Row r) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (String st : new String[]{"bg", "fgs", "cached"}) {
            Map<String, Double> comps = r.stateComps.get(st);
            if (comps != null) for (Map.Entry<String, Double> e : comps.entrySet()) m.merge(e.getKey(), e.getValue(), Double::sum);
        }
        return m;
    }

    /** 后台耗电，去掉系统均摊的蓝牙；各状态的数是分别取整的，减完可能比总耗电还多一点，这里压回去。 */
    static double background(Row r, SystemInfo sys) {
        double bt = sys.btEvenSplit ? backgroundComps(r).getOrDefault("bluetooth", 0.0) : 0;
        return Math.max(0, Math.min(r.background() - bt, r.total - splitBluetooth(r, sys)));
    }

    /**
     * 熄屏耗电，去掉系统均摊的蓝牙。熄屏期间的分项只有整个 UID 的：共享 UID 的蓝牙记在“未归属到包”那一行上，
     * 要到整个 UID 的数据里去取；拆给各个包的行只估了 CPU，没有蓝牙可扣。
     */
    static double screenOff(Row r, SystemInfo sys) {
        if (!sys.btEvenSplit) return r.screenOff;
        Map<String, Double> off = r.residual && r.uidRow != null ? r.uidRow.offComps : r.offComps;
        return Math.max(0, r.screenOff - off.getOrDefault("bluetooth", 0.0));
    }

    /** 限制类标签和耗电对照时都要说明的一点：耗电从上次充电后算起，限制可能是中途才打开的。 */
    private static final String SINCE = "统计从上次充电后算起，限制如果是中途打开的，之前的也算在内。";

    /** 一个应用的解读，一句一条：在全部项里的位置、耗电发生在什么时候、唤醒与冻结，以及它带的标签和实际发生的事的对照。 */
    static List<String> app(Snapshot s, Row r) {
        List<String> l = new ArrayList<>();
        SystemInfo y = s.sys;
        String est = r.estimated() ? "≈" : "";
        double bg = r.background();

        if (r.total > 0) {
            int rank = 1;
            double sum = 0;
            for (Row o : s.rows) {
                sum += o.total;
                if (o.total > r.total) rank++;
            }
            l.add("总耗电 " + est + Fmt.num(r.total) + " mAh，在 " + s.rows.size() + " 项里排第 " + rank
                    + "，占各项合计的 " + Fmt.pct(r.total, sum)
                    + (s.capacity > 0 ? "，相当于电池容量的 " + Fmt.pct(r.total, s.capacity) : "") + "。");
            if (bg <= 0 && r.screenOff <= 0) {
                l.add("耗电都记在前台或屏幕上，后台和熄屏期间没有记录。");
            } else {
                l.add("后台 " + est + Fmt.num(bg) + " mAh，占它的 " + Fmt.pct(bg, r.total) + "；熄屏期间 "
                        + est + Fmt.num(r.screenOff) + " mAh"
                        + (y.screenOffMah > 0 && r.screenOff > 0 ? "，相当于整机熄屏实测放电的 " + Fmt.pct(r.screenOff, y.screenOffMah) : "")
                        + "。");
            }
            double bt = splitBluetooth(r, y);
            if (bt > 0) {
                l.add("其中蓝牙 " + Fmt.num(bt) + " mAh 是系统平均分给 " + y.btSplitCount
                        + " 个应用的，与实际用量无关。除去这一份，总耗电 " + est + Fmt.num(Math.max(0, r.total - bt))
                        + " mAh，后台 " + est + Fmt.num(background(r, y)) + " mAh。");
            }
            Map.Entry<String, Double> top = null;
            for (Map.Entry<String, Double> e : backgroundComps(r).entrySet()) {
                if (y.btEvenSplit && e.getKey().equals("bluetooth")) continue;
                if (top == null || e.getValue() > top.getValue()) top = e;
            }
            if (top != null && top.getValue() >= 0.05 && bg > 0) {
                String name = Fmt.comp(top.getKey());
                l.add((bt > 0 ? "除蓝牙外，后台耗电里最多的是" : "后台耗电里最多的是")
                        + (name.charAt(0) < 0x80 ? " " : "") + name + "，" + est + Fmt.num(top.getValue())
                        + " mAh，占后台的 " + Fmt.pct(top.getValue(), background(r, y)) + "。");
            }
        } else if (!r.estimated()) {
            l.add("统计期间没有耗电记录。");
        }

        UidStats u = r.stats;
        boolean own = r.ownsUidStats();
        String scope = r.shared() ? "（整个 " + Fmt.uid(r.uid) + "）" : "";
        if (own && u.wakeupAlarms > 0) {
            int all = 0;
            for (UidStats o : s.uidStats.values()) all += o.wakeupAlarms;
            l.add("用闹钟唤醒手机 " + Fmt.count(u.wakeupAlarms) + " 次" + scope
                    + (s.screenOffMs > 0 ? "，按熄屏时长折算平均每 " + Fmt.duration(s.screenOffMs / u.wakeupAlarms) + "一次" : "")
                    + "，占全部唤醒闹钟的 " + Fmt.pct(u.wakeupAlarms, all) + "。");
        }
        if (own && (u.freezes > 0 || u.thaws > 0)) {
            // 启动别的应用和场景结束时的批量解冻不是它自己引起的，说原因时不算
            Map.Entry<String, Integer> why = null;
            for (Map.Entry<String, Integer> e : u.thawReasons.entrySet()) {
                if (e.getKey().equals(RuntimeParser.THAW_LAUNCH_END) || e.getKey().equals(RuntimeParser.THAW_SCENE_END)) continue;
                if (why == null || e.getValue() > why.getValue()) why = e;
            }
            l.add("被冻结 " + Fmt.count(u.freezes) + " 次、解冻 " + Fmt.count(u.thaws) + " 次" + scope
                    + (why == null ? "" : "；除批量解冻外，解冻最多的原因是“" + why.getKey() + "”，" + why.getValue() + " 次") + "。");
        }

        // 标签和实际发生的事摆在一起
        String alarms = own ? "，唤醒闹钟 " + Fmt.count(u.wakeupAlarms) + " 次" : "";
        String thaws = own ? "，被解冻 " + Fmt.count(u.thaws) + " 次" : "";
        if (r.hasTag(Tags.IDLE_SYS) || r.hasTag(Tags.IDLE_USER)) {
            l.add("在 Doze 白名单里，熄屏休眠时照常联网，闹钟不推迟。统计期间熄屏耗电 "
                    + est + Fmt.num(screenOff(r, y)) + " mAh" + alarms + "。");
        }
        if (r.hasTag(Tags.BG_RESTRICTED)) {
            l.add("已打开后台限制。统计期间后台耗电 " + est + Fmt.num(background(r, y)) + " mAh"
                    + alarms + thaws + "。" + SINCE);
        }
        if (r.hasTag(Tags.BUCKET_RESTRICTED)) {
            l.add("待机分组是“受限”，后台任务大约每天只有一次机会。统计期间后台耗电 "
                    + est + Fmt.num(background(r, y)) + " mAh" + alarms + "。" + SINCE);
        }
        // 共享 UID 拆出来的行只估了 CPU，没有按分项的后台耗电
        if (r.hasTag(Tags.NET_BL) && !r.estimated()) {
            l.add("已禁止在后台使用移动数据。统计期间后台记到的移动网络耗电 "
                    + Fmt.num(backgroundComps(r).getOrDefault("mobile_radio", 0.0)) + " mAh。" + SINCE);
        }
        return l;
    }

    /** 一套机制下这个应用的状态：tags 是它在这套机制里带的标签；没带标签、按默认规则处理时 tags 为空，text 写默认的状态。 */
    static final class Mechanism {
        final String name, text;
        final List<Tag> tags = new ArrayList<>();

        Mechanism(String name, String text, Tag... tags) {
            this.name = name;
            this.text = text;
            for (Tag t : tags) if (t != null) this.tags.add(t);
        }
    }

    /**
     * 各套机制下的状态，带标签的和按默认处理的都列出来：标签只标出例外，这里把“没有例外”也写明。
     * 只对应用 UID 上有包的行有意义：系统 UID（小于 10000）本来就不归这些机制管。其余返回空表。
     */
    static List<Mechanism> mechanisms(Row r) {
        List<Mechanism> l = new ArrayList<>();
        if (r.pkgs.isEmpty() || r.residual || r.uid % 100000 < 10000) return l;

        Tag doze = first(r, Tags.IDLE_SYS, Tags.IDLE_USER, Tags.IDLE_REMOVED);
        l.add(new Mechanism("Doze", doze == null ? "不豁免" : null, doze));
        // Doze 白名单里的应用同时不受省电模式限制，这一行不再重复挂 Doze 的标签
        if (r.hasTag(Tags.IDLE_EXC)) l.add(new Mechanism("省电模式", null, Tags.IDLE_EXC));
        else l.add(new Mechanism("省电模式", r.hasTag(Tags.IDLE_SYS) || r.hasTag(Tags.IDLE_USER) ? "豁免（随 Doze 白名单）" : "不豁免"));

        Integer bucket = r.pkgs.size() == 1 ? r.buckets.get(r.pkgs.get(0)) : null;
        Tag bucketTag = first(r, Tags.BUCKET_EXEMPT, Tags.BUCKET_RESTRICTED);
        if (bucketTag != null) l.add(new Mechanism("待机分组", null, bucketTag));
        else if (bucket != null) l.add(new Mechanism("待机分组", Fmt.bucket(bucket)));

        // 系统应用的自启动多是预置的，名单里没有不等于不允许，所以只对三方应用写“未允许”
        if (r.hasTag(Tags.AUTOSTART)) l.add(new Mechanism("自启动", null, Tags.AUTOSTART));
        else if (r.thirdParty) l.add(new Mechanism("自启动", "未允许"));

        l.add(new Mechanism("后台运行", r.hasTag(Tags.BG_RESTRICTED) ? null : "未限制", first(r, Tags.BG_RESTRICTED)));
        Tag data = first(r, Tags.NET_BL, Tags.NET_WL);
        l.add(new Mechanism("后台数据", data == null ? "未限制（省流量模式下受限）" : null, data));

        Mechanism sleep = new Mechanism("休眠", null);
        for (Tag t : r.tags()) if (t.group.equals(Tags.G_SP)) sleep.tags.add(t);
        l.add(sleep.tags.isEmpty() ? new Mechanism("休眠", "不豁免") : sleep);

        Mechanism freeze = new Mechanism("场景冻结", null, first(r, Tags.FREEZE_ALLOW), first(r, Tags.FREEZE_WAKE));
        l.add(freeze.tags.isEmpty() ? new Mechanism("场景冻结", "不豁免") : freeze);

        l.add(new Mechanism("小米推送", r.hasTag(Tags.MIPUSH) ? null : "未集成", first(r, Tags.MIPUSH)));
        if (r.hasTag(Tags.LOC_BYPASS)) l.add(new Mechanism("定位开关", null, Tags.LOC_BYPASS));
        return l;
    }

    private static Tag first(Row r, Tag... tags) {
        for (Tag t : tags) if (r.hasTag(t)) return t;
        return null;
    }

    /** 标签名“机制·状态”里的状态。 */
    static String state(Tag t) {
        return t.name.substring(t.name.indexOf('·') + 1);
    }

    private Analysis() {
    }
}
