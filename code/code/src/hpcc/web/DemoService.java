package hpcc.web; // Web 后端所在包

import hpcc.scheme.HomAuthCore; // 同态认证引擎
import hpcc.scheme.KeyServer; // KS 节点逻辑
import hpcc.scheme.MemoryFile; // 记忆文件编码
import hpcc.scheme.OurScheme; // 本系统方案
import hpcc.util.CryptoUtil; // 哈希工具
import it.unisa.dia.gas.jpbc.Element; // 群元素
import it.unisa.dia.gas.jpbc.Pairing; // 双线性配对

import java.math.BigInteger; // 大整数
import java.nio.charset.StandardCharsets; // UTF-8 编码
import java.security.MessageDigest; // SHA-256 摘要
import java.util.ArrayList; // 动态列表
import java.util.Arrays; // 数组工具
import java.util.Collections; // 集合工具
import java.util.HashSet; // 哈希集合
import java.util.LinkedHashMap; // 有序映射
import java.util.List; // 列表接口
import java.util.Map; // 映射接口
import java.util.Random; // 随机源
import java.util.UUID; // 任务编号
import java.util.concurrent.ConcurrentHashMap; // 并发映射
import java.util.concurrent.ExecutorService; // 线程池
import java.util.concurrent.Executors; // 线程池工厂
import java.util.function.Consumer; // 日志回调

/**
 * Live demonstration service: runs small-scale REAL cryptographic tasks (outsourcing, auditing,
 * DKG, attack experiments) on background threads and exposes them as pollable tasks.
 * 实时演示服务：在后台线程上运行小规模【真实】密码学任务（数据外包、审计、DKG、攻击实验），
 * 以可轮询的任务对象暴露给前端。所有测量与结论均为真实运行结果。
 */
public final class DemoService { // 演示服务
    private final Pairing pairing; // 双线性配对（启动时加载）
    private final Random rnd = new Random(20260927L); // 固定种子随机源（数据生成与挑战下标）
    private final ExecutorService exec = Executors.newFixedThreadPool(3); // 任务线程池
    private final Map<String, Task> tasks = new ConcurrentHashMap<>(); // 任务表
    private final Map<String, FileEntry> files = new LinkedHashMap<>(); // 外包文件登记表（保持插入顺序）
    private final List<Map<String, Object>> history = Collections.synchronizedList(new ArrayList<>()); // 审计历史
    private volatile Consumer<String> globalLog = s -> { }; // 全局日志回调（由 WebServer 注入）
    private final long bornMs = System.currentTimeMillis(); // 服务启动时刻

    /* 共享系统状态（懒初始化） */
    private volatile OurScheme.SystemParams sp; // 系统参数（m=5, t=3）
    private final Map<Integer, OurScheme.Agent> owners = new ConcurrentHashMap<>(); // 演示所有者（按块大小各一个，扇区密钥 U 与登记绑定，不可复用改块大小）
    private volatile OurScheme.KeyGenStats ownerKgs; // 首次密钥生成统计（展示用）
    private volatile AttackCtx atk; // 攻击实验上下文
    private int auditsRun, auditsPassed; // 审计计数

    /** One outsourced file entry. 一个已外包文件条目。 */
    static final class FileEntry { // 文件条目
        String name; int ver; int sizeKB; int blockKB; int n; int s; // 基本元数据
        byte[] data; OurScheme.Outsourced o; OurScheme.Agent ag; // 数据、外包包与所属所有者
        double tagMs; long createdMs; int registered; // 标签耗时、创建时刻、登记成功节点数
        String[] baseDigest; // 打标时的块级 SHA-256 基线（完整性诊断用）
        int tamperBlocks; // 已被修改但未重新打标的块数（0 表示与基线一致）
        long modifiedMs; String lastMode; // 最近一次内容修改的时刻与模式（tamper/retag/bintamper）
        String kind = "text"; // text=模拟记忆文本；packed=上传打包归档（MEMPACK 容器）
        List<Object> manifest; // 打包归档的内部文件清单（index/name/size/sha256）
    } // 结束 FileEntry

    /** Pollable background task. 可轮询的后台任务。 */
    public static final class Task { // 任务对象
        final String id = UUID.randomUUID().toString().substring(0, 8); // 短编号
        final String kind; // 类型：outsource/audit/dkg/attack
        final long createdMs = System.currentTimeMillis(); // 创建时刻
        volatile String status = "queued"; // queued/running/done/error
        volatile String step = ""; // 当前步骤名
        volatile double progress; // 进度 0–1
        final List<Map<String, Object>> steps = Collections.synchronizedList(new ArrayList<>()); // 步骤列表
        final List<String> log = Collections.synchronizedList(new ArrayList<>()); // 任务日志
        volatile Map<String, Object> result; // 结果
        volatile String error; // 错误信息
        volatile long finishedMs; // 完成时刻
        int planned = 1; // 计划步骤数（进度分母）

        Task(String kind) { this.kind = kind; } // 构造
    } // 结束 Task

    /** Body of one timed step. 一个计时步骤的执行体。 */
    interface StepBody { void run() throws Exception; } // 步骤接口

    public DemoService(Pairing pairing) { this.pairing = pairing; } // 构造：保存配对

    public void setGlobalLog(Consumer<String> sink) { this.globalLog = (sink == null) ? s -> { } : sink; } // 注入全局日志

    /* ==================== 任务入口 ==================== */

    /** Start a task of the given kind; returns the task id. 启动任务并返回编号。 */
    public String start(String kind, Map<String, Object> params) { // 输入类型与参数
        Task t = new Task(kind); // 新建任务
        tasks.put(t.id, t); // 登记
        final Map<String, Object> p = (params == null) ? Json.obj() : params; // 参数缺省
        switch (kind) { // 按类型分发
            case "outsource": t.planned = 4; exec.submit(() -> guard(t, () -> runOutsource(t, p))); break; // 数据外包
            case "audit": t.planned = 6; exec.submit(() -> guard(t, () -> runAudit(t, p))); break; // 审计任务
            case "dkg": t.planned = 2; exec.submit(() -> guard(t, () -> runDkg(t, p))); break; // DKG 演示
            case "attack": t.planned = 3; exec.submit(() -> guard(t, () -> runAttack(t, p))); break; // 攻击实验
            case "modify": t.planned = 3; exec.submit(() -> guard(t, () -> runModify(t, p))); break; // 记忆内容修改
            case "package": t.planned = 3; exec.submit(() -> guard(t, () -> runPackage(t, p))); break; // 上传文件打包外包
            default: t.status = "error"; t.error = "unknown kind: " + kind; t.finishedMs = System.currentTimeMillis(); // 未知类型
        } // 结束分发
        globalLog.accept("[demo] 任务 " + t.id + "（" + kind + "）已提交"); // 记录
        return t.id; // 返回编号
    } // 结束 start

    /** Run a task body with unified error handling. 统一异常保护地运行任务体。 */
    private void guard(Task t, StepBody body) { // 输入任务与执行体
        t.status = "running"; // 进入运行态
        try { // 执行
            body.run(); // 任务体
            t.status = "done"; // 成功
            t.progress = 1; // 满进度
        } catch (Throwable e) { // 任何异常
            t.status = "error"; // 错误态
            t.error = String.valueOf(e.getMessage() != null ? e.getMessage() : e); // 记录信息
            t.log.add("[error] " + t.error); // 任务日志
        } // 结束异常处理
        t.finishedMs = System.currentTimeMillis(); // 完成时刻
        globalLog.accept("[demo] 任务 " + t.id + " 结束：" + t.status); // 全局日志
    } // 结束 guard

    /** Record one timed step. 记录一个计时步骤。 */
    private void step(Task t, String name, String desc, StepBody body) throws Exception { // 输入任务、名称、说明、执行体
        Map<String, Object> s = Json.obj(); // 步骤对象
        s.put("name", name); s.put("desc", desc); s.put("status", "running"); // 初始字段
        t.steps.add(s); // 加入列表
        t.step = name; // 当前步骤
        long t0 = System.nanoTime(); // 计时开始
        try { // 执行
            body.run(); // 步骤体
            s.put("status", "done"); // 完成
        } catch (Exception e) { // 失败
            s.put("status", "error"); // 标记
            throw e; // 上抛
        } finally { // 收尾
            double ms = (System.nanoTime() - t0) / 1e6; // 耗时
            s.put("ms", ms); // 写入
            t.log.add(String.format("[step] %s：%.1f ms", name, ms)); // 任务日志
        } // 结束收尾
        t.progress = Math.min(0.99, t.steps.size() / (double) t.planned); // 更新进度
    } // 结束 step

    /* ==================== 系统初始化 ==================== */

    /** Lazily build the shared threshold system (m=5, t=3) and the demo owner key. 懒初始化共享门限系统与演示所有者密钥。 */
    private synchronized void ensureSystem(Task t) throws Exception { // 输入任务（用于记步骤）
        if (sp != null) return; // 已初始化
        step(t, "MemSetup", "Feldman VSS 分布式密钥生成（m=5, t=3），产出系统公钥 D 与份额公钥 P_i", () -> { // DKG
            OurScheme.SystemParams s2 = OurScheme.setup(pairing, 5, 3, -1); // 真实 DKG
            synchronized (DemoService.this) { this.sp = s2; } // 发布
        }); // 结束步骤
        step(t, "AgentKeyGen", "为演示所有者 demo-owner-4k 执行门限密钥签发（含 PoP 注册）", () -> { // 密钥生成
            OurScheme.KeyGenStats st = new OurScheme.KeyGenStats(); // 统计
            OurScheme.Agent ag = OurScheme.keygen(sp, "demo-owner-4k", 4096, st); // 真实密钥生成
            if (ag == null) throw new IllegalStateException("AgentKeyGen 失败"); // 异常保护
            owners.put(4096, ag); // 发布
            synchronized (DemoService.this) { if (ownerKgs == null) ownerKgs = st; } // 首次统计
        }); // 结束步骤
        t.log.add("[system] 门限系统就绪：q=" + sp.q.bitLength() + " bit，扇区 " + sp.sectorBytes + " B，DKG 每节点发起 " + String.format("%.1f", sp.setupDealMsPerNode) + " ms / 验证 " + String.format("%.1f", sp.setupVerifyMsPerNode) + " ms"); // 日志
    } // 结束 ensureSystem

