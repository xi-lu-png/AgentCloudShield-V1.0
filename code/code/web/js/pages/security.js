/* ============================================================
   页面 5：安全攻击实验室
   15 类可交互攻击（真实重跑）+ 21 项安全测试回放
   ============================================================ */
(function () {
  "use strict";

  var attacks = [], running = false, curAtk = null, lastResults = {};

  /* 预期结果 → 徽章样式 */
  function expBadge(expected) {
    var map = {
      "accept": ["ok", "应接受"],
      "reject": ["info", "应拒绝"],
      "detect": ["warn", "应检出"],
      "fail/succeed": ["pur", "掩码组 0 泄露"],
      "accept(旧)": ["mut", "旧方案应被攻破"]
    };
    var m = map[expected] || ["mut", expected];
    return '<span class="badge ' + m[0] + '">' + App.esc(m[1]) + "</span>";
  }

  /* 结果 detail 字段中文标签 */
  var DETAIL_LABELS = {
    note: "说明", maskedLeaks: "掩码组泄露", plainLeaks: "对照组泄露（无掩码）",
    complaints: "DKG 投诉次数", dealerQualified: "作恶者仍合格？", keygenAfterDisqualify: "取消资格后密钥生成",
    detected: "恶意份额检出", registered: "非法登记成功节点", newVersion: "新版本号",
    registerOk: "新版本登记", honestNewAccepted: "新版本诚实应答", oldReRegister: "旧版本重新登记（应 0）"
  };

  function detailKv(detail) {
    if (!detail || !Object.keys(detail).length) return "";
    var h = '<dl class="kv mt12">';
    Object.keys(detail).forEach(function (k) {
      var v = detail[k];
      if (typeof v === "boolean") v = v ? "是 ✔" : "否";
      h += "<dt>" + App.esc(DETAIL_LABELS[k] || k) + '</dt><dd class="txt">' + App.esc(v) + "</dd>";
    });
    return h + "</dl>";
  }

  var HTML =
    '<div class="grid c3 mb12" style="margin-bottom:15px">' +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>标准安全测试回放</h3></div>' +
        '<div class="card-b"><div class="chart-box short"><canvas id="sec-donut"></canvas></div></div></div>' +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>安全性结论</h3></div>' +
        '<div class="card-b small" style="line-height:1.9;color:var(--muted)">' +
        "<b class='green'>21/21 项测试全部符合预期</b>（100 次/项重复）：<br>" +
        "· 定理 1：CDH 下认证器/签名/PoP 不可伪造——即使攻破<b>全部</b> KS 并与云合谋<br>" +
        "· 定理 2：审计可靠 + 可提取——重排/混拼/替换/重放全部拒绝<br>" +
        "· 定理 3：掩码证明对 TPA 零知识——c=1 恢复率 0%<br>" +
        "· 推论 1：数据损毁比例 d/n=1%、c=460 时检出率 <b class='cyan'>&gt;99%</b>" +
        "</div></div>" +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>三道防线</h3></div>' +
        '<div class="card-b" id="sec-defense"></div></div>' +
    "</div>" +
    '<div class="card mb12" style="margin-bottom:15px">' +
      '<div class="card-h"><h3><span class="accent">▍</span>交互攻击实验（15 类 · 真实重跑）</h3>' +
      '<span class="sub">点击卡片打开实验抽屉；专用环境与托管数据隔离</span></div>' +
      '<div class="card-b" id="sec-groups"></div>' +
    "</div>" +
    '<div class="card">' +
      '<div class="card-h"><h3><span class="accent">▍</span>完整 21 项安全测试明细（CSV 回放）</h3><span class="sub" id="sec-sum"></span></div>' +
      '<div class="card-b tight" id="sec-table"></div>' +
    "</div>" +
    '<div class="drawer-mask" id="sec-mask"></div>' +
    '<div class="drawer" id="sec-drawer">' +
      '<div class="drawer-h"><h3 id="dw-name"></h3><span class="x" id="dw-close">✕</span></div>' +
      '<div class="drawer-b">' +
        '<div class="flex wrap mb12" id="dw-badges"></div>' +
        '<div class="small muted mb12" style="line-height:1.8" id="dw-explain"></div>' +
        '<div class="flex mb12"><div class="field"><label>试验次数</label>' +
          '<select id="dw-trials"><option value="1">1（快跑）</option><option value="3" selected>3</option>' +
          '<option value="10">10</option><option value="20">20</option><option value="50">50</option></select></div>' +
          '<button class="btn solid" id="dw-run" style="margin-left:auto">⚔ 实时重跑</button></div>' +
        '<div class="steps" id="dw-steps"></div>' +
        '<div id="dw-result"></div>' +
      "</div>" +
    "</div>";

  /* ---------- 攻击卡片 ---------- */

  function buildGroups() {
    var host = document.getElementById("sec-groups");
    var order = [], byCat = {};
    attacks.forEach(function (a) {
      if (!byCat[a.category]) { byCat[a.category] = []; order.push(a.category); }
      byCat[a.category].push(a);
    });
    host.innerHTML = order.map(function (cat) {
      var cards = byCat[cat].map(function (a) {
        return '<div class="atk-card" data-id="' + a.id + '">' +
          '<span class="a-cat badge mut">' + App.esc(a.category) + "</span>" +
          '<span class="a-result" id="atk-res-' + a.id + '"></span>' +
          '<div class="a-name">' + App.esc(a.name) + "</div>" +
          '<div class="flex" style="gap:6px">' + expBadge(a.expected) + '<span class="badge pur">可实时重跑</span></div>' +
          '<div class="a-exp">' + App.esc((a.explain || "").slice(0, 64)) + "…</div>" +
          "</div>";
      }).join("");
      return '<div class="mb12"><div class="small cyan mb8" style="letter-spacing:1px">◆ ' + App.esc(cat) + "</div>" +
        '<div class="atk-grid">' + cards + "</div></div>";
    }).join("");
    host.querySelectorAll(".atk-card").forEach(function (c) {
      c.addEventListener("click", function () { openDrawer(c.getAttribute("data-id")); });
    });
  }

  /* ---------- 抽屉 ---------- */

  function openDrawer(id) {
    curAtk = null;
    attacks.forEach(function (a) { if (a.id === id) curAtk = a; });
    if (!curAtk) return;
    document.querySelectorAll(".atk-card").forEach(function (c) {
      c.classList.toggle("sel", c.getAttribute("data-id") === id);
    });
    document.getElementById("dw-name").textContent = curAtk.name;
    document.getElementById("dw-badges").innerHTML =
      '<span class="badge mut">' + App.esc(curAtk.category) + "</span>" + expBadge(curAtk.expected);
    document.getElementById("dw-explain").textContent = curAtk.explain;
    document.getElementById("dw-steps").innerHTML = "";
    var last = lastResults[id];
    document.getElementById("dw-result").innerHTML = last ? resultHtml(last) :
      '<div class="empty-tip small">点击「实时重跑」在本机真实执行该攻击实验</div>';
    document.getElementById("sec-mask").classList.add("show");
    document.getElementById("sec-drawer").classList.add("show");
  }

  function closeDrawer() {
    document.getElementById("sec-mask").classList.remove("show");
    document.getElementById("sec-drawer").classList.remove("show");
    document.querySelectorAll(".atk-card").forEach(function (c) { c.classList.remove("sel"); });
  }

  function resultHtml(r) {
    var verdict = App.verdict(r.pass, "符合预期 ✔", "不符合预期 ✘",
      "accepted " + r.accepted + "/" + r.trials + " · blocked " + r.blocked + "/" + r.trials + " · 耗时 " + App.ms(r.ms));
    return verdict + detailKv(r.detail);
  }

  function runAttack() {
    if (running || !curAtk) return;
    running = true;
    var btn = document.getElementById("dw-run");
    btn.disabled = true;
    var trials = Number(document.getElementById("dw-trials").value);
    document.getElementById("dw-steps").innerHTML = "";
    document.getElementById("dw-result").innerHTML = "";
    App.api.post("/api/demo/attack", { id: curAtk.id, trials: trials }).then(function (r) {
      return App.pollTask(r.taskId, function (t) {
        App.renderSteps(document.getElementById("dw-steps"), t);
      });
    }).then(function (t) {
      if (t.status === "done" && t.result) {
        var r = t.result;
        lastResults[r.id] = r;
        document.getElementById("dw-result").innerHTML = resultHtml(r);
        var slot = document.getElementById("atk-res-" + r.id);
        if (slot) slot.innerHTML = r.pass ? '<span class="badge ok">✔</span>' : '<span class="badge bad">✘</span>';
        App.toast((r.pass ? "符合预期 ✔ " : "不符合预期 ✘ ") + r.name + "（" + r.accepted + "/" + r.trials + " accepted）", r.pass ? "ok" : "err", 4200);
      } else {
        document.getElementById("dw-result").innerHTML = App.verdict(false, "", "实验失败", t.error || "");
      }
    }).catch(function (e) {
      App.toast("攻击实验请求失败：" + e.message, "err");
    }).then(function () {
      running = false;
      btn.disabled = false;
    });
  }

  /* ---------- 回放数据 ---------- */

  function loadReplay() {
    App.api.get("/api/security").then(function (d) {
      var rows = d.rows || [];
      document.getElementById("sec-sum").textContent = "共 " + d.total + " 项 · 符合预期 " + d.asExpected + " 项";
      if (window.DSCharts) {
        DSCharts.donut(document.getElementById("sec-donut"), {
          items: [
            { label: "符合预期", value: d.asExpected, color: DSCharts.PALETTE.green },
            { label: "不符合预期", value: Math.max(0, d.total - d.asExpected), color: DSCharts.PALETTE.red }
          ],
          centerText: d.asExpected + "/" + d.total,
          centerSub: "安全测试符合预期率"
        });
      }
      /* 明细表：test, expected, trials, accepted_or_succeeded, rejected_or_failed */
      var good = 0;
      var trs = rows.map(function (r) {
        var expected = String(r[1]), trials = Number(r[2]), ok = Number(r[3]), bad = Number(r[4]);
        var isGood = (expected === "reject" || expected === "fail") ? ok === 0 : ok === trials;
        if (isGood) good++;
        return { test: r[0], expected: expected, trials: trials, ok: ok, bad: bad, good: isGood };
      });
      document.getElementById("sec-table").innerHTML = App.table([
        { label: "安全测试", fmt: function (x) { return App.esc(x.test); } },
        { label: "预期", fmt: function (x) { return expBadge(x.expected); } },
        { label: "试验", cls: "num", key: "trials" },
        { label: "接受/成功", cls: "num", key: "ok" },
        { label: "拒绝/失败", cls: "num", key: "bad" },
        { label: "判定", fmt: function (x) { return x.good ? '<span class="badge ok">符合</span>' : '<span class="badge bad">异常</span>'; } }
      ], trs, "无回放数据");
    }).catch(function (e) {
      document.getElementById("sec-table").innerHTML = '<div class="empty-tip">安全测试数据加载失败：' + App.esc(e.message) + "</div>";
    });
    /* 三道防线卡 */
    document.getElementById("sec-defense").innerHTML = [
      ["密钥防线", "门限 DKG（σ 永不重构）+ 私钥 b 混入用户秘密 a + PoP 注册", "purple"],
      ["数据防线", "单射扇区编码 + 认证器绑定 ⟨ID,A,name,ver,j⟩ + H3 域分离", "cyan"],
      ["元数据防线", "BLS 签名标签 + t-of-m 登记 + 版本严格单调递增", "green"]
    ].map(function (d) {
      return '<div class="mb12"><div class="flex"><span class="badge ' + d[2] + '">' + d[0] + '</span></div>' +
        '<div class="small muted mt8" style="line-height:1.7">' + d[1] + "</div></div>";
    }).join("");
  }

  /* ---------- 页面注册（挂载到前端路由并绑定控件事件） ---------- */

  App.register("security", {
    title: "安全攻击实验室",
    sub: "15 类交互攻击真实重跑 + 完整 21 项安全测试回放 · 定理 1–3 与推论 1 实证",
    render: function (el) {
      el.innerHTML = HTML;
      document.getElementById("sec-mask").addEventListener("click", closeDrawer);
      document.getElementById("dw-close").addEventListener("click", closeDrawer);
      document.getElementById("dw-run").addEventListener("click", runAttack);
      App.api.get("/api/attacks").then(function (r) {
        attacks = r.attacks || [];
        buildGroups();
      }).catch(function (e) {
        document.getElementById("sec-groups").innerHTML = '<div class="empty-tip">攻击目录加载失败：' + App.esc(e.message) + "</div>";
      });
      loadReplay();
    },
    onHide: closeDrawer
  });
})();
