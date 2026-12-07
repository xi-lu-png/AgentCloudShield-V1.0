/**
 * ============================================================================
 *  charts.js —— 《智能体云盾防护系统 V1.0》自研 Canvas 图表组件库
 *  零依赖：纯原生 JavaScript + Canvas 2D，不引入第三方库、不发起任何网络请求
 *  引入方式（普通 script，非 ES module）：<script src="js/charts.js"></script>
 *  引入后全局挂载 window.DSCharts，公开契约（所有绘图函数第一参数为 <canvas>）：
 *    DSCharts.line(canvas, cfg)   折线/面积图：±误差棒、对数轴、虚线、渐进动画
 *    DSCharts.bars(canvas, cfg)   分组柱状图：横向/纵向、对数轴、数值标签
 *    DSCharts.donut(canvas, cfg)  环形占比图：中心文字、扇区外扩、扫描动画
 *    DSCharts.hbars(canvas, cfg)  水平条排行榜：攻击拦截率等 0..1 指标
 *    DSCharts.fmt(v[, dec])       智能数字格式化（T/G/M、千分位、合适小数位）
 *    DSCharts.PALETTE             深色主题调色板   DSCharts.destroy(canvas) 手动销毁
 *  通用行为约定：
 *    1) 内部按 devicePixelRatio 放大后备缓冲区（canvas.width = cssW * dpr），
 *       绘制前 setTransform(dpr,0,0,dpr,0,0)，业务绘制统一使用 CSS 像素坐标；
 *    2) ResizeObserver 监听画布与容器尺寸变化并自动重绘；最近一次配置保存在
 *       canvas.__dschartsCfg，清理函数保存在 canvas.__dscharts，重复调用先清理；
 *    3) 默认深色主题：网格 rgba(138,160,184,0.12)、轴线 rgba(138,160,184,0.35)、
 *       次要文字 #8aa0b8、标题/图例文字 #e6f1ff；
 *    4) hover 交互：tooltip 为库创建的 HTML div，追加到 canvas.parentElement
 *       （position 为 static 时自动改为 relative），移出画布立即隐藏；
 *    5) 空数据 / NaN / 非法配置优雅降级为“暂无数据”占位图，绝不抛异常；
 *    6) 入场动画统一 500ms easeOutCubic。
 *  @version 1.0    @license 内部自研，随软件著作权一并登记
 * ============================================================================
 */