    /** Get (or lazily create) the demo owner bound to a block size. 获取（或懒创建）绑定指定块大小的演示所有者。 */
    private OurScheme.Agent ownerFor(int blockBytes) { // 输入块大小
        return owners.computeIfAbsent(blockBytes, bb -> { // 按键缓存
            OurScheme.KeyGenStats st = new OurScheme.KeyGenStats(); // 统计
            OurScheme.Agent ag = OurScheme.keygen(sp, "demo-owner-" + (bb / 1024) + "k", bb, st); // 真实密钥生成
            if (ag == null) throw new IllegalStateException("AgentKeyGen 失败（块大小 " + bb + "）"); // 异常保护
            synchronized (DemoService.this) { if (ownerKgs == null) ownerKgs = st; } // 首次统计
            globalLog.accept("[demo] 新所有者 demo-owner-" + (bb / 1024) + "k 密钥签发完成"); // 日志
            return ag; // 返回
        }); // 结束 computeIfAbsent
    } // 结束 ownerFor

    /** Memory record type pool for demo content. 记忆记录类型池（演示内容生成用）。 */
    private static final String[] MEM_TYPES = {"会话记忆", "用户偏好", "任务日志", "知识摘要", "日程安排", "工具调用", "情感标注", "长期事实"}; // 类型池

    /** Memory record sentence pool for demo content. 记忆记录文本池（演示内容生成用）。 */
    private static final String[] MEM_LINES = { // 文本池
            "用户喜欢在早晨处理复杂任务，重要提醒需优先推送。", // 01
            "上次会话确认：项目代号 HPCC，完整性审计周期为每周一次。", // 02
            "用户要求所有删除类操作在执行前必须获得二次确认。", // 03
            "摘要：门限签名可将多个份额的验证聚合为一次配对计算。", // 04
            "日程：下周一上午 10 点提交云存储完整性审计季度报告。", // 05
            "工具调用记录：检索向量库接口共 3 次，平均时延 42 毫秒。", // 06
            "用户提到重要日期：每年 9 月 15 日为年度数据合规审查日。", // 07
            "知识卡片：单射扇区编码将 19 字节数据嵌入 Z_q 标量域。", // 08
            "对话要点：审计方隐私顾虑通过随机掩码证明方案解决。", // 09
            "长期事实：用户团队采用 m=5、t=3 的门限密钥集群配置。", // 10
            "任务状态：记忆归档已完成外包，标签登记 5/5 节点确认。", // 11
            "用户偏好：回复语言为中文，专业术语可保留英文原文。", // 12
            "检索摘要：挑战块数 c=460 时篡改检出率超过 99%。", // 13
            "情感标注：用户对上次审计报告的可视化呈现表示满意。", // 14
            "工具调用记录：批量验证接口一次处理 64 份归档耗时 10.7 秒。", // 15
            "会话记忆：讨论了第三方审计者 TPA 与云服务商不合谋的部署假设。", // 16
            "知识卡片：认证器 T_j 绑定五元组 ⟨ID, A, name, ver, j⟩。", // 17
            "日程安排：密钥集群轮换演练定于每季度第一个周末进行。", // 18
            "用户要求记忆文件保留版本历史，支持回滚审计与取证。", // 19
            "摘要：掩码证明 μ_k = r_k + γμ'_k 使审计方恢复成功率恒为 0。", // 20
            "长期事实：本方案存储开销 3.1%，较 LW-IDPDP 低约 250 倍。", // 21
            "任务日志：完成一次跨文件拼接攻击演练，验证系统全部拒绝。", // 22
            "对话要点：数据所有者私钥 b 混入用户秘密 a，KS 无法单独伪造。", // 23
            "用户偏好：审计报告需附通信量对比与各步耗时分布图。", // 24
    }; // 结束文本池

    /** Generate deterministic agent-memory TEXT content (UTF-8, exactly sizeKB*1024 bytes). 生成确定性智能体记忆文本（UTF-8，恰好 sizeKB*1024 字节）。 */
    private byte[] genData(String name, int ver, int sizeKB) { // 输入名称、版本、大小
        Random r = new Random((long) name.hashCode() * 1_000_003L + ver); // 固定种子（可复现）
        int size = sizeKB * 1024; // 目标字节数
        StringBuilder sb = new StringBuilder(size + 128); // 文本缓冲
        int used = 0, seq = 1; // 已用字节与记录序号
        while (used < size) { // 逐行生成
            String line = String.format("[%04d-%02d-%02d %02d:%02d:%02d] #M-%05d %s | %s", // 一行记忆记录
                    2025 + r.nextInt(2), 1 + r.nextInt(12), 1 + r.nextInt(28), // 日期
                    r.nextInt(24), r.nextInt(60), r.nextInt(60), seq, // 时间与序号
                    MEM_TYPES[r.nextInt(MEM_TYPES.length)], MEM_LINES[r.nextInt(MEM_LINES.length)]) + "\n"; // 类型与内容
            int lb = line.getBytes(StandardCharsets.UTF_8).length; // 行字节数
            if (used + lb > size) break; // 放不进整行即停止（避免截断多字节字符）
            sb.append(line); used += lb; seq++; // 追加
        } // 结束生成
        while (used < size) { sb.append(' '); used++; } // 空格填充至精确大小
        return sb.toString().getBytes(StandardCharsets.UTF_8); // 恰好 size 字节
    } // 结束 genData

    /* ==================== 数据外包 ==================== */

    /** Outsource a simulated file: generate -> MemAuth -> register at KS cluster. 外包一个模拟文件：生成 → 打标签 → KS 登记。 */
    private void runOutsource(Task t, Map<String, Object> p) throws Exception { // 输入任务与参数
        String name = Json.getStr(p, "name", "demo-mem.mem"); // 文件名
        int sizeKB = Math.max(16, Math.min(4096, Json.getInt(p, "sizeKB", 256))); // 大小（16KB–4MB）
        int blockKB = Math.max(1, Math.min(32, Json.getInt(p, "blockKB", 4))); // 块大小（1–32KB）
        ensureSystem(t); // 确保系统就绪
        FileEntry old; synchronized (files) { old = files.get(name); } // 同名旧版本
        int ver = (old == null) ? 1 : old.ver + 1; // 版本号递增（抗回滚登记要求）
        step(t, "生成模拟数据", "生成智能体记忆文本（UTF-8，固定种子可复现），大小 " + sizeKB + " KB，可在「篡改与审计取证」页编辑", () -> t.log.add("[data] " + name + " v" + ver + "，" + sizeKB + " KB")); // 数据生成
        FileEntry e = new FileEntry(); // 新条目
        e.name = name; e.ver = ver; e.sizeKB = sizeKB; e.blockKB = blockKB; // 元数据
        e.data = genData(name, ver, sizeKB); // 生成字节
        step(t, "MemAuth 标签生成", "每 " + blockKB + " KB 一块、每块 19 字节扇区，逐块计算同态认证器 T_j 并 BLS 签名文件标签", () -> { // 打标签
            e.ag = ownerFor(blockKB * 1024); // 取（或创建）绑定该块大小的所有者
            long t0 = System.nanoTime(); // 计时
            e.o = OurScheme.memAuth(sp, e.ag, name, ver, e.data); // 真实标签生成
            e.tagMs = (System.nanoTime() - t0) / 1e6; // 记录耗时
            e.n = e.o.file.n; e.s = e.o.file.s; // 块数与扇区数
        }); // 结束步骤
        step(t, "KS 集群登记", "已签名文件标签在 m=5 个 KS 节点登记（版本号必须严格递增）", () -> { // 登记
            e.registered = OurScheme.registerFile(sp, e.o.tag); // 真实登记
            if (e.registered < sp.t) throw new IllegalStateException("登记节点数不足门限"); // 异常
        }); // 结束步骤
        e.createdMs = System.currentTimeMillis(); // 创建时刻
        e.baseDigest = blockDigests(e.data, blockKB * 1024); // 块级摘要基线（完整性诊断用）
        e.tamperBlocks = 0; // 初始无篡改
        synchronized (files) { files.put(name, e); } // 更新登记表
        Map<String, Object> r = Json.obj(); // 结果
        r.put("name", name); r.put("ver", ver); r.put("sizeKB", sizeKB); r.put("blockKB", blockKB); // 元数据
        r.put("n", e.n); r.put("s", e.s); r.put("sectorBytes", sp.sectorBytes); // 编码参数
        r.put("tagMs", e.tagMs); r.put("registered", e.registered + "/" + sp.m); // 耗时与登记
        r.put("storageBytes", OurScheme.storageBytes(pairing, e.n)); // 认证器存储
        r.put("overheadPct", 100.0 * OurScheme.storageBytes(pairing, e.n) / e.data.length); // 存储开销百分比
        r.put("tagSig", Json.hex(e.o.tag.sig.toBytes(), 12)); // 标签签名（截断展示）
        r.put("tamperBlocks", e.tamperBlocks); // 篡改块数（新外包为 0）
        t.result = r; // 发布结果
        globalLog.accept("[demo] 文件 " + name + " v" + ver + " 外包完成：" + e.n + " 块，标签耗时 " + String.format("%.0f", e.tagMs) + " ms"); // 日志
    } // 结束 runOutsource

    /* ==================== 审计任务 ==================== */

