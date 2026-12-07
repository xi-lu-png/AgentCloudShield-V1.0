package hpcc.net; // 网络部署所在包

import hpcc.scheme.KeyServer; // KS 数据结构
import hpcc.scheme.MemoryFile; // 扇区大小
import hpcc.scheme.OurScheme; // 用户侧算法
import it.unisa.dia.gas.jpbc.Element; // 群元素
import it.unisa.dia.gas.jpbc.Pairing; // 配对

import javax.net.ssl.SSLContext; // TLS 上下文
import javax.net.ssl.SSLSocket; // TLS 套接字
import java.io.BufferedInputStream; // 缓冲输入
import java.io.BufferedOutputStream; // 缓冲输出
import java.io.DataInputStream; // 数据输入
import java.io.DataOutputStream; // 数据输出
import java.io.File; // 文件
import java.math.BigInteger; // 大整数
import java.util.ArrayList; // 列表
import java.util.List; // 列表接口
import java.util.concurrent.CompletionService; // 按完成顺序取结果
import java.util.concurrent.ExecutorCompletionService; // 完成服务实现
import java.util.concurrent.ExecutorService; // 线程池
import java.util.concurrent.Executors; // 线程池工厂
import java.util.concurrent.Future; // 异步结果
import java.util.concurrent.TimeUnit; // 时间单位

/**
 * Coordinator / user / TPA side of the multi-process TLS deployment: launches m KS JVMs, runs the DKG,
 * and executes AgentKeyGen and registration in t-of-m (quorum) or m-of-m mode.
 * 多进程 TLS 部署中的协调者/用户/TPA 侧：启动 m 个 KS JVM，执行 DKG，并以 t-of-m（门限）或 m-of-m 模式
 * 执行 AgentKeyGen 与注册。
 */
public final class KSCluster implements AutoCloseable { // 集群控制器
    final int m, t, basePort; // 节点数、门限、基端口
    final Pairing pairing; // 配对
    final SSLContext ctx; // TLS 上下文
    final Process[] procs; // KS 进程
    final Conn[] conns; // 到各 KS 的持久连接
    final ExecutorService pool; // 并行请求线程池
    public OurScheme.SystemParams sp; // 客户端视角的系统参数（P_i、D、g）
    final long timeoutMs; // 单个请求超时

    /** Persistent TLS connection to one KS (re-opened after a timeout). 到单个 KS 的持久 TLS 连接（超时后重建）。 */
    final class Conn { // 连接
        final int j; SSLSocket sock; DataInputStream in; DataOutputStream out; // 节点下标与流
        Conn(int j) { this.j = j; } // 构造
        synchronized Wire.Msg call(int op, byte[]... f) throws Exception { return callT(timeoutMs, op, f); } // 使用默认请求超时

