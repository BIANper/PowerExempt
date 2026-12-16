package local.powerexempt;

import android.os.ParcelFileDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** 由 Shizuku 拉起，运行在 shell 身份（uid 2000）的独立进程里。 */
public class ShellService extends IShellService.Stub {

    /** Shizuku 用反射创建，需要公开的无参构造。 */
    public ShellService() {
    }

    @Override
    public void destroy() {
        System.exit(0);
    }

    /** 返回管道的读端；脚本的输出由后台线程边跑边写进去，对方读完或关闭后结束脚本。 */
    @Override
    public ParcelFileDescriptor run(String script) {
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            Process p = new ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start();
            p.getOutputStream().close();
            new Thread(() -> {
                try (InputStream in = p.getInputStream();
                     OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } catch (IOException ignored) {
                    // 读取端关闭时直接结束
                } finally {
                    p.destroy();
                }
            }, "shell-pump").start();
            return pipe[0];
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage());
        }
    }
}
