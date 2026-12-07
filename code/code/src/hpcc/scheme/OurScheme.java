package hpcc.scheme; // 本方案实现所在包

import hpcc.util.CryptoUtil; // 哈希、编码、拉格朗日
import it.unisa.dia.gas.jpbc.Element; // 群/域元素
import it.unisa.dia.gas.jpbc.ElementPowPreProcessing; // 固定底数表
import it.unisa.dia.gas.jpbc.Pairing; // 双线性配对
import it.unisa.dia.gas.jpbc.PairingPreProcessing; // 配对预计算

import java.math.BigInteger; // 大整数
import java.util.ArrayList; // 动态列表
import java.util.List; // 列表接口
import java.util.Random; // 挑战下标抽样

/**
 * The proposed distributed threshold auditing scheme for agent long-term memory.
 * 面向智能体长期记忆的分布式门限审计方案。
 * Phases: MemSetup (Feldman-VSS DKG) / AgentKeyGen (+ registration with PoP) / MemAuth (sector
 * authenticators bound to owner, file, version, index; signed and registered file tag) /
 * ProofGen (masked) / ProofVerify / BatchVerify.
 * 阶段：MemSetup（Feldman-VSS DKG）/ AgentKeyGen（含带 PoP 的注册）/ MemAuth（与所有者、文件、版本、
 * 块下标绑定的扇区认证器；已签名并登记的文件标签）/ ProofGen（掩码）/ ProofVerify / BatchVerify。
 */
public final class OurScheme { // 本方案主类
    private OurScheme() {} // 禁止实例化

    /** Public system parameters plus the (simulated) KS nodes. 公开系统参数以及（进程内模拟的）KS 节点。 */
    public static final class SystemParams { // 系统参数
        public Pairing pairing; // 双线性配对 e: G × G -> G_T
        public Element g; // 生成元 g
        public ElementPowPreProcessing gPow; // g 的固定底数表
        public PairingPreProcessing eg; // g 的配对预计算
        public BigInteger q; // 群阶 q（JPBC 中称 r）
        public int m, t; // KS 节点数与门限
        public Element D; // 系统公钥 D = g^σ
        public Element[] P; // 份额公钥 P_i = g^{γ_i}
        public KeyServer[] ks; // KS 节点
        public int sectorBytes; // 扇区字节数 L_s
        public boolean[] qual; // QUAL 集合（true 表示合格）
        public int complaints; // DKG 中产生的投诉数
        public double setupDealMsPerNode; // 每节点“发起”阶段计算时间（ms）
        public double setupVerifyMsPerNode; // 每节点“验证+导出”阶段计算时间（ms）
    } // 结束 SystemParams

