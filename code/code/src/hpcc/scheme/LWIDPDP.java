package hpcc.scheme; // 对比方案复现所在包

import hpcc.util.CryptoUtil; // 哈希与字节工具
import hpcc.util.MultiExp; // Pippenger 多重幂（与本系统方案相同的通用优化）
import hpcc.util.Parallel; // 共享线程池
import it.unisa.dia.gas.jpbc.Element; // 群/域元素
import it.unisa.dia.gas.jpbc.ElementPowPreProcessing; // 固定底数表
import it.unisa.dia.gas.jpbc.Pairing; // 双线性配对
import it.unisa.dia.gas.jpbc.PairingPreProcessing; // 配对预计算

import java.math.BigInteger; // 大整数
import java.nio.charset.StandardCharsets; // UTF-8 编码
import java.security.SecureRandom; // 线程本地安全随机数
import java.util.Arrays; // 数组比较
import java.util.Random; // 挑战下标抽样

/**
 * LW-IDPDP (Rabaninejad, Ahmadian Attari, Rajabzadeh Asaar, Aref, JISA 51 (2020) 102454), implemented step by step
 * after the original LW-IDPDP specification. The original scheme uses an additive group G (aP); here G is
 * written multiplicatively (P^a). Baseline for the comparison datasets kept in data/exp3 (not shown in the UI).
 * LW-IDPDP（Rabaninejad 等，JISA 51 (2020) 102454）对比基线方案的复现，逐步对应原方案规格；对比实验数据
 * 保存在 data/exp3（系统页面未展示）。原方案 G 为加法群（aP），这里写成乘法形式（P^a）。
 *
 * Algorithms (LW-IDPDP notation -> code):
 * 算法对应关系（LW-IDPDP 原方案记号 -> 代码）：
 *   Setup:   msk = beta, mpk = beta P                                     -> setup()
 *   PIDGen:  PID1 = alpha P, PID2 = ID xor H(alpha mpk)                   -> pidGen()
 *   Extract: ID = PID2 xor H(beta PID1); R = rP; x = r + beta h(PID1||PID2||R)   -> extract()
 *   TagGen:  offline W_i = w_i P, zeta_i = h(Fname||i||W_i); online s_i = x (m_i + zeta_i) + w_i mod q
 *            -> tagGenOffline() / tagGenOnline()
 *   Server tag check, Eq. (3)                                             -> serverCheckTags()
 *   Challenge: c-element subset J and y_j in Z_q                          -> challenge()
 *   ProofGen: mu = sum y_j m_j, varsigma = sum y_j s_j, proof = (mu, varsigma, {W_j})   -> proofGen()
 *   ProofVerify: zeta = h(PID1||PID2||R), h' = sum y_j zeta_j, W = sum y_j W_j, Eq. (4)  -> proofVerify()
 *
 * Two points where the implementation has to make a choice (handled in this system as follows):
 * 实现中必须作出选择的两处（本系统的处理方式如下）：
 * (1) The original Eqs. (3)-(5) pair with PID1 = alpha P, but the tag s_i uses x only; the derivation in Eq. (5) is
 *     correct up to e(P, (R + zeta mpk)(m_i + zeta_i)) e(W_i, P) and then replaces P by PID1, which does not hold.
 *     We keep TagGen exactly as in the original scheme and verify with P in place of PID1, i.e.
 *       Eq. (3): e(s_i P, P) = e(P, (R + zeta mpk)(m_i + zeta_i)) e(W_i, P)
 *       Eq. (4): e(varsigma P, P) = e(P, (R + zeta mpk)(mu + h')) e(W, P)
 *     (Keeping PID1 and changing the tag to alpha*x*(m_i + zeta_i) + w_i would also work; we keep the original tag.)
 *     原方案式 (3)–(5) 在配对中使用 PID1 = αP，但标签 s_i 只含 x；式 (5) 的推导在 e(P,(R+ζ·mpk)(m_i+ζ_i))e(W_i,P)
 *     之前都正确，随后把 P 换成 PID1，这一步不成立。我们完全按原方案生成标签，验证时用 P 代替 PID1（见上式），
 *     （另一种修法是保留 PID1、把标签改为 αx(m_i+ζ_i)+w_i；这里保留原方案的标签定义。）
 * (2) Blocks m_i are elements of Z_q. The original experiments use about 20-byte blocks (2 MB = 100,000
 *     blocks); a 20-byte value can exceed the 160-bit q, so each block here is 19 bytes, which keeps
 *     the byte-to-Z_q encoding injective. The same bytes are audited as in our scheme.
 *     原方案中数据块 m_i ∈ Z_q；其实验约为每块 20 字节（2 MB = 100,000 块）。20 字节的整数可能
 *     超过 160 bit 的 q，因此这里每块取 19 字节，使字节到 Z_q 的编码保持单射，审计的字节与本系统方案相同。
 * The verifier aggregates W itself as in the original ProofVerify (server-side aggregation would let the
 * server choose W). Group elements are serialized uncompressed, as JPBC does (128 B).
 * 验证方按原方案 ProofVerify 自行聚合 W（把聚合交给服务器的做法会让服务器任意指定 W）。
 * 群元素按 JPBC 的未压缩格式序列化（128 B）。
 */
