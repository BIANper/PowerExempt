package local.powerexempt;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import local.powerexempt.Analysis.Source;
import local.powerexempt.Model.Stat;

/**
 * 电池历史（dumpsys batterystats --history）里从上次统计清零到现在的时间线：电量怎么掉的，屏幕什么时候亮着，
 * 熄屏后 CPU 什么时候醒着、被什么叫醒。整段导出要近一秒，所以不放进每次刷新的脚本，进到“时间线”页才读。
 * 只做解析和算术；不依赖 Android，可以脱离手机测试。
 */
final class History {

    /**
     * 系统留着好几天的历史，几十万行、二十多 MB。在手机上先做两步：只留用得着的几种记录（清零与重启、屏幕与 CPU 的开合、插拔、
     * 电量计读数、唤醒与亮屏的原因、长时间的唤醒锁），再只留最后一次清零之后的。
     * 第一步用固定字符串匹配而不是正则：手机上的 grep 跑正则要慢十倍。它会多留下一些带着同样字样的行，解析时按记号的全名认。
     */
    static final String SCRIPT = "dumpsys batterystats --history"
            + " | grep -F -e 'RESET:TIME' -e ' START' -e 'running' -e '+screen' -e '-screen' -e 'plugged' -e ' charge='"
            + " -e 'wake_reason=' -e 'wakeupap=' -e 'longwake=' -e 'screenwake='"
            + " | awk '/RESET:TIME/{n=0} {a[n++]=$0} END{for(i=0;i<n;i++) print a[i]}'";

    /** 某一刻发生的一件事：uid 是引起它的应用（没有为 -1），text 是原因或名称。 */
    static final class Event {
        final long at;
        final int uid;
        final String text;

        Event(long at, int uid, String text) {
            this.at = at;
            this.uid = uid;
            this.text = text;
        }
    }

    /** 记录到的第一条和最后一条的时刻。 */
    long from, to;
    /** 电量百分比变化的各个时刻，以及电量计读数（mAh，剩余电量）变化的各个时刻；后者不是每台手机都有。 */
    final List<long[]> levels = new ArrayList<>();
    final List<long[]> charges = new ArrayList<>();
    /** 一段段的起止时刻：亮屏、CPU 醒着、熄屏时 CPU 醒着（前两者相减）、插着充电器。 */
    final List<long[]> screenOn = new ArrayList<>();
    final List<long[]> awake = new ArrayList<>();
    final List<long[]> awakeOff = new ArrayList<>();
    final List<long[]> plugged = new ArrayList<>();
    /** 内核记下的唤醒原因、被网络数据叫醒（带应用）、点亮屏幕（带应用和原因）。 */
    final List<Event> wakes = new ArrayList<>();
    final List<Event> netWakes = new ArrayList<>();
    final List<Event> screenWakes = new ArrayList<>();
    /** 持有超过一分钟的唤醒锁：从满一分钟起到放开；at 是起点，until 是终点。 */
    final List<Hold> holds = new ArrayList<>();

    static final class Hold {
        final int uid;
        final String name;
        final long at;
        long until;

        Hold(int uid, String name, long at) {
            this.uid = uid;
            this.name = name;
            this.at = at;
        }
    }

    // ---------- 解析 ----------

    // 记录以 MM-DD HH:mm:ss.SSS 开头，后接电量和事件标记。
    private static final Pattern LINE = Pattern.compile("^\\s*(\\d\\d)-(\\d\\d) (\\d\\d):(\\d\\d):(\\d\\d)\\.(\\d{3}) (.*)$");
    // 从 RESET:TIME 标记中提取年份和月份。
    private static final Pattern RESET = Pattern.compile("RESET:TIME: (\\d{4})-(\\d\\d)-");
    private static final Pattern LEVEL = Pattern.compile("^(\\d{3})( |$)");

