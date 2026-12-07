package hpcc.scheme; // 方案实现所在包

import hpcc.util.CryptoUtil; // 哈希到群、H4 等
import hpcc.util.MultiExp; // Pippenger 多重幂
import hpcc.util.Parallel; // 共享线程池
import it.unisa.dia.gas.jpbc.Element; // 群/域元素
import it.unisa.dia.gas.jpbc.ElementPowPreProcessing; // 固定底数幂预计算表
import it.unisa.dia.gas.jpbc.Field; // 群
import it.unisa.dia.gas.jpbc.Pairing; // 双线性配对
import it.unisa.dia.gas.jpbc.PairingPreProcessing; // 固定参数配对预计算

import java.math.BigInteger; // 大整数
import java.util.ArrayList; // 列表
import java.util.IdentityHashMap; // 按公钥对象分组（批量验证）
import java.util.List; // 列表接口
import java.util.Map; // 映射接口

/**
 * Sector-based homomorphic authenticators (Shacham-Waters style) with optional random masking
 * (Wang et al. style). Arithmetic engine of OurScheme.
 * 基于扇区的同态认证器（Shacham–Waters 风格），可选随机掩码（Wang 等人风格）。
 * 本类是本系统方案的算术引擎。
 *
 * Authenticator: T_j = (H_j * prod_k u_k^{m_jk})^b, where H_j = H3(domain, block-identifier_j).
 * 认证器：T_j = (H_j · Π_k u_k^{m_jk})^b，其中 H_j = H3(域标识, 第 j 块的标识串)。
 * Masked proof: mu_k = r_k + gamma * mu'_k, R = e(prod_k u_k^{r_k}, Z), gamma = H4(R).
 * 掩码证明：μ_k = r_k + γ·μ'_k，R = e(Π_k u_k^{r_k}, Z)，γ = H4(R)。
 * Verification: R * e(T, g)^gamma == e(C_H, Z)^gamma * prod_k Y_k^{mu_k}, Y_k = e(u_k, Z),
 * the algebraically equivalent fast form of R * e(T^gamma, g) == e(C_H^gamma * prod_k u_k^{mu_k}, Z).
 * 验证：R·e(T,g)^γ == e(C_H,Z)^γ · Π_k Y_k^{μ_k}，其中 Y_k = e(u_k,Z)；
 * 它与定义式 R·e(T^γ,g) == e(C_H^γ·Π_k u_k^{μ_k}, Z) 代数等价（利用双线性性在 G_T 中计算以提速）
 * ——即「审计任务中心」页五步流程第④步 ProofVerify 的判定等式。
 */
public final class HomAuthCore { // 共享引擎
    private HomAuthCore() {} // 禁止实例化

    /** Secret material of a data owner. 数据拥有者的秘密材料。 */
    public static final class SigningKey { // 签名私钥
        public BigInteger b; // 私钥 b ∈ Z_q
        public BigInteger hb; // h·b：P^{h·b} = H3(·)^b，合并清余因子与求幂
        public BigInteger[] alpha; // α_k：u_k = g^{α_k} 的离散对数（仅拥有者知道）
        public ElementPowPreProcessing zPow; // 固定底数 Z 的预计算表（Z^{Σ α_k m_jk} = (Π u_k^{m_jk})^b）
    } // 结束 SigningKey

    /** Public verification material. 公开验证材料。 */
    public static final class PublicKey { // 公钥
        public Element Z; // 验证公钥 Z = g^b
        public Element[] u; // 扇区生成元 u_1..u_s
        public Element[] Y; // Y_k = e(u_k, Z) ∈ G_T（一次性预计算，云端与 TPA 都可计算）
        public PairingPreProcessing eZ; // 对固定参数 Z 的配对预计算
        public int s() { return u.length; } // 扇区数 s
    } // 结束 PublicKey

