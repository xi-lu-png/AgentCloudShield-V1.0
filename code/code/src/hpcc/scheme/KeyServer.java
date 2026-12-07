package hpcc.scheme; // 方案实现所在包

import hpcc.util.CryptoUtil; // 哈希与编码
import it.unisa.dia.gas.jpbc.Element; // 群元素
import it.unisa.dia.gas.jpbc.ElementPowPreProcessing; // 固定底数表
import it.unisa.dia.gas.jpbc.Pairing; // 配对
import it.unisa.dia.gas.jpbc.PairingPreProcessing; // 配对预计算

import java.math.BigInteger; // 大整数
import java.util.Arrays; // 数组比较
import java.util.Map; // 映射
import java.util.concurrent.ConcurrentHashMap; // 线程安全映射（网络部署中多线程访问）

/**
 * Logic of one key server KS_i: DKG share, AgentKeyGen responses, and the registry of user keys and
 * file tags (latest version per file, which provides rollback resistance). Used both in-process
 * and by the networked TLS deployment (hpcc.net.KSNodeServer).
 * 单个密钥服务器 KS_i 的逻辑：DKG 份额、AgentKeyGen 响应，以及用户公钥与文件标签的登记表
 * （每个文件只保留最新版本，从而抵御回滚）。进程内实验与 TLS 网络部署（hpcc.net.KSNodeServer）共用此类。
 */
public final class KeyServer { // KS 节点
    public final int index; // 节点下标（0 起）
    public final int sd; // 节点公开标识 SD_i（1 起）
    final Pairing pairing; // 配对
    final Element g; // 生成元 g
    final ElementPowPreProcessing gPow; // g 的固定底数表
    final PairingPreProcessing eg; // g 的配对预计算
    public BigInteger gamma; // 本地私钥份额 γ_i（DKG 输出）
    public Element D; // 系统公钥 D = g^σ
    public Element[] P; // 全部 KS 的份额公钥 P_1..P_m
    public DKG.Dealing dealing; // 本节点作为发起者的多项式与承诺
    final Map<String, Element> issued = new ConcurrentHashMap<>(); // 已签发记录：(ID, A) -> B_i
    final Map<String, UserRecord> users = new ConcurrentHashMap<>(); // 用户登记表：ID -> 记录
    final Map<String, FileTag> files = new ConcurrentHashMap<>(); // 文件登记表：(ID, name) -> 最新标签

    public KeyServer(int index, Pairing pairing, Element g, ElementPowPreProcessing gPow, PairingPreProcessing eg) { // 构造
        this.index = index; // 下标
        this.sd = index + 1; // SD_i = i+1（非零且互不相同）
        this.pairing = pairing; // 配对
        this.g = g; // 生成元 g
        this.gPow = gPow; // g 表
        this.eg = eg; // g 配对表
    } // 结束构造

    /** KS response <B_i, X_i> of AgentKeyGen. AgentKeyGen 中 KS 的响应 <B_i, X_i>。 */
    public static final class KeyGenResponse { // 响应
        public int sd; // 响应节点标识
        public Element B; // KS 承诺 B_i = g^{r_i}
        public BigInteger X; // KS 响应 X_i = r_i + γ_i H1(ID,A) + H2(ID, A^{γ_i}) mod q
    } // 结束 KeyGenResponse

    /** User registration request. 用户注册请求。 */
    public static final class UserRegistration { // 注册请求
        public String id; // 身份 ID
        public Element A; // 用户承诺 A = g^a
        public Element Z; // 验证公钥 Z = g^b
        public int[] S; // 参与重构的 KS 标识集合 S
        public Element[] B; // 对应的 B_ξ
        public byte[] uDigest; // 扇区生成元集合 U 的摘要
        public int s; // 扇区数 s
        public Element pop; // 私钥持有证明 PoP = H3(POP, <ID,A,Z,dig(U),s>)^b
    } // 结束 UserRegistration