public final class LWIDPDP { // 对比方案主类
    private LWIDPDP() {} // 禁止实例化

    private static final ThreadLocal<SecureRandom> RNG = ThreadLocal.withInitial(SecureRandom::new); // 每线程独立的安全随机源（避免并行争用）
    private static final int L_BYTES = 32; // H: G -> {0,1}^l 的输出长度 l（SHA-256，32 字节）

    /** System parameters param = (e, q, G, G_T, P, mpk, h, H) and the KGC's msk. 系统参数与 KGC 的主私钥。 */
    public static final class Params { // 参数容器
        public Pairing pairing; // 配对 e
        public BigInteger q; // 群阶 q
        public Element P; // 生成元 P ∈ G
        public ElementPowPreProcessing pPow; // P 的固定底数表（实现优化，不改变运算次数）
        public PairingPreProcessing eP; // 以 P 为固定参数的配对预计算（实现优化，不改变配对次数）
        public Element mpk; // 主公钥 mpk = βP（乘法记号 P^β）
        public BigInteger beta; // 主私钥 msk = β（仅 KGC 持有）
    } // 结束 Params

    /** A user's pseudo identity PID = (PID1, PID2), secret alpha, and key k_ID = (x, R). 用户伪身份、秘密 α 与密钥 k_ID=(x,R)。 */
    public static final class UserKey { // 用户密钥
        public byte[] id; // 真实身份 ID（固定长度 l）
        public BigInteger alpha; // PIDGen 的随机数 α（用户保存）
        public Element PID1; // 伪身份 PID1 = αP
        public byte[] PID2; // 伪身份 PID2 = ID ⊕ H(α·mpk)
        public Element R; // R = rP（KGC 生成）
        public BigInteger x; // 私钥 x = r + β·h(PID1||PID2||R) mod q
    } // 结束 UserKey

    /** Offline part of TagGen for n blocks: w_i, W_i = w_i P, zeta_i = h(Fname||i||W_i). TagGen 离线部分。 */
    public static final class Offline { // 离线结果
        public BigInteger[] w; // 随机数 w_i
        public byte[][] W; // W_i = w_i P（序列化保存）
        public BigInteger[] zeta; // ζ_i = h(Fname||i||W_i)
    } // 结束 Offline

    /** Outsourced file with tags sigma_i = (s_i, W_i). 外包文件与标签 σ_i = (s_i, W_i)。 */
    public static final class FilePackage { // 文件包
        public String name; // 文件名 Fname
        public MemoryFile file; // 数据块 m_i（每块 19 字节，一个 Z_q 元素）
        public BigInteger[] s; // 标签第一部分 s_i
        public byte[][] W; // 标签第二部分 W_i
    } // 结束 FilePackage

    /** Proof (mu, varsigma, {W_j}_{j in J}). 证明 (μ, ς, {W_j})。 */
    public static final class Proof { // 证明
        public BigInteger mu; // μ = Σ y_j m_j
        public BigInteger varsigma; // ς = Σ y_j s_j
        public byte[][] Wj; // 被挑战块的 W_j（随 c 线性增长）
    } // 结束 Proof