    /** Challenge {(j, v_j)}. 挑战 {(j, v_j)}。 */
    public static final class Challenge { // 挑战
        public int[] idx; // 被挑战的块下标集合 I
        public BigInteger[] v; // 随机系数 v_j ∈ Z_q^*
    } // 结束 Challenge

    /** Masked proof <{mu_k}, T, R>. 掩码证明 <{μ_k}, T, R>。 */
    public static final class MaskedProof { // 掩码证明
        public BigInteger[] mu; // 掩码后的线性组合 μ_k
        public Element T; // 聚合认证器 T = Π T_j^{v_j}
        public Element R; // 掩码承诺 R ∈ G_T
    } // 结束 MaskedProof

    /** Unmasked proof <{mu'_k}, T>. 不带掩码的证明 <{μ'_k}, T>。 */
    public static final class PlainProof { // 普通证明
        public BigInteger[] mu; // 线性组合 μ'_k = Σ v_j m_jk
        public Element T; // 聚合认证器
    } // 结束 PlainProof

    /** Generate a key pair with s sector generators (b is given; alpha_k sampled here). 生成含 s 个扇区生成元的密钥材料（b 已给定，α_k 在此采样）。 */
    public static SigningKey makeSigningKey(Pairing pairing, BigInteger b, Element Z, int s) { // Z 须等于 g^b
        SigningKey sk = new SigningKey(); // 新建私钥对象
        sk.b = b; // 保存 b
        sk.hb = CryptoUtil.cofactor().multiply(b); // 合并指数 h·b
        sk.alpha = new BigInteger[s]; // α 数组
        for (int k = 0; k < s; k++) sk.alpha[k] = pairing.getZr().newRandomElement().toBigInteger(); // 采样 α_k ∈ Z_q
        sk.zPow = Z.getElementPowPreProcessing(); // Z 的固定底数表
        return sk; // 返回
    } // 结束 makeSigningKey

    /** u_k = g^{alpha_k}. 计算 u_k = g^{α_k}。 */
    public static Element[] sectorGenerators(ElementPowPreProcessing gPow, BigInteger[] alpha) { // gPow 为 g 的固定底数表
        Element[] u = new Element[alpha.length]; // 输出
        for (int k = 0; k < alpha.length; k++) u[k] = gPow.pow(alpha[k]).getImmutable(); // 扇区生成元 u_k = g^{α_k}
        return u; // 返回
    } // 结束 sectorGenerators

    /** One-time public precomputation: Y_k = e(u_k, Z) and the pairing table of Z. 一次性公开预计算：Y_k = e(u_k, Z) 以及 Z 的配对预计算表。 */
    public static PublicKey makePublicKey(Pairing pairing, Element Z, Element[] u) throws Exception { // Z 与 u 均为公开值
        PublicKey pk = new PublicKey(); // 新建公钥
        pk.Z = Z.getImmutable(); // 保存 Z
        pk.u = u; // 保存 u
        pk.Y = new Element[u.length]; // Y 数组
        Parallel.forRange(u.length, k -> pk.Y[k] = pairing.pairing(u[k], Z).getImmutable()); // 并行计算 s 次配对
        pk.eZ = pairing.getPairingPreProcessingFromElement(Z); // Z 的配对预计算
        return pk; // 返回
    } // 结束 makePublicKey

