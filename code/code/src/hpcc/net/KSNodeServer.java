package hpcc.net; // 网络部署所在包

import hpcc.scheme.DKG; // Feldman 可验证秘密共享
import hpcc.scheme.KeyServer; // KS 逻辑
import hpcc.util.CryptoUtil; // 配对加载
import it.unisa.dia.gas.jpbc.Element; // 群元素
import it.unisa.dia.gas.jpbc.ElementPowPreProcessing; // 固定底数表
import it.unisa.dia.gas.jpbc.Pairing; // 配对
import it.unisa.dia.gas.jpbc.PairingPreProcessing; // 配对预计算

import javax.net.ssl.SSLContext; // TLS 上下文
import javax.net.ssl.SSLServerSocket; // TLS 服务端套接字
import javax.net.ssl.SSLSocket; // TLS 套接字
import java.io.BufferedInputStream; // 缓冲输入
import java.io.BufferedOutputStream; // 缓冲输出
import java.io.DataInputStream; // 数据输入
import java.io.DataOutputStream; // 数据输出
import java.io.File; // 文件
import java.math.BigInteger; // 大整数
import java.util.ArrayList; // 列表
import java.util.List; // 列表接口
import java.util.Map; // 映射
import java.util.concurrent.ConcurrentHashMap; // 线程安全映射

/**
 * One key server running as an independent JVM process, reachable over mutually-authenticated TLS 1.3.
 * 以独立 JVM 进程运行的单个密钥服务器，通过双向认证的 TLS 1.3 访问。
 * Network latency is emulated per link: a message from x to y is delayed by l_x + l_y, where l is the
 * one-way access latency of each endpoint (0 for the user/TPA/coordinator host).
 * 网络时延按链路仿真：从 x 发往 y 的报文延迟 ℓ_x + ℓ_y，ℓ 为各端点的单向接入时延（用户/TPA/协调者主机为 0）。
 * Usage: java hpcc.net.KSNodeServer <index> <m> <basePort> <a.properties> <keystore.p12> <storepass>
 * 用法：java hpcc.net.KSNodeServer <下标> <m> <基端口> <a.properties> <密钥库> <口令>
 */
public final class KSNodeServer { // KS 进程
    final int idx, m, basePort; // 本节点下标、节点总数、基端口
    final Pairing pairing; // 配对
    final SSLContext ctx; // TLS 上下文
    volatile double[] delays; // 各节点单向接入时延 ℓ（ms）
    volatile int mode = 0; // 故障模式：0 正常，1 无响应（遗漏故障）
    volatile KeyServer ks; // KS 逻辑（DKG 后创建）
    final Map<Integer, Map<Integer, byte[][]>> shares = new ConcurrentHashMap<>(); // 会话 -> (发起者 -> 份额报文)
    final Map<Integer, PeerConn> peers = new ConcurrentHashMap<>(); // 到其他 KS 的持久连接

    KSNodeServer(int idx, int m, int basePort, String props, File keystore, String pass) throws Exception { // 构造
        this.idx = idx; this.m = m; this.basePort = basePort; // 保存参数
        this.pairing = CryptoUtil.loadPairing(props); // 加载配对
        this.ctx = Wire.tls(keystore, pass); // TLS 上下文
        this.delays = new double[m]; // 默认时延 0
    } // 结束构造