    /**
     * MemSetup: Feldman-VSS DKG among m KS nodes. badDealer >= 0 makes that dealer send an inconsistent
     * share to KS_0 and publish a wrong share when challenged (Byzantine test); use -1 for honest runs.
     * MemSetup：m 个 KS 节点之间的 Feldman-VSS DKG。badDealer ≥ 0 时该发起者向 KS_0 发送不一致份额，
     * 并在被投诉时公开错误份额（拜占庭测试）；正常运行时取 -1。
     */
    public static SystemParams setup(Pairing pairing, int m, int t, int badDealer) { // m/t 为门限参数
        if (t < 1 || t > m) throw new IllegalArgumentException("invalid threshold"); // 阈值合法性检查
        SystemParams sp = new SystemParams(); // 新建参数
        sp.pairing = pairing; sp.m = m; sp.t = t; // 保存配对与门限
        sp.q = pairing.getZr().getOrder(); // 群阶 q
        sp.g = pairing.getG1().newRandomElement().getImmutable(); // 生成元 g（素数阶群中任意非单位元均为生成元）
        sp.gPow = sp.g.getElementPowPreProcessing(); // g 的固定底数表
        sp.eg = pairing.getPairingPreProcessingFromElement(sp.g); // g 的配对预计算
        sp.sectorBytes = MemoryFile.sectorBytesFor(sp.q); // 扇区字节数 L_s = floor((|q|-1)/8)
        sp.ks = new KeyServer[m]; // KS 数组
        for (int i = 0; i < m; i++) sp.ks[i] = new KeyServer(i, pairing, sp.g, sp.gPow, sp.eg); // 创建各节点

        long[] dealNs = new long[m], verNs = new long[m]; // 每节点两阶段计时
        BigInteger[][] share = new BigInteger[m][m]; // 份额矩阵 share[i][j] = f_i(SD_j)
        for (int i = 0; i < m; i++) { // 第 1 轮：各节点作为发起者
            long t0 = System.nanoTime(); // 计时
            sp.ks[i].dealing = DKG.deal(pairing, sp.gPow, t, i); // 采样多项式与承诺
            for (int j = 0; j < m; j++) share[i][j] = DKG.evalShare(sp.ks[i].dealing.coeffs, j + 1, sp.q); // 计算发给 KS_j 的份额
            dealNs[i] += System.nanoTime() - t0; // 累计
        } // 结束第 1 轮
        if (badDealer >= 0) share[badDealer][0] = share[badDealer][0].add(BigInteger.ONE).mod(sp.q); // 拜占庭发起者篡改发给 KS_0 的份额

        boolean[][] complaint = new boolean[m][m]; // complaint[j][i]：KS_j 投诉发起者 i
        for (int j = 0; j < m; j++) { // 第 2 轮：各节点验证收到的份额
            long t0 = System.nanoTime(); // 计时
            for (int i = 0; i < m; i++) { // 遍历发起者
                if (!DKG.verifyShare(pairing, sp.gPow, sp.ks[i].dealing.commits, j + 1, share[i][j])) { complaint[j][i] = true; sp.complaints++; } // 不一致则投诉
            } // 结束发起者循环
            verNs[j] += System.nanoTime() - t0; // 累计
        } // 结束第 2 轮
        sp.qual = new boolean[m]; // QUAL 标记
        for (int i = 0; i < m; i++) { // 投诉处理：被投诉的发起者公开份额
            sp.qual[i] = true; // 默认合格
            for (int j = 0; j < m; j++) { // 检查每条投诉
                if (!complaint[j][i]) continue; // 无投诉则跳过
                BigInteger revealed = (i == badDealer) ? share[i][j] : DKG.evalShare(sp.ks[i].dealing.coeffs, j + 1, sp.q); // 发起者公开的份额（恶意者公开错误值）
                if (DKG.verifyShare(pairing, sp.gPow, sp.ks[i].dealing.commits, j + 1, revealed)) share[i][j] = revealed; // 公开份额有效则采用
                else sp.qual[i] = false; // 否则取消资格
            } // 结束投诉循环
        } // 结束投诉处理
        List<Element[]> qualCommits = new ArrayList<>(); // QUAL 的承诺
        for (int i = 0; i < m; i++) if (sp.qual[i]) qualCommits.add(sp.ks[i].dealing.commits); // 收集合格承诺
        sp.P = new Element[m]; // 份额公钥
        for (int j = 0; j < m; j++) { // 第 3 轮：各节点导出份额与公开份额公钥
            long t0 = System.nanoTime(); // 计时
            BigInteger gj = BigInteger.ZERO; // γ_j 累加器
            for (int i = 0; i < m; i++) if (sp.qual[i]) gj = gj.add(share[i][j]); // 份额 γ_j = Σ_{i∈QUAL} f_i(SD_j)
            sp.ks[j].gamma = gj.mod(sp.q); // 保存份额
            Element Pj = DKG.publicKeyShare(pairing, qualCommits, j + 1); // 由承诺导出 P_j
            if (!sp.gPow.pow(sp.ks[j].gamma).isEqual(Pj)) throw new IllegalStateException("share/public-key mismatch at KS" + j); // 一致性自检
            verNs[j] += System.nanoTime() - t0; // 累计
            sp.P[j] = Pj; // 保存
        } // 结束第 3 轮
        sp.D = DKG.systemPublicKey(pairing, qualCommits); // 系统公钥 D = Π_{i∈QUAL} C_{i,0}
        for (KeyServer k : sp.ks) { k.D = sp.D; k.P = sp.P; } // 各节点保存公开参数
        double dealSum = 0, verSum = 0; // 求平均
        for (int i = 0; i < m; i++) { dealSum += dealNs[i]; verSum += verNs[i]; } // 累加
        sp.setupDealMsPerNode = dealSum / m / 1e6; // 每节点发起阶段平均时间
        sp.setupVerifyMsPerNode = verSum / m / 1e6; // 每节点验证阶段平均时间
        return sp; // 输出系统参数
    } // 结束 setup

