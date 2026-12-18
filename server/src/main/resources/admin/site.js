'use strict';

const $ = function (id) { return document.getElementById(id); };
// 元素缺失时只跳过该监听，避免一个节点没渲染就让整页初始化中断
function on(id, event, handler) {
  const el = $(id);
  if (el) { el.addEventListener(event, handler); }
}
const TABS = [
  ['goods', '商品管理'], ['reports', '举报审核'], ['users', '账号管理'],
  ['meetings', '面交预约'], ['releases', '版本更新'], ['categories', '分类字典'], ['admins', '管理员'], ['audit', '操作日志']
];
const state = { csrf: '', role: '', page: 'goods', data: null, stats: null, setup: false, who: '' };
let dialogSubmit = null;
let requestId = 0;
let pageIndex = 0;
const pageSize = 12;
const passwordMin = 6;
const passwordHint = '密码至少 ' + passwordMin + ' 位，支持英文字母和数字';

const paths = {
  releases: 'M12 16V3m-5 5 5-5 5 5M4 13v6q0 2 2 2h12q2 0 2-2v-6',
  goods: 'M4 7h16l1 14H3L4 7ZM8 10V6a4 4 0 0 1 8 0v4',
  reports: 'M12 3 2 20h20L12 3ZM12 9v4m0 3v.4',
  users: 'M15 20v-1a6 5 0 0 0-12 0v1M9 4a3.5 3.5 0 1 1 0 7 3.5 3.5 0 1 1 0-7ZM16 4a3.5 3.5 0 0 1 0 7m1 3q5 1 5 6',
  meetings: 'M4 5h16v16H4ZM8 3v4m8-4v4M4 10h16M9 15l2 2 4-4',
  categories: 'M3 3h7v7H3ZM14 3h7v7h-7ZM3 14h7v7H3ZM14 14h7v7h-7Z',
  admins: 'M12 2 3 6v5q0 7 9 11 9-4 9-11V6ZM8 12l3 3 5-6',
  audit: 'M3 12a9 9 0 1 0 3-6.7L3 8m0-5v5h5m4-1v6l4 2',
  person: 'M12 3a4 4 0 1 0 0 8 4 4 0 1 0 0-8ZM4 21a8 7 0 0 1 16 0',
  lock: 'M5 10h14v11H5ZM8 10V7a4 4 0 0 1 8 0v3m-4 5v2',
  eye: 'M2 12q10-15 20 0-10 15-20 0ZM12 9a3 3 0 1 1 0 6 3 3 0 1 1 0-6Z',
  hidden: 'M3 3l18 18M9 5q7-2 13 7l-3 4M5 8l-3 4q6 9 14 7M10 10a3 3 0 0 0 4 4',
  exit: 'M11 3H4v18h7m-1-9h11m-5-5 5 5-5 5',
  refresh: 'M20 9a8.5 8.5 0 1 0 .4 5M20 4v5h-5',
  search: 'M10.5 3a7.5 7.5 0 1 1 0 15 7.5 7.5 0 1 1 0-15ZM16 16l5 5',
  sale: 'M3 3h9l10 10-9 9L3 12ZM8 8h.4',
  heart: 'M12 21C-7 9 6-2 12 6 18-2 31 9 12 21Z',
  left: 'M15 5l-7 7 7 7', right: 'M9 5l7 7-7 7',
  more: 'M4 12h.5m7.25 0h.5m7.25 0h.5', close: 'M5 5l14 14M5 19 19 5'
};

function icon(key) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  const path = document.createElementNS(ns, 'path');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  path.setAttribute('d', paths[key]);
  path.setAttribute('stroke', 'currentColor');
  path.setAttribute('stroke-width', key === 'more' ? '3' : '1.8');
  path.setAttribute('stroke-linecap', 'round');
  path.setAttribute('stroke-linejoin', 'round');
  path.setAttribute('fill', 'none');
  svg.append(path);
  return svg;
}
document.querySelectorAll('[data-icon]').forEach(node => node.prepend(icon(node.dataset.icon)));

