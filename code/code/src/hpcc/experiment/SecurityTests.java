package hpcc.experiment; // 实验入口所在包

import hpcc.scheme.HomAuthCore; // 共享引擎
import hpcc.scheme.KeyServer; // KS 逻辑
import hpcc.scheme.MemoryFile; // 记忆编码
import hpcc.scheme.OurScheme; // 本系统方案
import hpcc.util.CryptoUtil; // 哈希
import hpcc.util.CsvWriter; // CSV 输出
import it.unisa.dia.gas.jpbc.Element; // 群元素
import it.unisa.dia.gas.jpbc.Pairing; // 配对

import java.math.BigInteger; // 大整数
import java.nio.file.Path; // 路径
import java.util.ArrayList; // 列表
import java.util.Arrays; // 数组工具
import java.util.List; // 列表接口
import java.util.Locale; // 数字格式
import java.util.Random; // 随机数

/**
 * Empirical security tests of the scheme (each attack repeated `trials` times).
 * 本方案的实证安全测试（每种攻击重复 trials 次）。
 * Every known attack is instantiated; an attack is "blocked" when the verifier rejects.
 * 对每种已知攻击都给出具体实例；验证方拒绝即表示攻击被阻止。
 */
public final class SecurityTests { // 安全测试
    private SecurityTests() {} // 禁止实例化

    private static final List<String> rows = new ArrayList<>(); // CSV 行缓冲

    /** Record one test result. 记录一项测试结果。 */
    private static void record(String name, String expected, int trials, int accepted) { // accepted 为验证通过次数
        rows.add(String.format(Locale.US, "%s,%s,%d,%d,%d", name, expected, trials, accepted, trials - accepted)); // 追加 CSV 行
        System.out.printf(Locale.US, "  [security] %-46s expected=%-7s accepted=%d/%d%n", name, expected, accepted, trials); // 控制台输出
    } // 结束 record

    /** Legacy (v1) verification e(T, g) == e(Z, g^F), kept as the control group for the forgery/deletion demos. 旧版（v1）验证式，作为伪造/删除演示的对照组保留。 */
    static boolean oldVerify(Pairing p, Element g, Element Z, BigInteger F, Element T) { // 输入旧证明
        return p.pairing(T, g).isEqual(p.pairing(Z, g.duplicate().pow(F))); // 旧验证式 e(T,g) == e(Z, g^F)
    } // 结束 oldVerify

    /** Run all tests and write data/security/security_tests.csv. 运行全部测试并写出 CSV。 */
    public static void run(Pairing pairing, Path outDir, byte[] memory, int trials, Random rnd) throws Exception { // memory 为模拟记忆数据
        rows.clear(); // 清空缓冲
        OurScheme.SystemParams sp = OurScheme.setup(pairing, 5, 3, -1); // 参数 m=5、t=3
        OurScheme.Agent ag = OurScheme.keygen(sp, "agent-A", 4096, null); // 用户 A（4 KB 块）
        byte[] fileA = Arrays.copyOfRange(memory, 0, 64 * 4096); // 文件 A：64 块模拟记忆
        byte[] fileB = Arrays.copyOfRange(memory, 64 * 4096, 128 * 4096); // 文件 B：另外 64 块
        OurScheme.Outsourced oA = OurScheme.memAuth(sp, ag, "memA", 1, fileA); // MemAuth 文件 A
        OurScheme.Outsourced oB = OurScheme.memAuth(sp, ag, "memB", 1, fileB); // MemAuth 文件 B
        OurScheme.registerFile(sp, oA.tag); // 登记 A
        OurScheme.registerFile(sp, oB.tag); // 登记 B
        OurScheme.AuditContext ctxA = OurScheme.tpaFetch(sp, ag.id, "memA", ag.u, null); // TPA 获取 A 的元数据
        HomAuthCore.PublicKey pk = ctxA.pk; // 公钥预计算
        int n = oA.file.n; // 块数
        BigInteger q = sp.q; // 群阶

        int acc = 0; // 通过次数
        for (int i = 0; i < trials; i++) { // 1. 诚实审计
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战 10 块
            if (OurScheme.proofVerify(sp, ctxA, ch, OurScheme.proofGen(sp, pk, oA, ch, false))) acc++; // 诚实证明
        } // 结束
        record("honest audit (correctness)", "accept", trials, acc); // 应全部通过

        acc = 0; // 2. 旧验证式上的伪造攻击（对照演示原缺陷真实存在）
        for (int i = 0; i < trials; i++) { // 重复
            BigInteger r = pairing.getZr().newRandomElement().toBigInteger(); // 任意 r
            Element T = ag.Z.duplicate().pow(r); // T = Z^r（不需要任何数据或私钥）
            if (oldVerify(pairing, sp.g, ag.Z, r, T)) acc++; // 旧验证式
        } // 结束
        record("Forgery T=Z^r on OLD scheme (control)", "accept", trials, acc); // 旧方案会被攻破（预期全部通过）

        acc = 0; // 3. 同一攻击用于新方案
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战
            HomAuthCore.MaskedProof f = new HomAuthCore.MaskedProof(); // 伪造证明
            BigInteger r = pairing.getZr().newRandomElement().toBigInteger(); // 任意 r
            f.mu = new BigInteger[pk.s()]; Arrays.fill(f.mu, r); // 令 μ_k = r（伪造）
            f.T = ag.Z.duplicate().pow(r).getImmutable(); // 伪造 T = Z^r
            f.R = pairing.getGT().newRandomElement().getImmutable(); // 任意 R
            if (OurScheme.proofVerify(sp, ctxA, ch, f)) acc++; // 新验证式
        } // 结束
        record("Forgery (T=Z^r) on current scheme", "reject", trials, acc); // 应全部拒绝

