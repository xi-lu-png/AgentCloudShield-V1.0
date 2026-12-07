package hpcc.util; // 工具类所在包

import it.unisa.dia.gas.jpbc.Element; // JPBC 群元素
import it.unisa.dia.gas.jpbc.Field; // JPBC 群（用于取单位元）

import java.math.BigInteger; // 大整数指数
import java.util.ArrayList; // 并行分块结果列表
import java.util.List; // 列表接口
import java.util.concurrent.Callable; // 并行子任务
import java.util.concurrent.Future; // 并行结果

/**
 * Multi-exponentiation prod_i base_i^{exp_i} with Pippenger's bucket method.
 * Works for any JPBC group written multiplicatively (G on the curve, or G_T):
 * mul() is the group operation and square() is doubling/squaring.
 * 使用 Pippenger 桶方法计算多重幂 Π_i base_i^{exp_i}。
 * 适用于任何以乘法记号表示的 JPBC 群（曲线群 G 或目标群 G_T）：mul() 为群运算，square() 为倍点/平方。
 * The same routine is used for every scheme in the evaluation, so that the comparison is fair.
 * 实验中所有方案都调用同一例程，以保证对比公平。
 */
public final class MultiExp { // final 工具类
    private MultiExp() {} // 禁止实例化

    /** Choose the window size c minimising ceil(bits/c)*(n + 2^c). 选择窗口宽度 c，使 ceil(bits/c)·(n+2^c) 最小。 */
    static int bestWindow(int n, int bits) { // n 为底数个数，bits 为最大指数位数
        int best = 1; // 当前最优窗口
        long bestCost = Long.MAX_VALUE; // 当前最小代价
        for (int c = 1; c <= 16; c++) { // 枚举窗口宽度
            long w = (bits + c - 1) / c; // 窗口个数
            long cost = w * (n + (1L << c)); // 近似群运算次数
            if (cost < bestCost) { bestCost = cost; best = c; } // 更新最优
        } // 结束枚举
        return best; // 返回最优窗口
    } // 结束 bestWindow

    /** Sequential Pippenger multi-exponentiation. 串行 Pippenger 多重幂。 */
    public static Element multiExp(Field group, Element[] bases, BigInteger[] exps) { // group 为所在群，bases/exps 等长
        return multiExp(group, bases, exps, 0, bases.length); // 对整个区间计算
    } // 结束 multiExp

    /** Pippenger on the index range [from, to). 对下标区间 [from, to) 做 Pippenger 多重幂。 */
    public static Element multiExp(Field group, Element[] bases, BigInteger[] exps, int from, int to) { // 区间版本
        int n = to - from; // 本区间底数个数
        Element acc = group.newOneElement(); // 累加器（单位元：曲线上为无穷远点）
        if (n <= 0) return acc; // 空区间直接返回单位元
        int bits = 1; // 最大指数位长
        for (int i = from; i < to; i++) bits = Math.max(bits, exps[i].bitLength()); // 取最大位长
        int c = bestWindow(n, bits); // 窗口宽度
        int windows = (bits + c - 1) / c; // 窗口数
        int mask = (1 << c) - 1; // 取窗口位的掩码
        for (int w = windows - 1; w >= 0; w--) { // 从最高窗口向下
            if (w != windows - 1) { // 非首个窗口时
                for (int k = 0; k < c; k++) acc.square(); // 累加器左移 c 位（c 次倍点/平方）
            } // 结束移位
            Element[] buckets = new Element[1 << c]; // 桶：buckets[d] 收集窗口数字为 d 的底数之积
            int shift = w * c; // 当前窗口的位偏移
            for (int i = from; i < to; i++) { // 把每个底数放入对应桶
                int d = exps[i].shiftRight(shift).intValue() & mask; // 当前窗口数字
                if (d == 0) continue; // 数字为 0 时跳过
                if (buckets[d] == null) buckets[d] = bases[i].duplicate(); // 桶为空则复制底数
                else buckets[d].mul(bases[i]); // 否则累乘
            } // 结束分桶
            Element running = null; // 后缀积 Π_{e>=d} bucket[e]
            Element sum = null; // Σ_d d·bucket[d]（乘法记号为 Π bucket[d]^d）
            for (int d = mask; d >= 1; d--) { // 从大到小扫描桶
                if (buckets[d] != null) running = (running == null) ? buckets[d].duplicate() : running.mul(buckets[d]); // 更新后缀积
                if (running != null) sum = (sum == null) ? running.duplicate() : sum.mul(running); // 累加后缀积
            } // 结束桶求和
            if (sum != null) acc.mul(sum); // 合入累加器
        } // 结束窗口循环
        return acc; // 返回 Π base_i^{exp_i}
    } // 结束区间 multiExp

    /** Parallel multi-exponentiation: split the bases into chunks and multiply the partial results. 并行多重幂：将底数分块并行计算，再把部分结果相乘。 */
    public static Element multiExpParallel(Field group, Element[] bases, BigInteger[] exps, int threads) throws Exception { // threads 为并行度
        int n = bases.length; // 底数个数
        if (threads <= 1 || n < 64) return multiExp(group, bases, exps); // 规模小或单线程时直接串行
        int chunks = Math.min(threads, n / 32); // 每块至少 32 个底数
        List<Future<Element>> fs = new ArrayList<>(); // 子任务结果
        for (int k = 0; k < chunks; k++) { // 划分区间
            final int from = (int) ((long) n * k / chunks); // 区间起点
            final int to = (int) ((long) n * (k + 1) / chunks); // 区间终点
            Callable<Element> task = () -> multiExp(group, bases, exps, from, to); // 子任务
            fs.add(Parallel.pool().submit(task)); // 提交到共享线程池
        } // 结束划分
        Element acc = group.newOneElement(); // 累乘器
        for (Future<Element> f : fs) acc.mul(f.get()); // 合并各块结果
        return acc; // 返回结果
    } // 结束 multiExpParallel
} // 结束 MultiExp