    /**
     * Tag generation T_j = P_j^{h b} * Z^{sum_k alpha_k m_jk} = (H_j * prod_k u_k^{m_jk})^b, in parallel over blocks.
     * 并行生成认证器：T_j = P_j^{h·b} · Z^{Σ_k α_k m_jk} = (H_j · Π_k u_k^{m_jk})^b。
     * digests[j] is the H3 input digest for block j (scheme-specific block identifier).
     * digests[j] 为第 j 块的 H3 输入摘要（由各方案自己的块标识串决定）。
     */
    public static Element[] tagBlocks(Pairing pairing, SigningKey sk, MemoryFile f, byte[][] digests) throws Exception { // f 为已编码文件
        BigInteger q = pairing.getZr().getOrder(); // 群阶 q
        Element[] tags = new Element[f.n]; // 认证器数组
        Parallel.forRange(f.n, j -> { // 按块并行
            Element P = CryptoUtil.mapToCurveNoCofactor(pairing, digests[j]); // 映射到曲线（未清余因子）
            BigInteger ex = BigInteger.ZERO; // 累加 Σ α_k m_jk
            for (int k = 0; k < f.s; k++) ex = ex.add(sk.alpha[k].multiply(f.sector(j, k))); // 逐扇区累加
            ex = ex.mod(q); // 模 q 约减
            Element T = P.mul(sk.hb); // P^{h·b} = H_j^b（JPBC 中曲线点 mul(BigInteger) 为标量乘）
            T.mul(sk.zPow.pow(ex)); // 乘以 Z^{Σ α_k m_jk}
            tags[j] = T.getImmutable(); // 保存 T_j
        }); // 结束并行
        return tags; // 返回全部认证器
    } // 结束 tagBlocks

    /** Random challenge: c distinct indices out of n and nonzero coefficients. 随机挑战：从 n 块中无放回抽取 c 个下标并生成非零系数。 */
    public static Challenge challenge(Pairing pairing, int n, int c, java.util.Random rnd) { // rnd 仅用于抽取下标
        c = Math.min(c, n); // 挑战数不超过块数
        Challenge ch = new Challenge(); // 新建挑战
        ch.idx = new int[c]; // 下标
        ch.v = new BigInteger[c]; // 系数
        boolean[] used = new boolean[n]; // 去重标记
        int filled = 0; // 已选数
        while (filled < c) { // 直到选满
            int j = rnd.nextInt(n); // 均匀随机下标
            if (used[j]) continue; // 重复则重选
            used[j] = true; // 标记已选
            ch.idx[filled] = j; // 记录下标
            BigInteger v; // 系数
            do { v = pairing.getZr().newRandomElement().toBigInteger(); } while (v.signum() == 0); // 随机系数 v_j ∈ Z_q^*（SecureRandom）
            ch.v[filled++] = v; // 记录系数
        } // 结束抽样
        return ch; // 返回挑战
    } // 结束 challenge

    /** mu'_k = sum_{j in I} v_j m_jk mod q. 计算线性组合 μ'_k = Σ_{j∈I} v_j m_jk mod q。 */
    public static BigInteger[] linearCombination(MemoryFile f, Challenge ch, BigInteger q) { // f 为云端存储的文件
        BigInteger[] mu = new BigInteger[f.s]; // 输出
        for (int k = 0; k < f.s; k++) mu[k] = BigInteger.ZERO; // 初始化为 0
        for (int i = 0; i < ch.idx.length; i++) { // 遍历被挑战块
            BigInteger[] m = f.sectors(ch.idx[i]); // 读取并解析该块的全部扇区
            for (int k = 0; k < f.s; k++) if (m[k].signum() != 0) mu[k] = mu[k].add(ch.v[i].multiply(m[k])); // 累加 v_j·m_jk
        } // 结束块循环
        for (int k = 0; k < f.s; k++) mu[k] = mu[k].mod(q); // 统一模 q
        return mu; // 返回
    } // 结束 linearCombination

    /** T = prod_{j in I} T_j^{v_j} (Pippenger). 聚合认证器 T = Π_{j∈I} T_j^{v_j}（Pippenger 多重幂）。 */
    public static Element aggregateTags(Pairing pairing, Element[] tags, Challenge ch, boolean parallel) throws Exception { // parallel 是否并行
        Element[] bases = new Element[ch.idx.length]; // 底数
        for (int i = 0; i < ch.idx.length; i++) bases[i] = tags[ch.idx[i]]; // 取被挑战块的认证器
        return parallel ? MultiExp.multiExpParallel(pairing.getG1(), bases, ch.v, Parallel.threads()) // 并行版本
                        : MultiExp.multiExp(pairing.getG1(), bases, ch.v); // 串行版本
    } // 结束 aggregateTags

