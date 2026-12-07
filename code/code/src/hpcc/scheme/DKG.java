package hpcc.scheme; // 方案实现所在包

import hpcc.util.MultiExp; // 多重幂
import it.unisa.dia.gas.jpbc.Element; // 群元素
import it.unisa.dia.gas.jpbc.ElementPowPreProcessing; // 固定底数表
import it.unisa.dia.gas.jpbc.Pairing; // 配对（提供群与 Z_q）

import java.math.BigInteger; // 大整数
import java.util.List; // 列表

/**
 * Feldman-VSS-based distributed key generation among m KS nodes (MemSetup).
 * 基于 Feldman 可验证秘密共享（VSS）的 m 个 KS 节点分布式密钥生成（MemSetup 算法）——
 * 对应「集群与密钥管理」页的「运行 DKG」功能与系统启动时的自动建群。
 *
 * Dealer i samples f_i(x) = c_{i,0} + ... + c_{i,t-1} x^{t-1}, broadcasts commitments C_{i,k} = g^{c_{i,k}}
 * and privately sends f_i(SD_j) to KS_j. KS_j checks g^{f_i(SD_j)} == prod_k C_{i,k}^{SD_j^k}; on failure
 * it broadcasts a complaint, the dealer must publish the disputed share, and a dealer whose published
 * share is still inconsistent is disqualified. QUAL is the set of non-disqualified dealers.
 * 发起者 i 采样 f_i(x)，广播承诺 C_{i,k} = g^{c_{i,k}}，并私下把 f_i(SD_j) 发给 KS_j。
 * KS_j 检查 g^{f_i(SD_j)} == Π_k C_{i,k}^{SD_j^k}；若不成立则广播投诉，发起者须公开该份额，
 * 若公开的份额仍不一致则被取消资格。QUAL 为未被取消资格的发起者集合。
 */
public final class DKG { // DKG 工具类
    private DKG() {} // 禁止实例化

    /** Output of one dealer. 单个发起者的输出。 */
    public static final class Dealing { // 发起者数据
        public int dealer; // 发起者下标（0 起）
        public BigInteger[] coeffs; // 多项式系数 c_{i,0..t-1}（秘密）
        public Element[] commits; // Feldman 承诺 C_{i,k} = g^{c_{i,k}}（公开）
    } // 结束 Dealing

    /** Sample a degree-(t-1) polynomial and its Feldman commitments. 采样 t-1 次多项式及其 Feldman 承诺。 */
    public static Dealing deal(Pairing pairing, ElementPowPreProcessing gPow, int t, int dealer) { // gPow 为 g 的固定底数表
        Dealing d = new Dealing(); // 新建
        d.dealer = dealer; // 记录发起者
        d.coeffs = new BigInteger[t]; // 系数数组
        d.commits = new Element[t]; // 承诺数组
        for (int k = 0; k < t; k++) { // 逐个系数
            BigInteger c; // 系数
            do { c = pairing.getZr().newRandomElement().toBigInteger(); } while (c.signum() == 0); // 多项式系数 c_{i,k} ∈ Z_q^*
            d.coeffs[k] = c; // 保存系数
            d.commits[k] = gPow.pow(c).getImmutable(); // Feldman 承诺 C_{i,k} = g^{c_{i,k}}
        } // 结束系数循环
        return d; // 返回
    } // 结束 deal

    /** f(sd) mod q by Horner's rule. 用 Horner 法计算 f(sd) mod q。 */
    public static BigInteger evalShare(BigInteger[] coeffs, int sd, BigInteger q) { // sd 为接收方标识 SD_j
        BigInteger x = BigInteger.valueOf(sd); // 自变量 x = SD_j
        BigInteger y = BigInteger.ZERO; // 累加器
        for (int k = coeffs.length - 1; k >= 0; k--) y = y.multiply(x).add(coeffs[k]).mod(q); // Horner 迭代 y = y·x + c_k
        return y; // 返回 f(SD_j)
    } // 结束 evalShare

    /** prod_k C_k^{sd^k}, i.e. the committed value g^{f(sd)}. 计算 Π_k C_k^{sd^k}，即承诺所对应的 g^{f(sd)}。 */
    public static Element committedShare(Pairing pairing, Element[] commits, int sd) { // commits 为某发起者的承诺
        BigInteger q = pairing.getZr().getOrder(); // 群阶
        BigInteger[] e = new BigInteger[commits.length]; // 指数 sd^k
        BigInteger x = BigInteger.valueOf(sd), acc = BigInteger.ONE; // 累乘 acc = sd^k
        for (int k = 0; k < commits.length; k++) { e[k] = acc; acc = acc.multiply(x).mod(q); } // 逐项计算 sd^k
        return MultiExp.multiExp(pairing.getG1(), commits, e); // 承诺值 Π_k C_k^{sd^k}
    } // 结束 committedShare

    /** Feldman consistency check g^{share} == prod_k C_k^{sd^k}. Feldman 一致性检查。 */
    public static boolean verifyShare(Pairing pairing, ElementPowPreProcessing gPow, Element[] commits, int sd, BigInteger share) { // share 为收到的份额
        return gPow.pow(share).isEqual(committedShare(pairing, commits, sd)); // 比较两边
    } // 结束 verifyShare

    /** Public key share P_j = prod_{i in QUAL} prod_k C_{i,k}^{SD_j^k} = g^{gamma_j} (computable by anyone). 公开份额公钥 P_j（任何人都可由承诺计算）。 */
    public static Element publicKeyShare(Pairing pairing, List<Element[]> qualCommits, int sd) { // qualCommits 为 QUAL 中各发起者的承诺
        Element P = pairing.getG1().newOneElement(); // 累乘器
        for (Element[] c : qualCommits) P.mul(committedShare(pairing, c, sd)); // 逐发起者累乘
        return P.getImmutable(); // 返回 P_j
    } // 结束 publicKeyShare

    /** System public key D = prod_{i in QUAL} C_{i,0} = g^{sigma}. 系统公钥 D = Π_{i∈QUAL} C_{i,0} = g^σ。 */
    public static Element systemPublicKey(Pairing pairing, List<Element[]> qualCommits) { // 输入 QUAL 的承诺
        Element D = pairing.getG1().newOneElement(); // 累乘器
        for (Element[] c : qualCommits) D.mul(c[0]); // 乘入常数项承诺
        return D.getImmutable(); // 返回 D
    } // 结束 systemPublicKey
} // 结束 DKG
