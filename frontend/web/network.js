import {node, button, field, form, controls, facts, paging, link, disclosure, params} from './ui.js';

const graphKeys = ['q','topic','scholar','author','institution','sourceInstitution','field','venue','publisher','oa','from','to','excludeRetracted','includeDescendants','institutionScope','booleanQuery','openFulltext','ccfTier','jcr','cas','variant'];
const pair = edge => [edge.source, edge.target].sort().join('\n');
const other = (edge,id) => edge.source === id ? edge.target : edge.source;
const ui = text => window.uiText?.(text) ?? text;

const palette = ['#7b8cff','#bc85ff','#54d6e9','#63e1b2','#ed93d1','#ffc580','#85bbff','#abb6d6'];
const clamp = (n,min,max) => Math.max(min,Math.min(max,n));

// Group by canonical institution. The legend deliberately coalesces the long tail.
function prepareGraph(graph, adjacent) {
  const groups = new Map(), names = new Set(), duplicates = new Set();
  for (const person of graph.nodes) {
    if (names.has(person.name)) duplicates.add(person.name);
    names.add(person.name);
    const units=person.signatureInstitutions;
    const key = units ? Object.keys(units).sort().join('\n') : person.canonicalInstitutionId || person.institutionId || '';
    const institution = units ? Object.values(units).join(' · ') : person.institutionName;
    if (!groups.has(key)) groups.set(key,{key,name:institution || key || '署名机构未知',members:[]});
    groups.get(key).members.push(person);
  }
  const legend = [...groups.values()].sort((a,b) => b.members.length-a.members.length);
  if (legend.length > palette.length) {
    const rest = legend.splice(palette.length-1);
    legend.push({name:'其他机构',members:rest.flatMap(g => g.members)});
  }
  const points = new Map();
  legend.forEach((group,index) => {
    group.color = palette[index];
    for (const person of group.members) {
      const edges = adjacent.get(person.id);
      const strength = edges.reduce((sum,edge) => sum+edge.weight,0);
      points.set(person.id,{person,group,strength,degree:edges.length,
        label:duplicates.has(person.name) ? person.name + ' ' + person.id : person.name});
    }
  });
  const links = graph.edges.map(edge => ({
    edge, key:pair(edge), a:points.get(edge.source), b:points.get(edge.target)
  }));
  const nodes = [...points.values()];
  const strongest = Math.max(1,...nodes.map(p => p.strength));
  for (const point of nodes) point.size = Math.sqrt(point.strength/strongest);
  return {legend,points,nodes,links};
}

// Deterministic spring layout. Small graphs settle once; large graphs use
// bounded-cost group packing without an all-pairs physics loop.
function clusterLayout({legend,points,nodes,links}) {
  const cols = Math.ceil(Math.sqrt(legend.length));
  const rows = Math.ceil(legend.length/cols);
  legend.forEach(({members},i) => {
    const row = Math.floor(i/cols);
    const rowSize = Math.min(cols,legend.length-row*cols);
    const centerX = ((i%cols+.5)/rowSize-.5)*3.35*(row%2 ? -1 : 1);
    const centerY = ((row+.5)/rows-.5)*1.94;
    members.forEach((person,j) => {
      const angle = i*1.21 + j*2.4;
      const radius = members.length < 2 ? 0 : Math.sqrt((j+.4)/members.length);
      const p = points.get(person.id);
      p.x = centerX + Math.cos(angle)*radius*1.46/cols;
      p.y = centerY + Math.sin(angle)*radius*.88/rows;
      p.cx = centerX; p.cy = centerY;
    });
  });
  if (nodes.length > 150) return;
  for (let pass=0; pass<60; pass++) {
    for (const p of nodes) {
      p.dx = (p.cx-p.x)*.047;
      p.dy = (p.cy-p.y)*.066;
    }
    for (const {a,b,edge} of links) {
      const dx = b.x-a.x, dy = b.y-a.y;
      const d = Math.hypot(dx,dy) || .01;
      const pull = (.006+.003*Math.log2(edge.weight))*(1-.58/d)/Math.max(1,Math.sqrt(Math.max(a.degree,b.degree)/4));
      a.dx += dx*pull; a.dy += dy*pull;
      b.dx -= dx*pull; b.dy -= dy*pull;
    }
    for (let i=0;i<nodes.length;i++) {
      const a = nodes[i];
      for (let j=i+1;j<nodes.length;j++) {
        const b = nodes[j], dx = b.x-a.x, dy = b.y-a.y;
        const d = Math.max(.015,Math.hypot(dx,dy));
        const repel = .09/Math.max(10,nodes.length)/(d*d) + Math.max(0,.4-d)*.15/d;
        a.dx -= dx*repel; a.dy -= dy*repel;
        b.dx += dx*repel; b.dy += dy*repel;
      }
    }
    for (const p of nodes) {
      p.x = clamp(p.x+p.dx,-1.6,1.6);
      p.y = clamp(p.y+p.dy,-1,1);
    }
  }
  const spanX = Math.max(.4,...nodes.map(p => Math.abs(p.x)));
  const spanY = Math.max(.4,...nodes.map(p => Math.abs(p.y)));
  for (const p of nodes) { p.x *= 1.6/spanX; p.y /= spanY; }
}

