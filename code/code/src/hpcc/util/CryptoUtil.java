package hpcc.util; // 工具类所在包

import it.unisa.dia.gas.jpbc.Element; // JPBC 群/域元素类型
import it.unisa.dia.gas.jpbc.Field; // JPBC 代数域接口
import it.unisa.dia.gas.jpbc.Pairing; // 双线性配对对象
import it.unisa.dia.gas.plaf.jpbc.field.curve.CurveElement; // 椭圆曲线点（需要直接构造未清余因子的点）
import it.unisa.dia.gas.plaf.jpbc.field.curve.CurveField; // 椭圆曲线群（取得底层有限域 F_p）
import it.unisa.dia.gas.plaf.jpbc.pairing.PairingFactory; // 从参数文件创建配对

import java.io.ByteArrayOutputStream; // 规范编码时的字节缓冲
import java.io.File; // 用于检查参数文件是否存在
import java.io.FileInputStream; // 读取 a.properties 中的余因子 h
import java.math.BigInteger; // 大整数（指数、余因子）
import java.nio.charset.StandardCharsets; // UTF-8 字符串编码
import java.security.MessageDigest; // SHA-256 摘要
import java.security.NoSuchAlgorithmException; // 摘要算法异常
import java.util.Properties; // 解析 a.properties

/**
 * Cryptographic utilities: Type A pairing loading, canonical encoding, domain-separated hash
 * functions H1/H2/H4 (to Z_q), H3 (hash-to-group), and Lagrange coefficients.
 * 密码学工具类：加载 Type A 配对、规范编码、带域分离标识的哈希函数 H1/H2/H4（映射到 Z_q）、
 * H3（哈希到群 G）以及拉格朗日系数。
 *
 * Notation mapping (scheme <-> JPBC): Z_q <-> pairing.getZr(), G <-> pairing.getG1(), G_T <-> pairing.getGT().
 * 记号对应关系（本系统方案 <-> JPBC）：Z_q 对应 getZr()，G 对应 getG1()，G_T 对应 getGT()
 * ——即「系统设置与日志→参数与环境」页展示的三群元素参数。
 */
public final class CryptoUtil { // 声明为 final，禁止继承
    private CryptoUtil() {} // 私有构造，防止实例化

    /** Domain-separation tags of H1–H4. 域分离标识（H1–H4 哈希前缀，见「参数与环境」页密码参数）。 */
    public static final String DS_H1 = "HPCC-H1"; // H1：身份绑定哈希 H1(ID, A)
    public static final String DS_H2 = "HPCC-H2"; // H2：密钥份额掩码哈希 H2(ID, A^{γ_i})
    public static final String DS_H3_BLK = "HPCC-H3-BLK"; // H3：数据块认证器的哈希到群
    public static final String DS_H3_TAG = "HPCC-H3-TAG"; // H3：文件元数据签名的哈希到群
    public static final String DS_H3_POP = "HPCC-H3-POP"; // H3：注册时的私钥持有证明（PoP）
    public static final String DS_H4 = "HPCC-H4"; // H4：随机掩码挑战 γ = H4(R)

    private static BigInteger cofactorCache; // 缓存 Type A 曲线余因子 h（#E(F_p) = h·q）

    /** Load a Type A pairing from a.properties (pure-Java implementation, no native PBC). 从 a.properties 加载 Type A 配对（强制纯 Java 实现）。 */
    public static Pairing loadPairing(String propertiesPath) { // 入口：配对参数文件路径
        PairingFactory.getInstance().setUsePBCWhenPossible(false); // 禁用本地 PBC，保证跨平台可复现
        File f = new File(propertiesPath); // 构造文件对象
        if (!f.exists()) { // 若文件不存在
            throw new IllegalArgumentException("Pairing properties not found: " + propertiesPath); // 抛出明确错误
        } // 结束存在性检查
        try (FileInputStream in = new FileInputStream(f)) { // 读取参数文件
            Properties p = new Properties(); // 属性表
            p.load(in); // 解析 key value 格式
            cofactorCache = new BigInteger(p.getProperty("h").trim()); // 余因子 h（用于哈希到群与批量清余因子）
        } catch (Exception e) { // 读取失败
            throw new RuntimeException(e); // 包装为运行时异常
        } // 结束读取
        return PairingFactory.getPairing(propertiesPath); // 按 Type A 参数创建并返回配对
    } // 结束 loadPairing

    /** Curve cofactor h with #E(F_p) = h * q. 曲线余因子 h，满足 #E(F_p) = h·q。 */
    public static BigInteger cofactor() { // 返回余因子
        return cofactorCache; // 由 loadPairing 初始化
    } // 结束 cofactor

    /** SHA-256 digest. 计算输入字节的 SHA-256 摘要。 */
    public static byte[] sha256(byte[] input) { // 输入任意字节数组
        try { // 捕获算法不可用异常
            return MessageDigest.getInstance("SHA-256").digest(input); // 执行 SHA-256 并返回 32 字节摘要
        } catch (NoSuchAlgorithmException e) { // 理论上 JDK 必含 SHA-256
            throw new RuntimeException(e); // 包装为运行时异常
        } // 结束 catch
    } // 结束 sha256

