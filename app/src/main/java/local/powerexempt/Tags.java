package local.powerexempt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import local.powerexempt.Model.Tag;

import static local.powerexempt.Model.Semantic.CAUTION;
import static local.powerexempt.Model.Semantic.DANGER;
import static local.powerexempt.Model.Semantic.NEUTRAL;
import static local.powerexempt.Model.Semantic.SAFE;

/**
 * 标签的定义与说明文字；具体行为随系统版本而异。
 * 标签一律叫“机制·状态”：机制就是它的类型；状态只用豁免（前面可加范围）、受限、允许等几个固定的词。
 */
final class Tags {

    /** 标签类型（代码里叫 group）：一种机制一类，名字以机制开头，括号里是来源和实现名。 */
    static final String G_IDLE = "Doze 白名单（安卓 deviceidle）";
    static final String G_SAVER = "省电模式（安卓）";
    static final String G_BUCKET = "待机分组（安卓 App Standby）";
    static final String G_AUTOSTART = "自启动（小米）";
    static final String G_BG_RUN = "后台运行（安卓）";
    static final String G_BG_DATA = "后台数据（安卓）";
    static final String G_SP = "休眠（小米 SmartPower）";
    static final String G_FREEZE = "场景冻结（小米 Greeze）";
    static final String G_PUSH = "小米推送";
    static final String G_LOCATION = "定位开关（安卓）";

    /** 各类型的介绍，顺序即展示顺序；只有一个标签的类型不另写介绍。 */
    static final Map<String, String> GROUP_INTRO = new LinkedHashMap<>();

    static {
        GROUP_INTRO.put(G_IDLE, "Doze 是熄屏静置一段时间后进入的休眠：后台断网、唤醒锁失效、作业和闹钟推迟，"
                + "只在维护窗口里短暂放开。白名单里的应用不受这些限制。");
        GROUP_INTRO.put(G_SAVER, "");
        GROUP_INTRO.put(G_BUCKET, "系统按使用频率把每个应用放进一个待机分组，分组决定后台作业、闹钟、联网的配额，越少用配额越少。"
                + "共 7 档：豁免(5)、活跃(10)、工作集(20)、常用(30)、极少使用(40)、受限(45)、从不(50)。");
        GROUP_INTRO.put(G_AUTOSTART, "");
        GROUP_INTRO.put(G_BG_RUN, "");
        GROUP_INTRO.put(G_BG_DATA, "只管移动数据等按流量计费的网络，WLAN 不受影响。按 UID 生效，共用 UID 的包一起受影响。");
        GROUP_INTRO.put(G_SP, "SmartPower 是 HyperOS 系统进程（miui-services）里的应用状态管理：应用在后台闲置一段时间后被转入“休眠”，"
                + "内存被压缩，涉及它的闹钟、服务、Provider 和广播按名单类别拦截。"
                + "名单有三种来源：default（系统内置）、cloud control（云控，powerkeeper 从小米服务器拉取，并同步写到设置项 power_*_white_list）、"
                + "运行时动态加入（壁纸、音频、依赖等）。当前生效的名单：dumpsys smartpower policy。");
        GROUP_INTRO.put(G_FREEZE, "特定场景下后台应用会被短时间冻结，进程完全停住：启动应用时（launch mode，为了加快启动），"
                + "以及极致省电、过热、合盖、视频播放等场景（immobulus mode）。"
                + "名单在设置项 secure immobulus_mode_switch_restrict，由系统进程按云控写入。");
        GROUP_INTRO.put(G_PUSH, "系统级的消息通道：服务端把消息发给系统里的小米推送服务（xmsf），再由它投递给应用。"
                + "推送服务本身在 Doze 白名单里、待机分组为豁免、允许自启动、休眠豁免。集成它只说明应用有这条通道，不算豁免。");
        GROUP_INTRO.put(G_LOCATION, "");
    }