    /** out 是 SCRIPT 的输出；startClock 是统计开始的时刻，历史里没有清零记录（被截掉了）时用它推年份。 */
    static History parse(String out, long startClock) {
        History h = new History();
        LocalDateTime start = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(startClock), ZoneId.systemDefault());
        int year = start.getYear(), firstMonth = start.getMonthValue();
        long screenAt = -1, awakeAt = -1, pluggedAt = -1;
        Map<String, Hold> open = new LinkedHashMap<>();
        long t = 0;
        for (String l : out.split("\n")) {
            Matcher m = LINE.matcher(l);
            if (!m.find()) continue;
            String rest = m.group(7);
            Matcher reset = RESET.matcher(rest);
            if (reset.find()) {
                // 清零之前的都不要；清零那一行带着年份
                h.clear();
                open.clear();
                screenAt = awakeAt = pluggedAt = -1;
                year = Integer.parseInt(reset.group(1));
                firstMonth = Integer.parseInt(reset.group(2));
                continue;
            }
            int month = Integer.parseInt(m.group(1));
            t = LocalDateTime.of(month < firstMonth ? year + 1 : year, month, Integer.parseInt(m.group(2)),
                            Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)),
                            Integer.parseInt(m.group(6)) * 1_000_000)
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            if (h.from == 0) h.from = t;
            h.to = t;
            if (rest.startsWith("START")) {
                // 重启：之前开着的状态到关机那一刻为止，重启后系统会重新报一遍
                screenAt = close(h.screenOn, screenAt, t);
                awakeAt = close(h.awake, awakeAt, t);
                pluggedAt = close(h.plugged, pluggedAt, t);
                for (Hold hold : open.values()) hold.until = t;
                open.clear();
                continue;
            }
            Matcher lv = LEVEL.matcher(rest);
            if (!lv.find()) continue;
            int level = Integer.parseInt(lv.group(1));
            if (h.levels.isEmpty() || h.levels.get(h.levels.size() - 1)[1] != level) h.levels.add(new long[]{t, level});

            // 后面是空格隔开的记号：+名称、-名称、名称=值、名称=uid:"带空格的文字"
            int i = lv.end(), n = rest.length();
            while (i < n) {
                while (i < n && rest.charAt(i) == ' ') i++;
                int j = i;
                while (j < n && rest.charAt(j) != ' ' && rest.charAt(j) != '=') j++;
                String key = rest.substring(i, j);
                String value = "";
                if (j < n && rest.charAt(j) == '=') {
                    int k = j + 1;
                    while (k < n && rest.charAt(k) != ' ') {
                        if (rest.charAt(k) == '"') {
                            int end = rest.indexOf('"', k + 1);
                            k = end < 0 ? n - 1 : end;
                        }
                        k++;
                    }
                    value = rest.substring(j + 1, Math.min(k, n));
                    j = k;
                }
                i = j;
                switch (key) {
                    case "+screen": if (screenAt < 0) screenAt = t; break;
                    case "-screen": screenAt = close(h.screenOn, screenAt, t); break;
                    case "+running": if (awakeAt < 0) awakeAt = t; break;
                    case "-running": awakeAt = close(h.awake, awakeAt, t); break;
                    case "+plugged": if (pluggedAt < 0) pluggedAt = t; break;
                    case "-plugged": pluggedAt = close(h.plugged, pluggedAt, t); break;
                    case "charge":
                        try {
                            long mah = Long.parseLong(value);
                            if (h.charges.isEmpty() || h.charges.get(h.charges.size() - 1)[1] != mah) h.charges.add(new long[]{t, mah});
                        } catch (NumberFormatException ignored) {
                            // 不是数字就不要
                        }
                        break;
                    case "wake_reason": h.wakes.add(new Event(t, -1, text(value))); break;
                    case "wakeupap": h.netWakes.add(new Event(t, uid(value), "")); break;
                    case "screenwake": h.screenWakes.add(new Event(t, uid(value), text(value))); break;
                    case "+longwake": {
                        Hold hold = new Hold(uid(value), text(value), t);
                        hold.until = -1;
                        h.holds.add(hold);
                        open.put(value, hold);
                        break;
                    }
                    case "-longwake": {
                        Hold hold = open.remove(value);
                        if (hold != null) hold.until = t;
                        break;
                    }
                    default: break;
                }
            }
        }
        // 到最后还开着的，算到最后一条记录为止
        close(h.screenOn, screenAt, h.to);
        close(h.awake, awakeAt, h.to);
        close(h.plugged, pluggedAt, h.to);
        for (Hold hold : h.holds) if (hold.until < 0) hold.until = h.to;
        h.awakeOff.addAll(subtract(h.awake, h.screenOn));
        return h;
    }

    private void clear() {
        from = to = 0;
        levels.clear();
        charges.clear();
        screenOn.clear();
        awake.clear();
        plugged.clear();
        wakes.clear();
        netWakes.clear();
        screenWakes.clear();
        holds.clear();
    }

    /** 一段状态结束：从 at 到 t 记进 into；本来就没开着（at 为负）则不记。返回 -1，表示现在没开着。 */
    private static long close(List<long[]> into, long at, long t) {
        if (at >= 0 && t > at) into.add(new long[]{at, t});
        return -1;
    }

    /** 值的写法是 uid:"文字"，uid 可能是 u0a123 这样的。 */
    private static int uid(String value) {
        int colon = value.indexOf(':');
        return colon <= 0 ? -1 : Collector.parseUid(value.substring(0, colon));
    }

    private static String text(String value) {
        int a = value.indexOf('"'), b = value.lastIndexOf('"');
        return a >= 0 && b > a ? value.substring(a + 1, b) : value;
    }

    /** a 里各段去掉和 b 重叠的部分；两边都按时间排好、各自不重叠。 */
    private static List<long[]> subtract(List<long[]> a, List<long[]> b) {
        List<long[]> out = new ArrayList<>();
        int j = 0;
        for (long[] s : a) {
            long at = s[0];
            while (j < b.size() && b.get(j)[1] <= at) j++;
            for (int k = j; k < b.size() && b.get(k)[0] < s[1]; k++) {
                if (b.get(k)[0] > at) out.add(new long[]{at, b.get(k)[0]});
                at = Math.max(at, b.get(k)[1]);
            }
            if (at < s[1]) out.add(new long[]{at, s[1]});
        }
        return out;
    }

    // ---------- 取值 ----------

    /** t 时刻的电量百分比：最近一次变化后的值；还没有记录时取第一条。没有任何记录返回 -1。 */
    int levelAt(long t) {
        if (levels.isEmpty()) return -1;
        return (int) levels.get(Math.max(0, lastAtOrBefore(levels, t)))[1];
    }

    /** t 时刻电量计的剩余电量（mAh）：读数隔几分钟才记一次，中间按前后两次读数连线估。没有读数返回 -1。 */
    double chargeAt(long t) {
        if (charges.isEmpty()) return -1;
        int i = lastAtOrBefore(charges, t);
        if (i < 0) return charges.get(0)[1];
        long[] a = charges.get(i);
        if (i == charges.size() - 1) return a[1];
        long[] b = charges.get(i + 1);
        return a[1] + (b[1] - a[1]) * (double) (t - a[0]) / (b[0] - a[0]);
    }

    /** points 里时刻不晚于 t 的最后一个的下标，都晚于 t 返回 -1。 */
    private static int lastAtOrBefore(List<long[]> points, long t) {
        int lo = 0, hi = points.size() - 1, hit = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (points.get(mid)[0] <= t) {
                hit = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return hit;
    }

    /** t 时刻是不是落在 spans 的某一段里。 */
    static boolean within(List<long[]> spans, long t) {
        int i = lastAtOrBefore(spans, t);
        return i >= 0 && t < spans.get(i)[1];
    }

    /** spans 落在 [t0, t1] 里的总时长。 */
    static long overlap(List<long[]> spans, long t0, long t1) {
        long sum = 0;
        for (long[] s : spans) {
            if (s[0] >= t1) break;
            long a = Math.max(s[0], t0), b = Math.min(s[1], t1);
            if (b > a) sum += b - a;
        }
        return sum;
    }

    /** 把 [from, to] 等分成 bins 格，每格里 spans 占了多大比例（0–1）：画成一条深浅不一的带子，比一段段画细线看得清。 */
    float[] density(List<long[]> spans, int bins) {
        float[] d = new float[bins];
        double width = (to - from) / (double) bins;
        if (width <= 0) return d;
        for (long[] s : spans) {
            int a = (int) Math.max(0, Math.min(bins - 1, (s[0] - from) / width));
            int b = (int) Math.max(0, Math.min(bins - 1, (s[1] - from) / width));
            for (int i = a; i <= b; i++) {
                double lo = from + i * width, hi = lo + width;
                d[i] += (float) ((Math.min(hi, s[1]) - Math.max(lo, s[0])) / width);
            }
        }
        for (int i = 0; i < bins; i++) d[i] = Math.max(0, Math.min(1, d[i]));
        return d;
    }

    // ---------- 熄屏的各段 ----------

    /** 一段熄屏：起止，电量计读数掉了多少（mAh，没有读数为 -1），电量百分比的起止，CPU 醒着多久、被叫醒几次，期间是否插过充电器。 */
    static final class Period {
        final long from, to;
        double mah = -1;
        int levelFrom, levelTo;
        long awakeMs;
        int wakeups;
        boolean plugged;

        Period(long from, long to) {
            this.from = from;
            this.to = to;
        }

        long ms() {
            return to - from;
        }
    }

    /** 不短于 minMs 的各段熄屏，按时间先后。 */
    List<Period> offPeriods(long minMs) {
        List<Period> l = new ArrayList<>();
        long at = from;
        for (int i = 0; i <= screenOn.size(); i++) {
            long end = i < screenOn.size() ? screenOn.get(i)[0] : to;
            if (end - at >= minMs) {
                Period p = new Period(at, end);
                p.levelFrom = levelAt(at);
                p.levelTo = levelAt(end);
                if (!charges.isEmpty()) p.mah = chargeAt(at) - chargeAt(end);
                p.awakeMs = overlap(awakeOff, at, end);
                p.wakeups = wakeups(at, end);
                p.plugged = overlap(plugged, at, end) > 0;
                l.add(p);
            }
            if (i < screenOn.size()) at = screenOn.get(i)[1];
        }
        return l;
    }

    /** [t0, t1) 里 CPU 从睡着到醒来的次数，只算发生在熄屏时的（亮屏的那一下也是先醒来、再亮屏，算在内）。 */
    private int wakeups(long t0, long t1) {
        int n = 0;
        for (long[] s : awake) if (s[0] >= t0 && s[0] < t1 && !within(screenOn, s[0])) n++;
        return n;
    }

    // ---------- 一个时间窗口里的情况 ----------

    /** 一个应用（或一个原因）和它的次数。 */
    static final class Count {
        final int uid;
        final String text;
        int count;

        Count(int uid, String text) {
            this.uid = uid;
            this.text = text;
        }
    }

    /** 一把长时间的唤醒锁在窗口里合计持有多久、几次。 */
    static final class Held {
        final int uid;
        final String name;
        long ms;
        int count;

        Held(int uid, String name) {
            this.uid = uid;
            this.name = name;
        }
    }

    /** 时间窗口 [from, to] 里的情况；前四项只算其中熄屏的部分。 */
    static final class Scope {
        long from, to;
        /** 熄屏多久，其中 CPU 醒着多久、被叫醒几次。 */
        long offMs, awakeMs;
        int wakeups;
        /** 熄屏时内核记下的唤醒原因：总次数、其中准备挂起时被打断的（没睡成）、按来源归类。 */
        int reasons, aborted;
        final List<Source> sources = new ArrayList<>();
        /** 被网络数据叫醒，按应用；点亮屏幕，按应用和原因；长时间的唤醒锁。都是次数或时长多的在前。 */
        final List<Count> netWakes = new ArrayList<>();
        final List<Count> screenWakes = new ArrayList<>();
        final List<Held> holds = new ArrayList<>();
    }

    Scope scope(long t0, long t1) {
        Scope s = new Scope();
        s.from = t0;
        s.to = t1;
        s.offMs = (t1 - t0) - overlap(screenOn, t0, t1);
        s.awakeMs = overlap(awakeOff, t0, t1);
        s.wakeups = wakeups(t0, t1);

        Map<String, Source> bySource = new LinkedHashMap<>();
        Map<String, int[]> byReason = new LinkedHashMap<>();
        for (Event e : wakes) {
            if (e.at < t0 || e.at > t1 || within(screenOn, e.at)) continue;
            s.reasons++;
            if (Analysis.aborted(e.text)) s.aborted++;
            byReason.computeIfAbsent(e.text, k -> new int[1])[0]++;
        }
        for (Map.Entry<String, int[]> e : byReason.entrySet()) {
            Source source = bySource.computeIfAbsent(Analysis.wakeSource(e.getKey()), Source::new);
            source.count += e.getValue()[0];
            source.reasons.add(new Stat(e.getKey(), 0, e.getValue()[0]));
        }
        s.sources.addAll(bySource.values());
        s.sources.sort((a, b) -> Integer.compare(b.count, a.count));
        for (Source source : s.sources) source.reasons.sort((a, b) -> Integer.compare(b.count, a.count));

        s.netWakes.addAll(count(netWakes, t0, t1, false));
        s.screenWakes.addAll(count(screenWakes, t0, t1, true));

        Map<String, Held> held = new LinkedHashMap<>();
        for (Hold hold : holds) {
            long a = Math.max(hold.at, t0), b = Math.min(hold.until, t1);
            if (b <= a) continue;
            Held x = held.computeIfAbsent(hold.uid + "\n" + hold.name, k -> new Held(hold.uid, hold.name));
            x.ms += b - a;
            x.count++;
        }
        s.holds.addAll(held.values());
        s.holds.sort((a, b) -> Long.compare(b.ms, a.ms));
        return s;
    }

    /** 窗口里的事件按应用（byText 时再按文字）归拢计数，多的在前。 */
    private static List<Count> count(List<Event> events, long t0, long t1, boolean byText) {
        Map<String, Count> m = new LinkedHashMap<>();
        for (Event e : events) {
            if (e.at < t0 || e.at > t1) continue;
            m.computeIfAbsent(e.uid + "\n" + (byText ? e.text : ""), k -> new Count(e.uid, e.text)).count++;
        }
        List<Count> l = new ArrayList<>(m.values());
        l.sort((a, b) -> Integer.compare(b.count, a.count));
        return l;
    }

    private History() {
    }
}
