package hpcc.web; // Web 后端所在包

import com.sun.net.httpserver.HttpExchange; // HTTP 交换
import com.sun.net.httpserver.HttpServer; // JDK 内置 HTTP 服务器
import hpcc.util.CryptoUtil; // 配对加载

import it.unisa.dia.gas.jpbc.Pairing; // 双线性配对

import java.awt.Desktop; // 打开浏览器
import java.io.ByteArrayOutputStream; // 字节缓冲
import java.io.IOException; // IO 异常
import java.io.OutputStream; // 输出流
import java.lang.management.ManagementFactory; // 系统信息
import java.net.InetSocketAddress; // 地址
import java.net.URI; // URI
import java.nio.charset.StandardCharsets; // UTF-8
import java.nio.file.Files; // 文件工具
import java.nio.file.Path; // 路径
import java.nio.file.Paths; // 路径工具
import java.util.ArrayList; // 动态列表
import java.util.Arrays; // 数组工具
import java.util.List; // 列表接口
import java.util.Map; // 映射接口
import java.util.concurrent.Executors; // 线程池工厂

/**
 * Embedded HTTP server of the visualization system: serves the static front-end (web/) and a small
 * JSON REST API backed by the REAL cryptographic core (hpcc.scheme) and the measured CSV datasets.
 * 可视化系统的内嵌 HTTP 服务器：提供静态前端（web/ 目录）与 JSON REST 接口；
 * 接口背后是【真实】密码学内核（hpcc.scheme）与项目自带实测 CSV 数据集。零外部依赖（JDK HttpServer）。
 * 用法：java -cp out;lib/* hpcc.web.WebServer <code 目录> [端口，默认 8787]
 */
public final class WebServer { // 服务器主类
    static final String APP_NAME = "智能体云盾防护系统"; // 软件名
    static final String APP_VER = "V1.0"; // 版本号
    private static Path root; // code 根目录
    private static Path webDir; // 静态资源目录
    private static Path dataDir; // 数据目录
    private static DemoService demo; // 演示服务
    private static final LogBuffer logs = new LogBuffer(); // 全局日志环形缓冲

    public static void main(String[] args) throws Exception { // 程序入口
        root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize(); // 根目录
        int port = (args.length > 1) ? Integer.parseInt(args[1]) : 8787; // 端口
        webDir = root.resolve("web"); // 前端目录
        dataDir = root.resolve("data"); // 数据目录
        captureConsole(); // 接管 stdout/stderr 到日志缓冲
        long t0 = System.nanoTime(); // 计时
        Pairing pairing = CryptoUtil.loadPairing(root.resolve("a.properties").toString()); // 加载 Type A 配对
        demo = new DemoService(pairing); // 演示服务
        demo.setGlobalLog(logs::add); // 注入全局日志
        double loadMs = (System.nanoTime() - t0) / 1e6; // 加载耗时
        boolean lan = Arrays.asList(args).contains("lan"); // 局域网模式：绑定全部网卡，其他设备可访问
        String bind = lan ? "0.0.0.0" : "127.0.0.1"; // 绑定地址（默认仅回环，本机可见）
        HttpServer server = HttpServer.create(new InetSocketAddress(bind, port), 64); // 创建服务
        server.createContext("/", WebServer::handle); // 统一入口
        server.setExecutor(Executors.newFixedThreadPool(8)); // 请求线程池
        server.start(); // 启动
        String url = "http://127.0.0.1:" + port; // 访问地址
        System.out.println("=========================================================="); // 横幅
        System.out.println("  " + APP_NAME + " " + APP_VER); // 软件名
        System.out.println("  服务已启动: " + url + "  （配对加载 " + String.format("%.0f", loadMs) + " ms）"); // 地址
        if (lan) { // 局域网模式提示
            System.out.println("  已启用局域网模式：同网其他设备可通过下列地址访问（需防火墙放行 8787 端口）："); // 提示
            System.out.print(lanUrls(port)); // 枚举本机局域网地址
        }
        System.out.println("  按 Ctrl+C 停止服务"); // 提示
        System.out.println("=========================================================="); // 横幅
        boolean noopen = Arrays.asList(args).contains("noopen"); // 开发调试时可禁止自动开浏览器
        if (!noopen) openBrowser(url); // 自动打开浏览器
        Thread.currentThread().join(); // 常驻
    } // 结束 main

