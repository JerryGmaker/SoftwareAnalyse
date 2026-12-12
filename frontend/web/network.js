import {node, button, field, form, controls, facts, paging, link, disclosure, params} from './ui.js';

const graphKeys = ['q','topic','scholar','author','institution','sourceInstitution','field','venue','publisher','oa','from','to','excludeRetracted','includeDescendants','institutionScope','booleanQuery','openFulltext','ccfTier','jcr','cas','variant'];
const pair = edge => [edge.source, edge.target].sort().join('\n');
const other = (edge,id) => edge.source === id ? edge.target : edge.source;

// Keep directly connected people near one another on small, sparse graphs.
function layout(nodes, adjacent) {
  const ordered = new Set();
  for (const person of nodes) {
    const stack = [person.id];
    while (stack.length) {
      const id = stack.pop();
      if (ordered.has(id)) continue;
      ordered.add(id);
      for (const edge of adjacent.get(id)) stack.push(other(edge,id));
    }
  }
  const small = nodes.length <= 22;
  const points = new Map(nodes.map(person => [person.id, {...person}]));
  let index = 0;
  for (const id of ordered) {
    const angle = index * (small ? 2*Math.PI / nodes.length : Math.PI*(3-Math.sqrt(5))) - Math.PI/2;
    const radius = nodes.length === 1 ? 0 : small ? 1 : Math.sqrt(index / (nodes.length-1));
    Object.assign(points.get(id), {x:Math.cos(angle)*radius,y:Math.sin(angle)*radius});
    index++;
  }
  return points;
}

