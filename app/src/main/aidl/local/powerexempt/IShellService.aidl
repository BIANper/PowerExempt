package local.powerexempt;

interface IShellService {
    // Shizuku 约定的销毁事务号
    void destroy() = 16777114;

    // 以 shell 身份执行脚本，返回合并了 stderr 的输出流
    ParcelFileDescriptor run(String script) = 1;
}