    /** Registered user record. 已登记的用户记录。 */
    public static final class UserRecord { // 记录
        public String id; public Element A; public Element Z; public byte[] uDigest; public int s; // 字段：ID、A、Z、U 摘要、s
        public boolean sameAs(UserRecord o) { // 判断两条记录是否一致（TPA 做门限比对时使用）
            return o != null && id.equals(o.id) && A.isEqual(o.A) && Z.isEqual(o.Z) && Arrays.equals(uDigest, o.uDigest) && s == o.s; // 逐字段比较
        } // 结束 sameAs
    } // 结束 UserRecord

    /** Signed file tag (metadata + BLS signature under Z). 已签名的文件标签（元数据 + Z 下的 BLS 签名）。 */
    public static final class FileTag { // 文件标签
        public String id; public Element A; public String name; // 所有者 ID、A、文件标识 name
        public int ver; public int n; public int s; public long len; public int blockBytes; // 版本、块数、扇区数、文件长度、块大小
        public Element sig; // 元数据签名 Sig = H3(TAG, <meta, Z>)^b
        /** Canonical metadata encoding. 元数据的规范编码。 */
        public byte[] meta() { // 规范编码
            return CryptoUtil.encode(CryptoUtil.utf8(id), A.toBytes(), CryptoUtil.utf8(name), CryptoUtil.intToBytes(ver), // 字段 ID、A、name、ver
                    CryptoUtil.intToBytes(n), CryptoUtil.intToBytes(s), CryptoUtil.longToBytes(len), CryptoUtil.intToBytes(blockBytes)); // 字段 n、s、|F|、L_b
        } // 结束 meta
        public boolean sameAs(FileTag o) { // 一致性比较
            return o != null && id.equals(o.id) && name.equals(o.name) && ver == o.ver && n == o.n && s == o.s && len == o.len // 逐字段
                    && blockBytes == o.blockBytes && A.isEqual(o.A) && sig.isEqual(o.sig); // 继续比较
        } // 结束 sameAs
    } // 结束 FileTag

    static String key(String id, Element A) { return id + "|" + java.util.Base64.getEncoder().encodeToString(A.toBytes()); } // (ID, A) 的映射键

    /** Handle an AgentKeyGen request (the requester has been authenticated on the channel). 处理 AgentKeyGen 请求（请求者已在通道上完成身份认证）。 */
    public KeyGenResponse keygen(String id, Element A) { // 输入 ID 与 A
        if (!HomAuthCore.inG(pairing, A)) return null; // 检查 A ∈ G \ {1}，失败则拒绝
        BigInteger q = pairing.getZr().getOrder(); // 群阶
        BigInteger r = pairing.getZr().newRandomElement().toBigInteger(); // 随机采样 r_i ←R Z_q
        Element B = gPow.pow(r).getImmutable(); // KS 承诺 B_i = g^{r_i}
        Element W = A.duplicate().pow(gamma); // 共享 DH 值 W = A^{γ_i}
        BigInteger h1 = CryptoUtil.H1(pairing, id, A).toBigInteger(); // 身份绑定哈希 H1(ID, A)
        BigInteger h2 = CryptoUtil.H2(pairing, id, W).toBigInteger(); // 份额掩码哈希 H2(ID, A^{γ_i})
        KeyGenResponse resp = new KeyGenResponse(); // 响应
        resp.sd = sd; // 本节点标识
        resp.B = B; // KS 承诺 B_i
        resp.X = r.add(gamma.multiply(h1)).add(h2).mod(q); // KS 响应 X_i
        issued.put(key(id, A), B); // 记录签发的 B_i（供注册时核对）
        return resp; // 返回
    } // 结束 keygen

    /** Recompute Z from public values: prod_{xi in S} B_xi^{rho_xi} * D^{H1(ID,A)} * A. 由公开值重算 Z。 */
    public static Element recomputeZ(Pairing pairing, Element D, String id, Element A, int[] S, Element[] B) { // 输入公开值
        Element Z = pairing.getG1().newOneElement(); // 累乘器
        for (int i = 0; i < S.length; i++) Z.mul(B[i].duplicate().powZn(CryptoUtil.lagrangeAtZero(pairing, S, S[i]))); // 累乘 Π B_ξ^{ρ_ξ}
        Z.mul(D.duplicate().powZn(CryptoUtil.H1(pairing, id, A))).mul(A); // 乘以 D^{H1} · A
        return Z.getImmutable(); // 返回
    } // 结束 recomputeZ