    static final Tag IDLE_SYS = new Tag("Doze·系统豁免", G_IDLE, DANGER,
            "系统级省电白名单。手机进入 Doze 后，名单内应用照样能联网、持有唤醒锁、运行后台作业和闹钟；也不受应用待机分组和省电模式限制。",
            "来源：系统镜像预置（sysconfig 的 allow-in-power-save）或系统代码运行时加入，设置界面里改不了。\n"
                    + "查看：dumpsys deviceidle whitelist 中 system 开头的行。\n"
                    + "修改：dumpsys deviceidle sys-whitelist -包名 移除，记录保存在 /data/system/deviceidle.xml，重启后仍生效；sys-whitelist reset 全部恢复。");
    static final Tag IDLE_EXC = new Tag("省电模式·豁免", G_SAVER, DANGER,
            "不受省电模式和应用待机分组限制；Doze 不豁免，手机进入 Doze 后和普通应用一样受限。",
            "来源：系统镜像预置（sysconfig 的 allow-in-power-save-except-idle）。带 Doze 豁免标签的应用已包含这一项。\n"
                    + "查看：dumpsys deviceidle whitelist 中 system-excidle 开头的行。");
    static final Tag IDLE_USER = new Tag("Doze·用户豁免", G_IDLE, DANGER,
            "用户加进省电白名单的应用，效果和“Doze·系统豁免”一样：Doze 和应用待机都不限制。对应系统设置里的“电池优化 → 不优化”。",
            "来源：用户在设置里加入，或用户同意了应用弹出的请求（REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）。\n"
                    + "查看：dumpsys deviceidle whitelist 中 user 开头的行。\n"
                    + "修改：设置里改回“优化”，或 dumpsys deviceidle whitelist -包名。");
    static final Tag IDLE_REMOVED = new Tag("Doze·豁免已移除", G_IDLE, SAFE,
            "本来是“Doze·系统豁免”，已被手动从白名单移除，现在和普通应用一样受 Doze 限制。",
            "移除记录保存在 /data/system/deviceidle.xml，重启后仍生效。\n"
                    + "查看：dumpsys deviceidle 中 “Removed from whitelist system apps” 一段。\n"
                    + "恢复：dumpsys deviceidle sys-whitelist +包名。");
    static final Tag BUCKET_EXEMPT = new Tag("待机分组·豁免", G_BUCKET, DANGER,
            "待机分组为 EXEMPTED(5)：后台作业、闹钟、联网不受待机分组的频率限制。",
            "来源：系统按规则自动判定，用户不能直接设置。系统应用、Doze 白名单里的应用、设备管理员等通常在这一组。\n"
                    + "查看：am get-standby-bucket。");
    static final Tag BUCKET_RESTRICTED = new Tag("待机分组·受限", G_BUCKET, SAFE,
            "待机分组为 RESTRICTED(45)，最严格的一档：后台作业和闹钟大约每天只给一次运行机会。",
            "来源：系统把长期不用或后台耗电异常的应用放进这一组；用户主动打开应用后会被移出。\n"
                    + "查看：am get-standby-bucket。\n"
                    + "修改：am set-standby-bucket 包名 active（或 restricted）。");
    static final Tag AUTOSTART = new Tag("自启动·允许", G_AUTOSTART, CAUTION,
            "小米“自启动”已允许：应用可以在用户没打开它的情况下，被开机、系统广播或其他应用拉起后台进程。不允许时 HyperOS 会拦截这类被动启动。",
            "来源：用户在“应用管理 → 自启动”里的开关；系统应用多为预置允许。\n"
                    + "查看：cmd appops query-op 10008 allow（MIUIOP 10008）。\n"
                    + "修改：cmd appops set 包名 10008 ignore / allow。");
    static final Tag BG_RESTRICTED = new Tag("后台运行·受限", G_BG_RUN, SAFE,
            "系统的“后台限制”已打开：应用在后台不能运行作业和闹钟，也不能从后台启动前台服务。",
            "查看：cmd appops query-op RUN_ANY_IN_BACKGROUND ignore。\n"
                    + "修改：cmd appops set 包名 RUN_ANY_IN_BACKGROUND allow（或 ignore）。");
    static final Tag NET_WL = new Tag("后台数据·豁免", G_BG_DATA, CAUTION,
            "打开“省流量模式”后，这个应用仍能在后台使用移动数据。",
            "来源：用户在应用的流量设置里允许不受省流量限制，或系统预置。\n"
                    + "查看：cmd netpolicy list restrict-background-whitelist。\n"
                    + "修改：cmd netpolicy add / remove restrict-background-whitelist UID。");
    static final Tag NET_BL = new Tag("后台数据·受限", G_BG_DATA, SAFE,
            "禁止在后台使用移动数据，不管有没有开省流量模式。",
            "来源：设置里关掉了这个应用的“后台数据”。\n"
                    + "查看：cmd netpolicy list restrict-background-blacklist。\n"
                    + "修改：cmd netpolicy remove restrict-background-blacklist UID。");
    static final Tag SP_HIBERNATION = new Tag("休眠·豁免", G_SP, DANGER,
            "整个应用不会被 SmartPower 转入休眠，后台进程一直保持活动。",
            "名单类别 hibernation。来源 default 是系统内置，cloud control 是云控（同步写到 power_pkg_white_list）。");
    static final Tag SP_SCREENON = new Tag("休眠·亮屏时豁免", G_SP, CAUTION,
            "只在亮屏时不被转入休眠，熄屏后照常休眠。",
            "名单类别 screenon，云控部分同步写到 power_screenon_white_list。");
    static final Tag SP_ALARM = new Tag("休眠·闹钟豁免", G_SP, CAUTION,
            "应用休眠后，涉及它的闹钟不被 SmartPower 拦截，仍按时触发。",
            "名单类别 alarm，云控部分同步写到 power_alarm_white_list。");
    static final Tag SP_SERVICE = new Tag("休眠·服务豁免", G_SP, CAUTION,
            "应用休眠后，涉及它的服务启动和绑定不被 SmartPower 拦截。",
            "名单类别 service，云控部分同步写到 power_service_white_list。");
    static final Tag SP_PROVIDER = new Tag("休眠·Provider 豁免", G_SP, CAUTION,
            "应用休眠后，对它的 ContentProvider 访问不被 SmartPower 拦截。",
            "名单类别 provider，云控部分同步写到 power_provider_white_list。");
    static final Tag SP_PROC = new Tag("休眠·进程豁免", G_SP, DANGER,
            "应用的指定进程不会被转入休眠，其余进程照常休眠。常见的是推送进程，比如 com.tencent.mm:push、com.tencent.mobileqq:MSF。",
            "名单按进程名登记。云控部分同步写到 power_proc_white_list。");
    static final Tag SP_DYNAMIC = new Tag("休眠·临时豁免", G_SP, CAUTION,
            "系统运行时临时加入的豁免，条件消失后自动移除。原因有 wallpaper（正在用的动态壁纸）、external audio focus policy（正在播放音频）、depend（被其他进程依赖）、vpn、backup 等。",
            "来自 dumpsys smartpower policy 的 UidWhiteList 和 PidWhiteList。");
    static final Tag SP_BROADCAST = new Tag("休眠·广播豁免", G_SP, CAUTION,
            "应用休眠后，名单里指定的广播（比如亮屏、熄屏、网络变化）仍会送达它的进程。",
            "条目是“进程名 + 广播动作”直接拼接，例如 com.tencent.mmandroid.intent.action.SCREEN_OFF。云控部分同步写到 power_broadcast_white_list。");
    static final Tag FREEZE_ALLOW = new Tag("场景冻结·豁免", G_FREEZE, CAUTION,
            "在启动应用、极致省电、过热等场景下，名单内应用不被冻结。",
            "设置项 secure immobulus_mode_switch_restrict 中 allowlist 之后的部分，由系统进程（miui-services 的 CloudDataUpdate）按云控写入。"
                    + "格式 enable_<开关>_allowlist_<包>_…_wakeuplist_<包>_…，开关 24 表示两种冻结模式都开启。"
                    + "冻结记录可用 dumpsys greezer 查看（LM FZ 是启动时冻结）。");
    static final Tag FREEZE_WAKE = new Tag("场景冻结·可唤醒", G_FREEZE, CAUTION,
            "被场景冻结后，仍允许被唤醒（解冻）处理消息。代码内置的默认名单是微信和 GMS，云控下发后以云控为准。",
            "同一设置项中 wakeuplist 之后的部分。");
    static final Tag LOC_BYPASS = new Tag("定位开关·豁免", G_LOCATION, DANGER,
            "关掉系统定位总开关后，名单内应用仍能获取位置。Android 留给紧急呼叫等场景使用。",
            "设置项 global location_ignore_settings_package_whitelist。\n"
                    + "修改：settings put global location_ignore_settings_package_whitelist 包名,包名。");