    /** Agent service provider (data owner) state. 智能体服务提供者（数据拥有者）的状态。 */
    public static final class Agent { // 用户
        public String id; // 身份 ID
        public BigInteger a; // 用户秘密 a
        public Element A; // 用户承诺 A = g^a
        public BigInteger b; // 私钥 b
        public Element Z; // 验证公钥 Z = g^b
        public int[] S; // 重构所用的 KS 标识集合 S
        public Element[] B; // 对应 B_ξ
        public HomAuthCore.SigningKey sk; // 认证器签名材料
        public Element[] u; // 扇区生成元 U
        public byte[] uDigest; // U 的摘要
        public int blockBytes; // 块大小 L_b
        public int s; // 扇区数 s
    } // 结束 Agent

    /** Timing breakdown of AgentKeyGen. AgentKeyGen 的耗时分解。 */
    public static final class KeyGenStats { // 统计
        public double userMs; // 用户侧计算总时间（验证响应、重构 b、生成 U 与 PoP）
        public double userIssueMs; // 用户侧：计算 A、验证 t 个响应并重构 b 的时间
        public double userLocalMs; // 用户侧：生成扇区生成元 U 与 PoP 的时间（与 m、t 无关）
        public double ksMsPerNode; // 每个 KS 生成响应的计算时间
        public double registerMsPerNode; // 每个 KS 处理注册的计算时间
        public int valid; // 有效响应数
        public int registered; // 成功登记的 KS 数
    } // 结束 KeyGenStats

    /** Digest of the sector generators U = {u_k}. 扇区生成元集合 U 的摘要。 */
    public static byte[] digestU(Element[] u) { // 输入 U
        byte[][] parts = new byte[u.length][]; // 各元素字节
        for (int k = 0; k < u.length; k++) parts[k] = u[k].toBytes(); // 序列化
        return CryptoUtil.sha256(CryptoUtil.encode(parts)); // 规范编码后哈希
    } // 结束 digestU

    /**
     * User side of AgentKeyGen given the KS responses: verify each response with Eq. (13), keep the first t
     * valid ones, and reconstruct b and Z.
     * 已知 KS 响应时 AgentKeyGen 的用户侧计算：用式 (13) 验证每个响应，保留前 t 个有效响应，重构 b 与 Z。
     */
    public static Agent reconstruct(SystemParams sp, String id, BigInteger a, Element A, List<KeyServer.KeyGenResponse> resps, int blockBytes) { // resps 为收到的响应
        Pairing pairing = sp.pairing; // 配对
        BigInteger h1 = CryptoUtil.H1(pairing, id, A).toBigInteger(); // 身份绑定哈希 H1(ID, A)
        List<KeyServer.KeyGenResponse> valid = new ArrayList<>(); // 有效响应
        List<BigInteger> bShares = new ArrayList<>(); // 对应的 b_i
        for (KeyServer.KeyGenResponse r : resps) { // 逐个验证
            if (r == null) continue; // 无响应
            Element Pi = sp.P[r.sd - 1]; // 份额公钥 P_i
            Element W = Pi.duplicate().pow(a); // 共享 DH 值 P_i^a = A^{γ_i}
            BigInteger h2 = CryptoUtil.H2(pairing, id, W).toBigInteger(); // 用户侧份额掩码哈希 H2(ID, P_i^a)
            Element lhs = sp.gPow.pow(r.X); // 验证式左边 g^{X_i}
            Element rhs = r.B.duplicate().mul(Pi.duplicate().pow(h1)).mul(sp.gPow.pow(h2)); // 验证式右边 B_i · P_i^{H1} · g^{H2}
            if (!lhs.isEqual(rhs)) continue; // 公式 (13) 不成立则丢弃（检测恶意 KS）
            valid.add(r); // 记录有效响应
            bShares.add(r.X.subtract(h2).mod(sp.q)); // 有效份额 b_i = X_i − H2 mod q
            if (valid.size() == sp.t) break; // 收满 t 个即可
        } // 结束验证
        if (valid.size() < sp.t) return null; // 有效响应不足 t 个则失败
        Agent ag = new Agent(); // 新建用户
        ag.id = id; ag.a = a; ag.A = A; ag.blockBytes = blockBytes; // 基本字段
        ag.S = new int[sp.t]; ag.B = new Element[sp.t]; // 集合 S 与 B
        for (int i = 0; i < sp.t; i++) { ag.S[i] = valid.get(i).sd; ag.B[i] = valid.get(i).B; } // 填充
        BigInteger b = a; // 重构私钥 b = a + Σ ρ_ξ b_ξ
        for (int i = 0; i < sp.t; i++) b = b.add(CryptoUtil.lagrangeAtZero(pairing, ag.S, ag.S[i]).toBigInteger().multiply(bShares.get(i))); // 累加 ρ_ξ b_ξ
        ag.b = b.mod(sp.q); // 模 q
        ag.Z = sp.gPow.pow(ag.b).getImmutable(); // 验证公钥 Z = g^b
        return ag; // 返回（尚未生成扇区密钥）
    } // 结束 reconstruct