    /** Message signed by the proof of possession. PoP 所签名的消息。 */
    public static byte[] popMessage(String id, Element A, Element Z, byte[] uDigest, int s) { // 规范编码
        return CryptoUtil.encode(CryptoUtil.utf8(id), A.toBytes(), Z.toBytes(), uDigest, CryptoUtil.intToBytes(s)); // PoP 所签名的字段 <ID,A,Z,dig(U),s>
    } // 结束 popMessage

    /** Verify a BLS signature sig = H3(domain, msg)^b under Z: e(sig, g) == e(H3(domain,msg), Z). 验证 Z 下的 BLS 签名。 */
    public static boolean verifyBls(Pairing pairing, PairingPreProcessing eg, Element Z, String domain, byte[] msg, Element sig) { // 输入公钥、消息、签名
        if (!HomAuthCore.inG(pairing, sig)) return false; // 成员检查
        Element h = CryptoUtil.H3(pairing, domain, msg); // 哈希到群 H3(domain, msg)
        return eg.pairing(sig).isEqual(pairing.pairing(h, Z)); // BLS 验证 e(sig, g) == e(h, Z)
    } // 结束 verifyBls

    /** Register a user key (Z, U) after checking B_i, Z and the proof of possession. 核对 B_i、Z 与 PoP 后登记用户公钥。 */
    public boolean registerUser(UserRegistration reg) { // 输入注册请求
        if (!HomAuthCore.inG(pairing, reg.A)) return false; // A 必须属于 G\{1}
        for (int i = 0; i < reg.S.length; i++) { // 若本节点在 S 中
            if (reg.S[i] == sd) { // 找到本节点
                Element mine = issued.get(key(reg.id, reg.A)); // 本节点签发的 B_i
                if (mine == null || !mine.isEqual(reg.B[i])) return false; // 不一致则拒绝
            } // 结束本节点检查
        } // 结束遍历
        if (!recomputeZ(pairing, D, reg.id, reg.A, reg.S, reg.B).isEqual(reg.Z)) return false; // Z 必须由签发值导出
        if (!verifyBls(pairing, eg, reg.Z, CryptoUtil.DS_H3_POP, popMessage(reg.id, reg.A, reg.Z, reg.uDigest, reg.s), reg.pop)) return false; // PoP 验证
        UserRecord rec = new UserRecord(); // 新建记录
        rec.id = reg.id; rec.A = reg.A; rec.Z = reg.Z; rec.uDigest = reg.uDigest; rec.s = reg.s; // 填写字段
        users.put(reg.id, rec); // 登记
        return true; // 成功
    } // 结束 registerUser

    /** Register a signed file tag; the version must strictly increase (rollback resistance). 登记已签名文件标签；版本号必须严格递增（抗回滚）。 */
    public boolean registerFile(FileTag tag) { // 输入标签
        UserRecord u = users.get(tag.id); // 查找所有者
        if (u == null || !u.A.isEqual(tag.A) || u.s != tag.s) return false; // 所有者未登记或信息不符
        byte[] msg = CryptoUtil.encode(tag.meta(), u.Z.toBytes()); // 签名消息 <meta, Z>
        if (!verifyBls(pairing, eg, u.Z, CryptoUtil.DS_H3_TAG, msg, tag.sig)) return false; // 验证 Sig
        FileTag cur = files.get(tag.id + "|" + tag.name); // 当前已登记版本
        if (cur != null && tag.ver <= cur.ver) return false; // 版本未递增则拒绝（防回滚/重放）
        files.put(tag.id + "|" + tag.name, tag); // 登记最新版本
        return true; // 成功
    } // 结束 registerFile

    public UserRecord queryUser(String id) { return users.get(id); } // 查询用户记录
    public FileTag queryFile(String id, String name) { return files.get(id + "|" + name); } // 查询文件最新标签
} // 结束 KeyServer