    /** 枚举本机局域网 IPv4 地址，拼出可供他人访问的 URL（局域网模式提示用）。 */
    static String lanUrls(int port) { // 局域网访问地址
        StringBuilder sb = new StringBuilder(); // 结果
        try { // 枚举网卡
            java.util.Enumeration<java.net.NetworkInterface> nis = java.net.NetworkInterface.getNetworkInterfaces(); // 全部网卡
            while (nis.hasMoreElements()) { // 遍历
                java.net.NetworkInterface ni = nis.nextElement(); // 单块网卡
                if (!ni.isUp() || ni.isLoopback()) continue; // 跳过未启用与回环
                java.util.Enumeration<java.net.InetAddress> as = ni.getInetAddresses(); // 该网卡地址
                while (as.hasMoreElements()) { // 遍历
                    java.net.InetAddress a = as.nextElement(); // 单个地址
                    if (a instanceof java.net.Inet4Address && a.isSiteLocalAddress()) // 内网 IPv4（10./172.16-31./192.168.）
                        sb.append("    局域网访问: http://").append(a.getHostAddress()).append(":").append(port).append("\n"); // 追加
                }
            }
        } catch (Exception ignore) { /* 枚举失败时静默 */ }
        return sb.length() == 0 ? "    （未探测到内网 IPv4 地址）\n" : sb.toString(); // 返回
    } // 结束 lanUrls

    /* ==================== 请求分发 ==================== */

    /** Single handler for both /api/* and static files. 统一处理 API 与静态资源。 */
    static void handle(HttpExchange ex) throws IOException { // 输入交换对象
        try { // 统一异常保护
            String path = ex.getRequestURI().getPath(); // 请求路径
            if (path.startsWith("/api/")) api(ex, path.substring(5)); // API
            else staticFile(ex, path); // 静态资源
        } catch (Exception e) { // 任何异常
            try { sendJson(ex, 500, Json.obj("error", String.valueOf(e.getMessage() != null ? e.getMessage() : e))); } catch (IOException ignored) { } // 500 JSON
        } finally { // 收尾
            ex.close(); // 关闭交换
        } // 结束收尾
    } // 结束 handle