    /** Plain concatenation (used only where the field lengths are fixed). 顺序拼接（仅用于字段长度固定的场合）。 */
    public static byte[] concat(byte[]... parts) { // 可变参数：若干字节段
        int n = 0; // 总长度累计器
        for (byte[] p : parts) n += p.length; // 累加每一段长度
        byte[] out = new byte[n]; // 分配结果缓冲区
        int off = 0; // 当前写入偏移
        for (byte[] p : parts) { // 逐段拷贝
            System.arraycopy(p, 0, out, off, p.length); // 将 p 拷入 out[off..]
            off += p.length; // 推进偏移
        } // 结束拷贝循环
        return out; // 返回拼接结果
    } // 结束 concat

    /**
     * Canonical, injective encoding <x_1,...,x_k> = ||_i (len(x_i) as 4-byte big-endian || x_i).
     * 规范且单射的编码：每个字段前缀 4 字节大端长度，再拼接字段本身，从而避免拼接歧义。
     */
    public static byte[] encode(byte[]... fields) { // 输入若干字段
        ByteArrayOutputStream bos = new ByteArrayOutputStream(); // 输出缓冲
        for (byte[] f : fields) { // 逐字段编码
            bos.write(intToBytes(f.length), 0, 4); // 写 4 字节长度前缀
            bos.write(f, 0, f.length); // 写字段内容
        } // 结束字段循环
        return bos.toByteArray(); // 返回编码结果
    } // 结束 encode

    /** UTF-8 bytes of a string. 字符串的 UTF-8 字节。 */
    public static byte[] utf8(String s) { // 输入字符串
        return s.getBytes(StandardCharsets.UTF_8); // UTF-8 编码
    } // 结束 utf8

