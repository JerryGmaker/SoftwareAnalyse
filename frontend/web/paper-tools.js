// The same citation and batch export controls are used by the catalog and the personal library.
(() => {
  'use strict';
  const formats = {
    bib:['BibTeX','bib'], ris:['RIS','ris'], apa:['APA','txt'], gb:['GB/T 7714','txt'],
    csv:['CSV','csv'], xlsx:['Excel','xlsx']
  };
  const text = value => String(value ?? '').replace(/\s+/g, ' ').trim();
  const ui = label => globalThis.uiText?.(label) ?? label;
  const names = work => (work.contributors || []).map(p => text(p.name)).filter(Boolean);
  const year = work => text(work.year || work.dateValue?.match(/^\d{4}/)?.[0]);
  const originalId = w => text(w.sourceKey || w.primarySourceKey || w.identifier || w.doi);
  const provenance = w => [
    w.primarySourceName && ui('来源')+' '+text(w.primarySourceName),
    w.revision!=null && ui('目录 R')+w.revision,
    w.contentRevision!=null && ui('题录 R')+w.contentRevision,
    originalId(w) && ui('原始标识')+' '+originalId(w),
    w.lifecycleState==='RETRACTED' && ui('已撤稿')
  ].filter(Boolean).join(' · ');
  const doiUrl = w => w.doi ? 'https://doi.org/' + w.doi.split('/').map(encodeURIComponent).join('/') : '';
  const pages = d => text(d.pages || d.pageOrArticleNumber || d.articleNumber ||
    [d.firstPage, d.lastPage].filter(Boolean).join('-'));
  const tex = v => text(v).replace(/[\\{}$&#_%~^]/g, ch => ({
    '\\':'\\textbackslash{}', '~':'\\textasciitilde{}', '^':'\\textasciicircum{}'
  })[ch] || '\\' + ch);
  const punctuate = v => v && !/[。.!?？！]$/.test(v) ? v + '.' : v;
  function apaName(raw) {
    if (/[\p{Script=Han}\p{Script=Katakana}\p{Script=Hangul}]/u.test(raw)) return raw;
    const parts = raw.split(/\s+/);
    const comma = raw.indexOf(',');
    const family = comma > 0 ? raw.slice(0,comma) : parts.pop();
    const given = comma > 0 ? raw.slice(comma + 1).trim().split(/\s+/) : parts;
    if (!given.length || !given.every(p => /^[\p{L}.'-]+$/u.test(p))) return raw;
    return family + ', ' + given.map(s => s.split('-').filter(Boolean).map(p => p[0].toUpperCase() + '.').join('-')).join(' ');
  }
  function citation(w, format, index = 0) {
    const d = w.details || {};
    const authors = names(w), title = text(w.title), date = year(w);
    const venue = text(w.venue), volume = text(d.volume), issue = text(d.issue), pp = pages(d);
    const journal = w.type === 'PAPER', patent = w.type === 'PATENT';
    const url = doiUrl(w);
    const number = text(w.identifier);
    if (format === 'bib') {
      const key = String(w.id || index + 1).replace(/[^a-zA-Z0-9_-]/g,'');
      const data = {title, author:authors.join(' and '), year:date, [journal?'journal':'howpublished']:venue,
        volume, number:issue || number, pages:pp.replace(/(\d)\s*[-–]\s*(\d)/g,'$1--$2'), doi:w.doi, url,note:provenance(w)};
      const fields = Object.entries(data).filter(([,v]) => v).map(([k,v]) => '  ' + k + ' = {' + tex(v) + '}');
      return '@' + (journal && venue ? 'article' : 'misc') + '{work' + key + ',\n' + fields.join(',\n') + '\n}';
    }
    if (format === 'ris') {
      const [start,end] = pp.split(/\s*[-–]\s*/,2);
      return [['TY',journal?'JOUR':patent?'PAT':'GEN'],['TI',title],...authors.map(v => ['AU',v]),
        ['PY',date],['JO',venue],['VL',volume],['IS',issue],['SP',start],['EP',end],['DO',w.doi],
        ['UR',url],['AN',originalId(w)],['DB',w.primarySourceName],['N1',provenance(w)],['ER','']].filter(([k,v]) => v || k === 'ER')
        .map(([key,v]) => key + '  - ' + text(v)).join('\r\n');
    }
    const edition = volume + (issue ? '(' + issue + ')' : '');
    if (format === 'apa') {
      const list = authors.map(apaName);
      const by = list.length > 20 ? list.slice(0,19).join(', ') + ', … ' + list.at(-1)
        : list.length > 1 ? list.slice(0,-1).join(', ') + ', & ' + list.at(-1) : list[0];
      return [punctuate(by || title), '(' + (date || 'n.d.') + ').', by && punctuate(title),
        punctuate([venue,edition,pp,number].filter(Boolean).join(', ')),url].filter(Boolean).join(' ');
    }
    const by = authors.slice(0,3).join(', ') + (authors.length > 3 ? (/\p{Script=Han}/u.test(authors[0]) ? ', 等' : ', et al') : '');
    const kind = journal ? 'J' : patent ? 'P' : 'Z';
    const source = [venue,date,edition].filter(Boolean).join(', ') + (pp ? ': ' + pp : '');
    return ['[' + (index+1) + ']',punctuate(by),title + (number ? ': ' + number : '') + '[' + kind + '].',
      punctuate(source),w.doi && 'DOI: ' + text(w.doi) + '.'].filter(Boolean).join(' ');
  }

  function table(works) {
    return [['题名','作者或贡献者','年份','载体','DOI','成果编号','类型','被引次数','开放获取','数据集','成果 ID','目录版本','原始标识','来源','题录版本','记录状态'].map(ui),
      ...works.map(w => [w.title,names(w).join('、'),year(w),w.venue,w.doi,w.identifier,w.type,w.citationCount,
        w.oaStatus,ui(w.simulated ? '演示数据' : '真实数据'),w.id,w.revision,originalId(w),w.primarySourceName,w.contentRevision,w.lifecycleState].map(text))];
  }
  function csv(value) {
    // Always quote, and prevent a title or author from becoming a spreadsheet formula.
    return '"' + (/^[=+@-]/.test(value) ? "'" : '') + value.replaceAll('"','""') + '"';
  }

  // Small, uncompressed ZIP for a single, text-only OOXML worksheet. No network or external script.
  function archive(files) {
    const encode = value => new TextEncoder().encode(value);
    const parts = [], directory = [];
    let offset = 0, length = 0;
    function record(size, fields) {
      const view = new DataView(new ArrayBuffer(size));
      for (const [start,value,width] of fields)
        if (width === 2) view.setUint16(start,value,true); else view.setUint32(start,value,true);
      return view.buffer;
    }
    for (const [path,xml] of Object.entries(files)) {
      const name = encode(path), body = encode(xml);
      let crc = -1;
      for (const byte of body) {
        crc ^= byte;
        for (let i=0; i<8; i++) crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
      }
      const common = [[4,20,2],[12,33,2],[14,~crc],[18,body.length],[22,body.length],[26,name.length,2]];
      parts.push(record(30,[[0,0x04034b50],...common]),name,body);
      directory.push(record(46,[[0,0x02014b50],[4,20,2],...common.map(([n,v,w])=>[n+2,v,w]),[42,offset]]),name);
      offset += 30 + name.length + body.length;
      length += 46 + name.length;
    }
    const count = directory.length / 2;
    return new Blob([...parts,...directory,record(22,[[0,0x06054b50],[8,count,2],[10,count,2],[12,length],[16,offset]])],
      {type:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'});
  }
  function workbook(rows) {
    const width = rows.reduce((max,row)=>Math.max(max,row.length),1);
    function column(n) {
      let letters='';
      for(;n>0;n=Math.floor((n-1)/26))letters=String.fromCharCode(65+(n-1)%26)+letters;
      return letters;
    }
    const base = 'http://schemas.openxmlformats.org/';
    const main = base + 'spreadsheetml/2006/main';
    const rel = base + 'officeDocument/2006/relationships';
    const link = (kind,target) => '<Relationships xmlns="' + base + 'package/2006/relationships"><Relationship Id="rId1" Type="' + rel + '/' + kind + '" Target="' + target + '"/></Relationships>';
    const escape = v => v.replace(/[\u0000-\u001f\ufffe\uffff]/g,'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;');
    const body = rows.map((row,i) => '<row r="' + (i+1) + '">' + row.map((v,j) =>
      '<c r="' + column(j+1) + (i+1) + '" t="inlineStr"><is><t>' + escape(String(v??'')) + '</t></is></c>').join('') + '</row>').join('');
    const cols = Array.from({length:width},(_,i) => [55,32,10,34,32,20,14,12,16,15,40,14,32][i]||24).map((width,i) =>
      '<col min="' + (i+1) + '" max="' + (i+1) + '" width="' + width + '" customWidth="1"/>').join('');
    return archive({
      '[Content_Types].xml':'<Types xmlns="' + base + 'package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>',
      '_rels/.rels':link('officeDocument','xl/workbook.xml'),
      'xl/workbook.xml':'<workbook xmlns="' + main + '" xmlns:r="' + rel + '"><sheets><sheet name="'+ui('学术成果').trim()+'" sheetId="1" r:id="rId1"/></sheets></workbook>',
      'xl/_rels/workbook.xml.rels':link('worksheet','worksheets/sheet1.xml'),
      'xl/worksheets/sheet1.xml':'<worksheet xmlns="' + main + '"><cols>' + cols + '</cols><sheetData>' + body + '</sheetData><autoFilter ref="A1:' + column(width) + Math.max(1,rows.length) + '"/></worksheet>'
    });
  }
  function build(works, format) {
    if (format === 'xlsx') return workbook(table(works));
    const data = format === 'csv' ? '\ufeff' + table(works).map(row => row.map(csv).join(',')).join('\r\n')
      : works.map((w,i) => citation(w, format, i)).join('\r\n\r\n');
    // Keep the citation itself copyable in its standard style. The text download
    // includes a separate source index in the same order as the bibliography.
    const index = (format==='apa'||format==='gb') && works.some(w=>provenance(w))
      ? '\r\n\r\n'+ui('题录来源（按参考文献顺序）')+'\r\n'+works.map((w,i)=>'['+(i+1)+'] '+(provenance(w)||ui('来源未知'))).join('\r\n')
      : '';
    return new Blob([data + index + '\r\n'], {type:format === 'csv' ? 'text/csv;charset=utf-8' : 'text/plain;charset=utf-8'});
  }
  function save(blob, name) {
    const link = document.createElement('a');
    link.download = name;
    link.href = URL.createObjectURL(blob);
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 30000);
  }
  function exportBar(items) {
    const selection = typeof items === 'function' ? items : () => items;
    const box = document.createElement('div');
    box.className = 'export-bar';
    const select = document.createElement('select');
    select.setAttribute('aria-label','导出格式');
    for (const [key,[label]] of Object.entries(formats)) select.add(new Option(label,key));
    const button = document.createElement('button');
    button.className = 'secondary-button';
    button.type = 'button';
    button.textContent = typeof items === 'function' ? '批量导出' : '导出 ' + items.length + ' 条';
    button.addEventListener('click', async () => {
      button.disabled=true;
      try {
        const works = await selection();
        if (!works.length) return;
        save(build(works,select.value), ui('学术成果-') + works.length + '.' + formats[select.value][1]);
      } finally { button.disabled=false; }
    });
    box.append(select,button);
    return box;
  }
  function cite(work) {
    const box = document.createElement('details');
    box.className = 'citation';
    const summary = document.createElement('summary');
    summary.textContent = '引用与导出';
    const bar = exportBar([work]);
    const select = bar.querySelector('select');
    select.value = 'gb';
    const output = document.createElement('textarea');
    output.readOnly = true;
    output.setAttribute('aria-label','引文预览');
    const copy = document.createElement('button');
    copy.className = 'secondary-button';
    copy.type = 'button';
    function refresh() {
      copy.hidden = output.hidden = ['xlsx','csv'].includes(select.value);
      output.value = output.hidden ? '' : citation(work,select.value);
      copy.textContent = '复制引文';
    }
    copy.addEventListener('click', async () => {
      try { await navigator.clipboard.writeText(output.value); copy.textContent = '已复制'; }
      catch { output.select(); copy.textContent = '请手动复制'; }
    });
    select.addEventListener('change', refresh);
    box.addEventListener('toggle', () => { if (box.open) refresh(); });
    box.addEventListener('academic-refresh-citation', refresh);
    refresh();
    bar.append(copy);
    const hint = document.createElement('small');
    hint.textContent = '按已收录字段生成，投稿前请核对作者姓名、文献类型和卷期页码。';
    box.append(summary,bar,output,hint);
    return box;
  }
  const api = {exportBar, cite, save, build, citation, workbook};
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else {
    window.PaperTools = api;
    window.addEventListener('academic-languagechange', () => {
      for (const box of document.querySelectorAll('details.citation[open]')) {
        box.dispatchEvent(new Event('academic-refresh-citation'));
      }
    });
  }
})();
