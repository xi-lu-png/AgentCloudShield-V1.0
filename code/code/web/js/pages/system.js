/* ============================================================
   页面 8：系统设置与日志 —— 参数与环境 / 运行日志 / 关于系统
   ============================================================ */
(function () {
  "use strict";

  var logTimer = null, logSince = 0, logPaused = false, logCount = 0;

  var HTML =
    '<div class="tabs" id="sy-tabs">' +
      '<div class="tab active" data-t="params">参数与环境</div>' +
      '<div class="tab" data-t="logs">运行日志</div>' +
      '<div class="tab" data-t="about">关于系统</div>' +
    "</div>" +
    '<div id="sy-body"></div>';

  /* ---------- 参数与环境 ---------- */

  function renderParams(host) {
    host.innerHTML =
      '<div class="grid c2 mb12" style="margin-bottom:15px">' +
        '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>密码学参数（运行时真实值）</h3></div>' +
          '<div class="card-b" id="sy-pairing"></div></div>' +
        '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>本机运行环境（实时探测）</h3></div>' +
          '<div class="card-b" id="sy-live"></div></div>' +
      "</div>" +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>运行环境基线（内置 environment.csv 回放）</h3></div>' +
        '<div class="card-b tight" id="sy-envcsv"></div></div>';
    App.api.get("/api/pairing").then(function (s) {
      var el = document.getElementById("sy-pairing");
      if (!el) return;
      el.innerHTML = App.kvHtml([
        ["配对类型", "Type A（超奇异椭圆曲线，JPBC 2.0.0）"],
        ["群阶 |q|", s.qBits + " bit（安全强度 ≈ AES-192 / RSA-1536 相当）"],
        ["G 元素（压缩）", s.gBytes + " B"],
        ["G_T 元素", s.gtBytes + " B"],
        ["Z_q 元素", s.zrBytes + " B"],
        ["扇区大小", s.sectorBytes + " B（单射编码：2^152 < q）"],
        ["门限 t-of-m", s.t + " / " + s.m],
        ["系统就绪", s.systemReady ? "是 ✔（内核已初始化）" : "待首次任务自动初始化"],
        ["运行时长", Math.floor(s.uptimeMs / 60000) + " 分 " + Math.floor(s.uptimeMs % 60000 / 1000) + " 秒"]
      ]);
    }).catch(function (e) {
      var el = document.getElementById("sy-pairing");
      if (el) el.innerHTML = '<div class="empty-tip">参数加载失败：' + App.esc(e.message) + "</div>";
    });
    App.api.get("/api/env").then(function (r) {
      var el = document.getElementById("sy-live");
      if (!el) return;
      var lv = r.live || {};
      el.innerHTML = App.kvHtml([
        ["CPU", lv.cpu || "—"],
        ["可用核心", (lv.cores || "—") + " 线程"],
        ["物理内存", (lv.memoryGB || "—") + " GB"],
        ["JVM 最大堆", (lv.heapGB || "—") + " GB"],
        ["操作系统", lv.os || "—"],
        ["Java 运行时", lv.jvm || "—"]
      ]);
      var csv = r.csv || {};
      var keys = Object.keys(csv);
      var rows = keys.map(function (k) { return { key: k, value: csv[k] }; });
      var host2 = document.getElementById("sy-envcsv");
      if (host2) {
        host2.innerHTML = App.table([
          { label: "项目", key: "key" },
          { label: "配置", fmt: function (x) { return App.esc(x.value); } }
        ], rows, "无环境数据");
      }
    }).catch(function (e) {
      var el = document.getElementById("sy-live");
      if (el) el.innerHTML = '<div class="empty-tip">环境加载失败：' + App.esc(e.message) + "</div>";
    });
  }

  /* ---------- 运行日志 ---------- */

  function lineClass(text) {
    if (/异常|失败|错误|ERROR|Exception/i.test(text)) return "l-err";
    if (/WARN|投诉|取消资格|警告/i.test(text)) return "l-warn";
    if (/\[demo\]|\[audit\]|完成|通过/i.test(text)) return "l-hi";
    return "";
  }

  function pullLogs() {
    if (logPaused) return;
    App.api.get("/api/logs?since=" + logSince).then(function (r) {
      var box = document.getElementById("sy-console");
      if (!box) return;
      (r.lines || []).forEach(function (l) {
        var d = document.createElement("div");
        d.className = lineClass(l.text);
        d.innerHTML = '<span class="l-t">#' + l.seq + "</span> " + App.esc(l.text);
        box.appendChild(d);
        logCount++;
      });
      if (r.lines && r.lines.length) {
        while (box.childElementCount > 1200) box.removeChild(box.firstElementChild);
        box.scrollTop = box.scrollHeight;
        var c = document.getElementById("sy-logcount");
        if (c) c.textContent = "已接收 " + logCount + " 行";
      }
      logSince = r.next != null ? r.next : logSince;
    }).catch(function () { /* 服务瞬断时静默重试 */ });
  }

  function renderLogs(host) {
    host.innerHTML =
      '<div class="card">' +
        '<div class="card-h"><h3><span class="accent">▍</span>全局运行日志（实时）</h3>' +
          '<div class="flex" style="gap:8px"><span class="sub" id="sy-logcount">已接收 0 行</span>' +
          '<button class="btn sm ghost" id="sy-logpause">⏸ 暂停</button>' +
          '<button class="btn sm ghost" id="sy-logclear">清屏</button></div></div>' +
        '<div class="card-b"><div class="console" id="sy-console" style="height:calc(100vh - 260px)"></div>' +
        '<div class="small muted mt8">日志来源：任务事件（外包/审计/攻击/DKG）、内核输出与控制台 tee；环形缓冲 2000 行。</div></div>' +
      "</div>";
    logSince = 0; logCount = 0; logPaused = false;
    document.getElementById("sy-logpause").addEventListener("click", function () {
      logPaused = !logPaused;
      this.textContent = logPaused ? "▶ 继续" : "⏸ 暂停";
    });
    document.getElementById("sy-logclear").addEventListener("click", function () {
      document.getElementById("sy-console").innerHTML = "";
      logCount = 0;
    });
    pullLogs();
    logTimer = setInterval(pullLogs, 1500);
  }

  /* ---------- 关于 ---------- */

  function renderAbout(host) {
    host.innerHTML =
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>技术栈与模块构成</h3></div>' +
        '<div class="card-b small muted" style="line-height:2">' +
        "<b class='cyan'>后端（纯 Java，零第三方 Web 框架）</b><br>" +
        "· hpcc.util —— 配对封装 / 域分离哈希 H1–H4 / Pippenger 多重幂<br>" +
        "· hpcc.data —— 单射字节-扇区编码（MemoryFile）<br>" +
        "· hpcc.scheme —— 五算法编排 / 扇区认证器 / 掩码证明 / 批量验证 / Feldman DKG / KS 登记<br>" +
        "· hpcc.net —— 多进程 KS 节点 / 双向认证 TLS 1.3 / 时延与故障仿真<br>" +
        "· hpcc.web —— 内嵌 HTTP 服务 / REST 接口 / 异步任务系统 / 日志环形缓冲<br>" +
        "<b class='cyan'>前端（零构建、全离线）</b><br>" +
        "· Three.js r149（本地打包）3D 态势场景 + 自研轨道控制器<br>" +
        "· 自研 Canvas 图表库（折线/柱状/环形/排行，误差棒与对数轴）<br>" +
        "· 原生 SPA 哈希路由 + 深色科技主题样式" +
        "</div></div>";
  }

  /* ---------- 页面注册（挂载到前端路由并绑定控件事件） ---------- */

  App.register("system", {
    title: "系统设置",
    sub: "密码学与运行参数 · 全局实时日志 · 技术栈与模块构成",
    render: function (el) {
      el.innerHTML = HTML;
      var body = el.querySelector("#sy-body");
      function show(t) {
        el.querySelectorAll("#sy-tabs .tab").forEach(function (d) {
          d.classList.toggle("active", d.getAttribute("data-t") === t);
        });
        if (logTimer) { clearInterval(logTimer); logTimer = null; }
        if (t === "params") renderParams(body);
        else if (t === "logs") renderLogs(body);
        else renderAbout(body);
      }
      el.querySelectorAll("#sy-tabs .tab").forEach(function (d) {
        d.addEventListener("click", function () { show(d.getAttribute("data-t")); });
      });
      show("params");
    },
    onHide: function () {
      if (logTimer) { clearInterval(logTimer); logTimer = null; }
    }
  });
})();