    static final Tag MIPUSH = new Tag("小米推送·已集成", G_PUSH, NEUTRAL,
            "集成了小米推送，可以通过系统的小米推送服务在后台收消息。通知类消息由推送服务以这个应用的名义代发，"
                    + "应用没在运行、被冻结或没开自启动也能收到；透传类消息会把应用叫醒处理。",
            "判断依据：应用声明了接收 com.xiaomi.mipush.RECEIVE_MESSAGE 的组件（pm query-receivers）。\n"
                    + "收到过推送通知的应用，会留下以 mipush| 开头的通知渠道。\n"
                    + "要挡住推送，只能关掉对应渠道或这个应用的全部通知；系统的“本地通知”开关对推送代发的通知无效。");

    /** 全部标签，同一类型内按这里的先后展示。 */
    static final List<Tag> ALL = Arrays.asList(IDLE_SYS, IDLE_EXC, IDLE_USER, IDLE_REMOVED, BUCKET_EXEMPT, BUCKET_RESTRICTED,
            AUTOSTART, BG_RESTRICTED, NET_WL, NET_BL,
            SP_HIBERNATION, SP_SCREENON, SP_PROC, SP_DYNAMIC, SP_ALARM, SP_SERVICE, SP_PROVIDER, SP_BROADCAST,
            FREEZE_ALLOW, FREEZE_WAKE, MIPUSH, LOC_BYPASS);

    /** 按类型归组，顺序同 GROUP_INTRO。 */
    static Map<String, List<Tag>> byGroup() {
        Map<String, List<Tag>> groups = new LinkedHashMap<>();
        for (String g : GROUP_INTRO.keySet()) groups.put(g, new ArrayList<>());
        for (Tag t : ALL) groups.get(t.group).add(t);
        return groups;
    }

    private Tags() {
    }
}