    /** Local derivation of the sector generators U = {u_k = g^{alpha_k}} for block size L_b. 本地生成块大小 L_b 对应的扇区生成元 U。 */
    public static void deriveSectorKeys(SystemParams sp, Agent ag, int blockBytes) { // 输入系统参数与用户
        ag.blockBytes = blockBytes; // 块大小
        ag.s = (blockBytes + sp.sectorBytes - 1) / sp.sectorBytes; // 扇区数 s = ceil(L_b / L_s)
        ag.sk = HomAuthCore.makeSigningKey(sp.pairing, ag.b, ag.Z, ag.s); // α_k 与 Z 表
        ag.u = HomAuthCore.sectorGenerators(sp.gPow, ag.sk.alpha); // 扇区生成元 u_k = g^{α_k}
        ag.uDigest = digestU(ag.u); // U 的摘要 dig(U)
    } // 结束 deriveSectorKeys

    /** Complete user-side AgentKeyGen: reconstruction followed by sector-key derivation. 完整的用户侧 AgentKeyGen：先重构私钥再生成扇区密钥。 */
    public static Agent finishKeygen(SystemParams sp, String id, BigInteger a, Element A, List<KeyServer.KeyGenResponse> resps, int blockBytes) { // 参数同 reconstruct
        Agent ag = reconstruct(sp, id, a, A, resps, blockBytes); // 验证响应并重构 b
        if (ag != null) deriveSectorKeys(sp, ag, blockBytes); // 生成 U
        return ag; // 返回
    } // 结束 finishKeygen

    /** Build the registration request with the proof of possession. 构造带 PoP 的注册请求。 */
    public static KeyServer.UserRegistration registration(SystemParams sp, Agent ag) { // 输入系统参数与用户
        KeyServer.UserRegistration reg = new KeyServer.UserRegistration(); // 新建请求
        reg.id = ag.id; reg.A = ag.A; reg.Z = ag.Z; reg.S = ag.S; reg.B = ag.B; reg.uDigest = ag.uDigest; reg.s = ag.s; // 填字段
        reg.pop = blsSign(sp, ag, CryptoUtil.DS_H3_POP, KeyServer.popMessage(ag.id, ag.A, ag.Z, ag.uDigest, ag.s)); // 私钥持有证明 PoP = H3(POP, ·)^b
        return reg; // 返回
    } // 结束 registration