function product(g) {
  const wrap = elem('div', null, 'product');
  const image = elem('img');
  image.alt = '';
  image.loading = 'lazy';
  image.onerror = () => { image.onerror = null; image.src = '/admin/market.svg'; };
  image.src = '/manage/thumbnail?id=' + g.id + '&rev=' + g.revision;
  const name = elem('div', g.title);
  name.append(elem('small', ['#' + g.id, g.quality].filter(Boolean).join(' · ')));
  wrap.append(image, name);
  return wrap;
}

function category(g) {
  const name = elem('div', [g.categoryRoot, g.categoryName].filter(Boolean).join(' / ') || g.category);
  name.append(elem('small', [g.area, g.shipping && '包邮'].filter(Boolean).join(' · ')));
  return name;
}

function auditAction(r) {
  if (r.kind === 'release') return {upload:'上传草稿', optional:'普通更新', required:'强制更新', withdrawn:'撤回更新'}[r.action];
  if (r.kind === 'admin') return r.reason.startsWith('新增') ? '新增管理员' : r.reason;
  if (r.kind === 'report') return r.action === 'restrict' ? '处理举报' : '驳回举报';
  return {restrict:'限制', restore:'恢复', update:'编辑分类', reclassify:'改分类'}[r.action] || r.action;
}



function api(action, body) {
  const opts = body === undefined ? {} : {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Market-Client': 'console', 'X-CSRF-Token': state.csrf },
    body: JSON.stringify(body)
  };
  return fetch('/manage/' + action, opts).then(function (response) {
    return response.json().then(function (value) {
      if (!response.ok) {
        if (!$('console').hidden && ['请登录管理台','该管理员已停用','管理令牌无效'].includes(value.error)) {
          enter(value.error);
        }
        throw new Error(value.error || '请求失败');
      }
      return value;
    });
  });
}

function elem(tag, text, cls) {
  const node = document.createElement(tag);
  if (text !== undefined && text !== null) { node.textContent = String(text); }
  if (cls) { node.className = cls; }
  return node;
}

function status(code, text) { return elem('span', text, 'tag ' + (code || '')); }

function time(value) {
  if (!value) { return '—'; }
  return new Date(value).toLocaleString('zh-CN', { hour12: false });
}

function goodsState(g) {
  if (g.blocked) { return ['warn', '管理下架']; }
  if (g.ownerDisabled) { return ['warn', '账号停用']; }
  if (g.sold || g.status === '已售') { return ['', '已售']; }
  if (g.offMarket) { return ['info', '交易中']; }
  if (g.hidden) { return ['', '卖家下架']; }
  return [g.status === '在售' ? 'ok' : '', g.status];
}