    /** Unmasked proof generation. 生成不带掩码的证明。 */
    public static PlainProof provePlain(Pairing pairing, MemoryFile f, Element[] tags, Challenge ch, boolean parallel) throws Exception { // 输入文件、认证器、挑战
        PlainProof pr = new PlainProof(); // 新建证明
        pr.mu = linearCombination(f, ch, pairing.getZr().getOrder()); // 线性组合 μ'_k
        pr.T = aggregateTags(pairing, tags, ch, parallel).getImmutable(); // 聚合认证器 T
        return pr; // 返回
    } // 结束 provePlain

    /** Masked proof generation (privacy against an honest-but-curious auditor). 生成掩码证明（抵御诚实但好奇的审计方）。 */
    public static MaskedProof proveMasked(Pairing pairing, PublicKey pk, MemoryFile f, Element[] tags, Challenge ch, boolean parallel) throws Exception { // pk 提供 Y_k
        BigInteger q = pairing.getZr().getOrder(); // 群阶
        BigInteger[] muPrime = linearCombination(f, ch, q); // 线性组合 μ'_k
        Element T = aggregateTags(pairing, tags, ch, parallel); // 聚合认证器 T
        BigInteger[] r = new BigInteger[f.s]; // 掩码 r_k
        for (int k = 0; k < f.s; k++) r[k] = pairing.getZr().newRandomElement().toBigInteger(); // 随机采样掩码 r_k ←R Z_q
        Element R = MultiExp.multiExp(pairing.getGT(), pk.Y, r); // 掩码承诺 R = Π Y_k^{r_k} = e(Π u_k^{r_k}, Z)
        BigInteger gamma = CryptoUtil.H4(pairing, R).toBigInteger(); // 掩码挑战 γ = H4(R)
        MaskedProof pr = new MaskedProof(); // 新建证明
        pr.mu = new BigInteger[f.s]; // μ 数组
        for (int k = 0; k < f.s; k++) pr.mu[k] = r[k].add(gamma.multiply(muPrime[k])).mod(q); // 掩码响应 μ_k = r_k + γ μ'_k mod q
        pr.T = T.getImmutable(); // 保存 T
        pr.R = R.getImmutable(); // 保存 R
        return pr; // 返回
    } // 结束 proveMasked

    /** C_H = prod_{j in I} H_j^{e_j} computed as (prod_j P_j^{e_j})^h (one cofactor clearing). 计算 C_H = Π H_j^{e_j}：先对未清余因子的点做多重幂，再统一乘以余因子 h。 */
    public static Element hashAggregate(Pairing pairing, byte[][] digests, BigInteger[] exps) { // digests 与 exps 等长
        Element[] P = new Element[digests.length]; // 未清余因子的点
        for (int i = 0; i < digests.length; i++) P[i] = CryptoUtil.mapToCurveNoCofactor(pairing, digests[i]); // 逐个映射到曲线
        Element X = MultiExp.multiExp(pairing.getG1(), P, exps); // 多重幂 X = Π P_j^{e_j}
        return X.mul(CryptoUtil.cofactor()); // 清余因子得到 C_H = X^h
    } // 结束 hashAggregate

    /** Subgroup membership: T in G (T^q = O) and R in G_T (R^q = 1). 子群成员检查：T ∈ G 且 R ∈ G_T。 */
    static boolean inG(Pairing pairing, Element T) { // T 为待检查的曲线点
        return !T.isZero() && T.duplicate().pow(pairing.getZr().getOrder()).isZero(); // 非无穷远点且 q·T = O
    } // 结束 inG

    static boolean inGT(Pairing pairing, Element R) { // R 为待检查的目标群元素
        return R.duplicate().pow(pairing.getZr().getOrder()).isOne(); // 成员检查 R^q = 1
    } // 结束 inGT

