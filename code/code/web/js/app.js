/* ============================================================
   智能体云盾防护系统 V1.0 —— 应用框架
   职责：哈希路由 / REST 封装 / 任务轮询 / 通用 UI 构件 / 顶栏状态
   页面模块通过 App.register(id, def) 注册，def = {title, sub, render(el), onShow?, onHide?}
   ============================================================ */
(function () {
  "use strict";

  var App = window.App = {
    pages: {},        // 页面注册表
    current: null,    // 当前页面 id
    stats: null,      // 最近一次 /api/stats 快照
  };

  /* ==================== REST 封装 ==================== */

  App.api = {
    get: function (url) {
      return fetch(url).then(function (r) {
        return r.json().then(function (j) {
          if (!r.ok) throw new Error(j.error || ("HTTP " + r.status));
          return j;
        });
      });
    },
    post: function (url, body) {
      return fetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body || {}),
      }).then(function (r) {
        return r.json().then(function (j) {
          if (!r.ok) throw new Error(j.error || ("HTTP " + r.status));
          return j;
        });
      });
    },
  };

  /* ==================== 任务轮询 ==================== */

  /**
   * 轮询后台任务直至完成。
   * @param {string} taskId 任务编号
   * @param {function} onUpdate 每次快照回调（可更新步骤时间轴 UI）
   * @returns {Promise<Object>} 最终任务快照
   */
  App.pollTask = function (taskId, onUpdate) {
    return new Promise(function (resolve, reject) {
      var timer = setInterval(function () {
        App.api.get("/api/task?id=" + encodeURIComponent(taskId)).then(function (t) {
          if (onUpdate) onUpdate(t);
          if (t.status === "done" || t.status === "error") {
            clearInterval(timer);
            resolve(t);
          }
        }).catch(function (e) { clearInterval(timer); reject(e); });
      }, 420);
    });
  };

  /* ==================== 通用 UI 构件 ==================== */

  /** 由 HTML 字符串创建元素 */
  App.el = function (html) {
    var d = document.createElement("div");
    d.innerHTML = html.trim();
    return d.firstElementChild;
  };

  /** HTML 转义（所有动态文本必须过这里） */
  App.esc = function (s) {
    return String(s == null ? "" : s).replace(/[&<>"']/g, function (c) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c];
    });
  };

  /** 浮动提示 */
  App.toast = function (msg, type, ms) {
    var host = document.getElementById("toasts");
    var t = App.el('<div class="toast ' + (type || "") + '">' + App.esc(msg) + "</div>");
    host.appendChild(t);
    setTimeout(function () {
      t.classList.add("out");
      setTimeout(function () { t.remove(); }, 320);
    }, ms || 3200);
  };

  /** 数字格式化：大数缩写 + 千分位 */
  App.num = function (v, dec) {
    if (v == null || isNaN(v)) return "—";
    v = Number(v);
    var a = Math.abs(v);
    if (a >= 1e9) return (v / 1e9).toFixed(2) + " G";
    if (a >= 1e6) return (v / 1e6).toFixed(2) + " M";
    if (a >= 1e4) return (v / 1e3).toFixed(1) + " K";
    if (dec != null) return v.toFixed(dec);
    if (a >= 100) return String(Math.round(v));
    if (a >= 1) return v.toFixed(1);
    return v.toFixed(2);
  };

  /** 字节格式化 */
  App.bytes = function (b) {
    if (b == null) return "—";
    if (b >= 1 << 30) return (b / (1 << 30)).toFixed(2) + " GB";
    if (b >= 1 << 20) return (b / (1 << 20)).toFixed(2) + " MB";
    if (b >= 1024) return (b / 1024).toFixed(1) + " KB";
    return b + " B";
  };

  /** 毫秒格式化 */
  App.ms = function (v) {
    if (v == null || isNaN(v)) return "—";
    v = Number(v);
    if (v >= 1000) return (v / 1000).toFixed(2) + " s";
    return v.toFixed(1) + " ms";
  };

  /** 时刻 HH:MM:SS */
  App.clock = function (ts) {
    var d = ts ? new Date(ts) : new Date();
    function p(x) { return (x < 10 ? "0" : "") + x; }
    return p(d.getHours()) + ":" + p(d.getMinutes()) + ":" + p(d.getSeconds());
  };

  /** 任务步骤时间轴 HTML（配合 App.renderSteps 增量刷新） */
  App.renderSteps = function (host, task) {
    var html = "";
    (task.steps || []).forEach(function (s, i) {
      var icon = s.status === "done" ? "✓" : s.status === "error" ? "✕" : "◌";
      html += '<div class="step-item ' + s.status + '">' +
        '<div class="step-dot">' + icon + "</div>" +
        '<div class="step-body"><div class="step-name">' + App.esc(s.name) +
        (s.ms != null && s.status !== "running" ? '<span class="ms">' + App.ms(s.ms) + "</span>" : "") +
        "</div>" + (s.desc ? '<div class="step-desc">' + App.esc(s.desc) + "</div>" : "") +
        "</div></div>";
    });
    if (!html) html = '<div class="empty-tip small">等待任务启动…</div>';
    host.innerHTML = html;
  };

  /** 键值对面板 HTML；pairs=[key, value, cls?]，cls="html" 时 value 按原始 HTML 插入（调用方自行保证安全） */
  App.kvHtml = function (pairs) {
    var h = '<dl class="kv">';
    pairs.forEach(function (p) {
      var isHtml = p[2] === "html";
      var cls = isHtml ? "txt" : (p[2] || "");
      var val = isHtml ? p[1] : App.esc(p[1]);
      h += "<dt>" + App.esc(p[0]) + '</dt><dd class="' + cls + '">' + val + "</dd>";
    });
    return h + "</dl>";
  };

  /** 结论大徽章 HTML */
  App.verdict = function (pass, okText, badText, sub) {
    return '<div class="big-verdict ' + (pass ? "pass" : "fail") + '">' +
      '<div class="v-icon">' + (pass ? "✔" : "✘") + "</div>" +
      '<div class="v-text">' + App.esc(pass ? okText : badText) + "</div>" +
      (sub ? '<div class="v-sub">' + App.esc(sub) + "</div>" : "") + "</div>";
  };

  /** 简单表格 HTML：cols=[{key,label,cls,fmt}] */
  App.table = function (cols, rows, emptyText) {
    var h = '<div class="tbl-wrap"><table class="tbl"><thead><tr>';
    cols.forEach(function (c) { h += "<th" + (c.cls ? ' class="' + c.cls + '"' : "") + ">" + App.esc(c.label) + "</th>"; });
    h += "</tr></thead><tbody>";
    if (!rows || !rows.length) {
      h += '<tr class="empty"><td colspan="' + cols.length + '">' + App.esc(emptyText || "暂无数据") + "</td></tr>";
    } else {
      rows.forEach(function (r, ri) {
        h += "<tr>";
        cols.forEach(function (c) {
          var v = c.fmt ? c.fmt(r, ri) : r[c.key];
          h += "<td" + (c.cls ? ' class="' + c.cls + '"' : "") + ">" + (v == null ? "—" : v) + "</td>";
        });
        h += "</tr>";
      });
    }
    return h + "</tbody></table></div>";
  };

  /** 滑杆填充比例（配合 range 的 --fill 变量） */
  App.bindRange = function (input, oninput) {
    function upd() {
      var pct = (input.value - input.min) / (input.max - input.min) * 100;
      input.style.setProperty("--fill", pct + "%");
      if (oninput) oninput(Number(input.value));
    }
    input.addEventListener("input", upd);
    upd();
  };

  /** CSV 数据集：取一列原始值 */
  App.col = function (ds, name) {
    var i = (ds.columns || []).indexOf(name);
    if (i < 0) return [];
    return (ds.rows || []).map(function (r) { return r[i]; });
  };

  /** CSV 数据集：取一列数值（非数值 → null） */
  App.colNum = function (ds, name) {
    return App.col(ds, name).map(function (v) {
      if (typeof v === "number") return v;
      var f = parseFloat(v);
      return isNaN(f) ? null : f;
    });
  };

  /* ==================== 顶栏状态 ==================== */

  var statsTimer = null;

  App.refreshStats = function () {
    return App.api.get("/api/stats").then(function (s) {
      App.stats = s;
      var dot = document.getElementById("sys-dot");
      var st = document.getElementById("sys-status");
      dot.className = "dot ok";
      st.textContent = "服务在线 · 内核" + (s.systemReady ? "已就绪" : "待初始化");
      setChip("chip-ks", "KS 集群", s.m + "/" + s.m);
      setChip("chip-files", "托管文件", s.filesOutsourced);
      setChip("chip-audits", "审计", s.auditsRun);
      return s;
    }).catch(function () {
      var dot = document.getElementById("sys-dot");
      dot.className = "dot err";
      document.getElementById("sys-status").textContent = "服务连接失败";
    });
  };

  function setChip(id, label, value) {
    var c = document.getElementById(id);
    if (c) c.innerHTML = label + " <b>" + App.esc(value) + "</b>";
  }

  /* ==================== 路由 ==================== */

  App.register = function (id, def) { App.pages[id] = def; };

  App.go = function (hash) {
    var id = (hash || location.hash || "#/overview").replace(/^#\//, "") || "overview";
    if (!App.pages[id]) id = "overview";
    if (App.current === id) return;
    var page = document.getElementById("page");
    // 卸载旧页面
    if (App.current && App.pages[App.current] && App.pages[App.current].onHide) {
      try { App.pages[App.current].onHide(); } catch (e) { console.warn(e); }
    }
    page.innerHTML = "";
    App.current = id;
    var def = App.pages[id];
    document.getElementById("page-title").textContent = def.title || id;
    document.getElementById("page-sub").textContent = def.sub || "";
    document.querySelectorAll(".nav-item").forEach(function (a) {
      a.classList.toggle("active", a.getAttribute("data-page") === id);
    });
    try {
      def.render(page);
      if (def.onShow) def.onShow(page);
    } catch (e) {
      page.innerHTML = '<div class="card"><div class="card-b"><div class="big-verdict fail"><div class="v-icon">✘</div><div class="v-text">页面加载失败</div><div class="v-sub">' + App.esc(e.message || e) + "</div></div></div></div>";
      console.error(e);
    }
  };

  /* ==================== 启动 ==================== */

  document.addEventListener("DOMContentLoaded", function () {
    var yearEl = document.getElementById("year");
    if (yearEl) yearEl.textContent = new Date().getFullYear();
    setInterval(function () {
      document.getElementById("chip-clock").innerHTML = "本机时间 <b>" + App.clock() + "</b>";
    }, 1000);
    window.addEventListener("hashchange", function () { App.go(location.hash); });
    App.refreshStats();
    statsTimer = setInterval(App.refreshStats, 5000);
    App.go(location.hash);
  });
})();
