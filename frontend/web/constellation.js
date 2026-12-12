// A topic navigator, not a model of the author network. Only the topic links carry data.
// Render once at rest. Panning and pointer interaction redraw at most once per frame.
(() => {
  'use strict';
  const TAU = Math.PI * 2;
  function mount(host) {
    const canvas = document.createElement('canvas');
    canvas.setAttribute('aria-hidden','true');
    canvas.style.cssText = 'display:block;width:100%;height:100%;pointer-events:none';
    host.prepend(canvas);
    const ctx = canvas.getContext('2d',{alpha:true});
    if (!ctx) return;
    const labels = [...host.querySelectorAll('a')];
    let seed = 90271;
    const random = () => (seed = seed * 16807 % 2147483647) / 2147483647;
    const signed = () => random() * 2 - 1;
    const tau = () => random() * TAU;
    const gaussian = () => Math.sqrt(-2 * Math.log(random())) * Math.cos(tau());
    const stars = Array.from({length:480},() => [random(),random(),random()]);
    const blue = [85,154,255], violet = [150,90,255], ice = [94,214,255];
    const rgb = (color,alpha) => 'rgba(' + color.join(',') + ',' + alpha + ')';
    const groups = [
      {x:-.59,y:-.53,z:.34,tint:ice},{x:.61,y:-.44,z:.22,tint:violet},
      {x:.42,y:.61,z:.4,tint:[200,121,255]},{x:-.72,y:.36,z:.43,tint:blue}
    ];
    // A central cloud and four small satellite clusters, with local edges in 3D.
    const nodes = [{x:0,y:0,z:.07,tint:[145,163,255],size:8},...groups.map(g => ({...g,size:5}))];
    for (let i=0;i<186;i++) {
      const cluster = i < 104 ? nodes[0] : groups[i%4];
      const width = i < 104 ? .59 : .25;
      const x = cluster.x + gaussian()*width, y = cluster.y + gaussian()*width*.67;
      const z = cluster.z + gaussian()*width*.7;
      nodes.push({x,y,z,tint:random()<.13?ice:x+signed()*.4>0? violet:blue,size:.38 + Math.pow(random(),4)*2.4});
    }
    const edges = [];
    for (let i=0;i<nodes.length;i++) {
      const a = nodes[i];
      nodes.map((b,j)=>[j,Math.hypot(a.x-b.x,a.y-b.y,a.z-b.z)])
        .sort((a,b)=>a[1]-b[1]).slice(1,i<5?16:5).forEach(([j,d])=>{
          if (i<j && d < .8) edges.push([i,j,d]);
        });
    }
    const dust = Array.from({length:1560},()=>{
      const a=tau(),r=.64 + gaussian()*.19;
      return [r*Math.cos(a),r*Math.sin(a),.19*gaussian(),random()];
    });
    const ribbons = [
      {x:1.24,y:.41,r:-.31,f:1.21,t:3.4,c:blue},
      {x:1.13,y:.40,r:.38,f:.14,t:2.4,c:violet},
      {x:.78,y:.49,r:-.83,f:3.2,t:2.26,c:ice}
    ];
    const convert = (a,b,t) => a.map((value,i)=>Math.round(value*(1-t)+b[i]*t));
    const swatches = Array.from({length:32},(_,i)=>convert([54,159,255],[174,86,255],i/31));
    let angle=0, elevation=0, focus=-1, frame, drag, lastW, lastH, visible=true;
    function draw() {
      frame = null;
      const w = host.clientWidth, h = host.clientHeight;
      if (!w || !h || !visible) return;
      const scale = Math.min(devicePixelRatio || 1,2,Math.sqrt(2600000/(w*h)));
      if (lastW !== w*scale || lastH !== h*scale) {
        lastW = w*scale; lastH = h*scale;
        canvas.width = Math.round(lastW); canvas.height = Math.round(lastH);
      }
      ctx.setTransform(scale,0,0,scale,0,0);
      ctx.clearRect(0,0,w,h);
      const slim = h>w*.82;
      const cx=w*.5, cy=h*(slim?.51:.50), unit=Math.min(w*.34,h*.65);
      const rx=unit, ry=Math.min(h*.56,unit*.89);
      const pointScale=Math.min(1,Math.max(.44,unit/174));
      const ca=Math.cos(angle),sa=Math.sin(angle),cc=Math.cos(elevation),ss=Math.sin(elevation);
      const radial = (x,y,r,color,alpha) => {
        const grad=ctx.createRadialGradient(x,y,0,x,y,r);
        grad.addColorStop(0,rgb(color,alpha));grad.addColorStop(.28,rgb(color,alpha*.56));
        grad.addColorStop(.64,rgb(color,alpha*.15));grad.addColorStop(1,rgb(color,0));
        ctx.fillStyle=grad;ctx.fillRect(x-r,y-r,r*2,r*2);
      };
      function dot(x,y,r,color,alpha) {
        ctx.fillStyle=rgb(color,alpha);
        ctx.beginPath();ctx.arc(x,y,r,0,TAU);ctx.fill();
      }
      ctx.globalCompositeOperation='lighter';
      radial(cx-rx*.5,cy,unit*1.03,[27,71,239],.24);
      radial(cx+rx*.51,cy+15,unit*.96,[116,35,229],.27);
      radial(cx,cy,unit*.83,[55,77,220],.2);
      for(const [x,y,mag] of stars) dot(x*w,y*h,(mag*.83+.14)*pointScale,[158,185,255],.12+mag*.54);
      ctx.save();
      ctx.translate(cx,cy);
      for (let i=0;i<ribbons.length;i++) {
        const arc=ribbons[i];
        ctx.save();
        ctx.rotate(arc.r+Math.sin(angle+i)*.09+elevation*.18);
        ctx.lineWidth=.75;
        ctx.strokeStyle=rgb(arc.c,.29);
        ctx.beginPath();ctx.ellipse(0,0,rx*arc.x,ry*arc.y,0,0,TAU);ctx.stroke();
        ctx.setLineDash([1,6]);ctx.strokeStyle=rgb(arc.c,.49);
        ctx.beginPath();ctx.ellipse(0,0,rx*arc.x+12,ry*arc.y+9,0,0,TAU);ctx.stroke();
        ctx.setLineDash([]);
        const start = arc.f+angle;
        for(let j=0;j<26;j++) {
          const v = j/25;
          ctx.strokeStyle=rgb(arc.c,.008+.030*Math.pow(1-v,2));
          ctx.beginPath();
          ctx.ellipse(0,0,rx*(arc.x+v*.07),ry*(arc.y-v*.15),v*.18,start,start+arc.t);
          ctx.stroke();
        }
        for (let j=0;j<3;j++) {
          const a=start+.46+j*2.1, x=rx*arc.x*Math.cos(a),y=ry*arc.y*Math.sin(a);
          radial(x,y,13*pointScale,arc.c,.82);dot(x,y,2.1*pointScale,[236,245,255],.95);
        }
        ctx.restore();
      }
      ctx.restore();
      for(const [x,y,z,mag] of dust) {
        const X=x*ca-y*sa, Y=y*ca+x*sa;
        const u=cx+rx*X, v=cy+ry*(Y*.54+z-X*.33+elevation*Y*.45);
        dot(u,v,(mag*.88+.08)*pointScale,swatches[Math.max(0,Math.min(31,Math.floor(16+X*18)))],.09+mag*.55);
      }
      const points = nodes.map(({x,y,z},i) => {
        const a = ca*x-sa*z, b = sa*x+ca*z;
        const depth = cc*b+ss*y;
        const zoom=1+depth*.19;
        // Dock the accessible topic buttons so rotation cannot hide a choice.
        if (i>=1 && i<=4) return [cx+rx*x,cy+ry*y,z];
        return [cx+rx*a*zoom,cy+ry*(cc*y-ss*b)*zoom,depth];
      });
      const tint=focus>=0?groups[focus].tint:null;
      for (const [i,j,d] of edges) {
        const [x,y,z]=points[i],[u,v,q]=points[j];
        const lit=focus>=0 && (i===focus+1 || j===focus+1);
        const color=lit?tint:(x+u)/2<cx?blue:violet;
        ctx.lineWidth=(lit?1.3:i<5?.93:.66)*pointScale;
        ctx.strokeStyle=rgb(color,lit?.76:Math.max(.04,.28+(z+q)*.13-d*.23));
        ctx.beginPath();ctx.moveTo(x,y);ctx.lineTo(u,v);ctx.stroke();
      }
      // The spokes lead to search shortcuts. Paper-level connections live in the directory.
      for(let i=1;i<5;i++){
        const [x,y]=points[i];
        const [ox,oy]=points[0];
        ctx.beginPath();ctx.moveTo(ox,oy);ctx.quadraticCurveTo((ox+x)/2+(i%2?18:-22),(oy+y)/2-14,x,y);
        ctx.strokeStyle=rgb(nodes[i].tint,focus===i-1?.98:.6);ctx.lineWidth=focus===i-1?1.8:.95;ctx.stroke();
        const label=labels[i-1];
        if (label) {
          label.style.left = (x+(x<cx?-12:12))+'px';
          label.style.top = y+'px';
          label.style.transform = x<cx?'translate(-100%,-50%)':'translateY(-50%)';
        }
      }
      for(let i=nodes.length-1;i>=0;i--){
        const {size,tint:color}=nodes[i], [x,y,z]=points[i];
        const r=Math.max(.33,size*(1+z*.25))*(focus===i-1&&i>0?1.45:1)*pointScale;
        if(r>1.6) radial(x,y,r*6,color,.56);
        if(i<5) {
          radial(x,y,r*4,color,.63);
          for(const pad of [5,11]){
            ctx.beginPath();ctx.arc(x,y,r+pad*pointScale,0,TAU);ctx.lineWidth=.75;ctx.strokeStyle=rgb(color,pad===5?.75:.36);ctx.stroke();
          }
        }
        dot(x,y,r,color,.8);
        dot(x,y,r*.59,[221,238,255],.68);
      }
      ctx.globalCompositeOperation='source-over';
    }
    function refresh() { if (!frame && visible) frame=requestAnimationFrame(draw); }
    const intersect = new IntersectionObserver(([entry]) => {visible=entry.isIntersecting;refresh()});
    intersect.observe(host);
    new ResizeObserver(refresh).observe(host);
    if (!labels.length) return;
    labels.forEach((link,i)=>{
      for(const type of ['pointerenter','focus']) link.addEventListener(type,()=>{focus=i;refresh()});
      for(const type of ['pointerleave','blur']) link.addEventListener(type,()=>{focus=-1;refresh()});
    });
    host.addEventListener('pointerdown',event=>{
      if (event.button!==0 || event.target.closest('a,button')) return;
      host.setPointerCapture(event.pointerId);
      drag={x:event.clientX,y:event.clientY,angle,elevation};
      host.classList.add('rotating');
    });
    host.addEventListener('pointermove',event=>{
      if(!drag) return;
      angle=drag.angle+(event.clientX-drag.x)*.009;
      elevation=Math.max(-.65,Math.min(.65,drag.elevation+(event.clientY-drag.y)*.009));
      refresh();
    });
    host.addEventListener('lostpointercapture',()=>{drag=null;host.classList.remove('rotating')});
    host.addEventListener('keydown',event=>{
      if(event.target !== host) return;
      if(event.key==='ArrowLeft') angle-=.22;
      else if(event.key==='ArrowRight') angle+=.22;
      else if(event.key==='Home') elevation=angle=0;
      else return;
      event.preventDefault();refresh();
    });
  }
  document.querySelectorAll('.constellation').forEach(mount);
})();
