package hpcc.experiment; // 实验入口所在包

import hpcc.data.MemoryCorpus; // 模拟记忆数据
import hpcc.net.KSCluster; // 多进程 TLS 部署
import hpcc.scheme.HomAuthCore; // 共享引擎
import hpcc.scheme.LWIDPDP; // 基线：LW-IDPDP
import hpcc.scheme.MemoryFile; // 编码
import hpcc.scheme.OurScheme; // 本系统方案
import hpcc.util.CryptoUtil; // 配对加载
import hpcc.util.CsvWriter; // CSV 输出
import hpcc.util.Parallel; // 线程池
import hpcc.util.Stats; // 统计
import it.unisa.dia.gas.jpbc.Pairing; // 配对

import java.io.File; // 文件
import java.lang.management.ManagementFactory; // 获取物理内存
import java.nio.file.Files; // 文件工具
import java.nio.file.Path; // 路径
import java.nio.file.Paths; // 路径工具
import java.util.ArrayList; // 列表
import java.util.Arrays; // 数组工具
import java.util.HashSet; // 集合
import java.util.List; // 列表接口
import java.util.Locale; // 数字格式
import java.util.Random; // 随机数
import java.util.Set; // 集合接口
import java.util.concurrent.ExecutorService; // 线程池
import java.util.concurrent.Executors; // 线程池工厂
import java.util.concurrent.Future; // 异步结果

/**
 * Experiment driver: generates every measured CSV dataset under data/ (all measurements are real runs on
 * simulated memory data from fixed seeds); the datasets are replayed by the performance / security pages.
 * 实验主程序：生成 data 目录下的全部实测 CSV 数据集（所有测量均为真实运行，数据为固定种子生成的
 * 模拟记忆数据），由「性能分析中心」「安全攻击实验室」页面回放。
 *   exp2  -> parameter sensitivity (block size, number of blocks, KS nodes m, threshold t)   参数敏感性 4 个数据集（「性能分析中心·参数敏感性」选项卡回放）
 *   exp3  -> comparison with the LW-IDPDP baseline (tag, audit, communication, storage)   与 LW-IDPDP 对比数据集（data/exp3 保留，页面未展示）
 *   exp3mask -> masking ablation (with / without masking overhead)   掩码开销消融（支撑「安全攻击实验室」隐私恢复演示）
 *   exp4net  -> multi-process TLS KS deployment: emulated WAN latency and KS failures   WAN 时延与故障注入（「分布式部署」选项卡与「集群与密钥管理」页回放）
 *   exp4conc -> concurrent multi-agent audit throughput and latency distribution           并发吞吐与延迟分布（「分布式部署」选项卡回放）
 *   exp4batch-> multi-agent batch auditing                                                   批量验证加速（「分布式部署」选项卡回放）
 *   security -> 21 empirical security tests (security_tests.csv)                                       21 项安全测试（「安全攻击实验室」页回放）
 * Usage: java -Xmx10g -cp out;lib/* hpcc.experiment.RunExperiments <codeDir> [experiments...]
 * 用法：java -Xmx10g -cp out;lib/* hpcc.experiment.RunExperiments <code 目录> [实验名...]
 */
public class RunExperiments { // 实验入口类

    static final int R = 10; // 默认重复次数（报告均值 ± 标准差与 95% 置信区间）
    static final int R_HEAVY = 5; // 标签生成等重负载测量的重复次数
    static final long SEED = 20260926L; // 挑战下标抽样的随机种子（系数 v_j 与掩码仍来自 SecureRandom）
    static final int KB = 1024; // 1 KB 字节数
    static final int MB = 1024 * 1024; // 1 MB 字节数
    static final int DEF_BLOCK = 4 * KB; // 默认块大小 4 KB
    static final int DEF_N = 500; // 默认块数
    static final int DEF_M = 5, DEF_T = 3, DEF_C = 100; // 默认 KS 数、门限与挑战块数

    static Pairing pairing; // 配对
    static MemoryCorpus corpus; // 模拟记忆数据
    static Path dataDir; // 输出根目录 data/
    static Path codeDir; // code 目录
    static final Random rnd = new Random(SEED); // 下标抽样随机源

    public static void main(String[] args) throws Exception { // 程序入口
        codeDir = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize(); // code 根目录
        dataDir = codeDir.resolve("data"); // 数据目录
        Set<String> which = new HashSet<>(Arrays.asList(args).subList(Math.min(1, args.length), args.length)); // 选择的实验
        if (which.isEmpty()) which.addAll(Arrays.asList("env", "security", "exp2", "exp3", "exp3mask", "exp4net", "exp4conc", "exp4batch")); // 默认全部
        pairing = CryptoUtil.loadPairing(codeDir.resolve("a.properties").toString()); // 加载 Type A 配对
        corpus = MemoryCorpus.generate(); // 生成模拟数据（固定种子）
        System.out.printf("Simulated memory: %.1f MB stream, %d agent archives of %d KB%n", corpus.corpusBytes() / 1e6, corpus.agents(), MemoryCorpus.AGENT_BYTES / 1024); // 提示
        warmup(); // JIT 预热并做正确性自检
        if (which.contains("env")) writeEnvironment(); // 实验环境
        if (which.contains("security")) SecurityTests.run(pairing, dataDir.resolve("security"), corpus.prefix(2 * MB), 100, rnd); // 安全测试（每项 100 次）
        if (which.contains("exp2")) { exp2a(); exp2b(); exp2c(); exp2d(); } // 实验 2
        if (which.contains("exp3")) { exp3a(); exp3b(); exp3c(); } // 实验 3
        if (which.contains("exp3mask")) exp3mask(); // 掩码开销消融实验（本系统方案开/关掩码，数据供「安全攻击实验室」隐私演示引用）
        if (which.contains("exp4net")) { exp4a(); exp4b(); } // 实验 4 网络
        if (which.contains("exp4conc")) exp4c(); // 实验 4 并发
        if (which.contains("exp4batch")) exp4d(); // 实验 4 批量
        System.out.println("All CSV written under " + dataDir); // 完成
        System.exit(0); // 结束（关闭守护线程池）
    } // 结束 main

    static double ms(long t0) { return (System.nanoTime() - t0) / 1e6; } // 自 t0 起的毫秒数