    /** H: G -> {0,1}^l (domain-separated SHA-256). 哈希 H：G → {0,1}^l（带域分离的 SHA-256）。 */
    static byte[] bigH(Element g) { return CryptoUtil.sha256(CryptoUtil.concat("LW-H".getBytes(StandardCharsets.UTF_8), g.toBytes())); } // 返回 32 字节

    /** h: {0,1}* -> Z_q. 哈希 h：{0,1}* → Z_q。 */
    static BigInteger h(Pairing pairing, byte[]... parts) { return CryptoUtil.hashToZr(pairing, CryptoUtil.concat(parts)).toBigInteger(); } // 返回 Z_q 元素

    /** Byte-wise XOR of two l-byte strings. 两个 l 字节串逐字节异或。 */
    static byte[] xor(byte[] a, byte[] b) { byte[] o = new byte[a.length]; for (int i = 0; i < a.length; i++) o[i] = (byte) (a[i] ^ b[i]); return o; } // 返回异或结果

    /** Identity string padded or truncated to l bytes. 身份串填充/截断为 l 字节。 */
    static byte[] fixId(String id) { return Arrays.copyOf(id.getBytes(StandardCharsets.UTF_8), L_BYTES); } // 固定长度身份

    /** Setup (KGC): msk = beta, mpk = beta P. 系统初始化（KGC）。 */
    public static Params setup(Pairing pairing) { // 输入配对
        Params p = new Params(); // 新建
        p.pairing = pairing; // 保存配对
        p.q = pairing.getZr().getOrder(); // 群阶 q
        p.P = pairing.getG1().newRandomElement().getImmutable(); // 生成元 P
        p.pPow = p.P.getElementPowPreProcessing(); // P 的固定底数表
        p.eP = pairing.getPairingPreProcessingFromElement(p.P); // e(P, ·) 的预计算
        p.beta = pairing.getZr().newRandomElement().toBigInteger(); // 主私钥 β
        p.mpk = p.pPow.pow(p.beta).getImmutable(); // 主公钥 mpk = βP
        return p; // 返回
    } // 结束 setup

    /** PIDGen (user): PID1 = alpha P, PID2 = ID xor H(alpha mpk), Eq. (2). 伪身份生成（用户），原方案式 (2)。 */
    public static UserKey pidGen(Params p, String id) { // 输入身份
        UserKey uk = new UserKey(); // 新建
        uk.id = fixId(id); // 固定长度身份
        uk.alpha = p.pairing.getZr().newRandomElement().toBigInteger(); // 随机数 α
        uk.PID1 = p.pPow.pow(uk.alpha).getImmutable(); // PID1 = αP
        uk.PID2 = xor(uk.id, bigH(p.mpk.duplicate().pow(uk.alpha))); // PID2 = ID ⊕ H(α·mpk)
        return uk; // 返回
    } // 结束 pidGen

    /** Extract (KGC): recover ID = PID2 xor H(beta PID1), then R = rP and x = r + beta h(PID1||PID2||R). 私钥提取（KGC）。 */
    public static void extract(Params p, UserKey uk) { // 输入用户（写回 x, R）
        byte[] recovered = xor(uk.PID2, bigH(uk.PID1.duplicate().pow(p.beta))); // ID = PID2 ⊕ H(β·PID1)
        if (!Arrays.equals(recovered, uk.id)) throw new IllegalStateException("KGC: invalid pseudo identity"); // 检查身份合法性
        BigInteger r = p.pairing.getZr().newRandomElement().toBigInteger(); // 随机数 r
        uk.R = p.pPow.pow(r).getImmutable(); // R = rP
        BigInteger zeta = h(p.pairing, uk.PID1.toBytes(), uk.PID2, uk.R.toBytes()); // ζ = h(PID1||PID2||R)
        uk.x = r.add(p.beta.multiply(zeta)).mod(p.q); // x = r + β·ζ mod q
    } // 结束 extract

    /** PIDGen followed by Extract. 依次执行 PIDGen 与 Extract。 */
    public static UserKey keygen(Params p, String id) { UserKey uk = pidGen(p, id); extract(p, uk); return uk; } // 返回完整用户密钥

    /** zeta_i = h(Fname || i || W_i). 计算 ζ_i。 */
    static BigInteger zetaI(Pairing pairing, byte[] fname, int i, byte[] Wi) { return h(pairing, fname, CryptoUtil.intToBytes(i), Wi); } // 哈希到 Z_q