        acc = 0; // 4. 删除攻击：删除数据后返回 F=0, T=1
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战
            HomAuthCore.MaskedProof f = new HomAuthCore.MaskedProof(); // 伪造证明
            f.mu = new BigInteger[pk.s()]; Arrays.fill(f.mu, BigInteger.ZERO); // 令 μ = 0（伪造）
            f.T = pairing.getG1().newOneElement().getImmutable(); // T = 单位元
            f.R = pairing.getGT().newOneElement().getImmutable(); // 令 R = 1（伪造）
            if (OurScheme.proofVerify(sp, ctxA, ch, f)) acc++; // 验证
        } // 结束
        record("Deletion attack (mu=0, T=1)", "reject", trials, acc); // 应拒绝

        acc = 0; // 5. 删除数据但保留认证器：可算出正确 T，但 μ 只能猜
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战
            HomAuthCore.MaskedProof f = OurScheme.proofGen(sp, pk, oA, ch, false); // 先得到结构正确的证明
            for (int k = 0; k < f.mu.length; k++) f.mu[k] = pairing.getZr().newRandomElement().toBigInteger(); // 数据已删：μ 用随机值代替
            if (OurScheme.proofVerify(sp, ctxA, ch, f)) acc++; // 验证
        } // 结束
        record("data deleted, tags kept (guess mu)", "reject", trials, acc); // 应拒绝

        acc = 0; // 6. 单块被篡改（且被挑战）
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战
            OurScheme.Outsourced bad = new OurScheme.Outsourced(); // 被篡改的外包包
            bad.file = oA.file.withCorruptedBlock(ch.idx[0], rnd); bad.tags = oA.tags; bad.tag = oA.tag; // 篡改一个被挑战块
            if (OurScheme.proofVerify(sp, ctxA, ch, OurScheme.proofGen(sp, pk, bad, ch, false))) acc++; // 验证
        } // 结束
        record("single challenged block corrupted", "reject", trials, acc); // 应拒绝

        acc = 0; // 7. 块重排（数据与认证器一起交换位置）
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战
            int j1 = ch.idx[0], j2 = (j1 + 1 + rnd.nextInt(n - 1)) % n; // 选两块
            byte[] d = oA.file.data.clone(); // 复制数据
            byte[] tmp = Arrays.copyOfRange(d, j1 * 4096, j1 * 4096 + 4096); // 块 j1
            System.arraycopy(d, j2 * 4096, d, j1 * 4096, 4096); // 块 j2 移到 j1
            System.arraycopy(tmp, 0, d, j2 * 4096, 4096); // 块 j1 移到 j2
            Element[] tg = oA.tags.clone(); Element t1 = tg[j1]; tg[j1] = tg[j2]; tg[j2] = t1; // 认证器同步交换
            OurScheme.Outsourced bad = new OurScheme.Outsourced(); // 外包包
            bad.file = new MemoryFile(d, 4096, sp.sectorBytes); bad.tags = tg; bad.tag = oA.tag; // 组装
            if (OurScheme.proofVerify(sp, ctxA, ch, OurScheme.proofGen(sp, pk, bad, ch, false))) acc++; // 验证
        } // 结束
        record("Block reordering (data+tag moved)", "reject", trials, acc); // 应拒绝

        acc = 0; // 8. 跨文件混合拼接：用文件 B 的同号块（数据+认证器）替换文件 A 的块
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战
            int j = ch.idx[0]; // 被替换的块
            byte[] d = oA.file.data.clone(); // 复制 A
            System.arraycopy(oB.file.data, j * 4096, d, j * 4096, 4096); // 替换为 B 的块 j
            Element[] tg = oA.tags.clone(); tg[j] = oB.tags[j]; // 替换认证器
            OurScheme.Outsourced bad = new OurScheme.Outsourced(); // 组装
            bad.file = new MemoryFile(d, 4096, sp.sectorBytes); bad.tags = tg; bad.tag = oA.tag; // 字段
            if (OurScheme.proofVerify(sp, ctxA, ch, OurScheme.proofGen(sp, pk, bad, ch, false))) acc++; // 验证
        } // 结束
        record("Cross-file mix-and-match", "reject", trials, acc); // 应拒绝

        // 9. 版本更新后重放旧版本（回滚）
        byte[] fileA2 = fileA.clone(); for (int i = 0; i < 4096; i++) fileA2[i] ^= 0x5A; // 版本 2：修改第 0 块
        OurScheme.Outsourced oA2 = OurScheme.memAuth(sp, ag, "memA", 2, fileA2); // 用 ver=2 重新认证
        int regOk = OurScheme.registerFile(sp, oA2.tag); // 登记 ver=2
        OurScheme.AuditContext ctxA2 = OurScheme.tpaFetch(sp, ag.id, "memA", ag.u, pk); // TPA 获取最新版本
        acc = 0; // 计数
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战
            if (OurScheme.proofVerify(sp, ctxA2, ch, OurScheme.proofGen(sp, pk, oA, ch, false))) acc++; // 云端用旧版本(ver=1)数据与认证器应答
        } // 结束
        record("Replay of old version (rollback)", "reject", trials, acc); // 应拒绝
        acc = 0; // 新版本诚实应答
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 10, rnd); // 挑战
            if (OurScheme.proofVerify(sp, ctxA2, ch, OurScheme.proofGen(sp, pk, oA2, ch, false))) acc++; // 新版本
        } // 结束
        record("honest audit of updated version", "accept", trials, acc); // 应通过
        record("registry accepts ver=2 (KS nodes)", "accept", 5, regOk); // 5 个 KS 全部接受
        record("registry re-registration of ver=1", "reject", 5, OurScheme.registerFile(sp, oA.tag)); // 回滚登记应被全部拒绝

        KeyServer.FileTag forged = new KeyServer.FileTag(); // 10. 篡改元数据（改 n）但沿用旧签名
        forged.id = oA2.tag.id; forged.A = oA2.tag.A; forged.name = oA2.tag.name; forged.ver = 3; forged.n = oA2.tag.n - 1; // 字段
        forged.s = oA2.tag.s; forged.len = oA2.tag.len; forged.blockBytes = oA2.tag.blockBytes; forged.sig = oA2.tag.sig; // 旧签名
        record("Forged metadata (old signature)", "reject", 5, OurScheme.registerFile(sp, forged)); // 应拒绝

        OurScheme.Agent mallory = OurScheme.keygen(sp, "agent-M", 4096, null); // 11. 另一密钥签名的标签替换
        KeyServer.FileTag swapped = new KeyServer.FileTag(); // 以 A 的身份、M 的签名
        swapped.id = ag.id; swapped.A = ag.A; swapped.name = "memA"; swapped.ver = 4; swapped.n = oA2.tag.n; swapped.s = oA2.tag.s; // 字段
        swapped.len = oA2.tag.len; swapped.blockBytes = 4096; // 字段
        swapped.sig = OurScheme.blsSign(sp, mallory, CryptoUtil.DS_H3_TAG, CryptoUtil.encode(swapped.meta(), ag.Z.toBytes())); // 他人私钥签名
        record("Tag replaced (signed by another key)", "reject", 5, OurScheme.registerFile(sp, swapped)); // 应拒绝

        int leaks = 0; // 12. 隐私：c=1 时 TPA 计算 μ/v
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 1, rnd); // 挑战块数 c = 1
            HomAuthCore.MaskedProof pr = OurScheme.proofGen(sp, pk, oA2, ch, false); // 掩码证明
            BigInteger guess = pr.mu[0].multiply(ch.v[0].modInverse(q)).mod(q); // TPA 的恢复尝试 m = μ/v
            if (guess.equals(oA2.file.sector(ch.idx[0], 0))) leaks++; // 是否恢复出真实扇区
        } // 结束
        record("c=1 recovery m=mu/v (masked)", "fail", trials, leaks); // 恢复成功次数应为 0
        int leaksPlain = 0; // 对照：无掩码时同一攻击
        for (int i = 0; i < trials; i++) { // 重复
            HomAuthCore.Challenge ch = OurScheme.challenge(sp, n, 1, rnd); // 挑战块数 c = 1
            HomAuthCore.PlainProof pr = HomAuthCore.provePlain(pairing, oA2.file, oA2.tags, ch, false); // 无掩码证明
            BigInteger guess = pr.mu[0].multiply(ch.v[0].modInverse(q)).mod(q); // 恢复尝试 m = μ/v
            if (guess.equals(oA2.file.sector(ch.idx[0], 0))) leaksPlain++; // 是否恢复
        } // 结束
        record("c=1 recovery WITHOUT masking (control)", "succeed", trials, leaksPlain); // 对照组应全部恢复

        OurScheme.SystemParams spBad = OurScheme.setup(pairing, 5, 3, 1); // 13. DKG 中 KS_1 发送不一致份额
        record("Byzantine dealer detected (complaints)", "detect", 1, spBad.complaints > 0 ? 1 : 0); // 应产生投诉
        record("Byzantine dealer disqualified", "detect", 1, spBad.qual[1] ? 0 : 1); // 应被取消资格
        OurScheme.Agent agBad = OurScheme.keygen(spBad, "agent-C", 4096, null); // 其余节点仍可完成密钥生成
        record("keygen succeeds after disqualification", "accept", 1, agBad != null ? 1 : 0); // 应成功

        int detected = 0; // 14. AgentKeyGen 中 KS 返回错误 X_i
        for (int i = 0; i < trials; i++) { // 重复
            BigInteger a = pairing.getZr().newRandomElement().toBigInteger(); // 用户秘密
            Element A = sp.gPow.pow(a).getImmutable(); // 用户承诺 A
            List<KeyServer.KeyGenResponse> resps = new ArrayList<>(); // 响应
            for (KeyServer k : sp.ks) resps.add(k.keygen("agent-D" + i, A)); // 全部节点响应
            resps.get(0).X = resps.get(0).X.add(BigInteger.ONE); // KS_0 作恶
            resps.get(1).X = resps.get(1).X.add(BigInteger.TEN); // KS_1 作恶（t-1 = 2 个恶意节点）
            OurScheme.Agent a2 = OurScheme.finishKeygen(sp, "agent-D" + i, a, A, resps, 4096); // 用户验证并重构
            boolean usedBad = false; // 是否用到了恶意节点（SD=1 或 SD=2）的份额
            if (a2 != null) for (int sdv : a2.S) if (sdv == 1 || sdv == 2) usedBad = true; // 检查集合 S
            if (a2 != null && !usedBad && a2.Z.isEqual(KeyServer.recomputeZ(pairing, sp.D, a2.id, A, a2.S, a2.B))) detected++; // 恶意响应被丢弃且结果正确
        } // 结束
        record("Malicious KS response filtered (t-1 bad)", "detect", trials, detected); // 应全部检测

        KeyServer.UserRegistration rogue = OurScheme.registration(sp, mallory); // 15. 伪造注册：替换 Z
        rogue.id = "agent-R"; // 冒用新身份但 B 值并非为该身份签发
        int rogueOk = 0; for (KeyServer k : sp.ks) if (k.registerUser(rogue)) rogueOk++; // 尝试登记
        record("rogue key registration (unissued B, wrong PoP)", "reject", 5, rogueOk); // 应全部拒绝

        CsvWriter.write(outDir.resolve("security_tests.csv"), "test,expected,trials,accepted_or_succeeded,rejected_or_failed", rows); // 写出 CSV
    } // 结束 run
} // 结束 SecurityTests