    /** Write hardware/software environment for reproducibility. 写出软硬件环境信息以便复现。 */
    static void writeEnvironment() throws Exception { // 写 data/env/environment.csv
        com.sun.management.OperatingSystemMXBean os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean(); // 系统信息
        List<String> rows = new ArrayList<>(); // 行
        String cpu = System.getenv().getOrDefault("PROCESSOR_IDENTIFIER", "unknown"); // CPU 标识（环境变量，较笼统）
        try { // Windows 下通过 wmic 查询准确的 CPU 型号
            Process p = new ProcessBuilder("wmic", "cpu", "get", "name").redirectErrorStream(true).start(); // 执行 wmic
            for (String s : new String(p.getInputStream().readAllBytes()).split("\\R")) if (!s.isBlank() && !s.trim().equals("Name")) cpu = s.trim(); // 取型号行
        } catch (Exception ignored) { } // 非 Windows 平台保持环境变量值
        rows.add("cpu," + cpu.replace(',', ';')); // CPU 型号
        rows.add("physical_cores," + physicalCores()); // 物理核心数
        rows.add("hardware_threads," + Runtime.getRuntime().availableProcessors()); // 硬件线程数
        rows.add(String.format(Locale.US, "physical_memory_GB,%.1f", os.getTotalMemorySize() / 1e9)); // 物理内存
        rows.add("os," + System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch")); // 操作系统
        rows.add("jvm," + System.getProperty("java.vm.name").replace(',', ';') + " " + System.getProperty("java.version")); // JVM 信息
        rows.add(String.format(Locale.US, "jvm_max_heap_GB,%.1f", Runtime.getRuntime().maxMemory() / 1e9)); // 最大堆
        rows.add("pairing_library,JPBC 2.0.0 (pure Java; native PBC disabled)"); // 密码库
        rows.add("pairing_type,Type A symmetric (supersingular y^2=x^3+x)"); // 曲线类型
        rows.add("q_bits," + pairing.getZr().getOrder().bitLength()); // 群阶位数
        rows.add("field_p_bits," + new java.math.BigInteger(new String(Files.readAllBytes(codeDir.resolve("a.properties"))).split("\\s+")[3]).bitLength()); // 基域 p 位数
        rows.add("G_bytes," + HomAuthCore.gBytes(pairing)); // G 元素字节数 |G|
        rows.add("GT_bytes," + HomAuthCore.gtBytes(pairing)); // G_T 元素字节数 |G_T|
        rows.add("Zq_bytes," + HomAuthCore.zrBytes(pairing)); // Z_q 元素字节数 |Z_q|
        rows.add("sector_bytes," + MemoryFile.sectorBytesFor(pairing.getZr().getOrder())); // 扇区字节数 L_s
        rows.add("repetitions_default," + R); // 默认重复次数
        rows.add("repetitions_heavy," + R_HEAVY); // 重负载重复次数
        rows.add("worker_threads_parallel_phases," + Parallel.threads()); // 并行阶段线程数
        rows.add("workload,simulated pseudo-random bytes (java.util.Random; seed " + MemoryCorpus.SEED + "; 16 MB stream + " + MemoryCorpus.AGENTS + " x " + MemoryCorpus.AGENT_BYTES / 1024 + " KB agents)"); // 工作负载说明
        CsvWriter.write(dataDir.resolve("env").resolve("environment.csv"), "key,value", rows); // 写出
        for (String r : rows) System.out.println("  env " + r); // 打印
    } // 结束 writeEnvironment

    /** Number of physical cores (Windows wmic; -1 if unknown). 物理核心数（通过 wmic 查询，未知时为 -1）。 */
    static int physicalCores() { // 查询物理核心
        try { // 执行 wmic
            Process p = new ProcessBuilder("wmic", "cpu", "get", "NumberOfCores").redirectErrorStream(true).start(); // 命令
            int sum = 0; // 多路 CPU 时求和
            for (String s : new String(p.getInputStream().readAllBytes()).split("\\R")) if (s.trim().matches("\\d+")) sum += Integer.parseInt(s.trim()); // 解析数字行
            return sum > 0 ? sum : -1; // 返回
        } catch (Exception e) { return -1; } // 失败
    } // 结束 physicalCores

    /** JIT warm-up and correctness self-check of both schemes. JIT 预热并对两个方案做正确性自检。 */
    static void warmup() throws Exception { // 预热
        byte[] data = corpus.prefix(256 * KB); // 256 KB 模拟数据
        OurScheme.SystemParams sp = OurScheme.setup(pairing, 5, 3, -1); // 系统初始化 Setup
        OurScheme.Agent ag = OurScheme.keygen(sp, "warm", DEF_BLOCK, null); // 密钥生成 KeyGen
        for (int i = 0; i < 3; i++) { // 重复几次以触发 JIT 编译
            OurScheme.Outsourced o = OurScheme.memAuth(sp, ag, "w", i + 1, data); // 记忆认证 MemAuth
            OurScheme.registerFile(sp, o.tag); // 登记
            OurScheme.AuditContext ctx = OurScheme.tpaFetch(sp, ag.id, "w", ag.u, null); // TPA 获取
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, o.file.n, 30, rnd); // 挑战
            if (!OurScheme.proofVerify(sp, ctx, ch, OurScheme.proofGen(sp, ctx.pk, o, ch, false))) throw new IllegalStateException("Ours verify failed"); // 自检
        } // 结束
        LWIDPDP.Params lp = LWIDPDP.setup(pairing); // LW-IDPDP 系统初始化
        LWIDPDP.UserKey lk = LWIDPDP.keygen(lp, "warm"); // LW-IDPDP 的 PIDGen 与 Extract
        LWIDPDP.FilePackage lf = LWIDPDP.tagGen(lp, lk, "w", Arrays.copyOf(data, 32 * KB), sp.sectorBytes); // 标签
        if (!LWIDPDP.serverCheckTags(lp, lk, lf)) throw new IllegalStateException("LW tag check failed"); // 服务器按式 (3) 检查标签
        HomAuthCore.Challenge lch = LWIDPDP.challenge(lp, lf.file.n, 30, rnd); // 挑战
        if (!LWIDPDP.proofVerify(lp, lk, "w", lch, LWIDPDP.proofGen(lp, lf, lch))) throw new IllegalStateException("LW verify failed"); // 自检
        System.out.println("Correctness checks passed for Ours and LW-IDPDP."); // 通过
    } // 结束 warmup