const releaseModes = {draft:'草稿', optional:'普通更新', required:'强制更新', withdrawn:'已撤回'};
const PAGES = {
  releases: {
    title: '版本更新', subtitle: '上传后先保存为草稿。只有包名和签名相同的低版本客户端会收到更新，前台每分钟检查一次。',
    rows: d => d.releases || [],
    state: r => releaseModes[r.mode],
    add: uploadRelease,
    cols: [
      { h: '版本', v: r => r.versionName + ' (' + r.versionCode + ')' },
      { h: '更新说明', v: r => elem('span',r.notes,'release-notes') },
      { h: '安装包', v: r => {
        const size = elem('span', (r.size / 1048576).toFixed(1) + ' MB');
        size.title = r.packageName + '\n签名 SHA-256 ' + r.signer + '\nAPK SHA-256 ' + r.sha256;
        return size;
      } },
      { h: '状态', v: r => status(({required:'warn', optional:'ok', draft:'info'})[r.mode],releaseModes[r.mode]) },
      { h: '最后操作', v: r => time(r.updated) },
      { h: '操作', v: r => ['optional','required','withdrawn']
        .filter(mode => mode !== r.mode && (mode !== 'withdrawn' || r.mode === 'optional' || r.mode === 'required'))
        .map(mode => action(({optional:'普通发布',required:'强制发布',withdrawn:'撤回'})[mode], () => publishRelease(r,mode))) }
    ]
  },
  goods: {
    title: '商品管理', subtitle: '下架会同步取消有效预约',
    rows: function (d) { return d.goods; },
    state: function (g) { return goodsState(g)[1]; },
    cols: [
      { h: '商品', v: product },
      { h: '卖家', v: function (g) { return g.owner; } },
      { h: '售价', v: function (g) { return '¥' + (g.price / 100).toFixed(2); } },
      { h: '分类 · 校区', v: category },
      { h: '想要', v: function (g) { return g.wants || 0; } },
      { h: '状态', v: function (g) { const s = goodsState(g); return status(s[0], s[1]); } },
      { h: '操作', v: function (g) { return [g.blocked ? action('恢复', function () { askRestore('goods', g.id, g.title); }) : action('下架', function () { askRestrict('goods', g.id, g.title); }), action('改分类', function () { chooseGoodsCategory(g); })]; } }
    ]
  },
  reports: {
    title: '举报审核', subtitle: '处理会下架商品并取消有效预约',
    rows: function (d) { return d.reports; },
    state: function (r) { return r.state; },
    cols: [
      { h: '商品', v: function (r) { return r.title; } },
      { h: '卖家', v: function (r) { return r.owner; } },
      { h: '举报人', v: function (r) { return r.reporter; } },
      { h: '类型', v: function (r) { return r.reason; } },
      { h: '说明', v: function (r) { return r.detail || '—'; } },
      { h: '时间', v: function (r) { return time(r.at); } },
      { h: '状态', v: function (r) { return status(r.state === '待处理' ? 'warn' : r.state === '已处理' ? '' : 'ok', r.state); } },
      { h: '操作', v: function (r) { return r.state === '待处理' ? [
        action('处理', function () { askReport(r, 'handle'); }),
        action('驳回', function () { askReport(r, 'reject'); })
      ] : []; } }
    ]
  },
  users: {
    title: '账号管理', subtitle: '停用账号会使其退出登录，并取消相关预约。',
    rows: function (d) { return d.users; },
    state: function (u) { return u.disabled ? '已停用' : '正常'; },
    cols: [
      { h: '账号', v: function (u) { return u.name; } },
      { h: '在售数', v: function (u) { return u.listings; } },
      { h: '状态', v: function (u) { return status(u.disabled ? 'warn' : 'ok', u.disabled ? '已停用' : '正常'); } },
      { h: '原因', v: function (u) { return u.reason || '—'; } },
      { h: '操作', v: function (u) { return [u.disabled ? action('恢复', function () { askRestore('users', u.name, u.name); }) : action('停用', function () { askRestrict('users', u.name, u.name); })]; } }
    ]
  },
  meetings: {
    title: '面交预约', subtitle: '按时间倒序',
    rows: function (d) { return d.meetings; },
    state: function (m) { return m.state; },
    cols: [
      { h: '商品', v: function (m) { return m.title; } },
      { h: '买家 / 卖家', v: function (m) { return m.buyer + ' / ' + m.owner; } },
      { h: '地点', v: function (m) { return m.place; } },
      { h: '时间', v: function (m) { return time(m.at); } },
      { h: '状态', v: function (m) { return status(m.state === '已预约' ? 'ok' : '', m.state); } },
      { h: '原因', v: function (m) { return m.reason || '—'; } }
    ]
  },
  categories: {
    title: '分类字典', subtitle: '停用的分类不再出现在发布页',
    rows: function (d) { return d.categories; },
    state: function (c) { return c.active ? '启用' : '停用'; },
    add: function () { editCategory(); },
    cols: [
      { h: '分类', v: function (c) { return c.name; } },
      { h: '上级分类', v: function (c) { return c.parentName || '—'; } },
      { h: '排序', v: function (c) { return c.sort; } },
      { h: '状态', v: function (c) { return status(c.active ? 'ok' : 'warn', c.active ? '启用' : '停用'); } },
      { h: '操作', v: function (c) { return [
        action('编辑', function () { editCategory(c); }),
        action(c.active ? '停用' : '启用', function () {
          ask((c.active ? '停用' : '启用') + '分类 · ' + c.name, '变更将同步到发布页。', [],
            () => api('category', { id: c.id, name: c.name, sort: c.sort, active: c.active ? 0 : 1 }).then(refresh));
        })
      ]; } }
    ]
  },
  admins: {
    title: '管理员', subtitle: '只读角色只能查看，不能执行处置',
    rows: function (d) { return d.admins; },
    state: function (a) { return a.role === 'write' ? '可写' : '只读'; },
    add: function () {
      ask('新增管理员', passwordHint + '。只读管理员仅可查看数据。', [
        { key: 'name', label: '账号', maxlength: 32 },
        { key: 'password', label: '密码', type: 'password', maxlength: 128 },
        { key: 'role', label: '角色', type: 'select', options: [['write', '可写'], ['read', '只读']] }
      ], function (v) { return api('admin', v).then(refresh); });
    },
    cols: [
      { h: '账号', v: function (a) { return a.name; } },
      { h: '角色', v: function (a) { return status(a.role === 'write' ? 'ok' : '', a.role === 'write' ? '可写' : '只读'); } },
      { h: '状态', v: function (a) { return a.disabled ? '已停用' : '正常'; } },
      { h: '创建时间', v: function (a) { return a.created ? time(a.created) : '—'; } },
      { h: '操作', v: function (a) {
        if (state.role !== 'write') { return []; }
        if (a.name === state.who) return [action('修改密码', changePassword)];
        const buttons = [action('重置密码', function () {
          ask('重置密码 · ' + a.name, passwordHint + '。重置后该账号需要重新登录。', [
            { key: 'password', label: '新密码', type: 'password', maxlength: 128 }
          ], function (v) {
            return api('admin', { action: 'reset', name: a.name, password: v.password }).then(function () {
              $('status').textContent = '密码已重置';
              return refresh();
            });
          });
        })];
        const verb = a.disabled ? '启用' : '停用';
        buttons.push(action(verb, () => {
          const hint = a.disabled ? '该账号将可重新登录管理中心。' : '停用后该账号无法登录，历史操作记录保留。';
          ask(verb + '管理员 · ' + a.name, hint, [],
            () => api('admin', { action: a.disabled ? 'enable' : 'disable', name: a.name }).then(refresh));
        }));
        return buttons;
      } }
    ]
  },
  audit: {
    title: '操作日志', subtitle: '最近 200 条',
    rows: function (d) { return d.audit; },
    state: auditAction,
    cols: [
      { h: '时间', v: function (r) { return time(r.at); } },
      { h: '操作者', v: function (r) { return r.actor; } },
      { h: '对象', v: function (r) { return ({users:'账号',report:'举报',goods:'商品',admin:'管理员',category:'分类',release:'版本'}[r.kind] || r.kind) + ' ' + r.target; } },
      { h: '动作', v: function (r) { return status(r.action === 'restrict' ? 'warn' : 'info', auditAction(r)); } },
      { h: '原因', v: function (r) { return r.reason || '—'; } }
    ]
  }
};