function drawGraph(container, graph, adjacent, select) {
  const canvas = node('canvas', null, 'migration-network');
  canvas.tabIndex = 0;
  canvas.setAttribute('aria-label', '共著网络图。拖动或按方向键平移，加减键缩放，Home 重置。也可使用图下方的学者和证据列表。');
  const context = canvas.getContext('2d');
  const points = layout(graph.nodes,adjacent);
  const names = new Set(), duplicates = new Set();
  for (const {name} of graph.nodes) {
    if (names.has(name)) duplicates.add(name);
    names.add(name);
  }
  const ratioText = node('output','100%');
  const size = points.size;
  const compact = size <= 22;
  const radius = size > 120 ? 3 : compact ? 9 : 5;
  let scale = 1, x = 0, y = 0, width, height, pressed;
  let active, highlighted = new Set(), linked = new Set();
  function paint() {
    if (!canvas.isConnected || !context) return;
    const ratio = Math.min(2,window.devicePixelRatio || 1);
    width = canvas.clientWidth;
    height = canvas.clientHeight;
    canvas.width = width*ratio;
    canvas.height = height*ratio;
    context.scale(ratio,ratio);
    context.font = '500 13px "Microsoft YaHei", sans-serif';
    context.textAlign = 'center';
    context.textBaseline = 'middle';
    const gutter = compact ? Math.min(100,Math.max(67,width*.18)) : 30;
    for (const point of points.values()) {
      point.left = width/2 + x + point.x*(width/2 - gutter)*scale;
      point.top = height/2 + y + point.y*(height/2 - 46)*scale;
    }
    const badges = [];
    for (const edge of graph.edges) {
      const a = points.get(edge.source), b = points.get(edge.target);
      const on = highlighted.has(pair(edge));
      const color = on ? '#2459d3' : size > 120 ? '#b4c9ed85' : '#a6bde6';
      context.beginPath();
      context.moveTo(a.left,a.top);
      context.lineTo(b.left,b.top);
      context.strokeStyle = color;
      context.lineWidth = (on ? 2 : size > 120 ? .5 : 1) + Math.min(3,Math.log2(edge.weight)*.45);
      context.stroke();
      if (compact && graph.edges.length <= 18 && width > 500 && Math.hypot(a.left-b.left,a.top-b.top) > 55) {
        badges.push({label:String(edge.weight),cx:(a.left+b.left)/2,cy:(a.top+b.top)/2,color});
      }
    }
    for (const {label,cx,cy,color} of badges) {
      context.beginPath();
      context.arc(cx,cy,Math.max(12,context.measureText(label).width/2+4),0,2*Math.PI);
      context.fillStyle = 'white';
      context.fill();
      context.strokeStyle = color;
      context.lineWidth = 1;
      context.stroke();
      context.fillStyle = '#415674';
      context.fillText(label,cx,cy);
    }
    for (const point of points.values()) {
      const {left,top,id} = point;
      if (left < -20 || left > width + 20 || top < -20 || top > height + 20) continue;
      const focus = active === id;
      const on = linked.has(id);
      const r = focus ? radius + 3 : radius;
      context.beginPath();
      context.arc(left,top,r,0,2*Math.PI);
      context.strokeStyle = focus ? '#2459d32d' : '#fff';
      context.lineWidth = focus ? 12 : 3;
      context.stroke();
      context.fillStyle = focus || on ? '#2459d3' : adjacent.get(id).length ? '#6c98e6' : '#94a3b8';
      context.fill();
      if (focus || compact || size < 120 && scale >= 1.5 || size >= 120 && scale >= 5) {
        const outside = compact && Math.abs(point.x) > .35;
        const side = outside ? Math.sign(point.x) : 0;
        context.textAlign = side < 0 ? 'right' : side > 0 ? 'left' : 'center';
        context.fillStyle = focus ? '#1243b2' : '#162742';
        const lx = left + side*(r+10), ly = top + (outside ? 0 : point.y < 0 ? -r-13 : r+13);
        const limit = Math.min(130,(side > 0 ? width-lx : side < 0 ? lx : Math.min(lx,width-lx)*2)-5);
        let label = duplicates.has(point.name) ? point.name + ' ' + id : point.name;
        if (context.measureText(label).width > limit) label = Array.from(label).slice(0,Math.max(1,Math.floor(limit/13)-1)).join('') + '…';
        context.strokeStyle = '#f8fbff';
        context.lineWidth = 4;
        context.strokeText(label,lx,ly);
        context.fillText(label,lx,ly);
      }
    }
  }
  function transform(factor) {
    const change = Math.max(.5,Math.min(8,scale*factor)) / scale;
    scale *= change;
    x *= change;
    y *= change;
    ratioText.textContent = Math.round(100*scale) + '%';
    paint();
  }
  function reset() { x = y = 0; transform(1/scale); }
  function hitTest(event) {
    const rect = canvas.getBoundingClientRect();
    for (const p of points.values()) {
      if (Math.hypot(p.left+rect.left-event.clientX,p.top+rect.top-event.clientY) <= Math.max(radius+6,9)) return p;
    }
  }
  canvas.addEventListener('wheel', event => {
    if (document.activeElement !== canvas) return;
    event.preventDefault();
    transform(event.deltaY < 0 ? 1.15 : .87);
  }, {passive:false});
  canvas.addEventListener('pointerdown', event => {
    canvas.setPointerCapture(event.pointerId);
    pressed = {startX:event.clientX,startY:event.clientY,x,y};
  });
  canvas.addEventListener('pointermove', event => {
    if (!pressed) {
      const point = hitTest(event);
      canvas.style.cursor = point ? 'pointer' : 'grab';
      canvas.title = point ? point.name + ' · ' + point.id : '';
      return;
    }
    x = pressed.x + event.clientX - pressed.startX;
    y = pressed.y + event.clientY - pressed.startY;
    canvas.style.cursor = 'grabbing';
    paint();
  });
  canvas.addEventListener('pointercancel', () => { pressed = null; });
  canvas.addEventListener('pointerup', event => {
    if (pressed && Math.hypot(event.clientX-pressed.startX,event.clientY-pressed.startY) < 5) {
      const hit = hitTest(event);
      if (hit) select(hit);
    }
    pressed = null;
    canvas.style.cursor = 'grab';
  });
  canvas.addEventListener('keydown', event => {
    const offset = {ArrowLeft:[-20,0],ArrowRight:[20,0],ArrowUp:[0,-20],ArrowDown:[0,20]}[event.key];
    if (offset) { event.preventDefault(); x += offset[0]; y += offset[1]; paint(); }
    if (event.key === 'Home') { event.preventDefault(); reset(); }
    if (event.key === '+' || event.key === '=') transform(1.25);
    if (event.key === '-') transform(.8);
  });
  const observer = new ResizeObserver(paint);
  observer.observe(canvas);
  const toolbar = node('div',null,'network-toolbar');
  toolbar.append(node('span','点击节点查看学者，连线越粗表示共同论文越多。'),
    controls(button('缩小',() => transform(.8)),ratioText,button('放大',() => transform(1.25)),button('适应窗口',reset)));
  container.append(toolbar,canvas);
  paint();
  return {
    highlight(edges,id) {
      active = id;
      highlighted = new Set(edges.map(pair));
      linked = new Set(edges.flatMap(edge => [edge.source,edge.target]));
      paint();
    },
    close() { observer.disconnect(); }
  };
}