// The second view is a breadth-first layering of the actual collaboration graph.
function distanceLayout({nodes,points},adjacent,origin) {
  const queue = [origin], depth = new Map([[origin,0]]);
  for (let i=0;i<queue.length;i++) {
    const id = queue[i];
    for (const edge of adjacent.get(id)) {
      const next = other(edge,id);
      if (depth.has(next)) continue;
      depth.set(next,depth.get(id)+1);
      queue.push(next);
    }
  }
  const columns = new Map();
  const ordered = queue.map(id=>points.get(id));
  for (const point of nodes) if (!depth.has(point.person.id)) ordered.push(point);
  for (const point of ordered) {
    const hop = depth.get(point.person.id) ?? Infinity;
    if (!columns.has(hop)) columns.set(hop,[]);
    columns.get(hop).push(point);
  }
  const tiers = [...columns.keys()].sort((a,b)=>a-b);
  tiers.forEach((hop,index) => {
    const peers = columns.get(hop);
    peers.forEach((point,j) => {
      point.x = tiers.length === 1 ? 0 : 3.2*index/(tiers.length-1)-1.6;
      point.y = peers.length === 1 ? 0 : (2*j/(peers.length-1)-1)*.86;
      point.hop = hop;
    });
  });
  return tiers;
}

// Route small graphs around unrelated scholars. For a quadratic Bézier with
// a perpendicular bend, the chord projection gives the exact curve parameter.
function arcBend({a,b},nodes,width,height) {
  const vx=b.left-a.left, vy=b.top-a.top;
  const d2=vx*vx+vy*vy || 1;
  const length=Math.sqrt(d2);
  let best=.10, cost=Infinity;
  for (const bend of [.10,-.10,.23,-.23,.36,-.36]) {
    const midX=(a.left+b.left+vy*bend)/2;
    const midY=(a.top+b.top-vx*bend)/2;
    let penalty=(midX<12 || midX>width-12 || midY<12 || midY>height-12) ? 1 : 0;
    for (const p of nodes) {
      if (p===a || p===b) continue;
      const px=p.left-a.left, py=p.top-a.top;
      const t=(px*vx+py*vy)/d2;
      if (t<=0 || t>=1) continue;
      const gap=Math.abs((px*vy-py*vx)/length - 2*t*(1-t)*bend*length);
      if (gap<p.r+7) penalty+=p.r+7-gap;
    }
    if (penalty<cost) { best=bend; cost=penalty; }
    if (!penalty) break;
  }
  return best;
}