function action(label, handler) {
  const button = elem('button', label, ['下架','停用','强制发布'].includes(label) ? 'destructive' : '');
  button.addEventListener('click', handler);
  return button;
}

function enter(message) {
  requestId++;
  Object.assign(state, {csrf:'', role:'', who:'', page:'goods', data:null, stats:null});
  $('dialog').close();
  $('more').close();
  $('loading').hidden = true;
  $('console').hidden = true;
  $('auth').hidden = false;
  $('auth-pass').value = '';
  $('auth-pass').type = 'password';
  $('auth-show').setAttribute('aria-pressed','false');
  $('auth-show').replaceChildren(icon('eye'));
  $('auth-error').textContent = message || '';
  $('auth-title').textContent = state.setup ? '创建管理员' : '管理员登录';
  $('auth-hint').textContent = state.setup ? '账号至少 3 位。' + passwordHint + '。' : '使用管理账号登录校园集市管理中心';
  $('auth-pass').minLength = state.setup ? passwordMin : 0;
  $('auth-submit').textContent = state.setup ? '创建并登录' : '登录';
  $('auth-pass').autocomplete = state.setup ? 'new-password' : 'current-password';
  $('auth-name').focus({preventScroll:true});
}

function show() {
  state.setup = false;
  $('loading').hidden = true;
  $('auth').hidden = true;
  $('console').hidden = false;
  $('who').textContent = state.who;
  $('role').textContent = state.role === 'write' ? '管理员' : '只读管理员';
  $('password').hidden = state.role !== 'write';
  $('seed').hidden = true;
  $('updated').textContent = '';
  $('status').textContent = '正在加载…';
  $('stats').replaceChildren();
  $('stats').hidden = true;
  $('account').replaceChildren();
  for (const node of document.querySelector('footer').children) {
    const copy = node.cloneNode(true);
    copy.removeAttribute('id');
    copy.querySelectorAll('[id]').forEach(el => el.removeAttribute('id'));
    if (node.matches('button')) copy.addEventListener('click', () => { $('more').close(); node.click(); });
    $('account').append(copy);
  }
  navigate('goods');
  refresh();
}

