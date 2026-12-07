# 智能体云盾防护系统 V1.0

面向智能体（AI Agent）外包记忆数据的**门限分布式公开审计与篡改取证系统**，提供 3D 可视化演示与验证平台。前后端一体、完全离线运行、一键启动：Java 后端执行真实的配对密码运算（JPBC Type A 双线性配对），浏览器前端以 3D 态势、图表和任务流将全过程可视化——所有演示均为真实计算，而非动画模拟。

---

## 系统演示视频

完整的系统界面功能演示录制（26 秒，涵盖八大功能模块的实际操作过程）。**点击下方封面图即可在线观看**（1280×658 网页版，约 9.7 MB，jsDelivr CDN 分发，中国大陆网络可流畅播放）：

[![系统演示视频封面](https://cdn.jsdelivr.net/gh/xi-lu-png/AgentCloudShield-V1.0@6149177e405e50de6622e4f062e570bb293346a2/%E5%BC%80%E6%BA%90%E9%A1%B9%E7%9B%AE/demo-cover.png)](https://cdn.jsdelivr.net/gh/xi-lu-png/AgentCloudShield-V1.0@a8e9aafa2347660d0e5196baef309de8506be7c9/%E5%BC%80%E6%BA%90%E9%A1%B9%E7%9B%AE/demo-compressed.mp4)

<video src="https://raw.githubusercontent.com/xi-lu-png/AgentCloudShield-V1.0/main/%E5%BC%80%E6%BA%90%E9%A1%B9%E7%9B%AE/demo-compressed.mp4" controls width="720"></video>

> 观看原始录制（2240×1150，约 35 MB）：
> ① [GitHub 文件页观看原版](https://github.com/xi-lu-png/AgentCloudShield-V1.0/blob/main/开源项目/系统界面录制.mp4)；
> ② [下载原版到本地观看（Release 附件）](https://github.com/xi-lu-png/AgentCloudShield-V1.0/releases/download/V0.1.0/demo-ui-walkthrough.mp4)。

---

## 1. 项目解决什么问题

智能体将大量长期记忆数据外包到不受控的云存储后，面临三类现实问题：

1. **云端不可信**：云存储服务商可能篡改、删除、回滚甚至伪造智能体的记忆数据，而智能体自身无法一直在线核对全量数据；
2. **审计的两难**：传统完整性校验要么把数据全部下载回来（带宽开销不可接受），要么让第三方审计者直接接触明文（隐私泄露）；单一密钥服务器又会成为单点信任瓶颈；
3. **方案难以验证**：伪造证明、删除攻击、版本回滚、拜占庭节点等攻击到底能否被防住，缺少一个可运行、可复现、可直观展示的验证环境。

本系统给出的完整回答：

| 问题 | 本系统的解法 |
|---|---|
| 云端数据可被篡改/删除 | 扇区同态认证器 + 公开可验证性：任何第三方审计者（TPA）可凭挑战-证明协议验证完整性，无需持有数据 |
| 审计者可见明文 | 随机掩码证明（μ_k = r_k + γ·μ'_k，γ = H4(R)）：审计方全程接触不到数据内容，且掩码证明恒为 **4576 字节**，与挑战块数无关 |
| 单点信任 | **m 取 t 门限密钥服务器（KS）集群**：Feldman 可验证秘密共享 DKG、注册时私钥持有证明（PoP）、文件标签为所有者 BLS 签名且版本号严格单调递增（抗回滚），默认 m=5、t=3 |
| 篡改后无法定位 | 块级 SHA-256 基线诊断：审计拒绝时精确报告"N 块偏离"，定位到具体被篡改块 |
| 安全性难以展示 | **15 种交互攻击真实重跑**（伪造、删除、重排、跨文件拼接、回滚、拜占庭 DKG、恶意 KS 等）+ **21 项安全测试明细回放** |
| 性能结论难以复核 | **14 组内置实验数据集**（参数敏感性/方案对比/分布式部署）页面级回放，含均值、标准差与 95% 置信区间 |

## 2. 主要功能

### 2.1 八大功能模块（浏览器左侧导航）

| 路由 | 模块 | 功能 |
|---|---|---|
| `#/overview` | 3D 态势总览 | three.js 三维数字沙盘：智能体—云存储—KS 集群—TPA 四实体拓扑，五大核心算法（MemSetup / AgentKeyGen / MemAuth / ProofGen / ProofVerify）协议流演示，与真实审计任务实时联动 |
| `#/outsource` | 数据外包管理 | 生成模拟记忆文件（16KB–4MB、块 1–32KB 可调）、真实执行分块→扇区编码→同态标签生成→KS 集群登记全流程；支持文件上传打包外包、记忆内容在线修改 |
| `#/audit` | 审计任务中心 | 发起真实审计任务：元数据获取→生成挑战→云端 ProofGen（含掩码）→TPA ProofVerify（2 次配对运算）→完整性诊断，逐步展示耗时与结果 |
| `#/tamper` | 篡改与审计取证 | 对已外包文件实施内容篡改/重打标/二进制改写，再审计演示"攻击必被检出"；块级基线诊断定位偏离块，并给出挑战数 c 与漏检概率的量化关系 |
| `#/security` | 安全攻击实验室 | 15 种交互攻击真实重跑（每种 1–50 次试验可调），含旧方案可被伪造的对照演示；21 项安全测试明细（CSV 回放）与"符合预期"统计 |
| `#/performance` | 性能分析中心 | 12 组性能实验数据回放：块大小/块数/KS 节点数/门限取值敏感性，与 LW-IDPDP 基线方案对比（标签生成、审计时延、通信量、存储开销、掩码消融），并发审计与批量验证加速比 |
| `#/cluster` | 集群与密钥管理 | 门限 KS 集群拓扑与密钥生命周期管理演示；多进程 TLS 1.3 集群部署、广域网时延（0–100ms）与崩溃/遗漏故障注入实验数据回放 |
| `#/system` | 系统设置与日志 | 运行环境基线（硬件/JVM/配对参数，environment.csv 回放 + 实时采集）、全局操作日志流 |

### 2.2 核心技术特性

- **真实密码学后端**：JPBC 2.0.0 Type A 对称配对（|q|=160 bit，|p|=512 bit），认证器 T_j = (H3(BLK‖ID‖A‖name‖ver‖j) · Π u_k^{m_jk})^b，域分离哈希 H1–H4，字节→19 字节扇区的单射有限域编码；
- **门限分布式密钥**：Feldman VSS DKG（含投诉处理），m∈[3,11]、t∈[1,m] 页面可调，支持拜占庭发起者注入演示；
- **隐私保护审计**：掩码证明恒长 4576 B；掩码验证等式 `R·e(T,g)^γ == e(C_H,Z)^γ·Π Y_k^{μ_k}`（仅 2 次配对）；
- **批量验证**：多智能体归档批量验证加速（K=1–64 数据回放）；
- **零外部依赖部署**：内嵌 JDK 自带 HTTP 服务（默认端口 8787），无容器、无数据库、无构建工具、无需联网；密码学库随包携带；
- **前后端纯原生**：Java 17+ 后端 22 个源文件；前端原生 ES5 + three.js，8 个模块页面按需加载。

## 3. 安装方法

### 3.1 环境要求

| 项目 | 要求 |
|---|---|
| 操作系统 | Windows 10/11（64 位）；Linux/macOS 可用命令行方式运行 |
| Java | **Java 17 及以上**。包内 `out/` 已附预编译类文件（Java 17 兼容），仅有 JRE 也可运行；若 `out/` 缺失需从源码编译，则要求完整 JDK（javac 在 PATH 中） |
| 浏览器 | Chrome / Edge 等现代浏览器（3D 场景需支持 WebGL） |
| 内存 | 4 GB 以上（服务默认 -Xmx4g） |
| 网络 | 无需联网，全部功能离线运行 |

### 3.2 安装步骤

本系统为绿色免安装结构，无需注册表/服务安装：

1. 解压（或克隆）本项目到任意目录，**路径含中文或空格均可**；
2. Windows：双击 **`run_gui.bat`** 即完成"检查（必要时编译）→ 启动服务 → 自动打开浏览器"全过程；
3. Linux/macOS（或希望手动启动）：

```bash
cd 项目根目录
CP="lib/jpbc-api-2.0.0.jar:lib/jpbc-plaf-2.0.0.jar:lib/jpbc-crypto-2.0.0.jar:lib/bcprov-jdk16-1.46.jar"
# 如 out/ 已存在可跳过编译
javac -encoding UTF-8 -cp "$CP" -d out $(find src -name "*.java")
java -Xmx4g -cp "out:$CP" hpcc.web.WebServer . 8787
```

主类参数：`hpcc.web.WebServer <根目录> <端口> [lan] [noopen]`（`lan`=绑定全部网卡开放局域网访问；`noopen`=不自动打开浏览器）。

依赖说明：`lib/` 内已携带 JPBC 2.0.0（api/plaf/crypto）与 BouncyCastle bcprov-jdk16-1.46，**无需另行下载任何依赖**。

## 4. 使用方法

### 4.1 启动与访问

- 启动后浏览器自动打开 **http://127.0.0.1:8787**（未自动打开时手动访问即可），默认进入 3D 态势总览页；
- 关闭黑色控制台窗口即停止服务；演示任务数据驻留内存，随服务关闭而清空（设计行为）。

### 4.2 推荐操作流（完整体验一轮防护闭环）

1. **数据外包管理**页：填写文件名（如 `demo-mem.mem`）、大小（如 256KB）、块大小（如 4KB），执行外包——观察分块、扇区编码、标签生成与 KS 登记的逐步耗时；
2. **审计任务中心**页：选择刚外包的文件，设置挑战块数 c 与掩码开关，执行审计——查看恒 4576 字节的掩码证明与"审计通过"结论；
3. **篡改与审计取证**页：对该文件修改若干字节后重新审计——系统报告"N 块偏离"并定位被篡改块，演示篡改必被检出；
4. **安全攻击实验室**页：逐个重跑伪造证明、删除、回滚、拜占庭 DKG 等 15 种攻击，观察全部被拦截/识破（含旧方案确可被伪造的对照演示）；
5. **性能分析中心 / 集群与密钥管理**页：查看与 LW-IDPDP 基线的对比曲线、门限参数影响、TLS 1.3 集群故障注入等实验数据回放。

### 4.3 局域网演示与端口修改

- 局域网访问：先右键 **`开放局域网访问.bat`** → 以管理员身份运行（一次性放行防火墙 8787 端口），再以 `run_gui.bat lan` 启动，同网设备通过 `http://本机IP:8787` 访问（本机 IP 见启动窗口"局域网访问"一行）；
- 更换端口：编辑 `run_gui.bat` 开头的 `set PORT=8787`，保存后重新运行。

### 4.4 HTTP API 一览

前端所有功能均通过下列 JSON API 实现，可直接用 curl/浏览器调用：

| 方法 | 路径 | 参数与说明 |
|---|---|---|
| GET | `/api/ping` | 心跳，返回系统名称与版本 |
| GET | `/api/env` | 运行环境基线（environment.csv 回放 + 实时硬件/JVM 信息） |
| GET | `/api/pairing` | 配对与系统参数（含实时统计） |
| GET | `/api/datasets` | 14 组内置数据集目录 |
| GET | `/api/csv?id=<id>` | 回放指定数据集（id 见 `/api/datasets`，如 `exp2a`） |
| GET | `/api/security` | 21 项安全测试明细与符合预期统计 |
| GET | `/api/stats` | 仪表盘统计 |
| GET | `/api/attacks` | 15 种交互攻击目录 |
| GET | `/api/files` | 已外包文件列表 |
| GET | `/api/logs?since=<毫秒>` | 全局日志增量拉取 |
| GET | `/api/task?id=<taskId>` | 任务快照（状态/步骤/耗时），所有演示任务通用 |
| GET | `/api/demo/content?name=<文件名>` | 记忆文件内容（在线编辑页用） |
| GET | `/api/demo/staged` | 上传暂存区清单 |
| POST | `/api/demo/outsource` | 数据外包：`{"name","sizeKB":16-4096,"blockKB":1-32}` |
| POST | `/api/demo/audit` | 完整性审计：`{"name","c":1-块数n,"masked":true}` |
| POST | `/api/demo/dkg` | 门限密钥生成：`{"m":3-11,"t":1-m,"badDealer":-1}` |
| POST | `/api/demo/package` | 上传文件打包外包：`{"name","blockKB":1-32}` |
| POST | `/api/demo/modify` | 记忆内容修改：`{"name","content","mode":"tamper/retag/bintamper","fileIndex","byteCount":1-4096}` |
| POST | `/api/demo/attack` | 攻击实验：`{"id":"honest 等 15 种","trials":1-50}` |
| POST | `/api/demo/upload?filename=<名>` | 上传文件入暂存区（请求体为二进制） |
| POST | `/api/demo/upload-clear` | 清空上传暂存区 |

## 5. 输入输出示例

以下均为在运行中的系统上**实测抓取**的真实请求与响应（数值为本机一次运行的结果，耗时因机器而异）。

### 5.1 心跳检查

```
GET /api/ping
→ {"ok":true,"name":"智能体云盾防护系统","version":"V1.0"}
```

### 5.2 门限密钥生成（DKG）

```
POST /api/demo/dkg          请求体: {"m":5,"t":3}
→ {"taskId":"25d8e9ea"}

GET /api/task?id=25d8e9ea
→ status="done"，步骤（实测）:
  {"name":"Feldman VSS DKG","desc":"m=5、t=3，全部节点诚实；三轮：承诺分发 → 份额验证/投诉 → 导出份额与公钥","status":"done","ms":163.9}
  {"name":"门限密钥签发自检","desc":"用新参数为 agent-demo 执行 AgentKeyGen，验证系统可用","status":"done","ms":605.8}
```

### 5.3 数据外包

```
POST /api/demo/outsource    请求体: {"name":"readme-demo.mem","sizeKB":64,"blockKB":4}
→ {"taskId":"6b4037b0"}

GET /api/task?id=6b4037b0
→ status="done"，共 5 步（生成文件 → 分块/扇区编码 → 标签生成 → 元数据签名 → KS 登记），末步实测:
  {"name":"KS 集群登记","desc":"已签名文件标签在 m=5 个 KS 节点登记（版本号必须严格递增）","status":"done","ms":118.8}
```

### 5.4 完整性审计（核心流程）

```
POST /api/demo/audit        请求体: {"name":"readme-demo.mem","c":50,"masked":true}
→ {"taskId":"a09cf232"}

GET /api/task?id=a09cf232
→ status="done"，5 步全部实测输出（该文件 n=16 块，c 自动收敛为 16）:
  {"name":"TPA 获取元数据","desc":"向全部 KS 查询用户记录与最新文件标签，≥t 个节点一致才接受","status":"done","ms":176.9}
  {"name":"生成挑战","desc":"从 n=16 块中无放回抽取 c=16 个下标并生成随机系数 v_j","status":"done","ms":0.5}
  {"name":"ProofGen 云端证明","desc":"计算线性组合 μ_k、聚合认证器 T，并加随机掩码（防审计方恢复数据）","status":"done","ms":66.4}
  {"name":"ProofVerify 验证","desc":"验证 R·e(T,g)^γ == e(C_H,Z)^γ·Π Y_k^{μ_k}","status":"done","ms":89.0}
  {"name":"完整性诊断","desc":"块级 SHA-256 基线比对：在被挑战块与全部数据块中定位与打标基线不一致的块","status":"done","ms":3.1}
```

若先通过 `/api/demo/modify` 篡改该文件再审计，ProofVerify 将验证失败，完整性诊断输出偏离块编号（前端显示"N 块偏离"）。

### 5.5 实验数据集回放

```
GET /api/csv?id=exp2a
→ {"id":"exp2a","group":"参数敏感性","title":"块大小敏感性",
   "columns":["block_KB","memauth_ms_mean","memauth_ms_std","memauth_ms_ci95",...共37列],
   "rowCount":6,
   "rows":[[1,19739.6928,937.3831,670.5169,10,...],[2,...],...]}
```

14 组数据集 id：`env`、`security`、`exp2a`–`exp2d`（参数敏感性）、`exp3a`–`exp3d`（方案对比）、`exp4a`–`exp4d`（分布式部署）。

### 5.6 攻击目录与攻击实验

```
GET /api/attacks
→ 共 15 种，例如:
  {"id":"honest","name":"诚实审计（正确性基线）",...}
  {"id":"forgery-old","name":"旧版方案伪造 T=Z^r（对照演示）",...}
  {"id":"forgery","name":"伪造证明 T=Z^r",...}
  （其余：deletion、guess-mu、corrupt、reorder、crossfile、rollback、privacy、
    byzantine、malicious-ks、rogue-register、forged-meta、tag-swap）

POST /api/demo/attack       请求体: {"id":"forgery","trials":5}
→ {"taskId":"..."}；GET /api/task?id=... 返回每次试验的伪造尝试与拦截结果，
  预期结论：新方案 5/5 全部拦截（旧方案对照组则演示伪造确实得逞）。
```

## 6. 目录结构

```
智能体云盾防护系统V1.0/
├── run_gui.bat              # Windows 一键启动（自动编译缺失部分→启动服务→打开浏览器）
├── 开放局域网访问.bat         # 防火墙一次性设置（管理员运行）
├── 使用说明.txt              # 简版运行说明
├── a.properties             # Type A 双线性配对曲线参数（|q|=160 bit，|p|=512 bit）
├── src/hpcc/                # Java 源代码（22 个文件）
│   ├── util/                # 配对加载、域分离哈希、Pippenger 多重幂、并行、统计与 CSV 写出
│   ├── data/                # 模拟记忆数据生成（固定种子，可复现）
│   ├── scheme/              # 核心方案：HomAuthCore（同态认证/掩码证明/批量验证）、DKG、
│   │                        #   KeyServer、OurScheme（五大算法）、LWIDPDP（对比基线）、MemoryFile
│   ├── net/                 # 多进程 TLS 1.3 KS 节点服务与报文编解码
│   ├── experiment/          # 21 项安全测试与批量实验入口（RunExperiments，可选重跑再生 CSV）
│   └── web/                 # 内嵌 HTTP 服务、演示任务服务、数据集回放、JSON 工具
├── lib/                     # JPBC 2.0.0 ×3 + BouncyCastle（随包携带）
├── web/                     # 前端（原生 ES5 + three.js，免构建）
│   ├── index.html           # 单页应用骨架与导航
│   ├── css/main.css
│   └── js/                  # app/charts/scene3d/three.min.js + pages/ 下 8 个模块页面
├── data/                    # 运行数据 CSV（env、exp2、exp3、exp4、security，共 25 个文件）
└── out/                     # 预编译类文件（Java 17 兼容；删除后启动时自动重新编译）
```

## 7. 常见问题

| 现象 | 处理 |
|---|---|
| 浏览器未自动打开 | 手动访问 http://127.0.0.1:8787 |
| 3D 场景黑屏 | 浏览器设置开启"硬件加速"，更新显卡驱动 |
| 端口被占用 | 修改 `run_gui.bat` 中 `set PORT=8787`，或关闭占用该端口的程序 |
| 提示"编译失败" | 安装 JDK 17+ 并确保 javac/java 在 PATH；`out/` 完整时可免编译直接运行 |
| 首个任务较慢（1–3 秒） | 配对参数与门限密钥初始化所致，属正常现象 |
| 重启后演示数据消失 | 演示任务数据驻留内存、随服务关闭而清空，属设计行为 |

## 8. 开源许可

本项目基于 **MIT License** 开源发布，完整条款见 [LICENSE](LICENSE) 文件。

说明：`lib/` 目录随包携带的第三方密码学库（JPBC 2.0.0、BouncyCastle）各按其原始开源许可证分发，不适用本项目源代码的 MIT 条款；使用时请一并遵循其各自的许可协议。

---

**版本信息**：智能体云盾防护系统 V1.0 ｜ 本 README 所有功能描述、API 参数与输入输出示例均已对照运行中的系统（端口 8787）逐项实测核对（核对日期：2026-12-07）。
