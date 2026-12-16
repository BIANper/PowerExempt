package local.powerexempt;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/** 把数字、时长和各种系统代号写成给人看的文字。 */
final class Fmt {

    /** 数值保留约三位有效数字：1,234 / 123 / 12.3 / 0.12。 */
    static String num(double v) {
        if (v == 0) return "0";
        if (v >= 1000) return String.format(Locale.ROOT, "%,.0f", v);
        if (v >= 100) return String.format(Locale.ROOT, "%.0f", v);
        if (v >= 1) return String.format(Locale.ROOT, "%.1f", v);
        return String.format(Locale.ROOT, "%.2f", v);
    }

    /** 次数，带千分位：1,309。 */
    static String count(int n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    static String count(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    /** 占比；不到 10% 时保留一位小数，小到写不出来时写“<0.1%”。 */
    static String pct(double part, double all) {
        if (all <= 0 || part <= 0) return "0%";
        double v = 100 * part / all;
        if (v < 0.05) return "<0.1%";
        return String.format(Locale.ROOT, v >= 10 ? "%.0f%%" : "%.1f%%", v);
    }

    /** 时长，粗到分钟：“1 小时 24 分”“5 分”“30 秒”，两天以上写成“2 天 23 小时”；整体不会被拆到两行。 */
    static String duration(long ms) {
        long m = ms / 60_000;
        if (m >= 48 * 60) return unbreakable((m / 1440) + " 天" + (m / 60 % 24 == 0 ? "" : " " + (m / 60 % 24) + " 小时"));
        if (m >= 60) return unbreakable((m / 60) + " 小时" + (m % 60 == 0 ? "" : " " + (m % 60) + " 分"));
        if (m >= 1) return unbreakable(m + " 分");
        return unbreakable((ms / 1000) + " 秒");
    }

    /** 细到 0.1 的时长：“12.3 秒”“4.5 分钟”，一小时以上同 duration；用于 CPU 时间、扫描时长。 */
    static String shortDuration(long ms) {
        if (ms >= 3_600_000) return duration(ms);
        if (ms >= 60_000) return unbreakable(String.format(Locale.ROOT, "%.1f 分钟", ms / 60_000.0));
        return unbreakable(String.format(Locale.ROOT, "%.1f 秒", ms / 1000.0));
    }

    /** 很短的时长也写得出来：不到一秒写毫秒，其余同 shortDuration；用于作业、唤醒锁这类常常只有几十毫秒的。 */
    static String tinyDuration(long ms) {
        return ms < 1000 ? unbreakable(ms + " 毫秒") : shortDuration(ms);
    }

    /** 流量：“3.4 GB”“25.1 MB”“512 KB”，不到 1 KB 写字节。 */
    static String bytes(long b) {
        if (b >= 1L << 30) return unbreakable(num(b / (double) (1L << 30)) + " GB");
        if (b >= 1L << 20) return unbreakable(num(b / (double) (1L << 20)) + " MB");
        if (b >= 1L << 10) return unbreakable(num(b / (double) (1L << 10)) + " KB");
        return b == 0 ? "0" : unbreakable(b + " 字节");
    }

    /** 只显示时和分。 */
    static String time(long epochMs) {
        return new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(epochMs));
    }

    private static final char NBSP = '\u00A0', JOINER = '\u2060';

    /** 让一小段文字换行时不被拆开：空格换成不换行空格，其余字符之间插入零宽连接符；重复调用结果不变。 */
    static String unbreakable(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i) == ' ' ? NBSP : s.charAt(i);
            char prev = sb.length() == 0 ? NBSP : sb.charAt(sb.length() - 1);
            if (ch != NBSP && ch != JOINER && prev != NBSP && prev != JOINER) sb.append(JOINER);
            sb.append(ch);
        }
        return sb.toString();
    }

    private static final Pattern UNIT_SPACE = Pattern.compile("(?<=[0-9%]) (?=[^\\s0-9])");

    /**
     * 数字和后面的单位不分行：“996 mAh”“3 次”中间的空格换成不换行空格。
     * 界面上的文字几乎都要过一遍，列表滚动时每行好几次：正则只编译一次，没有空格的直接返回。
     */
    static String tieUnits(String s) {
        if (s.indexOf(' ') < 0) return s;
        return UNIT_SPACE.matcher(s).replaceAll(String.valueOf(NBSP));
    }

    /** 按手机本地时间显示月、日、时、分。 */
    static String clock(long epochMs) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(new Date(epochMs));
    }

    /** 显示到秒，与 now 不同日时再加上日期。 */
    static String clockSec(long epochMs, long now) {
        String day = new SimpleDateFormat("MM-dd", Locale.ROOT).format(new Date(epochMs));
        boolean today = day.equals(new SimpleDateFormat("MM-dd", Locale.ROOT).format(new Date(now)));
        return new SimpleDateFormat(today ? "HH:mm:ss" : "MM-dd HH:mm:ss", Locale.ROOT).format(new Date(epochMs));
    }

    /** 一段时间内的平均电流（mA）。 */
    static double mA(double mah, long ms) {
        return ms > 0 ? mah / (ms / 3_600_000.0) : 0;
    }

    /** 当前用户的应用 UID 写成 u0a123，其余写成 uid 1000。 */
    static String uid(int uid) {
        if (uid >= 10000 && uid < 20000) return "u0a" + (uid - 10000);
        return "uid " + uid;
    }

    /** batterystats 的耗电分项。 */
    static String comp(String key) {
        switch (key) {
            case "screen": return "屏幕";
            case "cpu": return "CPU";
            case "bluetooth": return "蓝牙";
            case "mobile_radio": return "移动网络";
            case "wifi": return "WLAN";
            case "wakelock": return "唤醒锁";
            case "gnss": return "GPS";
            case "audio": return "音频";
            case "video": return "视频";
            case "camera": return "相机";
            case "sensors": return "传感器";
            case "flashlight": return "手电筒";
            case "system_services": return "系统服务";
            case "ambient_display": return "息屏显示";
            case "phone": return "通话";
            case "memory": return "内存";
            case "idle": return "待机";
            case "reattributed": return "转给其他项";
            default: return key;
        }
    }

    /** 这个分项有没有中文名；没有的，界面上显示的是系统原名。 */
    static boolean knownComp(String key) {
        return !comp(key).equals(key);
    }

    /** 应用待机分组。 */
    static String bucket(int b) {
        switch (b) {
            case 5: return "豁免";
            case 10: return "活跃";
            case 20: return "工作集";
            case 30: return "常用";
            case 40: return "极少使用";
            case 45: return "受限";
            case 50: return "从不";
            default: return String.valueOf(b);
        }
    }

    /** dumpsys activity lru 里的进程状态缩写。 */
    static String procState(String s) {
        switch (s) {
            case "PER": case "PERU": return "系统常驻";
            case "TOP": return "前台界面";
            case "BTOP": return "被前台应用绑定";
            case "FGS": return "前台服务";
            case "BFGS": return "被前台服务绑定";
            case "IMPF": return "重要前台";
            case "IMPB": return "重要后台";
            case "TRNB": return "临时后台";
            case "BKUP": return "备份中";
            case "SVC": return "后台服务";
            case "RCVR": return "处理广播";
            case "TPSL": return "前台（熄屏）";
            case "HVY": return "重量级";
            case "HOME": return "桌面";
            case "LAST": return "上一个应用";
            case "CAC": case "CACC": case "CRE": case "CEM": return "缓存";
            default: return s;
        }
    }

    /** 通知渠道的重要性。 */
    static String importance(int i) {
        switch (i) {
            case 0: return "已关";
            case 1: return "开 · 最低（折叠，无提示）";
            case 2: return "开 · 低（无提示音）";
            case 3: return "开 · 默认（有提示音）";
            case 4: return "开 · 紧急（横幅弹出）";
            default: return "开 · 未指定";
        }
    }

    private Fmt() {
    }
}