(function (global) {
  'use strict';

  /* ══════════ 第 1 区：调色板与全局常量 ══════════ */

  /** 深色主题调色板（对外暴露为 DSCharts.PALETTE） */
  var PALETTE = {
    cyan: '#00d4ff', blue: '#2a78d6', green: '#1baf7a', orange: '#eb6834',
    purple: '#8b5cf6', red: '#e5484d', text: '#e6f1ff', muted: '#8aa0b8',
    grid: 'rgba(138,160,184,0.12)', axis: 'rgba(138,160,184,0.35)'
  };
  var SERIES_COLORS = [PALETTE.cyan, PALETTE.green, PALETTE.orange, PALETTE.purple, PALETTE.blue, PALETTE.red]; // 默认取色顺序
  var FONT_FAMILY = '"Segoe UI","Microsoft YaHei","PingFang SC",sans-serif';  // 统一字体族（含中文回退）
  var BG_DARK = '#0b1220';   // 画布底色，用于数据点内圈等“挖空”描边
  var ANIM_MS = 500;         // 入场动画时长（毫秒）

  /* ══════════ 第 2 区：通用工具函数（数值判断 / 格式化 / 刻度 / 路径 / 文本） ══════════ */

  /** 是否为可用数值（排除 NaN、Infinity 与非 number） */
  function isNum(v) { return typeof v === 'number' && isFinite(v); }
  /** 取数值，非法时回退默认值 */
  function num(v, d) { return isNum(v) ? v : (d === undefined ? 0 : d); }
  /** 区间夹取 */
  function clamp(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }
  /** easeOutCubic 缓动：起步快、收尾缓，适配数据“展开”观感 */
  function easeOutCubic(t) { return 1 - Math.pow(1 - t, 3); }
  /** 去掉小数尾部多余的 0："1.50" → "1.5" */
  function trimZero(s) { s = String(s); return s.indexOf('.') < 0 ? s : (s.replace(/\.?0+$/, '') || '0'); }
  /** 千分位分隔：1234567.891 → "1,234,567.89" */
  function thousands(v, dec) {
    var parts = Math.abs(v).toFixed(dec || 0).split('.');
    parts[0] = parts[0].replace(/\B(?=(\d{3})+(?!\d))/g, ',');
    return parts.join('.');
  }
  /**
   * 智能数字格式化（对外暴露为 DSCharts.fmt）：
   * >=1e12 → x.xx T；>=1e9 → x.xx G；>=1e6 → x.xx M；>=1000 → 千分位；其余按量级保留小数
   */
  function fmt(v, dec) {
    if (!isNum(v)) return '—';
    var a = Math.abs(v), sign = v < 0 ? '-' : '';
    if (a >= 1e12) return sign + (a / 1e12).toFixed(dec == null ? 2 : dec) + ' T';
    if (a >= 1e9) return sign + (a / 1e9).toFixed(dec == null ? 2 : dec) + ' G';
    if (a >= 1e6) return sign + (a / 1e6).toFixed(dec == null ? 2 : dec) + ' M';
    if (a >= 1000) return sign + thousands(a, dec == null ? (a % 1 ? 1 : 0) : dec);
    if (dec != null) return sign + a.toFixed(dec);
    if (a === 0) return '0';
    if (a >= 100) return sign + a.toFixed(0);
    if (a >= 10) return sign + trimZero(a.toFixed(1));
    if (a >= 1) return sign + trimZero(a.toFixed(2));
    return sign + trimZero(a.toPrecision(2));
  }
  /** 坐标轴刻度专用紧凑格式：1500 → "1.5k"、2000000 → "2M" */
  function tickFmt(v) {
    if (!isNum(v)) return '';
    var a = Math.abs(v);
    if (a >= 1e6) return trimZero((v / 1e6).toFixed(2)) + 'M';
    if (a >= 1e4) return trimZero((v / 1e3).toFixed(1)) + 'k';
    if (a >= 100) return String(Math.round(v));
    if (a >= 1) return trimZero(v.toFixed(1));
    return a === 0 ? '0' : trimZero(v.toPrecision(2));
  }
  /** 百分比格式化：0.9861 → "98.6%" */
  function pctOf(v, dec) { return isNum(v) ? (v * 100).toFixed(dec == null ? 1 : dec) + '%' : '—'; }
  /** 把 #rgb / #rrggbb / rgb() 转为带透明度 rgba()，供渐变填充与 hover 高亮使用 */
  function rgba(color, alpha) {
    if (typeof color !== 'string') return 'rgba(0,212,255,' + alpha + ')';
    var c = color.trim();
    if (c.charAt(0) === '#') {
      var h = c.slice(1), n;
      if (h.length === 3) h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2];
      n = parseInt(h, 16);
      if (isFinite(n)) return 'rgba(' + ((n >> 16) & 255) + ',' + ((n >> 8) & 255) + ',' + (n & 255) + ',' + alpha + ')';
    }
    return c.indexOf('rgb(') === 0 ? 'rgba(' + c.slice(4, -1) + ',' + alpha + ')' : c;
  }
  /**
   * 漂亮刻度算法：步长取 1/2/5×10^k，把 [min,max] 扩展为整齐区间并生成 4–7 个刻度，
   * 保证坐标轴读数始终是人类友好的整数。@returns {{min,max,step,ticks}}
   */
  function niceTicks(min, max, count) {
    if (!isNum(min) || !isNum(max) || max < min) { min = 0; max = 1; }
    count = clamp(count || 5, 2, 9);
    if (max === min) { max = min + (Math.abs(min) || 1); min = Math.min(min, 0); }
    var raw = (max - min) / count;
    var mag = Math.pow(10, Math.floor(Math.log(raw) / Math.LN10)), norm = raw / mag;
    var step = (norm <= 1 ? 1 : norm <= 2 ? 2 : norm <= 5 ? 5 : 10) * mag;
    var lo = Math.floor(min / step + 1e-9) * step, hi = Math.ceil(max / step - 1e-9) * step;
    var ticks = [], v, i;
    for (v = lo; v <= hi + step * 1e-6; v += step) ticks.push(Math.abs(v) < step * 1e-9 ? 0 : parseFloat(v.toFixed(12)));
    if (ticks.length > 9) {                                  // 极端窄步长兜底：隔项抽稀
      var keep = [];
      for (i = 0; i < ticks.length; i += 2) keep.push(ticks[i]);
      if (keep[keep.length - 1] !== ticks[ticks.length - 1]) keep.push(ticks[ticks.length - 1]);
      ticks = keep;
    }
    return { min: ticks[0], max: ticks[ticks.length - 1], step: step, ticks: ticks };
  }
  /** 对数轴刻度：跨 1 个数量级用 1/2/5，跨 3 个以内用 1/5，更多只保留整幂 */
  function logTicks(loE, hiE) {
    var ticks = [], e, k, v, lv, span = hiE - loE;
    var subs = span <= 1.2 ? [1, 2, 5] : (span <= 3 ? [1, 5] : [1]);
    for (e = Math.floor(loE); e <= Math.ceil(hiE); e++) {
      for (k = 0; k < subs.length; k++) {
        v = subs[k] * Math.pow(10, e);
        lv = Math.log(v) / Math.LN10;
        if (lv >= loE - 1e-9 && lv <= hiE + 1e-9) ticks.push(v);
      }
    }
    return ticks.length ? ticks : [Math.pow(10, loE), Math.pow(10, hiE)];
  }
  /** 圆角矩形路径（arcTo 手绘，兼容无 ctx.roundRect 的内核） */
  function roundRect(ctx, x, y, w, h, r) {
    r = Math.max(0, Math.min(r, Math.abs(w) / 2, Math.abs(h) / 2));
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.arcTo(x + w, y, x + w, y + h, r);
    ctx.arcTo(x + w, y + h, x, y + h, r);
    ctx.arcTo(x, y + h, x, y, r);
    ctx.arcTo(x, y, x + w, y, r);
    ctx.closePath();
  }
  /** 规范柱体路径：(0,0)→(len,thick)，圆角只在柱头（x=len）一端 */
  function capPath(ctx, len, thick, r) {
    r = Math.max(0, Math.min(r, len / 2, thick / 2));
    ctx.beginPath();
    ctx.moveTo(0, 0);
    ctx.lineTo(len - r, 0);
    ctx.arcTo(len, 0, len, r, r);
    ctx.lineTo(len, thick - r);
    ctx.arcTo(len, thick, len - r, thick, r);
    ctx.lineTo(0, thick);
    ctx.closePath();
  }
  /**
   * 生成一根单端圆角柱的路径（不填充，由调用方 fill/stroke）：以 translate+rotate
   * 复用同一规范形状适配四个生长方向，负值柱只需翻转 headLow。
   * @param {number} rx,ry 外接矩形左上角（rw、rh 恒为正）
   * @param {boolean} horizontal 水平柱；@param {boolean} headLow 圆角柱头位于坐标较小端
   *        （纵向=顶部、横向=左端），否则位于较大端（纵向=底部、横向=右端）
   */
  function barPath(ctx, rx, ry, rw, rh, r, horizontal, headLow) {
    r = Math.max(0, Math.min(r, Math.min(rw, rh) / 2));
    ctx.save();
    if (!horizontal) {
      if (headLow) { ctx.translate(rx, ry + rh); ctx.rotate(-Math.PI / 2); capPath(ctx, rh, rw, r); }
      else { ctx.translate(rx + rw, ry); ctx.rotate(Math.PI / 2); capPath(ctx, rh, rw, r); }
    } else if (!headLow) { ctx.translate(rx, ry); capPath(ctx, rw, rh, r); }
    else { ctx.translate(rx + rw, ry + rh); ctx.rotate(Math.PI); capPath(ctx, rw, rh, r); }
    ctx.restore();
  }
  /** 设置字体简写 */
  function setFont(ctx, size, weight) { ctx.font = (weight ? weight + ' ' : '') + size + 'px ' + FONT_FAMILY; }
  /** 文本超宽时截断并补省略号 */
  function fitText(ctx, text, maxW, size, weight) {
    text = String(text == null ? '' : text);
    setFont(ctx, size, weight);
    if (!maxW || ctx.measureText(text).width <= maxW) return text;
    while (text.length > 1 && ctx.measureText(text + '…').width > maxW) text = text.slice(0, -1);
    return text + '…';
  }
  /** HTML 转义，防止 label 中的尖括号破坏 tooltip 结构 */
  function esc(s) {
    return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;')
      .replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  /** tooltip 标题行 / 数据行（色块 + 名称 + 数值 + 可选附加信息） */
  function tipTitle(t) { return '<div style="font-weight:600;margin-bottom:3px">' + esc(t) + '</div>'; }
  function tipRow(color, name, value, extra) {
    return '<div style="display:flex;gap:6px;align-items:center;margin-top:2px">' +
      '<span style="width:8px;height:8px;border-radius:2px;flex:0 0 auto;background:' + (color || PALETTE.cyan) + '"></span>' +
      '<span style="color:#8aa0b8">' + esc(name) + '</span>' +
      '<span style="margin-left:auto;font-weight:600">' + esc(value) +
      (extra ? ' <span style="color:#8aa0b8;font-weight:400">' + esc(extra) + '</span>' : '') + '</span></div>';
  }
  /** “暂无数据”占位图：虚线框 + 居中提示（空数据 / 非法配置统一出口） */
  function drawEmpty(ctx, W, H, text) {
    ctx.save();
    ctx.setLineDash([5, 5]);
    ctx.strokeStyle = 'rgba(138,160,184,0.28)';
    ctx.lineWidth = 1;
    roundRect(ctx, 6.5, 6.5, Math.max(10, W - 13), Math.max(10, H - 13), 10);
    ctx.stroke();
    ctx.setLineDash([]);
    ctx.fillStyle = PALETTE.muted;
    setFont(ctx, 13);
    ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
    ctx.fillText(text || '暂无数据', W / 2, H / 2);
    ctx.restore();
  }

  /* ══════════ 第 3 区：共享绘制件（网格 / 轴线 / 图例 / 比例尺） ══════════ */

  /**
   * 绘制值轴网格线与刻度文字
   * @param {string} axis 'y'=水平网格+左侧刻度；'x'=垂直网格+底部刻度
   */
  function drawValueAxis(ctx, plot, axis, ticks, toPx, unit) {
    var i, P, label, tw, lastRight = -1e9;
    ctx.save();
    ctx.lineWidth = 1;
    setFont(ctx, 11);
    if (axis === 'y') {
      ctx.textAlign = 'right'; ctx.textBaseline = 'middle';
      for (i = 0; i < ticks.length; i++) {
        P = Math.round(toPx(ticks[i])) + 0.5;                // 半像素对齐，1px 线不发虚
        if (P < plot.t - 1 || P > plot.b + 1) continue;
        ctx.strokeStyle = PALETTE.grid;
        ctx.beginPath(); ctx.moveTo(plot.l, P); ctx.lineTo(plot.r, P); ctx.stroke();
        ctx.fillStyle = PALETTE.muted;
        ctx.fillText(tickFmt(ticks[i]) + (unit || ''), plot.l - 8, P);
      }
    } else {
      ctx.textAlign = 'center'; ctx.textBaseline = 'top';
      for (i = 0; i < ticks.length; i++) {
        P = Math.round(toPx(ticks[i])) + 0.5;
        if (P < plot.l - 1 || P > plot.r + 1) continue;
        ctx.strokeStyle = PALETTE.grid;
        ctx.beginPath(); ctx.moveTo(P, plot.t); ctx.lineTo(P, plot.b); ctx.stroke();
        label = tickFmt(ticks[i]) + (unit || '');
        tw = ctx.measureText(label).width;
        if (P - tw / 2 >= lastRight + 8) {                   // 自动跳过拥挤标签
          ctx.fillStyle = PALETTE.muted;
          ctx.fillText(label, P, plot.b + 8);
          lastRight = P + tw / 2;
        }
      }
    }
    ctx.restore();
  }
  /** 绘制轴线（左侧 + 底部）与轴标题 */
  function drawAxisFrame(ctx, plot, xLabel, yLabel) {
    ctx.save();
    ctx.strokeStyle = PALETTE.axis; ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(plot.l + 0.5, plot.t);
    ctx.lineTo(plot.l + 0.5, plot.b + 0.5);
    ctx.lineTo(plot.r, plot.b + 0.5);
    ctx.stroke();
    ctx.fillStyle = PALETTE.text;
    if (xLabel) {
      setFont(ctx, 12, '600');
      ctx.textAlign = 'center'; ctx.textBaseline = 'bottom';
      ctx.fillText(String(xLabel), plot.l + plot.w / 2, plot.b + 38);
    }
    if (yLabel) {
      setFont(ctx, 12, '600');
      ctx.save();
      ctx.translate(15, plot.t + plot.h / 2);
      ctx.rotate(-Math.PI / 2);
      ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
      ctx.fillText(String(yLabel), 0, 0);
      ctx.restore();
    }
    ctx.restore();
  }
  /** 横向图例（右对齐一行），items=[{name,color,dash}] */
  function drawLegend(ctx, items, right, y, maxW) {
    if (!items || !items.length) return;
    ctx.save();
    setFont(ctx, 12);
    ctx.textBaseline = 'middle'; ctx.textAlign = 'left';
    var i, gap = 16, sample = 16, widths = [], total = 0;
    for (i = 0; i < items.length; i++) {
      widths.push(Math.min(120, ctx.measureText(String(items[i].name)).width));
      total += sample + 6 + widths[i] + (i ? gap : 0);
    }
    var x = Math.max(4, right - Math.min(total, maxW || total));
    for (i = 0; i < items.length; i++) {
      ctx.strokeStyle = items[i].color || PALETTE.cyan;
      ctx.lineWidth = 2;
      ctx.setLineDash(items[i].dash || []);                  // 虚线系列在图例中同样以虚线呈现
      ctx.beginPath(); ctx.moveTo(x, y); ctx.lineTo(x + sample, y); ctx.stroke();
      ctx.setLineDash([]);
      ctx.fillStyle = PALETTE.text;
      ctx.fillText(fitText(ctx, items[i].name, widths[i], 12), x + sample + 6, y + 0.5);
      x += sample + 6 + widths[i] + gap;
    }
    ctx.restore();
  }
  /** 纵向图例（色块 + 名称 + 右对齐数值），返回行矩形供命中测试 */
  function drawLegendRows(ctx, rows, x, y, w, rowH, labelW) {
    var rects = [], i, ry;
    ctx.save();
    setFont(ctx, 12);
    ctx.textBaseline = 'middle';
    for (i = 0; i < rows.length; i++) {
      ry = y + i * rowH;
      ctx.fillStyle = rows[i].color || PALETTE.cyan;
      roundRect(ctx, x, ry + rowH / 2 - 4, 8, 8, 2);
      ctx.fill();
      ctx.textAlign = 'left';
      ctx.fillStyle = rows[i].active ? PALETTE.text : PALETTE.muted;   // hover 项文字提亮
      ctx.fillText(fitText(ctx, rows[i].name, labelW, 12), x + 14, ry + rowH / 2);
      ctx.textAlign = 'right';
      ctx.fillStyle = PALETTE.text;
      ctx.fillText(rows[i].value == null ? '' : String(rows[i].value), x + w, ry + rowH / 2);
      rects.push({ x: x - 4, y: ry, w: w + 8, h: rowH, index: i });
    }
    ctx.restore();
    return rects;
  }
  /** 规范化系列配置：补齐名称/颜色/线宽，过滤空系列 */
  function normSeries(list) {
    var out = [], i, s;
    for (i = 0; i < (list || []).length; i++) {
      s = list[i];
      if (!s || !s.data || !s.data.length) continue;
      out.push({
        name: s.name == null ? '系列' + (out.length + 1) : String(s.name),
        color: s.color || SERIES_COLORS[out.length % SERIES_COLORS.length],
        data: s.data, err: (s.err && s.err.length) ? s.err : null,
        dash: s.dash || null, width: num(s.width, 2)
      });
    }
    return out;
  }
  /**
   * 构建值轴比例尺：线性走 niceTicks（非负数据从 0 起），对数走数量级刻度
   * @param {boolean} horizontal true 时值轴映射到 X 方向（横向柱状图）
   * @returns {{d0:number,d1:number,ticks:Array,log:boolean,map:function}}
   */
  function buildValueScale(vals, plot, useLog, horizontal) {
    var lo, hi, span, t, ticks, i;
    if (useLog) {
      var pos = [];
      for (i = 0; i < vals.length; i++) if (vals[i] > 0) pos.push(vals[i]);
      if (pos.length) {                                      // 全为非正数时自动退回线性轴
        lo = Math.log(Math.min.apply(null, pos)) / Math.LN10;
        hi = Math.log(Math.max.apply(null, pos)) / Math.LN10;
        span = (hi - lo) || 1;
        lo -= span * 0.06; hi += span * 0.06;
        ticks = logTicks(lo, hi);
        return { d0: lo, d1: hi, ticks: ticks, log: true, map: function (v) {
          var lv = (isNum(v) && v > 0) ? Math.log(v) / Math.LN10 : lo;
          var k = (lv - lo) / ((hi - lo) || 1);
          return horizontal ? plot.l + k * plot.w : plot.b - k * plot.h;
        } };
      }
    }
    var vmin = Math.min.apply(null, vals), vmax = Math.max.apply(null, vals);
    var cnt = clamp(Math.round((horizontal ? plot.w : plot.h) / 46), 3, 7);
    t = vmin >= 0 ? niceTicks(0, vmax || 1, cnt) : niceTicks(vmin, vmax, cnt);
    lo = t.min; hi = t.max;
    return { d0: lo, d1: hi, ticks: t.ticks, log: false, map: function (v) {
      var k = ((isNum(v) ? v : lo) - lo) / ((hi - lo) || 1);
      return horizontal ? plot.l + k * plot.w : plot.b - k * plot.h;
    } };
  }

  /* ══════════ 第 4 区：画布生命周期（dpr / ResizeObserver / tooltip / 动画） ══════════ */

  var RENDERERS = {};                                        // type -> 渲染函数（供 resize 重绘）

  /** 销毁画布上一次的图表资源（观察者 / 事件 / 动画帧） */
  function destroyCanvas(canvas) {
    var st = canvas && canvas.__dscharts;
    if (!st) return;
    if (st.raf) cancelAnimationFrame(st.raf);
    if (st.ro) st.ro.disconnect();
    (st.handlers || []).forEach(function (h) { canvas.removeEventListener(h[0], h[1]); });
    canvas.__dscharts = null;
    if (canvas.parentElement && canvas.parentElement.__dsTip) canvas.parentElement.__dsTip.style.display = 'none';
  }

  /**
   * 初始化画布：设置 dpr 后备缓冲、注册尺寸观察、返回绘制状态对象。
   * 同一 canvas 重复调用会先清理旧资源；尺寸未变化时 ResizeObserver 不触发重绘（防死循环）。
   */
  function setup(canvas, type, cfg) {
    if (!canvas || !canvas.getContext) return null;
    destroyCanvas(canvas);
    var parent = canvas.parentElement;
    if (parent && getComputedStyle(parent).position === 'static') parent.style.position = 'relative';
    canvas.__dschartsCfg = { type: type, cfg: cfg };
    var dpr = window.devicePixelRatio || 1;
    var W = canvas.clientWidth || (parent ? parent.clientWidth : 0) || 640;
    var H = canvas.clientHeight || 300;
    canvas.width = Math.max(1, Math.round(W * dpr));
    canvas.height = Math.max(1, Math.round(H * dpr));
    var ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    var st = { ctx: ctx, W: W, H: H, raf: 0, ro: null, handlers: [], hover: null, sizeKey: W + 'x' + H };
    if (window.ResizeObserver) {
      st.ro = new ResizeObserver(function () {
        var nw = canvas.clientWidth, nh = canvas.clientHeight;
        if (!nw || !nh) return;
        if (nw + 'x' + nh === st.sizeKey) return;             // 尺寸未变，跳过
        var c = canvas.__dschartsCfg;
        if (c && RENDERERS[c.type]) RENDERERS[c.type](canvas, c.cfg);
      });
      st.ro.observe(canvas);
    }
    canvas.__dscharts = st;
    return st;
  }

  /** 绑定 hover 事件（自动登记以便销毁时解绑） */
  function bindHover(canvas, st, onMove, onLeave) {
    function mv(e) {
      var r = canvas.getBoundingClientRect();
      onMove(e.clientX - r.left, e.clientY - r.top);
    }
    function lv() { hideTip(canvas); st.hover = null; if (onLeave) onLeave(); }
    canvas.addEventListener('mousemove', mv);
    canvas.addEventListener('mouseleave', lv);
    st.handlers.push(['mousemove', mv], ['mouseleave', lv]);
  }

  /** 取（或创建）画布所属父容器上的 tooltip 元素 */
  function getTip(canvas) {
    var parent = canvas.parentElement;
    if (!parent) return null;
    var tip = parent.__dsTip;
    if (!tip) {
      tip = document.createElement('div');
      tip.style.cssText = 'position:absolute;pointer-events:none;z-index:30;display:none;' +
        'background:rgba(8,13,26,0.95);border:1px solid rgba(0,212,255,0.35);border-radius:8px;' +
        'padding:8px 11px;font-size:11.5px;color:#e6f1ff;line-height:1.55;max-width:280px;' +
        'box-shadow:0 6px 22px rgba(0,0,0,0.55);white-space:nowrap';
      parent.appendChild(tip);
      parent.__dsTip = tip;
    }
    return tip;
  }
  function showTip(canvas, html, px, py) {
    var tip = getTip(canvas);
    if (!tip) return;
    tip.innerHTML = html;
    tip.style.display = 'block';
    var pw = canvas.parentElement.clientWidth || canvas.clientWidth;
    var tw = tip.offsetWidth, th = tip.offsetHeight;
    var x = canvas.offsetLeft + px + 16, y = canvas.offsetTop + py - th / 2;
    if (x + tw > pw - 6) x = canvas.offsetLeft + px - tw - 16;  // 右侧放不下则翻到左边
    y = clamp(y, 4, Math.max(4, (canvas.parentElement.clientHeight || canvas.clientHeight) - th - 4));
    tip.style.left = x + 'px';
    tip.style.top = y + 'px';
  }
  function hideTip(canvas) {
    var tip = canvas.parentElement && canvas.parentElement.__dsTip;
    if (tip) tip.style.display = 'none';
  }

  /** 入场动画：ANIM_MS 内以 easeOutCubic 推进 p:0→1，每帧调用 draw(p) */
  function animate(st, draw) {
    var t0 = 0;
    function frame(now) {
      if (!t0) t0 = now;
      var p = clamp((now - t0) / ANIM_MS, 0, 1);
      draw(easeOutCubic(p));
      if (p < 1 && st.raf) st.raf = requestAnimationFrame(frame);
    }
    st.raf = requestAnimationFrame(frame);
  }

  /** 清空画布 */
  function clear(st) { st.ctx.clearRect(0, 0, st.W, st.H); }

  /** 统一绘图入口：setup → 定义 draw(p) → 动画播放；hover 时直接 draw(1) */
  function mount(canvas, type, cfg, build) {
    if (!canvas) return;
    try {
      var st = setup(canvas, type, cfg);
      if (!st) return;
      var draw = build(st, cfg || {});
      animate(st, draw);
      return st;
    } catch (e) {                                            // 任何异常降级为占位图，绝不抛出
      var ctx = canvas.getContext && canvas.getContext('2d');
      if (ctx) { ctx.clearRect(0, 0, canvas.width, canvas.height); drawEmpty(ctx, canvas.clientWidth || 300, canvas.clientHeight || 150, '图表渲染失败'); }
      if (window.console) console.error('[DSCharts]', e);
    }
  }

  /* ══════════ 第 5 区：折线图（误差棒 / 对数轴 / 面积 / 渐进动画） ══════════ */

  RENDERERS.line = function line(canvas, cfg) {
    return mount(canvas, 'line', cfg, function (st, cfg) {
      var series = normSeries(cfg.series);
      var xs = cfg.x || [];
      var n = 0, i, j;
      for (i = 0; i < series.length; i++) n = Math.max(n, series[i].data.length);
      n = Math.max(n, xs.length);
      if (!series.length || !n) { clear(st); drawEmpty(st.ctx, st.W, st.H); return function () {}; }

      var xNumeric = xs.length >= n && xs.every(isNum);
      var plot = { l: 66, t: cfg.legend === false ? 18 : 30, r: st.W - 20, b: st.H - 50 };
      plot.w = plot.r - plot.l; plot.h = plot.b - plot.t;

      var xmin = xNumeric ? Math.min.apply(null, xs.slice(0, n)) : 0;
      var xmax = xNumeric ? Math.max.apply(null, xs.slice(0, n)) : 1;
      var xScale = xNumeric ? niceTicks(xmin, xmax, clamp(Math.round(plot.w / 90), 3, 8)) : null;
      function xPos(idx) {
        if (xNumeric) {
          var v = xs[idx], k = (v - xScale.min) / ((xScale.max - xScale.min) || 1);
          return plot.l + k * plot.w;
        }
        return plot.l + (idx + 0.5) * (plot.w / n);
      }

      var vals = [];
      for (i = 0; i < series.length; i++) {
        for (j = 0; j < series[i].data.length; j++) {
          var v = series[i].data[j], e = series[i].err ? num(series[i].err[j], 0) : 0;
          if (isNum(v)) { vals.push(v); if (e > 0 && !cfg.yLog) { vals.push(v - e); vals.push(v + e); } }
        }
      }
      if (!vals.length) { clear(st); drawEmpty(st.ctx, st.W, st.H); return function () {}; }
      var ys = buildValueScale(vals, plot, !!cfg.yLog, false);

      function draw(p) {
        var ctx = st.ctx;
        clear(st);
        drawValueAxis(ctx, plot, 'y', ys.ticks, ys.map, cfg.yUnit);
        if (xScale) drawValueAxis(ctx, plot, 'x', xScale.ticks, xPos);
        else {                                               // 分类轴：逐点标签（拥挤时抽稀）
          ctx.save(); setFont(ctx, 11); ctx.textAlign = 'center'; ctx.textBaseline = 'top';
          var stepL = Math.max(1, Math.ceil(n / Math.max(2, Math.floor(plot.w / 52))));
          for (i = 0; i < n; i += stepL) {
            ctx.fillStyle = PALETTE.muted;
            ctx.fillText(tickFmt(isNum(xs[i]) ? xs[i] : i), xPos(i), plot.b + 8);
          }
          ctx.restore();
        }
        drawAxisFrame(ctx, plot, cfg.xLabel, cfg.yLabel);
        if (cfg.legend !== false) {
          drawLegend(ctx, series.map(function (s) { return { name: s.name, color: s.color, dash: s.dash }; }), plot.r, 14, plot.w);
        }
        ctx.save();                                          // 渐进动画：从左向右裁剪展开
        ctx.beginPath();
        ctx.rect(plot.l - 3, plot.t - 8, (plot.w + 6) * p, plot.h + 16);
        ctx.clip();
        for (i = 0; i < series.length; i++) {
          var s = series[i];
          if (cfg.area && i === 0) {                         // 首系列可选渐变面积
            var g = ctx.createLinearGradient(0, plot.t, 0, plot.b);
            g.addColorStop(0, rgba(s.color, 0.22)); g.addColorStop(1, rgba(s.color, 0));
            ctx.beginPath();
            var started = false;
            for (j = 0; j < s.data.length; j++) {
              if (!isNum(s.data[j])) continue;
              if (!started) { ctx.moveTo(xPos(j), ys.map(s.data[j])); started = true; }
              else ctx.lineTo(xPos(j), ys.map(s.data[j]));
            }
            if (started) {
              ctx.lineTo(xPos(s.data.length - 1), plot.b); ctx.lineTo(xPos(0), plot.b); ctx.closePath();
              ctx.fillStyle = g; ctx.fill();
            }
          }
          ctx.beginPath();                                   // 折线本体
          var moved = false;
          ctx.strokeStyle = s.color; ctx.lineWidth = s.width; ctx.lineJoin = 'round';
          ctx.setLineDash(s.dash || []);
          for (j = 0; j < s.data.length; j++) {
            if (!isNum(s.data[j])) { moved = false; continue; }
            var X = xPos(j), Y = ys.map(s.data[j]);
            if (!moved) { ctx.moveTo(X, Y); moved = true; } else ctx.lineTo(X, Y);
          }
          ctx.stroke();
          ctx.setLineDash([]);
          for (j = 0; j < s.data.length; j++) {              // 误差棒 + 数据点
            if (!isNum(s.data[j])) continue;
            var x2 = xPos(j), y2 = ys.map(s.data[j]);
            if (s.err && isNum(s.err[j]) && s.err[j] > 0 && !cfg.yLog) {
              var yu = ys.map(s.data[j] + s.err[j]), yd = ys.map(Math.max(cfg.yLog ? 1e-9 : -Infinity, s.data[j] - s.err[j]));
              ctx.strokeStyle = rgba(s.color, 0.65); ctx.lineWidth = 1.2;
              ctx.beginPath(); ctx.moveTo(x2, yu); ctx.lineTo(x2, yd); ctx.stroke();
              ctx.beginPath(); ctx.moveTo(x2 - 3, yu); ctx.lineTo(x2 + 3, yu); ctx.stroke();
              ctx.beginPath(); ctx.moveTo(x2 - 3, yd); ctx.lineTo(x2 + 3, yd); ctx.stroke();
            }
            var hot = st.hover && st.hover.idx === j;
            ctx.beginPath();
            ctx.arc(x2, y2, hot ? 4.6 : 3, 0, Math.PI * 2);
            ctx.fillStyle = hot ? s.color : BG_DARK;
            ctx.fill();
            ctx.strokeStyle = s.color; ctx.lineWidth = 1.8; ctx.stroke();
          }
        }
        ctx.restore();
        if (st.hover && st.hover.idx != null) {              // hover 垂直参考线
          var hx = xPos(st.hover.idx);
          ctx.save();
          ctx.strokeStyle = 'rgba(0,212,255,0.4)'; ctx.lineWidth = 1; ctx.setLineDash([4, 4]);
          ctx.beginPath(); ctx.moveTo(hx, plot.t); ctx.lineTo(hx, plot.b); ctx.stroke();
          ctx.restore();
        }
      }

      bindHover(canvas, st, function (mx, my) {
        if (mx < plot.l - 8 || mx > plot.r + 8 || my < plot.t - 8 || my > plot.b + 12) {
          if (st.hover) { st.hover = null; hideTip(canvas); draw(1); }
          return;
        }
        var best = 0, bd = 1e9;
        for (var k = 0; k < n; k++) { var d = Math.abs(xPos(k) - mx); if (d < bd) { bd = d; best = k; } }
        if (!st.hover || st.hover.idx !== best) { st.hover = { idx: best }; draw(1); }
        var html = tipTitle((cfg.xLabel || 'x') + ' = ' + (isNum(xs[best]) ? fmt(xs[best]) : xs[best] != null ? esc(xs[best]) : best));
        for (var si = 0; si < series.length; si++) {
          var v = series[si].data[best], e = series[si].err ? series[si].err[best] : null;
          if (!isNum(v)) continue;
          html += tipRow(series[si].color, series[si].name,
            cfg.decimals != null ? v.toFixed(cfg.decimals) : fmt(v), isNum(e) && e > 0 ? '±' + fmt(e) : '');
        }
        showTip(canvas, html, xPos(best), my);
      }, function () { draw(1); });

      return draw;
    });
  };

  /* ══════════ 第 6 区：分组柱状图（纵向/横向 / 对数轴 / 数值标签） ══════════ */

  RENDERERS.bars = function bars(canvas, cfg) {
    return mount(canvas, 'bars', cfg, function (st, cfg) {
      var series = normSeries(cfg.series);
      var cats = cfg.x || [];
      var nc = Math.max(cats.length, series.length ? series[0].data.length : 0);
      if (!series.length || !nc) { clear(st); drawEmpty(st.ctx, st.W, st.H); return function () {}; }
      var horizontal = !!cfg.horizontal;
      var plot = { l: horizontal ? 96 : 66, t: cfg.legend === false ? 18 : 30, r: st.W - 24, b: st.H - (horizontal ? 22 : 50) };
      plot.w = plot.r - plot.l; plot.h = plot.b - plot.t;

      var vals = [], i, j;
      for (i = 0; i < series.length; i++) for (j = 0; j < series[i].data.length; j++) if (isNum(series[i].data[j])) vals.push(series[i].data[j]);
      if (!vals.length) { clear(st); drawEmpty(st.ctx, st.W, st.H); return function () {}; }
      var vs = buildValueScale(vals, plot, !!cfg.yLog, horizontal);
      var base = horizontal ? vs.map(Math.max(0, vs.d0)) : vs.map(Math.max(0, vs.d0));
      var slot = (horizontal ? plot.h : plot.w) / nc;
      var inner = slot * 0.72, bw = inner / series.length;

      function catRect(ci, si, p) {                          // 第 ci 组第 si 柱的矩形（含动画比例 p）
        var v = num(series[si].data[ci], 0);
        if (horizontal) {
          var y0 = plot.t + ci * slot + (slot - inner) / 2 + si * bw;
          var len = (vs.map(v) - vs.map(0)) * p;
          return { x: len >= 0 ? vs.map(0) : vs.map(0) + len, y: y0, w: Math.abs(len), h: bw * 0.86, v: v };
        }
        var x0 = plot.l + ci * slot + (slot - inner) / 2 + si * bw;
        var len2 = (vs.map(0) - vs.map(v)) * p;
        return { x: x0, y: len2 >= 0 ? vs.map(v) : vs.map(0), w: bw * 0.86, h: Math.abs(len2), v: v };
      }

      function draw(p) {
        var ctx = st.ctx;
        clear(st);
        drawValueAxis(ctx, plot, horizontal ? 'x' : 'y', vs.ticks, vs.map, cfg.yUnit);
        ctx.save(); setFont(ctx, 11);
        ctx.fillStyle = PALETTE.muted;
        for (i = 0; i < nc; i++) {                           // 分类标签
          var label = fitText(ctx, cats[i] != null ? cats[i] : i, slot - 6, 11);
          if (horizontal) { ctx.textAlign = 'right'; ctx.textBaseline = 'middle'; ctx.fillText(label, plot.l - 8, plot.t + (i + 0.5) * slot); }
          else { ctx.textAlign = 'center'; ctx.textBaseline = 'top'; ctx.fillText(label, plot.l + (i + 0.5) * slot, plot.b + 8); }
        }
        ctx.restore();
        drawAxisFrame(ctx, plot, horizontal ? '' : cfg.xLabel, horizontal ? cfg.xLabel : cfg.yLabel);
        if (cfg.legend !== false && series.length > 1) {
          drawLegend(ctx, series.map(function (s) { return { name: s.name, color: s.color }; }), plot.r, 14, plot.w);
        }
        for (i = 0; i < nc; i++) {
          if (st.hover && st.hover.ci === i) {               // hover 组背景
            ctx.fillStyle = 'rgba(0,212,255,0.05)';
            if (horizontal) ctx.fillRect(plot.l, plot.t + i * slot, plot.w, slot);
            else ctx.fillRect(plot.l + i * slot, plot.t, slot, plot.h);
          }
          for (j = 0; j < series.length; j++) {
            var R = catRect(i, j, p);
            if (R.w < 0.4 && R.h < 0.4) continue;
            var grad = horizontal ? ctx.createLinearGradient(R.x, 0, R.x + R.w, 0) : ctx.createLinearGradient(0, R.y + R.h, 0, R.y);
            grad.addColorStop(0, rgba(series[j].color, 0.55));
            grad.addColorStop(1, series[j].color);
            ctx.fillStyle = grad;
            barPath(ctx, R.x, R.y, Math.max(R.w, 0.8), Math.max(R.h, 0.8), 3, horizontal, horizontal ? false : true);
            ctx.fill();
            if (st.hover && st.hover.ci === i && st.hover.si === j) {
              ctx.strokeStyle = rgba('#ffffff', 0.75); ctx.lineWidth = 1;
              barPath(ctx, R.x, R.y, Math.max(R.w, 0.8), Math.max(R.h, 0.8), 3, horizontal, horizontal ? false : true);
              ctx.stroke();
            }
            if (cfg.valueLabels && p > 0.92) {               // 数值标签
              ctx.save(); setFont(ctx, 10.5); ctx.fillStyle = PALETTE.text;
              if (horizontal) { ctx.textAlign = 'left'; ctx.textBaseline = 'middle'; ctx.fillText(fmt(R.v), R.x + R.w + 6, R.y + R.h / 2); }
              else { ctx.textAlign = 'center'; ctx.textBaseline = 'bottom'; ctx.fillText(fmt(R.v), R.x + R.w / 2, R.y - 4); }
              ctx.restore();
            }
          }
        }
      }

      bindHover(canvas, st, function (mx, my) {
        var ci = horizontal ? Math.floor((my - plot.t) / slot) : Math.floor((mx - plot.l) / slot);
        var inside = horizontal ? (mx >= plot.l && mx <= plot.r && ci >= 0 && ci < nc)
                                : (my >= plot.t - 6 && my <= plot.b + 6 && ci >= 0 && ci < nc);
        if (!inside) { if (st.hover) { st.hover = null; hideTip(canvas); draw(1); } return; }
        var si = 0;
        if (!horizontal) {                                   // 命中具体柱
          var off = mx - (plot.l + ci * slot + (slot - inner) / 2);
          si = clamp(Math.floor(off / bw), 0, series.length - 1);
        }
        if (!st.hover || st.hover.ci !== ci || st.hover.si !== si) { st.hover = { ci: ci, si: si }; draw(1); }
        var html = tipTitle(cats[ci] != null ? cats[ci] : '#' + ci);
        for (var k = 0; k < series.length; k++) {
          var v = series[k].data[ci];
          if (!isNum(v)) continue;
          html += tipRow(series[k].color, series[k].name, cfg.decimals != null ? v.toFixed(cfg.decimals) : fmt(v));
        }
        showTip(canvas, html, mx, my);
      }, function () { draw(1); });

      return draw;
    });
  };

  /* ══════════ 第 7 区：环形图（中心文字 / 扇区外扩 / 扫描动画 / 图例联动） ══════════ */

  RENDERERS.donut = function donut(canvas, cfg) {
    return mount(canvas, 'donut', cfg, function (st, cfg) {
      var items = (cfg.items || []).filter(function (it) { return it && isNum(num(it.value, NaN)) && num(it.value, -1) >= 0; });
      var total = items.reduce(function (a, b) { return a + num(b.value, 0); }, 0);
      if (!items.length || total <= 0) { clear(st); drawEmpty(st.ctx, st.W, st.H); return function () {}; }

      var legendW = cfg.legend === false ? 0 : Math.min(210, st.W * 0.36);
      var cx = (st.W - legendW) / 2, cy = st.H / 2;
      var R = Math.min(st.W - legendW, st.H) * 0.40, rin = R * 0.62;
      var angles = [], acc = -Math.PI / 2, i;
      for (i = 0; i < items.length; i++) {
        var span = num(items[i].value, 0) / total * Math.PI * 2;
        angles.push({ a0: acc, a1: acc + span, mid: acc + span / 2 });
        acc += span;
      }
      var legendRows = items.map(function (it, k) {
        return { name: it.label, color: it.color || SERIES_COLORS[k % SERIES_COLORS.length], value: pctOf(num(it.value, 0) / total) };
      });
      var legendRects = null;

      function draw(p) {
        var ctx = st.ctx;
        clear(st);
        var sweepEnd = -Math.PI / 2 + Math.PI * 2 * p;
        for (i = 0; i < items.length; i++) {
          var a = angles[i];
          var a1 = Math.min(a.a1, sweepEnd);
          if (a1 <= a.a0) continue;
          var hot = st.hover && st.hover.idx === i;
          var ox = hot ? Math.cos(a.mid) * 5 : 0, oy = hot ? Math.sin(a.mid) * 5 : 0;
          ctx.beginPath();
          ctx.arc(cx + ox, cy + oy, R, a.a0, a1);
          ctx.arc(cx + ox, cy + oy, rin, a1, a.a0, true);
          ctx.closePath();
          ctx.fillStyle = legendRows[i].color;
          ctx.globalAlpha = st.hover == null || hot ? 1 : 0.55;
          ctx.fill();
          ctx.globalAlpha = 1;
          if (hot) { ctx.strokeStyle = rgba('#ffffff', 0.7); ctx.lineWidth = 1.2; ctx.stroke(); }
        }
        ctx.save();                                          // 中心文字
        ctx.textAlign = 'center';
        ctx.fillStyle = PALETTE.text;
        setFont(ctx, Math.max(17, R * 0.34), '700');
        ctx.textBaseline = 'alphabetic';
        ctx.fillText(String(cfg.centerText != null ? cfg.centerText : fmt(total)), cx, cy + 2);
        if (cfg.centerSub) {
          setFont(ctx, 11); ctx.fillStyle = PALETTE.muted; ctx.textBaseline = 'top';
          ctx.fillText(String(cfg.centerSub), cx, cy + 10);
        }
        ctx.restore();
        if (legendW > 0) {                                   // 右侧图例（hover 联动）
          var rows = legendRows.map(function (r, k) {
            return { name: r.name, color: r.color, value: r.value, active: st.hover && st.hover.idx === k };
          });
          legendRects = drawLegendRows(ctx, rows, st.W - legendW + 8, cy - rows.length * 13, legendW - 14, 26, legendW - 84);
        }
      }

      function hit(mx, my) {
        if (legendRects) {                                   // 图例命中优先
          for (var k = 0; k < legendRects.length; k++) {
            var L = legendRects[k];
            if (mx >= L.x && mx <= L.x + L.w && my >= L.y && my <= L.y + L.h) return L.index;
          }
        }
        var dx = mx - cx, dy = my - cy, d = Math.sqrt(dx * dx + dy * dy);
        if (d < rin - 2 || d > R + 7) return -1;
        var ang = Math.atan2(dy, dx);
        for (var i = 0; i < angles.length; i++) {
          var a0 = angles[i].a0, a1 = angles[i].a1;
          var t = ang;
          while (t < a0) t += Math.PI * 2;                   // 归一化到扇区周期
          if (t <= a1) return i;
        }
        return -1;
      }

      bindHover(canvas, st, function (mx, my) {
        var idx = hit(mx, my);
        var cur = st.hover ? st.hover.idx : -1;
        if (idx !== cur) { st.hover = idx >= 0 ? { idx: idx } : null; draw(1); }
        if (idx >= 0) {
          showTip(canvas, tipTitle(items[idx].label) +
            tipRow(legendRows[idx].color, '数值', fmt(num(items[idx].value, 0))) +
            tipRow(legendRows[idx].color, '占比', pctOf(num(items[idx].value, 0) / total)), mx, my);
        } else hideTip(canvas);
      }, function () { draw(1); });

      return draw;
    });
  };

  /* ══════════ 第 8 区：水平条排行（0..1 比例条，攻击拦截率等） ══════════ */

  RENDERERS.hbars = function hbars(canvas, cfg) {
    return mount(canvas, 'hbars', cfg, function (st, cfg) {
      var items = cfg.items || [];
      if (!items.length) { clear(st); drawEmpty(st.ctx, st.W, st.H); return function () {}; }
      var rowH = num(cfg.barHeight, 20), gap = 9;
      var totalH = items.length * (rowH + gap);
      var scale = Math.min(1, (st.H - 16) / Math.max(1, totalH));  // 空间不足时整体压缩
      rowH = Math.max(10, rowH * scale); gap = gap * scale;
      var labelW = Math.min(st.W * 0.42, 250);
      var trackX = labelW + 10, trackW = st.W - trackX - 66, i;

      function rowY(k) { return 8 + k * (rowH + gap); }

      function draw(p) {
        var ctx = st.ctx;
        clear(st);
        for (i = 0; i < items.length; i++) {
          var it = items[i], y = rowY(i);
          var v = clamp(num(it.value, 0), 0, 1);
          var hot = st.hover && st.hover.idx === i;
          ctx.save();
          setFont(ctx, 11.5);
          ctx.textAlign = 'right'; ctx.textBaseline = 'middle';
          ctx.fillStyle = hot ? PALETTE.text : PALETTE.muted;
          ctx.fillText(fitText(ctx, it.label, labelW - 8, 11.5), labelW, y + rowH / 2);
          ctx.restore();
          roundRect(ctx, trackX, y, trackW, rowH, rowH / 2);  // 轨道
          ctx.fillStyle = 'rgba(138,160,184,0.13)';
          ctx.fill();
          var w = trackW * v * p;
          if (w > 1) {                                       // 比例填充
            roundRect(ctx, trackX, y, w, rowH, rowH / 2);
            var g = ctx.createLinearGradient(trackX, 0, trackX + w, 0);
            var col = it.color || PALETTE.cyan;
            g.addColorStop(0, rgba(col, 0.55)); g.addColorStop(1, col);
            ctx.fillStyle = g;
            ctx.fill();
            if (hot) { ctx.strokeStyle = rgba('#ffffff', 0.6); ctx.lineWidth = 1; ctx.stroke(); }
          }
          ctx.save();                                        // 右侧数值文字
          setFont(ctx, 11.5, '600');
          ctx.textAlign = 'left'; ctx.textBaseline = 'middle';
          ctx.fillStyle = PALETTE.text;
          ctx.fillText(String(it.text != null ? it.text : pctOf(v, 0)), trackX + trackW + 9, y + rowH / 2);
          ctx.restore();
        }
      }

      bindHover(canvas, st, function (mx, my) {
        var idx = -1;
        for (var k = 0; k < items.length; k++) {
          var y = rowY(k);
          if (my >= y - gap / 2 && my <= y + rowH + gap / 2) { idx = k; break; }
        }
        var cur = st.hover ? st.hover.idx : -1;
        if (idx !== cur) { st.hover = idx >= 0 ? { idx: idx } : null; draw(1); }
        if (idx >= 0 && items[idx].tip) showTip(canvas, tipTitle(items[idx].label) + items[idx].tip, mx, my);
        else hideTip(canvas);
      }, function () { draw(1); });

      return draw;
    });
  };

  /* ══════════ 第 9 区：对外导出 ══════════ */

  global.DSCharts = {
    line: RENDERERS.line,
    bars: RENDERERS.bars,
    donut: RENDERERS.donut,
    hbars: RENDERERS.hbars,
    fmt: fmt,
    pct: pctOf,
    PALETTE: PALETTE,
    destroy: destroyCanvas
  };
})(typeof window !== 'undefined' ? window : this);