    /** In-process AgentKeyGen with all m KS nodes (measures user and KS computation). 进程内 AgentKeyGen（测量用户与 KS 的计算时间）。 */
    public static Agent keygen(SystemParams sp, String id, int blockBytes, KeyGenStats st) { // st 可为 null
        BigInteger a; // 用户秘密 a
        do { a = sp.pairing.getZr().newRandomElement().toBigInteger(); } while (a.signum() == 0); // 用户秘密 a ∈ Z_q^*
        long t0 = System.nanoTime(); // 用户计时开始
        Element A = sp.gPow.pow(a).getImmutable(); // 用户承诺 A = g^a
        long userNs = System.nanoTime() - t0; // 用户计时
        List<KeyServer.KeyGenResponse> resps = new ArrayList<>(); // 响应列表
        long ksNs = 0; // KS 计时
        for (KeyServer k : sp.ks) { // 每个 KS 生成响应
            long t1 = System.nanoTime(); // 计时
            resps.add(k.keygen(id, A)); // 生成 <B_i, X_i>
            ksNs += System.nanoTime() - t1; // 累计
        } // 结束 KS 循环
        long t2 = System.nanoTime(); // 用户计时
        Agent ag = reconstruct(sp, id, a, A, resps, blockBytes); // 验证响应并重构 b
        if (ag == null) return null; // 失败
        long issueNs = userNs + (System.nanoTime() - t2); // 签发部分的用户计算时间
        long t4 = System.nanoTime(); // 本地计算计时
        deriveSectorKeys(sp, ag, blockBytes); // 生成 U
        KeyServer.UserRegistration reg = registration(sp, ag); // 私钥持有证明 PoP
        long localNs = System.nanoTime() - t4; // 本地计算时间
        userNs = issueNs + localNs; // 用户总时间
        long regNs = 0; int ok = 0; // 注册计时与成功数
        for (KeyServer k : sp.ks) { // 各 KS 处理注册
            long t3 = System.nanoTime(); // 计时
            if (k.registerUser(reg)) ok++; // 登记
            regNs += System.nanoTime() - t3; // 累计
        } // 结束注册
        if (ok < sp.t) return null; // 少于 t 个节点登记则失败
        if (st != null) { // 输出统计
            st.userMs = userNs / 1e6; st.userIssueMs = issueNs / 1e6; st.userLocalMs = localNs / 1e6; // 用户侧耗时
            st.ksMsPerNode = ksNs / 1e6 / sp.m; st.registerMsPerNode = regNs / 1e6 / sp.m; // KS 侧每节点耗时
            st.valid = sp.t; st.registered = ok; // 计数
        } // 结束统计
        return ag; // 返回用户
    } // 结束 keygen

    /** Canonical block identifier <ID, A, name, ver, j>. 规范块标识 <ID, A, name, ver, j>。 */
    public static byte[] blockDigest(String id, Element A, String name, int ver, int j) { // 输入标识字段
        return CryptoUtil.h3Digest(CryptoUtil.DS_H3_BLK, CryptoUtil.encode(CryptoUtil.utf8(id), A.toBytes(), CryptoUtil.utf8(name), // 字段 ID、A、name
                CryptoUtil.intToBytes(ver), CryptoUtil.intToBytes(j))); // 字段 ver、j
    } // 结束 blockDigest

    /** Outsourced package (F, Phi, tag). 外包数据包 (F, Φ, tag)。 */
    public static final class Outsourced { // 外包包
        public MemoryFile file; // 编码后的文件
        public Element[] tags; // 认证器集合 Φ
        public KeyServer.FileTag tag; // 已签名文件标签
    } // 结束 Outsourced

    /** MemAuth: encode F, compute all authenticators (parallel) and sign the file tag. MemAuth：编码文件、并行计算全部认证器并签名文件标签。 */
    public static Outsourced memAuth(SystemParams sp, Agent ag, String name, int ver, byte[] data) throws Exception { // data 为记忆文件字节
        Outsourced o = new Outsourced(); // 新建外包包
        o.file = new MemoryFile(data, ag.blockBytes, sp.sectorBytes); // 字节到有限域编码
        byte[][] dg = new byte[o.file.n][]; // 各块 H3 输入摘要
        for (int j = 0; j < o.file.n; j++) dg[j] = blockDigest(ag.id, ag.A, name, ver, j); // 绑定所有者、文件、版本、下标
        o.tags = HomAuthCore.tagBlocks(sp.pairing, ag.sk, o.file, dg); // 认证器 T_j = (H_j Π u_k^{m_jk})^b
        KeyServer.FileTag tag = new KeyServer.FileTag(); // 文件标签
        tag.id = ag.id; tag.A = ag.A; tag.name = name; tag.ver = ver; tag.n = o.file.n; tag.s = o.file.s; // 元数据
        tag.len = data.length; tag.blockBytes = ag.blockBytes; // 文件长度与块大小
        tag.sig = blsSign(sp, ag, CryptoUtil.DS_H3_TAG, CryptoUtil.encode(tag.meta(), ag.Z.toBytes())); // 元数据签名 Sig = H3(TAG, <meta, Z>)^b
        o.tag = tag; // 保存
        return o; // 返回
    } // 结束 memAuth

