/**
 * ============================================================================
 * scene3d.js — 《智能体云盾防护系统 V1.0》 3D 态势总览主场景
 * ============================================================================
 *
 * 文件用途：
 *   基于 Three.js r149（UMD 全局 THREE，由 index.html 先行加载）程序化构建
 *   "智能体云盾防护"的三维态势总览：云存储中心（3×3 服务器机柜 +
 *   悬浮数据立方体矩阵）、5 台门限密钥服务器 KS1–KS5（六棱柱 + 旋转光环 + TLS
 *   光带环网）、数据所有者智能体终端、TPA 第三方审计雷达，以及星空 / 极坐标
 *   网格地面等深色科技风环境。所有几何体、贴图（canvas 径向渐变）均程序化生成，
 *   不依赖任何网络资源与外部模型。
 *
 * 公开契约（app.js 严格按此调用）：
 *   window.OverviewScene = class {
 *     static COMPONENTS                 // 部件元数据（id/name/layer/desc/params）
 *     constructor(container, opts)      // opts = { onSelect(id|null), onHover(id|null) }
 *     setExploded(bool)                 // 四层爆炸拆解 / 合拢动画（含中文层名标签）
 *     focus(id|null)                    // 相机平滑飞行聚焦部件，null 复位默认视角
 *     highlight(id, bool)               // 部件高亮开关（发光增强 + 光晕放大 + 标签强调）
 *     playFlow(step) → Promise          // 协议粒子流动画：setup/dkg/keygen/tag/
 *                                       //   challenge/proof/verify/batch
 *     stopFlow()                        // 立即停止所有粒子流
 *     setKSStatus(arr)                  // 长度 m 的布尔数组，false 的 KS 变红标"故障"
 *     pulseStorage(intensity01)         // 云存储数据立方体矩阵脉冲（挑战块高亮）
 *     dispose()                         // 释放 renderer / geometries / materials
 *   }
 *
 * 内部结构（分区索引）：
 *   第 0 区 · 常量、配色与通用工具函数
 *   第 1 区 · 自研轨道控制器 OrbitRig（球坐标 + 阻尼惯性，不用 OrbitControls）
 *   第 2 区 · 粒子流系统 ParticleFlow（沿 CatmullRom/Bezier 曲线的拖尾光点队列）
 *   第 3 区 · OverviewScene 主类
 *       3.1 场景构建（renderer/scene/相机/灯光/星空/地面）
 *       3.2 部件建模（云存储/KS 环网/所有者终端/TPA/TLS 光带）
 *       3.3 标签系统（HTML 投影标签 + 爆炸层名标签）
 *       3.4 动画系统（渲染循环：LED/光环/矩阵/光带流动/粒子/缓动）
 *       3.5 交互控制（Raycaster 拾取、悬停节流、点击选中、双击复位）
 *       3.6 公开 API（setExploded/focus/highlight/playFlow/…/dispose）
 *
 * 性能约束：总三角面数控制在约 15k 以内；重复体（数据立方体 8×4×8、机柜 LED）
 * 使用 InstancedMesh；页签隐藏（document.hidden）时渲染循环自动挂起。
 * ============================================================================
 */
