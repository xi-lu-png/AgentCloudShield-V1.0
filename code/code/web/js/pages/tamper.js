/* ============================================================
   页面 4：篡改与审计取证
   修改外包文件的记忆内容 → 保存到云端 → 真实审计 → 取证定位篡改块
   两种保存模式：隐蔽篡改（不重新打标，审计必拒）/ 合规更新（重新打标 ver+1，审计通过）
   ============================================================ */
(function () {
  "use strict";

  var cur = null;        // 当前加载的文件内容 {name, ver, n, s, sizeBytes, content, tamperBlocks, tagSig, lastMode...}
  var busy = false;      // 任务互斥
  var ENC = new TextEncoder();

  function byteLen(s) { return ENC.encode(s).length; }
  function ed() { return document.getElementById("tp-editor"); }

  var HTML =
    '<div class="grid side-l" style="margin-bottom:15px">' +
      /* ① 编辑器 */
      '<div class="card">' +
        '<div class="card-h"><h3><span class="accent">▍</span>① 记忆内容编辑</h3>' +
          '<span class="sub" id="tp-meta-sub">未加载文件</span></div>' +
        '<div class="card-b">' +
          '<div class="flex mb12" style="gap:10px">' +
            '<div class="field" style="min-width:230px"><label>目标文件</label><select id="tp-file"></select></div>' +
            '<button class="btn ghost sm" id="tp-reload" style="margin-top:18px">↺ 重新载入</button>' +
          "</div>" +
          '<div id="tp-text-ui">' +
          '<div class="small muted mb8">外包的记忆文件为 UTF-8 文本（每行一条记忆记录）。可直接编辑，或使用快捷篡改按钮：</div>' +
          '<div class="flex wrap mb8" style="gap:8px">' +
            '<button class="btn ghost sm" id="tp-q1">✏️ 改写一条记忆（等长）</button>' +
            '<button class="btn ghost sm" id="tp-q2">🧹 清空一条记忆（等长）</button>' +
            '<button class="btn ghost sm" id="tp-q3">🗑 删除一条记忆（字节移位）</button>' +
          "</div>" +
          '<textarea id="tp-editor" class="mem-editor" spellcheck="false" placeholder="选择文件后自动载入记忆内容…"></textarea>' +
          '<div class="flex mt8" style="justify-content:space-between">' +
            '<span class="small" id="tp-bytes">— / — 字节</span>' +
            '<span class="small muted">保存上限 = 原文件大小（块结构 n×s 不可变，不足自动补空格）</span>' +
          "</div>" +
          "</div>" +
          '<div id="tp-pack-ui" style="display:none">' +
            '<div class="small muted mb8">该文件为 <b class="purple">📦 MEMPACK 打包归档</b>（上传文件封装的二进制容器，不可直接文本编辑）。' +
              "篡改实验对<b>容器内部文件</b>做等长字节级改写：</div>" +
            '<div id="tp-pack-manifest" class="mb12"></div>' +
            '<div class="flex wrap" style="gap:10px;align-items:flex-end">' +
              '<div class="field" style="min-width:230px"><label>目标内部文件</label><select id="tp-bin-file"></select></div>' +
              '<div class="field" style="min-width:140px"><label>改写字节数（等长翻转）</label><input type="number" id="tp-bin-bytes" value="16" min="1" max="4096"></div>' +
            "</div>" +
          "</div>" +
          '<div class="mt12"><div class="small muted mb8">保存模式：</div>' +
            '<div class="mode-pick" id="tp-modes">' +
              '<label class="sel" data-mode="tamper"><input type="radio" name="tp-mode" value="tamper" checked>' +
                '<span><b id="tp-m1-t">🕳 隐蔽篡改（不重新打标）</b><br><span id="tp-m1-d">模拟云端恶意改写/未同步更新：数据变了而认证器仍绑定旧数据 → 审计应<b style="color:var(--red)">拒绝</b></span></span></label>' +
              '<label data-mode="retag"><input type="radio" name="tp-mode" value="retag">' +
                '<span><b id="tp-m2-t">📝 合规更新（重新打标 ver+1）</b><br><span id="tp-m2-d">所有者合法修改：重算全部认证器并以递增版本登记 → 审计应<b style="color:var(--green)">通过</b></span></span></label>' +
            "</div></div>" +
          '<div class="flex mt12"><button class="btn solid" id="tp-save">💾 保存到云端</button>' +
            '<span class="small muted" id="tp-save-hint" style="margin-left:12px;align-self:center"></span></div>' +
        "</div>" +
      "</div>" +
      /* ② 云端状态 */
      '<div class="card">' +
        '<div class="card-h"><h3><span class="accent">▍</span>② 云端保存状态</h3></div>' +
        '<div class="card-b">' +
          '<div id="tp-cloud"><div class="empty-tip small">尚未加载文件</div></div>' +
          '<div class="steps mt12" id="tp-save-steps"></div>' +
          '<div id="tp-save-result"></div>' +
        "</div>" +
      "</div>" +
    "</div>" +
    /* ③ 审计全过程 */
    '<div class="card" style="margin-bottom:15px">' +
      '<div class="card-h"><h3><span class="accent">▍</span>③ 完整性审计（挑战 → 证明 → 验证 → 取证诊断）</h3>' +
        '<span class="sub">五步真实运行，含块级基线诊断</span></div>' +
      '<div class="card-b">' +
        '<div class="flex wrap mb12" style="gap:14px;align-items:flex-end">' +
          '<div class="field" style="min-width:280px"><label>挑战块数 c：<span class="val" id="tp-c-v">—</span></label>' +
            '<input type="range" id="tp-c" min="1" max="64" value="64"></div>' +
          '<label class="switch"><input type="checkbox" id="tp-masked" checked><span class="slider"></span>' +
            '<span class="small">随机掩码（对 TPA 隐私保护）</span></label>' +
          '<button class="btn solid" id="tp-audit" style="margin-left:auto">🔍 发起审计</button>' +
        "</div>" +
        '<div class="grid side-l">' +
          '<div><div class="steps" id="tp-audit-steps"><div class="empty-tip small">保存修改后点击「发起审计」，观看完整审计过程</div></div></div>' +
          '<div id="tp-report"></div>' +
        "</div>" +
      "</div>" +
    "</div>" +
    /* ④ 原理 */
    '<div class="grid c2">' +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>为什么篡改必被检出（定理 2）</h3></div>' +
        '<div class="card-b small muted" style="line-height:1.9">' +
        "认证器 T_j = (H3(ID,A,name,ver,j)·u^{m_j})^b 与块内每个 19 字节扇区经<b class='cyan'>单射编码</b>后一一绑定。" +
        "云端改写数据后无法重算 T_j（不持有私钥 b），只能用旧认证器应答。被挑战块的扇区值 m_j 已进入同态聚合 μ_k，" +
        "配对等式 e(T,g) = e(C_H,Z)·Π Y_k^{μ_k} 立即失衡 → TPA 拒绝，且由<b class='purple'>块级基线诊断</b>精确定位被改写的块号与摘要差异。" +
        "</div></div>" +
      '<div class="card"><div class="card-h"><h3><span class="accent">▍</span>为什么合规更新能通过（版本化防线）</h3></div>' +
        '<div class="card-b small muted" style="line-height:1.9">' +
        "所有者的合法修改走 <b class='cyan'>MemAuth 重新打标</b>：对修改后的数据重算全部认证器，BLS 重新签名文件标签，" +
        "并以<b class='purple'>严格递增的版本号</b>在 t-of-m 个 KS 节点登记。审计按 KS 返回的最新标签验证 → 数据与认证器一致，通过。" +
        "旧版本标签无法重新登记（版本必须递增），因此云端也不能拿旧数据+旧标签<b class='orange'>回滚</b>伪装。" +
        "</div></div>" +
    "</div>";

  /* ---------- 文件与内容 ---------- */

  function loadFiles() {
    App.api.get("/api/files").then(function (r) {
      var sel = document.getElementById("tp-file");
      var list = r.files || [];
      if (!list.length) {
        sel.innerHTML = '<option value="">（无托管文件）</option>';
        document.getElementById("tp-meta-sub").innerHTML =
          '<a href="#/outsource" style="color:var(--cyan)">前往「数据外包管理」先外包一个文件 →</a>';
        return;
      }
      var keep = cur ? cur.name : null;
      sel.innerHTML = list.map(function (f) {
        return '<option value="' + App.esc(f.name) + '">' + (f.kind === "packed" ? "📦 " : "") + App.esc(f.name) + "（v" + f.ver + "，" + f.sizeKB + "KB）" +
          (f.tamperBlocks > 0 ? " ⚠ 存在未打标修改" : "") + "</option>";
      }).join("");
      var target = keep && list.some(function (f) { return f.name === keep; }) ? keep : list[0].name;
      sel.value = target;
      loadContent(target);
    }).catch(function (e) {
      App.toast("文件列表加载失败：" + e.message, "err");
    });
  }

  function loadContent(name) {
    if (!name) return;
    App.api.get("/api/demo/content?name=" + encodeURIComponent(name)).then(function (c) {
      cur = c;
      if (c.packed) {
        document.getElementById("tp-text-ui").style.display = "none";
        document.getElementById("tp-pack-ui").style.display = "block";
        renderPackUI(c);
      } else {
        document.getElementById("tp-text-ui").style.display = "block";
        document.getElementById("tp-pack-ui").style.display = "none";
        ed().value = c.content;
      }
      applyModeLabels();
      renderCloud();
      updateBytes();
      var cs = document.getElementById("tp-c");
      cs.max = String(c.n);
      cs.value = String(c.n);
      cs.dispatchEvent(new Event("input"));
      document.getElementById("tp-report").innerHTML = "";
      document.getElementById("tp-save-result").innerHTML = "";
      document.getElementById("tp-save-steps").innerHTML = "";
    }).catch(function (e) {
      App.toast("内容加载失败：" + e.message, "err");
    });
  }

  /* 打包归档：清单表 + 内部文件选择 */
  function renderPackUI(c) {
    var ms = c.manifest || [];
    document.getElementById("tp-pack-manifest").innerHTML = App.table([
      { label: "#", cls: "num", fmt: function (m) { return String(m.index + 1); } },
      { label: "内部文件", fmt: function (m) { return '<span class="mono">' + App.esc(m.name) + "</span>"; } },
      { label: "大小", cls: "num", fmt: function (m) { return App.bytes(m.size); } },
      { label: "SHA-256（打包基线）", fmt: function (m) { return '<span class="mono muted">' + App.esc(m.sha256) + "…</span>"; } }
    ], ms, "（清单为空）");
    var sel = document.getElementById("tp-bin-file");
    sel.innerHTML = ms.map(function (m) {
      return '<option value="' + m.index + '">' + App.esc(m.name) + "（" + App.bytes(m.size) + "）</option>";
    }).join("");
  }

  /* 按文件类型切换保存模式文案 */
  function applyModeLabels() {
    var p = !!(cur && cur.packed);
    document.getElementById("tp-m1-t").textContent = p ? "⚡ 容器字节级篡改（不重新打标）" : "🕳 隐蔽篡改（不重新打标）";
    document.getElementById("tp-m1-d").innerHTML = p
      ? "对容器内部文件做等长按位改写：数据变了而认证器仍绑定旧数据 → 审计应<b style='color:var(--red)'>拒绝</b>"
      : "模拟云端恶意改写/未同步更新：数据变了而认证器仍绑定旧数据 → 审计应<b style='color:var(--red)'>拒绝</b>";
    document.getElementById("tp-m2-t").textContent = p ? "📝 合规更新（对当前数据重新打标 ver+1）" : "📝 合规更新（重新打标 ver+1）";
    document.getElementById("tp-m2-d").innerHTML = p
      ? "承认当前容器数据为新版本：重算全部认证器并递增登记 → 审计应<b style='color:var(--green)'>通过</b>（旧版本不可回滚）"
      : "所有者合法修改：重算全部认证器并以递增版本登记 → 审计应<b style='color:var(--green)'>通过</b>";
  }

  function renderCloud() {
    document.getElementById("tp-meta-sub").textContent = cur.name + " · v" + cur.ver + " · " + cur.n + " 块 × " + cur.s + " 扇区" +
      (cur.packed ? " · 📦 打包归档" : "");
    var tamperBadge = cur.tamperBlocks > 0
      ? '<span class="badge bad">⚠ ' + cur.tamperBlocks + " 块偏离基线（未重新打标）</span>"
      : '<span class="badge ok">与打标基线一致</span>';
    var modeTxt = cur.lastMode === "tamper" ? "隐蔽篡改" : cur.lastMode === "bintamper" ? "容器篡改" : cur.lastMode === "retag" ? "合规更新" : "—";
    document.getElementById("tp-cloud").innerHTML = App.kvHtml([
      ["文件 / 版本", cur.name + " · v" + cur.ver],
      ["类型", cur.packed ? "📦 MEMPACK 打包归档（" + (cur.manifest || []).length + " 个内部文件）" : "📝 模拟记忆文本（UTF-8）", "html"],
      ["大小 / 块结构", App.bytes(cur.sizeBytes) + " · " + cur.n + " 块（" + cur.blockKB + "KB/块）× " + cur.s + " 扇区"],
      ["完整性状态", tamperBadge, "html"],
      ["最近修改", cur.modifiedMs ? App.clock(cur.modifiedMs) + "（" + modeTxt + "）" : "从未修改"],
      ["标签签名", '<span class="mono">' + App.esc(cur.tagSig || "—") + "</span>", "html"]
    ]);
  }

  function updateBytes() {
    if (!cur) return;
    var el = document.getElementById("tp-bytes");
    var save = document.getElementById("tp-save");
    var hint = document.getElementById("tp-save-hint");
    if (cur.packed) { // 打包归档：无文本编辑，按容器大小展示
      el.className = "small byte-ok";
      el.textContent = "打包归档 · 容器 " + cur.sizeBytes.toLocaleString() + " 字节";
      save.disabled = busy;
      hint.textContent = "";
      return;
    }
    var b = byteLen(ed().value);
    var over = b > cur.sizeBytes;
    el.className = "small " + (over ? "byte-bad" : "byte-ok");
    el.textContent = "当前 " + b.toLocaleString() + " / 上限 " + cur.sizeBytes.toLocaleString() + " 字节" +
      (over ? "（超出 " + (b - cur.sizeBytes).toLocaleString() + " 字节，请删减）" : b < cur.sizeBytes ? "（保存时自动补 " + (cur.sizeBytes - b).toLocaleString() + " 空格）" : "");
    save.disabled = over || busy;
    hint.textContent = over ? "内容超长，无法保存" : "";
  }

  /* ---------- 快捷篡改 ---------- */

  function candidateLines(lines) {
    var out = [];
    for (var i = 0; i < lines.length; i++) if (/^\[/.test(lines[i]) && lines[i].indexOf(" | ") > 0) out.push(i);
    return out;
  }

  function sameBytes(orig) {
    var target = byteLen(orig);
    var s = "【已被恶意篡改】";
    while (byteLen(s + "篡改") <= target) s += "篡改";
    while (byteLen(s) < target) s += " ";
    return s;
  }

  function quickRewrite() {
    if (!cur) return;
    var lines = ed().value.split("\n");
    var cands = candidateLines(lines);
    if (!cands.length) { App.toast("未找到可改写的记忆行", "warn"); return; }
    var li = cands[Math.floor(Math.random() * cands.length)];
    var pos = lines[li].indexOf(" | ");
    lines[li] = lines[li].slice(0, pos + 3) + sameBytes(lines[li].slice(pos + 3));
    ed().value = lines.join("\n");
    updateBytes();
    App.toast("已等长改写第 " + (li + 1) + " 行（仅影响 1 个数据块）", "info");
  }

  function quickWipe() {
    if (!cur) return;
    var lines = ed().value.split("\n");
    var cands = candidateLines(lines);
    if (!cands.length) { App.toast("未找到可清空的记忆行", "warn"); return; }
    var li = cands[Math.floor(Math.random() * cands.length)];
    lines[li] = " ".repeat(byteLen(lines[li]));
    ed().value = lines.join("\n");
    updateBytes();
    App.toast("已等长清空第 " + (li + 1) + " 行（模拟云端删除单条记忆）", "info");
  }

  function quickDelete() {
    if (!cur) return;
    var lines = ed().value.split("\n");
    var cands = candidateLines(lines);
    if (!cands.length) { App.toast("未找到可删除的记忆行", "warn"); return; }
    var li = cands[Math.floor(Math.random() * cands.length)];
    lines.splice(li, 1);
    ed().value = lines.join("\n");
    updateBytes();
    App.toast("已删除第 " + (li + 1) + " 行——后续全部字节移位，预计大量块将偏离基线", "warn", 4200);
  }

  /* ---------- 保存 ---------- */

  function currentMode() {
    var r = document.querySelector('input[name="tp-mode"]:checked');
    return r ? r.value : "tamper";
  }

  function save() {
    if (busy || !cur) return;
    var mode = currentMode();
    var body;
    if (cur.packed) { // 打包归档：容器字节级篡改 / 对当前数据重打标
      body = mode === "tamper"
        ? { name: cur.name, mode: "bintamper",
            fileIndex: Number(document.getElementById("tp-bin-file").value) || 0,
            byteCount: Number(document.getElementById("tp-bin-bytes").value) || 16 }
        : { name: cur.name, mode: "retag" };
    } else { // 文本文件
      var content = ed().value;
      if (byteLen(content) > cur.sizeBytes) { App.toast("内容超出原文件大小，请删减", "err"); return; }
      body = { name: cur.name, content: content, mode: mode };
    }
    busy = true;
    document.getElementById("tp-save").disabled = true;
    document.getElementById("tp-save-steps").innerHTML = "";
    document.getElementById("tp-save-result").innerHTML = "";
    App.api.post("/api/demo/modify", body).then(function (r) {
      return App.pollTask(r.taskId, function (t) {
        App.renderSteps(document.getElementById("tp-save-steps"), t);
      });
    }).then(function (t) {
      if (t.status === "done" && t.result) {
        var m = t.result;
        cur.ver = m.ver;
        cur.tamperBlocks = m.tamperBlocks;
        cur.tagSig = m.tagSig;
        cur.lastMode = m.mode;
        cur.modifiedMs = Date.now();
        renderCloud();
        loadFilesSilent();
        var rows = (m.blockList || []).map(function (b) {
          return { block: b.block, before: b.before, after: b.after };
        });
        var modeName = m.retag ? "合规更新 v" + m.ver
          : m.mode === "bintamper" ? "容器字节级篡改（未重新打标）" : "隐蔽篡改（未重新打标）";
        document.getElementById("tp-save-result").innerHTML =
          App.verdict(true, "已保存 · " + modeName, "",
            (m.target ? m.target + " · " : "") + "差异块 " + m.changedBlocks + "/" + cur.n + " · 差异字节 " + (m.changedBytes || 0).toLocaleString() + " · " + m.note) +
          (rows.length ? App.table([
            { label: "块号", cls: "num", key: "block" },
            { label: "基线摘要", fmt: function (x) { return '<span class="mono">' + App.esc(x.before) + "</span>"; } },
            { label: "修改后摘要", fmt: function (x) { return '<span class="mono">' + App.esc(x.after) + "</span>"; } }
          ], rows) : '<div class="small muted mt8">内容与基线一致（无实际修改）</div>');
        App.toast(m.retag ? "合规更新完成：v" + m.ver + " 已登记，去发起审计验证吧" :
          "篡改已写入云端（认证器未更新）——立即发起审计看它如何被识破", m.retag ? "ok" : "warn", 4600);
      } else {
        App.toast("保存失败：" + (t.error || "未知错误"), "err", 5000);
      }
    }).catch(function (e) {
      App.toast("保存请求失败：" + e.message, "err", 5000);
    }).then(function () {
      busy = false;
      updateBytes();
    });
  }

  function loadFilesSilent() {
    App.api.get("/api/files").then(function (r) {
      var sel = document.getElementById("tp-file");
      var list = r.files || [];
      sel.innerHTML = list.map(function (f) {
        return '<option value="' + App.esc(f.name) + '">' + (f.kind === "packed" ? "📦 " : "") + App.esc(f.name) + "（v" + f.ver + "，" + f.sizeKB + "KB）" +
          (f.tamperBlocks > 0 ? " ⚠ 存在未打标修改" : "") + "</option>";
      }).join("");
      if (cur) sel.value = cur.name;
    }).catch(function () { /* 忽略 */ });
  }

  /* ---------- 审计 ---------- */

  function runAudit() {
    if (busy || !cur) return;
    busy = true;
    var btn = document.getElementById("tp-audit");
    btn.disabled = true;
    var c = Number(document.getElementById("tp-c").value);
    var masked = document.getElementById("tp-masked").checked;
    document.getElementById("tp-audit-steps").innerHTML = "";
    document.getElementById("tp-report").innerHTML = '<div class="empty-tip small">审计执行中…</div>';
    App.api.post("/api/demo/audit", { name: cur.name, c: c, masked: masked }).then(function (r) {
      return App.pollTask(r.taskId, function (t) {
        App.renderSteps(document.getElementById("tp-audit-steps"), t);
      });
    }).then(function (t) {
      if (t.status === "done" && t.result) showReport(t.result);
      else document.getElementById("tp-report").innerHTML = App.verdict(false, "", "审计失败", t.error || "");
    }).catch(function (e) {
      document.getElementById("tp-report").innerHTML = App.verdict(false, "", "审计请求失败", e.message);
    }).then(function () {
      busy = false;
      btn.disabled = false;
      App.refreshStats();
    });
  }

  function showReport(r) {
    var dg = r.diagnosis || {};
    var v, explain;
    if (!r.pass) {
      v = App.verdict(false, "", "验证拒绝 · 检出数据篡改",
        "挑战命中 " + (dg.mismatchChallengedCount || 0) + " 个被篡改块 · 配对等式不成立 · 证明 " + r.proofBytes + "B");
      explain = "<b>取证结论（定理 2 · 审计可靠性）</b>：云端数据已被改写而认证器仍绑定旧数据，同态聚合值 μ_k 与旧 T_j 无法满足配对等式 " +
        "e(T,g)=e(C_H,Z)·Π Y_k^{μ_k}，TPA 必然拒绝。云不持有私钥 b，无法为新数据重算认证器——这正是「数据防线」的作用。" +
        "下方诊断表精确给出了被篡改块号与摘要差异，可直接作为取证证据。";
    } else if ((dg.mismatchTotal || 0) > 0) {
      v = App.verdict(true, "验证通过（本次挑战未命中篡改块）", "",
        "c=" + r.c + "/" + r.n + " 随机抽样恰好避开了 " + dg.mismatchTotal + " 个被篡改块 · 基线诊断仍然报出异常");
      explain = "<b>采样密度的价值（推论 1）</b>：随机挑战未抽中被改写的块时，本次密码学验证会通过——篡改者赌的就是抽样运气。" +
        "但块级基线诊断独立发现了 <b>" + dg.mismatchTotal + " 块偏离</b>。把 c 拉大即可让漏检概率骤降：审计口径下 1% 数据被损毁、c=460 时检出率 >99%。" +
        "试试将 c 调到最大值再审计一次，观察结论翻转为「拒绝」。";
    } else {
      v = App.verdict(true, "验证通过 · 数据完整", "",
        "c=" + r.c + "/" + r.n + " · 全文件 " + r.n + " 块与基线一致（0 块偏离） · 证明 " + r.proofBytes + "B");
      explain = cur && cur.lastMode === "retag"
        ? "<b>合规更新为什么能通过（元数据防线）</b>：重新打标对修改后的数据生成了新认证器，并以严格递增版本 v" + cur.ver +
          " 在 KS 集群登记。审计按最新签名标签验证 → 数据与认证器一致。同时旧版本无法回滚重放：登记规则要求版本号严格递增。"
        : "<b>正确性基线</b>：当前内容与打标基线完全一致，诚实证明被正确接受（对应攻击实验室的 honest 基线实验）。";
    }
    var detailRows = (dg.detail || []).map(function (d) {
      return { block: d.block, expected: d.expected, actual: d.actual };
    });
    var html = v +
      '<dl class="kv mt8">' +
        '<dt>基线诊断</dt><dd class="txt">' + (dg.mismatchTotal || 0) + " / " + (dg.n || r.n) + " 块偏离基线" +
          "，其中被挑战命中 <b class='" + ((dg.mismatchChallengedCount || 0) > 0 ? "red" : "green") + "'>" + (dg.mismatchChallengedCount || 0) + "</b> 块</dd>" +
        '<dt>挑战/掩码</dt><dd class="txt">c=' + r.c + " · " + (r.masked ? "掩码开启（TPA 零知识）" : "无掩码对照") + "</dd>" +
        '<dt>通信量</dt><dd class="txt">挑战 ' + App.bytes(r.challengeBytes) + " + 证明 " + r.proofBytes + " B" +
          "（全量下载需 " + App.bytes(r.fileBytes) + "，节省 " + r.savedPct.toFixed(2) + "%）</dd>" +
      "</dl>" +
      (detailRows.length ? '<div class="small cyan mt8">被篡改块取证明细（块级 SHA-256 对照）：</div>' +
        App.table([
          { label: "块号", cls: "num", key: "block" },
          { label: "基线摘要（打标时）", fmt: function (x) { return '<span class="mono">' + App.esc(x.expected) + "</span>"; } },
          { label: "实际摘要（审计时）", fmt: function (x) { return '<span class="mono">' + App.esc(x.actual) + "</span>"; } }
        ], detailRows) : "") +
      '<div class="diag-note">' + explain + "</div>";
    document.getElementById("tp-report").innerHTML = html;
    /* 六步耗时分布 */
    if (window.DSCharts && r.timings && r.timings.length) {
      var maxMs = Math.max.apply(null, r.timings.map(function (x) { return x.ms; })) || 1;
      var host = document.getElementById("tp-audit-steps");
      var box = document.createElement("div");
      box.className = "chart-box short mt12";
      box.innerHTML = "<canvas></canvas>";
      host.appendChild(box);
      DSCharts.hbars(box.querySelector("canvas"), {
        barHeight: 20,
        items: r.timings.map(function (x, i) {
          return { label: x.name, value: x.ms / maxMs, text: App.ms(x.ms), color: DSCharts.PALETTE[i % 2 ? "cyan" : "purple"] };
        })
      });
    }
  }

  /* ---------- 页面注册（挂载到前端路由并绑定控件事件） ---------- */

  App.register("tamper", {
    title: "篡改与审计取证",
    sub: "修改外包记忆内容 / 打包容器字节 → 保存云端 → 真实审计 → 块级取证定位 · 隐蔽篡改必拒 / 合规更新必过",
    render: function (el) {
      el.innerHTML = HTML;
      var sel = document.getElementById("tp-file");
      sel.addEventListener("change", function () { loadContent(sel.value); });
      document.getElementById("tp-reload").addEventListener("click", function () { if (cur) loadContent(cur.name); });
      ed().addEventListener("input", updateBytes);
      document.getElementById("tp-q1").addEventListener("click", quickRewrite);
      document.getElementById("tp-q2").addEventListener("click", quickWipe);
      document.getElementById("tp-q3").addEventListener("click", quickDelete);
      document.querySelectorAll("#tp-modes label").forEach(function (lb) {
        lb.addEventListener("click", function () {
          document.querySelectorAll("#tp-modes label").forEach(function (x) { x.classList.remove("sel"); });
          lb.classList.add("sel");
          lb.querySelector("input").checked = true;
        });
      });
      document.getElementById("tp-save").addEventListener("click", save);
      App.bindRange(document.getElementById("tp-c"), function (v) {
        var n = cur ? cur.n : 0;
        document.getElementById("tp-c-v").textContent = v + (n ? " / n=" + n + (Number(v) === n ? "（全块挑战，必命中）" : "") : "");
      });
      document.getElementById("tp-audit").addEventListener("click", runAudit);
      loadFiles();
    }
  });
})();
