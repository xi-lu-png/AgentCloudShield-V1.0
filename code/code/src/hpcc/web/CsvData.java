package hpcc.web; // Web 后端所在包

import java.io.IOException; // IO 异常
import java.nio.charset.StandardCharsets; // UTF-8
import java.nio.file.Files; // 文件工具
import java.nio.file.Path; // 路径
import java.util.ArrayList; // 动态列表
import java.util.List; // 列表接口
import java.util.Map; // 映射接口

/**
 * Catalog and loader of the measured CSV datasets shipped with the project (data replay for charts).
 * 项目自带实测 CSV 数据集的目录与加载器（供图表页数据回放）。
 * 每个数据集暴露 {id, group, title, desc, columns, rows}；数值列解析为 Double，其余为字符串。
 */
public final class CsvData { // CSV 数据服务
    private CsvData() {} // 禁止实例化

    /** Dataset catalog: id / group / title / description / relative path under data/. 数据集目录。 */
    public static final String[][] CATALOG = { // 目录表
            {"env", "运行环境", "软硬件与密码参数", "实验机器、JVM、JPBC 配对参数与默认设置", "env/environment.csv"},
            {"security", "安全测试", "21 项攻击/正确性测试", "每项测试的预期结果、试验次数与通过/拦截计数", "security/security_tests.csv"},
            {"exp2a", "参数敏感性", "块大小敏感性", "4 MB 文件、块大小 1–32 KB：标签生成/证明/验证/审计耗时、证明大小与存储开销", "exp2/exp2a_blocksize.csv"},
            {"exp2b", "参数敏感性", "块数与并行加速", "块数 100–2000：12 线程与单线程标签生成对比", "exp2/exp2b_blocknum.csv"},
            {"exp2c", "参数敏感性", "KS 节点数影响", "m = 3–11：DKG、密钥签发、注册与审计耗时", "exp2/exp2c_ksnodes.csv"},
            {"exp2d", "参数敏感性", "门限取值影响", "t = 1–5：DKG、密钥签发、注册与审计耗时", "exp2/exp2d_threshold.csv"},
            {"exp3a", "方案对比", "标签生成耗时 vs 文件大小", "本系统方案 vs LW-IDPDP（含在线阶段），文件 1–16 MB", "exp3/exp3a_filesize.csv"},
            {"exp3b", "方案对比", "审计时延与通信量 vs 挑战数", "c = 50–460：两方案 ProofGen/ProofVerify 与消息大小", "exp3/exp3b_challenge.csv"},
            {"exp3c", "方案对比", "存储开销对比", "认证器存储占比随块大小的变化", "exp3/exp3c_storage.csv"},
            {"exp3d", "方案对比", "掩码开销消融", "同一方案开/关掩码：ProofGen/ProofVerify 与证明大小", "exp3/exp3d_masking.csv"},
            {"exp4a", "分布式部署", "广域网时延下的 DKG 与签发", "多进程 TLS 1.3 集群，最大单向时延 L = 0–100 ms", "exp4/exp4a_network.csv"},
            {"exp4b", "分布式部署", "节点故障注入", "崩溃/遗漏故障下密钥签发成功率与耗时（m5t3 / m7t4）", "exp4/exp4b_failures.csv"},
            {"exp4c", "分布式部署", "并发审计吞吐与时延分位", "1–24 并发线程、64 个智能体归档：吞吐与 p50/p95/p99", "exp4/exp4c_concurrency.csv"},
            {"exp4d", "分布式部署", "多智能体批量验证加速比", "K = 1–64：逐个验证 vs 批量验证（同提供者/不同提供者）", "exp4/exp4d_batch.csv"},
    }; // 结束目录表

    /** Full catalog as JSON-friendly list. 以 JSON 友好结构返回目录。 */
    public static List<Object> catalog(Path dataDir) { // dataDir 为 data/ 根
        List<Object> out = new ArrayList<>(); // 输出
        for (String[] d : CATALOG) { // 遍历目录
            Map<String, Object> m = Json.obj(); // 条目
            m.put("id", d[0]); m.put("group", d[1]); m.put("title", d[2]); m.put("desc", d[3]); // 基本字段
            m.put("exists", Files.exists(dataDir.resolve(d[4]))); // 对应 CSV 是否存在
            out.add(m); // 加入
        } // 结束遍历
        return out; // 返回
    } // 结束 catalog