(function (global) {
  'use strict';

  /* ==========================================================================
   * 第 0 区 · 常量、配色与通用工具函数
   * ======================================================================== */

  /** 全局配色方案（深色科技风：主青 + 蓝 + 绿 + 橙 + 紫） */
  var COLOR = {
    bg:        0x060a14, // 背景 / 雾色（与 renderer 清色一致）
    cyan:      0x00d4ff, // 主青：数据、云存储
    blue:      0x2a78d6, // 蓝：密钥 / DKG
    green:     0x1baf7a, // 绿：验证成功
    orange:    0xeb6834, // 橙：挑战 / 警告
    purple:    0x8b5cf6, // 紫：证明 / 密钥
    red:       0xff3b3b, // 红：节点故障
    white:     0xf2f7ff, // 白：系统初始化
    metal:     0x1b2638, // 机柜 / 机体金属壳
    metalDark: 0x101a2a, // 深色金属
    ksBody:    0x22344e  // KS 六棱柱壳体
  };

  /** 爆炸拆解时自上而下的四个层名（层间标签内容） */
  var LAYER_LABELS = ['应用层', '审计协议层', '门限密钥层', '云存储层'];

  /** 数值夹紧 */
  function clamp(v, a, b) { return v < a ? a : (v > b ? b : v); }

  /** 线性插值 */
  function lerp(a, b, t) { return a + (b - a) * t; }

  /** 缓动函数：三次缓入缓出（爆炸拆解 / 相机飞行统一使用） */
  function easeInOutCubic(t) {
    return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
  }

  /** 平滑阶跃（0→1），用于淡入淡出包络 */
  function smooth01(x) { x = clamp(x, 0, 1); return x * x * (3 - 2 * x); }

  /** [a,b) 区间随机数 */
  function rand(a, b) { return a + Math.random() * (b - a); }

  /**
   * 协议粒子流路径配置表。
   * 每项：dur=总时长(秒)；pulse=播放期间脉冲的部件 id；mid=中途回调（可选）；
   * paths(A)=由锚点集合 A 生成一组 { curve, color/colors, count, trail, traverse, size }。
   * 颜色约定：tag=青、challenge=橙、proof=紫、verify=绿、dkg/keygen=蓝、setup=白、batch=多彩。
   */
  function qbez(a, b, lift) {
    // 二次贝塞尔弧线：中点抬升 lift，形成优雅的跨越弧线
    var mid = a.clone().lerp(b, 0.5);
    mid.y += lift;
    return new THREE.QuadraticBezierCurve3(a.clone(), mid, b.clone());
  }

  var KS_IDS = ['ks1', 'ks2', 'ks3', 'ks4', 'ks5'];

  var FLOW_STEPS = {
    /* 系统初始化：云存储中心向所有者终端与 TPA 下发系统公开参数（白色双向流） */
    setup: {
      dur: 3.4, pulse: ['cloud', 'owner', 'tpa'],
      paths: function (A) {
        return [
          { curve: qbez(A.cloud, A.owner, 8), color: COLOR.white, count: 30, traverse: 2.4 },
          { curve: qbez(A.cloud, A.tpa, 8), color: COLOR.white, count: 30, traverse: 2.4 }
        ];
      }
    },
    /* 分布式密钥生成 DKG：5 台 KS 之间环形交换秘密份额（蓝色闭环流） */
    dkg: {
      dur: 4.6, pulse: KS_IDS,
      paths: function (A) {
        return [{
          curve: new THREE.CatmullRomCurve3(A.ks.slice(), true, 'catmullrom', 0.4),
          color: COLOR.blue, count: 46, trail: 7, traverse: 3.6, size: 0.5
        }];
      }
    },
    /* 密钥生成/份额分发：所有者终端向每台 KS 发送加密份额请求（蓝色扇形流） */
    keygen: {
      dur: 4.0, pulse: ['owner'].concat(KS_IDS),
      paths: function (A) {
        return A.ks.map(function (k, i) {
          return { curve: qbez(A.owner, k, 4 + i * 1.2), color: COLOR.blue, count: 22, traverse: 2.2 };
        });
      }
    },
    /* 打标外包：所有者终端计算认证器 σi 并将数据块上传云存储（青色流） */
    tag: {
      dur: 3.2, pulse: ['owner', 'cloud'],
      paths: function (A) {
        return [{ curve: qbez(A.owner, A.cloud, 9), color: COLOR.cyan, count: 48, traverse: 2.2, size: 0.6 }];
      }
    },
    /* 挑战下发：TPA 生成随机抽样挑战 Q 发往云存储（橙色流 + 数据矩阵脉冲） */
    challenge: {
      dur: 3.0, pulse: ['tpa', 'cloud'],
      mid: function (scene) { scene.pulseStorage(0.85); },
      paths: function (A) {
        return [{ curve: qbez(A.tpa, A.cloud, 9), color: COLOR.orange, count: 46, traverse: 1.8, size: 0.62 }];
      }
    },
    /* 证明生成：云存储聚合挑战块响应 μ 回传 TPA（紫色流） */
    proof: {
      dur: 3.2, pulse: ['cloud', 'tpa'],
      paths: function (A) {
        return [{ curve: qbez(A.cloud, A.tpa, 7), color: COLOR.purple, count: 46, traverse: 2.0 }];
      }
    },
    /* 验证通过：TPA 完成双线性对验证，向所有者回报审计结果（绿色大弧线） */
    verify: {
      dur: 3.6, pulse: ['tpa', 'owner'],
      paths: function (A) {
        return [{ curve: qbez(A.tpa, A.owner, 15), color: COLOR.green, count: 42, traverse: 2.6, size: 0.58 }];
      }
    },
    /* 批量审计：挑战/证明/打标/密钥环多路并发（多彩多流） */
    batch: {
      dur: 5.4, pulse: ['cloud', 'owner', 'tpa'].concat(KS_IDS),
      mid: function (scene) { scene.pulseStorage(0.6); },
      paths: function (A) {
        return [
          { curve: qbez(A.tpa, A.cloud, 10), color: COLOR.orange, count: 22, trail: 5, traverse: 2.0 },
          { curve: qbez(A.cloud, A.tpa, 6), color: COLOR.purple, count: 22, trail: 5, traverse: 2.2 },
          { curve: qbez(A.owner, A.cloud, 10), color: COLOR.cyan, count: 22, trail: 5, traverse: 2.2 },
          {
            curve: new THREE.CatmullRomCurve3(A.ks.slice(), true, 'catmullrom', 0.4),
            color: COLOR.green, count: 26, trail: 5, traverse: 3.4
          }
        ];
      }
    }
  };

  /* ==========================================================================
   * 第 1 区 · 自研轨道控制器 OrbitRig
   *   左键拖拽旋转（球坐标 + 阻尼惯性）、滚轮缩放（限距 8–60）、
   *   右键/中键/双指平移、双指捏合缩放、双击复位。渲染循环内调用 update()。
   * ======================================================================== */

  class OrbitRig {
    constructor(dom, camera) {
      this.dom = dom;
      this.camera = camera;
      // 球坐标状态：target（注视点）+ radius/phi/theta
      this.target = new THREE.Vector3(0, 3.5, 0);
      this.radius = 46;
      this.phi = 1.12;            // 极角（0=正上方，π/2=水平）
      this.theta = 0.9;           // 方位角
      this.minRadius = 8;
      this.maxRadius = 60;
      this.minPhi = 0.18;
      this.maxPhi = 1.53;
      this.rotateSpeed = 0.0052;
      this.damping = 0.88;        // 惯性衰减系数（每帧）
      this.vTheta = 0;            // 方位角速度（惯性）
      this.vPhi = 0;              // 极角速度（惯性）
      this.locked = false;        // 程序化飞行期间锁定用户输入
      this.enabled = true;
      this.onUserInput = null;    // 用户开始操作时回调（场景用于取消飞行）
      this.onDoubleClick = null;  // 双击回调（场景用于复位视角）
      // 内部拖拽状态
      this._mode = null;          // null | 'rot' | 'pan' | 'touch'
      this._pointers = new Map(); // pointerId → {x, y}
      this._lastX = 0; this._lastY = 0;
      this._pinch0 = 0; this._mid0 = null;
      this._right = new THREE.Vector3();
      this._up = new THREE.Vector3();
      // 绑定事件（保存引用以便 dispose 解绑）
      var self = this;
      this._hDown = function (e) { self._onDown(e); };
      this._hMove = function (e) { self._onMove(e); };
      this._hUp = function (e) { self._onUp(e); };
      this._hWheel = function (e) { self._onWheel(e); };
      this._hCtx = function (e) { e.preventDefault(); };
      this._hDbl = function () { if (self.onDoubleClick) self.onDoubleClick(); };
      dom.addEventListener('pointerdown', this._hDown);
      dom.addEventListener('pointermove', this._hMove);
      dom.addEventListener('pointerup', this._hUp);
      dom.addEventListener('pointercancel', this._hUp);
      dom.addEventListener('wheel', this._hWheel, { passive: false });
      dom.addEventListener('contextmenu', this._hCtx);
      dom.addEventListener('dblclick', this._hDbl);
    }

    /** 两指距离 / 中点计算（触摸缩放与平移） */
    _pointerDist() {
      var pts = Array.from(this._pointers.values());
      if (pts.length < 2) return 0;
      return Math.hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y);
    }
    _pointerMid() {
      var pts = Array.from(this._pointers.values());
      if (pts.length < 2) return null;
      return { x: (pts[0].x + pts[1].x) / 2, y: (pts[0].y + pts[1].y) / 2 };
    }

    _onDown(e) {
      if (!this.enabled) return;
      this._pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if (this._pointers.size === 1) {
        // 右键 / 中键 → 平移；左键 → 旋转
        this._mode = (e.button === 2 || e.button === 1) ? 'pan' : 'rot';
        this.vTheta = 0; this.vPhi = 0;
        this._lastX = e.clientX; this._lastY = e.clientY;
      } else if (this._pointers.size === 2) {
        // 双指 → 捏合缩放 + 平移
        this._mode = 'touch';
        this._pinch0 = this._pointerDist();
        this._mid0 = this._pointerMid();
      }
      if (this.onUserInput) this.onUserInput();
    }

    _onMove(e) {
      if (!this._pointers.has(e.pointerId) || this.locked || !this.enabled) return;
      this._pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if (this._mode === 'touch' && this._pointers.size >= 2) {
        // 捏合缩放
        var d = this._pointerDist();
        if (this._pinch0 > 0 && d > 0) {
          this.radius = clamp(this.radius * (this._pinch0 / d), this.minRadius, this.maxRadius);
        }
        this._pinch0 = d;
        // 双指中点移动 → 平移
        var mid = this._pointerMid();
        if (mid && this._mid0) this._pan(mid.x - this._mid0.x, mid.y - this._mid0.y);
        this._mid0 = mid;
        return;
      }
      if (this._pointers.size !== 1) return;
      var dx = e.clientX - this._lastX;
      var dy = e.clientY - this._lastY;
      this._lastX = e.clientX; this._lastY = e.clientY;
      if (this._mode === 'rot') {
        // 拖拽期间直接改球坐标，同时把最近增量存入速度供松手后惯性滑行
        this.theta -= dx * this.rotateSpeed;
        this.phi = clamp(this.phi - dy * this.rotateSpeed, this.minPhi, this.maxPhi);
        this.vTheta = -dx * this.rotateSpeed * 0.55;
        this.vPhi = -dy * this.rotateSpeed * 0.55;
      } else if (this._mode === 'pan') {
        this._pan(dx, dy);
      }
    }

    _onUp(e) {
      this._pointers.delete(e.pointerId);
      if (this._pointers.size === 0) {
        this._mode = null;
      } else if (this._pointers.size === 1) {
        var p = Array.from(this._pointers.values())[0];
        this._mode = 'rot';
        this._lastX = p.x; this._lastY = p.y;
      }
    }

    _onWheel(e) {
      if (this.locked || !this.enabled) return;
      e.preventDefault();
      var d = clamp(e.deltaY, -120, 120);
      this.radius = clamp(this.radius * Math.exp(d * 0.0011), this.minRadius, this.maxRadius);
      if (this.onUserInput) this.onUserInput();
    }

    /** 平移：沿相机屏幕右/上方向移动注视点（限幅防止飞丢） */
    _pan(dx, dy) {
      var scale = this.radius * 0.0016;
      this._right.setFromMatrixColumn(this.camera.matrix, 0);
      this._up.setFromMatrixColumn(this.camera.matrix, 1);
      this.target.addScaledVector(this._right, -dx * scale);
      this.target.addScaledVector(this._up, dy * scale);
      this.target.x = clamp(this.target.x, -42, 42);
      this.target.y = clamp(this.target.y, -14, 32);
      this.target.z = clamp(this.target.z, -42, 42);
    }

    /** 每帧更新：阻尼惯性滑行 + 写回相机位姿 */
    update() {
      if (!this.locked && this.enabled && !this._mode) {
        // 未拖拽时应用惯性速度并衰减
        this.theta += this.vTheta;
        this.phi += this.vPhi;
        this.vTheta *= this.damping;
        this.vPhi *= this.damping;
        if (Math.abs(this.vTheta) < 1e-5) this.vTheta = 0;
        if (Math.abs(this.vPhi) < 1e-5) this.vPhi = 0;
        this.phi = clamp(this.phi, this.minPhi, this.maxPhi);
      }
      this.applyState();
    }

    /** 由球坐标计算相机位置并注视 target */
    applyState() {
      var sp = Math.sin(this.phi);
      this.camera.position.set(
        this.target.x + this.radius * sp * Math.sin(this.theta),
        this.target.y + this.radius * Math.cos(this.phi),
        this.target.z + this.radius * sp * Math.cos(this.theta)
      );
      this.camera.lookAt(this.target);
    }

    /** 解绑全部事件 */
    dispose() {
      var dom = this.dom;
      dom.removeEventListener('pointerdown', this._hDown);
      dom.removeEventListener('pointermove', this._hMove);
      dom.removeEventListener('pointerup', this._hUp);
      dom.removeEventListener('pointercancel', this._hUp);
      dom.removeEventListener('wheel', this._hWheel);
      dom.removeEventListener('contextmenu', this._hCtx);
      dom.removeEventListener('dblclick', this._hDbl);
      this._pointers.clear();
    }
  }

  /* ==========================================================================
   * 第 2 区 · 粒子流系统 ParticleFlow
   *   沿 CatmullRomCurve3 / QuadraticBezierCurve3 路径运动的发光 Points 队列，
   *   每个粒子带 trail 个拖尾采样点，颜色按透明度渐变（AdditiveBlending 下
   *   颜色变暗即等效淡出），播放期间循环往返，由场景在 dur 结束后销毁。
   * ======================================================================== */

  class ParticleFlow {
    /**
     * @param {THREE.Scene} scene   宿主场景
     * @param {THREE.Curve} curve   运动路径（三维曲线）
     * @param {Object} opts         { count, trail, color, colors, traverse, size, map, trailGap }
     */
    constructor(scene, curve, opts) {
      opts = opts || {};
      this.scene = scene;
      this.curve = curve;
      this.count = opts.count || 40;                 // 粒子数（30–60）
      this.trail = opts.trail || 6;                  // 每粒子拖尾采样数
      this.trailGap = opts.trailGap || 0.013;        // 拖尾采样间隔（进度单位）
      this.elapsed = 0;
      this.disposed = false;
      var colorList = opts.colors || [opts.color != null ? opts.color : 0xffffff];
      var total = this.count * this.trail;
      var pos = new Float32Array(total * 3);
      var col = new Float32Array(total * 3);
      // 每粒子随机参数：相位偏移、遍历时长、横向散布、颜色、亮度
      this.parts = [];
      var c = new THREE.Color();
      for (var i = 0; i < this.count; i++) {
        this.parts.push({
          offset: Math.random(),
          traverse: (opts.traverse || 2.0) * rand(0.82, 1.25),
          lat: new THREE.Vector3(rand(-1, 1), rand(-1, 1), rand(-1, 1)).multiplyScalar(0.14),
          color: c.setHex(colorList[i % colorList.length]).clone(),
          bright: rand(0.7, 1.25)
        });
      }
      var geo = new THREE.BufferGeometry();
      this.posAttr = new THREE.BufferAttribute(pos, 3).setUsage(THREE.DynamicDrawUsage);
      this.colAttr = new THREE.BufferAttribute(col, 3).setUsage(THREE.DynamicDrawUsage);
      geo.setAttribute('position', this.posAttr);
      geo.setAttribute('color', this.colAttr);
      geo.boundingSphere = new THREE.Sphere(new THREE.Vector3(0, 0, 0), 300); // 免每帧重算
      var mat = new THREE.PointsMaterial({
        size: opts.size || 0.55,
        map: opts.map || null,
        vertexColors: true,
        transparent: true,
        depthWrite: false,
        blending: THREE.AdditiveBlending,
        sizeAttenuation: true,
        fog: false
      });
      this.points = new THREE.Points(geo, mat);
      this.points.frustumCulled = false;
      this.points.renderOrder = 6;
      scene.add(this.points);
      this._fp = new THREE.Vector3(); // 复用向量，避免每帧 GC
    }

    /** 每帧推进：重写位置与颜色缓冲（拖尾 = 头亮尾暗的渐变光点串） */
    update(dt) {
      if (this.disposed) return;
      this.elapsed += dt;
      var pos = this.posAttr.array;
      var col = this.colAttr.array;
      var fp = this._fp;
      for (var i = 0; i < this.count; i++) {
        var p = this.parts[i];
        var head = (this.elapsed / p.traverse + p.offset) % 1; // 循环行进进度
        for (var j = 0; j < this.trail; j++) {
          var idx = (i * this.trail + j) * 3;
          var t = head - j * this.trailGap;
          if (t < 0 || t > 1) {
            // 尚未进入路径 / 已驶出：颜色置黑（加色混合下即完全透明）
            col[idx] = 0; col[idx + 1] = 0; col[idx + 2] = 0;
            continue;
          }
          // 端点淡入淡出包络 + 拖尾亮度衰减
          var env = smooth01(t * 12) * smooth01((1 - t) * 12);
          var k = env * (1 - (j / this.trail) * 0.82) * p.bright;
          this.curve.getPointAt(t, fp);
          fp.addScaledVector(p.lat, j * 0.32); // 拖尾轻微横向散开，更有体积感
          pos[idx] = fp.x; pos[idx + 1] = fp.y; pos[idx + 2] = fp.z;
          col[idx] = p.color.r * k;
          col[idx + 1] = p.color.g * k;
          col[idx + 2] = p.color.b * k;
        }
      }
      this.posAttr.needsUpdate = true;
      this.colAttr.needsUpdate = true;
    }

    /** 释放 GPU 资源并移出场景 */
    dispose() {
      if (this.disposed) return;
      this.disposed = true;
      this.scene.remove(this.points);
      this.points.geometry.dispose();
      this.points.material.dispose();
    }
  }

  /* ==========================================================================
   * 第 3 区 · OverviewScene 主类
   * ======================================================================== */

  class OverviewScene {

    /**
     * 部件元数据（静态展示契约）：app.js 的信息面板 / 图例直接读取。
     * layer：app=应用层（owner/tpa）、key=门限密钥层（ks*）、storage=云存储层。
     */
    static COMPONENTS = [
      {
        id: 'cloud', name: '云存储中心', layer: 'storage',
        desc: '不受信任的第三方云存储平台，外包保存数据块与认证器，响应审计挑战并生成聚合证明。',
        params: [
          { k: '类型', v: '外包数据存储' },
          { k: '数据块', v: 'n×4KB' },
          { k: '认证器', v: '每块 128B' },
          { k: '冗余策略', v: '纠删码 1.5×' },
          { k: '接口', v: 'REST/HTTPS' },
          { k: '状态', v: '在线' }
        ]
      },
      {
        id: 'ks1', name: '门限密钥服务器 KS1', layer: 'key',
        desc: '门限密钥份额节点，参与分布式密钥生成（DKG），以 t-of-m 形式持有主密钥份额。',
        params: [
          { k: '角色', v: '密钥份额节点' }, { k: '门限', v: 't-of-m (3/5)' },
          { k: '份额', v: 's1 (Shamir)' }, { k: '通道', v: 'TLS 1.3' }, { k: '状态', v: '在线' }
        ]
      },
      {
        id: 'ks2', name: '门限密钥服务器 KS2', layer: 'key',
        desc: '门限密钥份额节点，参与分布式密钥生成（DKG），以 t-of-m 形式持有主密钥份额。',
        params: [
          { k: '角色', v: '密钥份额节点' }, { k: '门限', v: 't-of-m (3/5)' },
          { k: '份额', v: 's2 (Shamir)' }, { k: '通道', v: 'TLS 1.3' }, { k: '状态', v: '在线' }
        ]
      },
      {
        id: 'ks3', name: '门限密钥服务器 KS3', layer: 'key',
        desc: '门限密钥份额节点，参与分布式密钥生成（DKG），以 t-of-m 形式持有主密钥份额。',
        params: [
          { k: '角色', v: '密钥份额节点' }, { k: '门限', v: 't-of-m (3/5)' },
          { k: '份额', v: 's3 (Shamir)' }, { k: '通道', v: 'TLS 1.3' }, { k: '状态', v: '在线' }
        ]
      },
      {
        id: 'ks4', name: '门限密钥服务器 KS4', layer: 'key',
        desc: '门限密钥份额节点，参与分布式密钥生成（DKG），以 t-of-m 形式持有主密钥份额。',
        params: [
          { k: '角色', v: '密钥份额节点' }, { k: '门限', v: 't-of-m (3/5)' },
          { k: '份额', v: 's4 (Shamir)' }, { k: '通道', v: 'TLS 1.3' }, { k: '状态', v: '在线' }
        ]
      },
      {
        id: 'ks5', name: '门限密钥服务器 KS5', layer: 'key',
        desc: '门限密钥份额节点，参与分布式密钥生成（DKG），以 t-of-m 形式持有主密钥份额。',
        params: [
          { k: '角色', v: '密钥份额节点' }, { k: '门限', v: 't-of-m (3/5)' },
          { k: '份额', v: 's5 (Shamir)' }, { k: '通道', v: 'TLS 1.3' }, { k: '状态', v: '在线' }
        ]
      },
      {
        id: 'owner', name: '数据所有者终端', layer: 'app',
        desc: '数据所有者智能体：对文件分块并生成标签（认证器/签名），将数据外包至云端，并可向门限节点申请密钥重建。',
        params: [
          { k: '角色', v: '数据所有者' },
          { k: '操作', v: '分块/打标/外包' },
          { k: '签名算法', v: 'SM2/SM9' },
          { k: '对称加密', v: 'AES-256-GCM' },
          { k: '状态', v: '在线' }
        ]
      },
      {
        id: 'tpa', name: 'TPA 第三方审计器', layer: 'app',
        desc: '可信第三方审计机构：周期性发起随机抽样挑战，验证云端返回的聚合证明，支持批量审计与差错块定位。',
        params: [
          { k: '角色', v: '第三方审计' },
          { k: '挑战方式', v: '随机抽样 c 块' },
          { k: '验证', v: '双线性对聚合' },
          { k: '批量', v: '同态压缩验证' },
          { k: '状态', v: '在线' }
        ]
      }
    ];

    /* ------------------------------------------------------------------------
     * 3.0 构造：WebGL 检测 → renderer/scene/相机 → 灯光/星空/地面 → 部件建模
     *      → 标签层 → 事件绑定 → 启动渲染循环。任何一步失败均降级为中文提示。
     * ---------------------------------------------------------------------- */

    /**
     * @param {HTMLDivElement} container 宿主容器（scene3d 画布与标签层写入其中）
     * @param {Object} opts { onSelect(id|null), onHover(id|null) } 交互回调
     */
    constructor(container, opts) {
      opts = opts || {};
      this._ready = false;      // 构建成功标志（所有公开 API 的前置守卫）
      this._disposed = false;   // 已释放标志（幂等 dispose）
      this.container = container || null;
      this.onSelect = typeof opts.onSelect === 'function' ? opts.onSelect : null;
      this.onHover = typeof opts.onHover === 'function' ? opts.onHover : null;

      if (!container || typeof container.appendChild !== 'function') {
        console.warn('[scene3d] 无效的容器元素，3D 场景未初始化。');
        return;
      }
      // WebGL 不可用 → 写入中文降级提示，不抛出异常（幂等安全）
      if (!OverviewScene._webglAvailable()) {
        this._showFallback('当前浏览器或显卡驱动未启用 WebGL，无法渲染 3D 态势总览。');
        return;
      }
      try {
        // —— 运行期状态 ——
        this._comps = new Map();        // id → 部件记录（组/材质/标签/高亮状态）
        this._ksRecs = [];              // KS 部件记录（按 ks1..ks5 顺序）
        this._pickMeshes = [];          // 可拾取网格清单（Raycaster 求交对象）
        this._textures = new Map();     // 程序化贴图缓存 hex → Texture
        this._activeFlows = [];         // 播放中的粒子流条目
        this._hlSet = new Set();        // 外部 highlight() 打开的部件集合
        this._focusId = null;           // 当前聚焦部件
        this._explodeT = 0;             // 爆炸拆解进度 0（合拢）→ 1（拆解）
        this._explodeAnim = null;       // 爆炸补间 { from, to, t, dur }
        this._flight = null;            // 相机飞行补间
        this._userFramed = false;       // 用户已手动取景（爆炸时不再自动抬升注视点）
        this._pulseGlow = 0;            // 数据矩阵整体辉光强度（脉冲后衰减）
        this._pulsed = new Map();       // 脉冲中的立方体实例 idx → { t, dur }
        this._t = 0;                    // 场景累计时间（秒）
        this._lastHover = 0;            // 悬停拾取节流时间戳
        this._hoverId = null;           // 当前悬停部件 id
        this._downInfo = null;          // pointerdown 采样（区分点击与拖拽）

        this._initRenderer();
        this._initScene();
        this._buildLights();
        this._buildStarfield();
        this._buildGround();
        this._buildCloud();       // 云存储中心（机柜矩阵 + 数据立方体矩阵）
        this._buildKeyRing();     // 门限密钥层（KS1–KS5 环网）
        this._buildOwner();       // 数据所有者智能体终端
        this._buildTPA();         // TPA 第三方审计雷达
        this._buildLinks();       // TLS 光带 / 协议曲线链路
        this._buildLabelLayer();  // HTML 标签层（部件标签 + 爆炸层名标签）
        this._bindEvents();       // 拾取 / 点击 / 自适应尺寸
        this._startLoop();        // requestAnimationFrame 渲染循环
        this._ready = true;
      } catch (err) {
        console.error('[scene3d] 3D 场景初始化失败：', err);
        this._showFallback('3D 场景初始化失败（' + (err && err.message ? err.message : '未知错误') + '）。');
      }
    }

    /** 检测浏览器 WebGL 能力（不抛异常） */
    static _webglAvailable() {
      try {
        var c = document.createElement('canvas');
        return !!(c.getContext('webgl2') || c.getContext('webgl') || c.getContext('experimental-webgl'));
      } catch (e) {
        return false;
      }
    }

    /** WebGL 不可用时的中文降级提示（内联样式，不依赖外部 CSS） */
    _showFallback(msg) {
      try {
        this.container.innerHTML =
          '<div style="padding:56px 28px;text-align:center;color:#8fb8d8;' +
          'font:14px/2 \'Microsoft YaHei\',\'PingFang SC\',sans-serif;' +
          'background:radial-gradient(ellipse at center,#0b1526 0%,#060a14 75%);' +
          'width:100%;height:100%;box-sizing:border-box;">' +
          '<div style="font-size:42px;margin-bottom:10px;">&#9888;&#65039;</div>' +
          '<div style="font-size:16px;font-weight:700;color:#cfe8ff;margin-bottom:6px;">3D 态势总览暂不可用</div>' +
          '<div>' + msg + '</div>' +
          '<div>请更换现代浏览器（Chrome / Edge / Firefox）或开启"硬件加速"后重试；' +
          '系统其余功能（协议流程演示、审计操作）不受影响。</div></div>';
      } catch (e) { /* 容器不可写时静默 */ }
    }

    /* ------------------------------------------------------------------------
     * 3.1 场景构建
     * ---------------------------------------------------------------------- */

    /** 渲染器：抗锯齿、不透明背景、限制像素比 ≤ 2，清色 #060a14 */
    _initRenderer() {
      var w = this.container.clientWidth || 960;
      var h = this.container.clientHeight || 600;
      this._width = w; this._height = h;
      this._renderer = new THREE.WebGLRenderer({
        antialias: true,
        alpha: false,
        powerPreference: 'high-performance'
      });
      this._renderer.setPixelRatio(Math.min(global.devicePixelRatio || 1, 2));
      this._renderer.setSize(w, h);
      this._renderer.setClearColor(COLOR.bg, 1);
      if ('outputEncoding' in this._renderer && THREE.sRGBEncoding !== undefined) {
        this._renderer.outputEncoding = THREE.sRGBEncoding; // r149 色彩空间
      }
      var dom = this._renderer.domElement;
      dom.style.display = 'block';
      dom.style.width = '100%';
      dom.style.height = '100%';
      dom.style.touchAction = 'none'; // 指针事件接管触摸
      dom.style.cursor = 'grab';
      this.container.appendChild(dom);
      this._dom = dom;
    }

    /** 场景 + 雾 + 相机 + 自研轨道控制器 */
    _initScene() {
      this._scene = new THREE.Scene();
      this._scene.background = new THREE.Color(COLOR.bg);
      this._scene.fog = new THREE.Fog(COLOR.bg, 70, 260); // 与清色一致的深空雾
      this._camera = new THREE.PerspectiveCamera(52, this._width / this._height, 0.1, 700);
      this._ctrl = new OrbitRig(this._dom, this._camera);
      var self = this;
      // 用户操作即取消程序化飞行，并标记"已手动取景"
      this._ctrl.onUserInput = function () {
        self._flight = null;
        self._ctrl.locked = false;
        self._userFramed = true;
      };
      // 双击复位默认视角
      this._ctrl.onDoubleClick = function () { self.focus(null); };
      this._ctrl.applyState();
      // 复用临时对象（避免每帧分配）
      this._tmpV1 = new THREE.Vector3();
      this._tmpV2 = new THREE.Vector3();
      this._tmpColor = new THREE.Color();
      this._tmpMat4 = new THREE.Matrix4();
      this._tmpQuat = new THREE.Quaternion();
      this._tmpScale = new THREE.Vector3(1, 1, 1);
      this._raycaster = new THREE.Raycaster();
      this._ndc = new THREE.Vector2();
    }

    /** 灯光：半球光打底 + 冷白主方向光 + 青/紫/绿三点氛围光 */
    _buildLights() {
      var s = this._scene;
      s.add(new THREE.HemisphereLight(0x3d5a80, 0x070c15, 0.85));
      var dir = new THREE.DirectionalLight(0xbfe3ff, 0.9);
      dir.position.set(28, 44, 18);
      s.add(dir);
      var p1 = new THREE.PointLight(COLOR.cyan, 0.9, 80);
      p1.position.set(0, 11, 0); // 云存储中心上方青光
      s.add(p1);
      var p2 = new THREE.PointLight(COLOR.purple, 0.5, 70);
      p2.position.set(-18, 9, -14); // 密钥层方向紫光
      s.add(p2);
      var p3 = new THREE.PointLight(COLOR.green, 0.35, 60);
      p3.position.set(21, 7, 12); // TPA 方向绿光
      s.add(p3);
      this._centerLight = p1;
    }

    /** 程序化贴图：白色径向渐变光晕（Sprite/粒子共用，材质染色） */
    _glowTexture() {
      if (this._textures.has('glow')) return this._textures.get('glow');
      var size = 128;
      var cv = document.createElement('canvas');
      cv.width = cv.height = size;
      var ctx = cv.getContext('2d');
      var g = ctx.createRadialGradient(size / 2, size / 2, 0, size / 2, size / 2, size / 2);
      g.addColorStop(0.0, 'rgba(255,255,255,1)');
      g.addColorStop(0.22, 'rgba(255,255,255,0.55)');
      g.addColorStop(0.55, 'rgba(255,255,255,0.14)');
      g.addColorStop(1.0, 'rgba(255,255,255,0)');
      ctx.fillStyle = g;
      ctx.fillRect(0, 0, size, size);
      var tex = new THREE.CanvasTexture(cv);
      this._textures.set('glow', tex);
      return tex;
    }

    /** 程序化贴图：地面中心辉光圆环（径向渐变环带） */
    _ringTexture() {
      if (this._textures.has('ring')) return this._textures.get('ring');
      var size = 256;
      var cv = document.createElement('canvas');
      cv.width = cv.height = size;
      var ctx = cv.getContext('2d');
      var g = ctx.createRadialGradient(size / 2, size / 2, 0, size / 2, size / 2, size / 2);
      g.addColorStop(0.00, 'rgba(0,212,255,0.30)');
      g.addColorStop(0.18, 'rgba(0,212,255,0.10)');
      g.addColorStop(0.30, 'rgba(0,212,255,0.55)'); // 主辉光环带
      g.addColorStop(0.36, 'rgba(42,120,214,0.22)');
      g.addColorStop(0.52, 'rgba(0,212,255,0.10)');
      g.addColorStop(1.00, 'rgba(0,212,255,0)');
      ctx.fillStyle = g;
      ctx.fillRect(0, 0, size, size);
      var tex = new THREE.CanvasTexture(cv);
      this._textures.set('ring', tex);
      return tex;
    }

    /** 创建一个加色混合的光晕 Sprite（关键部件辉光） */
    _makeGlow(colorHex, scale, opacity) {
      var mat = new THREE.SpriteMaterial({
        map: this._glowTexture(),
        color: colorHex,
        transparent: true,
        opacity: opacity != null ? opacity : 0.85,
        blending: THREE.AdditiveBlending,
        depthWrite: false,
        fog: false
      });
      var sp = new THREE.Sprite(mat);
      sp.scale.set(scale, scale, 1);
      sp.renderOrder = 3;
      sp.userData.glowBase = scale;      // 记录基准尺寸（highlight 放大用）
      sp.userData.glowOpacity = mat.opacity;
      return sp;
    }

    /** 星空：约 1500 颗远景光点（球壳随机分布，缓慢自转） */
    _buildStarfield() {
      var N = 1500;
      var pos = new Float32Array(N * 3);
      for (var i = 0; i < N; i++) {
        // 半径 160–430 的球壳内均匀取点，略压扁下半球（避免地面以下密集）
        var r = rand(160, 430);
        var th = rand(0, Math.PI * 2);
        var ph = Math.acos(rand(-0.35, 1)); // 偏向天顶
        pos[i * 3] = r * Math.sin(ph) * Math.cos(th);
        pos[i * 3 + 1] = r * Math.cos(ph);
        pos[i * 3 + 2] = r * Math.sin(ph) * Math.sin(th);
      }
      var geo = new THREE.BufferGeometry();
      geo.setAttribute('position', new THREE.BufferAttribute(pos, 3));
      var mat = new THREE.PointsMaterial({
        color: 0x9fc8ff, size: 1.5, sizeAttenuation: false,
        transparent: true, opacity: 0.8, depthWrite: false, fog: false
      });
      this._stars = new THREE.Points(geo, mat);
      this._stars.frustumCulled = false;
      this._scene.add(this._stars);
    }

    /** 地面：极坐标网格 LineSegments（rgba(0,212,255,0.12)）+ 中心辉光圆环 */
    _buildGround() {
      var verts = [];
      var RINGS = 9, SEGS = 48, RMAX = 36;
      // 同心圆环（每环 SEGS 段折线）
      for (var k = 1; k <= RINGS; k++) {
        var r = (RMAX / RINGS) * k;
        for (var s = 0; s < SEGS; s++) {
          var a0 = (s / SEGS) * Math.PI * 2;
          var a1 = ((s + 1) / SEGS) * Math.PI * 2;
          verts.push(Math.cos(a0) * r, 0, Math.sin(a0) * r);
          verts.push(Math.cos(a1) * r, 0, Math.sin(a1) * r);
        }
      }
      // 径向辐条（24 根，从内圈延伸到外圈）
      var SPOKES = 24;
      for (var i = 0; i < SPOKES; i++) {
        var a = (i / SPOKES) * Math.PI * 2;
        verts.push(Math.cos(a) * 3.5, 0, Math.sin(a) * 3.5);
        verts.push(Math.cos(a) * RMAX, 0, Math.sin(a) * RMAX);
      }
      var geo = new THREE.BufferGeometry();
      geo.setAttribute('position', new THREE.Float32BufferAttribute(verts, 3));
      var mat = new THREE.LineBasicMaterial({
        color: COLOR.cyan, transparent: true, opacity: 0.12, depthWrite: false
      });
      var grid = new THREE.LineSegments(geo, mat);
      grid.position.y = 0.02;
      this._scene.add(grid);
      this._groundGrid = grid;

      // 中心辉光圆环（程序化径向渐变贴图，加色混合平铺于地面）
      var ringMat = new THREE.MeshBasicMaterial({
        map: this._ringTexture(), transparent: true, opacity: 0.9,
        blending: THREE.AdditiveBlending, depthWrite: false, side: THREE.DoubleSide
      });
      var ring = new THREE.Mesh(new THREE.PlaneGeometry(52, 52), ringMat);
      ring.rotation.x = -Math.PI / 2;
      ring.position.y = 0.03;
      ring.renderOrder = 1;
      this._scene.add(ring);
      this._glowRing = ring;
    }
    /* ------------------------------------------------------------------------
     * 3.2 部件建模（云存储 / KS 环网 / 所有者终端 / TPA / 链路光带）
     * ---------------------------------------------------------------------- */

    /** 创建四个层容器 Group（爆炸拆解时整体位移）：云存储层/门限密钥层/审计协议层/应用层 */
    _ensureLayers() {
      if (this._layers) return;
      this._layers = {};
      var keys = ['storage', 'key', 'protocol', 'app'];
      for (var i = 0; i < keys.length; i++) {
        var g = new THREE.Group();
        this._scene.add(g);
        this._layers[keys[i]] = g;
      }
    }

    /** 通用部件登记：归入层容器、收集可拾取网格与自发光材质、建记录 */
    _regComp(id, group, layerKey, labelOffset, shortName) {
      this._ensureLayers();
      var meta = null;
      for (var i = 0; i < OverviewScene.COMPONENTS.length; i++) {
        if (OverviewScene.COMPONENTS[i].id === id) { meta = OverviewScene.COMPONENTS[i]; break; }
      }
      var rec = {
        id: id, group: group, layer: layerKey, meta: meta,
        labelOffset: labelOffset || new THREE.Vector3(0, 4, 0),
        shortName: shortName || (meta ? meta.name : id),
        mats: [], glows: [], baseEmissive: 0.22, hl: false, ok: true,
        pulseUntil: 0, _glowK: 1, labelEl: null
      };
      var self = this;
      group.traverse(function (o) {
        if (o.isMesh || o.isInstancedMesh) {
          o.userData.compId = id;
          if (!o.userData.noPick) self._pickMeshes.push(o);
          if (o.material && o.material.emissive) rec.mats.push(o.material);
        }
      });
      this._layers[layerKey].add(group);
      this._comps.set(id, rec);
      return rec;
    }

    /** 云存储中心：3×3 服务器机柜阵列 + 中央核心柱 + 悬浮数据立方体矩阵（InstancedMesh） */
    _buildCloud() {
      var g = new THREE.Group();
      this._ledMats = [];
      var rackGeo = new THREE.BoxGeometry(2.3, 3.6, 1.5);
      var rackMat = new THREE.MeshStandardMaterial({ color: COLOR.metal, metalness: 0.65, roughness: 0.4 });
      var ledGeo = new THREE.BoxGeometry(1.7, 0.09, 0.05);
      var k = 0;
      for (var xi = -1; xi <= 1; xi++) {
        for (var zi = -1; zi <= 1; zi++) {
          if (xi === 0 && zi === 0) continue; // 中央留空给核心柱
          var rack = new THREE.Mesh(rackGeo, rackMat);
          rack.position.set(xi * 3.5, 1.8, zi * 3.5);
          g.add(rack);
          for (var li = 0; li < 3; li++) { // 每柜 3 条 LED 灯带（渲染循环闪烁）
            var lm = new THREE.MeshBasicMaterial({ color: COLOR.cyan, transparent: true, opacity: 0.9 });
            var led = new THREE.Mesh(ledGeo, lm);
            led.position.set(xi * 3.5, 0.9 + li * 1.0, zi * 3.5 + (zi >= 0 ? 0.78 : -0.78));
            led.userData.noPick = true;
            g.add(led);
            this._ledMats.push(lm);
            k++;
          }
        }
      }
      // 中央核心柱 + 顶部光环
      var core = new THREE.Mesh(
        new THREE.CylinderGeometry(0.75, 1.0, 7.2, 10),
        new THREE.MeshStandardMaterial({ color: COLOR.metalDark, metalness: 0.7, roughness: 0.3, emissive: COLOR.cyan, emissiveIntensity: 0.18 })
      );
      core.position.y = 3.6;
      g.add(core);
      var halo = new THREE.Mesh(
        new THREE.TorusGeometry(1.35, 0.06, 8, 40),
        new THREE.MeshBasicMaterial({ color: COLOR.cyan, transparent: true, opacity: 0.85, blending: THREE.AdditiveBlending, depthWrite: false })
      );
      halo.rotation.x = Math.PI / 2;
      halo.position.y = 7.4;
      halo.userData.noPick = true;
      g.add(halo);
      this._cloudHalo = halo;
      var glow = this._makeGlow(COLOR.cyan, 13, 0.4);
      glow.position.y = 8;
      g.add(glow);

      // 悬浮数据立方体矩阵：8×4×8 InstancedMesh（外包数据块；脉冲=挑战块高亮）
      var NX = 8, NY = 4, NZ = 8, N = NX * NY * NZ;
      var cubeGeo = new THREE.BoxGeometry(0.58, 0.58, 0.58);
      var cubeMat = new THREE.MeshStandardMaterial({
        color: 0xffffff, transparent: true, opacity: 0.72, metalness: 0.25, roughness: 0.3,
        emissive: COLOR.cyan, emissiveIntensity: 0.3
      });
      var im = new THREE.InstancedMesh(cubeGeo, cubeMat, N);
      var dummy = new THREE.Object3D();
      var c = new THREE.Color();
      var idx = 0;
      for (var y = 0; y < NY; y++) {
        for (var x = 0; x < NX; x++) {
          for (var z = 0; z < NZ; z++) {
            dummy.position.set((x - (NX - 1) / 2) * 1.05, (y - (NY - 1) / 2) * 1.05, (z - (NZ - 1) / 2) * 1.05);
            dummy.rotation.set(rand(0, 0.4), rand(0, 0.4), rand(0, 0.4));
            dummy.updateMatrix();
            im.setMatrixAt(idx, dummy.matrix);
            im.setColorAt(idx, c.setHex(COLOR.cyan).multiplyScalar(rand(0.5, 1.0)));
            idx++;
          }
        }
      }
      im.instanceMatrix.needsUpdate = true;
      if (im.instanceColor) im.instanceColor.needsUpdate = true;
      this._cubeBaseColors = im.instanceColor ? Float32Array.from(im.instanceColor.array) : null;
      this._cubeCount = N;
      var cubeGroup = new THREE.Group();
      cubeGroup.add(im);
      cubeGroup.position.y = 11.8;
      g.add(cubeGroup);
      this._dataCubes = im;
      this._cubeGroup = cubeGroup;
      this._cubeBaseY = 11.8;
      this._cubeMat = cubeMat;
      this._pulseColor = new THREE.Color(COLOR.orange);

      var rec = this._regComp('cloud', g, 'storage', new THREE.Vector3(0, 15.2, 0), '云存储中心');
      rec.glows.push(glow);
      rec.baseEmissive = 0.18;
    }

    /** 门限密钥层：KS1–KS5 六棱柱基站环网（半径 15，含旋转光环与垂直光柱） */
    _buildKeyRing() {
      this._ksRecs = [];
      this._ksPosLocal = [];
      var bodyGeo = new THREE.CylinderGeometry(1.15, 1.15, 2.8, 6);
      var baseGeo = new THREE.CylinderGeometry(1.75, 2.05, 0.5, 6);
      var torusGeo = new THREE.TorusGeometry(1.55, 0.055, 8, 40);
      var colGeo = new THREE.CylinderGeometry(0.46, 0.46, 5.2, 8, 1, true);
      for (var i = 0; i < 5; i++) {
        var a = (i / 5) * Math.PI * 2;
        var px = Math.cos(a) * 15, pz = Math.sin(a) * 15;
        this._ksPosLocal.push(new THREE.Vector3(px, 0, pz));
        var g = new THREE.Group();
        g.position.set(px, 0, pz);
        var base = new THREE.Mesh(baseGeo, new THREE.MeshStandardMaterial({ color: COLOR.metalDark, metalness: 0.6, roughness: 0.5 }));
        base.position.y = 0.25;
        g.add(base);
        var bodyMat = new THREE.MeshStandardMaterial({ color: COLOR.ksBody, metalness: 0.55, roughness: 0.35, emissive: COLOR.blue, emissiveIntensity: 0.22 });
        var body = new THREE.Mesh(bodyGeo, bodyMat);
        body.position.y = 1.9;
        g.add(body);
        var torus = new THREE.Mesh(torusGeo, new THREE.MeshBasicMaterial({ color: COLOR.cyan, transparent: true, opacity: 0.9, blending: THREE.AdditiveBlending, depthWrite: false }));
        torus.rotation.x = Math.PI / 2;
        torus.position.y = 3.5;
        torus.userData.noPick = true;
        g.add(torus);
        var colMat = new THREE.MeshBasicMaterial({ color: COLOR.blue, transparent: true, opacity: 0.12, blending: THREE.AdditiveBlending, depthWrite: false, side: THREE.DoubleSide });
        var col = new THREE.Mesh(colGeo, colMat);
        col.position.y = 6.0;
        col.userData.noPick = true;
        g.add(col);
        var glow = this._makeGlow(COLOR.cyan, 6.5, 0.55);
        glow.position.y = 3.6;
        g.add(glow);
        var rec = this._regComp('ks' + (i + 1), g, 'key', new THREE.Vector3(0, 5.2, 0), 'KS' + (i + 1));
        rec.spin = torus; rec.bodyMat = bodyMat; rec.colMat = colMat; rec.glowMat = glow.material;
        rec.baseEmissive = 0.22;
        rec.glows.push(glow);
        this._ksRecs.push(rec);
      }
    }

    /** 数据所有者终端（左侧智能体造型：机体 + 发光面屏 + 天线） */
    _buildOwner() {
      var g = new THREE.Group();
      g.position.set(-24, 0, 6);
      var plat = new THREE.Mesh(
        new THREE.CylinderGeometry(2.7, 3.1, 0.42, 24),
        new THREE.MeshStandardMaterial({ color: COLOR.metalDark, metalness: 0.6, roughness: 0.45 })
      );
      plat.position.y = 0.21;
      g.add(plat);
      var bodyMat = new THREE.MeshStandardMaterial({ color: COLOR.metal, metalness: 0.6, roughness: 0.35, emissive: COLOR.cyan, emissiveIntensity: 0.14 });
      var body = new THREE.Mesh(new THREE.BoxGeometry(2.3, 2.7, 1.5), bodyMat);
      body.position.y = 1.85;
      g.add(body);
      var head = new THREE.Mesh(new THREE.SphereGeometry(0.88, 20, 16), bodyMat);
      head.position.y = 3.85;
      g.add(head);
      var visor = new THREE.Mesh(
        new THREE.BoxGeometry(1.15, 0.34, 0.12),
        new THREE.MeshBasicMaterial({ color: COLOR.cyan, transparent: true, opacity: 0.95 })
      );
      visor.position.set(0, 3.95, 0.82);
      visor.userData.noPick = true;
      g.add(visor);
      var ant = new THREE.Mesh(
        new THREE.CylinderGeometry(0.045, 0.045, 1.25, 6),
        new THREE.MeshStandardMaterial({ color: 0x8aa0b8, metalness: 0.7, roughness: 0.3 })
      );
      ant.position.y = 5.15;
      g.add(ant);
      var tip = this._makeGlow(COLOR.cyan, 1.7, 0.9);
      tip.position.y = 5.8;
      g.add(tip);
      // 全息屏幕（倾斜发光面板）
      var scr = new THREE.Mesh(
        new THREE.PlaneGeometry(3.4, 2.1),
        new THREE.MeshBasicMaterial({ color: COLOR.cyan, transparent: true, opacity: 0.14, blending: THREE.AdditiveBlending, depthWrite: false, side: THREE.DoubleSide })
      );
      scr.position.set(0, 3.4, 1.9);
      scr.rotation.x = -0.18;
      scr.userData.noPick = true;
      g.add(scr);
      var glow = this._makeGlow(COLOR.cyan, 8, 0.4);
      glow.position.y = 2.8;
      g.add(glow);
      var rec = this._regComp('owner', g, 'app', new THREE.Vector3(0, 6.6, 0), '所有者终端');
      rec.glows.push(glow, tip);
      rec.baseEmissive = 0.14;
      this._ownerScreen = scr;
    }

    /** TPA 第三方审计雷达（右侧：基座 + 抛物面碟 + 旋转扫描光束） */
    _buildTPA() {
      var g = new THREE.Group();
      g.position.set(24, 0, -4);
      var baseMat = new THREE.MeshStandardMaterial({ color: COLOR.metalDark, metalness: 0.6, roughness: 0.45 });
      var base = new THREE.Mesh(new THREE.CylinderGeometry(2.3, 2.7, 0.55, 24), baseMat);
      base.position.y = 0.28;
      g.add(base);
      var mast = new THREE.Mesh(new THREE.CylinderGeometry(0.34, 0.42, 3.2, 10), baseMat);
      mast.position.y = 2.1;
      g.add(mast);
      // 抛物面碟（LatheGeometry 旋转抛物线）
      var pts = [];
      for (var i = 0; i <= 10; i++) {
        var r = (i / 10) * 2.3;
        pts.push(new THREE.Vector2(r, r * r * 0.3));
      }
      var dishMat = new THREE.MeshStandardMaterial({
        color: COLOR.metal, metalness: 0.7, roughness: 0.28,
        emissive: COLOR.green, emissiveIntensity: 0.2, side: THREE.DoubleSide
      });
      var dish = new THREE.Mesh(new THREE.LatheGeometry(pts, 28), dishMat);
      dish.position.y = 4.1;
      dish.rotation.x = -0.62; // 仰角朝向云存储
      dish.rotation.z = 0.35;
      g.add(dish);
      // 旋转扫描光束（绕 Y 轴的发光平面）
      var pivot = new THREE.Group();
      pivot.position.y = 4.6;
      var beam = new THREE.Mesh(
        new THREE.PlaneGeometry(0.42, 7.2),
        new THREE.MeshBasicMaterial({ color: COLOR.green, transparent: true, opacity: 0.22, blending: THREE.AdditiveBlending, depthWrite: false, side: THREE.DoubleSide })
      );
      beam.position.y = 3.6;
      beam.userData.noPick = true;
      pivot.add(beam);
      g.add(pivot);
      var glow = this._makeGlow(COLOR.green, 7, 0.45);
      glow.position.y = 4.4;
      g.add(glow);
      var rec = this._regComp('tpa', g, 'app', new THREE.Vector3(0, 7.4, 0), 'TPA 审计器');
      rec.glows.push(glow);
      rec.baseEmissive = 0.2;
      this._scanPivot = pivot;
    }

    /** 审计协议层：KS 环形 TLS 光带 + 所有者/TPA 至云的链路 + 常驻环网粒子流 */
    _buildLinks() {
      this._ensureLayers();
      var pg = this._layers.protocol;
      var ringPts = [];
      for (var i = 0; i < 5; i++) ringPts.push(this._ksPosLocal[i].clone().add(new THREE.Vector3(0, 3.5, 0)));
      var ringCurve = new THREE.CatmullRomCurve3(ringPts, true, 'catmullrom', 0.4);
      this._tlsRingMat = new THREE.MeshBasicMaterial({ color: COLOR.cyan, transparent: true, opacity: 0.3, blending: THREE.AdditiveBlending, depthWrite: false });
      var tube = new THREE.Mesh(new THREE.TubeGeometry(ringCurve, 120, 0.05, 6, true), this._tlsRingMat);
      tube.userData.noPick = true;
      pg.add(tube);
      // 所有者 → 云、TPA → 云 静态链路光带
      var ownerP = new THREE.Vector3(-24, 3.2, 6), tpaP = new THREE.Vector3(24, 4.2, -4), cloudP = new THREE.Vector3(0, 7.5, 0);
      var mkTube = function (curve, color, op) {
        var m = new THREE.Mesh(
          new THREE.TubeGeometry(curve, 48, 0.045, 6, false),
          new THREE.MeshBasicMaterial({ color: color, transparent: true, opacity: op, blending: THREE.AdditiveBlending, depthWrite: false })
        );
        m.userData.noPick = true;
        return m;
      };
      pg.add(mkTube(qbez(ownerP, cloudP, 9), COLOR.cyan, 0.2));
      pg.add(mkTube(qbez(tpaP, cloudP, 8), COLOR.orange, 0.2));
      // 常驻环网粒子流（DKG/TLS 心跳意象；爆炸拆解时隐藏）
      this._ambient = new ParticleFlow(this._scene, ringCurve, {
        count: 16, trail: 5, color: COLOR.blue, traverse: 7.5, size: 0.45, map: this._glowTexture()
      });
    }

    /* ------------------------------------------------------------------------
     * 3.3 标签系统（HTML 投影标签 + 爆炸层名标签）
     * ---------------------------------------------------------------------- */

    _buildLabelLayer() {
      var layer = document.createElement('div');
      layer.style.cssText = 'position:absolute;left:0;top:0;right:0;bottom:0;pointer-events:none;overflow:hidden;z-index:4';
      this.container.appendChild(layer);
      this._labelLayer = layer;
      var self = this;
      this._comps.forEach(function (rec) {
        var el = document.createElement('div');
        el.className = 's3d-label';
        el.textContent = rec.shortName;
        layer.appendChild(el);
        rec.labelEl = el;
      });
      // 四个爆炸层名标签（紫色调，随拆解进度淡入）
      this._layerEls = [];
      for (var i = 0; i < LAYER_LABELS.length; i++) {
        var le = document.createElement('div');
        le.className = 's3d-label';
        le.style.borderColor = 'rgba(139,92,246,0.55)';
        le.style.color = '#c9b8ff';
        le.style.fontSize = '12px';
        le.style.opacity = '0';
        le.style.display = 'none';
        le.textContent = LAYER_LABELS[i];
        layer.appendChild(le);
        this._layerEls.push(le);
      }
      // 层名标签的世界坐标锚点（左侧竖排）
      this._layerAnchorX = -31;
      this._layerBaseY = [17.5, 10.5, 4.0, -3.0]; // 应用/协议/密钥/云存储（拆解态高度）
    }

    /** 每帧投影全部标签到屏幕坐标 */
    _updateLabels() {
      var w = this._width, h = this._height;
      var v = this._tmpV1;
      var self = this;
      this._comps.forEach(function (rec) {
        var el = rec.labelEl;
        if (!el) return;
        rec.group.getWorldPosition(v);
        v.add(rec.labelOffset);
        v.project(self._camera);
        if (v.z > 1 || v.z < -1) { el.style.display = 'none'; return; }
        el.style.display = 'block';
        el.style.left = ((v.x * 0.5 + 0.5) * w) + 'px';
        el.style.top = ((-v.y * 0.5 + 0.5) * h) + 'px';
        var hot = rec.hl || self._focusId === rec.id || self._hoverId === rec.id || self._hlSet.has(rec.id);
        if (hot) el.classList.add('hl'); else el.classList.remove('hl');
        if (!rec.ok) { el.textContent = rec.shortName + ' ·故障'; el.style.borderColor = 'rgba(255,59,59,0.7)'; el.style.color = '#ffb4b4'; }
      });
      // 层名标签：拆解进度 > 0.03 时淡入并跟随层高度
      var E = this._explodeT;
      for (var i = 0; i < this._layerEls.length; i++) {
        var le = this._layerEls[i];
        if (E < 0.03) { le.style.display = 'none'; continue; }
        le.style.display = 'block';
        le.style.opacity = String(E);
        v.set(this._layerAnchorX, this._layerBaseY[i] * E + (i === 3 ? 2 : 4), 0);
        v.project(this._camera);
        if (v.z > 1) { le.style.display = 'none'; continue; }
        le.style.left = ((v.x * 0.5 + 0.5) * w) + 'px';
        le.style.top = ((-v.y * 0.5 + 0.5) * h) + 'px';
      }
    }

    /* ------------------------------------------------------------------------
     * 3.5 交互控制（Raycaster 拾取 / 悬停节流 / 点击选中 / 尺寸自适应）
     * ---------------------------------------------------------------------- */

    /** 屏幕坐标 → 部件 id（拾取网格 userData.compId） */
    _pickAt(clientX, clientY) {
      var r = this._dom.getBoundingClientRect();
      this._ndc.set(((clientX - r.left) / r.width) * 2 - 1, -((clientY - r.top) / r.height) * 2 + 1);
      this._raycaster.setFromCamera(this._ndc, this._camera);
      var hits = this._raycaster.intersectObjects(this._pickMeshes, false);
      for (var i = 0; i < hits.length; i++) {
        var id = hits[i].object.userData.compId;
        if (id) return id;
      }
      return null;
    }

    _bindEvents() {
      var self = this;
      // 尺寸自适应
      if (global.ResizeObserver) {
        this._ro = new ResizeObserver(function () { self._resize(); });
        this._ro.observe(this.container);
      }
      this._hResize = function () { self._resize(); };
      global.addEventListener('resize', this._hResize);
      // 点击（区分拖拽：位移 <6px 且时长 <500ms 才算点击）
      this._hDown2 = function (e) { self._downInfo = { x: e.clientX, y: e.clientY, t: performance.now() }; };
      this._hUp2 = function (e) {
        var d = self._downInfo;
        self._downInfo = null;
        if (!d || !self._ready) return;
        if (Math.hypot(e.clientX - d.x, e.clientY - d.y) > 6 || performance.now() - d.t > 500) return;
        var id = self._pickAt(e.clientX, e.clientY);
        self.focus(id);
        if (self.onSelect) self.onSelect(id);
      };
      // 悬停（90ms 节流）
      this._hMove2 = function (e) {
        if (!self._ready) return;
        var now = performance.now();
        if (now - self._lastHover < 90) return;
        self._lastHover = now;
        var id = self._pickAt(e.clientX, e.clientY);
        if (id !== self._hoverId) {
          self._hoverId = id;
          self._dom.style.cursor = id ? 'pointer' : 'grab';
          if (self.onHover) self.onHover(id);
        }
      };
      this._dom.addEventListener('pointerdown', this._hDown2);
      this._dom.addEventListener('pointerup', this._hUp2);
      this._dom.addEventListener('pointermove', this._hMove2);
    }

    _resize() {
      if (!this._renderer || this._disposed) return;
      var w = this.container.clientWidth, h = this.container.clientHeight;
      if (!w || !h || (w === this._width && h === this._height)) return;
      this._width = w; this._height = h;
      this._renderer.setSize(w, h, false);
      this._camera.aspect = w / h;
      this._camera.updateProjectionMatrix();
    }

    /* ------------------------------------------------------------------------
     * 3.4 动画系统（渲染循环）
     * ---------------------------------------------------------------------- */

    _startLoop() {
      var self = this;
      this._lastNow = performance.now();
      function frame(now) {
        if (self._disposed) return;
        self._raf = requestAnimationFrame(frame);
        var dt = Math.min(0.05, (now - self._lastNow) / 1000);
        self._lastNow = now;
        if (document.hidden || !self._ready) return;
        self._tick(dt);
      }
      this._raf = requestAnimationFrame(frame);
    }

    _tick(dt) {
      var self = this;
      this._t += dt;
      var t = this._t;
      // 星空缓慢自转
      if (this._stars) this._stars.rotation.y += dt * 0.004;
      // 机柜 LED 呼吸闪烁
      for (var i = 0; i < this._ledMats.length; i++) {
        this._ledMats[i].opacity = 0.45 + 0.5 * (0.5 + 0.5 * Math.sin(t * 3.1 + i * 1.7));
      }
      // 云存储：数据矩阵旋转浮动 + 核心光环
      if (this._cubeGroup) {
        this._cubeGroup.rotation.y += dt * 0.12;
        this._cubeGroup.position.y = this._cubeBaseY + Math.sin(t * 0.8) * 0.35;
      }
      if (this._cloudHalo) this._cloudHalo.rotation.z += dt * 0.6;
      // KS：光环旋转 + 光柱呼吸
      for (var ki = 0; ki < this._ksRecs.length; ki++) {
        var kr = this._ksRecs[ki];
        if (kr.ok) {
          kr.spin.rotation.z += dt * (0.7 + ki * 0.12);
          kr.colMat.opacity = 0.1 + 0.05 * Math.sin(t * 1.6 + ki);
        }
      }
      // TPA 扫描光束旋转
      if (this._scanPivot) this._scanPivot.rotation.y += dt * 1.35;
      // TLS 环网光带脉动（爆炸拆解时隐藏常驻粒子流）
      if (this._tlsRingMat) this._tlsRingMat.opacity = 0.24 + 0.12 * Math.sin(t * 2);
      if (this._ambient) {
        this._ambient.points.visible = this._explodeT < 0.35;
        if (this._ambient.points.visible) this._ambient.update(dt);
      }
      // 数据立方体脉冲（挑战块高亮 → 橙色渐隐回青色）
      this._tickPulse(dt);
      // 协议粒子流推进与到期回收
      for (var fi = this._activeFlows.length - 1; fi >= 0; fi--) {
        var en = this._activeFlows[fi];
        for (var f = 0; f < en.flows.length; f++) en.flows[f].update(dt);
        if (en.mid && !en.midDone && t >= en.midAt) {
          en.midDone = true;
          try { en.mid(this); } catch (e) { /* 回调异常不影响动画 */ }
        }
        if (t >= en.until) {
          for (var f2 = 0; f2 < en.flows.length; f2++) en.flows[f2].dispose();
          this._activeFlows.splice(fi, 1);
          en.resolve();
        }
      }
      // 部件高亮/脉冲的发光与光晕插值
      this._comps.forEach(function (rec) {
        var hot = rec.pulseUntil > t;
        rec.hl = self._hlSet.has(rec.id) || self._focusId === rec.id || self._hoverId === rec.id;
        var want = rec.baseEmissive + (hot ? 0.7 * (0.6 + 0.4 * Math.sin(t * 9)) : (rec.hl ? 0.5 : 0));
        for (var mi = 0; mi < rec.mats.length; mi++) {
          var m = rec.mats[mi];
          m.emissiveIntensity += (want - m.emissiveIntensity) * Math.min(1, dt * 8);
        }
        var gk = (rec.hl || hot) ? 1.32 : 1;
        rec._glowK += (gk - rec._glowK) * Math.min(1, dt * 7);
        for (var gi = 0; gi < rec.glows.length; gi++) {
          var sp = rec.glows[gi];
          var b = sp.userData.glowBase * rec._glowK;
          sp.scale.set(b, b, 1);
        }
      });
      // 爆炸拆解补间
      if (this._explodeAnim) {
        var a = this._explodeAnim;
        a.t += dt;
        var k = clamp(a.t / a.dur, 0, 1);
        this._explodeT = lerp(a.from, a.to, easeInOutCubic(k));
        if (k >= 1) this._explodeAnim = null;
        this._applyExplode();
      }
      // 相机飞行补间
      if (this._flight) {
        var fl = this._flight;
        fl.t += dt;
        var kf = clamp(fl.t / fl.dur, 0, 1);
        var ef = easeInOutCubic(kf);
        this._ctrl.target.lerpVectors(fl.fromT, fl.toT, ef);
        this._ctrl.radius = lerp(fl.fromR, fl.toR, ef);
        if (kf >= 1) { this._flight = null; this._ctrl.locked = false; }
      }
      this._updateLabels();
      this._ctrl.update();
      this._renderer.render(this._scene, this._camera);
    }

    /** 数据立方体脉冲推进：_pulsed 中实例颜色青→橙→青，_pulseGlow 整体辉光衰减 */
    _tickPulse(dt) {
      var im = this._dataCubes;
      if (!im || !im.instanceColor) return;
      if (this._pulseGlow > 0.01) {
        this._cubeMat.emissiveIntensity = 0.3 + this._pulseGlow * 0.8;
        this._pulseGlow *= Math.pow(0.08, dt);
      } else if (this._cubeMat.emissiveIntensity !== 0.3) {
        this._cubeMat.emissiveIntensity = 0.3;
      }
      if (!this._pulsed.size) return;
      var base = this._cubeBaseColors;
      var col = this._tmpColor;
      var self = this;
      this._pulsed.forEach(function (p, idx) {
        p.t += dt;
        var k = Math.sin(Math.PI * clamp(p.t / p.dur, 0, 1));
        var bi = idx * 3;
        col.setRGB(base[bi], base[bi + 1], base[bi + 2]).lerp(self._pulseColor, k * 0.9);
        im.setColorAt(idx, col);
        if (p.t >= p.dur) {
          col.setRGB(base[bi], base[bi + 1], base[bi + 2]);
          im.setColorAt(idx, col);
          self._pulsed.delete(idx);
        }
      });
      im.instanceColor.needsUpdate = true;
    }

    /** 按 _explodeT 施加四层垂直位移 */
    _applyExplode() {
      var E = this._explodeT;
      this._layers.app.position.y = 12 * E;
      this._layers.protocol.position.y = 4.5 * E;
      this._layers.key.position.y = -3 * E;
      this._layers.storage.position.y = -9 * E;
    }

    /* ------------------------------------------------------------------------
     * 3.6 公开 API
     * ---------------------------------------------------------------------- */

    /** 四层爆炸拆解 / 合拢（1.1s 缓动） */
    setExploded(on) {
      if (!this._ready || this._disposed) return;
      var to = on ? 1 : 0;
      if (Math.abs(this._explodeT - to) < 0.001 && !this._explodeAnim) return;
      this._explodeAnim = { from: this._explodeT, to: to, t: 0, dur: 1.1 };
    }

    /** 相机平滑飞行聚焦部件；null 复位默认全景视角 */
    focus(id) {
      if (!this._ready || this._disposed) return;
      var toT, toR;
      if (id == null || !this._comps.has(id)) {
        toT = new THREE.Vector3(0, 3.5, 0);
        toR = 46;
        this._focusId = null;
      } else {
        var rec = this._comps.get(id);
        toT = rec.group.getWorldPosition(new THREE.Vector3()).add(rec.labelOffset.clone().multiplyScalar(0.4));
        toR = id === 'cloud' ? 26 : 15;
        this._focusId = id;
      }
      this._flight = { fromT: this._ctrl.target.clone(), toT: toT, fromR: this._ctrl.radius, toR: toR, t: 0, dur: 0.9 };
      this._ctrl.locked = true;
      this._ctrl.vTheta = 0; this._ctrl.vPhi = 0;
    }

    /** 外部高亮开关（部件清单悬停联动） */
    highlight(id, on) {
      if (!this._ready || this._disposed || !id) return;
      if (on) this._hlSet.add(id); else this._hlSet.delete(id);
    }

    /** 当前各部件世界坐标锚点（粒子流路径端点） */
    _anchors() {
      var A = { ks: [] };
      var up = new THREE.Vector3();
      A.cloud = this._comps.get('cloud').group.getWorldPosition(new THREE.Vector3()).add(up.set(0, 8, 0).clone());
      A.owner = this._comps.get('owner').group.getWorldPosition(new THREE.Vector3()).add(new THREE.Vector3(0, 3.4, 0));
      A.tpa = this._comps.get('tpa').group.getWorldPosition(new THREE.Vector3()).add(new THREE.Vector3(0, 4.2, 0));
      for (var i = 0; i < this._ksRecs.length; i++) {
        A.ks.push(this._ksRecs[i].group.getWorldPosition(new THREE.Vector3()).add(new THREE.Vector3(0, 3.2, 0)));
      }
      return A;
    }

    /** 播放一步协议粒子流；返回 Promise（dur 秒后 resolve） */
    playFlow(step) {
      var self = this;
      return new Promise(function (resolve) {
        if (!self._ready || self._disposed) { resolve(); return; }
        var cfg = FLOW_STEPS[step];
        if (!cfg) { resolve(); return; }
        var A;
        try { A = self._anchors(); } catch (e) { resolve(); return; }
        var paths = cfg.paths(A);
        var flows = [];
        for (var i = 0; i < paths.length; i++) {
          var p = paths[i];
          flows.push(new ParticleFlow(self._scene, p.curve, {
            count: p.count, trail: p.trail || 6, color: p.color, colors: p.colors,
            traverse: p.traverse, size: p.size || 0.55, map: self._glowTexture()
          }));
        }
        var pulses = cfg.pulse || [];
        for (var j = 0; j < pulses.length; j++) {
          var rec = self._comps.get(pulses[j]);
          if (rec) rec.pulseUntil = self._t + cfg.dur;
        }
        self._activeFlows.push({
          flows: flows, until: self._t + cfg.dur, resolve: resolve,
          mid: cfg.mid || null, midAt: self._t + cfg.dur * 0.45, midDone: false
        });
      });
    }

    /** 立即停止全部粒子流（Promise 即刻 resolve） */
    stopFlow() {
      for (var i = 0; i < this._activeFlows.length; i++) {
        var en = this._activeFlows[i];
        for (var f = 0; f < en.flows.length; f++) en.flows[f].dispose();
        en.resolve();
      }
      this._activeFlows = [];
      this._comps.forEach(function (rec) { rec.pulseUntil = 0; });
    }

    /** KS 在线状态：false 的节点变红、光环停转、标签标"故障" */
    setKSStatus(arr) {
      if (!this._ready || this._disposed || !arr) return;
      for (var i = 0; i < this._ksRecs.length; i++) {
        var rec = this._ksRecs[i];
        var ok = arr[i] !== false;
        if (ok === rec.ok) continue;
        rec.ok = ok;
        if (ok) {
          rec.bodyMat.emissive.setHex(COLOR.blue);
          rec.glowMat.color.setHex(COLOR.cyan);
          rec.spin.visible = true;
          rec.labelEl.style.borderColor = '';
          rec.labelEl.style.color = '';
        } else {
          rec.bodyMat.emissive.setHex(COLOR.red);
          rec.bodyMat.emissiveIntensity = 0.8;
          rec.glowMat.color.setHex(COLOR.red);
          rec.spin.visible = false;
          rec.colMat.opacity = 0.03;
        }
        if (rec.labelEl) rec.labelEl.textContent = ok ? rec.shortName : rec.shortName + ' ·故障';
      }
    }

    /** 云存储数据矩阵脉冲（挑战块高亮），intensity ∈ [0,1] */
    pulseStorage(v) {
      if (!this._ready || this._disposed || !this._dataCubes) return;
      v = clamp(Number(v) || 0, 0, 1);
      this._pulseGlow = Math.max(this._pulseGlow, v);
      var count = Math.round(v * 44);
      for (var i = 0; i < count; i++) {
        var idx = Math.floor(Math.random() * this._cubeCount);
        if (!this._pulsed.has(idx)) this._pulsed.set(idx, { t: 0, dur: rand(0.7, 1.5) });
      }
    }

    /** 释放全部资源（渲染循环 / 事件 / GPU / DOM），幂等 */
    dispose() {
      if (this._disposed) return;
      this._disposed = true;
      if (this._raf) cancelAnimationFrame(this._raf);
      try { this.stopFlow(); } catch (e) { /* 忽略 */ }
      if (this._ambient) { try { this._ambient.dispose(); } catch (e) { } this._ambient = null; }
      if (this._ctrl) this._ctrl.dispose();
      if (this._ro) this._ro.disconnect();
      if (global.removeEventListener && this._hResize) global.removeEventListener('resize', this._hResize);
      if (this._dom) {
        this._dom.removeEventListener('pointerdown', this._hDown2);
        this._dom.removeEventListener('pointerup', this._hUp2);
        this._dom.removeEventListener('pointermove', this._hMove2);
      }
      if (this._scene) {
        var self = this;
        this._scene.traverse(function (o) {
          if (o.geometry) o.geometry.dispose();
          if (o.material) {
            var mats = Array.isArray(o.material) ? o.material : [o.material];
            for (var i = 0; i < mats.length; i++) {
              if (mats[i].map && mats[i].map.dispose && !self._textures.has(mats[i].map.uuid)) mats[i].map.dispose();
              mats[i].dispose();
            }
          }
        });
      }
      this._textures.forEach(function (tex) { tex.dispose(); });
      this._textures.clear();
      if (this._renderer) { this._renderer.dispose(); this._renderer.forceContextLoss && this._renderer.forceContextLoss(); }
      if (this._labelLayer && this._labelLayer.parentNode) this._labelLayer.parentNode.removeChild(this._labelLayer);
      if (this._dom && this._dom.parentNode) this._dom.parentNode.removeChild(this._dom);
      this._comps.clear();
      this._pickMeshes = [];
      this._ksRecs = [];
      this._pulsed.clear();
    }
  }

  /* ==========================================================================
   * 导出
   * ======================================================================== */

  global.OverviewScene = OverviewScene;
})(typeof window !== 'undefined' ? window : this);