(() => {
  'use strict';
  const {api,panel,field,val,muted,row,button,el,token,msg}=Hub;
  function pdfReader(path,item,opener) {
    const dialog=el('dialog',null,'pdf-reader');
    dialog.setAttribute('aria-label','阅读与高亮');
    const title=el('h2',item.fileName);
    title.translate=false;
    const status=el('p',null,'pdf-status');
    status.setAttribute('role','status');
    const version=el('p',null,'pdf-version');
    const stage=el('div',null,'pdf-stage');
    const paper=el('div',null,'pdf-paper');
    const notes=el('ol',null,'pdf-notes');
    const note=field('私人批注（可选）','','area',1000);
    note.input.rows=3;
    const editor=el('section',null,'pdf-editor');
    const page=el('input');
    page.type='number';page.min=1;page.value=1;page.setAttribute('aria-label','页码');
    const total=el('span');
    const session=token();
    let current=1,pages=1,busy=false,draft=null,start=null,drawing=true;
    const abort=new AbortController();
    function action(label,fn,cls='secondary-button') {
      const control=el('button',label,cls);
      control.type='button';
      control.onclick=fn;
      return control;
    }
    function close() {
      if ((draft||val(note))&&!confirm(Hub.t('关闭后将放弃未保存的高亮和批注，确定关闭？'))) return;
      dialog.close();
    }
    const exit=action('关闭',close);
    const previous=action('上一页',()=>go(current-1));
    const next=action('下一页',()=>go(current+1));
    const jump=action('跳转',()=>go(Number(page.value)));
    const retry=action('重新读取',()=>read(current));
    retry.hidden=true;
    page.onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();jump.click();}};
    const mode=action('框选高亮',()=>{
      drawing=!drawing;
      mode.setAttribute('aria-pressed',String(drawing));
      paper.classList.toggle('drawing',drawing);
      status.textContent=drawing?'拖动框选，或按方向键移动选区。':'已切换至滚动阅读，再次点按可继续框选。';
    });
    mode.setAttribute('aria-pressed','true');
    paper.classList.add('drawing');
    paper.tabIndex=0;
    paper.setAttribute('aria-label','PDF 页面，方向键移动选区，按住 Shift 调整宽高');
    const save=action('保存高亮',()=>{
      if (!draft||busy) return;
      if (draft.width<1||draft.height<1) {status.textContent='请拖动选择有效区域。';return;}
      read(current,'POST',{...draft,note:val(note)});
    },'primary-button');
    const reset=action('清除选区',()=>{clear();status.textContent='';paper.focus();});
    const selection=el('span',null,'pdf-mark pdf-draft');
    const hint=el('p','拖动框选，或在页面上用方向键移动选区，按住 Shift 调整宽高。再次点按「框选高亮」可切换为滚动阅读。','pdf-hint');
    const count=el('h3','本页高亮');
    function update() {
      previous.disabled=busy||current<=1;
      next.disabled=busy||current>=pages;
      page.disabled=jump.disabled=mode.disabled=busy;
      reset.disabled=busy||!draft;
      save.disabled=busy||!draft||!draft.width||!draft.height;
      note.input.disabled=busy;
      paper.setAttribute('aria-busy',String(busy));
      for (const b of notes.querySelectorAll('button')) b.disabled=busy;
    }
    function clear() {
      start=null;draft=null;selection.remove();note.input.value='';update();
    }
    function place(box,rect) {
      for(const [prop,key] of [['left','x'],['top','y'],['width','width'],['height','height']])
        box.style[prop]=rect[key]/10+'%';
    }
    function draw(rect) {
      draft=rect;
      place(selection,draft);
      if (!selection.isConnected)paper.append(selection);
      update();
    }
    function point(e) {
      const r=paper.getBoundingClientRect();
      const value=n=>Math.max(0,Math.min(1000,Math.round(n*1000)));
      return {x:value((e.clientX-r.left)/r.width),y:value((e.clientY-r.top)/r.height)};
    }
    paper.onpointerdown=e=>{
      if (!drawing||busy||e.button!==0||!e.isPrimary||!paper.querySelector('img'))return;
      e.preventDefault();
      paper.focus({preventScroll:true});
      paper.setPointerCapture(e.pointerId);
      start={...point(e),id:e.pointerId};
    };
    paper.onpointermove=e=>{
      if (!start||start.id!==e.pointerId||busy)return;
      const end=point(e);
      draw({x:Math.min(start.x,end.x),y:Math.min(start.y,end.y),
        width:Math.abs(start.x-end.x),height:Math.abs(start.y-end.y)});
    };
    paper.onpointerup=e=>{
      if (!start||start.id!==e.pointerId)return;
      const end=point(e);
      if (Math.abs(start.x-end.x)>0&&Math.abs(start.y-end.y)>0)paper.onpointermove(e);
      else draw({x:Math.min(800,end.x),y:Math.min(968,end.y),width:200,height:32});
      start=null;
      status.textContent='已框选，可补充批注后保存。';
    };
    paper.onpointercancel=paper.onlostpointercapture=()=>{start=null;};
    paper.onkeydown=e=>{
      const dir={ArrowRight:[1,0],ArrowLeft:[-1,0],ArrowUp:[0,-1],ArrowDown:[0,1]}[e.key];
      if (!dir||busy||!drawing||!paper.querySelector('img')) return;
      e.preventDefault();
      const rect={...(draft||{x:350,y:320,width:300,height:45})};
      for (const [i,pos,size] of [[0,'x','width'],[1,'y','height']]) {
        const delta=dir[i]*(e.altKey?1:10);
        if(e.shiftKey)rect[size]=Math.max(1,Math.min(1000-rect[pos],rect[size]+delta));
        else rect[pos]=Math.max(0,Math.min(1000-rect[size],rect[pos]+delta));
      }
      draw(rect);
      status.textContent='选区（千分比）左 '+rect.x+'，上 '+rect.y+'，宽 '+rect.width+'，高 '+rect.height;
    };
    function markRow(mark,i) {
      const area=el('span',null,'pdf-mark');
      place(area,mark);paper.append(area);
      const line=el('li');
      const text=el('p',mark.note||'未添加文字');
      if(mark.note)text.translate=false;
      const locate=action('定位 '+(i+1),()=>{
        paper.querySelectorAll('.located').forEach(node=>node.classList.remove('located'));
        area.classList.add('located');
        area.scrollIntoView({block:'center',inline:'nearest'});
      });
      const remove=action('删除高亮',()=>{
        if (busy||!confirm(Hub.t('删除这条私人高亮及批注？')))return;
        read(current,'DELETE',mark.id);
      });
      line.append(text,row(locate,remove));notes.append(line);
    }
    function go(n) {
      if(!Number.isInteger(n)||n<1||n>pages){status.textContent='页码范围为 1 至 '+pages+'。';return;}
      if ((draft||val(note))&&!confirm(Hub.t('翻页将放弃未保存的内容，确定继续？'))){page.value=current;return;}
      clear();read(n);
    }
    async function read(n,method='GET',data) {
      if (busy)return;
      busy=true;update();retry.hidden=true;
      status.textContent=method==='GET'?'正在读取页面…':'正在更新私人高亮…';
      const target=path+'/pages/'+n;
      let refreshed=false;
      try {
        if (token()!==session)throw Error('账号已切换，请关闭后重新登录。');
        const signal=AbortSignal.any([abort.signal,AbortSignal.timeout(45000)]);
        if (method!=='GET') {
          if (method==='POST') await api(target,method,data,false,signal);
          else await api(path+'/marks/'+encodeURIComponent(data),method,undefined,false,signal);
          if (method==='POST')clear();
          refreshed=true;
        }
        const result=await api(target,'GET',undefined,false,signal);
        if(!dialog.open)return;
        current=result.page;pages=result.pages;
        page.value=current;page.max=pages;total.textContent='/ '+pages;
        const img=el('img');
        img.alt='PDF 第 '+current+' 页';img.draggable=false;
        img.src='data:image/png;base64,'+result.png;
        paper.replaceChildren(img);notes.replaceChildren();
        (result.marks||[]).forEach(markRow);
        if (draft) draw(draft);
        version.textContent='v'+result.revision+(result.newer?' · 已有更新版本，请在新版重新核对页码与高亮位置。':' · 高亮与批注仅自己可见');
        count.textContent='本页高亮 · '+notes.children.length;
        status.textContent=method==='POST'?'高亮已保存。':method==='DELETE'?'高亮已删除。':'第 '+current+' 页';
        if(method==='GET') stage.scrollTop=0;
      } catch(error) {
        if(!dialog.open)return;
        paper.replaceChildren();notes.replaceChildren();count.textContent='本页高亮';
        status.textContent=(refreshed?'已更新，页面重载失败。':'')+error.message;
        retry.hidden=false;
        if (token()!==session||[401,403,404].includes(error.status))clear();
      } finally {busy=false;update();}
    }
    const bar=row(title,exit);bar.classList.add('pdf-heading');
    const toolbar=row(previous,page,total,jump,next,mode);
    toolbar.classList.add('pdf-toolbar');
    const body=el('div',null,'pdf-body');
    stage.append(paper);
    editor.append(el('h3','私人高亮'),hint,note,row(save,reset),count,notes);
    body.append(stage,editor);
    dialog.append(bar,toolbar,version,row(status,retry),body);
    dialog.oncancel=e=>{e.preventDefault();close();};
    const retire=()=>dialog.close();
    window.addEventListener('pagehide',retire,{once:true});
    dialog.onclose=()=>{
      abort.abort();window.removeEventListener('pagehide',retire);
      dialog.remove();opener.focus();
    };
    document.body.append(dialog);dialog.showModal();read(1);
  }
  window.researchFiles=(workId,team,readOnly=false)=>{
    const area=el('details');
    area.append(el('summary',team?'组内附件':'私人 PDF 与版本'));
    const inner=el('div',null,'hub-stack');
    const path='research-files?'+new URLSearchParams({workId,...(team?{team}:{})});
    async function load(){
      const rows=await api(path);
      const file=field('选择 PDF（最多 5 MiB）','','file');
      file.input.accept='application/pdf,.pdf';
      const note=field(team?'请说明向组员提供文件的授权依据':'个人保存权限说明','','text',600);
      const send=button('上传新版本',async()=>{
        const doc=file.input.files[0];
        if(!doc || doc.size>5242880 || !doc.name.toLowerCase().endsWith('.pdf') || !val(note))
          throw Error('请选择 5 MiB 以内的 PDF，并填写授权说明。');
        if(team && !confirm(Hub.t('确认有权让当前及后续组员下载此 PDF？')))return;
        const response=await fetch('/api/'+path,{method:'POST',credentials:'omit',redirect:'error',
          headers:{Authorization:'Bearer '+token(),'Content-Type':'application/pdf','X-File-Name':encodeURIComponent(doc.name),
            'X-Permission':encodeURIComponent(val(note))},body:doc});
        if(!response.ok)throw Error((await response.json()).message || '上传失败');
        await load();
      });
      inner.replaceChildren(...(readOnly?[]:[file,note,send]),muted('仅上传获授权的内容。公开书单、讨论和模型无法访问附件。'));
      for(const item of rows){
        const path='research-files/'+item.id;
        const actions=row(button('下载 v'+item.revision,async()=>{
          const response=await fetch('/api/'+path,{cache:'no-store',redirect:'error',credentials:'omit',headers:{Authorization:'Bearer '+token()}});
          if(!response.ok)throw Error('文件已失效或当前无权读取。');
          PaperTools.save(await response.blob(),item.fileName);
        }),Hub.raw(muted(item.fileName+' · '+item.permissionNote)));
        actions.append(button('阅读与高亮',opener=>pdfReader(path,item,opener)));
        if(item.mine) actions.append(button('使版本失效',async()=>{
          if(!confirm(Hub.t('使此版本失效并清除文件内容？')))return;
          await api(path,'DELETE');await load();
        }));
        inner.append(actions);
      }
    }
    area.append(inner);
    area.ontoggle=async()=>{if(area.open)try{await load()}catch(error){msg(error.message,true)}};
    return area;
  };
})();