    /** BLS signature H3(domain, msg)^b = P^{h b}. BLS 签名 H3(domain,msg)^b = P^{h·b}。 */
    public static Element blsSign(SystemParams sp, Agent ag, String domain, byte[] msg) { // 输入系统参数、用户、消息
        return CryptoUtil.mapToCurveNoCofactor(sp.pairing, CryptoUtil.h3Digest(domain, msg)).mul(ag.sk.hb).getImmutable(); // 标量乘 P^{h·b}
    } // 结束 blsSign

    /** Register a file tag at all KS nodes; returns the number of accepting nodes. 在全部 KS 登记文件标签，返回接受的节点数。 */
    public static int registerFile(SystemParams sp, KeyServer.FileTag tag) { // 输入标签
        int ok = 0; // 计数
        for (KeyServer k : sp.ks) if (k.registerFile(tag)) ok++; // 逐节点登记
        return ok; // 返回
    } // 结束 registerFile

    /** Auditor view of a registered file. 审计方对已登记文件的视图。 */
    public static final class AuditContext { // 审计上下文
        public KeyServer.UserRecord user; // 门限确认的用户记录
        public KeyServer.FileTag tag; // 门限确认的最新文件标签
        public HomAuthCore.PublicKey pk; // 公钥与一次性预计算
    } // 结束 AuditContext

    /**
     * TPA fetches the user record and latest file tag, accepting a value only if at least t KS nodes return it,
     * and checks the published sector generators against the registered digest.
     * TPA 获取用户记录与最新文件标签：只有至少 t 个 KS 返回相同值时才接受；并用登记的摘要核对公布的扇区生成元。
     */
    public static AuditContext tpaFetch(SystemParams sp, String id, String name, Element[] uPublished, HomAuthCore.PublicKey cachedPk) throws Exception { // cachedPk 为已有的预计算（可为 null）
        List<KeyServer.UserRecord> urs = new ArrayList<>(); // 用户记录答复
        List<KeyServer.FileTag> fts = new ArrayList<>(); // 文件标签答复
        for (KeyServer k : sp.ks) { urs.add(k.queryUser(id)); fts.add(k.queryFile(id, name)); } // 查询全部节点
        KeyServer.UserRecord ur = null; // 门限一致的用户记录
        for (KeyServer.UserRecord cand : urs) { // 找出出现至少 t 次的记录
            if (cand == null) continue; // 跳过空答复
            int cnt = 0; for (KeyServer.UserRecord o : urs) if (cand.sameAs(o)) cnt++; // 统计相同答复数
            if (cnt >= sp.t) { ur = cand; break; } // 达到门限
        } // 结束查找
        KeyServer.FileTag ft = null; // 门限一致的文件标签
        for (KeyServer.FileTag cand : fts) { // 同上
            if (cand == null) continue; // 跳过
            int cnt = 0; for (KeyServer.FileTag o : fts) if (cand.sameAs(o)) cnt++; // 统计
            if (cnt >= sp.t) { ft = cand; break; } // 达到门限
        } // 结束查找
        if (ur == null || ft == null) return null; // 无法获得门限一致的元数据
        if (!java.util.Arrays.equals(digestU(uPublished), ur.uDigest)) return null; // U 与登记摘要不符
        AuditContext ctx = new AuditContext(); // 新建上下文
        ctx.user = ur; ctx.tag = ft; // 保存记录
        ctx.pk = (cachedPk != null) ? cachedPk : HomAuthCore.makePublicKey(sp.pairing, ur.Z, uPublished); // 一次性预计算 Y_k 与 Z 的配对表
        return ctx; // 返回
    } // 结束 tpaFetch