    /** Route one API call. 分发一个 API 调用。 */
    @SuppressWarnings("unchecked") // 请求体解析结果泛型
    static void api(HttpExchange ex, String route) throws Exception { // 输入交换与路由
        String query = (ex.getRequestURI().getQuery() == null) ? "" : ex.getRequestURI().getQuery(); // 查询串
        Map<String, String> qs = parseQuery(query); // 解析
        switch (route) { // 按路由分发
            case "ping": { // 心跳
                sendJson(ex, 200, Json.obj("ok", true, "name", APP_NAME, "version", APP_VER)); // 响应
                break; // 完成
            } // 结束 ping
            case "env": { // 运行环境
                Map<String, Object> r = Json.obj(); // 输出
                r.put("app", Json.obj("name", APP_NAME, "version", APP_VER)); // 软件信息
                com.sun.management.OperatingSystemMXBean os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean(); // 系统 Bean
                Map<String, Object> live = Json.obj(); // 实时环境
                live.put("cpu", System.getenv().getOrDefault("PROCESSOR_IDENTIFIER", "unknown")); // CPU
                live.put("cores", Runtime.getRuntime().availableProcessors()); // 线程数
                live.put("memoryGB", Math.round(os.getTotalMemorySize() / 1e8) / 10.0); // 物理内存
                live.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch")); // 操作系统
                live.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version")); // JVM
                live.put("heapGB", Math.round(Runtime.getRuntime().maxMemory() / 1e8) / 10.0); // 最大堆
                r.put("live", live); // 写入
                r.put("csv", CsvData.loadKeyValue(dataDir, "env/environment.csv")); // 既有 environment.csv
                sendJson(ex, 200, r); // 响应
                break; // 完成
            } // 结束 env
            case "pairing": { // 配对与系统参数（含实时统计）
                sendJson(ex, 200, demo.stats()); // 响应
                break; // 完成
            } // 结束 pairing
            case "datasets": sendJson(ex, 200, Json.obj("datasets", CsvData.catalog(dataDir))); break; // 数据集目录
            case "csv": sendJson(ex, 200, CsvData.load(dataDir, qs.getOrDefault("id", ""))); break; // 单个数据集
            case "security": { // 安全测试结果（CSV 回放）
                Map<String, Object> d = CsvData.load(dataDir, "security"); // 加载
                List<Object> rows = (List<Object>) d.get("rows"); // 数据行
                int total = rows.size(), blocked = 0; // 统计
                for (Object o : rows) { // 遍历
                    List<Object> row = (List<Object>) o; // 行
                    String expected = String.valueOf(row.get(1)); // 预期
                    double ok = ((Number) row.get(3)).doubleValue(); // 通过/成功次数
                    boolean good = ("reject".equals(expected) || "fail".equals(expected)) ? ok == 0 : ok == ((Number) row.get(2)).doubleValue(); // 符合预期判定
                    if (good) blocked++; // 计数
                } // 结束遍历
                sendJson(ex, 200, Json.obj("columns", d.get("columns"), "rows", rows, "total", total, "asExpected", blocked)); // 响应
                break; // 完成
            } // 结束 security
            case "stats": sendJson(ex, 200, demo.stats()); break; // 仪表盘统计
            case "attacks": sendJson(ex, 200, Json.obj("attacks", demo.attackCatalog())); break; // 攻击目录
            case "files": sendJson(ex, 200, Json.obj("files", demo.fileList())); break; // 外包文件列表
            case "logs": sendJson(ex, 200, logs.since(Long.parseLong(qs.getOrDefault("since", "0")))); break; // 全局日志
            case "task": { // 任务查询
                Map<String, Object> t = demo.taskJson(qs.getOrDefault("id", "")); // 快照
                if (t == null) sendJson(ex, 404, Json.obj("error", "task not found")); // 不存在
                else sendJson(ex, 200, t); // 响应
                break; // 完成
            } // 结束 task
            case "demo/content": { // 外包文件记忆内容（编辑页用）
                sendJson(ex, 200, demo.contentJson(qs.get("name"))); // 响应
                break; // 完成
            } // 结束 demo/content
            case "demo/staged": { // 上传暂存区清单
                sendJson(ex, 200, demo.stagedInfo()); // 响应
                break; // 完成
            } // 结束 demo/staged
            case "demo/upload": { // 上传文件入暂存区（POST application/octet-stream?filename=…）
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { sendJson(ex, 405, Json.obj("error", "仅支持 POST")); break; } // 校验
                byte[] body = ex.getRequestBody().readAllBytes(); // 读取原始字节
                sendJson(ex, 200, demo.stageUpload(qs.get("filename"), body)); // 入暂存区并响应
                break; // 完成
            } // 结束 demo/upload
            case "demo/upload-clear": { // 清空上传暂存区
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { sendJson(ex, 405, Json.obj("error", "仅支持 POST")); break; } // 校验
                demo.clearStaged(); // 清空
                sendJson(ex, 200, demo.stagedInfo()); // 响应
                break; // 完成
            } // 结束 demo/upload-clear
            case "demo/outsource":
            case "demo/audit":
            case "demo/dkg":
            case "demo/package":
            case "demo/modify":
            case "demo/attack": { // 启动演示任务
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { sendJson(ex, 405, Json.obj("error", "POST required")); break; } // 仅 POST
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8); // 请求体
                Map<String, Object> params = body.isBlank() ? Json.obj() : (Map<String, Object>) Json.parse(body); // 解析 JSON
                String kind = route.substring(5); // 任务类型
                String id = demo.start(kind, params); // 启动
                sendJson(ex, 200, Json.obj("taskId", id)); // 响应
                break; // 完成
            } // 结束 demo
            default: sendJson(ex, 404, Json.obj("error", "unknown api: " + route)); // 未知路由
        } // 结束分发
    } // 结束 api

    /* ==================== 静态资源 ==================== */

    /** Serve one static file from web/ with traversal protection. 提供 web/ 下的静态文件（防目录穿越）。 */
    static void staticFile(HttpExchange ex, String path) throws IOException { // 输入交换与路径
        if (path.equals("/")) path = "/index.html"; // 默认首页
        Path f = webDir.resolve(path.substring(1)).normalize(); // 解析
        if (!f.startsWith(webDir) || !Files.isRegularFile(f)) { // 越界或不存在
            sendJson(ex, 404, Json.obj("error", "not found: " + path)); // 404
            return; // 结束
        } // 结束检查
        byte[] body = Files.readAllBytes(f); // 读文件
        String type = contentType(f.getFileName().toString()); // 内容类型
        ex.getResponseHeaders().set("Content-Type", type); // 头
        ex.getResponseHeaders().set("Cache-Control", "no-store"); // 开发期禁用缓存
        ex.sendResponseHeaders(200, body.length); // 状态与长度
        try (OutputStream os = ex.getResponseBody()) { os.write(body); } // 写出
    } // 结束 staticFile

    /** Content type by extension. 按扩展名映射内容类型。 */
    static String contentType(String name) { // 输入文件名
        String n = name.toLowerCase(); // 小写
        if (n.endsWith(".html")) return "text/html; charset=utf-8"; // 页面
        if (n.endsWith(".css")) return "text/css; charset=utf-8"; // 样式
        if (n.endsWith(".js")) return "application/javascript; charset=utf-8"; // 脚本
        if (n.endsWith(".json")) return "application/json; charset=utf-8"; // JSON
        if (n.endsWith(".svg")) return "image/svg+xml"; // 矢量图
        if (n.endsWith(".png")) return "image/png"; // 位图
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg"; // 照片
        if (n.endsWith(".ico")) return "image/x-icon"; // 图标
        if (n.endsWith(".woff2")) return "font/woff2"; // 字体
        return "application/octet-stream"; // 缺省
    } // 结束 contentType

    /* ==================== 工具 ==================== */

    /** Send a JSON response. 发送 JSON 响应。 */
    static void sendJson(HttpExchange ex, int code, Object body) throws IOException { // 输入交换、状态码、对象
        byte[] b = Json.write(body).getBytes(StandardCharsets.UTF_8); // 序列化
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8"); // 头
        ex.sendResponseHeaders(code, b.length); // 状态与长度
        try (OutputStream os = ex.getResponseBody()) { os.write(b); } // 写出
    } // 结束 sendJson

    /** Parse a URL query string. 解析查询串。 */
    static Map<String, String> parseQuery(String q) { // 输入查询串
        Map<String, String> m = new java.util.LinkedHashMap<>(); // 输出（有序）
        if (q == null || q.isEmpty()) return m; // 空串
        for (String kv : q.split("&")) { // 逐对
            int e = kv.indexOf('='); // 分隔
            if (e <= 0) continue; // 非法对
            m.put(java.net.URLDecoder.decode(kv.substring(0, e), StandardCharsets.UTF_8), // 键
                  java.net.URLDecoder.decode(kv.substring(e + 1), StandardCharsets.UTF_8)); // 值
        } // 结束遍历
        return m; // 返回
    } // 结束 parseQuery

    /** Open the system URL in the default browser (best effort). 尽力用默认浏览器打开系统页面。 */
    static void openBrowser(String url) { // 输入地址
        try { // 首选 Desktop API
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) { // 支持判断
                Desktop.getDesktop().browse(URI.create(url)); // 打开
                return; // 完成
            } // 结束判断
        } catch (Exception ignored) { } // 忽略
        try { Runtime.getRuntime().exec(new String[]{"rundll32", "url.dll,FileProtocolHandler", url}); } catch (Exception ignored) { } // Windows 回退
    } // 结束 openBrowser

    /** Tee stdout/stderr into the ring buffer so the log page can show them. 将标准输出/错误同时写入环形缓冲（供日志页展示）。 */
    static void captureConsole() { // 接管控制台
        System.setOut(new java.io.PrintStream(new TeeStream(System.out, logs), true, StandardCharsets.UTF_8)); // 标准输出
        System.setErr(new java.io.PrintStream(new TeeStream(System.err, logs), true, StandardCharsets.UTF_8)); // 标准错误
    } // 结束 captureConsole

    /** Output stream that mirrors writes into the log buffer (line-split). 镜像写入日志缓冲的输出流（按行切分）。 */
    static final class TeeStream extends OutputStream { // 分流输出
        private final OutputStream out; // 原始流
        private final LogBuffer buf; // 日志缓冲
        private final ByteArrayOutputStream line = new ByteArrayOutputStream(); // 当前行缓冲
        TeeStream(OutputStream out, LogBuffer buf) { this.out = out; this.buf = buf; } // 构造
        @Override public void write(int b) throws IOException { // 单字节
            out.write(b); // 透传
            if (b == '\n') flushLine(); // 换行 → 收行
            else if (b != '\r') line.write(b); // 忽略回车符
        } // 结束 write
        @Override public void write(byte[] b, int off, int len) throws IOException { // 批量
            out.write(b, off, len); // 透传
            for (int i = off; i < off + len; i++) { // 逐字节扫描换行
                if (b[i] == '\n') flushLine(); // 收行
                else if (b[i] != '\r') line.write(b[i]); // 累积
            } // 结束扫描
        } // 结束 write
        private void flushLine() { // 收一行
            String s = line.toString(StandardCharsets.UTF_8); // 转文本
            line.reset(); // 清空
            if (!s.isBlank()) buf.add(s); // 非空行入缓冲
        } // 结束 flushLine
    } // 结束 TeeStream

    /** Ring buffer of the last 2000 console/demo log lines with monotonic sequence numbers. 最近 2000 行日志的环形缓冲（带单调序号）。 */
    static final class LogBuffer { // 日志缓冲
        private static final int CAP = 2000; // 容量
        private final String[] lines = new String[CAP]; // 行存储
        private final long[] seqs = new long[CAP]; // 序号存储
        private long next = 1; // 下一序号
        private int head; // 写指针

        synchronized void add(String line) { // 追加一行
            String stamped = String.format("%tT %s", System.currentTimeMillis(), line); // 加时间戳
            lines[head] = stamped; seqs[head] = next++; // 写入
            head = (head + 1) % CAP; // 环形前进
        } // 结束 add

        @SuppressWarnings("unchecked") // 排序时对 Map 的取值转换
        synchronized Map<String, Object> since(long from) { // 取序号 ≥ from 的行
            List<Object> out = new ArrayList<>(); // 输出
            long max = from; // 最大序号
            for (int i = 0; i < CAP; i++) { // 扫描
                if (lines[i] == null || seqs[i] < from) continue; // 跳过旧行
                out.add(Json.obj("seq", seqs[i], "text", lines[i])); // 加入
                if (seqs[i] > max) max = seqs[i]; // 更新最大序号
            } // 结束扫描
            out.sort((a, b) -> Long.compare((Long) ((Map<String, Object>) a).get("seq"), (Long) ((Map<String, Object>) b).get("seq"))); // 按序号排序
            return Json.obj("lines", out, "next", max + 1); // 返回（next 为下次查询起点）
        } // 结束 since
    } // 结束 LogBuffer
} // 结束 WebServer
