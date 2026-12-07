/* ============================================================
   页面 1：3D 态势总览 —— 系统架构的三维数字沙盘
   四实体拓扑 / 部件清单与参数 / 四层架构拆解 / 八步协议粒子流 /
   真实审计联动（后台任务步骤驱动 3D 动画）
   ============================================================ */
(function () {
  "use strict";

  /* 协议演示步骤（与 scene3d.js FLOW_STEPS 键一致） */
  var FLOWS = [
    { k: "setup", t: "① MemSetup", d: "加载 Type A 配对参数，KS 集群初始化" },
    { k: "dkg", t: "② DKG 密钥生成", d: "Feldman VSS：份额承诺分发、验证与投诉，QUAL 确定，系统公钥 D=g^σ" },
    { k: "keygen", t: "③ AgentKeyGen", d: "门限签发：t 个 KS 响应经拉格朗日插值重构私钥 b，Z=g^b，PoP 注册" },
    { k: "tag", t: "④ MemAuth 外包", d: "单射编码 + 扇区认证器 T_j，BLS 签名标签登记后数据上云" },
    { k: "challenge", t: "⑤ 挑战下发", d: "TPA 无放回抽取 c 个块下标与随机系数 v_j" },
    { k: "proof", t: "⑥ ProofGen", d: "云端聚合 μ'_k 与 T，随机掩码后返回恒 4576B 证明" },
    { k: "verify", t: "⑦ ProofVerify", d: "TPA 验证配对等式，出具审计报告" },
    { k: "batch", t: "⑧ BatchVerify", d: "多智能体归档批量验证：2 次配对替代 2K 次" }
  ];

  /* OverviewScene 未加载时的兜底部件表（id 与场景一致） */
  var FALLBACK_COMPS = [
    { id: "cloud", name: "云存储中心", layer: "storage", desc: "不受信任的第三方云存储，保存数据块与认证器，响应挑战生成证明。", params: [{ k: "类型", v: "外包数据存储" }, { k: "认证器", v: "每块 128B" }, { k: "状态", v: "在线" }] },
    { id: "ks1", name: "门限密钥服务器 KS1", layer: "key", desc: "t-of-m 密钥份额节点，参与 DKG 与元数据登记。", params: [{ k: "门限", v: "t-of-m (3/5)" }, { k: "通道", v: "TLS 1.3" }] },
    { id: "ks2", name: "门限密钥服务器 KS2", layer: "key", desc: "t-of-m 密钥份额节点。", params: [{ k: "门限", v: "t-of-m (3/5)" }] },
    { id: "ks3", name: "门限密钥服务器 KS3", layer: "key", desc: "t-of-m 密钥份额节点。", params: [{ k: "门限", v: "t-of-m (3/5)" }] },
    { id: "ks4", name: "门限密钥服务器 KS4", layer: "key", desc: "t-of-m 密钥份额节点。", params: [{ k: "门限", v: "t-of-m (3/5)" }] },
    { id: "ks5", name: "门限密钥服务器 KS5", layer: "key", desc: "t-of-m 密钥份额节点。", params: [{ k: "门限", v: "t-of-m (3/5)" }] },
    { id: "owner", name: "数据所有者终端", layer: "app", desc: "智能体服务商：分块、打标签、外包，并可申请密钥重建。", params: [{ k: "操作", v: "分块/打标/外包" }] },
    { id: "tpa", name: "TPA 第三方审计器", layer: "app", desc: "周期性抽样挑战、验证聚合证明、支持批量审计。", params: [{ k: "验证", v: "双线性对聚合" }] }
  ];

  var scene = null, timers = [], autoRunning = false, selId = null, exploded = false;

  function comps() {
    return (window.OverviewScene && OverviewScene.COMPONENTS) || FALLBACK_COMPS;
  }

  /* ---------- 构建 ---------- */

  function build(el) {
    var flowBtns = FLOWS.map(function (f) {
      return '<button class="btn sm" data-flow="' + f.k + '" title="' + App.esc(f.d) + '">' + App.esc(f.t) + "</button>";
    }).join("");
    el.innerHTML =
      '<div id="scene-wrap" style="height:calc(100vh - 124px)">' +
        '<div id="scene-canvas-host"></div>' +
        '<div id="ov-metrics">' +
          '<div class="mcard"><div class="v" id="m-files">—</div><div class="k">托管文件</div></div>' +
          '<div class="mcard"><div class="v" id="m-audits">—</div><div class="k">累计审计</div></div>' +
          '<div class="mcard"><div class="v" id="m-rate">—</div><div class="k">审计通过率</div></div>' +
          '<div class="mcard"><div class="v" id="m-proof">—</div><div class="k">最新证明大小</div></div>' +
          '<div class="mcard"><div class="v" id="m-ks">—</div><div class="k">KS 在线</div></div>' +
        "</div>" +
        '<div class="ov-panel" id="ov-comps"><h4>系统部件</h4><div id="ov-comp-list"></div></div>' +
        '<div class="ov-panel" id="ov-params"><h4>系统参数</h4><div id="ov-param-list"></div></div>' +
        '<div class="ov-panel" id="ov-detail">' +
          '<span class="d-close" id="ov-d-close">✕</span>' +
          '<div class="d-name" id="ov-d-name"></div>' +
          '<div class="d-desc" id="ov-d-desc"></div>' +
          '<div class="d-params" id="ov-d-params"></div>' +
        "</div>" +
        '<div class="ov-panel" id="ov-flowbar">' +
          flowBtns +
          '<button class="btn sm solid" id="ov-auto">▶ 自动播放</button>' +
          '<button class="btn sm ghost" id="ov-explode">架构拆解</button>' +
          '<button class="btn sm" id="ov-live" style="border-color:rgba(27,175,122,.5);color:#1baf7a">⚡ 真实审计联动</button>' +
        "</div>" +
        '<div class="ov-panel" id="ov-guide">' +
          "<span><b>左键拖拽</b> 旋转</span><span><b>滚轮</b> 缩放</span><span><b>右键</b> 平移</span>" +
          "<span><b>双击</b> 复位</span><span><b>点击部件</b> 查看详情</span>" +
        "</div>" +
        '<div id="ov-tour" style="display:none">' +
          '<div class="tour-box">' +
            "<h3>智能体云盾防护系统 · 3D 态势总览</h3>" +
            "<ul>" +
              "<li>中央为<b>云存储中心</b>（悬浮数据矩阵 = 外包数据块），环带 5 台 <b>KS 门限密钥节点</b>，左侧<b>数据所有者终端</b>，右侧 <b>TPA 审计雷达</b></li>" +
              "<li>点击下方<b>协议演示</b>按钮，观看 8 步协议粒子流：DKG → 密钥签发 → 打标外包 → 挑战 → 掩码证明 → 验证 → 批量</li>" +
              "<li><b>架构拆解</b>可将系统按 应用层/审计协议层/门限密钥层/云存储层 四层爆炸展开</li>" +
              "<li><b>真实审计联动</b>将调用后台密码内核真跑一次审计，3D 动画随任务步骤实时同步</li>" +
            "</ul>" +
            '<div class="flex end"><button class="btn ghost" id="ov-tour-skip">直接进入</button><button class="btn solid" id="ov-tour-go">▶ 开始导览</button></div>' +
          "</div>" +
        "</div>" +
      "</div>";

    /* 部件清单 */
    var listEl = el.querySelector("#ov-comp-list");
    comps().forEach(function (c) {
      var d = App.el('<div class="comp" data-id="' + c.id + '"><span class="cdot"></span><span>' + App.esc(c.name) + "</span></div>");
      d.addEventListener("click", function () { selectComp(c.id); });
      d.addEventListener("mouseenter", function () { if (scene) scene.highlight(c.id, true); });
      d.addEventListener("mouseleave", function () { if (scene) scene.highlight(c.id, false); });
      listEl.appendChild(d);
    });

    /* 按钮绑定 */
    el.querySelectorAll("[data-flow]").forEach(function (b) {
      b.addEventListener("click", function () {
        var f = null;
        FLOWS.forEach(function (x) { if (x.k === b.getAttribute("data-flow")) f = x; });
        if (scene && f) scene.playFlow(f.k);
        App.toast(f ? f.t.replace(/^[①-⑧]\s*/, "") + "：" + f.d : "3D 场景未就绪", "info", 4200);
      });
    });
    el.querySelector("#ov-auto").addEventListener("click", toggleAuto);
    el.querySelector("#ov-explode").addEventListener("click", function () {
      exploded = !exploded;
      this.textContent = exploded ? "合拢架构" : "架构拆解";
      this.classList.toggle("solid", exploded);
      if (scene) scene.setExploded(exploded);
    });
    el.querySelector("#ov-live").addEventListener("click", runLiveAudit);
    el.querySelector("#ov-d-close").addEventListener("click", function () { selectComp(null); });
    el.querySelector("#ov-tour-skip").addEventListener("click", closeTour);
    el.querySelector("#ov-tour-go").addEventListener("click", function () { closeTour(); if (!autoRunning) toggleAuto(); });
  }

  function closeTour() {
    var t = document.getElementById("ov-tour");
    if (t) t.style.display = "none";
    try { localStorage.setItem("dsOvTourSeen", "1"); } catch (e) { /* 隐私模式 */ }
  }

  /* ---------- 场景生命周期 ---------- */

  function initScene() {
    var host = document.getElementById("scene-canvas-host");
    if (!window.OverviewScene) {
      host.innerHTML = '<div class="empty-tip" style="padding-top:180px"><div class="big">⚠️</div>3D 引擎未加载（js/scene3d.js 缺失或 WebGL 不可用）<br>其余功能页面不受影响</div>';
      return;
    }
    try {
      scene = new OverviewScene(host, {
        onSelect: function (id) { selectComp(id); },
        onHover: function (id) {
          document.querySelectorAll("#ov-comp-list .comp").forEach(function (d) {
            d.classList.toggle("hover", d.getAttribute("data-id") === id);
          });
        }
      });
      if (!scene._ready) scene = null;
    } catch (e) {
      console.error("[overview] 3D 初始化失败", e);
      scene = null;
    }
  }

  /* ---------- 选中 / 详情 ---------- */

  function selectComp(id) {
    selId = id;
    document.querySelectorAll("#ov-comp-list .comp").forEach(function (d) {
      d.classList.toggle("sel", d.getAttribute("data-id") === id);
    });
    var panel = document.getElementById("ov-detail");
    if (!id) { panel.classList.remove("show"); if (scene) scene.focus(null); return; }
    var c = null;
    comps().forEach(function (x) { if (x.id === id) c = x; });
    if (!c) return;
    document.getElementById("ov-d-name").textContent = c.name;
    document.getElementById("ov-d-desc").textContent = c.desc || "";
    var LAYER = { app: "应用层", key: "门限密钥层", storage: "云存储层", protocol: "审计协议层" };
    var html = '<div class="pv"><span>所属层级</span><span>' + (LAYER[c.layer] || c.layer) + "</span></div>";
    (c.params || []).forEach(function (p) {
      html += '<div class="pv"><span>' + App.esc(p.k) + "</span><span>" + App.esc(p.v) + "</span></div>";
    });
    document.getElementById("ov-d-params").innerHTML = html;
    panel.classList.add("show");
    if (scene) scene.focus(id);
  }

  /* ---------- 协议演示自动播放 ---------- */

  function toggleAuto() {
    var btn = document.getElementById("ov-auto");
    if (autoRunning) {
      autoRunning = false;
      if (scene) scene.stopFlow();
      btn.textContent = "▶ 自动播放";
      btn.classList.remove("danger");
      return;
    }
    autoRunning = true;
    btn.textContent = "■ 停止播放";
    btn.classList.add("danger");
    (async function () {
      for (var i = 0; i < FLOWS.length && autoRunning; i++) {
        var f = FLOWS[i];
        App.toast(f.t + "：" + f.d, "info", 3600);
        if (scene) await scene.playFlow(f.k);
        else await new Promise(function (r) { setTimeout(r, 2600); });
        if (autoRunning) await new Promise(function (r) { setTimeout(r, 350); });
      }
      autoRunning = false;
      var b2 = document.getElementById("ov-auto");
      if (b2) { b2.textContent = "▶ 自动播放"; b2.classList.remove("danger"); }
    })();
  }

  /* ---------- 真实审计联动 ---------- */

  var STEP_FLOW = [
    ["MemSetup", "dkg"], ["DKG", "dkg"], ["AgentKeyGen", "keygen"], ["密钥", "keygen"],
    ["模拟数据", null], ["MemAuth", "tag"], ["标签生成", "tag"], ["登记", "keygen"],
    ["元数据", "dkg"], ["挑战", "challenge"], ["ProofGen", "proof"], ["ProofVerify", "verify"]
  ];

  function flowForStep(name) {
    for (var i = 0; i < STEP_FLOW.length; i++) {
      if (name && name.indexOf(STEP_FLOW[i][0]) >= 0) return STEP_FLOW[i][1];
    }
    return null;
  }

  function runLiveAudit() {
    var btn = document.getElementById("ov-live");
    btn.disabled = true;
    App.api.post("/api/demo/audit", { c: 32, masked: true }).then(function (r) {
      App.toast("已发起真实审计任务，3D 动画将随执行步骤同步播放", "info", 3500);
      var played = {};
      return App.pollTask(r.taskId, function (t) {
        (t.steps || []).forEach(function (s, i) {
          if (s.status === "running" && !played[i]) {
            played[i] = true;
            var k = flowForStep(s.name);
            if (scene && k) scene.playFlow(k);
            if (scene && s.name.indexOf("ProofGen") >= 0) scene.pulseStorage(0.9);
          }
        });
      });
    }).then(function (t) {
      if (scene) scene.pulseStorage(0);
      var ok = t.status === "done" && t.result && t.result.pass;
      App.toast(ok ? "真实审计完成：验证通过 ✔（证明 " + t.result.proofBytes + " B）" : "审计任务结束：" + (t.error || "未通过"), ok ? "ok" : "err", 4600);
      refreshMetrics();
    }).catch(function (e) {
      App.toast("审计联动失败：" + e.message, "err");
    }).then(function () {
      var b = document.getElementById("ov-live");
      if (b) b.disabled = false;
    });
  }

  /* ---------- 指标与参数面板 ---------- */

  function refreshMetrics() {
    App.api.get("/api/stats").then(function (s) {
      var q = function (id, v) { var e = document.getElementById(id); if (e) e.textContent = v; };
      q("m-files", s.filesOutsourced);
      q("m-audits", s.auditsRun);
      q("m-rate", s.successRate == null ? "—" : s.successRate.toFixed(1) + "%");
      q("m-proof", s.history && s.history.length && s.history[0].proofBytes ? s.history[0].proofBytes + " B" : "4576 B");
      q("m-ks", s.m + "/" + s.m);
      var pl = document.getElementById("ov-param-list");
      if (pl) {
        pl.innerHTML = [
          ["配对类型", "Type A（超奇异）"],
          ["群阶 |q|", s.qBits + " bit"],
          ["扇区大小", s.sectorBytes + " B"],
          ["门限 t-of-m", s.t + " / " + s.m],
          ["G 元素", s.gBytes + " B"],
          ["G_T 元素", s.gtBytes + " B"],
          ["Z_q 元素", s.zrBytes + " B"],
          ["攻击实验", s.attackKinds + " 类"],
          ["服务运行", Math.floor(s.uptimeMs / 60000) + " 分钟"]
        ].map(function (p) {
          return '<div class="pv"><span>' + p[0] + "</span><span>" + App.esc(p[1]) + "</span></div>";
        }).join("");
      }
    }).catch(function () { /* 服务离线时保持原值 */ });
  }

  /* ---------- 注册页面 ---------- */

  App.register("overview", {
    title: "3D 态势总览",
    sub: "系统安全模型数字沙盘 · 四实体拓扑 · 五算法协议流演示 · 真实审计联动",
    render: function (el) {
      build(el);
      initScene();
      refreshMetrics();
      timers.push(setInterval(refreshMetrics, 5000));
      var seen = false;
      try { seen = localStorage.getItem("dsOvTourSeen") === "1"; } catch (e) { /* 忽略 */ }
      if (!seen) document.getElementById("ov-tour").style.display = "flex";
    },
    onHide: function () {
      autoRunning = false;
      timers.forEach(clearInterval);
      timers = [];
      if (scene) { try { scene.dispose(); } catch (e) { /* 忽略 */ } scene = null; }
      selId = null; exploded = false;
    }
  });
})();
