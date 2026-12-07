/* ============================================================
   页面 6：性能分析中心 —— 实测 CSV 数据回放（8 数据集 / 2 组）
   全部图表带 ±1σ 误差棒
   ============================================================ */
(function () {
  "use strict";

  var P = DSCharts ? DSCharts.PALETTE : { cyan: "#00d4ff", blue: "#2a78d6", green: "#1baf7a", orange: "#eb6834", purple: "#8b5cf6", red: "#e5484d" };

  function S(l, m, s, c, d) { return { l: l, m: m, s: s || null, c: c, d: !!d }; }

  var TABS = [
    { id: "exp2", name: "参数敏感性", sets: ["exp2a", "exp2b", "exp2c", "exp2d"] },
    { id: "exp4", name: "分布式部署", sets: ["exp4a", "exp4b", "exp4c", "exp4d"] }
  ];

  /* 每数据集的图表配置（列名与 data/ 下 CSV 完全一致） */
  var CONFIGS = {
    exp2a: [
      { t: "各环节耗时 vs 块大小（对数轴）", type: "line", x: "block_KB", xl: "块大小 (KB)", yl: "耗时 (ms)", yLog: true,
        series: [S("MemAuth 标签生成", "memauth_ms_mean", "memauth_ms_std", P.cyan),
                 S("ProofGen 证明生成", "proofgen_ms_mean", "proofgen_ms_std", P.orange),
                 S("ProofVerify 验证", "proofverify_ms_mean", "proofverify_ms_std", P.green),
                 S("单次审计合计", "audit_ms_mean", "audit_ms_std", P.purple, true)],
        note: "块越大 → 块数越少 → 打标越快：1KB 用 19.7s，32KB 仅 0.87s；审计环节与块大小基本无关。" },
      { t: "证明大小 vs 块大小", type: "bars", x: "block_KB", xl: "块大小 (KB)", yl: "字节", valueLabels: true,
        series: [{ l: "证明字节", m: "proof_bytes_mean", c: P.cyan }],
        note: "证明 = s×20B(μ) + 128B(T) + 128B(R)：随扇区数 s 缓增，恒远小于文件本身。" },
      { t: "存储开销 vs 块大小", type: "line", x: "block_KB", xl: "块大小 (KB)", yl: "开销 (%)",
        series: [S("本方案认证器开销", "storage_overhead_pct_mean", null, P.green)],
        note: "每块仅 1 个 128B 认证器：1KB→12.5%、4KB→3.1%、32KB→0.78%；LW-IDPDP 恒 ≈779%。" }
    ],
    exp2b: [
      { t: "标签生成：12 线程并行 vs 单线程", type: "line", x: "n", xl: "块数 n", yl: "耗时 (ms)",
        series: [S("12 线程并行", "memauth_par_ms_mean", "memauth_par_ms_std", P.cyan),
                 S("单线程", "memauth_1thr_ms_mean", "memauth_1thr_ms_std", P.orange, true)],
        note: "并行加速比随 n 增长：n=2000 时约 6.6×（受内存带宽与超线程限制未达线性 12×）。" },
      { t: "证明生成 / 验证耗时 vs 块数", type: "line", x: "n", xl: "块数 n", yl: "耗时 (ms)",
        series: [S("ProofGen", "proofgen_ms_mean", "proofgen_ms_std", P.purple),
                 S("ProofVerify", "proofverify_ms_mean", "proofverify_ms_std", P.green)],
        note: "审计计算只与挑战数 c 和扇区数 s 相关，与文件块数 n 无关 —— 曲线平坦。" }
    ],
    exp2c: [
      { t: "每节点耗时 vs KS 节点数 m", type: "line", x: "m", xl: "KS 节点数 m", yl: "耗时 (ms)",
        series: [S("DKG（每节点）", "setup_node_ms_mean", "setup_node_ms_std", P.blue),
                 S("密钥签发（KS 每节点）", "keygen_ks_node_ms_mean", "keygen_ks_node_ms_std", P.cyan),
                 S("标签登记（KS 每节点）", "register_ks_node_ms_mean", "register_ks_node_ms_std", P.orange),
                 S("签发请求（用户侧）", "keygen_user_issue_ms_mean", "keygen_user_issue_ms_std", P.purple)],
        note: "每节点本地计算与 m 无关（DKG 恒 ≈12ms）；用户侧耗时随 m 线性增长（要逐一请求 m 个节点）。" },
      { t: "完整审计耗时 vs m", type: "line", x: "m", xl: "KS 节点数 m", yl: "耗时 (ms)",
        series: [S("单次审计（含元数据门限获取）", "audit_ms_mean", "audit_ms_std", P.green)],
        note: "审计需从 KS 取元数据，但只需 t 个节点一致即可返回，耗时对 m 增长平缓。" }
    ],
    exp2d: [
      { t: "每节点耗时 vs 门限 t", type: "line", x: "t", xl: "门限 t", yl: "耗时 (ms)",
        series: [S("DKG（每节点）", "setup_node_ms_mean", "setup_node_ms_std", P.blue),
                 S("密钥签发（KS 每节点）", "keygen_ks_node_ms_mean", "keygen_ks_node_ms_std", P.cyan),
                 S("标签登记（KS 每节点）", "register_ks_node_ms_mean", "register_ks_node_ms_std", P.orange)],
        note: "t 只改变多项式次数与插值规模，对每节点耗时影响很小。" },
      { t: "完整审计耗时 vs 门限 t", type: "line", x: "t", xl: "门限 t", yl: "耗时 (ms)",
        series: [S("单次审计", "audit_ms_mean", "audit_ms_std", P.green)],
        note: "审计时间对 t 不敏感 —— 门限提高不牺牲审计效率。" }
    ],
    exp4a: [
      { t: "协议耗时 vs WAN 单向时延 L", type: "line", x: "L_ms", xl: "单向时延 L (ms)", yl: "耗时 (ms)",
        series: [S("DKG 全程", "dkg_ms_mean", "dkg_ms_std", P.blue),
                 S("密钥签发（quorum t 节点）", "issue_quorum_ms_mean", "issue_quorum_ms_std", P.cyan),
                 S("标签登记（quorum t 节点）", "register_quorum_ms_mean", "register_quorum_ms_std", P.orange),
                 S("本地计算基线", "local_ms_mean", "local_ms_std", P.green, true)],
        note: "本地计算仅 ≈12ms 且与时延无关；耗时增量几乎全部来自网络往返轮次（L=100ms 时 DKG 663ms）。" }
    ],
    exp4b: [
      { t: "密钥签发成功率 vs 故障节点数 f", type: "line", x: "f", xl: "故障节点数 f", yl: "成功率 (%)",
        series: [S("m5t3 · 崩溃", "m5t3_crash_success_mean", "m5t3_crash_success_std", P.cyan),
                 S("m5t3 · 遗漏", "m5t3_omit_success_mean", "m5t3_omit_success_std", P.blue),
                 S("m7t4 · 崩溃", "m7t4_crash_success_mean", "m7t4_crash_success_std", P.green),
                 S("m-of-m（单点即瘫痪）", "m5_all_success_mean", "m5_all_success_std", P.red, true)],
        note: "只要 f ≤ m−t 成功率恒 100%；m-of-m 设计（需全部节点）单点故障即失败 —— 门限设计的价值。" },
      { t: "签发 quorum 时延 vs f", type: "line", x: "f", xl: "故障节点数 f", yl: "耗时 (ms)",
        series: [S("m5t3 · 崩溃", "m5t3_crash_ms_mean", "m5t3_crash_ms_std", P.cyan),
                 S("m5t3 · 遗漏", "m5t3_omit_ms_mean", "m5t3_omit_ms_std", P.blue),
                 S("m7t4 · 崩溃", "m7t4_crash_ms_mean", "m7t4_crash_ms_std", P.green)],
        note: "时延不随故障数增长（194–213ms）：quorum 满 t 即返回，无需等待故障节点超时。" }
    ],
    exp4c: [
      { t: "审计吞吐 vs 并发工作线程", type: "line", x: "workers", xl: "并发 workers", yl: "审计/秒", area: true,
        series: [S("吞吐量", "throughput_aps_mean", "throughput_aps_std", P.cyan)],
        note: "12 线程 ≈11.6 审计/秒 ≈ 4.2 万次/小时（单机）；6 线程后受 CPU 核数（6C12T）限制趋缓。" },
      { t: "审计时延分位 vs 并发", type: "line", x: "workers", xl: "并发 workers", yl: "耗时 (ms)",
        series: [S("p50", "lat_p50_ms_mean", "lat_p50_ms_std", P.green),
                 S("均值", "lat_mean_ms_mean", "lat_mean_ms_std", P.cyan, true),
                 S("p95", "lat_p95_ms_mean", "lat_p95_ms_std", P.orange),
                 S("p99", "lat_p99_ms_mean", "lat_p99_ms_std", P.red)],
        note: "p99/均值 ≈1.7，长尾可控 —— 并发提升不以个别请求卡死为代价。" }
    ],
    exp4d: [
      { t: "批量验证加速（同一提供者归档）", type: "line", x: "K", xl: "批量文件数 K", yl: "耗时 (ms)",
        series: [S("逐个验证", "individual_ms_mean", "individual_ms_std", P.orange),
                 S("批量验证（共享配对）", "batch_shared_ms_mean", "batch_shared_ms_std", P.cyan)],
        note: "同提供者 K 份证明只需 2 次配对替代 2K 次：K=64 时 22.3s → 10.7s，提速 2.1×。" },
      { t: "批量验证（不同提供者混合）", type: "line", x: "K", xl: "批量文件数 K", yl: "耗时 (ms)",
        series: [S("逐个验证", "individual_distinct_ms_mean", "individual_distinct_ms_std", P.orange, true),
                 S("批量验证", "batch_distinct_ms_mean", "batch_distinct_ms_std", P.purple)],
        note: "跨提供者批量无法共享验证键，但仍节省多重幂合并开销。" }
    ]
  };

  var datasets = {}, curTab = "exp2", curSet = "exp2a";

  /* ---------- 渲染 ---------- */

  function buildTabs(el) {
    var bar = el.querySelector("#pf-tabs");
    bar.innerHTML = TABS.map(function (t) {
      return '<div class="tab' + (t.id === curTab ? " active" : "") + '" data-tab="' + t.id + '">' + App.esc(t.name) + "</div>";
    }).join("");
    bar.querySelectorAll(".tab").forEach(function (d) {
      d.addEventListener("click", function () {
        curTab = d.getAttribute("data-tab");
        curSet = tabById(curTab).sets[0];
        buildTabs(el);
        buildChips(el);
        renderDataset(el);
      });
    });
  }

  function tabById(id) {
    for (var i = 0; i < TABS.length; i++) if (TABS[i].id === id) return TABS[i];
    return TABS[0];
  }

  function buildChips(el) {
    var host = el.querySelector("#pf-chips");
    host.innerHTML = tabById(curTab).sets.map(function (sid) {
      var ds = datasets[sid] || { title: sid };
      return '<button class="btn sm' + (sid === curSet ? " solid" : " ghost") + '" data-set="' + sid + '">' + App.esc(ds.title || sid) + "</button>";
    }).join("");
    host.querySelectorAll("[data-set]").forEach(function (b) {
      b.addEventListener("click", function () {
        curSet = b.getAttribute("data-set");
        buildChips(el);
        renderDataset(el);
      });
    });
  }

  function renderDataset(el) {
    var host = el.querySelector("#pf-charts");
    var specs = CONFIGS[curSet] || [];
    host.innerHTML = '<div class="empty-tip small">加载数据…</div>';
    App.api.get("/api/csv?id=" + encodeURIComponent(curSet)).then(function (ds) {
      var meta = datasets[curSet] || {};
      host.innerHTML = '<div class="grid c2">' + specs.map(function (sp, i) {
        return '<div class="card' + (specs.length === 1 ? " span-all" : "") + '">' +
          '<div class="card-h"><h3><span class="accent">▍</span>' + App.esc(sp.t) + "</h3>" +
          '<span class="sub">' + App.esc(meta.title || "") + "</span></div>" +
          '<div class="card-b"><div class="chart-box"><canvas id="pf-c' + i + '"></canvas></div>' +
          '<div class="chart-note">' + App.esc(sp.note || "") + "</div></div></div>";
      }).join("") + "</div>";
      if (meta.desc) {
        host.insertAdjacentHTML("afterbegin", '<div class="small muted mb12">📂 ' + App.esc(meta.desc) + "</div>");
      }
      specs.forEach(function (sp, i) {
        var cv = document.getElementById("pf-c" + i);
        if (!cv || !window.DSCharts) return;
        var xNum = App.colNum(ds, sp.x);
        if (sp.type === "bars") {
          var labels = App.col(ds, sp.x).map(function (v) { return String(v); });
          DSCharts.bars(cv, {
            x: labels, xLabel: sp.xl, yLabel: sp.yl, yLog: sp.yLog, valueLabels: sp.valueLabels,
            series: sp.series.map(function (s) {
              return { name: s.l, color: s.c, data: App.colNum(ds, s.m) };
            })
          });
        } else {
          DSCharts.line(cv, {
            x: xNum, xLabel: sp.xl, yLabel: sp.yl, yLog: sp.yLog, area: sp.area,
            series: sp.series.map(function (s) {
              return { name: s.l, color: s.c, data: App.colNum(ds, s.m), err: s.s ? App.colNum(ds, s.s) : null, dash: s.d ? [6, 4] : null };
            })
          });
        }
      });
    }).catch(function (e) {
      host.innerHTML = '<div class="empty-tip">数据集 ' + App.esc(curSet) + " 加载失败：" + App.esc(e.message) + "</div>";
    });
  }

  /* ---------- 页面注册（挂载到前端路由并绑定控件事件） ---------- */

  App.register("performance", {
    title: "性能分析中心",
    sub: "系统实测数据回放（每组 5–20 次重复，±1σ 误差棒）· 8 个数据集 · 与系统基准数据同源",
    render: function (el) {
      el.innerHTML =
        '<div class="tabs" id="pf-tabs"></div>' +
        '<div class="flex wrap mb12" id="pf-chips"></div>' +
        '<div id="pf-charts"></div>';
      App.api.get("/api/datasets").then(function (r) {
        (r.datasets || []).forEach(function (d) { datasets[d.id] = d; });
        buildTabs(el);
        buildChips(el);
        renderDataset(el);
      }).catch(function (e) {
        el.querySelector("#pf-charts").innerHTML = '<div class="empty-tip">数据集目录加载失败：' + App.esc(e.message) + "</div>";
      });
    }
  });
})();