function drawGraph(container, graph, adjacent, select, inspect, icon) {
  const data = prepareGraph(graph,adjacent);
  const {legend,nodes,links,points} = data;
  const canvas = node('canvas',null,'migration-network');
  canvas.tabIndex = 0;
  canvas.setAttribute('aria-label','共著关系图。点击学者或连线查看详情，拖动平移，加减键缩放，方向键移动，Home 复位。图下方有学者与证据列表。');
  const ctx = canvas.getContext('2d');
  const stage = node('div',null,'network-stage');
  const hoverText = node('div',null,'network-tooltip');
  const percent = node('output','100%');
  const sparse = nodes.length <= 100;
  const dense = links.length > 600 || nodes.length > 220;
  let width, height, sx, sy, frame = 0, scale = 1, dx = 0, dy = 0, closed = false;
  let mode = 'cluster', origin, tiers = [], hover, focusGroup, active, focusEdge;
  let marked = new Set(), linked = new Set(), selectedPath = false;
  const pointers = new Map();
  let drag, pinch;
  function drawSoon() {
    if (!closed && !frame) frame = requestAnimationFrame(paint);
  }
  function circle(x,y,r,fill,stroke,lineWidth=1) {
    ctx.beginPath();
    ctx.arc(x,y,r,0,2*Math.PI);
    if (fill) { ctx.fillStyle=fill; ctx.fill(); }
    if (stroke) { ctx.strokeStyle=stroke; ctx.lineWidth=lineWidth; ctx.stroke(); }
  }
  function screenX(x) { return width/2+dx+x*sx; }
  function screenY(y) { return height/2+dy+y*sy; }
  function glow(x,y,r,color,alpha) {
    const shade = ctx.createRadialGradient(x,y,0,x,y,r);
    shade.addColorStop(0,color+alpha);
    shade.addColorStop(1,color+'00');
    ctx.fillStyle = shade;
    ctx.fillRect(x-r,y-r,r*2,r*2);
  }
  function paint() {
    frame=0;
    if (closed || !ctx || !canvas.isConnected) return;
    width = canvas.clientWidth; height = canvas.clientHeight;
    if (!width || !height) return;
    const ratio = Math.min(devicePixelRatio || 1,dense ? 1.5 : 2);
    const w = Math.round(width*ratio), h = Math.round(height*ratio);
    if (canvas.width !== w || canvas.height !== h) { canvas.width=w; canvas.height=h; }
    ctx.setTransform(ratio,0,0,ratio,0,0);
    ctx.clearRect(0,0,width,height);
    ctx.textAlign='center'; ctx.textBaseline='middle'; ctx.lineCap='round';
    const mobile = width < 480;
    sx = Math.max(25,width/2-(mobile ? 38 : 75))/1.6*scale;
    sy = Math.max(25,height/2-(mobile ? 63 : 65))*scale;
    if (mode === 'distance' && tiers.length <= (mobile ? 7 : 12)) {
      ctx.font='12px "Microsoft YaHei", sans-serif';
      tiers.forEach((hop,i) => {
        const x = screenX(tiers.length === 1 ? 0 : 3.2*i/(tiers.length-1)-1.6);
        ctx.fillStyle='#aab6d9';
        ctx.fillText(ui(Number.isFinite(hop) ? (hop ? hop+' 跳' : '起点') : '不连通'),x,20);
        ctx.fillStyle='#778dee22';
        ctx.fillRect(x,40,1,height-60);
      });
    }
    for (const p of nodes) {
      p.left = screenX(p.x); p.top = screenY(p.y);
      p.hot = p.person.id === active || hover === p;
      p.linked = linked.has(p.person.id);
      p.r = dense ? (p.hot ? 7 : 1.7+p.size*2.5) : (sparse ? (mobile ? 5 : 6) + p.size*(mobile ? 5 : 8) : 3+p.size*4)+(p.hot ? 3 : 0);
      p.dim = focusGroup ? p.group !== focusGroup : selectedPath && !p.linked;
      p.visible = p.left > -25 && p.left < width+25 && p.top > -25 && p.top < height+25;
    }
    if (sparse && mode === 'cluster') {
      for (const group of legend) {
        let x = 0, y = 0;
        for (const person of group.members) {
          const p = points.get(person.id);
          x += p.left; y += p.top;
        }
        glow(x/group.members.length,y/group.members.length,Math.min(width*.4,height*.46),group.color,'1a');
      }
    }
    const emphasis = [];
    for (const link of links) {
      const {a,b} = link;
      const bend = dense ? 0 : mode==='cluster' && nodes.length<50 && links.length<100
        ? arcBend(link,nodes,width,height) : .10;
      link.cx = (a.left+b.left)/2+(b.top-a.top)*bend;
      link.cy = (a.top+b.top)/2-(b.left-a.left)*bend;
      link.midX = (a.left+2*link.cx+b.left)/4;
      link.midY = (a.top+2*link.cy+b.top)/4;
      const highlighted = focusGroup ? !a.dim || !b.dim : marked.has(link.key);
      if (link === hover || link.key === focusEdge || highlighted) emphasis.push(link);
      else paintEdge(link,false);
    }
    for (const link of emphasis) paintEdge(link,true);
    const labels = [];
    for (const p of nodes) {
      if (!p.visible) continue;
      const {left:x,top:y,r,group:{color}} = p;
      ctx.globalAlpha = p.dim ? .27 : 1;
      if (!dense || p.hot) {
        glow(x,y,r*(p.hot ? 4.4 : 3),color,p.hot ? 'a0' : '70');
        if (p.hot) {
          circle(x,y,r+9,null,color+'6a');
          circle(x,y,r+5,null,'#f4f6ff',1.4);
        } else if (p.linked) circle(x,y,r+4,null,color+'cc',1.3);
        const sphere = ctx.createRadialGradient(x-r*.24,y-r*.3,.6,x,y,r*1.15);
        sphere.addColorStop(0,'#f2f5ff');
        sphere.addColorStop(.45,color);
        sphere.addColorStop(1,color+'74');
        circle(x,y,r,sphere,color,1.1);
      } else circle(x,y,r,color);
      if (p.hot || (p.linked && linked.size < 50) || (nodes.length <= 40 || scale >= 2.4) && labels.length < 120) labels.push(p);
    }
    ctx.globalAlpha=1;
    const boxes = [];
    for (const link of emphasis.slice(0,20)) {
      if (mobile && hover !== link && focusEdge !== link.key) continue;
      const {a,b,midX:x,midY:y} = link;
      if (Math.hypot(a.left-b.left,a.top-b.top)<100) continue;
      const label = ui(link.edge.weight+' 篇');
      ctx.font='12px "Microsoft YaHei", sans-serif';
      const size = ctx.measureText(label).width/2+9;
      ctx.beginPath(); ctx.roundRect(x-size,y-11,2*size,22,7);
      ctx.fillStyle='#1c2747'; ctx.fill();
      ctx.strokeStyle='#8095fa'; ctx.lineWidth=.9; ctx.stroke();
      ctx.fillStyle='#eef3ff'; ctx.fillText(label,x,y+1);
      boxes.push({x,y,w:size,h:11});
    }
    labels.sort((a,b)=>Number(b.hot)-Number(a.hot) || Number(b.linked)-Number(a.linked) || b.strength-a.strength);
    for (const p of labels) {
      const size = mobile ? 12 : 13;
      ctx.font=(p.hot ? '600 ' : '500 ')+size+'px "Noto Sans SC", "Microsoft YaHei", sans-serif';
      const limit = mobile ? 6 : 11;
      const label = p.label.length>limit ? Array.from(p.label).slice(0,limit-1).join('')+'…' : p.label;
      const w = ctx.measureText(label).width/2+3;
      const h = size/2+3;
      for (const [ox,oy] of [[0,1],[0,-1],[1,0],[-1,0]]) {
        const x = clamp(p.left+ox*(p.r+w+7),w+2,width-w-2);
        const y = p.top+oy*(p.r+h+6);
        if (y<h+2 || y>height-h-2) continue;
        if (!p.hot && (boxes.some(box=>Math.abs(box.x-x)<w+box.w && Math.abs(box.y-y)<h+box.h) ||
            sparse && nodes.some(q=>q!==p && Math.abs(q.left-x)<w+q.r && Math.abs(q.top-y)<h+q.r))) continue;
        ctx.strokeStyle='#0d1121'; ctx.lineWidth=3.8; ctx.lineJoin='round'; ctx.strokeText(label,x,y);
        ctx.fillStyle=p.dim ? '#7785a3' : p.hot || p.linked ? '#ffffff' : '#c7d2eb';
        ctx.fillText(label,x,y);
        boxes.push({x,y,w,h});
        break;
      }
    }
  }
  function paintEdge(link,on) {
    const {a,b,cx,cy,edge,key} = link;
    const evidence = key === focusEdge || hover === link;
    const thickness = (dense ? .45 : .9)+Math.min(3,Math.log2(edge.weight)*.53);
    ctx.beginPath(); ctx.moveTo(a.left,a.top); ctx.quadraticCurveTo(cx,cy,b.left,b.top);
    if (on && !dense) {
      ctx.lineWidth=thickness+7; ctx.strokeStyle='#8ea1ff22'; ctx.stroke();
    }
    ctx.lineWidth=thickness+(on ? 1.2 : 0);
    if (evidence) ctx.strokeStyle='#f8d49f';
    else if (selectedPath && on) ctx.strokeStyle='#74e6f1';
    else if (dense) ctx.strokeStyle=on ? '#8fa2ff' : '#7893e126';
    else {
      const gradient=ctx.createLinearGradient(a.left,a.top,b.left,b.top);
      const alpha=on ? 'ff' : a.dim || b.dim ? '1f' : '85';
      gradient.addColorStop(0,a.group.color+alpha); gradient.addColorStop(1,b.group.color+alpha);
      ctx.strokeStyle=gradient;
    }
    ctx.stroke();
  }

  function zoom(factor,x=width/2,y=height/2) {
    const change = clamp(scale*factor,.4,12)/scale;
    scale *= change;
    dx = dx*change+(x-width/2)*(1-change);
    dy = dy*change+(y-height/2)*(1-change);
    percent.textContent=Math.round(100*scale)+'%';
    drawSoon();
  }
  function reset() {
    scale=1; dx=dy=0;
    percent.textContent='100%';
    drawSoon();
  }
  function arrange() {
    if (mode === 'cluster') clusterLayout(data);
    else tiers=distanceLayout(data,adjacent,origin);
    reset();
  }
  function hit(x,y) {
    let best, limit=Infinity;
    for (const p of nodes) {
      const d=Math.hypot(p.left-x,p.top-y);
      if (p.visible && d<=Math.max(12,p.r+6) && d<limit) { best=p; limit=d; }
    }
    if (best || dense) return best;
    for (const edge of links) {
      if (Math.abs(x-edge.midX)<23 && Math.abs(y-edge.midY)<12 && marked.has(edge.key)) return edge;
      const {a,b,cx,cy}=edge;
      const ux=b.left-a.left, uy=b.top-a.top;
      const t=clamp(((x-a.left)*ux+(y-a.top)*uy)/(ux*ux+uy*uy || 1),0,1);
      const at=(s,c,e)=>s*(1-t)**2+2*t*(1-t)*c+e*t*t;
      const d=Math.hypot(x-at(a.left,cx,b.left),y-at(a.top,cy,b.top));
      if (d<7 && d<limit) { best=edge; limit=d; }
    }
    return best;
  }
  function showHover(target,x,y) {
    if (hover!==target) { hover=target; drawSoon(); }
    canvas.style.cursor=target ? 'pointer' : 'grab';
    hoverText.hidden=!target;
    if (!target) return;
    const p=target.person;
    hoverText.textContent=p ? p.name+' · '+p.id+' · '+target.degree+' 位合作者' :
      target.a.person.name+' × '+target.b.person.name+' · '+target.edge.weight+' 篇';
    hoverText.style.left=clamp(x+12,6,width-hoverText.offsetWidth-6)+'px';
    hoverText.style.top=Math.max(5,y-hoverText.offsetHeight-20)+'px';
  }
  function separation() {
    const [a,b]=pointers.values();
    return Math.max(1,Math.hypot(a.x-b.x,a.y-b.y));
  }
  canvas.addEventListener('wheel',event=>{
    if (document.activeElement!==canvas) return;
    event.preventDefault();
    showHover(null);
    zoom(event.deltaY<0 ? 1.13 : 1/1.13,event.offsetX,event.offsetY);
  },{passive:false});
  canvas.addEventListener('pointerdown',event=>{
    if (event.button!==0) return;
    const x=event.offsetX, y=event.offsetY;
    pointers.set(event.pointerId,{x,y});
    canvas.setPointerCapture(event.pointerId);
    showHover(null);
    if (pointers.size>1) { drag=null; pinch=separation(); return; }
    const target=hit(x,y);
    drag={target,x,y,dx,dy,px:target?.x,py:target?.y};
  });
  canvas.addEventListener('pointermove',event=>{
    const x=event.offsetX,y=event.offsetY;
    if (!pointers.has(event.pointerId)) {
      if (event.pointerType!=='touch') showHover(hit(x,y),x,y);
      return;
    }
    pointers.set(event.pointerId,{x,y});
    if (pointers.size===2) {
      const dist=separation();
      zoom(dist/pinch); pinch=dist;
    } else if (drag) {
      const mx=x-drag.x,my=y-drag.y;
      if (!drag.moved && Math.hypot(mx,my)<5) return;
      drag.moved=true;
      canvas.style.cursor='grabbing';
      if (drag.target?.person && mode==='cluster') {
        drag.target.x=drag.px+mx/sx;
        drag.target.y=drag.py+my/sy;
      } else { dx=drag.dx+mx; dy=drag.dy+my; }
      drawSoon();
    }
  });
  function release(event) {
    pointers.delete(event.pointerId);
    if (event.type==='pointerup' && drag && !drag.moved) {
      const target=drag.target;
      if (target?.person) select(target.person);
      else if (target?.edge) inspect(target.edge);
    }
    drag=null;
    canvas.style.cursor='grab';
  }
  for (const type of ['pointerup','pointercancel','lostpointercapture']) canvas.addEventListener(type,release);
  canvas.addEventListener('pointerleave',()=>showHover(null));
  canvas.addEventListener('keydown',event=>{
    const offset={ArrowLeft:[-28,0],ArrowRight:[28,0],ArrowUp:[0,-28],ArrowDown:[0,28]}[event.key];
    if (offset) { event.preventDefault(); dx+=offset[0]; dy+=offset[1]; drawSoon(); }
    if (event.key==='Home') { event.preventDefault(); arrange(); }
    if (event.key==='+' || event.key==='=') zoom(1.25);
    if (event.key==='-') zoom(.8);
  });

  function tool(label,name,run,short=false) {
    const el=button(label,run);
    if (short) {
      el.title=label;
      el.setAttribute('aria-label',label);
      el.replaceChildren();
    }
    el.prepend(icon(name));
    return el;
  }
  const groupMode=tool('机构分组','layers',()=>switchMode('cluster'));
  const degreeMode=tool('关系层级','network',()=>switchMode('distance'));
  const modes=controls(groupMode,degreeMode);
  const viewport=controls(tool('缩小','minus',()=>zoom(.8),true),percent,
    tool('放大','plus',()=>zoom(1.25),true),tool('适应窗口','fit',arrange,true));
  if (document.fullscreenEnabled) {
    const expand=tool('切换全屏','expand',async()=>{
      try {
        if (document.fullscreenElement) await document.exitFullscreen();
        else await container.requestFullscreen();
      } catch { expand.title='浏览器当前无法全屏'; }
    },true);
    viewport.append(expand);
  }
  const modeHint=node('p',null,'network-help');
  function explain() {
    modeHint.textContent = focusEdge ? '金色连线对应当前查看的共同论文' :
      selectedPath ? '青色连线显示最短共著路径，选取学者可返回普通视图' :
      mode==='cluster' ? (dense ? '节点大小表示共著篇次，可从合作者列表查看论文' : '节点大小表示共著篇次，点击连线查看论文') :
      '以选中学者为起点，按最少合作跳数排列';
  }
  function switchMode(next) {
    mode=next;
    groupMode.setAttribute('aria-pressed',String(mode==='cluster'));
    degreeMode.setAttribute('aria-pressed',String(mode==='distance'));
    explain();
    if (!selectedPath) origin=active && points.has(active) ? active : nodes[0].person.id;
    arrange();
  }
  const bar=node('div',null,'network-toolbar');
  bar.append(modes,viewport);
  const key=node('div',null,'network-legend');
  for (const group of legend) {
    const toggle=button(group.name,()=>{
      focusGroup=focusGroup===group ? null : group;
      for (const el of key.children) el.setAttribute('aria-pressed',String(el===toggle && !!focusGroup));
      drawSoon();
    });
    toggle.setAttribute('aria-pressed','false');
    toggle.style.setProperty('--group-color',group.color);
    toggle.title='突出显示 '+group.name+'（'+group.members.length+' 位）';
    key.append(toggle);
  }
  hoverText.hidden=true;
  stage.append(canvas,hoverText);
  container.append(bar,stage,key,modeHint);
  switchMode('cluster');
  const observer=new ResizeObserver(drawSoon);
  window.addEventListener('academic-languagechange',drawSoon);
  observer.observe(canvas);
  return {
    color(id) { return points.get(id)?.group.color || palette[0]; },
    highlight(edges,id) {
      active=id;
      focusEdge=null;
      focusGroup=null;
      for (const toggle of key.children) toggle.setAttribute('aria-pressed','false');
      selectedPath=!id && edges.length>0;
      marked=new Set(edges.map(pair));
      linked=new Set(edges.flatMap(edge=>[edge.source,edge.target]));
      explain();
      const root=id || edges[0]?.source;
      if (points.has(root) && root!==origin) {
        origin=root;
        if (mode==='distance') arrange();
      }
      drawSoon();
    },
    evidence(edge) {
      focusEdge=edge ? pair(edge) : null;
      explain();
      drawSoon();
    },
    close() {
      closed=true; observer.disconnect();
      window.removeEventListener('academic-languagechange',drawSoon);
      cancelAnimationFrame(frame);
      canvas.width=canvas.height=0;
    }
  };
}