    /** Verify a masked proof. 验证掩码证明。 */
    public static boolean verifyMasked(Pairing pairing, PairingPreProcessing eg, PublicKey pk, byte[][] chalDigests, Challenge ch, MaskedProof pr) { // eg 为 g 的配对预计算
        if (pr.mu.length != pk.s() || !inG(pairing, pr.T) || !inGT(pairing, pr.R)) return false; // 格式与成员检查
        BigInteger gamma = CryptoUtil.H4(pairing, pr.R).toBigInteger(); // 掩码挑战 γ = H4(R)
        Element CH = hashAggregate(pairing, chalDigests, ch.v); // 哈希聚合值 C_H = Π H_j^{v_j}
        Element lhs = eg.pairing(pr.T).pow(gamma).mul(pr.R); // 左边：R · e(T, g)^γ
        Element rhs = pk.eZ.pairing(CH).pow(gamma) // 配对项 e(C_H, Z)^γ
                .mul(MultiExp.multiExp(pairing.getGT(), pk.Y, pr.mu)); // 乘以 Π Y_k^{μ_k}
        return lhs.isEqual(rhs); // 相等则接受
    } // 结束 verifyMasked

    /** Verify an unmasked proof: e(T, g) == e(C_H, Z) * prod_k Y_k^{mu_k}. 验证普通证明：e(T,g) == e(C_H,Z)·Π Y_k^{μ_k}。 */
    public static boolean verifyPlain(Pairing pairing, PairingPreProcessing eg, PublicKey pk, byte[][] chalDigests, Challenge ch, PlainProof pr) { // 参数同上
        if (pr.mu.length != pk.s() || !inG(pairing, pr.T)) return false; // 格式与成员检查
        Element CH = hashAggregate(pairing, chalDigests, ch.v); // 哈希聚合值 C_H
        Element lhs = eg.pairing(pr.T); // 左边 e(T, g)
        Element rhs = pk.eZ.pairing(CH).mul(MultiExp.multiExp(pairing.getGT(), pk.Y, pr.mu)); // 右边 e(C_H, Z)·Π Y_k^{μ_k}
        return lhs.isEqual(rhs); // 比较
    } // 结束 verifyPlain

    /** One item of a batch audit. 批量审计中的一项。 */
    public static final class BatchItem { // 批量项
        public PublicKey pk; // 所属数据拥有者公钥（同一公钥的项会共享 G_T 多重幂与一次配对）
        public byte[][] digests; // 被挑战块的 H3 输入摘要
        public Challenge ch; // 挑战
        public MaskedProof pr; // 证明
    } // 结束 BatchItem

