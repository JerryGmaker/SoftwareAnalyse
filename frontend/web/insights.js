// Rendering stays independent of query routing and the active fetch lifecycle.
window.AcademicInsights = Object.freeze({
  create(ui) {
    'use strict';
    const {statistics, detail, el, types, format, routeLink, externalLink, directoryLink, notice, render} = ui;
    const roles = { AUTHOR: '作者', INVENTOR: '发明人', PI: '负责人', AWARDEE: '完成人' };
    const dates = { publication_date: '出版时间', grant_date: '授权时间', funding_year: '资助年度', award_year: '奖励年度' };
    const identifiers = {
      application_number: '申请号', approval_number: '批准号', award_project_number: '奖励项目编号',
      department_number: '科学部编号', scientific_department_number: '科学部编号', source_number: '来源编号'
    };

    function svgNode(tag, attributes) {
      const node = document.createElementNS('http://www.w3.org/2000/svg',tag);
      for (const [key,value] of Object.entries(attributes)) node.setAttribute(key,String(value));
      return node;
    }

    function insightIcon(name) {
      const paths = {
        stack:'M12 3 2 8l10 5 10-5-10-5Zm-10 9 10 5 10-5M2 16l10 5 10-5',
        page:'M5 3h9l5 5v13H5zM14 3v6h5M9 13h6m-6 4h4',
        quote:'M10 6H4v6h5c0 3-2 5-5 6m16-12h-6v6h5c0 3-2 5-5 6',
        access:'M6 11h12v10H6zM9 11V8a5 5 0 0 1 10 0M12 15v2',
        left:'M20 12H4m7 7-7-7 7-7',
        bars:'M4 20V10m5 10V4m6 16v-7m5 7V7',
        line:'M3 19h18M3 14l6-7 5 4 7-8',
        font:'M3 20 10 4l7 16M6 14h8m2-6h6m-3-3v6',
        references:'M5 5h14v14H5zM9 9h6m-6 5h6M2 9h4m-4 5h4',
        abstract:'M4 5h16M4 10h16M4 15h16M4 20h9',
        people:'M7 13a4 4 0 1 0 0-8 4 4 0 0 0 0 8ZM1 20a6 6 0 0 1 12 0M15 5a4 4 0 0 1 0 8m2 1a6 6 0 0 1 5 6',
        source:'M10 14a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-2 2m3 4a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l2-2',
        edit:'M4 16 16 4a3 3 0 0 1 4 4L8 20H4zM14 6l4 4M12 20h8'
      };
      const svg = svgNode('svg',{viewBox:'0 0 24 24','aria-hidden':true,class:'insight-icon'});
      svg.append(svgNode('path',{d:paths[name]}));
      return svg;
    }

    function shortenList(host, list, limit, label) {
      if (list.childElementCount <= limit) return;
      const remaining = [...list.children].slice(limit);
      const toggle = el('button','insight-more');
      toggle.type = 'button';
      function expand(open) {
        for (const row of remaining) row.hidden = !open;
        toggle.setAttribute('aria-expanded',String(open));
        toggle.textContent = open ? '收起列表' : '查看全部 ' + format.format(list.childElementCount) + ' ' + label;
      }
      expand(false);
      toggle.addEventListener('click', () => {
        const collapsing = toggle.getAttribute('aria-expanded') === 'true';
        expand(!collapsing);
        if (collapsing && toggle.getBoundingClientRect().top < 88) toggle.scrollIntoView({block:'center'});
      });
      host.append(toggle);
    }

    const shareFormat = new Intl.NumberFormat('zh-CN',{style:'percent', maximumFractionDigits:1});
    function share(count, total) {
      if (!total) return '—';
      if (count > 0 && count / total < .001) return '<0.1%';
      return shareFormat.format(count / total);
    }

    function statSection(title, note, className = '') {
      const box = el('section', 'stat-section ' + className);
      box.append(el('h3', '', title));
      if (note) box.append(el('p','stat-note',note));
      return box;
    }

    function yearLine(rows, peak) {
      const chart = svgNode('svg',{viewBox:'0 0 100 100',preserveAspectRatio:'none','aria-hidden':true,class:'year-line'});
      const gradient = svgNode('linearGradient',{id:'year-hue',x2:'0',y2:'100%'});
      gradient.append(svgNode('stop',{offset:'0%','stop-color':'#7589ff','stop-opacity':.43}),
        svgNode('stop',{offset:'100%','stop-color':'#7859fe','stop-opacity':.02}));
      const step = 100 / rows.length;
      const points = rows.map(({count},i) => ((i + .5) * step) + ',' + (100 - count / peak * 100)).join(' ');
      chart.append(gradient,svgNode('polygon',{
        points:step/2 + ',100 ' + points + ' ' + (100-step/2) + ',100', fill:'url(#year-hue)'
      }),svgNode('polyline',{points,fill:'none',stroke:'currentColor','stroke-width':2.6,'vector-effect':'non-scaling-stroke'}));
      return chart;
    }

    function statYears(rows) {
      const dated = rows.filter(row => row.year != null).sort((a,b) => a.year - b.year);
      const unknown = rows.find(row => row.year == null);
      const note = [dated.length && '选择年份查看成果',unknown && format.format(unknown.count) + ' 项年份未知'].filter(Boolean);
      const box = statSection('年度分布',note.join(' · '),'stat-years');
      if (!dated.length) return box;
      const bars = el('div', 'year-chart');
      const peak = Math.max(1, ...dated.map(item => item.count));
      const columnWidth = Math.max(40, format.format(peak).length * 9 + 10);
      const controls = el('div','year-controls');
      const range = el('select', 'year-range-picker');
      range.setAttribute('aria-label','选择图表年份范围');
      controls.append(range);
      // A missing year has an unknown count. Never interpolate across a gap.
      const contiguous = dated.length > 1 && dated.every(({year},i) => !i || year - dated[i-1].year === 1);
      if (contiguous) {
        const modes = el('div','chart-modes');
        for (const [mode,label] of [['bars','柱状图'],['line','折线图']]) {
          const button = el('button');
          button.type = 'button';
          button.title = label;
          button.setAttribute('aria-label',label);
          button.setAttribute('aria-pressed',String(mode === 'bars'));
          button.append(insightIcon(mode));
          button.addEventListener('click', () => {
            bars.classList.toggle('line-mode',mode === 'line');
            for (const choice of modes.children) choice.setAttribute('aria-pressed',String(choice === button));
          });
          modes.append(button);
        }
        controls.append(modes);
      }
      let size = 0;
      let selectedOffset = 0;
      function update() {
        bars.replaceChildren();
        const end = dated.length - range.selectedIndex * size;
        const shown = dated.slice(Math.max(0,end - size),end);
        if (contiguous && shown.length > 1) bars.append(yearLine(shown,peak));
        for (const row of shown) {
          const text = format.format(row.count);
          const link = routeLink('', {view:null, page:null, from:row.year, to:row.year}, 'year-column');
          link.setAttribute('aria-label', '查看 ' + row.year + ' 年的 ' + text + ' 项成果');
          const fill = el('i');
          fill.style.height = (row.count / peak * 100) + '%';
          fill.append(el('strong', '', text));
          link.append(fill,el('span','',row.year));
          bars.append(link);
        }
      }
      // Keep the selected period in view when the chart changes width.
      function groupYears(nextSize) {
        if (nextSize === size) return;
        size = nextSize;
        range.replaceChildren();
        for (let end = dated.length; end > 0; end -= size) {
          const first = dated[Math.max(0,end - size)].year;
          const last = dated[end - 1].year;
          range.add(new Option(first === last ? String(first) : first + ' – ' + last));
        }
        range.hidden = range.length <= 1;
        range.selectedIndex = Math.floor(selectedOffset / size);
        update();
      }
      range.addEventListener('change', () => {
        selectedOffset = range.selectedIndex === 0 ? 0 : Math.min(dated.length,(range.selectedIndex + 1) * size) - 1;
        update();
      });
      box.querySelector('h3').after(controls);
      box.append(bars);
      groupYears(10);
      if ('ResizeObserver' in window) {
        const observer = new ResizeObserver(([entry]) => {
          if (!bars.isConnected) return observer.disconnect();
          if (entry.contentRect.width) groupYears(Math.max(1,Math.min(10,Math.floor(entry.contentRect.width / columnWidth))));
        });
        observer.observe(bars);
      }
      return box;
    }

    function statTypes(rows, total) {
      const box = statSection('成果类型','选择类型查看成果','stat-types');
      const ring = el('div','type-ring');
      const dial = svgNode('svg',{viewBox:'0 0 120 120','aria-hidden':true});
      const circle = {cx:60,cy:60,r:49,pathLength:100,fill:'none','stroke-width':13};
      dial.append(svgNode('circle',{...circle,stroke:'var(--line)'}));
      const center = el('div');
      center.setAttribute('aria-hidden','true');
      ring.append(dial,center);
      const legend = el('ul','type-key');
      const palette = {PAPER:'#8097ff',PATENT:'#42d8cf',PROJECT:'#bd8aff',AWARD:'#f8bd76'};
      function highlight(row) {
        const number = row ? share(row.count,total) : format.format(total);
        ring.classList.toggle('wide-total',number.length >= 7);
        center.replaceChildren(el('strong','',number),el('span','',row ? types[row.type] || row.type : '成果总数'));
        for (const segment of dial.querySelectorAll('[data-type]')) segment.classList.toggle('picked',segment.dataset.type === row?.type);
        for (const entry of legend.children) entry.classList.toggle('picked',entry.dataset.type === row?.type);
      }
      let offset = 0;
      for (const row of [...rows].sort((a,b) => b.count - a.count)) {
        const color = palette[row.type] || '#9aabbf';
        const width = row.count / total * 100;
        const gap = rows.length > 1 ? Math.min(width / 5,.9) : 0;
        const arc = svgNode('circle',{...circle,stroke:color,'data-type':row.type,
          'stroke-dasharray':(width-gap) + ' 100','stroke-dashoffset':-(offset + gap/2)});
        offset += width;
        dial.append(arc);
        const entry = el('li');
        entry.dataset.type = row.type;
        const link = routeLink('', {view:null,page:null,type:row.type});
        link.style.setProperty('--type-color',color);
        link.append(el('span','',types[row.type] || row.type),el('strong','',format.format(row.count)),
          el('span','',share(row.count,total)));
        link.addEventListener('focus',() => highlight(row));
        link.addEventListener('blur',() => highlight());
        arc.addEventListener('click',() => link.click());
        for (const target of [arc,link]) {
          target.addEventListener('pointerenter',() => highlight(row));
          target.addEventListener('pointerleave',() => highlight());
        }
        entry.append(link);
        legend.append(entry);
      }
      highlight();
      const chart = el('div','type-chart');
      chart.append(ring,legend);
      box.append(chart);
      return box;
    }

    function statRows(box, rows, label, limit = 8, action) {
      const list = el('ul','stat-list');
      const peak = Math.max(1, ...rows.map(row => row.count));
      for (const row of rows) {
        const item = el('li');
        const text = label(row);
        const meter = el('meter');
        meter.max = Math.max(1, row.base ?? peak);
        meter.value = row.count;
        meter.setAttribute('aria-label',text);
        const value = row.base == null ? format.format(row.count)
          : format.format(row.count) + ' / ' + format.format(row.base);
        meter.setAttribute('aria-valuetext',value);
        const caption = action ? action(row) : row.sourceUrl ? externalLink(text,row.sourceUrl) : el('span','',text);
        item.append(caption,meter,el('strong','',value));
        list.append(item);
      }
      box.append(list);
      shortenList(box,list,limit,'项');
      return box;
    }

    function hotspotCharts(data) {
      const section = el('details','stat-section stat-hotspots');
      section.open = data.dataset !== 'demo';
      section.append(el('summary','','研究热词与年度变化'));
      const panels = el('div','stat-panels');
      const counts = statSection('热词分布','基于 ' + format.format(data.hotspotDenominator) + ' 项成果的标题或摘要');
      const trend = statSection('年度占比','含该词的成果数 / 当年可分析成果数');
      const topic = el('select');
      topic.setAttribute('aria-label','选择趋势词项');
      for (const row of data.hotspots) topic.add(new Option(row.term,row.term));
      const graph = el('div','hotspot-trend');
      function update() {
        for (const button of counts.querySelectorAll('.hotspot-choice')) {
          button.setAttribute('aria-pressed',String(button.value === topic.value));
        }
        const points = new Map((data.hotspotTrend || []).filter(row => row.term === topic.value).map(row => [row.year,row.count]));
        const rows = (data.hotspotBuckets || []).map(row => ({
          year:row.year, count:points.get(row.year) || 0, base:row.denominator
        }));
        graph.replaceChildren();
        if (rows.length) statRows(graph,rows,row => row.year ?? '年份未知',10);
        else graph.append(el('p','stat-note','暂无可用的年度数据。'));
      }
      topic.addEventListener('change',update);
      statRows(counts,data.hotspots,row => row.term,10,row => {
        const button = el('button','hotspot-choice',row.term);
        button.type = 'button';
        button.value = row.term;
        button.addEventListener('click',() => {
          topic.value = row.term;
          update();
          if (trend.getBoundingClientRect().top > innerHeight * .75) trend.scrollIntoView({block:'start'});
        });
        return button;
      });
      update();
      trend.querySelector('h3').append(topic);
      trend.append(graph);
      panels.append(counts,trend);
      section.append(panels);
      return section;
    }

    const pendingStats = status => status === 'PROCESSING' || status === 'BUSY';

    // The caller supplies a snapshot-bound reader. Ignore responses after navigation or pause.
    async function renderStats(data, refresh, request) {
      const stop = () => request.abort();
      drawStats(data,stop);
      statistics.removeAttribute('aria-busy');
      const started = Date.now();
      let current = data;
      while (pendingStats(current.statisticsStatus)) {
        await new Promise(resolve => setTimeout(resolve,3000));
        if (request.signal.aborted) return;
        const elapsed = statistics.querySelector('[data-wait]');
        const waited = Date.now() - started;
        if (elapsed) elapsed.textContent = '已等待 ' + Math.round(waited / 1000) + ' 秒，每 3 秒自动更新，最长等待 6 分钟。';
        if (waited >= 360000) {
          drawStats({...current,statisticsStatus:'DELAYED'});
          return;
        }
        try {
          const update = await refresh();
          if (request.signal.aborted) return;
          if (update.statisticsStatus !== current.statisticsStatus || Boolean(update.metrics) !== Boolean(current.metrics)
              || Boolean(update.coverage) !== Boolean(current.coverage)) drawStats(update,stop);
          current = update;
        } catch (error) {
          if (request.signal.aborted) return;
          if (error.status === 410) throw error;
          drawStats({...current,statisticsStatus:'DELAYED'});
          return;
        }
      }
    }

    function drawStats(data,pausePolling) {
      const grid = el('div','stat-grid');
      if (data.metrics) {
        const {total,papers,citationKnown,openPapers} = data.metrics;
        for (const [icon,label,value,sub] of [
          ['stack','成果总数',total,data.types?.length ? '共 ' + data.types.length + ' 种类型' : '当前检索范围'],
          ['page','论文',papers,total ? '占成果 ' + share(papers,total) : ''],
          ['quote','有引用数据的论文',citationKnown,papers ? '占论文 ' + share(citationKnown,papers) : ''],
          ['access','开放获取论文',openPapers,papers ? '占论文 ' + share(openPapers,papers) : '']
        ]) {
          const card = el('div','stat-card');
            const title = el('span','',label);
            title.prepend(insightIcon(icon));
            card.append(title,el('strong','',format.format(value)),el('small','',sub));
          grid.append(card);
        }
      }
      statistics.replaceChildren(grid);
      if (data.metrics?.total) {
        const scope = new URLSearchParams(location.search);
        for (const name of ['page','size','view','complete','work','keyword']) scope.delete(name);
        scope.set('view','report');
        scope.set('revision',data.revision);
        const reports = el('a','page-link insights-report','趋势、合作与机构报表');
        reports.href = 'relations.html?' + scope;
        statistics.append(reports);
      }
      if (data.metrics?.total === 0) {
        statistics.append(notice('暂无可统计的成果', '当前目录版本和筛选条件下没有已发布成果。'));
        return;
      }
      const panels = el('div','stat-panels');
      if (data.years?.length) panels.append(statYears(data.years));
      if (data.types?.length && data.metrics?.total) panels.append(statTypes(data.types,data.metrics.total));
      if (data.fields?.length) panels.append(statRows(statSection('研究领域','每项成果可涉及多个领域，最多展示 50 项'),data.fields,row => row.name));
      if (data.institutions?.length) panels.append(statRows(statSection('参与机构','每项成果可关联多家机构，最多展示 100 家'),data.institutions,row => row.name));
      if (data.citations?.length) panels.append(statRows(statSection('引用次数','按数据来源分别统计'),
        data.citations,row => row.source + '（覆盖 ' + format.format(row.covered) + ' 篇）'));
      const coverage = data.coverage;
      if (coverage?.total) {
        const rows = [
          {label:'提供摘要', count:coverage.abstractAvailable},
          {label:'已分类', count:coverage.total - coverage.unclassified},
          {label:'已匹配机构', count:coverage.total - coverage.institutionUnmatched}
        ].filter(row => Number.isFinite(row.count)).map(row => ({...row,base:coverage.total}));
        if (rows.length) panels.append(statRows(statSection('资料覆盖率','有对应资料的成果数 / 成果总数'),rows,row => row.label));
      }
      if (data.paperThemes?.length && data.metrics?.papers > 0 && data.dataset === 'real') {
        const processed = format.format(coverage?.papersEnriched ?? 0);
        const section = statSection('论文主题分布','已处理 ' + processed + ' / ' + format.format(data.metrics.papers) + ' 篇论文。同一篇可计入多个主题。');
        panels.append(statRows(section,data.paperThemes,row => row.name));
      }
      if (panels.childElementCount) statistics.append(panels);
      if (data.statisticsStatus) {
        const pending = pendingStats(data.statisticsStatus);
        const status = notice(pending ? (data.metrics ? '正在计算详细统计' : '正在计算统计概览') : '统计暂未完成',
          pending ? data.notes || '正在按当前筛选和目录版本计算统计。' : '可以重新读取该版本的统计。');
        status.setAttribute('role', 'status');
        if (pending) {
          const elapsed = el('p','result-meta','每 3 秒自动更新，最长等待 6 分钟。');
          elapsed.dataset.wait = '';
          elapsed.setAttribute('aria-live','off');
          const pause = el('button','page-link','暂停自动更新');
          pause.type = 'button';
          pause.addEventListener('click', () => {
            pausePolling();
            drawStats({...data,statisticsStatus:'PAUSED'});
          });
          status.append(elapsed,pause);
        } else {
          const retry = el('button', 'page-link', '重试统计');
          if (data.statisticsStatus === 'PAUSED') {
            status.querySelector('h3').textContent = '已暂停自动更新';
            retry.textContent = '继续读取';
          }
          retry.type = 'button';
          retry.addEventListener('click', render);
          status.append(retry);
        }
        statistics.append(status);
      }
      if (data.hotspots?.length) statistics.append(hotspotCharts(data));
    }

    const detailLabels = {
      volume: '卷', issue: '期', articleNumber: '文章编号', pageOrArticleNumber: '页码或文章编号',
      publisher: '出版机构', jurisdiction: '司法辖区', grantEvidence: '授权依据', applicationDate: '申请日',
      publicationNumber: '公开号', grantPublicationNumber: '授权公告号', applicants: '申请人',
      patentees: '权利人', patentHoldersRaw: '公布的权利人', ipc: 'IPC 分类', legalStatus: '权利状态',
      legalStatusCheckedAt: '权利状态核验日', projectCategory: '项目类别', fundingAgency: '资助机构',
      startDate: '计划开始日', endDate: '计划结束日', hostInstitutionName: '依托单位', hostInstitution: '公布依托单位',
      awardName: '奖项名称', awardLevel: '奖级', level: '奖励等级', category: '奖励类别', awardingBody: '授奖机构', nominator: '提名者',
      awardeeInstitutions: '公布完成单位', completionUnitsRaw: '公布完成单位（原文）', nominators: '提名者', notice: '资料说明'
    };

    // The connections panel is inserted asynchronously by discovery.js. Resolve it at click time.
    function readingTools(work) {
      const nav = el('nav','detail-jump');
      nav.setAttribute('aria-label','成果详情导航');
      const chapters = [];
      if (work.abstractText) chapters.push(['摘要','.detail-summary']);
      if (work.type === 'PAPER') chapters.push(['参考文献','.detail-references'],['关联论文','.connections']);
      chapters.push(['题录','.detail-side']);
      for (const [label,selector] of chapters) {
        const button = el('button','jump-chapter',label);
        button.type = 'button';
        button.addEventListener('click',() => {
          const target = detail.querySelector(selector);
          if (!target) return;
          const heading = target.querySelector('h3') || target;
          heading.tabIndex = -1;
          heading.focus({preventScroll:true});
          target.scrollIntoView({block:'start',behavior:matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth'});
        });
        nav.append(button);
      }
      const resize = el('button','detail-font');
      resize.type = 'button';
      resize.title = '放大正文';
      resize.setAttribute('aria-label',resize.title);
      resize.setAttribute('aria-pressed',String(detail.classList.contains('large-text')));
      resize.append(insightIcon('font'),el('span','',resize.title));
      resize.addEventListener('click',() => {
        resize.setAttribute('aria-pressed',String(detail.classList.toggle('large-text')));
      });
      nav.append(resize);
      return nav;
    }

    async function displayNotices(work,context,header) {
      const block=el('div','research-notices');
      const retracted=work.lifecycleState==='RETRACTED';
      if(retracted) block.append(el('p','','该论文已撤回，引用前请核对出版方的正式通知。'));
      header.append(block);
      try {
        const response=await fetch('/api/research/notices/'+encodeURIComponent(work.id)+'?'+new URLSearchParams(context));
        if(!response.ok) throw Error();
        const result=await response.json();
        if(!header.isConnected) return;
        for(const item of result.items||[]) {
          const notice=el('article');
          notice.append(el('strong','',(item.kind==='RETRACTION'?'撤稿通知':'更正通知')+' · '+item.versionDate),
            el('p','',item.evidence),externalLink('查看核验依据',item.evidenceUrl));
          if(item.targetId) {
            const local=el('a','','查看关联记录');
            local.href='./?'+new URLSearchParams({...context,work:item.targetId});
            notice.append(local);
          }
          if(item.resourceUrl&&item.resourceUrl!==item.evidenceUrl) notice.append(externalLink('打开原始通知',item.resourceUrl));
          block.append(notice);
        }
      } catch {
        if(retracted) block.append(el('p','','暂时无法读取公开通知，请核对来源或稍后重试。'));
      }
    }

    function renderDetail(work) {
      const header = el('header', 'detail-header');
      const badge = el('span', 'result-type', types[work.type] || '成果');
      badge.dataset.type = work.type;
      const heading = el('h1', 'detail-title', work.title);
      heading.translate = false;
      heading.tabIndex = -1;
      const flags = el('div','detail-flags');
      flags.append(badge);
      if (work.lifecycleState === 'RETRACTED') flags.append(el('span','withdrawn','已撤回'));
      else if (work.oaStatus === 'OPEN') flags.append(el('span','is-open','开放获取'));
      if (work.citationCount != null) flags.append(el('span','cited','被引 ' + format.format(work.citationCount) + ' 次'));
      if (work.year) flags.append(el('span','detail-year',work.year));
      header.append(flags, heading);
      if (work.venue) header.append(el('p','detail-venue',work.venue));
      const actions = el('div', 'detail-actions');
      const back = routeLink('返回检索结果', { work: null, view: null }, 'page-link');
      back.prepend(insightIcon('left'));
      actions.append(back,el('span','detail-version',(work.simulated ? '演示数据' : '真实数据') + ' · R' + work.revision));
      const main = el('article','detail-main');
      const side = el('aside','detail-side');
      const maintain = el('div','detail-maintain');
      const context={dataset:work.simulated?'demo':'real',revision:work.revision};
      const links=el('div','research-links');
      const relations=el('a','page-link',work.type==='PAPER'?'引用图谱与复现资源':'成果关联图');
      relations.href='relations.html?'+new URLSearchParams({...context,id:work.id});
      links.append(relations);
      if (work.type==='PAPER') {
        const study=el('a','page-link','研读');
        study.href='study.html?'+new URLSearchParams({...context,ids:work.id});
        links.append(study);
      }
      const propose=el('a','page-link','提交关联');
      propose.href=relations.href+'#submit';
      maintain.append(propose);
      maintain.append(directoryLink('反馈成果资料',{view:'feedback',kind:'WORK',id:work.id}));
      for (const [kind, label] of [['OUTCOME', '认领本人贡献'], ['CORRECTION', '申请题录纠错']]) {
        const link = el('a', 'page-link', label);
        link.href = 'account.html?' + new URLSearchParams({ kind, work: work.id, dataset: work.simulated ? 'demo' : 'real' });
        maintain.append(link);
      }
      detail.replaceChildren(actions,header);
      if (work.type==='PAPER') displayNotices(work,context,header);
      if (work.abstractText || work.type === 'PAPER') detail.append(readingTools(work));
      detail.append(main,side);
      const facts = el('dl', 'detail-facts');
      function fact(label, raw, verbatim = false) {
        const value = Array.isArray(raw) ? raw.join('、') : raw;
        if (value == null || value === '' || typeof value === 'object' && !(value instanceof Node)) return;
        const dd = el('dd');
        if (verbatim) dd.translate = false;
        dd.append(value instanceof Node ? value : String(value));
        facts.append(el('dt', '', label), dd);
      }
      fact(dates[work.dateKind] || '日期', work.dateValue || work.year || '未提供');
      fact('载体', work.venue, true);
      fact(identifiers[work.identifierType] || '编号', work.identifier);
      fact('主管机构', work.authority, true);
      if (work.doi) fact('DOI', externalLink(work.doi, 'https://doi.org/' + work.doi.split('/').map(encodeURIComponent).join('/')));
      const fields = work.details || {};
      if (fields.pages) fact('页码', fields.pages);
      else { fact('起始页', fields.firstPage); fact('结束页', fields.lastPage); }
      for (const [key, label] of Object.entries(detailLabels)) fact(label, fields[key], true);
      fact('获奖对象类型', ({ PERSON: '个人', ORGANIZATION: '机构' })[fields.recipientType] || fields.recipientType);
      if (work.type === 'PAPER') {
        if (work.ccfJournal) fact('CCF 软件工程期刊', externalLink(`${work.ccfJournal.tier} 类`, work.ccfJournal.sourceUrl));
        for (const item of work.journalRankings || []) {
          const tier = item.scheme === 'JCR' ? item.tier : item.tier + ' 区';
          fact(item.scheme === 'JCR' ? 'JCR 分区' : '中科院分区',
            externalLink([tier,item.subject,item.editionYear + ' 年',item.sourceName].join(' · '),item.sourceUrl));
        }
        fact('被引次数', work.citationCount == null ? '未知' : format.format(work.citationCount));
        fact('引用数据来源', work.citationSource);
        fact('开放获取', ({ OPEN: '已知开放', NOT_FOUND: '未发现', UNKNOWN: '未知' })[work.oaStatus] || '未知');
        const access = work.paperAccess || {};
        const resources = el('div','detail-resources');
        for (const [key, label] of [['publisherUrl', '出版页'], ['oaLandingPage', '开放获取页'], ['oaPdfUrl', '开放全文']]) {
          if (access[key]) resources.append(externalLink(label, access[key]));
        }
        if (resources.hasChildNodes()) fact('原文链接',resources);
      }
      fact('研究领域', work.fields?.map(field => field.fieldName + (field.fieldSource === 'OPENALEX' ? '（OpenAlex）' :
        field.fieldSource === 'TEXT_RULE' ? '（题录规则推断）' : '')));
      fact('参与机构', work.institutions?.map(item => item.name), true);
      if (work.sourceInstitutions?.length) {
        const sources = document.createDocumentFragment();
        work.sourceInstitutions.forEach((item, index) => {
          if (index) sources.append('、');
          sources.append(externalLink(item.name, item.sourceUrl));
        });
        fact('来源匹配机构', sources, true);
      }
      fact('研究主题', work.paperThemes, true);
      if (work.lifecycleState === 'RETRACTED') fact('成果状态', '已撤回');
      function section(title, body, target = main, icon) {
        const box = el('section', 'detail-section');
        const name = el('h3', '', title);
        if (icon) name.prepend(insightIcon(icon));
        box.append(name, body);
        target.append(box);
        return box;
      }
      section('题录信息', facts, side, 'page');
      side.prepend(links);
      if (work.abstractText) {
        const abstract = el('p','detail-abstract',work.abstractText);
        abstract.translate = false;
        section('摘要', abstract, main, 'abstract').classList.add('detail-summary');
      }
      if (work.type === 'PAPER') {
        const access = work.paperAccess || {};
        const references = access.references || [];
        const body = el('div');
        const status = {
          UNKNOWN: '来源未提供参考文献清单。',
          KNOWN_EMPTY: '来源提供的清单为空。',
          PARTIAL: `已收录 ${references.length} 条，来源报告 ${access.referenceTotal} 条。`,
          AVAILABLE: `共 ${references.length} 条。`
        };
        const referenceMeta = el('p', 'result-meta', status[access.referencesState] || status.UNKNOWN);
        if (access.referencesCheckedAt) referenceMeta.append(' 核验时间 ' + new Date(access.referencesCheckedAt).toLocaleDateString('zh-CN') + '。');
        if (access.referencesEvidenceUrl) referenceMeta.append(' ', externalLink(access.referencesSource || '参考文献来源', access.referencesEvidenceUrl));
        body.append(referenceMeta);
        if (references.length) {
          const list = el('ol');
          for (const reference of references) {
            const entry = el('li');
            entry.translate = false;
            const label = reference.title || reference.local?.title || reference.doi || reference.openAlexId || reference.citation;
            if (reference.local) entry.append(routeLink(label, { work: reference.local.id, revision: work.revision, page: null }));
            else if (reference.publisherUrl || reference.sourceUrl) entry.append(externalLink(label, reference.publisherUrl || reference.sourceUrl));
            else entry.textContent = label;
            if (reference.citation && reference.citation !== label) entry.append(' · ' + reference.citation);
            list.append(entry);
          }
          body.append(list);
          shortenList(body,list,5,'条参考文献');
        }
        section('参考文献', body, main, 'references').classList.add('detail-references');
      }
      if (work.contributors?.length) {
        const people = el('div','detail-people');
        const list = el('ol','detail-people-list');
        list.setAttribute('aria-label','贡献者');
        for (const person of work.contributors) {
          const item = el('li');
          if (person.scholarId) {
            item.append(directoryLink(person.name + '（' + person.scholarId + '）', {
              view:'scholar', revision:work.revision, id:person.scholarId, dataset:work.simulated ? 'demo' : 'real'
            }));
          } else item.append(el('span',person.name ? 'person-name' : '', person.name || '未署名'));
          if (person.role) item.append(el('span','person-role',roles[person.role] || person.role));
          if (person.institutionName) {
            const affiliation=el('span','person-place',person.institutionName);
            affiliation.translate=false;
            item.append(affiliation);
          }
          list.append(item);
        }
        people.append(insightIcon('people'), list);
        shortenList(people,list,4,'名贡献者');
        header.append(people);
      }
      if (work.sources?.length) {
        const list = el('ul');
        for (const source of work.sources) {
          const item = el('li');
          item.append(externalLink(source.sourceName || '来源记录', source.sourceUrl));
          if (source.sourceKey) item.append(el('span','source-id',source.sourceKey));
          list.append(item);
        }
        shortenList(section('数据来源',list,side,'source'),list,4,'条来源');
      }
      section('资料维护',maintain,side,'edit');
      // Patents, awards and projects without abstracts can use the full width for metadata.
      detail.classList.toggle('facts-only',!main.childElementCount);
      heading.focus({ preventScroll: true });
      if (detail.getBoundingClientRect().top < 0) detail.scrollIntoView({ block: 'start' });
    }

    return {renderStats, renderDetail};
  }
});