function buildNav() {
  const short = ['商品','举报','账号','预约'];
  TABS.forEach(([key,title], i) => {
    if (i === 0 || i === 4) $('nav').append(elem('small', i ? '系统管理' : '集市管理'));
    for (const target of ['nav', i < 4 ? 'tabs' : 'extra']) {
      const button = action(target === 'tabs' ? short[i] : title, () => navigate(key));
      button.dataset.page = key;
      button.prepend(icon(key));
      $(target).append(button);
    }
  });
  const more = action('更多', () => $('more').showModal());
  more.dataset.page = 'more';
  more.prepend(icon('more'));
  $('tabs').append(more);
}

function navigate(key) {
  $('more').close();
  state.page = key;
  if (!$('status').dataset.error && state.data) $('status').textContent = '';
  const conf = PAGES[key];
  $('title').textContent = conf.title;
  $('subtitle').textContent = conf.subtitle;
  $('search').placeholder = '搜索' + ({goods:'商品、卖家或校区', reports:'商品或举报人',users:'账号',meetings:'商品、账号或地点',categories:'分类',admins:'管理员',audit:'操作日志',releases:'版本号或更新说明'})[key];
  const inMore = TABS.slice(4).some(([k]) => k === key);
  for (const btn of document.querySelectorAll('[data-page]')) {
    if (btn.dataset.page === key || (btn.dataset.page === 'more' && inMore)) btn.setAttribute('aria-current','page');
    else btn.removeAttribute('aria-current');
  }
  $('add').hidden = !conf.add || state.role !== 'write';
  $('add').textContent = key === 'releases' ? '上传 APK' : key === 'admins' ? '新增管理员' : '新增分类';
  resetFilters();
  window.scrollTo(0,0);
}

function resetFilters() {
  $('search').value = '';
  $('state').value = '';
  pageIndex = 0;
  renderRows();
}

async function refresh() {
  const current = ++requestId;
  $('reload').disabled = true;
  try {
    const [data, stats] = await Promise.all([api('data'),api('stats')]);
    if (current !== requestId) return;
    const rows = PAGES[state.page].rows;
    const changed = !state.data || JSON.stringify(rows(state.data)) !== JSON.stringify(rows(data));
    state.data = data;
    $('seed').hidden = !data.canSeed;
    if (JSON.stringify(state.stats) !== JSON.stringify(stats)) renderStats(stats);
    state.stats = stats;
    if (changed) renderRows();
    $('updated').textContent = '更新于 ' + new Date().toLocaleTimeString('zh-CN', {hour12:false});
    if ($('status').textContent === '正在加载…' || $('status').dataset.error) $('status').textContent = '';
    delete $('status').dataset.error;
  } catch (e) {
    if (current !== requestId) return;
    $('status').dataset.error = 'true';
    $('status').textContent = '刷新失败，请检查连接后重试。' + e.message;
  } finally {
    if (current === requestId) $('reload').disabled = false;
  }
}