    /** Encode data into blocks m_i in Z_q (19 bytes each). 把数据编码为 Z_q 中的数据块 m_i（每块 19 字节）。 */
    public static MemoryFile encode(byte[] data, int blockBytes) { return new MemoryFile(data, blockBytes, blockBytes); } // 块大小 = 扇区大小

    /** TagGen offline phase (independent of the data): W_i = w_i P and zeta_i. TagGen 离线阶段（与数据无关）。 */
    public static Offline tagGenOffline(Params p, String fname, int n) throws Exception { // 输入文件名与块数
        Offline off = new Offline(); // 新建
        off.w = new BigInteger[n]; off.W = new byte[n][]; off.zeta = new BigInteger[n]; // 分配
        byte[] nb = fname.getBytes(StandardCharsets.UTF_8); // 文件名字节
        Parallel.forRange(n, i -> { // 并行（与本系统方案相同的 12 线程池）
            BigInteger w = new BigInteger(p.q.bitLength() + 64, RNG.get()).mod(p.q); // 随机 w_i
            byte[] Wi = p.pPow.pow(w).toBytes(); // W_i = w_i P（一次 G 上的幂运算）
            off.w[i] = w; off.W[i] = Wi; off.zeta[i] = zetaI(p.pairing, nb, i, Wi); // 保存 w_i、W_i、ζ_i
        }); // 结束并行
        return off; // 返回
    } // 结束 tagGenOffline

    /** TagGen online phase: s_i = x (m_i + zeta_i) + w_i mod q (one multiplication in Z_q). TagGen 在线阶段。 */
    public static FilePackage tagGenOnline(Params p, UserKey uk, String fname, MemoryFile f, Offline off) throws Exception { // 输入
        FilePackage fp = new FilePackage(); // 新建
        fp.name = fname; fp.file = f; fp.W = off.W; fp.s = new BigInteger[f.n]; // 填充
        Parallel.forRange(f.n, i -> fp.s[i] = uk.x.multiply(f.sector(i, 0).add(off.zeta[i])).add(off.w[i]).mod(p.q)); // s_i = x(m_i+ζ_i)+w_i
        return fp; // 返回
    } // 结束 tagGenOnline

    /** Full TagGen (offline + online). 完整的 TagGen（离线 + 在线）。 */
    public static FilePackage tagGen(Params p, UserKey uk, String fname, byte[] data, int blockBytes) throws Exception { // 输入
        MemoryFile f = encode(data, blockBytes); // 编码
        return tagGenOnline(p, uk, fname, f, tagGenOffline(p, fname, f.n)); // 离线后在线
    } // 结束 tagGen

    /** Server-side check of all tags on receipt, Eq. (3) (with P in place of PID1, see class comment). 服务器收到后检查全部标签（式 (3)）。 */
    public static boolean serverCheckTags(Params p, UserKey uk, FilePackage fp) { // 输入
        BigInteger zeta = h(p.pairing, uk.PID1.toBytes(), uk.PID2, uk.R.toBytes()); // ζ = h(PID1||PID2||R)
        Element X = uk.R.duplicate().mul(p.mpk.duplicate().pow(zeta)).getImmutable(); // R + ζ·mpk
        byte[] nb = fp.name.getBytes(StandardCharsets.UTF_8); // 文件名字节
        for (int i = 0; i < fp.file.n; i++) { // 逐个标签
            Element Wi = p.pairing.getG1().newElementFromBytes(fp.W[i]); // W_i
            BigInteger e = fp.file.sector(i, 0).add(zetaI(p.pairing, nb, i, fp.W[i])).mod(p.q); // m_i + ζ_i
            Element lhs = p.eP.pairing(p.pPow.pow(fp.s[i])); // e(s_i P, P)
            Element rhs = p.eP.pairing(X.duplicate().pow(e)).mul(p.eP.pairing(Wi)); // e(P,(R+ζmpk)(m_i+ζ_i))·e(W_i,P)
            if (!lhs.isEqual(rhs)) return false; // 任一标签不通过则拒绝
        } // 结束循环
        return true; // 全部通过
    } // 结束 serverCheckTags