    /** 4-byte big-endian encoding of an int. 将 int 编码为 4 字节大端表示。 */
    public static byte[] intToBytes(int v) { // 输入 32 位整数
        return new byte[]{ // 按大端顺序拆分
                (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v // 高字节在前
        }; // 结束数组
    } // 结束 intToBytes

    /** 8-byte big-endian encoding of a long. 将 long 编码为 8 字节大端表示。 */
    public static byte[] longToBytes(long v) { // 输入 64 位整数
        byte[] b = new byte[8]; // 输出缓冲
        for (int i = 7; i >= 0; i--) { b[i] = (byte) v; v >>>= 8; } // 从低位向高位填充
        return b; // 返回
    } // 结束 longToBytes

    /** Generic hash to Z_q^* with a domain tag; re-hashes in the negligible event of zero. 带域分离标识的哈希到 Z_q^*，若落到 0 则重新哈希。 */
    public static Element hashToZr(Pairing pairing, String domain, byte[] data) { // domain 为域标识，data 为规范编码后的输入
        Field zr = pairing.getZr(); // 取得阶为 q 的整数域（JPBC 中称 Zr）
        byte[] dig = sha256(encode(utf8(domain), data)); // 带域标识的哈希 H(domain || data)
        Element e = zr.newElementFromHash(dig, 0, dig.length); // 用摘要初始化 Z_q 元素
        while (e.isZero()) { // 极小概率落到 0
            dig = sha256(concat(dig, new byte[]{1})); // 掺入常量再哈希一次
            e = zr.newElementFromHash(dig, 0, dig.length); // 重新映射到 Z_q
        } // 结束非零处理
        return e.getImmutable(); // 返回不可变元素，避免后续被误改
    } // 结束 hashToZr

    /** Legacy (non domain-separated) hash to Z_q, kept for the LW-IDPDP baseline. 旧式（无域分离）哈希到 Z_q，仅供 LW-IDPDP 基线复现使用。 */
    public static Element hashToZr(Pairing pairing, byte[] data) { // data 为原像
        Field zr = pairing.getZr(); // 取得 Z_q
        byte[] dig = sha256(data); // SHA-256 摘要
        Element e = zr.newElementFromHash(dig, 0, dig.length); // 映射到 Z_q
        if (e.isZero()) { // 落到 0 时
            dig = sha256(concat(dig, new byte[]{1})); // 再哈希
            e = zr.newElementFromHash(dig, 0, dig.length); // 重新映射
        } // 结束非零处理
        return e.getImmutable(); // 返回不可变元素
    } // 结束 hashToZr(byte[])

    /** H1(ID, A) -> Z_q^*. 身份绑定哈希 H1(ID, A)。 */
    public static Element H1(Pairing pairing, String id, Element A) { // ID 与群元素 A
        return hashToZr(pairing, DS_H1, encode(utf8(id), A.toBytes())); // 规范编码后哈希
    } // 结束 H1

    /** H2(ID, W) -> Z_q^*, W = A^{γ_i} = P_i^a. 份额掩码哈希 H2(ID, W)，其中 W = A^{γ_i} = P_i^a。 */
    public static Element H2(Pairing pairing, String id, Element W) { // ID 与共享 DH 值 W
        return hashToZr(pairing, DS_H2, encode(utf8(id), W.toBytes())); // 规范编码后哈希
    } // 结束 H2

    /** H4(R) -> Z_q^*, R in G_T. 掩码挑战哈希 H4(R)，R 属于 G_T。 */
    public static Element H4(Pairing pairing, Element R) { // R 为目标群元素
        return hashToZr(pairing, DS_H4, R.toBytes()); // 哈希到 Z_q
    } // 结束 H4

    /**
     * Map a byte string to a point of the full curve E(F_p) WITHOUT clearing the cofactor
     * (identical to the first half of JPBC's setFromHash). Multiplying the result by h gives H3.
     * 将字节串映射到完整曲线 E(F_p) 上的点，但不清余因子（与 JPBC setFromHash 的前半部分一致）；
     * 结果再乘以余因子 h 即得到 H3 的输出。验证方可先聚合再统一清余因子，以节省计算。
     */
    public static Element mapToCurveNoCofactor(Pairing pairing, byte[] digest) { // digest 为 32 字节摘要
        CurveField<?> G = (CurveField<?>) pairing.getG1(); // 取得曲线群
        Field Fp = G.getTargetField(); // 底层有限域 F_p（曲线坐标所在域）
        Element x = Fp.newElement(); // x 坐标
        x.setFromHash(digest, 0, digest.length); // 由摘要确定初始 x
        Element t = Fp.newElement(); // 临时量 t = x^3 + x（Type A 曲线 y^2 = x^3 + x）
        for (;;) { // 与 JPBC 相同的 try-and-increment 循环
            t.set(x).square().add(Fp.newOneElement()).mul(x); // 曲线方程右边 t = (x^2 + 1)·x = x^3 + x
            if (t.isSqr()) break; // t 为二次剩余时找到曲线点
            x.square().add(Fp.newOneElement()); // 否则 x <- x^2 + 1 继续尝试（与 JPBC 一致）
        } // 结束循环
        Element y = t.duplicate().sqrt(); // 开平方 y = sqrt(t)
        if (y.sign() < 0) y.negate(); // 规范化 y 的符号（与 JPBC 一致）
        byte[] xy = concat(x.toBytes(), y.toBytes()); // 按 JPBC 未压缩格式拼接 x||y
        CurveElement<?, ?> P = (CurveElement<?, ?>) G.newElement(); // 新建曲线点
        P.setFromBytes(xy, 0); // 由坐标设置点（该调用会清除无穷远点标志）
        return P; // 返回未清余因子的点（阶整除 h·q）
    } // 结束 mapToCurveNoCofactor

    /** Digest used as input of H3 for a given domain and canonical message. 计算某域标识与规范消息对应的 H3 输入摘要。 */
    public static byte[] h3Digest(String domain, byte[] msg) { // domain 为 H3 的子域标识
        return sha256(encode(utf8(domain), msg)); // 摘要 SHA-256(domain || msg)
    } // 结束 h3Digest

    /** Full hash-to-group H3: map to curve, then clear the cofactor (lands in the order-q subgroup G). 完整的哈希到群 H3：映射到曲线后清余因子（落入 q 阶子群 G）。 */
    public static Element H3(Pairing pairing, String domain, byte[] msg) { // domain 为子域，msg 为规范编码消息
        Element P = mapToCurveNoCofactor(pairing, h3Digest(domain, msg)); // 未清余因子的点
        return P.mul(cofactor()).getImmutable(); // 乘以余因子 h（JPBC 中曲线点的 mul(BigInteger) 为标量乘）
    } // 结束 H3

    /**
     * Lagrange basis at zero: rho_xi = prod_{j != xi} SD_j / (SD_j - SD_xi) mod q (used for (t,m) reconstruction).
     * 计算拉格朗日基在 0 处的值：ρ_ξ = Π_{j≠ξ} SD_j / (SD_j − SD_ξ) mod q，用于 (t,m) 门限重构。
     */
    public static Element lagrangeAtZero(Pairing pairing, int[] ids, int xi) { // ids 为参与节点标识集合 S，xi 为当前节点标识
        Element num = pairing.getZr().newOneElement(); // 分子初值 1
        Element den = pairing.getZr().newOneElement(); // 分母初值 1
        Element xiEl = pairing.getZr().newElement(xi); // 把 xi 放进 Z_q
        for (int xj : ids) { // 遍历集合中每个节点标识
            if (xj == xi) continue; // 跳过自身项
            Element xjEl = pairing.getZr().newElement(xj); // xj 转 Z_q
            num.mul(xjEl); // 分子乘以 SD_j
            den.mul(xjEl.duplicate().sub(xiEl)); // 分母乘以 (SD_j − SD_ξ)
        } // 结束乘积循环
        return num.mul(den.invert()).getImmutable(); // 返回 num/den 的不可变结果
    } // 结束 lagrangeAtZero
} // 结束 CryptoUtil