function renderStats(s) {
  const box = $('stats');
  box.hidden = false;
  box.replaceChildren();
  const items = [
    ['goods','商品总数',s.goods], ['sale','在售商品',s.onSale], ['users','注册账号',s.users],
    ['meetings','有效预约',s.meetings], ['reports','待审举报',s.reports], ['heart','累计想要',s.wanted]
  ];
  for (const [key,name,count] of items) {
    const metric = elem('div', null, 'metric');
    if (key === 'reports' && count) metric.classList.add('pending');
    const label = elem('span',name);
    label.prepend(icon(key));
    metric.append(label,elem('strong',count.toLocaleString('zh-CN')));
    box.append(metric);
  }
}

function renderRows() {
  const conf = PAGES[state.page];
  const cols = conf.cols.filter(c => state.role === 'write' || c.h !== '操作');
  const rows = state.data ? conf.rows(state.data) : [];
  $('head-row').replaceChildren(...cols.map(c => elem('th',c.h)));
  const selector = $('state');
  const previous = selector.value;
  const all = {admins:'全部角色', audit:'全部动作'}[state.page] || '全部状态';
  const options = new Set(rows.map(conf.state));
  if (previous) options.add(previous);
  selector.replaceChildren(new Option(all,''), ...Array.from(options, v => new Option(v,v)));
  selector.value = previous;
  const keyword = $('search').value.trim().toLowerCase();
  const filtered = rows.filter(row => (!previous || conf.state(row) === previous) &&
    (!keyword || Object.values(row).some(v => String(v).toLowerCase().includes(keyword)) ||
      String(conf.state(row)).toLowerCase().includes(keyword)));
  const pages = Math.max(1,Math.ceil(filtered.length / pageSize));
  pageIndex = Math.min(pageIndex, pages - 1);
  const body = $('body-rows');
  body.replaceChildren();
  for (const row of filtered.slice(pageIndex * pageSize, (pageIndex + 1) * pageSize)) {
    const tr = elem('tr');
    for (const col of cols) {
      const td = elem('td');
      td.dataset.label = col.h;
      const value = col.v(row);
      if (Array.isArray(value)) {
        const actions = elem('div',null,'row-actions');
        actions.append(...value);
        td.append(actions);
      } else td.append(value ?? '—');
      tr.append(td);
    }
    body.append(tr);
  }
  $('empty').hidden = !state.data || filtered.length > 0;
  $('empty-title').textContent = previous || keyword ? '没有匹配的记录' : state.page === 'releases' ? '暂无版本，当前不会提示更新' : '暂无记录';
  $('clear').hidden = !previous && !keyword;
  $('total').textContent = '共 ' + filtered.length + ' 条';
  $('page').textContent = (pageIndex + 1) + ' / ' + pages;
  $('prev').disabled = pageIndex === 0;
  $('next').disabled = pageIndex + 1 >= pages;
}

function askRestrict(kind, target, name) {
  ask((kind === 'goods' ? '下架' : '停用') + ' · ' + name, '受影响的有效预约会被取消，买卖双方可看到原因。', [
    { key: 'reason', label: '原因（必填）', maxlength: 200 }
  ], function (v) {
    return api('moderate', { kind: kind, target: String(target), action: 'restrict', reason: v.reason }).then(refresh);
  });
}

function askRestore(kind, target, name) {
  ask('恢复 · ' + name, '恢复后可重新上架或登录，历史预约不会自动恢复。', [
    { key: 'reason', label: '备注（必填）', maxlength: 200 }
  ], function (v) {
    return api('moderate', { kind: kind, target: String(target), action: 'restore', reason: v.reason }).then(refresh);
  });
}

function askReport(report, mode) {
  if (mode === 'reject') {
    ask('驳回举报 · ' + report.title, '商品保持原状态，举报记为已驳回。', [], function () {
      return api('report', { id: report.id, action: 'reject' }).then(refresh);
    });
    return;
  }
  ask('处理举报 · ' + report.title, '提交后商品立即下架，有效预约同步取消。', [
    { key: 'reason', label: '下架原因（必填）', maxlength: 200, value: '举报核实：' + report.reason }
  ], function (v) {
    return api('report', { id: report.id, action: 'handle', reason: v.reason }).then(refresh);
  });
}

