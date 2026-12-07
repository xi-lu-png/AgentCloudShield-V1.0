package hpcc.util; // 工具类所在包

import java.io.IOException; // IO 异常
import java.nio.file.Path; // 路径
import java.util.ArrayList; // 列表
import java.util.Arrays; // 数组工具
import java.util.LinkedHashMap; // 保持插入顺序的映射
import java.util.List; // 列表接口
import java.util.Locale; // 数字格式
import java.util.Map; // 映射接口

/**
 * Repeated-measurement statistics: mean, sample standard deviation, 95% confidence interval (Student t),
 * percentiles; and a recorder that writes both a summary CSV and the raw per-repetition samples.
 * 重复测量统计：均值、样本标准差、95% 置信区间（Student t 分布）、百分位数；
 * 以及同时写出汇总 CSV 与每次重复原始样本的记录器。
 */
public final class Stats { // 统计工具
    private Stats() {} // 禁止实例化

    /** Two-sided 97.5% Student-t quantiles for df = 1..30 (df > 30 uses 1.96). 自由度 1..30 的双侧 t 分位数（97.5%），df>30 时取 1.96。 */
    private static final double[] T975 = {12.706, 4.303, 3.182, 2.776, 2.571, 2.447, 2.365, 2.306, 2.262, 2.228, 2.201, 2.179, 2.160, 2.145, 2.131, // 自由度 1..15
            2.120, 2.110, 2.101, 2.093, 2.086, 2.080, 2.074, 2.069, 2.064, 2.060, 2.056, 2.052, 2.048, 2.045, 2.042}; // 自由度 16..30

    public static double mean(double[] x) { double s = 0; for (double v : x) s += v; return s / x.length; } // 均值
    public static double std(double[] x) { // 样本标准差（n-1）
        if (x.length < 2) return 0; // 单样本时为 0
        double mu = mean(x), s = 0; for (double v : x) s += (v - mu) * (v - mu); // 平方和
        return Math.sqrt(s / (x.length - 1)); // 开方
    } // 结束 std
    public static double ci95(double[] x) { // 95% 置信区间半宽
        if (x.length < 2) return 0; // 单样本时为 0
        int df = x.length - 1; double t = df <= 30 ? T975[df - 1] : 1.96; // t 分位数
        return t * std(x) / Math.sqrt(x.length); // 半宽
    } // 结束 ci95
    public static double percentile(double[] x, double p) { // 百分位数（线性插值）
        double[] s = x.clone(); Arrays.sort(s); // 排序
        double pos = p / 100.0 * (s.length - 1); int lo = (int) Math.floor(pos), hi = (int) Math.ceil(pos); // 位置
        return s[lo] + (s[hi] - s[lo]) * (pos - lo); // 插值
    } // 结束 percentile

    /** Collects samples per (x value, metric) and writes summary + raw CSVs. 按 (自变量, 指标) 收集样本并写出汇总与原始 CSV。 */
    public static final class Recorder { // 记录器
        final String xName; // 自变量列名
        final List<String> metrics = new ArrayList<>(); // 指标名（有序）
        final Map<String, Map<String, List<Double>>> data = new LinkedHashMap<>(); // x -> 指标 -> 样本
        public Recorder(String xName, String... metrics) { this.xName = xName; this.metrics.addAll(Arrays.asList(metrics)); } // 构造
        public void add(Object x, String metric, double v) { // 添加一个样本
            data.computeIfAbsent(String.valueOf(x), k -> new LinkedHashMap<>()).computeIfAbsent(metric, k -> new ArrayList<>()).add(v); // 追加
        } // 结束 add
        public double[] samples(Object x, String metric) { // 取样本数组
            List<Double> l = data.getOrDefault(String.valueOf(x), Map.of()).getOrDefault(metric, List.of()); // 查找
            double[] a = new double[l.size()]; for (int i = 0; i < a.length; i++) a[i] = l.get(i); return a; // 转数组
        } // 结束 samples
        /** Write <name>.csv (mean/std/ci95/n per metric) and <name>_raw.csv (long format). 写出汇总 CSV 与长格式原始样本 CSV。 */
        public void write(Path dir, String name) throws IOException { // dir 输出目录，name 文件名前缀
            StringBuilder h = new StringBuilder(xName); // 表头
            for (String m : metrics) h.append(',').append(m).append("_mean,").append(m).append("_std,").append(m).append("_ci95,").append(m).append("_n"); // 各指标四列
            List<String> rows = new ArrayList<>(); // 汇总行
            List<String> raw = new ArrayList<>(); // 原始行
            for (Map.Entry<String, Map<String, List<Double>>> e : data.entrySet()) { // 遍历自变量
                StringBuilder r = new StringBuilder(e.getKey()); // 行首为自变量
                for (String m : metrics) { // 遍历指标
                    double[] s = samples(e.getKey(), m); // 样本
                    if (s.length == 0) { r.append(",,,,0"); continue; } // 无样本
                    r.append(String.format(Locale.US, ",%.4f,%.4f,%.4f,%d", mean(s), std(s), ci95(s), s.length)); // 统计量
                    for (int i = 0; i < s.length; i++) raw.add(String.format(Locale.US, "%s,%s,%d,%.4f", e.getKey(), m, i + 1, s[i])); // 原始样本
                } // 结束指标
                rows.add(r.toString()); // 加入汇总
            } // 结束自变量
            CsvWriter.write(dir.resolve(name + ".csv"), h.toString(), rows); // 写汇总
            CsvWriter.write(dir.resolve(name + "_raw.csv"), xName + ",metric,rep,value", raw); // 写原始样本
        } // 结束 write
    } // 结束 Recorder
} // 结束 Stats