export function mountNetwork(host, {state, api, status, signal, detailUrl, showContext}) {
  const output = node('section', null, 'network-output');
  const boundaries = new URLSearchParams(location.search);
  const inherited = Object.fromEntries(graphKeys.filter(key => boundaries.has(key)).map(key => [key,boundaries.getAll(key)]));
  const fields = [
    field('关键词', 'q', {value:state.q,type:'search'}),
    field('起始年份','from',{value:state.from,type:'number'}),
    field('终止年份','to',{value:state.to,type:'number'}),
    field('数据目录','dataset',{value:state.dataset,options:{real:'真实数据',demo:'演示数据'}})
  ];
  fields[0].lastElementChild.placeholder = '按论文关键词筛选';
  fields[1].lastElementChild.placeholder = fields[2].lastElementChild.placeholder = '不限';
  let chart, ticket = 0, revision = state.revision, displayedScope;
  async function load(values, latest = false) {
    const request = ++ticket;
    const input = Object.fromEntries(values);
    for (const key of ['institution','field']) input[key] = input[key].split(/\r?\n/).map(value => value.trim()).filter(Boolean);
    const scope = {...inherited,...input,type:'PAPER',revision:latest ? null : revision};
    status.textContent = '';
    message.textContent = '正在计算共著网络…';
    output.setAttribute('aria-busy','true');
    try {
      const graph = await api('/api/graph?' + params(scope));
      if (signal.aborted || ticket !== request) return;
      if (latest) revision = null;
      showContext(graph.dataset,graph.revision);
      const nextScope = {...scope,revision:graph.revision};
      // Repeated loads can finish after someone has already started typing a path.
      // Keep the current view, inputs and zoom when the graph snapshot is unchanged.
      if (displayedScope && params(displayedScope) === params(nextScope)) return;
      chart?.close();
      output.replaceChildren();
      chart = renderNetwork(output,{api,graph,scope:nextScope,detailUrl,signal});
      displayedScope = nextScope;
    } catch (error) {
      if (signal.aborted || ticket !== request) return;
      status.textContent = error.message + (chart ? ' 下方仍显示前一次成功加载的网络。' : '');
    } finally {
      if (ticket === request) {
        message.textContent = '';
        output.removeAttribute('aria-busy');
      }
    }
  }
  const search = form(fields,'加载共著网络',values => load(values),status);
  search.classList.add('directory-surface','network-search');
  const advanced = disclosure('按机构与领域筛选',controls(
    field('历史署名机构编号（每行一项）','institution',{value:inherited.institution?.join('\n'),type:'textarea'}),
    field('研究领域（每行一项）','field',{value:inherited.field?.join('\n'),type:'textarea'})));
  advanced.open = Boolean(state.institution || state.field);
  const message = node('p',null,'directory-loading');
  message.setAttribute('role','status');
  const extra = Object.keys(inherited).filter(key => !['q','from','to','field','institution'].includes(key));
  const tools = controls(advanced,button('按最新目录加载',() => load(new FormData(search),true)));
  if (Object.keys(inherited).length) tools.append(link('清除筛选','directory.html?' + params({view:'network',dataset:state.dataset})));
  search.append(tools);
  if (extra.length) {
    const names = {scholar:'学者',author:'作者',topic:'主题',venue:'期刊或会议',publisher:'出版方',oa:'开放获取',sourceInstitution:'署名机构',includeDescendants:'包含下级领域',institutionScope:'机构范围',excludeRetracted:'排除撤稿',booleanQuery:'布尔式',ccfTier:'CCF',openFulltext:'开放全文',jcr:'JCR',cas:'中科院分区',variant:'扩展词'};
    const summary = extra.map(k => names[k] + ' ' + inherited[k].map(v => v === 'true' ? '是' : v === 'false' ? '否' : v).join('、'));
    search.append(node('p','沿用检索条件 · ' + summary.join(' · '),'directory-note'));
  }
  signal.addEventListener('abort', () => chart?.close(), {once:true});
  host.append(search,message,output);
  if (graphKeys.some(key => state[key]) || state.dataset === 'demo') load(new FormData(search));
  else {
    const welcome = node('div',null,'directory-empty');
    welcome.append(node('h3','选择论文范围后加载网络'),node('p','可按关键词或年份缩小范围，加载后能查找最短路径和共同论文。'),
      link('浏览演示网络','directory.html?view=network&dataset=demo'));
    output.append(welcome);
  }
}