function editCategory(category) {
  const fields = [
    { key: 'name', label: '名称', maxlength: 24, value: category && category.name },
    { key: 'sort', label: '排序', type: 'number', value: category ? category.sort : 10 }
  ];
  if (!category) fields.unshift({ key: 'parent', label: '上级分类', type: 'select',
    options: [['', '无上级分类']].concat(state.data.categories.filter(c => !c.parent).map(c => [c.id, c.name]))
  });
  ask(category ? '编辑分类' : '新增分类', '排序数字越小越靠前', fields, function (values) {
    return api('category', { id: category && category.id, parent: values.parent, name: values.name,
      sort: Number(values.sort), active: category ? category.active : 1 }).then(refresh);
  });
}

function chooseGoodsCategory(good) {
  const activeRoots = new Set(state.data.categories.filter(c => !c.parent && c.active).map(c => c.id));
  const options = state.data.categories.filter(c => c.active && activeRoots.has(c.parent))
    .map(c => [c.id, c.parentName + ' / ' + c.name]);
  ask('更改商品分类', good.title, [{ key: 'categoryId', label: '商品分类', type: 'select',
    options: [['', '选择分类']].concat(options), value: good.categoryId }],
    function (values) { return api('reclassify', { goods: good.id, categoryId: values.categoryId }).then(refresh); });
}

function uploadRelease() {
  ask('上传新版本', '选择同一签名的完整 APK，最大 10 MB。系统会读取版本号，保存后还需单独发布。', [
    {key:'apk', type:'file', label:'Android 安装包'},
    {key:'notes', type:'textarea', label:'更新说明', maxlength:800}
  ], async values => {
    const file = values.apk;
    if (!file || !file.size || file.size > 10485760) throw new Error('请选择 10 MB 以内的 APK');
    const apk = await new Promise((resolve,reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(reader.result.split(',')[1]);
      reader.onerror = () => reject(new Error('无法读取文件，请重新选择'));
      reader.readAsDataURL(file);
    });
    await api('release',{action:'upload',apk,notes:values.notes});
    resetFilters();
    await refresh();
  });
  $('dialog-ok').textContent = '保存草稿';
}

function publishRelease(row,mode) {
  const required = mode === 'required';
  const title = ({optional:'普通发布',required:'强制发布',withdrawn:'撤回更新'})[mode];
  const hint = mode === 'withdrawn' ? '下次检查时将关闭此版本的提示，已安装的版本不受影响。' :
    '将替换同一渠道的现有推送。' + (required ?
    '版本号低于 ' + row.versionCode + ' 的用户必须安装新版才能继续使用。请先确认安装包已测试。' :
    '低版本用户可以暂不更新，稍后从「我的」手动检查。');
  ask(title + ' · ' + row.versionName, hint + '\n\n' + row.notes, required ?
    [{key:'confirm', label:'输入版本号 ' + row.versionCode + ' 确认强制发布'}] : [],
    v => api('release',{id:row.id,previous:row.mode,action:mode,confirm:v.confirm}).then(refresh));
  $('dialog-ok').textContent = '确认' + title;
}

function ask(title, hint, fields, onOk) {
  const danger = title.match(/^(停用|下架|处理举报|强制发布)/);
  $('dialog-ok').classList.toggle('destructive', !!danger);
  $('dialog-ok').textContent = danger ? '确认' + danger[1] : '确定';
  $('dialog-title').textContent = title;
  $('dialog-hint').textContent = hint || '';
  $('dialog-error').textContent = '';
  const box = $('dialog-fields');
  box.replaceChildren();
  const inputs = {};
  for (let i = 0; i < fields.length; i += 1) {
    const field = fields[i];
    const label = elem('label', field.label);
    let input;
    if (field.type === 'select') {
      input = document.createElement('select');
      for (let k = 0; k < field.options.length; k += 1) {
        input.append(new Option(field.options[k][1], field.options[k][0]));
      }
    } else {
      input = document.createElement(field.type === 'textarea' ? 'textarea' : 'input');
      if (field.type !== 'textarea') input.type = field.type || 'text';
      if (field.type === 'file') input.accept = '.apk';
      if (field.maxlength) { input.maxLength = field.maxlength; }
    }
    if (field.value !== undefined && field.value !== null) { input.value = field.value; }
    input.required = field.key !== 'parent';
    if (field.type === 'password') {
      input.autocomplete = field.key === 'oldPassword' ? 'current-password' : 'new-password';
      if (field.key !== 'oldPassword') input.minLength = passwordMin;
    }
    inputs[field.key] = input;
    label.append(input);
    box.append(label);
  }
  dialogSubmit = function () {
    const values = {};
    for (const key in inputs) {
      const input = inputs[key];
      values[key] = input.type === 'file' ? input.files[0] : input.value.trim();
    }
    return onOk(values);
  };
  $('dialog').showModal();
  const first = box.querySelector('input,select,textarea');
  if (first) { first.focus(); }
}