    /** Run one real audit: TPA fetch -> challenge -> ProofGen -> ProofVerify. 运行一次真实审计。 */
    private void runAudit(Task t, Map<String, Object> p) throws Exception { // 输入任务与参数
        ensureSystem(t); // 确保系统就绪
        String name = Json.getStr(p, "name", null); // 目标文件
        if (name == null) synchronized (files) { // 未指定则任选
            if (files.isEmpty()) name = "demo-mem.mem"; // 尚无文件 → 用默认名
            else name = files.keySet().iterator().next(); // 取第一个
        } // 结束选择
        FileEntry e; synchronized (files) { e = files.get(name); } // 查条目
        final String fname = name; // 固化
        if (e == null) { // 文件不存在 → 先自动外包默认文件
            t.log.add("[audit] 文件 " + fname + " 未外包，自动执行默认外包（256 KB）"); // 日志
            Map<String, Object> op = Json.obj(); // 外包参数
            op.put("name", fname); op.put("sizeKB", 256); op.put("blockKB", 4); // 默认值
            runOutsource(t, op); // 递归外包（步骤合并计入本任务）
            synchronized (files) { e = files.get(fname); } // 重新查
            if (e == null) throw new IllegalStateException("自动外包失败"); // 异常
        } // 结束自动外包
        final FileEntry fe = e; // 固化条目
        int c = Math.max(1, Math.min(fe.n, Json.getInt(p, "c", Math.min(100, fe.n)))); // 挑战块数（不超过 n）
        boolean masked = Json.getBool(p, "masked", true); // 是否掩码
        final OurScheme.AuditContext[] ctx = new OurScheme.AuditContext[1]; // 审计上下文
        step(t, "TPA 获取元数据", "向全部 KS 查询用户记录与最新文件标签，≥t 个节点一致才接受", () -> { // 元数据获取
            ctx[0] = OurScheme.tpaFetch(sp, fe.ag.id, fname, fe.ag.u, null); // 真实门限获取
            if (ctx[0] == null) throw new IllegalStateException("无法获得门限一致的元数据"); // 异常
        }); // 结束步骤
        final HomAuthCore.Challenge[] ch = new HomAuthCore.Challenge[1]; // 挑战
        step(t, "生成挑战", "从 n=" + fe.n + " 块中无放回抽取 c=" + c + " 个下标并生成随机系数 v_j", () -> { // 挑战生成
            ch[0] = OurScheme.challenge(sp, fe.n, c, rnd); // 真实挑战
            t.log.add("[challenge] 抽样块下标（前 8 个）：" + Arrays.toString(Arrays.copyOf(ch[0].idx, Math.min(8, ch[0].idx.length)))); // 展示样例
        }); // 结束步骤
        final Object[] pr = new Object[1]; // 证明（MaskedProof 或 PlainProof）
        step(t, "ProofGen 云端证明", masked ? "计算线性组合 μ_k、聚合认证器 T，并加随机掩码（防审计方恢复数据）" : "计算线性组合 μ'_k 与聚合认证器 T（无掩码对照）", () -> { // 证明生成
            pr[0] = masked ? OurScheme.proofGen(sp, ctx[0].pk, fe.o, ch[0], false) // 掩码证明
                           : HomAuthCore.provePlain(pairing, fe.o.file, fe.o.tags, ch[0], false); // 无掩码证明
        }); // 结束步骤
        final boolean[] pass = new boolean[1]; // 验证结论
        step(t, "ProofVerify 验证", masked ? "验证 R·e(T,g)^γ == e(C_H,Z)^γ·Π Y_k^{μ_k}" : "验证 e(T,g) == e(C_H,Z)·Π Y_k^{μ'_k}", () -> { // 证明验证
            pass[0] = masked ? OurScheme.proofVerify(sp, ctx[0], ch[0], (HomAuthCore.MaskedProof) pr[0]) // 掩码验证
                             : HomAuthCore.verifyPlain(pairing, sp.eg, ctx[0].pk, OurScheme.challengeDigests(ctx[0], ch[0]), ch[0], (HomAuthCore.PlainProof) pr[0]); // 无掩码验证
        }); // 结束步骤
        final HashSet<Integer> chSet = new HashSet<>(); // 被挑战块集合
        for (int idx : ch[0].idx) chSet.add(idx); // 装入
        final List<Object> mmChallenged = new ArrayList<>(); // 命中的被挑战块
        final List<Object> mmDetail = new ArrayList<>(); // 命中明细（基线 vs 实际摘要）
        final int[] mmTotal = {0}; // 全文件与基线不一致的块数
        step(t, "完整性诊断", "块级 SHA-256 基线比对：在被挑战块与全部数据块中定位与打标基线不一致的块", () -> { // 诊断
            String[] cur = blockDigests(fe.data, fe.blockKB * 1024); // 当前数据摘要
            int lim = Math.min(cur.length, fe.baseDigest == null ? 0 : fe.baseDigest.length); // 比对范围
            for (int i = 0; i < lim; i++) { // 逐块
                if (cur[i].equals(fe.baseDigest[i])) continue; // 一致 → 跳过
                mmTotal[0]++; // 不一致计数
                if (chSet.contains(i)) { // 被挑战命中
                    mmChallenged.add(i); // 记录块号
                    if (mmDetail.size() < 8) mmDetail.add(Json.obj("block", i, "expected", fe.baseDigest[i], "actual", cur[i])); // 摘要对照
                } // 结束命中
            } // 结束逐块
            t.log.add("[diagnosis] 与基线不一致块 " + mmTotal[0] + "/" + fe.n + "，其中被挑战命中 " + mmChallenged.size() + " 块"); // 日志
        }); // 结束步骤
        int proofBytes = OurScheme.proofBytes(pairing, fe.s) + (masked ? 0 : -HomAuthCore.gtBytes(pairing)); // 证明字节数（无掩码少一个 G_T 元素）
        int chalBytes = OurScheme.challengeBytes(pairing, c); // 挑战字节数
        double savedPct = 100.0 * (1.0 - (double) (proofBytes + chalBytes) / fe.data.length); // 相对全量下载的通信节省
        Map<String, Object> r = Json.obj(); // 结果
        r.put("name", fname); r.put("ver", fe.ver); r.put("c", c); r.put("n", fe.n); r.put("masked", masked); // 参数
        r.put("pass", pass[0]); // 结论
        r.put("challengeBytes", chalBytes); r.put("proofBytes", proofBytes); // 通信量
        r.put("fileBytes", fe.data.length); r.put("savedPct", savedPct); // 节省
        List<Object> ms = new ArrayList<>(); // 各步耗时
        synchronized (t.steps) { for (Map<String, Object> s : t.steps) ms.add(Json.obj("name", s.get("name"), "ms", s.get("ms"))); } // 收集
        r.put("timings", ms); // 写入结果
        Map<String, Object> dg = Json.obj(); // 完整性诊断对象
        dg.put("mismatchTotal", mmTotal[0]); dg.put("n", fe.n); // 全文件不一致块数
        dg.put("mismatchChallengedCount", mmChallenged.size()); dg.put("mismatchChallenged", mmChallenged); // 被挑战命中
        dg.put("detail", mmDetail); // 摘要对照明细
        dg.put("tamperBlocks", fe.tamperBlocks); dg.put("lastMode", fe.lastMode); dg.put("modifiedMs", fe.modifiedMs); // 修改状态
        r.put("diagnosis", dg); // 写入结果
        r.put("ts", System.currentTimeMillis()); // 时刻
        t.result = r; // 发布
        synchronized (this) { auditsRun++; if (pass[0]) auditsPassed++; } // 计数
        Map<String, Object> h = Json.obj(); // 历史条目
        h.put("ts", r.get("ts")); h.put("name", fname); h.put("ver", fe.ver); h.put("c", c); // 字段
        h.put("pass", pass[0]); h.put("proofBytes", proofBytes); // 字段
        for (Map<String, Object> s : t.steps) if ("ProofGen 云端证明".equals(s.get("name"))) h.put("genMs", s.get("ms")); // 证明耗时
        for (Map<String, Object> s : t.steps) if ("ProofVerify 验证".equals(s.get("name"))) h.put("verMs", s.get("ms")); // 验证耗时
        history.add(0, h); // 头插
        if (history.size() > 50) history.remove(history.size() - 1); // 限长
        globalLog.accept("[demo] 审计 " + fname + " v" + fe.ver + "（c=" + c + "）：" + (pass[0] ? "通过 ✔" : "拒绝 ✘") + "，证明 " + proofBytes + " B，通信节省 " + String.format("%.2f", savedPct) + "%"); // 日志
    } // 结束 runAudit

    /* ==================== 记忆内容修改与取证 ==================== */