    /** Persistent TLS connection to a peer KS. 到对等 KS 的持久 TLS 连接。 */
    final class PeerConn { // 对等连接
        final SSLSocket sock; final DataInputStream in; final DataOutputStream out; // 套接字与流
        PeerConn(int j) throws Exception { // j 为对等节点下标
            sock = (SSLSocket) ctx.getSocketFactory().createSocket("127.0.0.1", basePort + j); // 建立 TLS 连接
            sock.setTcpNoDelay(true); // 关闭 Nagle，避免额外时延
            in = new DataInputStream(new BufferedInputStream(sock.getInputStream())); // 输入流
            out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream())); // 输出流
        } // 结束构造
        synchronized Wire.Msg call(int op, byte[]... f) throws Exception { Wire.write(out, op, f); return Wire.read(in); } // 同步请求-应答
    } // 结束 PeerConn

    PeerConn peer(int j) throws Exception { // 获取或建立到 KS_j 的连接
        PeerConn c = peers.get(j); // 查缓存
        if (c == null) { c = new PeerConn(j); peers.put(j, c); } // 新建
        return c; // 返回
    } // 结束 peer

    /** Accept loop. 接收连接循环。 */
    void serve() throws Exception { // 服务主循环
        SSLServerSocket ss = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(basePort + idx); // 监听端口
        ss.setNeedClientAuth(true); // 要求客户端证书（双向认证）
        System.out.println("KS" + idx + " listening on " + (basePort + idx)); // 启动提示
        while (true) { // 持续接收
            SSLSocket s = (SSLSocket) ss.accept(); // 接收连接
            s.setTcpNoDelay(true); // 关闭 Nagle
            Thread th = new Thread(() -> handle(s), "ks" + idx + "-conn"); // 每连接一个线程
            th.setDaemon(true); // 守护线程
            th.start(); // 启动
        } // 结束循环
    } // 结束 serve

    /** Handle one connection. 处理一个连接上的全部请求。 */
    void handle(SSLSocket s) { // s 为连接
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream())); // 输入流
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) { // 输出流
            while (true) { // 循环处理请求
                Wire.Msg msg = Wire.read(in); // 读取请求
                double my = delays[idx]; // 本节点单向时延
                switch (msg.op) { // 按操作码分派
                    case Wire.OP_PING: Wire.write(out, Wire.OP_ACK); break; // 探活
                    case Wire.OP_SET_DELAYS: { // 设置时延（单位：微秒）
                        double[] d = new double[m]; for (int i = 0; i < m; i++) d[i] = Wire.i32(msg.f[i]) / 1000.0; // 解析
                        delays = d; Wire.write(out, Wire.OP_ACK); break; // 保存并确认
                    }
                    case Wire.OP_SET_MODE: mode = Wire.i32(msg.f[0]); Wire.write(out, Wire.OP_ACK); break; // 设置故障模式
                    case Wire.OP_SHUTDOWN: Wire.write(out, Wire.OP_ACK); System.exit(0); break; // 关闭
                    case Wire.OP_DKG_SHARE: { // 收到对等节点的份额
                        int session = Wire.i32(msg.f[0]), dealer = Wire.i32(msg.f[1]); // 会话与发起者
                        Map<Integer, byte[][]> mp = shares.computeIfAbsent(session, k -> new ConcurrentHashMap<>()); // 会话缓存
                        mp.put(dealer, msg.f); // 保存
                        synchronized (shares) { shares.notifyAll(); } // 唤醒等待中的 DKG 线程
                        Wire.write(out, Wire.OP_ACK); break; // 确认
                    }
                    case Wire.OP_DKG_START: { // 协调者启动 DKG
                        Wire.sleepMs(my); // 协调者 -> 本节点 的单向时延
                        byte[][] done = runDkg(Wire.i32(msg.f[0]), msg.f[1], Wire.i32(msg.f[2])); // 执行 DKG
                        Wire.sleepMs(my); // 本节点 -> 协调者 的单向时延
                        Wire.write(out, Wire.OP_DKG_DONE, done); break; // 返回结果
                    }
                    case Wire.OP_KEYGEN: { // 用户请求密钥份额
                        if (mode == 1) break; // 无响应模式：不回复
                        Wire.sleepMs(2 * my); // 往返时延 2ℓ_i
                        KeyServer.KeyGenResponse r = ks.keygen(Wire.str(msg.f[0]), pairing.getG1().newElementFromBytes(msg.f[1]).getImmutable()); // 生成响应
                        if (r == null) Wire.write(out, Wire.OP_ACK, Wire.i32(0)); // 拒绝
                        else Wire.write(out, Wire.OP_ACK, Wire.i32(1), Wire.i32(r.sd), r.B.toBytes(), Wire.big(r.X)); // 返回 <B_i, X_i>
                        break; // 结束
                    }
                    case Wire.OP_REGISTER_USER: { // 用户注册
                        if (mode == 1) break; // 无响应
                        Wire.sleepMs(2 * my); // 往返时延
                        boolean ok = ks.registerUser(Codec.reg(pairing, msg.f)); // 核对并登记
                        Wire.write(out, Wire.OP_ACK, Wire.i32(ok ? 1 : 0)); break; // 确认
                    }
                    case Wire.OP_REGISTER_FILE: { // 文件标签登记
                        if (mode == 1) break; // 无响应
                        Wire.sleepMs(2 * my); // 往返时延
                        boolean ok = ks.registerFile(Codec.tag(pairing, msg.f)); // 验证签名与版本并登记
                        Wire.write(out, Wire.OP_ACK, Wire.i32(ok ? 1 : 0)); break; // 确认
                    }
                    case Wire.OP_QUERY_FILE: { // TPA 查询文件标签
                        if (mode == 1) break; // 无响应
                        Wire.sleepMs(2 * my); // 往返时延
                        KeyServer.FileTag t = ks.queryFile(Wire.str(msg.f[0]), Wire.str(msg.f[1])); // 查询
                        if (t == null) Wire.write(out, Wire.OP_ACK); else Wire.write(out, Wire.OP_ACK, Codec.tag(t)); // 返回
                        break; // 结束
                    }
                    default: Wire.write(out, Wire.OP_ACK); // 未知操作码
                } // 结束分派
            } // 结束循环
        } catch (Exception e) { // 连接关闭或出错
            try { s.close(); } catch (Exception ignored) { } // 关闭连接
        } // 结束 try
    } // 结束 handle

    /**
     * Feldman-VSS DKG over TLS: deal, send shares to every peer (delay l_i + l_j), wait for all shares,
     * verify them against the commitments, and derive gamma_i, all P_j and D.
     * 通过 TLS 执行 Feldman-VSS DKG：生成多项式，向每个对等节点发送份额（时延 ℓ_i+ℓ_j），等待全部份额，
     * 用承诺验证后导出 γ_i、全部 P_j 与 D。（投诉处理在进程内实现中测试；此处测量无故障 DKG 的时延。）
     */
    byte[][] runDkg(int session, byte[] gBytes, int t) throws Exception { // session 会话号，gBytes 公共生成元，t 门限
        Element g = pairing.getG1().newElementFromBytes(gBytes).getImmutable(); // 公共生成元 g
        ElementPowPreProcessing gPow = g.getElementPowPreProcessing(); // g 的固定底数表
        PairingPreProcessing eg = pairing.getPairingPreProcessingFromElement(g); // g 的配对预计算
        KeyServer k = new KeyServer(idx, pairing, g, gPow, eg); // 新建 KS 逻辑
        BigInteger q = pairing.getZr().getOrder(); // 群阶
        DKG.Dealing d = DKG.deal(pairing, gPow, t, idx); // 生成多项式与承诺
        k.dealing = d; // 保存
        Map<Integer, byte[][]> mine = shares.computeIfAbsent(session, x -> new ConcurrentHashMap<>()); // 本会话份额缓存
        List<Thread> senders = new ArrayList<>(); // 发送线程
        for (int j = 0; j < m; j++) { // 向每个节点发送份额
            List<byte[]> f = new ArrayList<>(); // 报文字段
            f.add(Wire.i32(session)); f.add(Wire.i32(idx)); f.add(Wire.i32(t)); // 会话、发起者、t
            for (Element c : d.commits) f.add(c.toBytes()); // Feldman 承诺
            f.add(Wire.big(DKG.evalShare(d.coeffs, j + 1, q))); // 份额 f_i(SD_j)
            byte[][] fa = f.toArray(new byte[0][]); // 数组
            if (j == idx) { mine.put(idx, fa); continue; } // 自己的份额直接保存
            final int jj = j; // lambda 用
            Thread th = new Thread(() -> { // 并发发送
                try { Wire.sleepMs(delays[idx] + delays[jj]); peer(jj).call(Wire.OP_DKG_SHARE, fa); } catch (Exception e) { System.err.println("send share failed: " + e); } // 延迟后发送
            }); // 结束线程体
            th.start(); senders.add(th); // 启动
        } // 结束发送
        long deadline = System.currentTimeMillis() + 30000; // 最长等待 30 s
        synchronized (shares) { // 等待全部份额
            while (mine.size() < m && System.currentTimeMillis() < deadline) shares.wait(50); // 条件等待
        } // 结束等待
        int complaints = 0; // 投诉计数
        BigInteger gamma = BigInteger.ZERO; // 份额 γ_i 或挑战 γ_i
        List<Element[]> commits = new ArrayList<>(); // 全部发起者承诺
        for (int i = 0; i < m; i++) { // 验证并累加
            byte[][] f = mine.get(i); // 发起者 i 的报文
            if (f == null) { complaints++; continue; } // 缺失视为投诉（不纳入 QUAL）
            int tt = Wire.i32(f[2]); // 门限
            Element[] c = new Element[tt]; for (int x = 0; x < tt; x++) c[x] = pairing.getG1().newElementFromBytes(f[3 + x]).getImmutable(); // 承诺
            BigInteger sh = Wire.big(f[3 + tt]); // 份额
            if (!DKG.verifyShare(pairing, gPow, c, idx + 1, sh)) { complaints++; continue; } // Feldman 检查
            gamma = gamma.add(sh); commits.add(c); // 累加
        } // 结束验证
        k.gamma = gamma.mod(q); // 保存 γ_i
        k.P = new Element[m]; // 全部份额公钥
        for (int j = 0; j < m; j++) k.P[j] = DKG.publicKeyShare(pairing, commits, j + 1); // 由承诺导出 P_j
        k.D = DKG.systemPublicKey(pairing, commits); // 系统公钥 D
        this.ks = k; // 发布 KS 逻辑
        for (Thread th : senders) th.join(); // 等待发送完成
        shares.remove(session); // 清理会话
        return new byte[][]{k.P[idx].toBytes(), k.D.toBytes(), Wire.i32(complaints)}; // 返回 P_i、D、投诉数
    } // 结束 runDkg

    public static void main(String[] args) throws Exception { // 进程入口
        new KSNodeServer(Integer.parseInt(args[0]), Integer.parseInt(args[1]), Integer.parseInt(args[2]), args[3], new File(args[4]), args[5]).serve(); // 启动服务
    } // 结束 main
} // 结束 KSNodeServer