function listPages(rows, render) {
  const host = node('div',null,'network-list');
  const size = 20;
  function pageAt(page) {
    host.replaceChildren(controls(...rows.slice(page*size,(page+1)*size).map(render)));
    if (rows.length > size) host.append(paging({page,size,total:rows.length},pageAt));
  }
  pageAt(0);
  return host;
}

function renderNetwork(output,{api,graph,scope,detailUrl,signal}) {
  const metrics = graph.metrics;
  const overview = node('section',null,'directory-surface network-main');
  overview.append(facts([
    ['统计论文',metrics.totalPapers],['学者节点',metrics.nodes],['合作关系',metrics.edges],
    ['孤立节点',metrics.isolatedNodes],['未识别署名',metrics.unidentifiedContributions]
  ]));
  output.append(overview);
  const notes = disclosure('统计口径',node('p',graph.notes,'directory-note'));
  if (!graph.nodes.length) {
    const empty = node('div',null,'directory-empty');
    empty.append(node('h3','当前范围没有可识别的学者节点'),node('p',metrics.totalPapers ?
      '已匹配论文，但这些署名尚未关联到目录中的学者。' : '可缩短关键词、扩大年份范围或移除其他筛选。'),
    controls(link('重新选择范围','directory.html?' + params({view:'network',dataset:scope.dataset})),
      link('浏览演示网络','directory.html?view=network&dataset=demo')));
    overview.append(empty,notes);
  }

  const people = new Map(graph.nodes.map(person => [person.id,person]));
  const adjacent = new Map(graph.nodes.map(person => [person.id,[]]));
  for (const edge of graph.edges) {
    adjacent.get(edge.source).push(edge);
    adjacent.get(edge.target).push(edge);
  }
  const label = id => (people.get(id)?.name || '') + ' · ' + id;
  const chosen = node('aside',null,'network-selection');
  const graphHost = node('div');
  const graphGrid = node('div',null,'network-grid');
  graphGrid.append(graphHost,chosen);
  if (graph.nodes.length) overview.append(graphGrid);
  else overview.append(chosen);
  const pathResult = node('div',null,'network-path-result');
  const evidence = node('section',null,'directory-surface network-evidence');
  for (const el of [chosen,pathResult,evidence]) el.setAttribute('aria-live','polite');
  const start = field('起点学者编号','start',{required:true,maxLength:80});
  const end = field('终点学者编号','end',{required:true,maxLength:80});
  const choices = node('datalist');
  choices.id = 'network-scholars';
  for (const person of graph.nodes) choices.append(new Option(person.name,person.id));
  for (const field of [start,end]) {
    field.lastElementChild.setAttribute('list',choices.id);
    field.lastElementChild.placeholder = '输入编号或从图中选取';
  }
  const endpoint = (suffix, fields) => '/api/graph/' + suffix + '?' + params({...scope,...fields});
  const chart = graph.nodes.length ? drawGraph(graphHost,graph,adjacent,select) : null;
  const active = () => !signal.aborted && overview.isConnected;
  let currentEvidence = 0, currentQuery = 0;

  function select(person) {
    const edges = adjacent.get(person.id);
    chart?.highlight(edges || [],person.id);
    const marker = node('p',null,'network-endpoints');
    const assign = (field,role) => {
      field.lastElementChild.value = person.id;
      marker.textContent = '已将 ' + person.name + ' 设为' + role + '。';
    };
    chosen.replaceChildren(node('span','当前学者'),node('h3',person.name),
      node('p',[person.id,person.institutionName].filter(Boolean).join(' · ')),controls(
        button('设为起点',() => assign(start,'起点')),button('设为终点',() => assign(end,'终点')),
        link('学者门户','directory.html?' + params({view:'scholar',id:person.id,dataset:scope.dataset,revision:scope.revision}))
      ),marker);
    if (edges?.length) {
      chosen.append(node('h4','直接合作者 · ' + edges.length + ' 位'),
        listPages(edges,edge => button(label(other(edge,person.id)) + ' · ' + edge.weight + ' 篇',() => readEvidence(edge))));
    } else chosen.append(node('p',edges ? '本次筛选中没有与此学者共同署名的其他学者。' : '此学者未出现在当前网络中。'));
  }
  const selected = people.get(scope.scholar?.[0]) || graph.nodes[0];
  if (selected) {
    select(selected);
    if (scope.scholar?.[0] === selected.id) start.lastElementChild.value = selected.id;
  }

  async function readEvidence(edge,page = 0) {
    const sequence = ++currentEvidence;
    evidence.replaceChildren(node('p','正在读取共同论文…'));
    try {
      const data = await api(endpoint('evidence',{source:edge.source,target:edge.target,page,size:20}));
      if (!active() || sequence !== currentEvidence) return;
      const rows = node('ol');
      rows.start = page*data.size+1;
      for (const item of data.items) {
        const row = node('li');
        row.append(link(item.title,detailUrl(item,scope)));
        if (item.year) row.append(node('span',item.year));
        rows.append(row);
      }
      evidence.replaceChildren(node('h3','共同论文 · ' + data.total + ' 篇'),
        node('p',label(edge.source) + ' — ' + label(edge.target)),rows);
      if (data.total > data.size) evidence.append(paging(data,next => readEvidence(edge,next)));
    } catch (error) {
      if (!active() || sequence !== currentEvidence) return;
      evidence.replaceChildren(node('p',error.message),button('重新加载',() => readEvidence(edge,page)));
    }
    evidence.scrollIntoView({block:'start'});
  }
  const evidenceButton = edge => button(label(edge.source) + ' — ' + label(edge.target) + ' · ' + edge.weight + ' 篇',() => readEvidence(edge));
  const pathForm = form([start,end],'计算最短共著路径',async values => {
    pathResult.replaceChildren(node('p','正在计算路径…'));
    try {
      const result = await api(endpoint('path',{start:values.get('start').trim(),end:values.get('end').trim()}));
      if (!active()) return;
      chart?.highlight(result.edges);
      pathResult.replaceChildren(node('p',result.message));
      if (result.found) {
        pathResult.prepend(node('strong',result.nodes.map(person => person.name + '（' + person.id + '）').join(' → ') + ' · ' + result.hops + ' 跳'));
        if (result.edges.length) pathResult.append(listPages(result.edges,evidenceButton));
      }
    } catch (error) { if (active()) pathResult.replaceChildren(node('p',error.message)); }
  },pathResult);
  pathForm.classList.add('network-path-form');
  const scholars = node('div',null,'network-list');
  async function searchScholars(q,page = 0) {
    const request = ++currentQuery;
    scholars.replaceChildren(node('p','正在查找学者…'));
    try {
      const results = await api('/api/scholars?' + params({q,page,size:20,dataset:scope.dataset,revision:scope.revision}));
      if (!active() || request !== currentQuery) return;
      scholars.replaceChildren(controls(...results.items.map(person => button(person.name + ' · ' + person.id,() => {
        select(person);
        chosen.scrollIntoView({block:'nearest'});
      }))));
      if (!results.items.length) scholars.replaceChildren(node('p','未找到学者，请尝试其他姓名或编号。'));
      if (results.total > results.size) scholars.append(paging(results,next => searchScholars(q,next)));
    } catch (error) { if (active() && request === currentQuery) scholars.replaceChildren(node('p',error.message)); }
  }
  const finder = form([field('学者姓名、确认别名或编号','q',{maxLength:80})],
    '查找同目录学者',values => searchScholars(values.get('q').trim()),scholars);
  finder.classList.add('network-finder');
  const byName = disclosure('按姓名查找同目录学者',finder);
  byName.append(scholars);
  if (graph.nodes.length) overview.append(disclosure('查找图中学者',listPages(graph.nodes,person => button(label(person.id),() => {
    select(person);
    chosen.scrollIntoView({block:'nearest'});
  }))), disclosure('查看合作边证据',graph.edges.length ? listPages(graph.edges,evidenceButton) : node('p','当前范围暂无共同署名记录。')),notes);
  const path = node('section',null,'directory-surface network-path');
  path.append(node('h2','最短共著路径'),pathForm,choices,pathResult,byName);
  output.append(path,evidence);
  return chart;
}
