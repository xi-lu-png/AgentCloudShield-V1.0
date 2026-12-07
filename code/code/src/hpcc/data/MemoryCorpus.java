package hpcc.data; // 实验数据所在包

import java.util.Arrays; // 数组工具
import java.util.Random; // 带种子的伪随机数发生器

/**
 * Simulated agent-memory workload: deterministic pseudo-random bytes from fixed seeds.
 * 模拟的智能体记忆负载：由固定种子生成的确定性伪随机字节。
 * All costs of the audited schemes depend only on the data size (every 19-byte sector is encoded into one Z_q
 * element regardless of its content), so simulated data of the same sizes yields the same measurements as real
 * content; fixed seeds make every run reproducible.
 * 被审计方案的全部开销只取决于数据大小（每个 19 字节扇区不论内容如何都编码为一个 Z_q 元素），因此相同大小的模拟数据
 * 与真实内容得到的测量结果相同；固定种子使每次运行都可复现。
 * - prefix(n): the first n bytes of one 16 MB simulated memory stream (single memory files of 1-16 MB);
 *   prefix(n)：一条 16 MB 模拟记忆流的前 n 字节（1–16 MB 的单个记忆文件）；
 * - agent(i): the 512 KB simulated memory archive of agent i (64 agents, one seed each), used for the
 *   multi-agent concurrency and batch-audit experiments.
 *   agent(i)：第 i 个智能体的 512 KB 模拟记忆归档（共 64 个智能体，各用一个种子），用于多智能体并发与批量审计实验。
 */
public final class MemoryCorpus { // 模拟记忆数据
    public static final long SEED = 20260927L; // 单文件记忆流的种子
    public static final int STREAM_BYTES = 16 * 1024 * 1024; // 记忆流长度 16 MB（实验最大文件）
    public static final int AGENTS = 64; // 智能体数量
    public static final int AGENT_BYTES = 512 * 1024; // 每个智能体归档 512 KB

    private final byte[] stream; // 单文件记忆流
    private final byte[][] agents; // 各智能体归档

    private MemoryCorpus(byte[] stream, byte[][] agents) { this.stream = stream; this.agents = agents; } // 私有构造

    /** Generate all simulated data. 生成全部模拟数据。 */
    public static MemoryCorpus generate() { // 无参数：种子固定
        byte[] s = new byte[STREAM_BYTES]; // 记忆流
        new Random(SEED).nextBytes(s); // 填充伪随机字节
        byte[][] a = new byte[AGENTS][]; // 归档数组
        for (int i = 0; i < AGENTS; i++) { a[i] = new byte[AGENT_BYTES]; new Random(SEED + 1 + i).nextBytes(a[i]); } // 每个智能体一个种子
        return new MemoryCorpus(s, a); // 返回
    } // 结束 generate

    /** First `bytes` bytes of the memory stream (a memory file of the requested size). 记忆流的前 bytes 字节（指定大小的记忆文件）。 */
    public byte[] prefix(int bytes) { // bytes 为目标大小
        if (bytes > stream.length) throw new IllegalArgumentException("stream too small: need " + bytes + " have " + stream.length); // 超出长度
        return Arrays.copyOf(stream, bytes); // 截取前缀
    } // 结束 prefix

    /** Memory archive of agent i. 第 i 个智能体的记忆归档。 */
    public byte[] agent(int i) { return agents[i % agents.length]; } // 超出时循环取用

    /** Number of agent archives. 智能体归档数量。 */
    public int agents() { return agents.length; } // 返回数量

    /** Size of the memory stream in bytes. 记忆流字节数。 */
    public int corpusBytes() { return stream.length; } // 返回大小
} // 结束 MemoryCorpus
