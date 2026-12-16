package local.powerexempt;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 没有 Shizuku 时的另一条路：手机已经取得 root 的，用 su 跑同一套脚本。
 * 脚本本身不变，仍然只读；只是执行的身份从 shell（uid 2000）换成了 root。
 */
final class RootShell {

    /**
     * 试着取得 root：su 跑得起来、身份确实是 0 才算。第一次调用时 root 管理器会弹出授权，用户没回应之前不返回，
     * 所以要在后台线程上调用。没有 su、被拒绝都返回 false。
     */
    static boolean available() {
        try {
            for (String l : run("id -u").split("\n")) if (l.trim().equals("0")) return true;
        } catch (IOException ignored) {
            // 没有 su，或者授权被拒绝后管道已经关了
        }
        return false;
    }

    /**
     * 以 root 身份跑一段脚本，取回全部输出（含错误输出）。脚本从标准输入喂给 su，不拼成命令行参数：
     * 各家 su（Magisk、KernelSU、APatch）对参数里引号的处理不一样，标准输入是都认的。
     * 脚本只有几 KB，一次写得进管道，写完关掉输入再读输出，不会两头互相等。
     */
    static String run(String script) throws IOException {
        Process p = new ProcessBuilder("su").redirectErrorStream(true).start();
        try {
            try (OutputStream out = p.getOutputStream()) {
                out.write(script.getBytes(StandardCharsets.UTF_8));
                out.write('\n');
            }
            return Collector.read(p.getInputStream());
        } finally {
            p.destroy();
        }
    }

    private RootShell() {
    }
}