    /** Block-level SHA-256 digest baseline (for integrity diagnosis). 块级 SHA-256 摘要基线（完整性诊断用）。 */
    private static String[] blockDigests(byte[] data, int blockBytes) { // 输入数据与块大小
        int n = (data.length + blockBytes - 1) / blockBytes; // 块数
        String[] out = new String[n]; // 输出
        try { // 摘要计算
            MessageDigest md = MessageDigest.getInstance("SHA-256"); // 算法实例
            for (int j = 0; j < n; j++) { // 逐块
                int off = j * blockBytes, len = Math.min(blockBytes, data.length - off); // 块范围
                md.reset(); md.update(data, off, len); out[j] = Json.hex(md.digest(), 10); // 摘要（截断展示）
            } // 结束逐块
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); } // 异常保护
        return out; // 返回
    } // 结束 blockDigests

    /** Current memory text content of one outsourced file (for the editor page). 一个外包文件的当前记忆文本内容（编辑页用）。 */
    public Map<String, Object> contentJson(String name) { // 输入文件名（空则取第一个）
        FileEntry e; // 条目
        synchronized (files) { // 查询
            String key = (name == null || name.isEmpty()) ? (files.isEmpty() ? null : files.keySet().iterator().next()) : name; // 目标名
            e = (key == null) ? null : files.get(key); // 查条目
        } // 结束查询
        if (e == null) throw new IllegalStateException("尚无托管文件，请先在「数据外包管理」页执行外包"); // 不存在
        Map<String, Object> r = Json.obj(); // 输出
        r.put("name", e.name); r.put("ver", e.ver); r.put("sizeKB", e.sizeKB); r.put("blockKB", e.blockKB); // 元数据
        r.put("n", e.n); r.put("s", e.s); r.put("sizeBytes", e.data.length); // 编码参数
        r.put("sectorBytes", sp == null ? 19 : sp.sectorBytes); // 扇区大小
        boolean packed = "packed".equals(e.kind); // 是否打包归档
        r.put("kind", e.kind); r.put("packed", packed); // 类型
        if (packed) r.put("manifest", e.manifest); // 打包清单
        else r.put("content", new String(e.data, StandardCharsets.UTF_8)); // 文本内容（UTF-8 解码）
        r.put("tamperBlocks", e.tamperBlocks); r.put("modifiedMs", e.modifiedMs); r.put("lastMode", e.lastMode); // 修改状态
        r.put("tagSig", Json.hex(e.o.tag.sig.toBytes(), 12)); // 标签签名摘要
        return r; // 返回
    } // 结束 contentJson

    /** Modify the memory content of an outsourced file. 修改外包文件的记忆内容。
     *  mode=tamper：就地覆盖数据但不重新打标（认证器仍绑定旧数据 → 审计必拒绝）；
     *  mode=retag：覆盖后重新 MemAuth 并登记 ver+1（合规更新 → 审计应通过）。 */
    private void runModify(Task t, Map<String, Object> p) throws Exception { // 输入任务与参数
        String name = Json.getStr(p, "name", null); // 文件名
        String content = Json.getStr(p, "content", null); // 修改后文本（打包归档可为空）
        String mode = Json.getStr(p, "mode", "tamper"); // 模式：tamper/retag/bintamper
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("缺少文件名"); // 校验
        FileEntry e; synchronized (files) { e = files.get(name); } // 查条目
        if (e == null) throw new IllegalStateException("文件未外包：" + name); // 不存在
        final FileEntry fe = e; // 固化
        final boolean packed = "packed".equals(fe.kind); // 是否打包归档
        final boolean retag = "retag".equals(mode); // 合规更新（重新打标）
        final boolean bintamper = "bintamper".equals(mode); // 容器字节级篡改（仅打包归档）
        byte[] prepared = null; // 待写入数据（null = 不改写数据，仅重新打标）
        final String[] targetInfo = {null}; // bintamper 目标说明
        if (packed) { // —— 打包归档分支 ——
            if (bintamper) { // 容器内文件字节级改写
                int fileIndex = Math.max(0, Json.getInt(p, "fileIndex", 0)); // 目标内部文件
                int byteCount = Math.max(1, Math.min(4096, Json.getInt(p, "byteCount", 16))); // 改写字节数
                byte[] d = fe.data.clone(); // 复制容器
                List<Object[]> ents = parsePack(d); // 解析清单
                if (fileIndex >= ents.size()) throw new IllegalArgumentException("内部文件索引越界：" + fileIndex); // 校验
                Object[] en = ents.get(fileIndex); // 目标条目
                int off = (Integer) en[1], len = (Integer) en[2]; // 数据偏移与长度
                if (len == 0) throw new IllegalArgumentException("内部文件 [" + en[0] + "] 为空，无法改写"); // 校验
                int cnt = Math.min(byteCount, len); // 实际改写数
                for (int i = off; i < off + cnt; i++) d[i] ^= (byte) 0xA5; // 等长按位翻转（模拟恶意改写）
                prepared = d; // 待写入
                targetInfo[0] = "内部文件 [" + en[0] + "] 偏移 " + off + " 起 " + cnt + " 字节按位翻转改写"; // 说明
            } else if (retag && content == null) { // 仅对当前数据重新打标（合规确认）
                prepared = null; // 不改写
            } else throw new IllegalArgumentException("打包归档仅支持 bintamper（字节级篡改）或 retag（对当前数据重新打标）"); // 校验
        } else { // —— 文本文件分支 ——
            if (bintamper) throw new IllegalArgumentException("文本文件请使用 tamper 模式"); // 校验
            if (content == null) throw new IllegalArgumentException("缺少修改后的内容"); // 校验
            String norm = content.replace("\r\n", "\n").replace('\r', '\n'); // 统一换行符
            byte[] nb = norm.getBytes(StandardCharsets.UTF_8); // UTF-8 编码
            if (nb.length > fe.data.length) throw new IllegalArgumentException( // 超长保护
                    "内容超出原文件大小：当前 " + nb.length + " 字节 > 上限 " + fe.data.length + " 字节；请删减后保存（块结构 n×s 不可变）");
            prepared = new byte[fe.data.length]; // 目标字节
            System.arraycopy(nb, 0, prepared, 0, nb.length); // 拷贝新内容
            Arrays.fill(prepared, nb.length, prepared.length, (byte) 0x20); // 尾部以空格填充至原大小
        } // 结束分支
        final byte[] fdata = prepared; // 固化（null 表示仅重打标）
        final int[] changedBlocks = {0}, changedBytes = {0}; // 差异统计
        final List<Object> blockList = new ArrayList<>(); // 差异块明细
        if (fdata != null) { // 需要改写数据
            String desc = bintamper ? "解析 MEMPACK 容器，对目标内部文件做等长字节改写——不重新打标（认证器仍绑定旧数据）" // 打包篡改说明
                    : retag ? "以新内容覆盖云端数据块（随后将重新打标并登记新版本）" // 文本合规说明
                    : "就地覆盖云端数据块——不重新打标，认证器仍绑定旧数据（模拟云端篡改/未同步更新）"; // 文本篡改说明
            step(t, "写入云端存储", desc, () -> { // 写入步骤
                String[] cur = blockDigests(fdata, fe.blockKB * 1024); // 新数据块摘要
                for (int i = 0; i < cur.length && i < fe.baseDigest.length; i++) { // 逐块比对
                    if (cur[i].equals(fe.baseDigest[i])) continue; // 一致 → 跳过
                    changedBlocks[0]++; // 差异块计数
                    if (blockList.size() < 20) blockList.add(Json.obj("block", i, "before", fe.baseDigest[i], "after", cur[i])); // 明细（前 20 块）
                } // 结束比对
                for (int i = 0; i < fdata.length; i++) if (fdata[i] != fe.data[i]) changedBytes[0]++; // 字节级差异数
                fe.data = fdata; // 更新数据
                fe.o.file = new MemoryFile(fdata, fe.blockKB * 1024, sp.sectorBytes); // 重建单射编码（认证器不变）
                fe.modifiedMs = System.currentTimeMillis(); fe.lastMode = mode; // 修改标记
                fe.tamperBlocks = changedBlocks[0]; // 当前偏离基线的块数
                t.log.add("[modify] 模式 " + mode + "：差异块 " + changedBlocks[0] + "/" + fe.n + "，差异字节 " + changedBytes[0]); // 日志
            }); // 结束步骤
        } // 结束写入
        final OurScheme.Outsourced[] o2 = new OurScheme.Outsourced[1]; // 新外包包
        final double[] retagMs = {0}; // 重新打标耗时
        final int[] newVer = {fe.ver + 1}; // 新版本号
        if (retag) { // 合规更新路径
            step(t, "MemAuth 重新打标", "对修改后的数据重新计算全部块认证器 T_j，文件版本升至 v" + newVer[0], () -> { // 打标步骤
                long t0 = System.nanoTime(); // 计时
                o2[0] = OurScheme.memAuth(sp, fe.ag, fe.name, newVer[0], fe.data); // 真实标签生成
                retagMs[0] = (System.nanoTime() - t0) / 1e6; // 耗时
            }); // 结束步骤
            step(t, "KS 登记新版本", "新签名标签在 m=" + sp.m + " 节点集群登记（版本号严格单调递增，旧版本无法回滚）", () -> { // 登记步骤
                int reg = OurScheme.registerFile(sp, o2[0].tag); // 真实登记
                if (reg < sp.t) throw new IllegalStateException("登记节点数不足门限"); // 异常
                fe.o = o2[0]; fe.ver = newVer[0]; fe.tagMs = retagMs[0]; fe.registered = reg; // 更新条目
                fe.baseDigest = blockDigests(fe.data, fe.blockKB * 1024); fe.tamperBlocks = 0; // 基线重置
            }); // 结束步骤
        } // 结束合规路径
        Map<String, Object> r = Json.obj(); // 结果
        r.put("name", fe.name); r.put("mode", mode); r.put("retag", retag); r.put("ver", fe.ver); // 元数据
        r.put("sizeBytes", fe.data.length); r.put("changedBlocks", changedBlocks[0]); r.put("changedBytes", changedBytes[0]); // 差异
        r.put("blockList", blockList); // 差异块明细
        r.put("tamperBlocks", fe.tamperBlocks); // 当前偏离基线块数
        r.put("tagSig", Json.hex(fe.o.tag.sig.toBytes(), 12)); // 标签签名摘要
        r.put("registered", retag ? (fe.registered + "/" + sp.m) : null); // 登记结果（仅合规模式）
        r.put("kind", fe.kind); r.put("target", targetInfo[0]); // 文件类型与篡改目标说明
        r.put("note", retag ? "合规更新：已重新打标并登记 v" + fe.ver + "，后续审计应通过" // 说明
                            : (bintamper ? "容器字节级篡改：" + targetInfo[0] + "；认证器仍绑定旧数据，后续审计应拒绝并定位被篡改块"
                                         : "隐蔽改写：认证器仍绑定旧数据，后续审计应拒绝并定位被篡改块")); // 说明
        t.result = r; // 发布
        globalLog.accept("[demo] 文件 " + fe.name + " 内容修改（" + (retag ? "合规更新 → v" + fe.ver : mode) + "）：差异块 " + changedBlocks[0] + "，差异字节 " + changedBytes[0]); // 日志
    } // 结束 runModify

    /* ==================== 文件上传、打包与外包 ==================== */

    /** One staged upload file. 一个暂存上传文件。 */
    static final class StagedFile { String name; byte[] data; long addedMs; } // 暂存文件

    private static final int MAX_FILE_BYTES = 8 * 1024 * 1024; // 单文件上限 8MB
    private static final int MAX_TOTAL_BYTES = 16 * 1024 * 1024; // 暂存区总量上限 16MB
    private static final int MAX_FILES = 32; // 暂存区文件数上限
    private final List<StagedFile> staged = new ArrayList<>(); // 上传暂存区

    /** Stage one uploaded file (raw bytes from HTTP body). 暂存一个上传文件（HTTP 原始字节）。 */
    public Map<String, Object> stageUpload(String filename, byte[] data) { // 输入文件名与字节
        if (filename == null || filename.isBlank()) throw new IllegalArgumentException("缺少文件名"); // 校验
        String b = filename.replace('\\', '/'); final String base = b.substring(b.lastIndexOf('/') + 1); // 去路径（final 供 lambda 捕获）
        if (base.isBlank()) throw new IllegalArgumentException("非法文件名"); // 校验
        if (data == null || data.length == 0) throw new IllegalArgumentException("文件内容为空"); // 校验
        if (data.length > MAX_FILE_BYTES) throw new IllegalArgumentException("单文件超过上限 8MB：当前 " + data.length + " 字节"); // 校验
        synchronized (staged) { // 入暂存区
            staged.removeIf(f -> f.name.equals(base)); // 同名覆盖
            long total = data.length; for (StagedFile f : staged) total += f.data.length; // 累计
            if (total > MAX_TOTAL_BYTES) throw new IllegalArgumentException("暂存区总量超过上限 16MB"); // 校验
            if (staged.size() >= MAX_FILES) throw new IllegalArgumentException("暂存区文件数超过上限 " + MAX_FILES); // 校验
            StagedFile sf = new StagedFile(); sf.name = base; sf.data = data; sf.addedMs = System.currentTimeMillis(); // 建条目
            staged.add(sf); // 加入
        } // 结束入区
        globalLog.accept("[upload] 暂存 " + base + "（" + data.length + " 字节）"); // 日志
        return stagedInfo(); // 返回最新暂存区状态
    } // 结束 stageUpload

    /** Staging area snapshot. 暂存区快照。 */
    public Map<String, Object> stagedInfo() { // 输出清单
        List<Object> l = new ArrayList<>(); long total = 0; // 清单与总量
        synchronized (staged) { // 遍历
            for (StagedFile f : staged) { // 逐文件
                l.add(Json.obj("name", f.name, "bytes", f.data.length, "addedMs", f.addedMs, "sha256", sha256Hex(f.data, 0, f.data.length, 10))); // 条目
                total += f.data.length; // 累计
            }
        } // 结束遍历
        return Json.obj("files", l, "count", l.size(), "totalBytes", total); // 返回
    } // 结束 stagedInfo

    /** Clear the staging area. 清空暂存区。 */
    public void clearStaged() { synchronized (staged) { staged.clear(); } globalLog.accept("[upload] 暂存区已清空"); } // 清空并记日志

    /** SHA-256 of a byte range, short hex. 字节范围的 SHA-256 短摘要。 */
    private static String sha256Hex(byte[] data, int off, int len, int max) { // 输入范围与截断长度
        try { // 摘要
            MessageDigest md = MessageDigest.getInstance("SHA-256"); // 实例
            md.update(data, off, len); // 喂入
            return Json.hex(md.digest(), max); // 截断十六进制
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); } // 异常
    } // 结束 sha256Hex

    /** Pack staged files into a MEMPACK v1 container: "MEMPACK1" + u16 count + [u16 nameLen + name + u32 dataLen + data]*. */
    private static byte[] packBytes(List<StagedFile> fs) { // 输入暂存文件
        int total = 8 + 2; // 魔数 + 文件数
        for (StagedFile f : fs) total += 2 + f.name.getBytes(StandardCharsets.UTF_8).length + 4 + f.data.length; // 累计各条目
        byte[] out = new byte[total]; // 容器
        System.arraycopy("MEMPACK1".getBytes(StandardCharsets.US_ASCII), 0, out, 0, 8); // 魔数
        int p = 8; // 写指针
        out[p++] = (byte) (fs.size() >> 8); out[p++] = (byte) fs.size(); // 文件数（大端 u16）
        for (StagedFile f : fs) { // 逐文件
            byte[] nb = f.name.getBytes(StandardCharsets.UTF_8); // 名称字节
            out[p++] = (byte) (nb.length >> 8); out[p++] = (byte) nb.length; // 名称长度
            System.arraycopy(nb, 0, out, p, nb.length); p += nb.length; // 名称
            out[p++] = (byte) (f.data.length >> 24); out[p++] = (byte) (f.data.length >> 16); // 数据长度（大端 u32）
            out[p++] = (byte) (f.data.length >> 8); out[p++] = (byte) f.data.length; // 数据长度
            System.arraycopy(f.data, 0, out, p, f.data.length); p += f.data.length; // 数据
        } // 结束逐文件
        return out; // 返回容器
    } // 结束 packBytes

    /** Parse a MEMPACK container → entries of {name, dataOffset, dataLength}. 解析容器 → [名称, 数据偏移, 数据长度]。 */
    private static List<Object[]> parsePack(byte[] d) { // 输入容器字节
        List<Object[]> out = new ArrayList<>(); // 条目
        if (d.length < 10 || !"MEMPACK1".equals(new String(d, 0, 8, StandardCharsets.US_ASCII))) throw new IllegalStateException("非 MEMPACK 容器"); // 魔数校验
        int p = 8; // 读指针
        int cnt = ((d[p] & 0xff) << 8) | (d[p + 1] & 0xff); p += 2; // 文件数
        for (int i = 0; i < cnt; i++) { // 逐条目
            int nl = ((d[p] & 0xff) << 8) | (d[p + 1] & 0xff); p += 2; // 名称长度
            String nm = new String(d, p, nl, StandardCharsets.UTF_8); p += nl; // 名称
            int dl = ((d[p] & 0xff) << 24) | ((d[p + 1] & 0xff) << 16) | ((d[p + 2] & 0xff) << 8) | (d[p + 3] & 0xff); p += 4; // 数据长度
            out.add(new Object[]{nm, p, dl}); // 记录数据偏移
            p += dl; // 跳过数据
        } // 结束逐条目
        return out; // 返回
    } // 结束 parsePack

    /** Package staged uploads into one MEMPACK archive and outsource it (REAL MemAuth + KS registration). 将暂存文件打包并真实外包。 */
    private void runPackage(Task t, Map<String, Object> p) throws Exception { // 输入任务与参数
        String name = Json.getStr(p, "name", "").trim(); // 包名
        if (name.isEmpty()) name = "uploaded-" + new java.text.SimpleDateFormat("MMdd-HHmmss").format(new java.util.Date()) + ".mem"; // 默认名
        if (name.contains("/") || name.contains("\\") || name.contains("..")) throw new IllegalArgumentException("包名含非法字符"); // 校验
        int blockKB = Math.max(1, Math.min(32, Json.getInt(p, "blockKB", 4))); // 块大小（KB）
        List<StagedFile> snap; synchronized (staged) { snap = new ArrayList<>(staged); } // 暂存区快照
        if (snap.isEmpty()) throw new IllegalStateException("暂存区为空，请先上传文件"); // 校验
        long rawBytes = 0; for (StagedFile f : snap) rawBytes += f.data.length; // 原始总量
        final long rawTotal = rawBytes; // 固化
        final String pkgName = name; // 固化包名
        final List<StagedFile> fs = snap; // 固化快照
        ensureSystem(t); // 系统就绪
        FileEntry old; synchronized (files) { old = files.get(pkgName); } // 旧版本
        int ver = (old == null) ? 1 : old.ver + 1; // 版本递增
        final int fver = ver; // 固化版本
        final byte[][] packed = new byte[1][]; // 容器字节
        final List<Object> manifest = new ArrayList<>(); // 清单
        step(t, "MEMPACK 打包", "将暂存区 " + fs.size() + " 个文件（共 " + rawTotal + " 字节）封装为 MEMPACK v1 容器：清单头 + 逐文件内容", () -> { // 打包步骤
            packed[0] = packBytes(fs); // 封装
            List<Object[]> ents = parsePack(packed[0]); // 回读校验
            int idx = 0; // 序号
            for (Object[] en : ents) { // 逐条目
                String fn = (String) en[0]; int off = (Integer) en[1]; int len = (Integer) en[2]; // 解析
                manifest.add(Json.obj("index", idx++, "name", fn, "size", len, "sha256", sha256Hex(packed[0], off, len, 10))); // 清单条目
            } // 结束逐条目
            t.log.add("[package] " + fs.size() + " 个文件，原始 " + rawTotal + " 字节 → 容器 " + packed[0].length + " 字节（清单开销 " + (packed[0].length - rawTotal) + " 字节）"); // 日志
        }); // 结束步骤
        final OurScheme.Agent ag = ownerFor(blockKB * 1024); // 复用块大小对应所有者
        final OurScheme.Outsourced[] o = new OurScheme.Outsourced[1]; // 外包结果
        final double[] tagMs = {0}; // 打标耗时
        step(t, "MemAuth 标签生成", "对打包容器做单射扇区编码并逐块计算认证器 T_j（" + (packed[0] == null ? "" : (packed[0].length + 1023) / 1024) + " KB / " + blockKB + " KB 块）", () -> { // 打标步骤
            long t0 = System.nanoTime(); // 计时
            o[0] = OurScheme.memAuth(sp, ag, pkgName, fver, packed[0]); // 真实标签生成
            tagMs[0] = (System.nanoTime() - t0) / 1e6; // 耗时
        }); // 结束步骤
        final int[] registered = {0}; // 登记数
        step(t, "KS 集群登记", "BLS 签名标签在 m=" + sp.m + " 个节点登记，≥t=" + sp.t + " 个一致即确认（版本严格单调递增）", () -> { // 登记步骤
            registered[0] = OurScheme.registerFile(sp, o[0].tag); // 真实登记
            if (registered[0] < sp.t) throw new IllegalStateException("登记确认节点数不足门限 t=" + sp.t); // 异常
        }); // 结束步骤
        FileEntry e = new FileEntry(); // 建条目
        e.name = pkgName; e.ver = fver; e.blockKB = blockKB; // 基本元数据
        e.data = packed[0]; e.o = o[0]; e.ag = ag; // 数据与外包包
        e.n = o[0].file.n; e.s = o[0].file.s; e.sizeKB = (e.data.length + 1023) / 1024; // 编码参数
        e.tagMs = tagMs[0]; e.registered = registered[0]; e.createdMs = System.currentTimeMillis(); // 统计
        e.kind = "packed"; e.manifest = manifest; // 打包类型与清单
        e.baseDigest = blockDigests(e.data, blockKB * 1024); e.tamperBlocks = 0; // 基线
        synchronized (files) { files.put(pkgName, e); } // 入登记表
        Map<String, Object> r = Json.obj(); // 结果
        r.put("name", pkgName); r.put("ver", fver); r.put("kind", "packed"); // 元数据
        r.put("fileCount", fs.size()); r.put("rawBytes", rawTotal); r.put("packedBytes", e.data.length); // 打包统计
        r.put("manifest", manifest); // 清单
        r.put("sizeKB", e.sizeKB); r.put("blockKB", blockKB); r.put("n", e.n); r.put("s", e.s); // 编码参数
        r.put("tagMs", tagMs[0]); r.put("registered", registered[0] + "/" + sp.m); // 打标与登记
        long authBytes = OurScheme.storageBytes(pairing, e.n); r.put("storageBytes", authBytes); // 认证器字节
        r.put("overheadPct", 100.0 * authBytes / Math.max(1, e.data.length)); // 存储开销
        r.put("tagSig", Json.hex(e.o.tag.sig.toBytes(), 12)); // 标签签名
        r.put("tamperBlocks", 0); // 初始无篡改
        t.result = r; // 发布
        globalLog.accept("[demo] 上传打包外包 " + pkgName + " v" + fver + "（" + fs.size() + " 文件 / 容器 " + e.data.length + " B → n=" + e.n + "，s=" + e.s + "），标签 " + String.format("%.1f", tagMs[0]) + " ms，登记 " + registered[0] + "/" + sp.m); // 日志
    } // 结束 runPackage

    /* ==================== DKG 演示 ==================== */

    /** Run an independent Feldman-VSS DKG (optionally with a Byzantine dealer). 独立运行一次 Feldman-VSS DKG（可指定拜占庭发起者）。 */
    private void runDkg(Task t, Map<String, Object> p) throws Exception { // 输入任务与参数
        int m = Math.max(3, Math.min(11, Json.getInt(p, "m", 5))); // 节点数
        int tt = Math.max(1, Math.min(m, Json.getInt(p, "t", 3))); // 门限
        int bad = Json.getInt(p, "badDealer", -1); // 拜占庭发起者（-1 为诚实）
        if (bad >= m) bad = -1; // 越界保护
        final OurScheme.SystemParams[] s2 = new OurScheme.SystemParams[1]; // 输出参数
        final int fb = bad; // 固化
        step(t, "Feldman VSS DKG", "m=" + m + "、t=" + tt + (fb >= 0 ? "，KS" + fb + " 为拜占庭发起者（发送不一致份额）" : "，全部节点诚实") + "；三轮：承诺分发 → 份额验证/投诉 → 导出份额与公钥", () -> { // DKG
            s2[0] = OurScheme.setup(pairing, m, tt, fb); // 真实 DKG
        }); // 结束步骤
        OurScheme.SystemParams q = s2[0]; // 结果
        final OurScheme.Agent[] ag = new OurScheme.Agent[1]; // 后续密钥生成
        step(t, "门限密钥签发自检", "用新参数为 agent-demo 执行 AgentKeyGen，验证系统可用", () -> { // 自检
            ag[0] = OurScheme.keygen(q, "agent-dkg-demo", 4096, null); // 真实签发
            if (ag[0] == null) throw new IllegalStateException("密钥签发失败"); // 异常
        }); // 结束步骤
        List<Object> qual = new ArrayList<>(); // QUAL 集合
        List<Object> pubs = new ArrayList<>(); // 份额公钥摘要
        for (int i = 0; i < m; i++) { qual.add(q.qual[i]); pubs.add(Json.hex(q.P[i].toBytes(), 8)); } // 逐节点
        Map<String, Object> r = Json.obj(); // 结果
        r.put("m", m); r.put("t", tt); r.put("badDealer", fb); // 参数
        r.put("complaints", q.complaints); r.put("qual", qual); // 投诉与 QUAL
        r.put("dealerDisqualified", fb >= 0 && !q.qual[fb]); // 拜占庭者是否被取消资格
        r.put("dealMsPerNode", q.setupDealMsPerNode); r.put("verifyMsPerNode", q.setupVerifyMsPerNode); // 耗时
        r.put("D", Json.hex(q.D.toBytes(), 12)); r.put("P", pubs); // 系统公钥与份额公钥
        r.put("keygenOk", ag[0] != null); r.put("Z", ag[0] == null ? null : Json.hex(ag[0].Z.toBytes(), 12)); // 签发结果
        t.result = r; // 发布
        globalLog.accept("[demo] DKG 完成：m=" + m + " t=" + tt + "，投诉 " + q.complaints + " 次" + (fb >= 0 ? "，KS" + fb + (q.qual[fb] ? " 未被识别！" : " 已被取消资格") : "")); // 日志
    } // 结束 runDkg

    /* ==================== 攻击实验 ==================== */

    /** Attack catalog: id / name / category / expected / explanation. 攻击实验目录。 */
    public static final String[][] ATTACKS = { // 目录表
            {"honest", "诚实审计（正确性基线）", "正确性", "accept", "数据完好时， honest 证明必须被验证方接受。这是所有安全性的前提：正确性不成立的方案没有意义。"},
            {"forgery-old", "旧版方案伪造 T=Z^r（对照演示）", "伪造攻击", "accept(旧)", "对照实验：旧版验证式 e(T,g)==e(Z,g^F) 不绑定数据，攻击者任取 r、令 T=Z^r 即可伪造通过——演示修订的必要性。"},
            {"forgery", "伪造证明 T=Z^r", "伪造攻击", "reject", "攻击者不持有数据与私钥，仅用公开验证键 Z 构造 T=Z^r、随机 μ 与 R。修订版验证式因认证器绑定了块内容与 H3 域分离哈希而必然拒绝。"},
            {"deletion", "删除攻击（μ=0, T=1）", "删除篡改", "reject", "云服务商删除全部数据后返回全零线性组合与单位元认证器，企图伪装成空数据完好。子群成员检查与配对等式使其必然失败。"},
            {"guess-mu", "删数据留标签（猜 μ）", "删除篡改", "reject", "攻击者保留认证器可以算出结构正确的 T，但没有数据就无法算出 μ_k，只能随机猜测，猜中概率 ≈ 1/q（2^-160）。"},
            {"corrupt", "篡改单个被挑战块", "篡改攻击", "reject", "云端悄悄改写一个数据块。认证器与该块的 19 字节扇区一一绑定，被挑战即暴露。"},
            {"reorder", "数据块重排（数据+标签同步交换）", "重排攻击", "reject", "攻击者把两块数据连同认证器一起交换位置，企图伪装顺序。块标识 <ID,A,name,ver,j> 进入 H3 哈希，位置 j 被绑定，重排必被拒绝。"},
            {"crossfile", "跨文件混合拼接", "重排攻击", "reject", "用另一文件的同号块（数据+认证器）替换本文件的块。块标识含文件名与所有者身份，跨文件拼接必然验证失败。"},
            {"rollback", "版本回滚重放", "回滚攻击", "reject", "文件更新到 v2 后，云端用旧版 v1 的数据与认证器应答。TPA 从 KS 登记表取到的是最新签名版本，块标识含 ver，旧版本证明必被拒绝；且旧版本无法重新登记。"},
            {"privacy", "c=1 隐私恢复（掩码 vs 无掩码）", "隐私保护", "fail/succeed", "审计方只挑战 1 块时试图由 μ/v 恢复数据扇区。掩码 μ_k=r_k+γμ'_k 使恢复成功率为 0；对照组（无掩码）100% 恢复——证明掩码的隐私价值。"},
            {"byzantine", "拜占庭 DKG 发起者", "密钥安全", "detect", "DKG 中 KS1 给 KS0 发送不一致份额并在被投诉时公开错误值。Feldman 承诺验证产生投诉，发起者被取消资格，其余节点仍能完成密钥生成。"},
            {"malicious-ks", "恶意 KS 响应（t-1 个作恶）", "密钥安全", "detect", "密钥签发时 2 个 KS（少于门限互补数）返回错误 X_i。用户按式(13)逐个验证响应，恶意份额被过滤，最终 Z 与公开值重算一致。"},
            {"rogue-register", "非法密钥注册（未签发 B、错误 PoP）", "密钥安全", "reject", "攻击者冒用新身份注册未经 KS 签发的 B 值。注册检查 B_i 一致性、Z 可由公开值重构、PoP 签名有效，三者任一不满足即全部拒绝。"},
            {"forged-meta", "篡改元数据沿用旧签名", "标签安全", "reject", "攻击者修改文件标签的块数 n 但沿用旧 BLS 签名。签名覆盖全部元数据的规范编码，改动一个字节即验证失败。"},
            {"tag-swap", "他人密钥替换文件标签", "标签安全", "reject", "攻击者用自己的私钥为受害者文件签发新标签。KS 用登记的受害者公钥 Z 验证 BLS 签名，他人签名必然不匹配。"},
    }; // 结束目录表

    /** Attack catalog as JSON list. 攻击目录（JSON）。 */
    public List<Object> attackCatalog() { // 返回目录
        List<Object> out = new ArrayList<>(); // 输出
        for (String[] a : ATTACKS) out.add(Json.obj("id", a[0], "name", a[1], "category", a[2], "expected", a[3], "explain", a[4])); // 逐条
        return out; // 返回
    } // 结束 attackCatalog

    /** Shared context of attack experiments (dedicated agent and files, kept out of the user registry). 攻击实验共享上下文（专用用户与文件）。 */
    static final class AttackCtx { // 攻击上下文
        OurScheme.Agent ag; // 攻击实验用户 agent-A
        OurScheme.Agent mallory; // 攻击者用户 agent-M
        byte[] fileA, fileB; // 两个 256KB 文件
        OurScheme.Outsourced oA, oB; // 外包包
        OurScheme.AuditContext ctxA; // A 的审计上下文
        HomAuthCore.PublicKey pk; // 公钥预计算
        int n; // 块数
        int rbVer = 1; // 回滚实验版本计数
    } // 结束 AttackCtx

    /** Build the attack context once. 构建攻击实验上下文（一次）。 */
    private synchronized void ensureAttackCtx(Task t) throws Exception { // 输入任务
        if (atk != null) return; // 已就绪
        step(t, "准备攻击实验环境", "生成专用用户 agent-A/agent-M 与两个 256 KB 文件，打标签并登记（与用户外包列表隔离）", () -> { // 准备
            AttackCtx c = new AttackCtx(); // 上下文
            c.ag = OurScheme.keygen(sp, "agent-A", 4096, null); // 用户 A
            c.mallory = OurScheme.keygen(sp, "agent-M", 4096, null); // 攻击者 M
            byte[] pool = genData("attack-pool", 1, 512); // 512KB 数据池
            c.fileA = Arrays.copyOfRange(pool, 0, 256 * 1024); // 文件 A
            c.fileB = Arrays.copyOfRange(pool, 256 * 1024, 512 * 1024); // 文件 B
            c.oA = OurScheme.memAuth(sp, c.ag, "atk-a.mem", 1, c.fileA); // A 外包
            c.oB = OurScheme.memAuth(sp, c.ag, "atk-b.mem", 1, c.fileB); // B 外包
            OurScheme.registerFile(sp, c.oA.tag); OurScheme.registerFile(sp, c.oB.tag); // 登记
            c.ctxA = OurScheme.tpaFetch(sp, c.ag.id, "atk-a.mem", c.ag.u, null); // TPA 上下文
            if (c.ctxA == null) throw new IllegalStateException("攻击环境元数据获取失败"); // 异常
            c.pk = c.ctxA.pk; c.n = c.oA.file.n; // 缓存
            synchronized (DemoService.this) { atk = c; } // 发布
        }); // 结束步骤
    } // 结束 ensureAttackCtx

    /** Run one attack experiment. 运行一项攻击实验。 */
    private void runAttack(Task t, Map<String, Object> p) throws Exception { // 输入任务与参数
        String id = Json.getStr(p, "id", "honest"); // 攻击编号
        int trials = Math.max(1, Math.min(50, Json.getInt(p, "trials", 5))); // 试验次数
        String[] meta = null; // 目录项
        for (String[] a : ATTACKS) if (a[0].equals(id)) { meta = a; break; } // 查找
        if (meta == null) throw new IllegalArgumentException("未知攻击实验: " + id); // 未知
        ensureSystem(t); // 系统就绪
        ensureAttackCtx(t); // 攻击上下文
        final Map<String, Object> res = Json.obj(); // 结果
        final int[] acc = {0}; // 通过计数
        final long t0 = System.nanoTime(); // 计时
        final String[] A = meta; // 固化
        step(t, "执行攻击：" + meta[1], "重复 " + trials + " 次；预期=" + meta[3], () -> { // 执行
            acc[0] = runAttackBody(t, id, trials, res); // 分发到具体攻击
        }); // 结束步骤
        double ms = (System.nanoTime() - t0) / 1e6; // 总耗时
        boolean pass = interpret(id, trials, acc[0], res); // 是否符合预期
        Map<String, Object> r = Json.obj(); // 输出
        r.put("id", id); r.put("name", A[1]); r.put("category", A[2]); r.put("expected", A[3]); // 元信息
        r.put("explain", A[4]); // 说明
        r.put("trials", trials); r.put("accepted", acc[0]); r.put("blocked", trials - acc[0]); // 计数
        r.put("pass", pass); r.put("ms", ms); // 结论与耗时
        r.put("detail", res); // 细节
        t.result = r; // 发布
        globalLog.accept("[demo] 攻击实验 " + id + "：" + (pass ? "符合预期 ✔" : "不符合预期 ✘") + "（accepted " + acc[0] + "/" + trials + "，" + String.format("%.0f", ms) + " ms）"); // 日志
    } // 结束 runAttack

    /** Dispatch to one concrete attack implementation; returns accepted count. 分发到具体攻击实现，返回验证通过次数。 */
    private int runAttackBody(Task t, String id, int trials, Map<String, Object> res) throws Exception { // 输入攻击编号
        AttackCtx c = atk; // 上下文
        BigInteger q = sp.q; // 群阶
        int accepted = 0; // 计数
        switch (id) { // 按编号分发
            case "honest": { // 诚实审计
                for (int i = 0; i < trials; i++) { // 重复
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 10, rnd); // 挑战 10 块
                    if (OurScheme.proofVerify(sp, c.ctxA, ch, OurScheme.proofGen(sp, c.pk, c.oA, ch, false))) accepted++; // 诚实证明应通过
                } // 结束循环
                break; // 完成
            } // 结束 honest
            case "forgery-old": { // 旧方案伪造（对照）
                for (int i = 0; i < trials; i++) { // 重复
                    BigInteger r = pairing.getZr().newRandomElement().toBigInteger(); // 任意 r
                    Element T = c.ag.Z.duplicate().pow(r); // T = Z^r
                    if (oldVerify(T, c.ag.Z, r)) accepted++; // 旧验证式会接受
                } // 结束循环
                res.put("note", "旧验证式 e(T,g)==e(Z,g^F) 被攻破；修订版已修复（见 forgery）"); // 说明
                break; // 完成
            } // 结束 forgery-old
            case "forgery": { // 新方案伪造
                for (int i = 0; i < trials; i++) { // 重复
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 10, rnd); // 挑战
                    HomAuthCore.MaskedProof f = new HomAuthCore.MaskedProof(); // 伪造证明
                    BigInteger r = pairing.getZr().newRandomElement().toBigInteger(); // 任意 r
                    f.mu = new BigInteger[c.pk.s()]; Arrays.fill(f.mu, r); // μ_k = r
                    f.T = c.ag.Z.duplicate().pow(r).getImmutable(); // T = Z^r
                    f.R = pairing.getGT().newRandomElement().getImmutable(); // 随机 R
                    if (OurScheme.proofVerify(sp, c.ctxA, ch, f)) accepted++; // 应拒绝
                } // 结束循环
                break; // 完成
            } // 结束 forgery
            case "deletion": { // 删除攻击
                for (int i = 0; i < trials; i++) { // 重复
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 10, rnd); // 挑战
                    HomAuthCore.MaskedProof f = new HomAuthCore.MaskedProof(); // 伪造证明
                    f.mu = new BigInteger[c.pk.s()]; Arrays.fill(f.mu, BigInteger.ZERO); // μ = 0
                    f.T = pairing.getG1().newOneElement().getImmutable(); // T = 1
                    f.R = pairing.getGT().newOneElement().getImmutable(); // R = 1
                    if (OurScheme.proofVerify(sp, c.ctxA, ch, f)) accepted++; // 应拒绝
                } // 结束循环
                break; // 完成
            } // 结束 deletion
            case "guess-mu": { // 删数据留标签
                for (int i = 0; i < trials; i++) { // 重复
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 10, rnd); // 挑战
                    HomAuthCore.MaskedProof f = OurScheme.proofGen(sp, c.pk, c.oA, ch, false); // 结构正确的证明
                    for (int k = 0; k < f.mu.length; k++) f.mu[k] = pairing.getZr().newRandomElement().toBigInteger(); // μ 随机猜测
                    if (OurScheme.proofVerify(sp, c.ctxA, ch, f)) accepted++; // 应拒绝
                } // 结束循环
                break; // 完成
            } // 结束 guess-mu
            case "corrupt": { // 篡改被挑战块
                for (int i = 0; i < trials; i++) { // 重复
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 10, rnd); // 挑战
                    OurScheme.Outsourced bad = new OurScheme.Outsourced(); // 篡改包
                    bad.file = c.oA.file.withCorruptedBlock(ch.idx[0], rnd); bad.tags = c.oA.tags; bad.tag = c.oA.tag; // 改一个被挑战块
                    if (OurScheme.proofVerify(sp, c.ctxA, ch, OurScheme.proofGen(sp, c.pk, bad, ch, false))) accepted++; // 应拒绝
                } // 结束循环
                break; // 完成
            } // 结束 corrupt
            case "reorder": { // 块重排
                for (int i = 0; i < trials; i++) { // 重复
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 10, rnd); // 挑战
                    int j1 = ch.idx[0], j2 = (j1 + 1 + rnd.nextInt(c.n - 1)) % c.n; // 两块
                    byte[] d = c.oA.file.data.clone(); // 复制数据
                    byte[] tmp = Arrays.copyOfRange(d, j1 * 4096, j1 * 4096 + 4096); // 暂存块 j1
                    System.arraycopy(d, j2 * 4096, d, j1 * 4096, 4096); // j2 → j1
                    System.arraycopy(tmp, 0, d, j2 * 4096, 4096); // j1 → j2
                    Element[] tg = c.oA.tags.clone(); Element t1 = tg[j1]; tg[j1] = tg[j2]; tg[j2] = t1; // 认证器同步交换
                    OurScheme.Outsourced bad = new OurScheme.Outsourced(); // 组装
                    bad.file = new MemoryFile(d, 4096, sp.sectorBytes); bad.tags = tg; bad.tag = c.oA.tag; // 字段
                    if (OurScheme.proofVerify(sp, c.ctxA, ch, OurScheme.proofGen(sp, c.pk, bad, ch, false))) accepted++; // 应拒绝
                } // 结束循环
                break; // 完成
            } // 结束 reorder
            case "crossfile": { // 跨文件拼接
                for (int i = 0; i < trials; i++) { // 重复
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 10, rnd); // 挑战
                    int j = ch.idx[0]; // 被替换块
                    byte[] d = c.oA.file.data.clone(); // 复制 A
                    System.arraycopy(c.oB.file.data, j * 4096, d, j * 4096, 4096); // 换成 B 的块 j
                    Element[] tg = c.oA.tags.clone(); tg[j] = c.oB.tags[j]; // 换认证器
                    OurScheme.Outsourced bad = new OurScheme.Outsourced(); // 组装
                    bad.file = new MemoryFile(d, 4096, sp.sectorBytes); bad.tags = tg; bad.tag = c.oA.tag; // 字段
                    if (OurScheme.proofVerify(sp, c.ctxA, ch, OurScheme.proofGen(sp, c.pk, bad, ch, false))) accepted++; // 应拒绝
                } // 结束循环
                break; // 完成
            } // 结束 crossfile
            case "rollback": { // 版本回滚
                byte[] f2 = c.fileA.clone(); // 新版本数据
                for (int i = 0; i < 4096; i++) f2[i] ^= 0x5A; // 修改第 0 块
                c.rbVer++; // 版本递增
                int ver = c.rbVer; // 当前版本
                OurScheme.Outsourced o2 = OurScheme.memAuth(sp, c.ag, "atk-a.mem", ver, f2); // 重新认证
                int reg = OurScheme.registerFile(sp, o2.tag); // 登记新版本
                OurScheme.AuditContext ctx2 = OurScheme.tpaFetch(sp, c.ag.id, "atk-a.mem", c.ag.u, c.pk); // TPA 取最新版本
                int honest2 = 0; // 新版本诚实应答计数
                for (int i = 0; i < trials; i++) { // 重复
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 10, rnd); // 挑战
                    if (OurScheme.proofVerify(sp, ctx2, ch, OurScheme.proofGen(sp, c.pk, c.oA, ch, false))) accepted++; // 旧版本应答 → 应拒绝
                    if (OurScheme.proofVerify(sp, ctx2, ch, OurScheme.proofGen(sp, c.pk, o2, ch, false))) honest2++; // 新版本应答 → 应通过
                } // 结束循环
                int reReg = OurScheme.registerFile(sp, c.oA.tag); // 尝试重新登记旧版本
                res.put("newVersion", ver); res.put("registerOk", reg + "/" + sp.m); // 新版本登记
                res.put("honestNewAccepted", honest2 + "/" + trials); // 新版本诚实应答
                res.put("oldReRegister", reReg + "/" + sp.m); // 旧版本重登记（应为 0）
                break; // 完成
            } // 结束 rollback
            case "privacy": { // 隐私恢复
                int leaks = 0, leaksPlain = 0; // 掩码/无掩码恢复计数
                for (int i = 0; i < trials; i++) { // 掩码组
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 1, rnd); // c=1
                    HomAuthCore.MaskedProof pr = OurScheme.proofGen(sp, c.pk, c.oA, ch, false); // 掩码证明
                    BigInteger guess = pr.mu[0].multiply(ch.v[0].modInverse(q)).mod(q); // 恢复尝试 m=μ/v
                    if (guess.equals(c.oA.file.sector(ch.idx[0], 0))) leaks++; // 是否泄露
                } // 结束掩码组
                for (int i = 0; i < trials; i++) { // 无掩码对照组
                    HomAuthCore.Challenge ch = OurScheme.challenge(sp, c.n, 1, rnd); // c=1
                    HomAuthCore.PlainProof pr = HomAuthCore.provePlain(pairing, c.oA.file, c.oA.tags, ch, false); // 无掩码证明
                    BigInteger guess = pr.mu[0].multiply(ch.v[0].modInverse(q)).mod(q); // 恢复尝试
                    if (guess.equals(c.oA.file.sector(ch.idx[0], 0))) leaksPlain++; // 是否泄露
                } // 结束对照组
                res.put("maskedLeaks", leaks + "/" + trials); // 掩码组泄露次数（应为 0）
                res.put("plainLeaks", leaksPlain + "/" + trials); // 对照组泄露次数（应为全部）
                accepted = leaks; // 以掩码组泄露数作为“通过（被攻破）”计数
                break; // 完成
            } // 结束 privacy
            case "byzantine": { // 拜占庭 DKG
                OurScheme.SystemParams sb = OurScheme.setup(pairing, 5, 3, 1); // KS1 作恶
                res.put("complaints", sb.complaints); // 投诉数
                res.put("dealerQualified", sb.qual[1]); // 作恶者是否仍合格
                OurScheme.Agent agc = OurScheme.keygen(sb, "agent-C", 4096, null); // 其余节点继续
                res.put("keygenAfterDisqualify", agc != null); // 密钥生成是否成功
                accepted = (sb.complaints > 0 && !sb.qual[1] && agc != null) ? 0 : 1; // 0 表示攻击被识破
                break; // 完成
            } // 结束 byzantine
            case "malicious-ks": { // 恶意 KS 响应
                int detected = 0; // 检出计数
                for (int i = 0; i < trials; i++) { // 重复
                    BigInteger a = pairing.getZr().newRandomElement().toBigInteger(); // 用户秘密
                    Element A2 = sp.gPow.pow(a).getImmutable(); // 承诺 A
                    List<KeyServer.KeyGenResponse> resps = new ArrayList<>(); // 响应
                    for (KeyServer k : sp.ks) resps.add(k.keygen("agent-D" + i, A2)); // 全部响应
                    resps.get(0).X = resps.get(0).X.add(BigInteger.ONE); // KS0 作恶
                    resps.get(1).X = resps.get(1).X.add(BigInteger.TEN); // KS1 作恶
                    OurScheme.Agent a2 = OurScheme.finishKeygen(sp, "agent-D" + i, a, A2, resps, 4096); // 验证并重构
                    boolean usedBad = false; // 是否用到恶意份额
                    if (a2 != null) for (int sdv : a2.S) if (sdv == 1 || sdv == 2) usedBad = true; // 检查集合
                    if (a2 != null && !usedBad && a2.Z.isEqual(KeyServer.recomputeZ(pairing, sp.D, a2.id, A2, a2.S, a2.B))) detected++; // 恶意被过滤且结果正确
                } // 结束循环
                res.put("detected", detected + "/" + trials); // 检出
                accepted = trials - detected; // 未检出计为“通过（攻击成功）”
                break; // 完成
            } // 结束 malicious-ks
            case "rogue-register": { // 非法注册
                KeyServer.UserRegistration rogue = OurScheme.registration(sp, c.mallory); // 用 M 的材料
                rogue.id = "agent-R"; // 冒用新身份
                int ok = 0; for (KeyServer k : sp.ks) if (k.registerUser(rogue)) ok++; // 尝试登记
                res.put("registered", ok + "/" + sp.m); // 成功节点数（应为 0）
                accepted = ok; // 登记成功即攻击成功
                break; // 完成
            } // 结束 rogue-register
            case "forged-meta": { // 篡改元数据
                KeyServer.FileTag forged = new KeyServer.FileTag(); // 伪造标签
                forged.id = c.oA.tag.id; forged.A = c.oA.tag.A; forged.name = "atk-forged.mem"; // 身份字段
                forged.ver = 1; forged.n = c.oA.tag.n - 1; // 改块数
                forged.s = c.oA.tag.s; forged.len = c.oA.tag.len; forged.blockBytes = c.oA.tag.blockBytes; // 其余照抄
                forged.sig = c.oA.tag.sig; // 沿用旧签名
                int ok = OurScheme.registerFile(sp, forged); // 尝试登记
                res.put("registered", ok + "/" + sp.m); // 成功节点数（应为 0）
                accepted = ok; // 登记成功即攻击成功
                break; // 完成
            } // 结束 forged-meta
            case "tag-swap": { // 他人密钥替换标签
                KeyServer.UserRegistration regM = OurScheme.registration(sp, c.mallory); // 先合法注册 M
                for (KeyServer k : sp.ks) k.registerUser(regM); // 登记 M（攻击者有自己的合法身份）
                KeyServer.FileTag swapped = new KeyServer.FileTag(); // 以 A 的身份、M 的签名
                swapped.id = c.ag.id; swapped.A = c.ag.A; swapped.name = "atk-a.mem"; swapped.ver = 99; // 身份字段
                swapped.n = c.oA.tag.n; swapped.s = c.oA.tag.s; swapped.len = c.oA.tag.len; swapped.blockBytes = 4096; // 元数据
                swapped.sig = OurScheme.blsSign(sp, c.mallory, CryptoUtil.DS_H3_TAG, CryptoUtil.encode(swapped.meta(), c.ag.Z.toBytes())); // M 的私钥签名
                int ok = OurScheme.registerFile(sp, swapped); // 尝试登记
                res.put("registered", ok + "/" + sp.m); // 成功节点数（应为 0）
                accepted = ok; // 登记成功即攻击成功
                break; // 完成
            } // 结束 tag-swap
            default: throw new IllegalArgumentException("未实现的攻击: " + id); // 未知
        } // 结束分发
        return accepted; // 返回计数
    } // 结束 runAttackBody

    /** Old (v1) verification equation e(T,g)==e(Z,g^F) — kept only to demonstrate the fixed flaw. 旧版验证式（仅用于对照演示）。 */
    private boolean oldVerify(Element T, Element Z, BigInteger F) { // 输入伪造证明
        return pairing.pairing(T, sp.g).isEqual(pairing.pairing(Z, sp.gPow.pow(F))); // 旧等式
    } // 结束 oldVerify

    /** Whether the attack outcome matches the expectation. 判断攻击结果是否符合预期。 */
    private boolean interpret(String id, int trials, int accepted, Map<String, Object> res) { // 输入编号与计数
        switch (id) { // 按编号
            case "honest": return accepted == trials; // 应全部接受
            case "forgery-old": return accepted == trials; // 旧方案应全部被攻破（演示缺陷真实存在）
            case "privacy": return accepted == 0; // 掩码组零泄露即符合预期（对照组泄露数在 detail 中展示）
            case "byzantine": return accepted == 0; // 应被识破
            case "malicious-ks": return accepted == 0; // 应全部检出
            default: return accepted == 0; // 其余攻击应全部被拒绝
        } // 结束
    } // 结束 interpret

    /* ==================== 查询接口 ==================== */

    /** Task snapshot as JSON. 任务快照（JSON）。 */
    public Map<String, Object> taskJson(String id) { // 输入任务编号
        Task t = tasks.get(id); // 查找
        if (t == null) return null; // 不存在
        Map<String, Object> r = Json.obj(); // 输出
        r.put("id", t.id); r.put("kind", t.kind); r.put("status", t.status); // 基本字段
        r.put("step", t.step); r.put("progress", t.progress); // 进度
        List<Object> steps; synchronized (t.steps) { steps = new ArrayList<>(t.steps); } // 步骤快照
        r.put("steps", steps); // 写入
        List<Object> log; synchronized (t.log) { log = new ArrayList<>(t.log); } // 日志快照
        r.put("log", log); // 写入
        r.put("result", t.result); r.put("error", t.error); // 结果与错误
        r.put("createdMs", t.createdMs); r.put("elapsedMs", (t.finishedMs > 0 ? t.finishedMs : System.currentTimeMillis()) - t.createdMs); // 时间
        return r; // 返回
    } // 结束 taskJson

    /** Outsourced file list as JSON. 外包文件列表（JSON）。 */
    public List<Object> fileList() { // 返回列表
        List<Object> out = new ArrayList<>(); // 输出
        synchronized (files) { // 快照
            for (FileEntry e : files.values()) { // 遍历
                Map<String, Object> m = Json.obj(); // 条目
                m.put("name", e.name); m.put("ver", e.ver); m.put("sizeKB", e.sizeKB); m.put("blockKB", e.blockKB); // 元数据
                m.put("n", e.n); m.put("s", e.s); m.put("tagMs", e.tagMs); m.put("registered", e.registered); // 编码与登记
                m.put("storageBytes", OurScheme.storageBytes(pairing, e.n)); // 认证器存储
                m.put("overheadPct", 100.0 * OurScheme.storageBytes(pairing, e.n) / Math.max(1, e.data.length)); // 开销
                m.put("createdMs", e.createdMs); m.put("tagSig", Json.hex(e.o.tag.sig.toBytes(), 10)); // 时间与签名摘要
                m.put("tamperBlocks", e.tamperBlocks); m.put("lastMode", e.lastMode); m.put("modifiedMs", e.modifiedMs); // 篡改状态
                m.put("kind", e.kind); m.put("fileCount", e.manifest == null ? 0 : e.manifest.size()); // 类型与内部文件数
                out.add(m); // 加入
            } // 结束遍历
        } // 结束快照
        return out; // 返回
    } // 结束 fileList

    /** Dashboard statistics as JSON. 仪表盘统计（JSON）。 */
    public Map<String, Object> stats() { // 返回统计
        Map<String, Object> r = Json.obj(); // 输出
        r.put("systemReady", sp != null); // 系统是否就绪
        r.put("m", sp == null ? 5 : sp.m); r.put("t", sp == null ? 3 : sp.t); // 门限参数
        r.put("qBits", pairing.getZr().getOrder().bitLength()); // 群阶位数
        r.put("sectorBytes", MemoryFile.sectorBytesFor(pairing.getZr().getOrder())); // 扇区字节
        r.put("gBytes", HomAuthCore.gBytes(pairing)); r.put("gtBytes", HomAuthCore.gtBytes(pairing)); r.put("zrBytes", HomAuthCore.zrBytes(pairing)); // 元素大小
        int nf, ar, ap; synchronized (this) { ar = auditsRun; ap = auditsPassed; } // 计数快照
        synchronized (files) { nf = files.size(); } // 文件数
        r.put("filesOutsourced", nf); r.put("auditsRun", ar); r.put("auditsPassed", ap); // 写入
        r.put("successRate", ar == 0 ? null : 100.0 * ap / ar); // 成功率
        r.put("attackKinds", ATTACKS.length); // 攻击种类
        r.put("uptimeMs", System.currentTimeMillis() - bornMs); // 运行时长
        if (ownerKgs != null) { // 密钥生成统计
            Map<String, Object> kg = Json.obj(); // 对象
            kg.put("userMs", ownerKgs.userMs); kg.put("ksMsPerNode", ownerKgs.ksMsPerNode); // 字段
            kg.put("registerMsPerNode", ownerKgs.registerMsPerNode); kg.put("registered", ownerKgs.registered); // 字段
            r.put("keygen", kg); // 写入
        } // 结束统计
        List<Object> h; synchronized (history) { h = new ArrayList<>(history.subList(0, Math.min(10, history.size()))); } // 历史快照
        r.put("history", h); // 写入
        return r; // 返回
    } // 结束 stats

    /** Shutdown hook. 关闭线程池。 */
    public void shutdown() { exec.shutdownNow(); } // 立即关闭
} // 结束 DemoService