    /** Prepare an outsourced file of ours and its audit context. 准备本系统方案的外包文件与审计上下文。 */
    static OurScheme.AuditContext outsource(OurScheme.SystemParams sp, OurScheme.Agent ag, String name, OurScheme.Outsourced o, HomAuthCore.PublicKey pk) throws Exception { // 输入
        if (OurScheme.registerFile(sp, o.tag) < sp.t) throw new IllegalStateException("registration failed"); // 登记
        return OurScheme.tpaFetch(sp, ag.id, name, ag.u, pk); // TPA 获取元数据
    } // 结束 outsource

    // ======================= Experiment 2 / 实验 2 =======================

    /** Exp. 2(a): block size 1-32 KB on a 4 MB simulated memory file. 实验 2(a)：4 MB 模拟记忆文件上块大小 1–32 KB。 */
    static void exp2a() throws Exception { // 块大小
        Stats.Recorder rec = new Stats.Recorder("block_KB", "memauth_ms", "proofgen_ms", "proofverify_ms", "audit_ms", "precompute_ms", "n", "s", "proof_bytes", "storage_overhead_pct"); // 记录器
        byte[] data = corpus.prefix(4 * MB); // 4 MB 模拟数据
        OurScheme.SystemParams sp = OurScheme.setup(pairing, DEF_M, DEF_T, -1); // 系统初始化 Setup
        for (int kb : new int[]{1, 2, 4, 8, 16, 32}) { // 块大小
            OurScheme.Agent ag = OurScheme.keygen(sp, "agent-bs" + kb, kb * KB, null); // KeyGen（决定 s）
            long t0 = System.nanoTime(); // 计时
            HomAuthCore.PublicKey pk = HomAuthCore.makePublicKey(pairing, ag.Z, ag.u); // 一次性预计算 Y_k
            rec.add(kb, "precompute_ms", ms(t0)); // 记录
            OurScheme.Outsourced o = null; OurScheme.AuditContext ctx = null; // 外包包与上下文
            for (int r = 0; r < R; r++) { // 重复
                t0 = System.nanoTime(); // 计时
                o = OurScheme.memAuth(sp, ag, "mem", r + 1, data); // MemAuth（并行）
                rec.add(kb, "memauth_ms", ms(t0)); // 记录
                ctx = outsource(sp, ag, "mem", o, pk); // 登记新版本并获取
                HomAuthCore.Challenge ch = OurScheme.challenge(sp, o.file.n, DEF_C, rnd); // 挑战
                t0 = System.nanoTime(); HomAuthCore.MaskedProof pr = OurScheme.proofGen(sp, pk, o, ch, false); double g = ms(t0); // ProofGen（单线程）
                t0 = System.nanoTime(); boolean ok = OurScheme.proofVerify(sp, ctx, ch, pr); double v = ms(t0); // ProofVerify（单线程）
                if (!ok) throw new IllegalStateException("verify fail"); // 必须通过
                rec.add(kb, "proofgen_ms", g); rec.add(kb, "proofverify_ms", v); rec.add(kb, "audit_ms", g + v); // 记录
            } // 结束重复
            rec.add(kb, "n", o.file.n); rec.add(kb, "s", o.file.s); // 块数与扇区数
            rec.add(kb, "proof_bytes", OurScheme.proofBytes(pairing, o.file.s)); // 证明大小
            rec.add(kb, "storage_overhead_pct", 100.0 * OurScheme.storageBytes(pairing, o.file.n) / data.length); // 认证器存储开销
            System.out.printf(Locale.US, "  2a block=%dKB n=%d s=%d memauth=%.0f audit=%.0f ms%n", kb, o.file.n, o.file.s, Stats.mean(rec.samples(kb, "memauth_ms")), Stats.mean(rec.samples(kb, "audit_ms"))); // 进度
        } // 结束块大小
        rec.write(dataDir.resolve("exp2"), "exp2a_blocksize"); // 写出
    } // 结束 exp2a