    /** H3 input digests of the challenged blocks under the registered (ID, A, name, ver). 按登记的 (ID, A, name, ver) 计算被挑战块的 H3 输入摘要。 */
    public static byte[][] challengeDigests(AuditContext ctx, HomAuthCore.Challenge ch) { // 输入上下文与挑战
        byte[][] dg = new byte[ch.idx.length][]; // 输出
        for (int i = 0; i < ch.idx.length; i++) dg[i] = blockDigest(ctx.user.id, ctx.user.A, ctx.tag.name, ctx.tag.ver, ch.idx[i]); // 使用最新登记版本
        return dg; // 返回
    } // 结束 challengeDigests

    /** TPA challenge. TPA 生成挑战。 */
    public static HomAuthCore.Challenge challenge(SystemParams sp, int n, int c, Random rnd) { // n 块数，c 挑战数
        return HomAuthCore.challenge(sp.pairing, n, c, rnd); // 调用共享引擎
    } // 结束 challenge

    /** Cloud ProofGen with random masking. 云端生成带随机掩码的证明。 */
    public static HomAuthCore.MaskedProof proofGen(SystemParams sp, HomAuthCore.PublicKey pk, Outsourced o, HomAuthCore.Challenge ch, boolean parallel) throws Exception { // pk 提供 Y_k
        return HomAuthCore.proveMasked(sp.pairing, pk, o.file, o.tags, ch, parallel); // 调用共享引擎
    } // 结束 proofGen

    /** TPA ProofVerify: R * e(T^gamma, g) == e(C_H^gamma * prod u_k^{mu_k}, Z). TPA 验证证明。 */
    public static boolean proofVerify(SystemParams sp, AuditContext ctx, HomAuthCore.Challenge ch, HomAuthCore.MaskedProof pr) { // 输入上下文、挑战、证明
        return HomAuthCore.verifyMasked(sp.pairing, sp.eg, ctx.pk, challengeDigests(ctx, ch), ch, pr); // 调用共享引擎
    } // 结束 proofVerify

    /** BatchVerify over several agents/files. 对多个智能体/文件做批量验证。 */
    public static boolean batchVerify(SystemParams sp, List<AuditContext> ctxs, List<HomAuthCore.Challenge> chs, List<HomAuthCore.MaskedProof> prs) { // 三个列表等长
        List<HomAuthCore.BatchItem> items = new ArrayList<>(); // 批量项
        for (int i = 0; i < ctxs.size(); i++) { // 组装
            HomAuthCore.BatchItem it = new HomAuthCore.BatchItem(); // 新建项
            it.pk = ctxs.get(i).pk; it.ch = chs.get(i); it.pr = prs.get(i); // 公钥、挑战、证明
            it.digests = challengeDigests(ctxs.get(i), chs.get(i)); // 摘要
            items.add(it); // 加入
        } // 结束组装
        return HomAuthCore.batchVerifyMasked(sp.pairing, sp.eg, items); // 调用共享引擎
    } // 结束 batchVerify

    /** Challenge size c(|idx| + |Z_q|) in bytes. 挑战消息字节数 c(|idx|+|Z_q|)。 */
    public static int challengeBytes(Pairing p, int c) { return c * (4 + HomAuthCore.zrBytes(p)); } // 4 字节下标 + 系数

    /** Proof size s|Z_q| + |G| + |G_T| in bytes. 证明字节数 s|Z_q| + |G| + |G_T|。 */
    public static int proofBytes(Pairing p, int s) { return s * HomAuthCore.zrBytes(p) + HomAuthCore.gBytes(p) + HomAuthCore.gtBytes(p); } // 常数级（与 c 无关）

    /** Server-side authenticator storage n|G| in bytes. 云端认证器存储 n|G| 字节。 */
    public static long storageBytes(Pairing p, int n) { return (long) n * HomAuthCore.gBytes(p); } // 每块一个群元素
} // 结束 OurScheme
