/* ============================================================
   页面 3：审计任务中心 —— ProofGen / ProofVerify 真实运行
   挑战抽样 c 可调、掩码开关（隐私对照）、审计报告与历史
   ============================================================ */
(function () {
  "use strict";

  var running = false, files = [];

  var HTML =
    '<div class="grid side-l">' +
      '<div class="flex col" style="gap:15px">' +
        '<div class="card">' +
          '<div class="card-h"><h3><span class="accent">▍</span>审计参数</h3><span class="sub">挑战-响应-验证（真实运行）</span></div>' +
          '<div class="card-b">' +
            '<div class="flex col" style="gap:14px">' +
              '<div class="field"><label>目标文件</label><select id="au-file"></select></div>' +
              '<div class="field"><label>挑战块数 c：<span class="val" id="au-c-v">50</span></label>' +
                '<input type="range" id="au-c" min="1" max="460" value="50"></div>' +
              '<label class="switch"><input type="checkbox" id="au-masked" checked><span class="track"></span>' +
                '<span>随机掩码（防 TPA 恢复数据，+128B/+2–6% 时间）</span></label>' +
              '<div class="flex"><button class="btn solid" id="au-run">🔍 发起审计</button></div>' +
              '<div class="small muted" style="line-height:1.7">TPA 无需下载数据：仅发送 c 个随机下标与系数，云端返回<b class="purple">恒 4576 B</b> 掩码证明。文件未外包时将自动执行默认外包（256 KB）。</div>' +
            "</div>" +
          "</div>" +
        "</div>" +
        '<div class="card grow">' +
          '<div class="card-h"><h3><span class="accent">▍</span>执行步骤</h3><span class="sub" id="au-prog-txt"></span></div>' +
          '<div class="card-b"><div class="progress mb12" id="au-prog-wrap" style="display:none"><div id="au-prog" style="width:0%"></div></div>' +
          '<div class="steps" id="au-steps"><div class="empty-tip small">选择文件后点击「发起审计」</div></div></div>' +
        "</div>" +
      "</div>" +
      '<div class="flex col" style="gap:15px">' +
        '<div class="card">' +
          '<div class="card-h"><h3><span class="accent">▍</span>审计报告</h3><span class="sub" id="au-rpt-time"></span></div>' +
          '<div class="card-b" id="au-report"><div class="empty-tip"><div class="big">📋</div>尚未执行审计任务</div></div>' +
        "</div>" +
        '<div class="card grow">' +
          '<div class="card-h"><h3><span class="accent">▍</span>审计历史</h3><span class="sub">最近 50 条（服务内存）</span></div>' +
          '<div class="card-b tight" id="au-history"></div>' +
        "</div>" +
      "</div>" +
    "</div>";

  function loadFiles() {
    return App.api.get("/api/files").then(function (r) {
      files = r.files || [];
      var sel = document.getElementById("au-file");
      if (!sel) return;
      sel.innerHTML = files.length
        ? files.map(function (f) {
            return '<option value="' + App.esc(f.name) + '">' + App.esc(f.name) + "（v" + f.ver + "，" + f.n + " 块，" + App.bytes(f.sizeKB * 1024) + "）</option>";
          }).join("")
        : '<option value="">（无托管文件——将自动外包默认 256KB 文件）</option>';
      syncSlider();
    }).catch(function () { files = []; });
  }

  function curFile() {
    var sel = document.getElementById("au-file");
    var name = sel ? sel.value : "";
    for (var i = 0; i < files.length; i++) if (files[i].name === name) return files[i];
    return null;
  }

  function syncSlider() {
    var f = curFile();
    var sl = document.getElementById("au-c");
    var maxN = f ? f.n : 460;
    sl.max = String(Math.max(1, maxN));
    if (Number(sl.value) > maxN) sl.value = String(Math.min(100, maxN));
    sl.dispatchEvent(new Event("input"));
  }

  function showReport(r) {
    var host = document.getElementById("au-report");
    var tt = document.getElementById("au-rpt-time");
    if (tt) tt.textContent = App.clock(r.ts);
    var head = App.verdict(r.pass, "验证通过 · 数据完整", "验证拒绝 · 数据异常",
      r.name + " v" + r.ver + " · 挑战 " + r.c + "/" + r.n + " 块 · " + (r.masked ? "掩码证明" : "无掩码对照"));
    var kv = App.kvHtml([
      ["挑战消息", App.bytes(r.challengeBytes) + "（c×(下标+系数)）"],
      ["审计证明", r.proofBytes + " B" + (r.masked ? "（恒定，与 c 无关）" : "（无掩码少 128 B）")],
      ["对照全量下载", App.bytes(r.fileBytes) + " → 通信节省 " + r.savedPct.toFixed(2) + "%"]
    ]);
    var chart = '<div class="chart-box short mt12" id="au-timing-box"><canvas id="au-timing"></canvas></div>';
    host.innerHTML = head + kv + chart;
    // 步骤耗时条形图
    if (window.DSCharts && r.timings && r.timings.length) {
      var maxMs = Math.max.apply(null, r.timings.map(function (t) { return t.ms || 0; })) || 1;
      var colors = [DSCharts.PALETTE.blue, DSCharts.PALETTE.orange, DSCharts.PALETTE.purple, DSCharts.PALETTE.green, DSCharts.PALETTE.cyan, DSCharts.PALETTE.red];
      DSCharts.hbars(document.getElementById("au-timing"), {
        items: r.timings.map(function (t, i) {
          return { label: t.name, value: (t.ms || 0) / maxMs, color: colors[i % colors.length], text: App.ms(t.ms) };
        }),
        barHeight: 16
      });
    } else {
      var box = document.getElementById("au-timing-box");
      if (box) box.remove();
    }
  }

  function refreshHistory() {
    App.api.get("/api/stats").then(function (s) {
      var host = document.getElementById("au-history");
      if (!host) return;
      var h = s.history || [];
      host.innerHTML = App.table([
        { label: "时刻", fmt: function (x) { return App.clock(x.ts); } },
        { label: "文件", fmt: function (x) { return App.esc(x.name) + " v" + x.ver; } },
        { label: "c", cls: "num", key: "c" },
        { label: "结论", fmt: function (x) { return x.pass ? '<span class="badge ok">通过</span>' : '<span class="badge bad">拒绝</span>'; } },
        { label: "证明", cls: "num", fmt: function (x) { return x.proofBytes + " B"; } },
        { label: "生成", cls: "num", fmt: function (x) { return App.ms(x.genMs); } },
        { label: "验证", cls: "num", fmt: function (x) { return App.ms(x.verMs); } }
      ], h, "暂无审计记录");
    }).catch(function () { /* 忽略 */ });
  }

  function run() {
    if (running) return;
    running = true;
    var btn = document.getElementById("au-run");
    btn.disabled = true;
    document.getElementById("au-prog-wrap").style.display = "block";
    document.getElementById("au-steps").innerHTML = "";
    var body = {
      c: Number(document.getElementById("au-c").value),
      masked: document.getElementById("au-masked").checked
    };
    var name = document.getElementById("au-file").value;
    if (name) body.name = name;
    App.api.post("/api/demo/audit", body).then(function (r) {
      return App.pollTask(r.taskId, function (t) {
        App.renderSteps(document.getElementById("au-steps"), t);
        var pw = document.getElementById("au-prog");
        if (pw) pw.style.width = Math.round((t.progress || 0) * 100) + "%";
        var pt = document.getElementById("au-prog-txt");
        if (pt) pt.textContent = t.status === "running" ? (t.step || "运行中…") : t.status === "done" ? "完成" : "";
      });
    }).then(function (t) {
      if (t.status === "done" && t.result) {
        showReport(t.result);
        App.toast(t.result.pass ? "审计通过 ✔ 证明 " + t.result.proofBytes + " B，通信节省 " + t.result.savedPct.toFixed(1) + "%" : "审计拒绝 ✘ 数据完整性异常", t.result.pass ? "ok" : "err", 4600);
        refreshHistory();
        App.refreshStats();
      } else {
        App.toast("审计失败：" + (t.error || "未知错误"), "err", 5000);
      }
    }).catch(function (e) {
      App.toast("审计请求失败：" + e.message, "err");
    }).then(function () {
      running = false;
      btn.disabled = false;
    });
  }

  App.register("audit", {
    title: "审计任务中心",
    sub: "挑战-响应-验证全流程真实运行 · 掩码隐私保护 · 恒 4576B 证明",
    render: function (el) {
      el.innerHTML = HTML;
      App.bindRange(document.getElementById("au-c"), function (v) {
        document.getElementById("au-c-v").textContent = v;
      });
      document.getElementById("au-file").addEventListener("change", syncSlider);
      document.getElementById("au-run").addEventListener("click", run);
      loadFiles();
      refreshHistory();
    }
  });
})();
