package hpcc.net; // 网络部署所在包

import javax.net.ssl.KeyManagerFactory; // 密钥管理器工厂
import javax.net.ssl.SSLContext; // TLS 上下文
import javax.net.ssl.TrustManagerFactory; // 信任管理器工厂
import java.io.DataInputStream; // 数据输入流
import java.io.DataOutputStream; // 数据输出流
import java.io.File; // 文件
import java.io.FileInputStream; // 文件输入
import java.io.IOException; // IO 异常
import java.math.BigInteger; // 大整数
import java.nio.charset.StandardCharsets; // UTF-8 编码
import java.security.KeyStore; // 密钥库

/**
 * Wire format and TLS helpers for the multi-process KS deployment.
 * 多进程 KS 部署的报文格式与 TLS 工具。
 * Message = int opcode, int fieldCount, then fieldCount length-prefixed byte fields.
 * 报文格式 = int 操作码、int 字段数，随后是若干带长度前缀的字节字段。
 */
public final class Wire { // 报文工具
    private Wire() {} // 禁止实例化

    public static final int OP_PING = 1; // 探活
    public static final int OP_DKG_START = 2; // 协调者启动 DKG（携带 g、m、t）
    public static final int OP_DKG_SHARE = 3; // KS 之间发送份额与 Feldman 承诺
    public static final int OP_DKG_DONE = 4; // KS 完成 DKG（返回 P_i、D、投诉数）
    public static final int OP_KEYGEN = 5; // 用户请求 <B_i, X_i>
    public static final int OP_REGISTER_USER = 6; // 用户注册（带 PoP）
    public static final int OP_REGISTER_FILE = 7; // 登记文件标签
    public static final int OP_QUERY_FILE = 8; // TPA 查询最新文件标签
    public static final int OP_SET_DELAYS = 9; // 设置各节点单向接入时延 ℓ_i（ms）
    public static final int OP_SET_MODE = 10; // 设置故障模式（0 正常，1 无响应）
    public static final int OP_SHUTDOWN = 11; // 关闭节点
    public static final int OP_ACK = 12; // 通用确认

    /** Send one message. 发送一条报文。 */
    public static void write(DataOutputStream out, int op, byte[]... fields) throws IOException { // out 为输出流
        out.writeInt(op); // 操作码
        out.writeInt(fields.length); // 字段数
        for (byte[] f : fields) { out.writeInt(f.length); out.write(f); } // 逐字段写长度与内容
        out.flush(); // 刷新
    } // 结束 write

    /** A received message. 收到的报文。 */
    public static final class Msg { public int op; public byte[][] f; } // 操作码与字段

    /** Receive one message. 接收一条报文。 */
    public static Msg read(DataInputStream in) throws IOException { // in 为输入流
        Msg m = new Msg(); // 新建报文
        m.op = in.readInt(); // 操作码
        int n = in.readInt(); // 字段数
        m.f = new byte[n][]; // 字段数组
        for (int i = 0; i < n; i++) { int len = in.readInt(); m.f[i] = new byte[len]; in.readFully(m.f[i]); } // 读取各字段
        return m; // 返回
    } // 结束 read

    public static byte[] i32(int v) { return hpcc.util.CryptoUtil.intToBytes(v); } // int -> 4 字节
    public static int i32(byte[] b) { return ((b[0] & 0xff) << 24) | ((b[1] & 0xff) << 16) | ((b[2] & 0xff) << 8) | (b[3] & 0xff); } // 4 字节 -> int
    public static byte[] str(String s) { return s.getBytes(StandardCharsets.UTF_8); } // 字符串 -> UTF-8
    public static String str(byte[] b) { return new String(b, StandardCharsets.UTF_8); } // UTF-8 -> 字符串
    public static byte[] big(BigInteger v) { return v.toByteArray(); } // 大整数 -> 字节
    public static BigInteger big(byte[] b) { return new BigInteger(b); } // 字节 -> 大整数

    /** Create the PKCS#12 keystore with a self-signed EC certificate via keytool (testbed PKI). 若不存在则用 keytool 生成自签名 EC 证书的 PKCS#12 密钥库（测试床 PKI）。 */
    public static void ensureKeystore(File ks, String pass) throws Exception { // ks 为密钥库路径
        if (ks.exists()) return; // 已存在则跳过
        ks.getParentFile().mkdirs(); // 创建目录
        String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool"; // keytool 路径
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "hpcc", "-keyalg", "EC", "-groupname", "secp256r1", // 生成 P-256 密钥
                "-sigalg", "SHA256withECDSA", "-dname", "CN=hpcc-ks", "-validity", "3650", "-keystore", ks.getAbsolutePath(), // 证书参数
                "-storetype", "PKCS12", "-storepass", pass, "-keypass", pass).inheritIO().start(); // 口令
        if (p.waitFor() != 0) throw new IllegalStateException("keytool failed"); // 检查退出码
    } // 结束 ensureKeystore

    /** TLS 1.3 context with mutual authentication (same testbed certificate as identity and trust anchor). 构造双向认证的 TLS 1.3 上下文。 */
    public static SSLContext tls(File ks, String pass) throws Exception { // ks 为密钥库
        KeyStore store = KeyStore.getInstance("PKCS12"); // PKCS#12 密钥库
        try (FileInputStream in = new FileInputStream(ks)) { store.load(in, pass.toCharArray()); } // 加载
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); // 密钥管理器
        kmf.init(store, pass.toCharArray()); // 初始化
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); // 信任管理器
        tmf.init(store); // 以同一证书作为信任锚
        SSLContext ctx = SSLContext.getInstance("TLSv1.3"); // TLS 1.3 协议
        ctx.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null); // 初始化
        return ctx; // 返回
    } // 结束 tls

    /** Sleep helper for latency emulation. 时延仿真用的休眠。 */
    public static void sleepMs(double ms) { // ms 为毫秒
        if (ms <= 0) return; // 非正数不休眠
        try { Thread.sleep((long) ms, (int) ((ms - Math.floor(ms)) * 1e6)); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } // 休眠
    } // 结束 sleepMs
} // 结束 Wire
