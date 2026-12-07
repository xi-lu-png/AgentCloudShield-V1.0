package hpcc.util; // 工具类所在包

import java.util.ArrayList; // 结果列表
import java.util.List; // 列表接口
import java.util.concurrent.ExecutorService; // 线程池接口
import java.util.concurrent.Executors; // 线程池工厂
import java.util.concurrent.Future; // 异步结果
import java.util.function.IntConsumer; // 以下标为参数的任务

/**
 * Shared fixed-size thread pool used by all schemes (tag generation, multi-exponentiation).
 * 所有方案共用的固定大小线程池（用于标签生成、多重幂并行计算）。
 */
public final class Parallel { // final 工具类
    private static ExecutorService pool; // 共享线程池
    private static int threads = Runtime.getRuntime().availableProcessors(); // 默认并行度 = 硬件线程数

    private Parallel() {} // 禁止实例化

    /** Current degree of parallelism. 当前并行度。 */
    public static synchronized int threads() { return threads; } // 返回线程数

    /** (Re)create the pool with the given number of threads. 以指定线程数（重新）创建线程池。 */
    public static synchronized void setThreads(int n) { // n 为线程数
        if (pool != null) pool.shutdownNow(); // 关闭旧线程池
        threads = Math.max(1, n); // 至少 1 个线程
        pool = Executors.newFixedThreadPool(threads, r -> { // 新建固定大小线程池
            Thread t = new Thread(r, "hpcc-worker"); // 命名工作线程
            t.setDaemon(true); // 守护线程，主程序结束即退出
            return t; // 返回线程
        }); // 结束工厂
    } // 结束 setThreads

    /** The shared pool (created lazily). 获取共享线程池（首次调用时创建）。 */
    public static synchronized ExecutorService pool() { // 懒加载
        if (pool == null) setThreads(threads); // 尚未创建时按默认线程数创建
        return pool; // 返回线程池
    } // 结束 pool

    /** Run body(i) for i in [0, n) using `threads` contiguous chunks and wait for completion. 将 [0,n) 划分为连续块并行执行 body(i)，并等待全部完成。 */
    public static void forRange(int n, IntConsumer body) throws Exception { // n 为任务数
        int th = threads(); // 并行度
        if (th <= 1 || n <= 1) { // 单线程或单任务
            for (int i = 0; i < n; i++) body.accept(i); // 直接串行执行
            return; // 结束
        } // 结束串行分支
        int chunks = Math.min(th, n); // 分块数
        List<Future<?>> fs = new ArrayList<>(); // 子任务句柄
        for (int k = 0; k < chunks; k++) { // 逐块提交
            final int from = (int) ((long) n * k / chunks); // 块起点
            final int to = (int) ((long) n * (k + 1) / chunks); // 块终点
            fs.add(pool().submit(() -> { for (int i = from; i < to; i++) body.accept(i); })); // 提交子任务
        } // 结束提交
        for (Future<?> f : fs) f.get(); // 等待并传播异常
    } // 结束 forRange
} // 结束 Parallel