        synchronized Wire.Msg callT(long readTimeoutMs, int op, byte[]... f) throws Exception { // 指定读超时的同步请求-应答
            if (sock == null) { // 需要（重新）连接
                sock = (SSLSocket) ctx.getSocketFactory().createSocket("127.0.0.1", basePort + j); // 建立 TLS 连接
                sock.setTcpNoDelay(true); // 关闭 Nagle
                in = new DataInputStream(new BufferedInputStream(sock.getInputStream())); // 输入流
                out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream())); // 输出流
            } // 结束连接
            sock.setSoTimeout((int) readTimeoutMs); // 本次请求的读超时
            try { Wire.write(out, op, f); return Wire.read(in); } // 发送并等待应答
            catch (Exception e) { try { sock.close(); } catch (Exception ignored) { } sock = null; throw e; } // 失败则丢弃连接
        } // 结束 call
    } // 结束 Conn

    public KSCluster(File codeDir, String props, int m, int t, int basePort, long timeoutMs) throws Exception { // 启动集群
        this.m = m; this.t = t; this.basePort = basePort; this.timeoutMs = timeoutMs; // 保存参数
        this.pairing = hpcc.util.CryptoUtil.loadPairing(props); // 加载配对
        File ks = new File(codeDir, "out" + File.separator + "tls" + File.separator + "hpcc-ks.p12"); // 测试床密钥库
        File pwf = new File(ks.getParentFile(), "hpcc-ks.pass"); // 测试床口令文件（首次运行随机生成，仅存本机、不随包分发）
        if (!pwf.isFile() && ks.isFile()) ks.delete(); // 口令文件缺失时删除旧密钥库，由 keytool 重新生成
        String pass; // 密钥库口令
        if (pwf.isFile()) { // 已有口令文件则读取
            pass = new String(java.nio.file.Files.readAllBytes(pwf.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim(); // 读取
        } else { // 否则随机生成并写入
            pass = java.util.UUID.randomUUID().toString().replace("-", ""); // 随机口令
            ks.getParentFile().mkdirs(); // 确保目录存在
            java.nio.file.Files.write(pwf.toPath(), pass.getBytes(java.nio.charset.StandardCharsets.UTF_8)); // 落盘
        } // 结束口令准备
        Wire.ensureKeystore(ks, pass); // 若无则生成
        this.ctx = Wire.tls(ks, pass); // TLS 上下文
        this.procs = new Process[m]; this.conns = new Conn[m]; // 数组
        this.pool = Executors.newCachedThreadPool(); // 请求线程池
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java"; // java 可执行文件
        String cp = System.getProperty("java.class.path"); // 与当前进程相同的类路径
        for (int i = 0; i < m; i++) { // 启动各 KS 进程
            procs[i] = new ProcessBuilder(java, "-Xmx512m", "-cp", cp, "hpcc.net.KSNodeServer", String.valueOf(i), String.valueOf(m), // 命令行
                    String.valueOf(basePort), props, ks.getAbsolutePath(), pass).redirectErrorStream(true) // 参数
                    .redirectOutput(new File(codeDir, "out" + File.separator + "tls" + File.separator + "ks" + i + ".log")).start(); // 日志
            conns[i] = new Conn(i); // 连接对象
        } // 结束启动
        for (int i = 0; i < m; i++) { // 等待各节点就绪
            long dl = System.currentTimeMillis() + 30000; // 最长 30 s
            while (true) { try { conns[i].call(Wire.OP_PING); break; } catch (Exception e) { if (System.currentTimeMillis() > dl) throw e; Thread.sleep(200); } } // 反复探活
        } // 结束等待
    } // 结束构造

    /** Set the one-way access latency l_i (ms) of every KS. 设置各 KS 的单向接入时延 ℓ_i（毫秒）。 */
    public void setDelays(double[] l) throws Exception { // l 为时延数组
        byte[][] f = new byte[m][]; for (int i = 0; i < m; i++) f[i] = Wire.i32((int) Math.round(l[i] * 1000)); // 以微秒编码
        for (int i = 0; i < m; i++) if (procs[i].isAlive()) conns[i].call(Wire.OP_SET_DELAYS, f); // 发送给存活节点
    } // 结束 setDelays

    /** Set failure mode of KS_i (0 normal, 1 unresponsive). 设置 KS_i 的故障模式（0 正常，1 无响应）。 */
    public void setMode(int i, int mode) throws Exception { conns[i].call(Wire.OP_SET_MODE, Wire.i32(mode)); } // 发送设置

    /** Crash KS_i (kill the process). 使 KS_i 崩溃（杀死进程）。 */
    public void crash(int i) throws Exception { procs[i].destroyForcibly().waitFor(); } // 强制终止

    /** Run the networked DKG; returns the end-to-end latency in ms. 执行网络 DKG，返回端到端时延（ms）。 */
    public double runDkg(int session) throws Exception { // session 为会话号
        OurScheme.SystemParams p = new OurScheme.SystemParams(); // 客户端视角参数
        p.pairing = pairing; p.m = m; p.t = t; p.q = pairing.getZr().getOrder(); // 基本字段
        p.g = pairing.getG1().newRandomElement().getImmutable(); // 公共生成元
        p.gPow = p.g.getElementPowPreProcessing(); p.eg = pairing.getPairingPreProcessingFromElement(p.g); // 预计算
        p.sectorBytes = MemoryFile.sectorBytesFor(p.q); // 扇区大小
        long t0 = System.nanoTime(); // 计时开始
        List<Future<Wire.Msg>> fs = new ArrayList<>(); // 并行启动
        for (int i = 0; i < m; i++) { final int ii = i; fs.add(pool.submit(() -> conns[ii].callT(60000, Wire.OP_DKG_START, Wire.i32(session), p.g.toBytes(), Wire.i32(t)))); } // 发送 START（DKG 需等待全部节点，冷启动的 JVM 可能较慢，故单独使用 60 s 超时）
        p.P = new Element[m]; // 份额公钥
        for (int i = 0; i < m; i++) { Wire.Msg r = fs.get(i).get(); p.P[i] = pairing.getG1().newElementFromBytes(r.f[0]).getImmutable(); p.D = pairing.getG1().newElementFromBytes(r.f[1]).getImmutable(); } // 收集 DONE
        double ms = (System.nanoTime() - t0) / 1e6; // 时延
        this.sp = p; // 保存
        return ms; // 返回
    } // 结束 runDkg

    /** Result of one networked AgentKeyGen. 一次网络 AgentKeyGen 的结果。 */
    public static final class KeyGenResult { // 结果
        public boolean ok; // 是否成功
        public double issueMs; // 密钥签发时延（请求至重构出 b）
        public double localMs; // 本地生成 U 与 PoP 的时间
        public double registerMs; // 注册时延
        public double totalMs; // 总时延
        public OurScheme.Agent agent; // 用户
    } // 结束 KeyGenResult

    /**
     * AgentKeyGen + registration over TLS. quorum=true: proceed after the first t valid responses/acks;
     * quorum=false: wait for all m (an m-of-m design).
     * 通过 TLS 执行 AgentKeyGen 与注册。quorum=true：收到前 t 个有效响应/确认即继续；quorum=false：等待全部 m 个（m-of-m 设计）。
     */
    public KeyGenResult keygen(String id, int blockBytes, boolean quorum) throws Exception { // id 用户身份
        KeyGenResult res = new KeyGenResult(); // 结果
        int need = quorum ? t : m; // 需要的响应数
        BigInteger a; do { a = pairing.getZr().newRandomElement().toBigInteger(); } while (a.signum() == 0); // 用户秘密 a
        long t0 = System.nanoTime(); // 计时
        Element A = sp.gPow.pow(a).getImmutable(); // 用户承诺 A = g^a
        CompletionService<Wire.Msg> cs = new ExecutorCompletionService<>(pool); // 按完成顺序收集
        List<Future<Wire.Msg>> fs = new ArrayList<>(); // 句柄
        for (int i = 0; i < m; i++) { final int ii = i; fs.add(cs.submit(() -> conns[ii].call(Wire.OP_KEYGEN, Wire.str(id), A.toBytes()))); } // 并行请求
        List<KeyServer.KeyGenResponse> resps = new ArrayList<>(); // 有效响应
        OurScheme.Agent ag = null; // 用户
        long deadline = System.currentTimeMillis() + timeoutMs + 200; // 截止时间
        for (int got = 0; got < m; got++) { // 按到达顺序处理
            Future<Wire.Msg> f = cs.poll(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS); // 取下一个完成的响应
            if (f == null) break; // 超时
            Wire.Msg r; try { r = f.get(); } catch (Exception e) { continue; } // 失败的节点（崩溃/超时）
            if (r.f.length < 4 || Wire.i32(r.f[0]) != 1) continue; // 被拒绝
            KeyServer.KeyGenResponse kr = new KeyServer.KeyGenResponse(); // 解析
            kr.sd = Wire.i32(r.f[1]); kr.B = pairing.getG1().newElementFromBytes(r.f[2]).getImmutable(); kr.X = Wire.big(r.f[3]); // 字段
            resps.add(kr); // 加入
            if (resps.size() >= need) { // 达到所需数量
                ag = OurScheme.reconstruct(sp, id, a, A, resps, blockBytes); // 验证并重构（只用前 t 个有效响应）
                if (ag != null) break; // 成功
            } // 结束判断
        } // 结束收集
        res.issueMs = (System.nanoTime() - t0) / 1e6; // 签发时延
        if (ag == null) { res.ok = false; res.totalMs = res.issueMs; drain(fs); return res; } // 失败
        long t1 = System.nanoTime(); // 本地计算计时
        OurScheme.deriveSectorKeys(sp, ag, blockBytes); // 生成 U
        KeyServer.UserRegistration reg = OurScheme.registration(sp, ag); // 构造带 PoP 的注册请求
        byte[][] regBytes = Codec.reg(reg); // 序列化
        res.localMs = (System.nanoTime() - t1) / 1e6; // 本地时间
        long t2 = System.nanoTime(); // 注册计时
        CompletionService<Wire.Msg> cs2 = new ExecutorCompletionService<>(pool); // 按完成顺序
        List<Future<Wire.Msg>> fs2 = new ArrayList<>(); // 句柄
        for (int i = 0; i < m; i++) { final int ii = i; fs2.add(cs2.submit(() -> conns[ii].call(Wire.OP_REGISTER_USER, regBytes))); } // 并行注册
        int acks = 0; // 确认数
        deadline = System.currentTimeMillis() + timeoutMs + 200; // 截止时间
        for (int got = 0; got < m && acks < need; got++) { // 收集确认
            Future<Wire.Msg> f = cs2.poll(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS); // 下一个
            if (f == null) break; // 超时
            try { Wire.Msg r = f.get(); if (r.f.length > 0 && Wire.i32(r.f[0]) == 1) acks++; } catch (Exception ignored) { } // 统计成功确认
        } // 结束收集
        res.registerMs = (System.nanoTime() - t2) / 1e6; // 注册时延
        res.totalMs = (System.nanoTime() - t0) / 1e6; // 总时延
        res.ok = acks >= need; // 成功条件
        res.agent = ag; // 用户
        drain(fs); drain(fs2); // 等待尚未完成的请求结束（不计入时延），避免干扰下一次测量
        return res; // 返回
    } // 结束 keygen

    /** Wait for outstanding requests to finish or time out. 等待未完成的请求结束或超时。 */
    static void drain(List<Future<Wire.Msg>> fs) { // fs 为请求句柄
        for (Future<Wire.Msg> f : fs) { try { f.get(); } catch (Exception ignored) { } } // 逐个等待
    } // 结束 drain

    @Override public void close() { // 关闭集群
        for (int i = 0; i < m; i++) { try { if (procs[i].isAlive()) conns[i].call(Wire.OP_SHUTDOWN); } catch (Exception ignored) { } } // 请求关闭
        for (Process p : procs) { try { p.destroyForcibly().waitFor(); } catch (Exception ignored) { } } // 强制结束
        pool.shutdownNow(); // 关闭线程池
    } // 结束 close
} // 结束 KSCluster