on('auth-form', 'submit', function (event) {
  event.preventDefault();
  const button = $('auth-submit');
  const label = button.textContent;
  button.disabled = true;
  button.textContent = state.setup ? '创建中…' : '登录中…';
  const action = state.setup ? 'setup' : 'login';
  api(action, { name: $('auth-name').value.trim(), password: $('auth-pass').value })
    .then(function (result) {
      state.csrf = result.csrf;
      state.who = result.name;
      state.role = result.role;
      $('auth-pass').value = '';
      show();
    })
    .catch(function (e) { $('auth-error').textContent = e.message; })
    .then(function () { button.disabled = false; button.textContent = label; });
});

on('auth-show', 'click', function () {
  const show = $('auth-pass').type === 'password';
  $('auth-pass').type = show ? 'text' : 'password';
  this.setAttribute('aria-pressed', String(show));
  this.replaceChildren(icon(show ? 'hidden' : 'eye'));
});

function changePassword() {
  ask('修改密码', passwordHint + '。修改后其他设备上的管理会话会失效。', [
    { key: 'oldPassword', label: '原密码', type: 'password', maxlength: 128 },
    { key: 'newPassword', label: '新密码', type: 'password', maxlength: 128 }
  ], function (v) {
    return api('password', v).then(function () { $('status').textContent = '密码已更新'; });
  });
}

on('password', 'click', changePassword);
on('exit', 'click', function () {
  api('logout', {}).then(function () { enter(); }).catch(function (e) { $('status').textContent = e.message; });
});

on('seed', 'click', function () {
  ask('导入演示数据', '仅首次导入生效，已有商品不受影响。', [], function () {
    return api('seed', {}).then(function (result) {
      $('status').textContent = result.inserted ? '已导入 ' + result.inserted + ' 件演示商品' : '演示数据已导入过';
      return refresh();
    });
  });
});

on('reload', 'click', refresh);
on('clear', 'click', resetFilters);
on('add', 'click', () => PAGES[state.page].add());
on('search', 'input', () => { pageIndex = 0; renderRows(); });
on('state', 'change', () => { pageIndex = 0; renderRows(); });
for (const id of ['prev','next']) {
  on(id, 'click', () => {
    pageIndex += id === 'next' ? 1 : -1;
    renderRows();
    document.querySelector('.panel').scrollIntoView();
  });
}
on('dialog-cancel', 'click', function () { $('dialog').close(); });

on('dialog-form', 'submit', function (event) {
  event.preventDefault();
  if (!dialogSubmit) { return; }
  const button = $('dialog-ok');
  button.disabled = true;
  $('dialog-cancel').disabled = true;
  Promise.resolve().then(dialogSubmit)
    .then(function () { $('dialog').close(); })
    .catch(function (e) { $('dialog-error').textContent = e.message; })
    .then(function () { button.disabled = false; $('dialog-cancel').disabled = false; });
});

on('dialog', 'cancel', e => { if ($('dialog-ok').disabled) e.preventDefault(); });
buildNav();
setInterval(function () {
  if (!$('console').hidden && !document.hidden && !$('dialog').open) { refresh(); }
}, 15000);

api('session').then(function (result) {
  state.setup = result.setup;
  if (result.csrf) {
    state.csrf = result.csrf; state.who = result.name; state.role = result.role; show();
  } else { enter(); }
}).catch(function (e) { enter(); $('auth-error').textContent = e.message; });
