# Shizuku 在另一个进程里按类名反射创建这个服务，类名和无参构造都要留着
-keep class local.powerexempt.ShellService { public <init>(); }