    /** Find catalog entry by id (null if unknown). 按 id 查找目录项。 */
    static String[] find(String id) { // 输入数据集 id
        for (String[] d : CATALOG) if (d[0].equals(id)) return d; // 命中
        return null; // 未找到
    } // 结束 find

    /**
     * Load one dataset: {id, group, title, desc, columns:[..], rows:[[..]], rowCount}.
     * 加载单个数据集，数值单元格解析为 Double，非数值保留字符串。
     */
    public static Map<String, Object> load(Path dataDir, String id) throws IOException { // 输入 data 目录与 id
        String[] d = find(id); // 查目录
        if (d == null) throw new IOException("unknown dataset: " + id); // 未知 id
        Path f = dataDir.resolve(d[4]); // 定位 CSV
        if (!Files.exists(f)) throw new IOException("dataset file missing: " + d[4]); // 文件缺失
        List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8); // 读取全部行
        if (lines.isEmpty()) throw new IOException("empty dataset: " + id); // 空文件
        List<Object> columns = new ArrayList<>(); // 列名
        for (String c : splitCsv(lines.get(0))) columns.add(c); // 首行为表头
        List<Object> rows = new ArrayList<>(); // 数据行
        for (int i = 1; i < lines.size(); i++) { // 逐行解析
            String line = lines.get(i); // 当前行
            if (line.isBlank()) continue; // 跳过空行
            String[] cells = splitCsv(line); // 切分单元格
            if (cells.length > columns.size()) { // 首列（文本列）含未加引号的逗号：把多出的部分合并回首列
                int extra = cells.length - columns.size(); // 多出的列数
                StringBuilder first = new StringBuilder(cells[0]); // 合并缓冲
                for (int k = 1; k <= extra; k++) first.append(',').append(cells[k]); // 逐段拼回
                String[] merged = new String[columns.size()]; // 合并后的单元格
                merged[0] = first.toString(); // 首列
                System.arraycopy(cells, extra + 1, merged, 1, columns.size() - 1); // 其余列右对齐复制
                cells = merged; // 替换
            } // 结束合并
            List<Object> row = new ArrayList<>(cells.length); // 行数组
            for (String cell : cells) row.add(parseCell(cell)); // 数值化
            rows.add(row); // 加入
        } // 结束行循环
        Map<String, Object> out = Json.obj(); // 输出对象
        out.put("id", d[0]); out.put("group", d[1]); out.put("title", d[2]); out.put("desc", d[3]); // 元信息
        out.put("columns", columns); out.put("rows", rows); out.put("rowCount", rows.size()); // 数据
        return out; // 返回
    } // 结束 load

    /** Split a CSV line (project CSVs contain no quoted commas; keep simple and fast). 切分 CSV 行。 */
    static String[] splitCsv(String line) { // 输入一行
        return line.split(",", -1); // 直接按逗号切分（保留尾部空列）
    } // 结束 splitCsv

    /** Parse one cell: number when possible, else trimmed string. 解析单元格：优先数值。 */
    static Object parseCell(String cell) { // 输入单元格文本
        String t = cell.trim(); // 去空白
        if (t.isEmpty()) return null; // 空值
        try { return Double.parseDouble(t); } catch (NumberFormatException ignored) { } // 尝试数值
        return t; // 保留字符串
    } // 结束 parseCell

    /** Load key/value style CSV (environment.csv) as an ordered map. 加载键值型 CSV（如 environment.csv）。 */
    public static Map<String, Object> loadKeyValue(Path dataDir, String rel) throws IOException { // 输入相对路径
        Map<String, Object> kv = Json.obj(); // 输出
        Path f = dataDir.resolve(rel); // 定位
        if (!Files.exists(f)) return kv; // 缺失则返回空
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) { // 逐行
            int c = line.indexOf(','); // 首个逗号
            if (c <= 0) continue; // 非法行跳过
            kv.put(line.substring(0, c).trim(), parseCell(line.substring(c + 1))); // 键 → 值
        } // 结束遍历
        return kv; // 返回
    } // 结束 loadKeyValue

    /** Column index by name, -1 if absent. 按列名找下标。 */
    public static int colIndex(List<Object> columns, String name) { // 输入列名表
        for (int i = 0; i < columns.size(); i++) if (name.equals(columns.get(i))) return i; // 匹配
        return -1; // 未找到
    } // 结束 colIndex
} // 结束 CsvData
