package hpcc.scheme; // 方案实现所在包

import java.math.BigInteger; // 扇区整数值

/**
 * Byte-to-field injective sector encoding of an outsourced agent-memory file ("Memory encoding").
 * 外包智能体记忆文件的“字节到有限域”单射扇区编码——「数据外包管理」页结果卡显示的
 * 块数 n 与每块扇区数 s 即由本类计算。
 *
 * The file F (|F| bytes) is split into n = ceil(|F| / L_b) blocks of L_b bytes; every block is split
 * into s = ceil(L_b / L_s) sectors of L_s = floor((|q|-1)/8) bytes (19 bytes for a 160-bit q).
 * Each sector is read as a big-endian unsigned integer m_{jk} in [0, 2^{8 L_s}) subset of Z_q, so the
 * mapping is injective (no hashing, no loss). The last block is zero-padded; |F| is recorded in the
 * signed file tag, so the padding is unambiguous.
 * 文件 F（|F| 字节）被划分为 n = ceil(|F|/L_b) 个 L_b 字节的数据块；每个数据块再划分为
 * s = ceil(L_b/L_s) 个扇区，每个扇区 L_s = floor((|q|-1)/8) 字节（|q|=160 bit 时为 19 字节）。
 * 每个扇区按大端无符号整数解释为 m_{jk} ∈ [0, 2^{8L_s}) ⊂ Z_q，因此映射是单射的（不做哈希、无信息损失）。
 * 最后一个数据块补零；|F| 记录在已签名的文件标签中，因而补齐方式无歧义。
 */
public final class MemoryFile { // 编码后的记忆文件
    public final byte[] data; // 原始文件字节（云端实际存储的内容）
    public final int blockBytes; // 数据块大小 L_b（字节）
    public final int sectorBytes; // 扇区大小 L_s（字节）
    public final int n; // 数据块数 n
    public final int s; // 每块扇区数 s

    /** Build the encoding view of a byte array. 基于字节数组建立编码视图。 */
    public MemoryFile(byte[] data, int blockBytes, int sectorBytes) { // data 为文件内容
        if (blockBytes <= 0 || sectorBytes <= 0) throw new IllegalArgumentException("bad sizes"); // 参数检查
        this.data = data; // 保存文件
        this.blockBytes = blockBytes; // 保存块大小
        this.sectorBytes = sectorBytes; // 保存扇区大小
        this.n = Math.max(1, (data.length + blockBytes - 1) / blockBytes); // 块数 n = ceil(|F|/L_b)
        this.s = (blockBytes + sectorBytes - 1) / sectorBytes; // 扇区数 s = ceil(L_b/L_s)
    } // 结束构造

    /** Sector size for a group order q: floor((|q| - 1) / 8) bytes. 由群阶 q 计算扇区字节数 floor((|q|-1)/8)。 */
    public static int sectorBytesFor(BigInteger q) { // q 为群阶
        return (q.bitLength() - 1) / 8; // 保证 2^{8L_s} < q
    } // 结束 sectorBytesFor

    /** Sector m_{jk} as a non-negative integer (< 2^{8 L_s} < q). 取扇区 m_{jk} 的非负整数值。 */
    public BigInteger sector(int j, int k) { // j 为块下标（0 起），k 为扇区下标（0 起）
        int blockStart = j * blockBytes; // 块起始偏移
        int start = blockStart + k * sectorBytes; // 扇区起始偏移
        int end = Math.min(Math.min(start + sectorBytes, blockStart + blockBytes), data.length); // 扇区结束偏移（不越过块尾与文件尾）
        if (start >= end) return BigInteger.ZERO; // 补齐区域视为 0
        byte[] buf = new byte[sectorBytes]; // 定长缓冲（尾部不足处补 0）
        System.arraycopy(data, start, buf, 0, end - start); // 拷贝扇区字节
        return new BigInteger(1, buf); // 按大端无符号整数解析
    } // 结束 sector

    /** All sectors of block j. 取第 j 个数据块的全部扇区。 */
    public BigInteger[] sectors(int j) { // j 为块下标
        BigInteger[] out = new BigInteger[s]; // 输出数组
        for (int k = 0; k < s; k++) out[k] = sector(j, k); // 逐扇区解析
        return out; // 返回
    } // 结束 sectors

    /** A copy of the file in which block j is overwritten with random bytes (corruption test). 生成一个把第 j 块改写为其他内容的副本（用于篡改测试）。 */
    public MemoryFile withCorruptedBlock(int j, java.util.Random rnd) { // j 为被篡改的块
        byte[] copy = data.clone(); // 复制文件
        int start = j * blockBytes; // 块起点
        int end = Math.min(start + blockBytes, copy.length); // 块终点
        for (int i = start; i < end; i++) copy[i] = (byte) rnd.nextInt(256); // 用随机字节覆盖
        return new MemoryFile(copy, blockBytes, sectorBytes); // 返回新视图
    } // 结束 withCorruptedBlock
} // 结束 MemoryFile