export function mountNetwork(host, {state, api, status, signal, detailUrl, showContext, icon, compact}) {
  const output = node('section', null, 'network-output');
  const boundaries = new URLSearchParams(location.search);
  const inherited = Object.fromEntries(graphKeys.filter(key => boundaries.has(key)).map(key => [key,boundaries.getAll(key)]));
  const fields = [
    field('关键词', 'q', {value:state.q,type:'search'}),
    field('起始年份','from',{value:state.from,type:'number'}),
    field('终止年份','to',{value:state.to,type:'number'}),
    field('数据目录','dataset',{value:state.dataset,options:{real:'真实数据',demo:'演示数据'}})
  ];
  compact(fields[0],'按论文关键词筛选');
  compact(fields[1],'起始年份');
  compact(fields[2],'终止年份');
  compact(fields[3]);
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
      chart = renderNetwork(output,{api,graph,scope:nextScope,detailUrl,signal,icon});
      displayedScope = nextScope;
    } catch (error) {
      if (signal.aborted || ticket !== request) return;
      status.textContent = error.message;
      if (chart) status.append(node('span',' 下方仍显示前一次成功加载的网络。'));
      if (error.status===410) advanced.open=true;
    } finally {
      if (ticket === request) {
        message.textContent = '';
        output.removeAttribute('aria-busy');
      }
    }
  }
  const search = form(fields,'加载共著网络',values => load(values),status);
  search.classList.add('directory-surface','network-search');
  const advanced = disclosure('更多筛选',controls(
    field('最少共同论文数','minWeight',{value:state.minWeight || 1,type:'number'}),
    field('历史署名机构编号（每行一项）','institution',{value:inherited.institution?.join('\n'),type:'textarea'}),
    field('研究领域（每行一项）','field',{value:inherited.field?.join('\n'),type:'textarea'})));
  advanced.querySelector('[name=minWeight]').min = 1;
  advanced.open = Boolean(state.institution || state.field || Number(state.minWeight)>1);
  const message = node('p',null,'directory-loading');
  message.setAttribute('role','status');
  const extra = Object.keys(inherited).filter(key => !['q','from','to','field','institution'].includes(key));
  search.querySelector('button').prepend(icon('network'));
  advanced.firstChild.prepend(icon('filters'));
  const tools = controls(button('按最新目录加载',() => load(new FormData(search),true)));
  if (Object.keys(inherited).length) tools.append(link('清除筛选','directory.html?' + params({view:'network',dataset:state.dataset})));
  advanced.append(tools);
  search.append(advanced);
  if (extra.length) {
    const names = {scholar:'学者',author:'作者',topic:'主题',venue:'期刊或会议',publisher:'出版方',oa:'开放获取',sourceInstitution:'署名机构',includeDescendants:'包含下级领域',institutionScope:'机构范围',excludeRetracted:'排除撤稿',booleanQuery:'布尔式',ccfTier:'CCF',openFulltext:'开放全文',jcr:'JCR',cas:'中科院分区',variant:'扩展词'};
    const summary = extra.map(k => names[k] + ' ' + inherited[k].map(v => v === 'true' ? '是' : v === 'false' ? '否' : v).join('、'));
    search.append(node('p','沿用检索条件 · ' + summary.join(' · '),'directory-note'));
  }
  signal.addEventListener('abort', () => chart?.close(), {once:true});
  host.append(search,message,output);
  if (graphKeys.some(key => state[key]) || state.dataset === 'demo' || state.minWeight) load(new FormData(search));
  else {
    const welcome = node('div',null,'directory-empty');
    welcome.append(icon('network'),node('h3','探索论文背后的合作关系'),
      node('p','选择关键词或年份后加载，或直接体验演示目录中的共著网络。'),
      controls(link('浏览演示网络','directory.html?view=network&dataset=demo'),button('加载当前范围',()=>search.requestSubmit())));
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

function renderNetwork(output,{api,graph,scope,detailUrl,signal,icon}) {
  const metrics = graph.metrics;
  const overview = node('section',null,'directory-surface network-main');
  const metricsBar=node('div',null,'network-metrics');
  metricsBar.append(facts([
    ['统计论文',metrics.totalPapers],['学者节点',metrics.nodes],['合作关系',metrics.edges],
    ['孤立节点',metrics.isolatedNodes],['未识别署名',metrics.unidentifiedContributions]
  ]));
  overview.append(metricsBar);
  output.append(overview);
  const explanation=node('p',graph.notes,'directory-note');
  explanation.append(node('span',' 图例按论文署名时的机构组合分组，至少共同发表 '+(metrics.minWeight||1)+' 篇论文才计入合作关系。'));
  const notes = disclosure('统计口径',explanation);
  if (!graph.nodes.length) {
    const empty = node('div',null,'directory-empty');
    empty.append(icon('network'),node('h3','当前范围没有可识别的学者节点'),node('p',metrics.totalPapers ?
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
  const graphHost = node('div',null,'network-viewer');
  const graphGrid = node('div',null,'network-grid');
  graphGrid.append(graphHost,chosen);
  if (graph.nodes.length) overview.append(graphGrid);
  else overview.append(chosen);
  const pathResult = node('div',null,'network-path-result');
  const evidence = node('section',null,'directory-surface network-evidence');
  for (const el of [chosen,pathResult,evidence]) el.setAttribute('aria-live','polite');
  const start = field('起点学者编号','start',{required:true,maxLength:80});
  const end = field('终点学者编号','end',{required:true,maxLength:80});
  if (graph.nodes.length) {
    const shortcut=button('查找最短路径',()=>{
      pathForm.scrollIntoView({block:'center'});
      (start.lastElementChild.value ? end : start).lastElementChild.focus({preventScroll:true});
    });
    shortcut.prepend(icon('path'));
    metricsBar.append(shortcut);
  }
  const choices = node('datalist');
  choices.id = 'network-scholars';
  for (const person of graph.nodes) choices.append(new Option(person.name,person.id));
  for (const field of [start,end]) {
    field.lastElementChild.setAttribute('list',choices.id);
    field.lastElementChild.placeholder = '输入编号或从图中选取';
  }
  const endpoint = (suffix, fields) => '/api/graph/' + suffix + '?' + params({...scope,...fields});
  const chart = graph.nodes.length ? drawGraph(graphHost,graph,adjacent,select,readEvidence,icon) : null;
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
    const name = node('h3',person.name);
    name.translate = false;
    name.append(node('span',person.id));
    const identity = node('div',null,'network-identity');
    const monogram = node('span',Array.from(person.name)[0],'directory-avatar');
    monogram.style.setProperty('--avatar',chart?.color(person.id) || palette[0]);
    monogram.setAttribute('aria-hidden','true');
    identity.append(monogram,name);
    const portal=link('学者门户','directory.html?' + params({view:'scholar',id:person.id,dataset:scope.dataset,revision:scope.revision}));
    portal.append(icon('arrow'));
    const heading=controls(node('span','选中学者'),portal);
    heading.classList.add('network-inspector-heading');
    chosen.replaceChildren(heading,identity,node('p','署名机构 · '+(Object.values(person.signatureInstitutions||{}).join('、')||'未知')),
      node('p','现任机构 · '+(person.institutionName||'未登记')),
      controls(button('设为起点',()=>assign(start,'起点')),button('设为终点',()=>assign(end,'终点'))),marker);
    if (edges?.length) {
      chosen.append(node('h4','直接合作者 · '+edges.length+' 位'),
        listPages(edges.slice().sort((a,b)=>b.weight-a.weight),edge=>{
          const id=other(edge,person.id);
          const neighbor=button(label(id),()=>select(people.get(id)));
          neighbor.translate=false;
          const proof=button(edge.weight+' 篇',()=>readEvidence(edge));
          proof.title='查看与'+people.get(id).name+'共同署名的论文';
          proof.append(icon('paper'));
          const row=controls(neighbor,proof);
          row.classList.add('network-partner');
          row.style.setProperty('--group-color',chart.color(id));
          return row;
        }));
    } else chosen.append(node('p',edges ? '本次筛选中没有与此学者共同署名的其他学者。' : '此学者未出现在当前网络中。'));
  }
  const selected = people.get(scope.scholar?.[0]) || graph.nodes[0];
  if (selected) {
    select(selected);
    if (scope.scholar?.[0] === selected.id) start.lastElementChild.value = selected.id;
  }

  async function readEvidence(edge,page = 0) {
    const sequence = ++currentEvidence;
    chart?.evidence(edge);
    if (document.fullscreenElement) await document.exitFullscreen().catch(()=>{});
    evidence.replaceChildren(node('p','正在读取共同论文…'));
    try {
      const data = await api(endpoint('evidence',{source:edge.source,target:edge.target,page,size:20}));
      if (!active() || sequence !== currentEvidence) return;
      const rows = node('ol');
      rows.start = page*data.size+1;
      for (const item of data.items) {
        const row = node('li');
        const paper = link(item.title,detailUrl(item,scope));
        paper.translate = false;
        row.append(paper);
        if (item.year) row.append(node('span',item.year));
        rows.append(row);
      }
      evidence.replaceChildren(node('h3','共同论文 · ' + data.total + ' 篇'),
        node('p',label(edge.source) + ' — ' + label(edge.target)),rows,
        button('返回图谱',()=>graphGrid.scrollIntoView({block:'nearest'})),
        button('关闭证据',()=>{ evidence.replaceChildren(); chart?.evidence(null); }));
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
      chart?.highlight(result.edges,result.hops===0 ? result.nodes[0]?.id : null);
      pathResult.replaceChildren(node('p',result.message));
      if (result.found) {
        pathResult.prepend(node('strong',result.nodes.map(person => person.name + '（' + person.id + '）').join(' → ') + ' · ' + result.hops + ' 跳'));
        if (result.edges.length) pathResult.append(listPages(result.edges,evidenceButton),button('在图中查看路径',()=>{
          chart?.highlight(result.edges);
          graphGrid.scrollIntoView({block:'nearest'});
        }));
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
  const pathHeading = node('h2','最短共著路径');
  pathHeading.prepend(icon('path'));
  path.append(pathHeading,pathForm,choices,pathResult,byName);
  output.append(path,evidence);
  return chart;
}
