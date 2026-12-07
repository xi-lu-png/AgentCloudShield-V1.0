/* ============================================================
   页面 2：数据外包管理 —— MemAuth 真实运行
   模拟生成 / 上传真实文件 → MEMPACK 打包 → 单射编码 → 认证器 → BLS 标签 → 登记
   ============================================================ */
(function () {
  "use strict";

  var running = false, packing = false;

  var HTML =
    '<div class="card mb15">' +
      '<div class="card-h"><h3><span class="accent">▍</span>上传本地文件 · 打包外包</h3>' +
        '<span class="sub">真实文件 → MEMPACK v1 容器 → MemAuth 打标 → KS 集群登记</span></div>' +
      '<div class="card-b">' +
        '<div class="grid c2">' +
          '<div>' +
            '<div class="field"><label>选择文件（可多选；单文件 ≤ 8MB，总量 ≤ 16MB，≤ 32 个）</label>' +
              '<input type="file" id="os-up-pick" multiple class="file-pick"></div>' +
            '<div class="small muted mb12" id="os-up-status">暂存区为空</div>' +
            '<div id="os-up-staged"></div>' +
            '<div class="flex mt12"><button class="btn ghost sm" id="os-up-clear">🗑 清空暂存区</button></div>' +
          "</div>" +
          '<div>' +
            '<div class="field"><label>打包归档名</label><input type="text" id="os-up-name" value="agent-upload.mem" maxlength="40"></div>' +
            '<div class="field"><label>块大小 L_b</label>' +
              '<select id="os-up-block"><option value="1">1 KB</option><option value="2">2 KB</option>' +
              '<option value="4" selected>4 KB（默认）</option><option value="8">8 KB</option>' +
              '<option value="16">16 KB</option><option value="32">32 KB</option></select></div>' +
            '<div class="flex"><button class="btn solid" id="os-up-run">📦 打包并外包</button>' +
              '<span class="small muted" style="align-self:center">打包容器整体打标，内部任一字节被改都会被审计识破</span></div>' +
            '<div class="steps mt12" id="os-up-steps"><div class="empty-tip small">上传文件后点「打包并外包」</div></div>' +
          "</div>" +
        "</div>" +
        '<div id="os-up-result"></div>' +
      "</div>" +
    "</div>" +
    '<div class="grid side-l">' +
      '<div class="flex col" style="gap:15px">' +
        '<div class="card">' +
          '<div class="card-h"><h3><span class="accent">▍</span>模拟生成外包</h3><span class="sub">真实调用密码内核（小规模）</span></div>' +
          '<div class="card-b">' +
            '<div class="flex col" style="gap:14px">' +
              '<div class="field"><label>文件名（智能体记忆档案）</label><input type="text" id="os-name" value="demo-mem.mem" maxlength="40"></div>' +
              '<div class="field"><label>文件大小：<span class="val" id="os-size-v">256 KB</span></label>' +
                '<input type="range" id="os-size" min="16" max="4096" step="16" value="256"></div>' +
              '<div class="field"><label>块大小 L_b（每块 19 字节扇区）</label>' +
                '<select id="os-block"><option value="1">1 KB</option><option value="2">2 KB</option>' +
                '<option value="4" selected>4 KB（默认）</option><option value="8">8 KB</option>' +
                '<option value="16">16 KB</option><option value="32">32 KB</option></select></div>' +
              '<div class="flex"><button class="btn solid" id="os-run">⬆ 执行外包</button>' +
                '<button class="btn ghost" id="os-reset">恢复默认</button></div>' +
              '<div class="small muted" style="line-height:1.7">同名文件再次外包将自动<b class="cyan">版本 +1</b> 并重新登记（版本严格递增，旧版本认证器全部失效——抗回滚机制）。</div>' +
            "</div>" +
          "</div>" +
        "</div>" +
        '<div class="card grow">' +
          '<div class="card-h"><h3><span class="accent">▍</span>执行步骤</h3><span class="sub" id="os-prog-txt"></span></div>' +
          '<div class="card-b"><div class="progress mb12" id="os-prog-wrap" style="display:none"><div id="os-prog" style="width:0%"></div></div>' +
          '<div class="steps" id="os-steps"><div class="empty-tip small">设置参数后点击「执行外包」</div></div></div>' +
        "</div>" +
      "</div>" +
      '<div class="flex col" style="gap:15px">' +
        '<div class="card">' +
          '<div class="card-h"><h3><span class="accent">▍</span>外包结果</h3><span class="sub">标签生成 / 登记 / 存储开销</span></div>' +
          '<div class="card-b" id="os-result"><div class="empty-tip"><div class="big">📦</div>尚未执行外包任务</div></div>' +
        "</div>" +
        '<div class="card grow">' +
          '<div class="card-h"><h3><span class="accent">▍</span>已托管文件</h3><span class="sub" id="os-fcount"></span></div>' +
          '<div class="card-b tight" id="os-files"></div>' +
        "</div>" +
      "</div>" +
    "</div>";

  function kindBadge(f) {
    return f.kind === "packed"
      ? ' <span class="badge purple" title="MEMPACK 打包归档">📦 打包×' + f.fileCount + "</span>"
      : ' <span class="badge info" title="模拟记忆文本">📝 文本</span>';
  }

  function refreshFiles() {
    return App.api.get("/api/files").then(function (r) {
      var files = r.files || [];
      var fc = document.getElementById("os-fcount");
      if (fc) fc.textContent = files.length ? files.length + " 个文件在册" : "";
      var host = document.getElementById("os-files");
      if (!host) return files;
      host.innerHTML = App.table([
        { label: "文件 / 版本", fmt: function (f) { return "<b>" + App.esc(f.name) + "</b>" + kindBadge(f) + ' <span class="badge info">v' + f.ver + "</span>"; } },
        { label: "大小", cls: "num", fmt: function (f) { return App.bytes(f.sizeKB * 1024); } },
        { label: "块", cls: "num", key: "n" },
        { label: "扇区/块", cls: "num", key: "s" },
        { label: "登记", cls: "num", fmt: function (f) { return '<span class="badge ok">' + f.registered + "</span>"; } },
        { label: "开销", cls: "num", fmt: function (f) { return f.overheadPct.toFixed(3) + "%"; } },
        { label: "标签耗时", cls: "num", fmt: function (f) { return App.ms(f.tagMs); } },
        { label: "签名摘要", fmt: function (f) { return '<span class="mono">' + App.esc(f.tagSig) + "…</span>"; } }
      ], files, "暂无外包文件 —— 上传打包或在左下执行模拟外包");
      return files;
    }).catch(function () { return []; });
  }

  /* ---------- 上传与打包 ---------- */

  function renderStaged(j) {
    var st = document.getElementById("os-up-status");
    var host = document.getElementById("os-up-staged");
    if (!st || !host) return;
    st.innerHTML = j.count
      ? '暂存区 <b class="cyan">' + j.count + "</b> 个文件，共 <b class=\"cyan\">" + App.bytes(j.totalBytes) + "</b>"
      : "暂存区为空";
    host.innerHTML = j.count ? App.table([
      { label: "#", cls: "num", fmt: function (f, i) { return String(i + 1); } },
      { label: "文件名", fmt: function (f) { return '<span class="mono">' + App.esc(f.name) + "</span>"; } },
      { label: "大小", cls: "num", fmt: function (f) { return App.bytes(f.bytes); } },
      { label: "SHA-256（截断）", fmt: function (f) { return '<span class="mono muted">' + App.esc(f.sha256) + "…</span>"; } }
    ], j.files) : "";
  }

  function refreshStaged() {
    return App.api.get("/api/demo/staged").then(renderStaged).catch(function () {});
  }

  function uploadFiles(fileList) {
    var files = Array.prototype.slice.call(fileList || []);
    if (!files.length) return;
    var st = document.getElementById("os-up-status");
    var i = 0;
    (function next() {
      if (i >= files.length) {
        refreshStaged();
        App.toast("已上传 " + files.length + " 个文件到暂存区", "ok");
        return;
      }
      var f = files[i++];
      if (st) st.textContent = "上传中（" + i + "/" + files.length + "）：" + f.name + "…";
      fetch("/api/demo/upload?filename=" + encodeURIComponent(f.name), { method: "POST", body: f })
        .then(function (r) { return r.json(); })
        .then(function (j) {
          if (j.error) throw new Error(j.error);
          renderStaged(j);
          next();
        })
        .catch(function (e) {
          if (st) st.textContent = "上传失败：" + e.message;
          App.toast("上传失败：" + e.message, "err", 5000);
        });
    })();
  }

  function showPackResult(r) {
    var host = document.getElementById("os-up-result");
    if (!host) return;
    host.innerHTML =
      '<div class="mt12" style="border-top:1px solid var(--border);padding-top:12px">' +
      '<div class="flex mb12" style="gap:10px;align-items:center"><b class="green">✔ 打包外包成功</b>' +
        '<span class="badge info">' + App.esc(r.name) + " v" + r.ver + '</span>' +
        '<span class="small muted">可前往「篡改与审计取证」页对容器内部文件做字节级篡改实验</span></div>' +
      App.kvHtml([
        ["打包内容", r.fileCount + " 个文件：原始 " + App.bytes(r.rawBytes) + " → 容器 " + App.bytes(r.packedBytes) + "（MEMPACK v1 清单开销 " + (r.packedBytes - r.rawBytes) + " B）"],
        ["块 / 扇区", r.blockKB + " KB × " + r.n + " 块，" + r.s + " 扇区/块"],
        ["标签生成", App.ms(r.tagMs) + "（真实计算）"],
        ["KS 登记", r.registered + " 节点确认"],
        ["存储开销", r.overheadPct.toFixed(3) + "%"],
        ["标签签名", '<span class="mono cyan">' + App.esc(r.tagSig) + "…</span>", "html"]
      ]) +
      '<div class="small muted mb12">容器内文件清单（打包时 SHA-256 基线）：</div>' +
      App.table([
        { label: "#", cls: "num", key: "index", fmt: function (m) { return String(m.index + 1); } },
        { label: "内部文件", fmt: function (m) { return '<span class="mono">' + App.esc(m.name) + "</span>"; } },
        { label: "大小", cls: "num", fmt: function (m) { return App.bytes(m.size); } },
        { label: "SHA-256（截断）", fmt: function (m) { return '<span class="mono muted">' + App.esc(m.sha256) + "…</span>"; } }
      ], r.manifest || []) +
      "</div>";
  }

  function runPackage() {
    if (packing) return;
    var name = (document.getElementById("os-up-name").value || "").trim();
    var blockKB = Number(document.getElementById("os-up-block").value);
    packing = true;
    var btn = document.getElementById("os-up-run");
    btn.disabled = true;
    document.getElementById("os-up-steps").innerHTML = "";
    App.api.post("/api/demo/package", { name: name, blockKB: blockKB }).then(function (r) {
      return App.pollTask(r.taskId, function (t) {
        App.renderSteps(document.getElementById("os-up-steps"), t);
      });
    }).then(function (t) {
      if (t.status === "done" && t.result) {
        showPackResult(t.result);
        App.toast("打包外包成功：" + t.result.name + " v" + t.result.ver + "（" + t.result.fileCount + " 文件 / " + t.result.n + " 块）", "ok");
        refreshFiles();
        App.refreshStats();
      } else {
        App.toast("打包失败：" + (t.error || "未知错误"), "err", 5000);
      }
    }).catch(function (e) {
      App.toast("打包请求失败：" + e.message, "err");
    }).then(function () {
      packing = false;
      btn.disabled = false;
    });
  }

  /* ---------- 模拟外包 ---------- */

  function showResult(r) {
    var lw = 778.9474; // LW-IDPDP 存储开销 ≈779%（每 19B 扇区独立挂标签，与块大小无关）
    var ratio = (lw / Math.max(0.001, r.overheadPct)).toFixed(0);
    var host = document.getElementById("os-result");
    host.innerHTML =
      App.kvHtml([
        ["文件", r.name + "（版本 v" + r.ver + "）"],
        ["大小 / 块", App.bytes(r.sizeKB * 1024) + " ／ " + r.blockKB + " KB × " + r.n + " 块"],
        ["扇区编码", r.n + " 块 × " + r.s + " 扇区/块（每扇区 " + r.sectorBytes + " B，单射入 Z_q）"],
        ["标签生成耗时", App.ms(r.tagMs) + "（真实计算）"],
        ["KS 集群登记", r.registered + " 节点确认（BLS 签名标签，t-of-m）"],
        ["认证器存储", App.bytes(r.storageBytes) + "（每块 128B 压缩 G 元素）"],
        ["存储开销", r.overheadPct.toFixed(3) + "%　vs　LW-IDPDP ≈779%（约省 " + ratio + "×）"]
      ]) +
      '<div class="mt12 small muted">标签 BLS 签名（截断）：<span class="mono cyan">' + App.esc(r.tagSig) + "…</span></div>";
  }

  function run() {
    if (running) return;
    var name = (document.getElementById("os-name").value || "demo-mem.mem").trim();
    var sizeKB = Number(document.getElementById("os-size").value);
    var blockKB = Number(document.getElementById("os-block").value);
    running = true;
    var btn = document.getElementById("os-run");
    btn.disabled = true;
    document.getElementById("os-prog-wrap").style.display = "block";
    document.getElementById("os-steps").innerHTML = "";
    App.api.post("/api/demo/outsource", { name: name, sizeKB: sizeKB, blockKB: blockKB }).then(function (r) {
      return App.pollTask(r.taskId, function (t) {
        App.renderSteps(document.getElementById("os-steps"), t);
        var pw = document.getElementById("os-prog");
        if (pw) pw.style.width = Math.round((t.progress || 0) * 100) + "%";
        var pt = document.getElementById("os-prog-txt");
        if (pt) pt.textContent = t.status === "running" ? (t.step || "运行中…") : t.status === "done" ? "完成" : "";
      });
    }).then(function (t) {
      if (t.status === "done" && t.result) {
        showResult(t.result);
        App.toast("外包成功：" + t.result.name + " v" + t.result.ver + "（" + t.result.n + " 块，标签 " + App.ms(t.result.tagMs) + "）", "ok");
        refreshFiles();
        App.refreshStats();
      } else {
        App.toast("外包失败：" + (t.error || "未知错误"), "err", 5000);
      }
    }).catch(function (e) {
      App.toast("外包请求失败：" + e.message, "err");
    }).then(function () {
      running = false;
      btn.disabled = false;
    });
  }

  App.register("outsource", {
    title: "数据外包管理",
    sub: "上传真实文件打包 / 模拟生成 → MemAuth：单射编码 → 认证器 T_j → BLS 标签 → t-of-m 集群登记（真实运行）",
    render: function (el) {
      el.innerHTML = HTML;
      App.bindRange(document.getElementById("os-size"), function (v) {
        document.getElementById("os-size-v").textContent = v >= 1024 ? (v / 1024) + " MB" : v + " KB";
      });
      document.getElementById("os-run").addEventListener("click", run);
      document.getElementById("os-reset").addEventListener("click", function () {
        document.getElementById("os-name").value = "demo-mem.mem";
        var s = document.getElementById("os-size"); s.value = 256; s.dispatchEvent(new Event("input"));
        document.getElementById("os-block").value = "4";
      });
      var pick = document.getElementById("os-up-pick");
      pick.addEventListener("change", function () { uploadFiles(pick.files); pick.value = ""; });
      document.getElementById("os-up-clear").addEventListener("click", function () {
        App.api.post("/api/demo/upload-clear", {}).then(renderStaged).catch(function () {});
      });
      document.getElementById("os-up-run").addEventListener("click", runPackage);
      refreshStaged();
      refreshFiles();
    }
  });
})();
