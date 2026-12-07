/* ============================================================
   页面 7：集群与密钥管理 —— KS 状态 / DKG 真实演示（可注入拜占庭）
   / 网络与容错回放（data/exp4 实测 CSV 数据）
   ============================================================ */
(function () {
  "use strict";

  var P = DSCharts ? DSCharts.PALETTE : { cyan: "#00d4ff", blue: "#2a78d6", green: "#1baf7a", orange: "#eb6834", red: "#e5484d" };
  var running = false, mCur = 5;

  var HTML =
    '<div class="grid side-r mb12" style="margin-bottom:15px">' +
      '<div class="card">' +
        '<div class="card-h"><h3><span class="accent">▍</span>KS 门限密钥集群</h3><span class="sub" id="cl-sum"></span></div>' +
        '<div class="card-b"><div class="flex wrap" id="cl-ks" style="gap:12px"></div>' +
        '<div class="small muted mt12" style="line-height:1.8">每个 KS 节点以 t-of-m 形式持有系统主密钥份额 σ_i（Feldman VSS），' +
        "节点间通过<b class='cyan'>双向认证 TLS 1.3</b> 通信。系统私钥 σ 从不重构、任何单点被攻破都无法伪造签名。" +
        "在下方 DKG 演示中注入拜占庭发起者，可看到投诉与取消资格的真实过程。</div></div>" +
      "</div>" +
      '<div class="card">' +
        '<div class="card-h"><h3><span class="accent">▍</span>DKG 真实演示</h3><span class="sub">Feldman VSS · 可注入拜占庭发起者</span></div>' +
        '<div class="card-b">' +
          '<div class="flex col" style="gap:13px">' +
            '<div class="field"><label>KS 节点数 m：<span class="val" id="cl-m-v">5</span></label>' +
              '<input type="range" id="cl-m" min="3" max="11" value="5"></div>' +
            '<div class="field"><label>门限 t（t-of-m）：<span class="val" id="cl-t-v">3</span></label>' +
              '<input type="range" id="cl-t" min="1" max="5" value="3"></div>' +
            '<div class="field"><label>拜占庭发起者（发送不一致份额）</label><select id="cl-bad"></select></div>' +
            '<button class="btn solid" id="cl-run">🔑 运行 DKG</button>' +
          "</div>" +
        "</div>" +
      "</div>" +
    "</div>" +
    '<div class="grid c2 mb12" style="margin-bottom:15px">' +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>DKG 执行步骤</h3><span class="sub" id="cl-prog-txt"></span></div>' +
        '<div class="card-b"><div class="progress mb12" id="cl-prog-wrap" style="display:none"><div id="cl-prog" style="width:0%"></div></div>' +
        '<div class="steps" id="cl-steps"><div class="empty-tip small">设置参数后点击「运行 DKG」</div></div></div></div>' +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>DKG 结果</h3><span class="sub">QUAL / 投诉 / 公钥摘要</span></div>' +
        '<div class="card-b" id="cl-result"><div class="empty-tip"><div class="big">🗝️</div>尚未运行 DKG</div></div></div></div>' +
    "</div>" +
    '<div class="grid c2">' +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>WAN 时延下的协议耗时（数据集 exp4a 回放）</h3></div>' +
        '<div class="card-b"><div class="chart-box"><canvas id="cl-net"></canvas></div>' +
        '<div class="chart-note">时延按"每链路 ℓ_x+ℓ_y"仿真；本地计算基线 ≈12ms 与 L 无关。</div></div></div>' +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>故障注入下的签发成功率（数据集 exp4b 回放）</h3></div>' +
        '<div class="card-b"><div class="chart-box"><canvas id="cl-ft"></canvas></div>' +
        '<div class="chart-note">f ≤ m−t 时成功率恒 100%；m-of-m 设计单点故障即瘫痪。</div></div></div>' +
    "</div>";

  function renderKS(m, t) {
    var host = document.getElementById("cl-ks");
    if (!host) return;
    var cards = "";
    for (var i = 0; i < m; i++) {
      cards += '<div class="card" style="min-width:118px;flex:1"><div class="card-b tight" style="text-align:center">' +
        '<div class="status-line" style="justify-content:center"><span class="dot ok"></span><b>KS' + i + "</b></div>" +
        '<div class="small muted">份额 σ<sub>' + i + "</sub> · TLS 1.3</div>" +
        '<div class="small cyan mono mt8">t-of-m (' + t + "/" + m + ")</div></div></div>";
    }
    host.innerHTML = cards;
    var sum = document.getElementById("cl-sum");
    if (sum) sum.textContent = m + " 节点全部在线 · 门限 " + t;
  }

  function fillBadSelect(m) {
    var sel = document.getElementById("cl-bad");
    var html = '<option value="-1">（无——全部诚实）</option>';
    for (var i = 0; i < m; i++) html += '<option value="' + i + '">KS' + i + " 作恶</option>";
    sel.innerHTML = html;
  }

  function showResult(r) {
    var lamps = "";
    for (var i = 0; i < r.qual.length; i++) {
      var q = r.qual[i];
      var bad = (i === r.badDealer);
      lamps += '<div class="flex" style="gap:8px;padding:4px 0">' +
        '<span class="dot ' + (q ? "ok" : "err") + '"></span>' +
        "<b>KS" + i + "</b>" +
        (q ? '<span class="badge ok">QUAL</span>' : '<span class="badge bad">已取消资格</span>') +
        (bad ? '<span class="badge warn">拜占庭发起者</span>' : "") +
        '<span class="mono small">' + App.esc(r.P[i]) + "…</span></div>";
    }
    var verdict = "";
    if (r.badDealer >= 0) {
      verdict = App.verdict(r.dealerDisqualified, "拜占庭发起者已被检出并取消资格", "拜占庭发起者未被识别！",
        "投诉 " + r.complaints + " 次 · 其余节点密钥生成" + (r.keygenOk ? "成功 ✔" : "失败 ✘"));
    } else {
      verdict = App.verdict(r.keygenOk && r.complaints === 0, "诚实 DKG 完成", "DKG 异常",
        "无投诉 · 密钥签发自检" + (r.keygenOk ? "通过 ✔" : "失败 ✘"));
    }
    document.getElementById("cl-result").innerHTML = verdict +
      '<div class="mt8">' + lamps + "</div>" +
      App.kvHtml([
        ["系统公钥 D", r.D + "…"],
        ["每节点发起耗时", App.ms(r.dealMsPerNode)],
        ["每节点验证耗时", App.ms(r.verifyMsPerNode)],
        ["签发自检 Z=g^b", r.Z ? r.Z + "…" : "—"],
        ["签发自检结论", r.keygenOk ? "成功 ✔（新参数可用）" : "失败 ✘"]
      ]);
  }

  function run() {
    if (running) return;
    running = true;
    var btn = document.getElementById("cl-run");
    btn.disabled = true;
    document.getElementById("cl-prog-wrap").style.display = "block";
    document.getElementById("cl-steps").innerHTML = "";
    var body = {
      m: Number(document.getElementById("cl-m").value),
      t: Number(document.getElementById("cl-t").value),
      badDealer: Number(document.getElementById("cl-bad").value)
    };
    App.api.post("/api/demo/dkg", body).then(function (r) {
      return App.pollTask(r.taskId, function (t) {
        App.renderSteps(document.getElementById("cl-steps"), t);
        var pw = document.getElementById("cl-prog");
        if (pw) pw.style.width = Math.round((t.progress || 0) * 100) + "%";
        var pt = document.getElementById("cl-prog-txt");
        if (pt) pt.textContent = t.status === "running" ? (t.step || "运行中…") : t.status === "done" ? "完成" : "";
      });
    }).then(function (t) {
      if (t.status === "done" && t.result) {
        showResult(t.result);
        App.toast("DKG 完成：m=" + t.result.m + " t=" + t.result.t + "，投诉 " + t.result.complaints + " 次" +
          (t.result.badDealer >= 0 ? (t.result.dealerDisqualified ? "，拜占庭 KS" + t.result.badDealer + " 已取消资格" : "，警告：拜占庭未被识别！") : ""),
          t.result.keygenOk ? "ok" : "err", 5200);
      } else {
        App.toast("DKG 失败：" + (t.error || "未知错误"), "err", 5000);
      }
    }).catch(function (e) {
      App.toast("DKG 请求失败：" + e.message, "err");
    }).then(function () {
      running = false;
      btn.disabled = false;
    });
  }

  function loadCharts() {
    if (!window.DSCharts) return;
    App.api.get("/api/csv?id=exp4a").then(function (ds) {
      var cv = document.getElementById("cl-net");
      if (!cv) return;
      DSCharts.line(cv, {
        x: App.colNum(ds, "L_ms"), xLabel: "WAN 单向时延 L (ms)", yLabel: "耗时 (ms)",
        series: [
          { name: "DKG 全程", color: P.blue, data: App.colNum(ds, "dkg_ms_mean"), err: App.colNum(ds, "dkg_ms_std") },
          { name: "密钥签发 quorum", color: P.cyan, data: App.colNum(ds, "issue_quorum_ms_mean"), err: App.colNum(ds, "issue_quorum_ms_std") },
          { name: "标签登记 quorum", color: P.orange, data: App.colNum(ds, "register_quorum_ms_mean"), err: App.colNum(ds, "register_quorum_ms_std") }
        ]
      });
    }).catch(function () { /* 图表缺失不影响主功能 */ });
    App.api.get("/api/csv?id=exp4b").then(function (ds) {
      var cv = document.getElementById("cl-ft");
      if (!cv) return;
      DSCharts.line(cv, {
        x: App.colNum(ds, "f"), xLabel: "故障节点数 f", yLabel: "成功率 (%)",
        series: [
          { name: "m5t3 · 崩溃", color: P.cyan, data: App.colNum(ds, "m5t3_crash_success_mean") },
          { name: "m5t3 · 遗漏", color: P.blue, data: App.colNum(ds, "m5t3_omit_success_mean") },
          { name: "m7t4 · 崩溃", color: P.green, data: App.colNum(ds, "m7t4_crash_success_mean") },
          { name: "m-of-m 对照", color: P.red, data: App.colNum(ds, "m5_all_success_mean"), dash: [6, 4] }
        ]
      });
    }).catch(function () { /* 忽略 */ });
  }

  App.register("cluster", {
    title: "集群与密钥管理",
    sub: "门限密钥集群状态 · Feldman VSS DKG 真实演示（拜占庭注入）· 网络与容错回放",
    render: function (el) {
      el.innerHTML = HTML;
      var mSlider = document.getElementById("cl-m"), tSlider = document.getElementById("cl-t");
      App.bindRange(mSlider, function (v) {
        mCur = v;
        document.getElementById("cl-m-v").textContent = v;
        tSlider.max = String(v);
        if (Number(tSlider.value) > v) { tSlider.value = String(v); }
        tSlider.dispatchEvent(new Event("input"));
        fillBadSelect(v);
      });
      App.bindRange(tSlider, function (v) {
        document.getElementById("cl-t-v").textContent = v;
        renderKS(mCur, v);
      });
      document.getElementById("cl-run").addEventListener("click", run);
      renderKS(5, 3);
      /* 用系统当前 m/t 初始化 */
      App.api.get("/api/stats").then(function (s) {
        if (s.m >= 3 && s.m <= 11) {
          mSlider.value = String(s.m);
          mSlider.dispatchEvent(new Event("input"));
          tSlider.value = String(Math.min(s.t, s.m));
          tSlider.dispatchEvent(new Event("input"));
        }
      }).catch(function () { /* 忽略 */ });
      loadCharts();
    }
  });
})();
