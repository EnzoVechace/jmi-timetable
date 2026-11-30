/* 海事课表 - 前端界面逻辑（v1.2 轻量化重写）
   性能要点：
   1) 网格只建「课程块」，格线 / 今日列用零 DOM 的 CSS 图层，省掉 80+ 空 div
   2) 每分钟的刷新只更新「正在进行/已结束」状态和顶部文字，不重建 DOM
   3) 只在换周、换页、同步完成时做整表渲染
*/
(function () {
  var ROW = 62;      // 每节行高，与 style.css 的 --row 一致
  var HEAD = 34;     // 表头行高
  var GUT = 34;      // 左侧节次列宽（放得下"1-2 / 08:15 / 09:45"三行）

  var S = {
    settings: {},
    courses: [],
    sectionStart: [],
    sectionEnd: [],
    viewWeek: 0,
    serverWeek: 0,
    renderedWeek: -1,
    todayKey: ''
  };

  var PALETTE = [
    '#4E7CF0', '#7C6BF0', '#3FA79B', '#D9825A', '#D96A83',
    '#4C9BDD', '#5FAE6A', '#B87FD1', '#7B879C', '#C9963C'
  ];

  function $(id) { return document.getElementById(id); }
  function pad(n) { return n < 10 ? '0' + n : '' + n; }

  function isoDay(d) { var w = d.getDay(); return w === 0 ? 7 : w; }
  function parseDate(s) {
    if (!s) return null;
    var p = String(s).split('-');
    if (p.length < 3) return null;
    return new Date(+p[0], +p[1] - 1, +p[2]);
  }
  function addDays(d, n) {
    var r = new Date(d.getTime());
    r.setDate(r.getDate() + n);
    return r;
  }
  function toISO(d) { return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()); }
  function md(d) { return (d.getMonth() + 1) + '/' + d.getDate(); }

  function currentWeek() {
    var w1 = parseDate(S.settings.week1);
    if (!w1) return S.serverWeek || 1;
    var t = new Date();
    t.setHours(0, 0, 0, 0);
    var diff = Math.floor((t.getTime() - w1.getTime()) / 604800000);
    var w = diff + 1;
    return w < 1 ? 1 : w;
  }

  function weekStartDate(w) {
    var w1 = parseDate(S.settings.week1);
    if (!w1) return null;
    return addDays(w1, (w - 1) * 7);
  }

  function week1From(n) {
    var d = new Date();
    d.setHours(0, 0, 0, 0);
    d.setDate(d.getDate() - (isoDay(d) - 1));
    d.setDate(d.getDate() - (n - 1) * 7);
    return toISO(d);
  }

  function colorFor(name) {
    var h = 0;
    for (var i = 0; i < (name || '').length; i++) h = (h * 31 + name.charCodeAt(i)) & 0x7fffffff;
    return PALETTE[h % PALETTE.length];
  }

  /** 课表格子里位置很窄，"至德楼 E306" 这类只留房间号 */
  function shortRoom(r) {
    if (!r) return '';
    var parts = String(r).split(/\s+/);
    if (parts.length > 1) {
      var last = parts[parts.length - 1];
      if (last.length <= 8) return last;
    }
    return String(r);
  }

  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"]/g, function (m) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[m];
    });
  }

  /* ---------- 原生桥 ---------- */
  function nativeCall(fn, arg) {
    try {
      if (!window.Native || !window.Native[fn]) return null;
      return arg === undefined ? window.Native[fn]() : window.Native[fn](arg);
    } catch (e) { return null; }
  }

  var toastTimer = null;
  function toast(msg) {
    var t = $('toast');
    if (!t) return;
    t.textContent = msg;
    t.classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { t.classList.add('hidden'); }, 2400);
  }
  window.toastJs = toast;

  /* ---------- 状态 ---------- */
  function loadState() {
    var raw = nativeCall('getState');
    if (!raw) return;
    var o;
    try { o = JSON.parse(raw); } catch (e) { return; }
    S.settings = o.settings || {};
    S.courses = o.courses || [];
    S.sectionStart = o.sectionStart || [];
    S.sectionEnd = o.sectionEnd || [];
    // 原生没给时间（旧版本或异常）时，用学校默认作息兜底
    if (!S.sectionStart[1] || !S.sectionEnd[2]) {
      for (var dk = 1; dk <= 6; dk++) setBlockTimes(dk, DEFAULT_BLOCKS[dk - 1][0], DEFAULT_BLOCKS[dk - 1][1]);
    }
    S.serverWeek = o.serverWeek || 0;
    if (!S.viewWeek) S.viewWeek = currentWeek();
    renderAll();
    bindSettings();
    refreshLoginHint();
  }

  window.refreshFromNative = function () {
    S.viewWeek = 0;
    S.renderedWeek = -1;
    loadState();
  };

  /** 回前台时只重读数据，保留正在看的周次 */
  window.reloadState = function () {
    S.renderedWeek = -1;
    loadState();
  };

  /** 会话失效提示条：原生探测到掉线就亮出来，不用等用户点同步才发现 */
  function refreshLoginHint() {
    var st = S.settings || {};
    var el = $('loginHint');
    if (!el) return;
    var dead = (st.dead === '1' || st.dead === 1 || st.dead === true);
    if (dead && st.loggedOnce && !S.syncing) el.classList.remove('hidden');
    else el.classList.add('hidden');
  }

  window.showLoginHint = function () {
    var st = S.settings || {};
    st.dead = '1';
    S.settings = st;
    refreshLoginHint();
  };

  function applyTheme() {
    var dark = false;
    try {
      dark = !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);
    } catch (e) { }
    nativeCall('setTheme', dark ? '1' : '0');
  }

  window.__onNative = function (json) {
    var o;
    try { o = JSON.parse(json); } catch (e) { return; }
    if (o.type === 'sync') {
      setSyncing(false);
      if (o.needLogin) {
        // 先把原因说清楚（比如教务系统原话），再拉起登录页
        if (S.settings) S.settings.dead = '1';
        refreshLoginHint();
        toast(o.message || ((S.settings && S.settings.loggedOnce) ? '登录已失效，请重新登录' : '请先登录教务系统（只需一次）'));
        setTimeout(function () { nativeCall('login'); }, 900);
        return;
      }
      if (!o.ok) { toast(o.message || '同步失败'); return; }
      if (o.silent) {
        // 回到前台自动抓的一次：不打扰，只把数据刷新过来
        S.renderedWeek = -1;
        loadState();
        return;
      }
      if (o.changes && o.changes.length) toast('课表有 ' + o.changes.length + ' 处变动：' + o.changes[0]);
      else toast(o.message || '已同步');
      S.viewWeek = 0;
      S.renderedWeek = -1;
      loadState();
    } else if (o.type === 'raw') {
      toast(o.message || '已导出');
    }
  };

  /* ---------- 渲染 ---------- */
  function renderAll() {
    renderHeader();
    renderGrid();
    renderToday(true);
    renderMine();
    updateWeekHint();
  }

  function renderHeader() {
    var cw = currentWeek();
    var v = S.viewWeek || cw;
    $('weekNo').textContent = v;
    var chip = $('weekChip');
    chip.textContent = (v === cw) ? '本周' : ('第 ' + v + ' 周');
    $('termLabel').textContent = S.settings.termLabel || '未同步';

    var ws = weekStartDate(v);
    var lab = $('weekLabel');
    if (ws) {
      var we = addDays(ws, 6);
      lab.innerHTML = '<b>' + (v === cw ? '本周' : '第 ' + v + ' 周') + '</b>' +
        '<span>' + md(ws) + ' – ' + md(we) + '</span>';
    } else {
      lab.innerHTML = '<b>' + (v === cw ? '本周' : '第 ' + v + ' 周') + '</b><span>未校准开学日期</span>';
    }
  }

  function maxSection() {
    var m = 10;
    for (var i = 0; i < S.courses.length; i++) {
      var s2 = S.courses[i].s2 || 0;
      if (s2 > m) m = s2;
    }
    return Math.min(m, 12);
  }

  /** 两节一块：1-2、3-4 …（最大的那节是单数时，最后一块只含一节） */
  function sectionBlocks(maxS) {
    var out = [], s = 1;
    while (s <= maxS) {
      var e = Math.min(s + 1, maxS);
      out.push({ s1: s, s2: e });
      s += 2;
    }
    return out;
  }

  function hhmm(min) {
    if (min == null || isNaN(min)) return '';
    var m = Math.round(min);
    if (m < 0) m = 0;
    return pad(Math.floor(m / 60)) + ':' + pad(m % 60);
  }

  /** 节次列太窄，"08:15" 写成 "8:15" */
  function shortHM(s) {
    return String(s || '').replace(/^0/, '');
  }

  /** 默认作息（和 Java 侧 DEFAULT_START/END 一致） */
  var DEFAULT_BLOCKS = [
    ['08:15', '09:45'], ['10:05', '11:35'], ['13:40', '15:10'],
    ['15:20', '16:50'], ['18:30', '20:00'], ['20:10', '21:40']
  ];

  /** 把两节一块的起止时间摊到每小节上（块内对半分） */
  function setBlockTimes(k, startStr, endStr) {
    var a = parseHM(startStr), b = parseHM(endStr);
    if (a == null || b == null || b <= a) return false;
    var s1 = k * 2 - 1;
    var len = (b - a) / 2;
    for (var i = 0; i < 2; i++) {
      S.sectionStart[s1 + i] = hhmm(a + i * len);
      S.sectionEnd[s1 + i] = hhmm(a + (i + 1) * len);
    }
    return true;
  }

  function saveSectionTimes() {
    var st = [], en = [];
    for (var i = 0; i <= 12; i++) {
      var a = parseHM(S.sectionStart[i]), b = parseHM(S.sectionEnd[i]);
      st.push(a == null ? 0 : a);
      en.push(b == null ? 0 : b);
    }
    nativeCall('setSectionTimes', JSON.stringify({ start: st, end: en }));
  }

  var gridBuilt = false;

  function renderGrid() {
    var g = $('timetable');
    flowReset();
    var cw = currentWeek();
    var view = S.viewWeek || cw;
    var cw2 = view;

    if (!S.courses.length) {
      g.innerHTML = '';
      g.style.display = 'none';
      $('gridEmpty').classList.remove('hidden');
      $('gridLines').style.display = 'none';
      $('todayCol').classList.add('hidden');
      S.renderedWeek = cw2;
      return;
    }
    $('gridEmpty').classList.add('hidden');
    g.style.display = 'grid';

    var maxS = maxSection();
    g.style.gridTemplateRows = HEAD + 'px repeat(' + maxS + ',' + ROW + 'px)';

    var frag = document.createDocumentFragment();

    // 表头：左上角空白 + 7 天
    var corner = document.createElement('div');
    corner.className = 'corner';
    frag.appendChild(corner);

    var ws = weekStartDate(view);
    var td = isoDay(new Date());
    var names = ['一', '二', '三', '四', '五', '六', '日'];
    for (var d = 1; d <= 7; d++) {
      var h = document.createElement('div');
      h.className = 'day-head' + (view === cw && d === td ? ' today' : '');
      h.innerHTML = '周' + names[d - 1] + '<span class="sub">' +
        (ws ? md(addDays(ws, d - 1)) : '&nbsp;') + '</span>';
      h.style.gridColumn = String(d + 1);
      h.style.gridRow = '1';
      frag.appendChild(h);
    }

    // 节次列：两节一格，写"1-2 / 上课 / 下课"
    var blocks = sectionBlocks(maxS);
    for (var bi = 0; bi < blocks.length; bi++) {
      var bk = blocks[bi];
      var sc = document.createElement('div');
      sc.className = 'sect';
      sc.innerHTML = '<b>' + (bk.s2 > bk.s1 ? bk.s1 + '-' + bk.s2 : bk.s1) + '</b>' +
        '<span>' + shortHM(S.sectionStart[bk.s1]) + '</span>' +
        '<span>' + shortHM(S.sectionEnd[bk.s2]) + '</span>';
      sc.style.gridColumn = '1';
      sc.style.gridRow = String(bk.s1 + 1) + ' / span ' + (bk.s2 - bk.s1 + 1);
      frag.appendChild(sc);
    }

    // 课程块（同一格多门课只画第一门 + ×N）
    var slots = {};
    var key, c, i;
    for (i = 0; i < S.courses.length; i++) {
      c = S.courses[i];
      if (!c.day || !c.s1) continue;
      if (c.weeks && c.weeks.length && c.weeks.indexOf(view) < 0) continue;
      var s1 = Math.max(1, Math.min(maxS, c.s1));
      var s2 = Math.max(s1, Math.min(maxS, c.s2 || s1));
      key = c.day + '_' + s1 + '_' + s2;
      if (!slots[key]) slots[key] = [];
      slots[key].push(c);
    }

    var shown = 0;
    Object.keys(slots).forEach(function (k) {
      var list = slots[k];
      var first = list[0];
      var a = Math.max(1, Math.min(maxS, first.s1));
      var b = Math.max(a, Math.min(maxS, first.s2 || first.s1));

      var el = document.createElement('div');
      el.className = 'course';
      el.style.gridRow = (a + 1) + ' / span ' + (b - a + 1);
      el.style.gridColumn = String(first.day + 1);
      el.style.background = colorFor(first.name || '?');
      el.style.padding = (b - a + 1) > 1 ? '7px 5px 5px' : '5px';
      el.innerHTML = '<div class="cn">' + esc(first.name || '') + '</div>' +
        (first.room ? '<div class="cr">' + esc(shortRoom(first.room)) + '</div>' : '') +
        (list.length > 1 ? '<span class="badge">×' + list.length + '</span>' : '');
      try {
        el.firstChild.style.webkitLineClamp = (b - a + 1) >= 2 ? '4' : '2';
      } catch (e) { }
      (function (lst, one) {
        el.onclick = function () {
          if (lst.length > 1) showDetailMulti(lst); else showDetail(one);
        };
      })(list, first);
      frag.appendChild(el);
      shown++;
    });

    g.innerHTML = '';
    g.appendChild(frag);

    // 格线与今日列（零内容 DOM）
    var lines = $('gridLines');
    lines.style.display = 'block';
    lines.style.height = (maxS * ROW) + 'px';

    var col = $('todayCol');
    if (view === cw) {
      var wrap = g.parentNode;
      var total = wrap.clientWidth - 12 - GUT;
      var wcol = total / 7;
      col.style.left = (6 + GUT + (td - 1) * wcol) + 'px';
      col.style.width = wcol + 'px';
      col.style.height = (maxS * ROW) + 'px';
      col.classList.remove('hidden');
    } else {
      col.classList.add('hidden');
    }

    S.renderedWeek = view;
  }

  /* ---------- 详情 ---------- */
  function showDetail(c) {
    $('sheetBody').innerHTML = detailHtml(c);
    $('sheetMask').classList.remove('hidden');
  }

  function showDetailMulti(list) {
    var html = '<h3>同一时段 ' + list.length + ' 门课</h3>';
    for (var i = 0; i < list.length; i++) {
      html += '<div class="multi">' + detailHtml(list[i], true) + '</div>';
    }
    $('sheetBody').innerHTML = html;
    $('sheetMask').classList.remove('hidden');
  }

  function detailHtml(c, noTitle) {
    var curW = currentWeek();
    var html = noTitle ? '' : '<h3>' + esc(c.name || '课程') + '</h3>';
    var rows = [
      ['教师', c.teacher || '—'],
      ['教室', c.room || '—'],
      ['时间', '周' + '一二三四五六日'[c.day - 1] + ' 第' + c.s1 + (c.s2 > c.s1 ? '-' + c.s2 : '') + ' 节' +
        (S.sectionStart[c.s1] ? '（' + S.sectionStart[c.s1] + ' 开始）' : '')]
    ];
    for (var i = 0; i < rows.length; i++) {
      html += '<div class="kv"><div class="kk">' + rows[i][0] + '</div><div class="vv">' + esc(rows[i][1]) + '</div></div>';
    }
    var weeks = c.weeks || [];
    if (weeks.length && weeks.length < 26) {
      html += '<div class="kk" style="color:var(--ink3);font-size:12.5px;margin-top:16px">上课周次</div><div class="weeks-wrap">';
      for (var w = 1; w <= 24; w++) {
        if (weeks.indexOf(w) < 0) continue;
        html += '<span class="wchip' + (w === curW ? ' cur' : '') + '">' + w + '</span>';
      }
      html += '</div>';
    }
    return html;
  }

  /* ---------- 今日 ---------- */
  function renderToday(full) {
    var now = new Date();
    var td = isoDay(now);
    var cw = currentWeek();
    $('todayDate').textContent = (now.getMonth() + 1) + '月' + now.getDate() + '日 · 周' + '一二三四五六日'[td - 1];

    var list = S.courses.filter(function (c) {
      if (c.day !== td) return false;
      if (c.weeks && c.weeks.length && c.weeks.indexOf(cw) < 0) return false;
      return true;
    }).sort(function (a, b) { return a.s1 - b.s1; });

    var box = $('todayList');
    var key = list.length + '@' + cw + '@' + td;
    if (full || key !== S.todayKey) {
      S.todayKey = key;
      if (!list.length) {
        box.innerHTML = '<div class="tempty">今天没有课<br>好好休息 ~</div>';
        $('todayTip').textContent = '第 ' + cw + ' 周 · 无课';
        return;
      }
      var html = '';
      for (var i = 0; i < list.length; i++) {
        var c = list[i];
        var st = S.sectionStart[c.s1] || '';
        var en = S.sectionEnd[c.s2 || c.s1] || '';
        html += '<div class="tcard" data-a="' + (parseHM(st) == null ? -1 : parseHM(st)) + '" data-b="' + (parseHM(en) == null ? -1 : parseHM(en)) + '">' +
          '<div class="bar" style="background:' + colorFor(c.name) + '"></div>' +
          '<div class="tm">' + esc(st) + '<br>' + esc(en) + '</div>' +
          '<div class="main"><div class="nm">' + esc(c.name || '') + '</div>' +
          '<div class="meta">第' + c.s1 + (c.s2 > c.s1 ? '-' + c.s2 : '') + ' 节' +
          (c.room ? ' · ' + esc(c.room) : '') + (c.teacher ? ' · ' + esc(c.teacher) : '') + '</div></div></div>';
      }
      box.innerHTML = html;
    }
    markTodayNow(list, cw);
  }

  /** 只切 class + 改一行文字，不重建 DOM */
  function markTodayNow(list, cw) {
    var now = new Date();
    var minutes = now.getHours() * 60 + now.getMinutes();
    var cards = $('todayList').querySelectorAll('.tcard');
    var next = null;
    for (var i = 0; i < cards.length; i++) {
      var a = +cards[i].getAttribute('data-a');
      var b = +cards[i].getAttribute('data-b');
      cards[i].classList.remove('now', 'done');
      if (a >= 0 && b >= 0) {
        if (minutes > b) cards[i].classList.add('done');
        else if (minutes >= a && minutes <= b) cards[i].classList.add('now');
      }
      if (next === null && a >= 0 && minutes < a) next = i;
    }
    var tip = $('todayTip');
    if (!list.length) return;
    if (next !== null) {
      var c = list[next];
      tip.textContent = '下一节 ' + (S.sectionStart[c.s1] || '') + ' · ' + c.name +
        (c.room ? ' · ' + c.room : '');
    } else {
      tip.textContent = '第 ' + cw + ' 周 · 今天的课都上完啦';
    }
  }

  function parseHM(s) {
    if (!s) return null;
    var p = String(s).split(':');
    if (p.length < 2) return null;
    return (+p[0]) * 60 + (+p[1]);
  }

  /* ---------- 我的 ---------- */
  function renderMine() {
    var st = S.settings || {};
    $('accountVal').textContent = st.account ? st.account : '未登录';
    $('termVal').textContent = st.termLabel || '—';
    $('lastSyncVal').textContent = st.lastSyncText || '—';
    buildTimeRows();
  }

  /** 「我的」页的上下课时间编辑行：两节一块，6 块 */
  function buildTimeRows() {
    var box = $('timeRows');
    if (!box) return;
    var html = '';
    for (var k = 1; k <= 6; k++) {
      var s1 = k * 2 - 1, s2 = k * 2;
      var a = S.sectionStart[s1] || '', b = S.sectionEnd[s2] || '';
      html += '<div class="row"><div class="k">第' + s1 + '-' + s2 + '节</div>' +
        '<div class="tv">' +
        '<input type="time" class="date-input t-in" data-k="' + k + '" data-f="s" value="' + a + '">' +
        '<span class="tv-dash">—</span>' +
        '<input type="time" class="date-input t-in" data-k="' + k + '" data-f="e" value="' + b + '">' +
        '</div></div>';
    }
    box.innerHTML = html;
  }

  function onTimeEdit(e) {
    var t = e.target;
    if (!t || !t.getAttribute || !t.getAttribute('data-k')) return;
    var k = +t.getAttribute('data-k');
    var s1 = k * 2 - 1, s2 = k * 2;
    var inpS = $('timeRows').querySelector('.t-in[data-k="' + k + '"][data-f="s"]');
    var inpE = $('timeRows').querySelector('.t-in[data-k="' + k + '"][data-f="e"]');
    if (!inpS || !inpE) return;
    if (!setBlockTimes(k, inpS.value, inpE.value)) {
      toast('下课时间要晚于上课时间');
      buildTimeRows();
      return;
    }
    saveSectionTimes();
    renderGrid();
    renderToday(true);
    buildTimeRows();
    toast('已保存：第' + s1 + '-' + s2 + '节 ' + (S.sectionStart[s1] || '') + ' – ' + (S.sectionEnd[s2] || ''));
  }

  function resetTimes() {
    for (var k = 1; k <= 6; k++) setBlockTimes(k, DEFAULT_BLOCKS[k - 1][0], DEFAULT_BLOCKS[k - 1][1]);
    saveSectionTimes();
    renderGrid();
    renderToday(true);
    buildTimeRows();
    toast('已恢复默认作息');
  }

  function bindSettings() {
    var st = S.settings || {};
    $('autoSync').checked = !!st.autoSync;
    $('notifyChange').checked = !!st.notifyChange;
    $('remindBefore').value = String(st.remindBefore === undefined ? 15 : st.remindBefore);
    if (st.week1) $('week1Input').value = st.week1;
    var cwIn = $('curWeekInput');
    if (cwIn) cwIn.value = st.week1 ? String(currentWeek()) : '';

    var box = $('timeRows');
    if (box && !box.__timeBound) {
      box.__timeBound = true;
      box.addEventListener('change', onTimeEdit);
    }
    buildTimeRows();
  }

  function updateWeekHint() {
    var h = $('weekHint');
    if (!h) return;
    if (S.settings && S.settings.week1) h.classList.add('hidden');
    else h.classList.remove('hidden');
  }

  /* ---------- 交互 ---------- */
  function setSyncing(v) {
    var b = $('btnSync');
    if (!b) return;
    b.classList.toggle('spin', !!v);
    b.disabled = !!v;
  }

  function switchTab(name) {
    var tabs = document.querySelectorAll('.tab');
    for (var i = 0; i < tabs.length; i++) tabs[i].classList.toggle('active', tabs[i].getAttribute('data-tab') === name);
    var pages = ['grid', 'today', 'mine'];
    for (var j = 0; j < pages.length; j++) $('page-' + pages[j]).classList.toggle('hidden', pages[j] !== name);
    if (name === 'today') renderToday(true);
    if (name === 'mine') renderMine();
  }

  Array.prototype.forEach.call(document.querySelectorAll('.tab'), function (t) {
    t.onclick = function () { switchTab(t.getAttribute('data-tab')); };
  });

  $('btnSync').onclick = function () { setSyncing(true); nativeCall('sync'); };
  $('btnLogin').onclick = function () { nativeCall('login'); };

  /* ---------- 换周过渡（跟手拖动 + 流水式流入） ---------- */
  var flowWrap = null, flowTimer = null;

  function flowEl() {
    if (!flowWrap) flowWrap = document.querySelector('.grid-wrap');
    return flowWrap;
  }

  /** x: 水平位移(px)；op: 透明度；ms: 过渡时长(0=立即) */
  function flowTo(x, op, ms) {
    var w = flowEl();
    if (!w) return;
    w.style.transition = ms > 0
      ? 'transform ' + ms + 'ms cubic-bezier(.2,.8,.25,1), opacity ' + ms + 'ms ease-out'
      : 'none';
    w.style.transform = 'translate3d(' + x + 'px,0,0)';
    w.style.opacity = (op === null || op === undefined) ? '' : op;
  }

  function flowReset() {
    var w = flowEl();
    if (!w) return;
    w.style.transition = 'none';
    w.style.transform = 'translate3d(0,0,0)';
    w.style.opacity = '';
  }

  /** 新一周从一侧"流"进画面：dir=1 从右侧来，dir=-1 从左侧来 */
  function flowIn(dir, startPx) {
    var start = (startPx === undefined || startPx === null) ? 34 : Math.abs(startPx);
    flowTo(dir > 0 ? start : -start, 0.35, 0);
    requestAnimationFrame(function () {
      requestAnimationFrame(function () { flowTo(0, 1, 340); });
    });
    clearTimeout(flowTimer);
    flowTimer = setTimeout(flowReset, 360);
  }

  function flowLabel() {
    var l = $('weekLabel'), n = $('weekNo');
    if (l) { l.classList.remove('flow'); void l.offsetWidth; l.classList.add('flow'); }
    if (n) { n.classList.remove('flow'); void n.offsetWidth; n.classList.add('flow'); }
  }

  function switchWeek(dir, dragPx) {
    var cw = currentWeek();
    var cur = S.viewWeek || cw;
    var next = Math.max(1, Math.min(30, cur + dir));
    if (next === cur) {
      // 已经到头：轻推一下再回弹，像水撞到容器壁
      flowTo(dir > 0 ? -14 : 14, 1, 0);
      requestAnimationFrame(function () {
        requestAnimationFrame(function () { flowTo(0, 1, 280); });
      });
      clearTimeout(flowTimer);
      flowTimer = setTimeout(flowReset, 300);
      return;
    }
    S.viewWeek = next;
    renderHeader();
    renderGrid();
    renderToday(true);
    $('page-grid').scrollTop = 0;
    flowIn(dir, dragPx === undefined ? null : Math.min(Math.abs(dragPx) * 0.5 + 14, 64));
    flowLabel();
  }

  $('prevWeek').onclick = function () { switchWeek(-1); };
  $('nextWeek').onclick = function () { switchWeek(1); };

  // 左右滑动换周：跟手位移，松手顺势流入
  (function () {
    var sx = 0, sy = 0, dx = 0, dir0 = 0;
    var tracking = false, horizontal = false;
    var page = $('page-grid');

    page.addEventListener('touchstart', function (e) {
      if (e.touches.length !== 1) { tracking = false; return; }
      sx = e.touches[0].clientX;
      sy = e.touches[0].clientY;
      dx = 0;
      tracking = true;
      horizontal = false;
    }, { passive: true });

    page.addEventListener('touchmove', function (e) {
      if (!tracking) return;
      var t = e.touches[0];
      var mx = t.clientX - sx, my = t.clientY - sy;
      if (!horizontal) {
        if (Math.abs(mx) < 8) return;                       // 还没拉出方向
        if (Math.abs(my) > Math.abs(mx) * 1.2) { tracking = false; return; }  // 竖着滑 = 滚动，不管
        horizontal = true;
        dx = mx; dir0 = mx < 0 ? 1 : -1;
        clearTimeout(flowTimer);
        flowTo(dx * 0.42, 1 - Math.min(Math.abs(dx) * 0.0016, 0.28), 0);
        return;
      }
      dx = mx;
      var off = Math.max(-92, Math.min(92, dx * 0.42));
      flowTo(off, 1 - Math.min(Math.abs(dx) * 0.0016, 0.28), 0);
    }, { passive: true });

    page.addEventListener('touchend', function (e) {
      if (!tracking) return;
      tracking = false;
      if (!horizontal) return;
      horizontal = false;
      if (Math.abs(dx) >= 52) {
        switchWeek(dir0, Math.abs(dx));
      } else {
        // 没拉够：顺滑回到原位
        flowTo(0, 1, 260);
        clearTimeout(flowTimer);
        flowTimer = setTimeout(flowReset, 280);
      }
    }, { passive: true });

    page.addEventListener('touchcancel', function () {
      tracking = false;
      if (horizontal) { horizontal = false; flowTo(0, 1, 260); flowTimer = setTimeout(flowReset, 280); }
    }, { passive: true });
  })();

  $('sheetMask').onclick = function (e) {
    if (e.target === $('sheetMask')) $('sheetMask').classList.add('hidden');
  };

  $('autoSync').onchange = function () { nativeCall('setBool', JSON.stringify({ key: 'autoSync', value: this.checked })); };
  $('notifyChange').onchange = function () { nativeCall('setBool', JSON.stringify({ key: 'notifyChange', value: this.checked })); };
  $('remindBefore').onchange = function () { nativeCall('setInt', JSON.stringify({ key: 'remindBefore', value: +this.value })); };

  $('week1Input').onchange = function () {
    if (!this.value) return;
    nativeCall('setWeek1', this.value);
    S.settings.week1 = this.value;
    S.viewWeek = 0;
    renderAll();
    toast('已保存开学日期，周次已重算');
  };

  $('curWeekInput').onchange = function () {
    var n = parseInt(this.value, 10);
    if (!(n >= 1 && n <= 30)) { toast('请输入 1-30 之间的周次'); return; }
    var w1 = week1From(n);
    nativeCall('setWeek1', w1);
    S.settings.week1 = w1;
    $('week1Input').value = w1;
    S.viewWeek = 0;
    renderAll();
    toast('已按「本周第 ' + n + ' 周」校准');
  };

  $('loginHintBtn').onclick = function () {
    nativeCall('login');
  };

  $('weekHintBtn').onclick = function () {
    switchTab('mine');
    var inp = $('curWeekInput');
    if (inp) inp.focus();
  };

  $('actSync').onclick = function () { setSyncing(true); nativeCall('sync'); };
  $('actRelogin').onclick = function () { nativeCall('login'); };
  $('actExport').onclick = function () { nativeCall('exportRaw'); };
  $('actDebug').onclick = function () { nativeCall('copyDebug'); };
  var rt = $('actResetTimes');
  if (rt) rt.onclick = function () { resetTimes(); };
  $('actLogout').onclick = function () {
    if (confirm('会清除本地账号、密码和课表缓存，确定吗？')) {
      nativeCall('logout');
      S.courses = []; S.settings = {}; S.todayKey = '';
      renderAll(); bindSettings();
      toast('已清除');
    }
  };

  /* ---------- 启动 ---------- */
  document.addEventListener('DOMContentLoaded', function () {
    applyTheme();
    try {
      var mq = window.matchMedia('(prefers-color-scheme: dark)');
      if (mq && mq.addEventListener) mq.addEventListener('change', applyTheme);
    } catch (e) { }
    loadState();
    setTimeout(function () {
      if (!S.courses.length && String(nativeCall('shouldAutoSync')) === '1') {
        setSyncing(true);
        nativeCall('sync');
      }
    }, 300);
    // 轻量心跳：只更新状态与顶部文字
    setInterval(function () {
      renderHeader();
      if (!$('page-today').classList.contains('hidden')) renderToday(false);
      if (!$('page-grid').classList.contains('hidden')) {
        var cw = currentWeek();
        if (S.renderedWeek !== (S.viewWeek || cw)) renderGrid();
      }
    }, 30000);
    // 旋屏 / 窗口变化后重算今日列位置
    var rt = null;
    window.addEventListener('resize', function () {
      clearTimeout(rt);
      rt = setTimeout(function () { renderGrid(); }, 120);
    });
  });
})();


