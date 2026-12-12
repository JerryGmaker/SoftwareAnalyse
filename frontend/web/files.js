(() => {
  'use strict';
  const {api,panel,field,val,muted,row,button,el,token,msg}=Hub;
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
        if(team && !confirm('确认有权让当前及后续组员下载此 PDF？'))return;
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
        }),muted(item.fileName+' · '+item.permissionNote));
        if(item.mine) actions.append(button('使版本失效',async()=>{
          if(!confirm('使此版本失效并清除文件内容？'))return;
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