    /**
     * Batch verification with random weights w_i (small-exponent test, error 1/q):
     * prod_i R_i^{w_i} * e(prod_i T_i^{gamma_i w_i}, g) == prod_owner e(C_owner, Z) * prod_k Y_k^{sum_i w_i mu_ik}.
     * 使用随机权重 w_i 的批量验证（小指数测试，错误概率 1/q）：
     * Π_i R_i^{w_i} · e(Π_i T_i^{γ_i w_i}, g) == Π_{拥有者} e(C_owner, Z) · Π_k Y_k^{Σ_i w_i μ_ik}。
     */
    public static boolean batchVerifyMasked(Pairing pairing, PairingPreProcessing eg, List<BatchItem> items) { // items 为多个智能体/文件的证明
        BigInteger q = pairing.getZr().getOrder(); // 群阶
        int K = items.size(); // 项数
        Element[] Rs = new Element[K]; // 各 R_i
        BigInteger[] ws = new BigInteger[K]; // 各权重 w_i
        Element[] Ts = new Element[K]; // 各 T_i
        BigInteger[] tExp = new BigInteger[K]; // 各 γ_i w_i
        Map<PublicKey, List<Integer>> groups = new IdentityHashMap<>(); // 按公钥分组
        BigInteger[] gammas = new BigInteger[K]; // 各 γ_i
        for (int i = 0; i < K; i++) { // 遍历各项
            BatchItem it = items.get(i); // 第 i 项
            if (it.pr.mu.length != it.pk.s() || !inG(pairing, it.pr.T) || !inGT(pairing, it.pr.R)) return false; // 格式与成员检查
            gammas[i] = CryptoUtil.H4(pairing, it.pr.R).toBigInteger(); // 份额 γ_i 或挑战 γ_i
            ws[i] = pairing.getZr().newRandomElement().toBigInteger(); // 随机权重 w_i
            Rs[i] = it.pr.R; // 记录 R_i
            Ts[i] = it.pr.T; // 记录 T_i
            tExp[i] = gammas[i].multiply(ws[i]).mod(q); // 乘积 γ_i w_i
            groups.computeIfAbsent(it.pk, x -> new ArrayList<>()).add(i); // 分组
        } // 结束遍历
        Element lhs = MultiExp.multiExp(pairing.getGT(), Rs, ws) // 累乘 Π R_i^{w_i}
                .mul(eg.pairing(MultiExp.multiExp(pairing.getG1(), Ts, tExp))); // 乘以 e(Π T_i^{γ_i w_i}, g)
        Element rhs = pairing.getGT().newOneElement(); // 右边累乘器
        for (Map.Entry<PublicKey, List<Integer>> e : groups.entrySet()) { // 对每个数据拥有者
            PublicKey pk = e.getKey(); // 公钥
            List<Integer> ids = e.getValue(); // 属于该拥有者的项
            int total = 0; // 该组被挑战块总数
            for (int i : ids) total += items.get(i).digests.length; // 统计
            byte[][] dg = new byte[total][]; // 合并后的摘要
            BigInteger[] ex = new BigInteger[total]; // 合并后的指数 v_ij γ_i w_i
            BigInteger[] muAgg = new BigInteger[pk.s()]; // 加权和 Σ_i w_i μ_ik
            for (int k = 0; k < pk.s(); k++) muAgg[k] = BigInteger.ZERO; // 初始化
            int pos = 0; // 写入位置
            for (int i : ids) { // 合并本组各项
                BatchItem it = items.get(i); // 第 i 项
                for (int x = 0; x < it.digests.length; x++) { // 各被挑战块
                    dg[pos] = it.digests[x]; // 摘要
                    ex[pos++] = it.ch.v[x].multiply(tExp[i]).mod(q); // 指数 v_ij·γ_i·w_i mod q
                } // 结束块循环
                for (int k = 0; k < pk.s(); k++) muAgg[k] = muAgg[k].add(ws[i].multiply(it.pr.mu[k])); // 累加 w_i μ_ik
            } // 结束项循环
            for (int k = 0; k < pk.s(); k++) muAgg[k] = muAgg[k].mod(q); // 模 q
            Element CH = hashAggregate(pairing, dg, ex); // 合并后的 C_owner（只清一次余因子）
            rhs.mul(pk.eZ.pairing(CH)).mul(MultiExp.multiExp(pairing.getGT(), pk.Y, muAgg)); // 乘入 e(C_owner, Z)·Π Y_k^{Σ w_i μ_ik}
        } // 结束分组循环
        return lhs.isEqual(rhs); // 比较
    } // 结束 batchVerifyMasked

    /** Serialized size of a big integer in Z_q (fixed-length). Z_q 元素的定长序列化字节数。 */
    public static int zrBytes(Pairing pairing) { return pairing.getZr().getLengthInBytes(); } // Z_q 元素字节数 |Z_q|

    /** Serialized size of a G element (uncompressed). G 元素（未压缩）的序列化字节数。 */
    public static int gBytes(Pairing pairing) { return pairing.getG1().getLengthInBytes(); } // G 元素字节数 |G|

    /** Serialized size of a G_T element. G_T 元素的序列化字节数。 */
    public static int gtBytes(Pairing pairing) { return pairing.getGT().getLengthInBytes(); } // G_T 元素字节数 |G_T|
} // 结束 HomAuthCore