    /** Exp. 2(b): number of blocks n = 100..2000 (4 KB), MemAuth with 12 threads and 1 thread. 实验 2(b)：块数 n，MemAuth 分别用 12 线程与 1 线程。 */
    static void exp2b() throws Exception { // 块数
        Stats.Recorder rec = new Stats.Recorder("n", "memauth_par_ms", "memauth_1thr_ms", "proofgen_ms", "proofverify_ms"); // 记录器
        OurScheme.SystemParams sp = OurScheme.setup(pairing, DEF_M, DEF_T, -1); // 系统初始化 Setup
        OurScheme.Agent ag = OurScheme.keygen(sp, "agent-n", DEF_BLOCK, null); // 密钥生成 KeyGen
        HomAuthCore.PublicKey pk = HomAuthCore.makePublicKey(pairing, ag.Z, ag.u); // 预计算
        int full = Parallel.threads(); // 并行线程数
        int ver = 1; // 版本号
        for (int n : new int[]{100, 200, 500, 1000, 2000}) { // 块数
            byte[] data = corpus.prefix(n * DEF_BLOCK); // n 块模拟数据
            OurScheme.Outsourced o = null; OurScheme.AuditContext ctx = null; // 外包包
            for (int r = 0; r < R; r++) { // 并行 MemAuth
                long t0 = System.nanoTime(); o = OurScheme.memAuth(sp, ag, "mem-n", ver++, data); rec.add(n, "memauth_par_ms", ms(t0)); // 记录
            } // 结束
            Parallel.setThreads(1); // 切换为单线程
            for (int r = 0; r < R_HEAVY; r++) { // 单线程 MemAuth
                long t0 = System.nanoTime(); o = OurScheme.memAuth(sp, ag, "mem-n", ver++, data); rec.add(n, "memauth_1thr_ms", ms(t0)); // 记录
            } // 结束
            Parallel.setThreads(full); // 恢复并行
            ctx = outsource(sp, ag, "mem-n", o, pk); // 登记最新版本
            for (int r = 0; r < R; r++) { // 审计
                HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, DEF_C, rnd); // 挑战
                long t0 = System.nanoTime(); HomAuthCore.MaskedProof pr = OurScheme.proofGen(sp, pk, o, ch, false); rec.add(n, "proofgen_ms", ms(t0)); // 证明生成 ProofGen
                t0 = System.nanoTime(); if (!OurScheme.proofVerify(sp, ctx, ch, pr)) throw new IllegalStateException("verify fail"); rec.add(n, "proofverify_ms", ms(t0)); // 证明验证 ProofVerify
            } // 结束审计
            System.out.printf(Locale.US, "  2b n=%d memauth(par)=%.0f memauth(1thr)=%.0f gen=%.0f ver=%.0f ms%n", n, Stats.mean(rec.samples(n, "memauth_par_ms")), Stats.mean(rec.samples(n, "memauth_1thr_ms")), Stats.mean(rec.samples(n, "proofgen_ms")), Stats.mean(rec.samples(n, "proofverify_ms"))); // 进度
        } // 结束块数
        rec.write(dataDir.resolve("exp2"), "exp2b_blocknum"); // 写出
    } // 结束 exp2b

    /** Shared body of Exp. 2(c)/(d): setup, keygen and audit for a given (m, t). 实验 2(c)/(d) 的公共部分。 */
    static void ksPoint(Stats.Recorder rec, Object x, int m, int t, byte[] data) throws Exception { // x 为自变量取值
        for (int r = 0; r < R; r++) { // 重复
            OurScheme.SystemParams sp = OurScheme.setup(pairing, m, t, -1); // Feldman 分布式密钥生成
            rec.add(x, "setup_node_ms", sp.setupDealMsPerNode + sp.setupVerifyMsPerNode); // 每节点 DKG 计算时间
            OurScheme.KeyGenStats st = new OurScheme.KeyGenStats(); // 统计
            OurScheme.Agent ag = OurScheme.keygen(sp, "agent-ks", DEF_BLOCK, st); // 智能体密钥生成 AgentKeyGen
            rec.add(x, "keygen_user_issue_ms", st.userIssueMs); // 用户侧签发计算
            rec.add(x, "keygen_user_local_ms", st.userLocalMs); // 用户侧本地计算（U 与 PoP）
            rec.add(x, "keygen_ks_node_ms", st.ksMsPerNode); // 每 KS 响应计算
            rec.add(x, "register_ks_node_ms", st.registerMsPerNode); // 每 KS 注册核对
            if (r < 3) { // 审计时延只需验证与 (m,t) 无关，取 3 次
                HomAuthCore.PublicKey pk = HomAuthCore.makePublicKey(pairing, ag.Z, ag.u); // 预计算
                OurScheme.Outsourced o = OurScheme.memAuth(sp, ag, "mem-ks", 1, data); // 记忆认证 MemAuth
                OurScheme.AuditContext ctx = outsource(sp, ag, "mem-ks", o, pk); // 登记
                HomAuthCore.Challenge ch = OurScheme.challenge(sp, o.file.n, DEF_C, rnd); // 挑战
                long t0 = System.nanoTime(); // 计时
                if (!OurScheme.proofVerify(sp, ctx, ch, OurScheme.proofGen(sp, pk, o, ch, false))) throw new IllegalStateException("verify fail"); // 审计
                rec.add(x, "audit_ms", ms(t0)); // 记录
            } // 结束审计
        } // 结束重复
    } // 结束 ksPoint

    /** Exp. 2(c): number of KS nodes m = 3..11 (t = 3). 实验 2(c)：KS 节点数。 */
    static void exp2c() throws Exception { // KS 节点数
        Stats.Recorder rec = new Stats.Recorder("m", "setup_node_ms", "keygen_user_issue_ms", "keygen_user_local_ms", "keygen_ks_node_ms", "register_ks_node_ms", "audit_ms"); // 记录器
        byte[] data = corpus.prefix(DEF_N * DEF_BLOCK); // 默认文件
        for (int m : new int[]{3, 5, 7, 9, 11}) { ksPoint(rec, m, m, Math.min(DEF_T, m), data); System.out.printf(Locale.US, "  2c m=%d setup/node=%.1f ms%n", m, Stats.mean(rec.samples(m, "setup_node_ms"))); } // 扫描 m
        rec.write(dataDir.resolve("exp2"), "exp2c_ksnodes"); // 写出
    } // 结束 exp2c

    /** Exp. 2(d): threshold t = 1..5 (m = 5). 实验 2(d)：门限 t。 */
    static void exp2d() throws Exception { // 门限
        Stats.Recorder rec = new Stats.Recorder("t", "setup_node_ms", "keygen_user_issue_ms", "keygen_user_local_ms", "keygen_ks_node_ms", "register_ks_node_ms", "audit_ms"); // 记录器
        byte[] data = corpus.prefix(DEF_N * DEF_BLOCK); // 默认文件
        for (int t = 1; t <= 5; t++) { ksPoint(rec, t, DEF_M, t, data); System.out.printf(Locale.US, "  2d t=%d issue=%.1f ms%n", t, Stats.mean(rec.samples(t, "keygen_user_issue_ms"))); } // 扫描 t
        rec.write(dataDir.resolve("exp2"), "exp2d_threshold"); // 写出
    } // 结束 exp2d

    // ======================= Experiment 3 / 实验 3 =======================

    /** Exp. 3(a): tag generation vs file size (1-16 MB), all schemes, parallel tag generation. 实验 3(a)：标签生成时间随文件大小变化（四个方案，并行）。 */
    static void exp3a() throws Exception { // 文件大小
        Stats.Recorder rec = new Stats.Recorder("file_MB", "ours_ms", "lwidpdp_ms", "lwidpdp_online_ms", "ours_audit_ms", "lwidpdp_audit_ms"); // 记录器
        OurScheme.SystemParams sp = OurScheme.setup(pairing, DEF_M, DEF_T, -1); // 系统初始化 Setup
        OurScheme.Agent ag = OurScheme.keygen(sp, "agent-fs", DEF_BLOCK, null); // 密钥生成 KeyGen
        HomAuthCore.PublicKey pk = HomAuthCore.makePublicKey(pairing, ag.Z, ag.u); // 预计算
        LWIDPDP.Params lp = LWIDPDP.setup(pairing); // LW-IDPDP 系统初始化
        LWIDPDP.UserKey lk = LWIDPDP.keygen(lp, "agent-fs"); // LW-IDPDP 的 PIDGen 与 Extract
        int ver = 1; // 版本号
        for (int mb : new int[]{1, 2, 4, 8, 16}) { // 文件大小
            byte[] data = corpus.prefix(mb * MB); // 模拟数据
            OurScheme.Outsourced o = null; LWIDPDP.FilePackage lf = null; // 两个方案的外包包
            for (int r = 0; r < R_HEAVY; r++) { // 重复
                long t0 = System.nanoTime(); o = OurScheme.memAuth(sp, ag, "mem-fs", ver++, data); rec.add(mb, "ours_ms", ms(t0)); // 本系统
                lf = null; System.gc(); // 释放上一轮 LW 标签
                t0 = System.nanoTime(); // LW-IDPDP TagGen 计时开始（离线 + 在线，与原方案口径相同）
                MemoryFile lfile = LWIDPDP.encode(data, sp.sectorBytes); // 编码为 19 字节数据块
                LWIDPDP.Offline off = LWIDPDP.tagGenOffline(lp, "mem-fs", lfile.n); // 离线：W_i 与 ζ_i
                long t1 = System.nanoTime(); // 在线阶段开始
                lf = LWIDPDP.tagGenOnline(lp, lk, "mem-fs", lfile, off); // 在线：s_i
                rec.add(mb, "lwidpdp_online_ms", ms(t1)); rec.add(mb, "lwidpdp_ms", ms(t0)); // 记录在线与总时间
            } // 结束重复
            OurScheme.AuditContext ctx = outsource(sp, ag, "mem-fs", o, pk); // 登记
            for (int r = 0; r < R; r++) { // 审计（c=100，单线程）
                HomAuthCore.Challenge ch = OurScheme.challenge(sp, o.file.n, DEF_C, rnd); // 挑战
                long t0 = System.nanoTime(); if (!OurScheme.proofVerify(sp, ctx, ch, OurScheme.proofGen(sp, pk, o, ch, false))) throw new IllegalStateException(); rec.add(mb, "ours_audit_ms", ms(t0)); // 本系统
                HomAuthCore.Challenge lch = LWIDPDP.challenge(lp, lf.file.n, DEF_C, rnd); // LW 挑战（c 个数据块）
                t0 = System.nanoTime(); if (!LWIDPDP.proofVerify(lp, lk, "mem-fs", lch, LWIDPDP.proofGen(lp, lf, lch))) throw new IllegalStateException(); rec.add(mb, "lwidpdp_audit_ms", ms(t0)); // LW-IDPDP
            } // 结束审计
            System.out.printf(Locale.US, "  3a %dMB ours=%.0f lw=%.0f (online %.0f) ms%n", mb, Stats.mean(rec.samples(mb, "ours_ms")), Stats.mean(rec.samples(mb, "lwidpdp_ms")), Stats.mean(rec.samples(mb, "lwidpdp_online_ms"))); // 进度
            lf = null; System.gc(); // 释放内存
        } // 结束文件大小
        rec.write(dataDir.resolve("exp3"), "exp3a_filesize"); // 写出
    } // 结束 exp3a

    /** Exp. 3(b): audit latency and communication vs challenge size c (4 MB file). 实验 3(b)：挑战块数 c 对审计时延与通信量的影响（4 MB 文件）。 */
    static void exp3b() throws Exception { // 挑战数
        Stats.Recorder rec = new Stats.Recorder("c", "ours_gen_ms", "ours_ver_ms", "lwidpdp_gen_ms", "lwidpdp_ver_ms", // 时延
                "chal_bytes", "ours_proof_bytes", "lwidpdp_proof_bytes"); // 通信
        byte[] data = corpus.prefix(4 * MB); // 4 MB 模拟数据
        OurScheme.SystemParams sp = OurScheme.setup(pairing, DEF_M, DEF_T, -1); // 系统初始化 Setup
        OurScheme.Agent ag = OurScheme.keygen(sp, "agent-c", DEF_BLOCK, null); // 密钥生成 KeyGen
        HomAuthCore.PublicKey pk = HomAuthCore.makePublicKey(pairing, ag.Z, ag.u); // 预计算
        OurScheme.Outsourced o = OurScheme.memAuth(sp, ag, "mem-c", 1, data); // 本系统外包
        OurScheme.AuditContext ctx = outsource(sp, ag, "mem-c", o, pk); // 登记
        LWIDPDP.Params lp = LWIDPDP.setup(pairing); LWIDPDP.UserKey lk = LWIDPDP.keygen(lp, "agent-c"); // LW 密钥（PIDGen 与 Extract）
        LWIDPDP.FilePackage lf = LWIDPDP.tagGen(lp, lk, "mem-c", data, sp.sectorBytes); // LW 外包
        for (int c : new int[]{50, 100, 200, 300, 460}) { // 挑战数
            for (int r = 0; r < R; r++) { // 重复
                HomAuthCore.Challenge ch = OurScheme.challenge(sp, o.file.n, c, rnd); // 本系统方案的挑战
                long t0 = System.nanoTime(); HomAuthCore.MaskedProof pr = OurScheme.proofGen(sp, pk, o, ch, false); rec.add(c, "ours_gen_ms", ms(t0)); // 本系统 ProofGen
                t0 = System.nanoTime(); if (!OurScheme.proofVerify(sp, ctx, ch, pr)) throw new IllegalStateException(); rec.add(c, "ours_ver_ms", ms(t0)); // 本系统 ProofVerify
                HomAuthCore.Challenge lch = LWIDPDP.challenge(lp, lf.file.n, c, rnd); // LW 挑战
                t0 = System.nanoTime(); LWIDPDP.Proof lpr = LWIDPDP.proofGen(lp, lf, lch); rec.add(c, "lwidpdp_gen_ms", ms(t0)); // LW-IDPDP 证明生成
                t0 = System.nanoTime(); if (!LWIDPDP.proofVerify(lp, lk, "mem-c", lch, lpr)) throw new IllegalStateException(); rec.add(c, "lwidpdp_ver_ms", ms(t0)); // LW-IDPDP 证明验证
            } // 结束重复
            rec.add(c, "chal_bytes", OurScheme.challengeBytes(pairing, c)); // 挑战大小（两方案相同）
            rec.add(c, "ours_proof_bytes", OurScheme.proofBytes(pairing, o.file.s)); // 本系统证明
            rec.add(c, "lwidpdp_proof_bytes", LWIDPDP.proofBytes(pairing, c)); // LW 证明
            System.out.printf(Locale.US, "  3b c=%d ours=%.0f+%.0f lw=%.0f+%.0f ms%n", c, Stats.mean(rec.samples(c, "ours_gen_ms")), Stats.mean(rec.samples(c, "ours_ver_ms")), Stats.mean(rec.samples(c, "lwidpdp_gen_ms")), Stats.mean(rec.samples(c, "lwidpdp_ver_ms"))); // 进度
        } // 结束挑战数
        rec.write(dataDir.resolve("exp3"), "exp3b_challenge"); // 写出
    } // 结束 exp3b

    /** Exp. 3(c): server-side storage overhead of authenticators vs block size (from serialized sizes). 实验 3(c)：认证器存储开销随块大小变化（按序列化长度计算）。 */
    static void exp3c() throws Exception { // 存储开销
        List<String> rows = new ArrayList<>(); // 行
        int ls = MemoryFile.sectorBytesFor(pairing.getZr().getOrder()); // 扇区大小
        double lw = 100.0 * (HomAuthCore.zrBytes(pairing) + HomAuthCore.gBytes(pairing)) / ls; // LW：每 19 字节一个 (s_i, W_i)
        for (int kb : new int[]{1, 2, 4, 8, 16, 32}) { // 块大小
            double ours = 100.0 * HomAuthCore.gBytes(pairing) / (kb * KB); // 本系统：每块一个 G 元素
            rows.add(String.format(Locale.US, "%d,%.4f,%.4f", kb, ours, lw)); // 行
        } // 结束
        CsvWriter.write(dataDir.resolve("exp3").resolve("exp3c_storage.csv"), "block_KB,ours_pct,lwidpdp_pct", rows); // 写出
    } // 结束 exp3c

    /**
     * Ablation: cost of random masking in the proposed scheme (masked vs. unmasked ProofGen/ProofVerify on the same file,
     * same authenticators and same challenges).
     * 消融实验：本系统方案中随机掩码的开销（在同一文件、同一认证器与同一挑战上比较有掩码与无掩码的 ProofGen/ProofVerify）。
     */
    static void exp3mask() throws Exception { // 掩码开销
        Stats.Recorder rec = new Stats.Recorder("c", "masked_gen_ms", "masked_ver_ms", "plain_gen_ms", "plain_ver_ms", "masked_proof_bytes", "plain_proof_bytes"); // 记录器
        byte[] data = corpus.prefix(4 * MB); // 4 MB 模拟数据
        OurScheme.SystemParams sp = OurScheme.setup(pairing, DEF_M, DEF_T, -1); // 系统初始化
        OurScheme.Agent ag = OurScheme.keygen(sp, "agent-mask", DEF_BLOCK, null); // 密钥生成
        HomAuthCore.PublicKey pk = HomAuthCore.makePublicKey(pairing, ag.Z, ag.u); // 一次性预计算
        OurScheme.Outsourced o = OurScheme.memAuth(sp, ag, "mem-mask", 1, data); // 记忆认证
        OurScheme.AuditContext ctx = outsource(sp, ag, "mem-mask", o, pk); // 登记并获取元数据
        for (int c : new int[]{50, 100, 200, 300, 460}) { // 挑战块数
            for (int r = 0; r < R; r++) { // 重复
                HomAuthCore.Challenge ch = OurScheme.challenge(sp, o.file.n, c, rnd); // 同一挑战用于两种变体
                long t0 = System.nanoTime(); HomAuthCore.MaskedProof mp = OurScheme.proofGen(sp, pk, o, ch, false); rec.add(c, "masked_gen_ms", ms(t0)); // 有掩码 ProofGen
                t0 = System.nanoTime(); if (!OurScheme.proofVerify(sp, ctx, ch, mp)) throw new IllegalStateException(); rec.add(c, "masked_ver_ms", ms(t0)); // 有掩码 ProofVerify
                t0 = System.nanoTime(); HomAuthCore.PlainProof pp = HomAuthCore.provePlain(pairing, o.file, o.tags, ch, false); rec.add(c, "plain_gen_ms", ms(t0)); // 无掩码 ProofGen
                t0 = System.nanoTime(); if (!HomAuthCore.verifyPlain(pairing, sp.eg, pk, OurScheme.challengeDigests(ctx, ch), ch, pp)) throw new IllegalStateException(); rec.add(c, "plain_ver_ms", ms(t0)); // 无掩码 ProofVerify
            } // 结束重复
            rec.add(c, "masked_proof_bytes", OurScheme.proofBytes(pairing, o.file.s)); // 有掩码证明大小
            rec.add(c, "plain_proof_bytes", OurScheme.proofBytes(pairing, o.file.s) - HomAuthCore.gtBytes(pairing)); // 无掩码证明大小（少一个 R）
            System.out.printf(Locale.US, "  3mask c=%d masked=%.0f+%.0f plain=%.0f+%.0f ms%n", c, Stats.mean(rec.samples(c, "masked_gen_ms")), Stats.mean(rec.samples(c, "masked_ver_ms")), Stats.mean(rec.samples(c, "plain_gen_ms")), Stats.mean(rec.samples(c, "plain_ver_ms"))); // 进度
        } // 结束挑战数
        rec.write(dataDir.resolve("exp3"), "exp3d_masking"); // 写出
    } // 结束 exp3mask

    // ======================= Experiment 4 / 实验 4 =======================

    /** Exp. 4(a): multi-process TLS deployment under emulated heterogeneous WAN latency. 实验 4(a)：多进程 TLS 部署在异构广域网时延下的表现。 */
    static void exp4a() throws Exception { // 网络时延
        Stats.Recorder rec = new Stats.Recorder("L_ms", "dkg_ms", "issue_quorum_ms", "register_quorum_ms", "issue_all_ms", "register_all_ms", "local_ms"); // 记录器
        try (KSCluster c = new KSCluster(codeDir.toFile(), codeDir.resolve("a.properties").toString(), DEF_M, DEF_T, 47200, 3000)) { // 启动 5 个 KS 进程
            c.runDkg(0); c.keygen("warm", DEF_BLOCK, true); c.keygen("warm2", DEF_BLOCK, false); // 预热
            int session = 1; // DKG 会话号
            for (int L : new int[]{0, 25, 50, 75, 100}) { // 最大单向接入时延 L
                double[] l = new double[DEF_M]; for (int i = 0; i < DEF_M; i++) l[i] = L * i / (double) (DEF_M - 1); // ℓ_i 在 [0, L] 均匀分布（跨域异构）
                c.setDelays(l); // 下发时延
                for (int r = 0; r < R_HEAVY; r++) rec.add(L, "dkg_ms", c.runDkg(session++)); // DKG 时延
                for (int r = 0; r < R; r++) { // 智能体密钥生成 AgentKeyGen
                    KSCluster.KeyGenResult q = c.keygen("u" + L + "-" + r, DEF_BLOCK, true); // 门限模式 t-of-m
                    KSCluster.KeyGenResult a = c.keygen("v" + L + "-" + r, DEF_BLOCK, false); // 全员模式 m-of-m
                    if (!q.ok || !a.ok) throw new IllegalStateException("keygen failed"); // 无故障时必须成功
                    rec.add(L, "issue_quorum_ms", q.issueMs); rec.add(L, "register_quorum_ms", q.registerMs); // 门限模式 t-of-m
                    rec.add(L, "issue_all_ms", a.issueMs); rec.add(L, "register_all_ms", a.registerMs); // 全员模式 m-of-m
                    rec.add(L, "local_ms", q.localMs); // 本地计算
                } // 结束
                System.out.printf(Locale.US, "  4a L=%d dkg=%.0f quorum=%.0f+%.0f all=%.0f+%.0f ms%n", L, Stats.mean(rec.samples(L, "dkg_ms")), Stats.mean(rec.samples(L, "issue_quorum_ms")), Stats.mean(rec.samples(L, "register_quorum_ms")), Stats.mean(rec.samples(L, "issue_all_ms")), Stats.mean(rec.samples(L, "register_all_ms"))); // 进度
            } // 结束时延
        } // 结束集群
        rec.write(dataDir.resolve("exp4"), "exp4a_network"); // 写出
    } // 结束 exp4a

    /** Exp. 4(b): KS failures (crash = killed process, omission = unresponsive process). 实验 4(b)：KS 故障（崩溃=进程被杀，遗漏=进程无响应）。 */
    static void exp4b() throws Exception { // 故障
        Stats.Recorder rec = new Stats.Recorder("f", "m5t3_crash_success", "m5t3_crash_ms", "m5t3_omit_success", "m5t3_omit_ms", "m7t4_crash_success", "m7t4_crash_ms", "m5_all_success"); // 记录器
        int trials = 20; // 每个故障数的试验次数
        int port = 47300; // 端口
        for (int[] mt : new int[][]{{5, 3}, {7, 4}}) { // 两种配置
            int m = mt[0], t = mt[1]; String key = "m" + m + "t" + t; // 配置名
            for (int f = 0; f <= m - t + 1; f++) { // 故障节点数
                for (String kind : m == 5 ? new String[]{"crash", "omit"} : new String[]{"crash"}) { // 故障类型
                    try (KSCluster c = new KSCluster(codeDir.toFile(), codeDir.resolve("a.properties").toString(), m, t, port, 1500)) { // 新集群
                        port += 20; // 下一个集群用新端口
                        c.runDkg(0); // 故障前完成 DKG
                        c.setDelays(new double[m]); // 无额外时延
                        for (int i = 0; i < f; i++) { if (kind.equals("crash")) c.crash(m - 1 - i); else c.setMode(m - 1 - i, 1); } // 注入 f 个故障
                        for (int r = 0; r < trials; r++) { // 试验
                            KSCluster.KeyGenResult q = c.keygen("f" + f + "-" + r, DEF_BLOCK, true); // 门限模式 t-of-m
                            rec.add(f, key + "_" + kind + "_success", q.ok ? 100 : 0); // 成功率（%）
                            if (q.ok) rec.add(f, key + "_" + kind + "_ms", q.issueMs + q.registerMs); // 成功时的网络相关时延
                            if (m == 5 && kind.equals("crash")) { KSCluster.KeyGenResult a = c.keygen("g" + f + "-" + r, DEF_BLOCK, false); rec.add(f, "m5_all_success", a.ok ? 100 : 0); } // m-of-m 对照
                        } // 结束试验
                    } // 结束集群
                    System.out.printf(Locale.US, "  4b %s %s f=%d success=%.0f%%%n", key, kind, f, Stats.mean(rec.samples(f, key + "_" + kind + "_success"))); // 进度
                } // 结束故障类型
            } // 结束故障数
        } // 结束配置
        rec.write(dataDir.resolve("exp4"), "exp4b_failures"); // 写出
    } // 结束 exp4b

    /** Multi-agent workload: one provider key hosting K agent archives (simulated 512 KB archives). 多智能体负载：同一服务提供者密钥托管 K 个智能体归档（512 KB 模拟归档）。 */
    static final class Fleet { // 智能体集合
        OurScheme.SystemParams sp; List<OurScheme.Outsourced> files = new ArrayList<>(); List<OurScheme.AuditContext> ctxs = new ArrayList<>(); // 参数、文件与上下文
    } // 结束 Fleet

    static Fleet buildFleet(OurScheme.SystemParams sp, int K, boolean distinctProviders) throws Exception { // K 个智能体
        Fleet fl = new Fleet(); fl.sp = sp; // 新建
        OurScheme.Agent shared = distinctProviders ? null : OurScheme.keygen(sp, "provider-0", DEF_BLOCK, null); // 共享提供者密钥
        HomAuthCore.PublicKey sharedPk = shared == null ? null : HomAuthCore.makePublicKey(pairing, shared.Z, shared.u); // 共享预计算
        for (int i = 0; i < K; i++) { // 逐个智能体
            OurScheme.Agent ag = distinctProviders ? OurScheme.keygen(sp, "provider-" + (i + 1), DEF_BLOCK, null) : shared; // 各自或共享的密钥
            HomAuthCore.PublicKey pk = distinctProviders ? HomAuthCore.makePublicKey(pairing, ag.Z, ag.u) : sharedPk; // 预计算
            String name = "agent-" + i + "-memory"; // 该智能体的记忆文件名
            OurScheme.Outsourced o = OurScheme.memAuth(sp, ag, name, 1, corpus.agent(i)); // 模拟归档 MemAuth
            fl.files.add(o); fl.ctxs.add(outsource(sp, ag, name, o, pk)); // 登记并获取
        } // 结束
        return fl; // 返回
    } // 结束 buildFleet

    /** Exp. 4(c): concurrent audits of W workers over 64 agents; throughput and latency percentiles. 实验 4(c)：W 个并发工作线程审计 64 个智能体的吞吐与时延分布。 */
    static void exp4c() throws Exception { // 并发
        Stats.Recorder rec = new Stats.Recorder("workers", "throughput_aps", "lat_mean_ms", "lat_p50_ms", "lat_p95_ms", "lat_p99_ms"); // 记录器
        OurScheme.SystemParams sp = OurScheme.setup(pairing, DEF_M, DEF_T, -1); // 系统初始化 Setup
        Fleet fl = buildFleet(sp, 64, false); // 64 个模拟智能体
        int audits = 120; // 每轮审计次数
        for (int W : new int[]{1, 2, 4, 6, 8, 12, 16, 24}) { // 并发工作线程数
            List<Double> lats = new ArrayList<>(); // 全部时延样本
            for (int rep = 0; rep < 3; rep++) { // 3 轮
                ExecutorService es = Executors.newFixedThreadPool(W); // W 个工作线程
                List<Future<Double>> fs = new ArrayList<>(); // 任务
                long t0 = System.nanoTime(); // 开始
                for (int a = 0; a < audits; a++) { // 提交审计任务
                    final int ai = a % 64; // 轮流审计各智能体
                    final long seed = SEED + 1000L * rep + a; // 每个任务独立的下标抽样种子
                    fs.add(es.submit(() -> { // 一次完整审计：挑战 -> 云端证明 -> TPA 验证
                        long s = System.nanoTime(); // 单次开始
                        OurScheme.Outsourced o = fl.files.get(ai); OurScheme.AuditContext ctx = fl.ctxs.get(ai); // 取文件
                        HomAuthCore.Challenge ch = HomAuthCore.challenge(pairing, o.file.n, DEF_C, new Random(seed)); // 挑战
                        if (!OurScheme.proofVerify(sp, ctx, ch, OurScheme.proofGen(sp, ctx.pk, o, ch, false))) throw new IllegalStateException(); // 审计
                        return ms(s); // 单次时延
                    })); // 结束任务
                } // 结束提交
                for (Future<Double> f : fs) lats.add(f.get()); // 收集时延
                double wall = ms(t0) / 1000.0; // 墙钟时间（秒）
                es.shutdown(); // 关闭
                rec.add(W, "throughput_aps", audits / wall); // 吞吐（次/秒）
            } // 结束轮次
            double[] l = lats.stream().mapToDouble(Double::doubleValue).toArray(); // 转数组
            rec.add(W, "lat_mean_ms", Stats.mean(l)); rec.add(W, "lat_p50_ms", Stats.percentile(l, 50)); // 均值与中位数
            rec.add(W, "lat_p95_ms", Stats.percentile(l, 95)); rec.add(W, "lat_p99_ms", Stats.percentile(l, 99)); // 尾时延
            System.out.printf(Locale.US, "  4c W=%d throughput=%.2f/s p50=%.0f p95=%.0f ms%n", W, Stats.mean(rec.samples(W, "throughput_aps")), Stats.percentile(l, 50), Stats.percentile(l, 95)); // 进度
        } // 结束并发数
        rec.write(dataDir.resolve("exp4"), "exp4c_concurrency"); // 写出
    } // 结束 exp4c

    /** Exp. 4(d): batch verification of K agents (shared provider key vs distinct providers) vs individual verification. 实验 4(d)：K 个智能体的批量验证与逐个验证对比。 */
    static void exp4d() throws Exception { // 批量审计
        Stats.Recorder rec = new Stats.Recorder("K", "individual_ms", "batch_shared_ms", "individual_distinct_ms", "batch_distinct_ms"); // 记录器
        OurScheme.SystemParams sp = OurScheme.setup(pairing, DEF_M, DEF_T, -1); // 系统初始化 Setup
        Fleet shared = buildFleet(sp, 64, false); // 同一提供者的 64 个智能体
        Fleet distinct = buildFleet(sp, 64, true); // 64 个不同提供者
        for (int K : new int[]{1, 2, 4, 8, 16, 32, 64}) { // 批量规模
            for (int r = 0; r < R_HEAVY; r++) { // 重复
                for (Fleet fl : new Fleet[]{shared, distinct}) { // 两种场景
                    String tag = fl == shared ? "" : "_distinct"; // 列名后缀
                    List<HomAuthCore.Challenge> chs = new ArrayList<>(); List<HomAuthCore.MaskedProof> prs = new ArrayList<>(); // 挑战与证明
                    for (int i = 0; i < K; i++) { // 云端为 K 个智能体生成证明
                        HomAuthCore.Challenge ch = OurScheme.challenge(sp, fl.files.get(i).file.n, DEF_C, rnd); // 挑战
                        chs.add(ch); prs.add(OurScheme.proofGen(sp, fl.ctxs.get(i).pk, fl.files.get(i), ch, false)); // 证明
                    } // 结束
                    long t0 = System.nanoTime(); // 逐个验证计时
                    for (int i = 0; i < K; i++) if (!OurScheme.proofVerify(sp, fl.ctxs.get(i), chs.get(i), prs.get(i))) throw new IllegalStateException(); // 逐个验证
                    rec.add(K, "individual" + tag + "_ms", ms(t0)); // 记录
                    t0 = System.nanoTime(); // 批量验证计时
                    if (!OurScheme.batchVerify(sp, fl.ctxs.subList(0, K), chs, prs)) throw new IllegalStateException("batch fail"); // 批量验证
                    rec.add(K, fl == shared ? "batch_shared_ms" : "batch_distinct_ms", ms(t0)); // 记录
                } // 结束场景
            } // 结束重复
            System.out.printf(Locale.US, "  4d K=%d indiv=%.0f batch=%.0f | distinct indiv=%.0f batch=%.0f ms%n", K, Stats.mean(rec.samples(K, "individual_ms")), Stats.mean(rec.samples(K, "batch_shared_ms")), Stats.mean(rec.samples(K, "individual_distinct_ms")), Stats.mean(rec.samples(K, "batch_distinct_ms"))); // 进度
        } // 结束批量规模
        rec.write(dataDir.resolve("exp4"), "exp4d_batch"); // 写出
    } // 结束 exp4d
} // 结束 RunExperiments