    /** Challenge: random c-element subset J and y_j in Z_q (same sampler as for our scheme). 挑战：随机 c 元子集 J 与 y_j。 */
    public static HomAuthCore.Challenge challenge(Params p, int n, int c, Random rnd) { return HomAuthCore.challenge(p.pairing, n, c, rnd); } // 与本系统方案相同的抽样器

    /** ProofGen: mu = sum y_j m_j, varsigma = sum y_j s_j, and the challenged W_j. 证明生成。 */
    public static Proof proofGen(Params p, FilePackage fp, HomAuthCore.Challenge ch) { // 输入
        Proof pr = new Proof(); // 新建
        BigInteger mu = BigInteger.ZERO, vs = BigInteger.ZERO; // 累加器
        pr.Wj = new byte[ch.idx.length][]; // W_j 列表
        for (int k = 0; k < ch.idx.length; k++) { // 遍历挑战
            int j = ch.idx[k]; // 下标 j
            mu = mu.add(ch.v[k].multiply(fp.file.sector(j, 0))); // μ += y_j m_j
            vs = vs.add(ch.v[k].multiply(fp.s[j])); // ς += y_j s_j
            pr.Wj[k] = fp.W[j]; // 附带 W_j
        } // 结束循环
        pr.mu = mu.mod(p.q); // μ mod q
        pr.varsigma = vs.mod(p.q); // ς mod q
        return pr; // 返回
    } // 结束 proofGen

    /**
     * ProofVerify (TPA), Eq. (4) with P in place of PID1: e(varsigma P, P) = e(P, (R + zeta mpk)(mu + h')) e(W, P),
     * zeta = h(PID1||PID2||R), h' = sum y_j zeta_j, W = sum y_j W_j. Three pairings, as in the original scheme.
     * 证明验证（TPA），原方案式 (4)（以 P 代替 PID1），与原方案一样使用 3 次配对。
     */
    public static boolean proofVerify(Params p, UserKey uk, String fname, HomAuthCore.Challenge ch, Proof pr) { // 输入
        byte[] nb = fname.getBytes(StandardCharsets.UTF_8); // 文件名字节
        int c = ch.idx.length; // 挑战数
        BigInteger zeta = h(p.pairing, uk.PID1.toBytes(), uk.PID2, uk.R.toBytes()); // 1. ζ = h(PID1||PID2||R)
        Element[] W = new Element[c]; // 解析后的 W_j
        BigInteger hPrime = BigInteger.ZERO; // 2. h' = Σ y_j ζ_j
        for (int k = 0; k < c; k++) { // 逐项
            W[k] = p.pairing.getG1().newElementFromBytes(pr.Wj[k]); // 反序列化 W_j
            hPrime = hPrime.add(ch.v[k].multiply(zetaI(p.pairing, nb, ch.idx[k], pr.Wj[k]))); // 累加 y_j ζ_j
        } // 结束循环
        Element Wagg = MultiExp.multiExp(p.pairing.getG1(), W, ch.v); // 3. W = Σ y_j W_j（验证方自行聚合）
        if (!HomAuthCore.inG(p.pairing, Wagg)) return false; // 成员检查
        Element X = uk.R.duplicate().mul(p.mpk.duplicate().pow(zeta)); // R + ζ·mpk
        Element lhs = p.eP.pairing(p.pPow.pow(pr.varsigma)); // e(ςP, P)
        Element rhs = p.eP.pairing(X.pow(pr.mu.add(hPrime).mod(p.q))).mul(p.eP.pairing(Wagg)); // e(P,(R+ζmpk)(μ+h'))·e(W,P)
        return lhs.isEqual(rhs); // 比较
    } // 结束 proofVerify

    /** Proof size 2|Z_q| + c|G|. 证明大小 2|Z_q| + c|G|。 */
    public static int proofBytes(Pairing pairing, int c) { return 2 * HomAuthCore.zrBytes(pairing) + c * HomAuthCore.gBytes(pairing); } // 随 c 线性增长

    /** Server storage per block |Z_q| + |G| for (s_i, W_i). 每块存储 |Z_q| + |G|。 */
    public static long storageBytes(Pairing pairing, int nBlocks) { return (long) nBlocks * (HomAuthCore.zrBytes(pairing) + HomAuthCore.gBytes(pairing)); } // 存储开销
} // 结束 LWIDPDP
