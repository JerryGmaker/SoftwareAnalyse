// Only platform labels are localized. Results, notes, form values and free text stay in their original language.
(() => {
  'use strict';
  const header = document.querySelector('.site-header > .header-inner');
  if (!header || header.querySelector('.pref-tools')) return;
  const storageKey = 'academic-display-v1';
  const systemTheme = matchMedia('(prefers-color-scheme: light)');
  const root = document.documentElement;
  const labels = new Map(Object.entries({
    "速览":"Preview",
    "成果速览":"Record preview",
    "关闭速览":"Close preview",
    "最新论文与兴趣推荐":"Latest papers & picks",
    "演示库热榜":"Demo trends",
    "下载热榜":"Downloads",
    "搜索热词":"Search terms",
    "暂无达到展示门槛的学术词":"No qualifying terms yet",
    "暂无论文下载请求":"No downloads yet",
    "主题与领域":"Topics & fields",
    "按阅读顺序整理题录，写下推荐理由与导读。":"Arrange reading order and add a note for your readers.",
    "公开专题 · 演示数据":"Public lists · Demo",
    "公开专题 · 真实数据":"Public lists · Live",
    "这里还没有公开书单。可在检索页勾选成果，点击「建书单」编写导读。":"No public lists yet. Select search results and choose Create list.",
    "登录后可创建书单，分享或撤销链接。":"Sign in to create lists, share them and revoke links.",
    "筛选":"Filter",
    "笔记与计划":"Notes & plans",
    "追踪更正":"Track corrections",
    "上传资料":"Upload",
    "清空检索历史":"Clear search history",
    "清空阅读记录":"Clear reading history",
    "按标签筛选":"Filter tags",
    "按文件夹筛选":"Filter folders",
    "删除记录":"Remove entry",
    "普通用户":"Reader",
    "科研人员":"Researcher",
    "管理员":"Admin",
    "待处理反馈":"Feedback",
    "题录冲突":"Conflicts",
    "消歧待复核":"Matching",
    "收藏成果":"Saved",
    "反馈审核":"Review feedback",
    "申请说明及核验依据":"Statement and supporting evidence",
    "撤回申请":"Withdraw request",
    "刷新详情":"Refresh details",
    "编辑结构化材料":"Edit materials",
    "申请材料":"Materials",
    "重新申请":"Apply again",
    "跳到主要内容": "Skip to content",
    "主导航": "Main navigation",
    "学术成果平台": "Research Hub",
    "学术成果检索与分享平台": "Research Hub",
    "成果检索": "Search",
    "数据统计": "Statistics",
    "学者与合作": "Scholars",
    "文献库": "Library",
    "个人文献库": "Personal library",
    "个人工作台": "Workspace",
    "工作台工具": "Tools",
    "管理工作台": "Admin workspace",
    "平台管理": "Administration",
    "研究与账号": "Research & account",
    "研究空间": "Workspace",
    "研究工具": "Research tools",
    "专题书单": "Reading lists",
    "研读助手": "Study",
    "研究协作": "Collaboration",
    "科研关联审核": "Review links",
    "全文请求": "Full text",
    "运行监控": "Monitoring",
    "课题组": "Groups",
    "个人": "Your ",
    "整理收藏，跟进阅读，回到上一次检索。": "Organize your library, track reading and revisit past searches.",
    "建立个人文献库，申请科研身份，认领研究成果。": "Build your library, verify your profile and claim your work.",
    "登录工作台": "Sign in",
    "用户名": "Username",
    "密码": "Password",
    "请输入用户名": "Enter your username",
    "请输入密码": "Enter your password",
    "设置用户名": "Choose a username",
    "显示名称": "Display name",
    "填写姓名或昵称": "Name or nickname",
    "设置登录密码": "Create a password",
    "3–40 位，可用字母、数字、点、下划线和短横线": "3–40 letters, numbers, dots, underscores or hyphens",
    "使用 12–128 个字符": "Use 12–128 characters",
    "在此浏览器保持登录 30 天": "Remember me on this device for 30 days",
    "显示密码": "Show password",
    "隐藏密码": "Hide password",
    "登录": "Sign in",
    "注册": "Sign up",
    "退出登录": "Sign out",
    "注册账号": "Create account",
    "账号操作": "Account options",
    "已有账号？": "Already registered?",
    "还没有账号？": "New here?",
    "忘记密码？": "Forgot your password?",
    "正在注册…": "Registering…",
    "正在登录…": "Signing in…",
    "正在退出…": "Signing out…",
    "正在读取登录状态…": "Checking session…",
    "已退出登录。": "Signed out.",
    "邮箱": "Email",
    "发送找回邮件": "Send recovery email",
    "邮件中的一次性凭证": "One-time code sent by email",
    "当前密码": "Current password",
    "新密码": "New password",
    "修改密码": "Change password",
    "重置密码": "Reset password",
    "登录设备": "Signed-in devices",
    "退出其他设备": "Sign out of other devices",
    "邮箱与提醒": "Email notifications",
    "导出个人数据": "Export personal data",
    "个人数据": "Personal data",
    "注销账号": "Close account",
    "清空检索与阅读记录": "Clear search & reading history",
    "学术成果": "Research ",
    "检索": "Search",
    "检索关键词": "Search query",
    "探索论文、专利、科研项目与获奖成果": "Explore papers, patents, projects and awards",
    "全部类型": "All types",
    "论文": "Papers",
    "专利": "Patents",
    "授权专利": "Patents",
    "科研项目": "Projects",
    "获奖成果": "Awards",
    "获奖": "Awards",
    "题名、关键词、DOI": "Title, term, DOI",
    "题名、关键词": "Title, term",
    "关键词": "Keywords",
    "输入题名、关键词、DOI 或 arXiv ID": "Title, keywords, DOI or arXiv ID",
    "智能解析": "Parse query",
    "PDF 找论文": "Search by PDF",
    "保存检索": "Save search",
    "研究主题": "Topics",
    "人工智能": "AI",
    "软件测试": "Testing",
    "软件架构": "Architecture",
    "信息安全": "Security",
    "数据挖掘": "Data mining",
    "人机交互": "HCI",
    "分布式与云计算": "Cloud computing",
    "数据库": "Databases",
    "清除主题": "Clear topic",
    "展开主题图谱": "Expand topic map",
    "收起主题图谱": "Collapse topic map",
    "更多": "More",
    "收起": "Less",
    "检索结果": "Results",
    "排序": "Sort",
    "相关度排序": "Relevance",
    "年份从新到旧": "Newest",
    "年份从旧到新": "Oldest",
    "引用次数": "Citations",
    "题名顺序": "Title",
    "更多筛选": "Filters",
    "基础条件": "Basic filters",
    "成果年份": "Publication year",
    "成果类型": "Type",
    "年份": "Year",
    "起始年份": "Start year",
    "结束年份": "End year",
    "起始年": "From",
    "结束年": "To",
    "每页": "Per page",
    "重置": "Reset",
    "论文与开放获取": "Papers & access",
    "布尔表达式": "Boolean query",
    "有免费全文直达链接": "Free full text only",
    "CCF 软件工程期刊": "CCF software engineering journals",
    "全部类别": "Any tier",
    "A 类": "Tier A",
    "B 类": "Tier B",
    "C 类": "Tier C",
    "JCR 分区": "JCR quartile",
    "中科院分区": "CAS tier",
    "全部分区": "Any tier",
    "支持 AND、OR、NOT、括号和英文双引号。短语按题名和摘要匹配。": "Use AND, OR, NOT, parentheses and double quotes. Phrases match titles and abstracts.",
    "作者与出版信息": "Authors & publication",
    "数据目录": "Dataset",
    "真实数据": "Live data",
    "演示数据": "Demo data",
    "作者姓名": "Author",
    "支持部分姓名": "Full or partial name",
    "来源机构": "Affiliation",
    "按论文署名机构筛选": "Affiliation on paper",
    "历史署名机构": "Past affiliation",
    "全部机构": "All institutions",
    "研究领域": "Field",
    "领域名称": "Field name",
    "学者编号": "Scholar ID",
    "如学者详情中的编号": "ID on scholar profile",
    "发表载体": "Venue",
    "期刊或会议": "Journal or conference",
    "出版商": "Publisher",
    "开放获取": "Open access",
    "全部状态": "All statuses",
    "已知开放": "Open",
    "未发现": "Not found",
    "未知": "Unknown",
    "排除已撤回成果": "Exclude retractions",
    "组合筛选与类型专属字段": "Combine filters & type-specific fields",
    "应用筛选": "Apply filters",
    "应用更改": "Apply changes",
    "跨库检索": "External",
    "扩展数据源检索": "External search",
    "研究问题": "Research question",
    "如何用变异测试评估 Java 单元测试？": "How can mutation testing evaluate Java unit tests?",
    "检索方式": "Search mode",
    "语义检索": "Semantic",
    "关键词检索": "Keywords",
    "同时查 arXiv": "Include arXiv",
    "仅显示有免费全文的外部结果": "Free full text only",
    "查找外部论文": "Search external sources",
    "问题会发送到所选数据源。OpenAlex 查询使用服务器的 API 额度。": "Your question goes to the selected sources. OpenAlex uses the server’s API quota.",
    "重试外部检索": "Retry external search",
    "可选扩展词": "Optional expansions",
    "外部论文结果": "External papers",
    "扩展检索": "Expand query",
    "清除扩展": "Clear expansions",
    "复制快照链接": "Copy snapshot",
    "快照链接，可手动复制": "Snapshot link for manual copying",
    "最新目录首页": "Latest catalog",
    "紧凑列表": "Compact view",
    "显示摘要与引用工具": "Show abstracts and citation tools",
    "切换紧凑列表": "Toggle compact view",
    "下载榜与热词": "Trending",
    "返回检索结果": "Back to results",
    "快捷入口": "Quick links",
    "共著图谱": "Coauthors",
    "返回顶部": "Back to top",
    "站内热榜": "Trending",
    "下载榜": "Downloads",
    "检索热词": "Popular terms",
    "近 7 天": "7 days",
    "近 30 天": "30 days",
    "结果分页": "Search result pages",
    "首页": "First",
    "末页": "Last",
    "上一页": "Previous",
    "下一页": "Next",
    "重试": "Retry",
    "重新加载": "Reload",
    "回到第一页": "First page",
    "重置检索": "Reset search",
    "复制": "Copy",
    "已复制": "Copied",
    "切换": "Switch",
    "展开": "Expand",
    "详情": "Details",
    "预览": "Preview",
    "快速预览": "Preview",
    "关闭预览": "Close preview",
    "关闭": "Close",
    "查看详情": "View details",
    "查看成果": "View record",
    "全文": "Full text",
    "免费全文": "Free full text",
    "出版页": "Publisher",
    "开放获取页": "Open access page",
    "开放全文": "Open full text",
    "原文链接": "Source links",
    "下载": "Download",
    "下载 PDF": "Download PDF",
    "阅读 PDF": "Read PDF",
    "访问原文": "View source",
    "登录收藏": "Sign in to save",
    "已收藏": "Saved",
    "收藏": "Save",
    "取消收藏": "Remove from library",
    "添加到我的文献库": "Add to library",
    "同步失败，重试": "Sync failed, retry",
    "引用与导出": "Cite & export",
    "导出格式": "Export format",
    "批量导出": "Batch export",
    "导出": "Export",
    "引文预览": "Preview citation",
    "复制引文": "Copy citation",
    "请手动复制": "Copy manually",
    "引用图谱与复现资源": "Citation graph & resources",
    "成果关联图": "Research graph",
    "提交关联": "Suggest a link",
    "反馈成果资料": "Report issues",
    "认领本人贡献": "Claim contribution",
    "申请题录纠错": "Suggest correction",
    "放大正文": "Enlarge text",
    "摘要": "Abstract",
    "参考文献": "References",
    "关联论文": "Related papers",
    "题录": "Record",
    "题录信息": "Record details",
    "资料维护": "Corrections",
    "数据来源": "Sources",
    "被引次数": "Citations",
    "引用数据来源": "Citation source",
    "参与机构": "Institutions",
    "载体": "Venue",
    "出版时间": "Published",
    "贡献者": "Contributors",
    "作者": "Author",
    "成果详情": "Record details",
    "全选本页": "Select all",
    "本页全选": "Select page",
    "比较": "Compare",
    "研读": "Study",
    "建书单": "Create list",
    "加入课题组": "Add to group",
    "清空选集": "Clear selection",
    "清空": "Clear",
    "保存": "Save",
    "取消": "Cancel",
    "确定": "OK",
    "确认": "Confirm",
    "完成": "Done",
    "继续": "Continue",
    "移除": "Remove",
    "删除": "Delete",
    "编辑": "Edit",
    "上移": "Move up",
    "下移": "Move down",
    "分享": "Share",
    "仅自己": "Private",
    "持链接可读": "Anyone with the link",
    "公开专题": "Public lists",
    "从检索结果新建": "Create from results",
    "浏览公开专题": "Browse public lists",
    "我的书单": "My lists",
    "书单名称": "List title",
    "导读 · 分享时读者可见": "Introduction, visible to readers",
    "公开推荐语": "Public recommendation",
    "保存修改": "Save changes",
    "保存为私有书单": "Save private list",
    "编辑书单": "Edit list",
    "新建书单": "New list",
    "分享链接": "Share link",
    "复制链接": "Copy link",
    "二维码": "QR code",
    "重生成链接": "Regenerate link",
    "生成分享链接": "Create share link",
    "公开发布": "Publish",
    "撤销分享": "Revoke sharing",
    "删除书单": "Delete list",
    "导出书单": "Export list",
    "整单收藏": "Save all",
    "研读选集": "Study list",
    "关注更新": "Follow updates",
    "取消关注": "Unfollow",
    "重新读取": "Reload",
    "学者目录": "Scholars",
    "机构目录": "Institutions",
    "共著网络": "Coauthors",
    "DOI 解析": "Resolve DOI",
    "数据反馈": "Feedback",
    "登录与申报": "Sign in & apply",
    "工作概览": "Overview",
    "我的收藏": "Saved works",
    "阅读记录": "Reading history",
    "检索历史": "Search history",
    "检索记录": "Search history",
    "私人研读库": "Reading desk",
    "论文比较": "Compare papers",
    "检索订阅": "Search alerts",
    "消息中心": "Inbox",
    "来源采集": "Data collection",
    "管理与治理": "Administration",
    "我的成果与说明": "My works",
    "本人统计": "My statistics",
    "公众反馈审核": "Review feedback",
    "我的反馈": "My feedback",
    "个人资料": "Profile",
    "学术名片": "Academic profile",
    "账号与隐私": "Account & privacy",
    "我的 OpenAlex 额度": "OpenAlex quota",
    "申请审核": "Review requests",
    "我的申请": "My requests",
    "全部记录": "All records",
    "最近阅读": "Recently read",
    "检索成果": "Search catalog",
    "个人简介": "Bio",
    "保存个人资料": "Save profile",
    "再次检索": "Search again",
    "阅读进度": "Reading progress",
    "进度（%）": "Progress (%)",
    "保存进度": "Save progress",
    "整理收藏": "Organize",
    "文件夹（可输入新名称）": "Folder (or new name)",
    "标签（用逗号分隔）": "Tags (comma separated)",
    "保存分类": "Save changes",
    "查看": "View",
    "查找": "Find",
    "申请与审核": "Applications",
    "审核状态": "Status",
    "申请类型": "Request type",
    "草稿": "Draft",
    "待审核": "Pending",
    "审核中": "Under review",
    "待补充": "Needs information",
    "已通过": "Approved",
    "已驳回": "Rejected",
    "已撤回": "Withdrawn",
    "科研人员身份认证": "Verify researcher identity",
    "认领学者门户": "Claim profile",
    "通过": "Approve",
    "要求补充": "Request information",
    "驳回": "Reject",
    "提交审核": "Submit for review",
    "补充并重新提交": "Resubmit",
    "提交说明": "Submission notes",
    "补充材料说明": "Additional evidence",
    "领取审核": "Take review",
    "请选择审核结论": "Select decision",
    "提交审核结论": "Submit decision",
    "审核结论": "Decision",
    "审核依据或需补充的内容": "Rationale or additional information needed",
    "释放审核": "Release review",
    "返回列表": "Back to list",
    "保存草稿": "Save draft",
    "撤回": "Withdraw",
    "新建申请": "New request",
    "刷新": "Refresh",
    "状态": "Status",
    "名称": "Name",
    "类型": "Type",
    "说明": "Description",
    "内容": "Content",
    "预览导入": "Preview import",
    "保存私人笔记": "Save private note",
    "新建私人笔记": "New private note",
    "添加阅读计划": "Add reading plan",
    "保存阅读计划": "Save reading plan",
    "比较所选论文": "Compare selected papers",
    "新建检索方案": "New search alert",
    "保存方案": "Save alert",
    "只看未读": "Unread only",
    "全部已读": "Mark all read",
    "同步动态": "Refresh updates",
    "标为已读": "Mark as read",
    "暂停": "Pause",
    "恢复": "Resume",
    "静音": "Mute",
    "应用": "Apply",
    "格式": "Format",
    "清除筛选": "Clear filters",
    "学者列表": "Scholars",
    "机构列表": "Institutions",
    "查看学者门户": "View scholar",
    "查看机构资料": "View institution",
    "查看合作": "Collaborations",
    "名称或编号": "Name or ID",
    "输入姓名、别名或学者编号": "Name, alias or scholar ID",
    "资料目录": "Directory",
    "关注新成果": "Follow new works",
    "申请认领此门户": "Claim this profile",
    "反馈学者资料": "Report profile issue",
    "重试统计": "Retry statistics",
    "柱状图": "Bars",
    "折线图": "Line",
    "年度分布": "By year",
    "热词分布": "Popular terms",
    "论文主题分布": "Paper topics",
    "资料覆盖率": "Data coverage",
    "当前检索范围": "Current search",
    "统计概览": "Overview",
    "正在加载…": "Loading…"
  }));
  const workspaceLabels = {
    '追踪被引':'Track citations','追踪成果编号':'Work ID for corrections','论文被引':'Citations to a paper ID',
    '订阅类型':'Alert type','保存方式':'Save as','追踪最新版本':'Follow new releases','固定目录快照':'Pin this release',
    '学者编号':'Scholar ID','期刊或会议':'Journal or conference','当前组合条件':'Current search filters',
    '检索最新版':'Search latest','改名':'Rename','继续追踪':'Resume tracking','转为追踪':'Track updates',
    '重新同步':'Retry sync','消息分类':'Message category','全部分类':'All categories','分类静音':'Mute by category',
    '系统':'System','审核与补件':'Reviews and corrections','研究动态':'Research updates','互动':'Interactions',
    '邀请':'Invitations','任务':'Tasks','订阅摘要':'Alerts','查看来源':'View source','重试邮件':'Retry email',
    '暂无消息':'No messages yet','新消息会出现在这里。':'New messages will appear here.',
    '邮箱':'Email','邮件中的一次性凭证':'One-time code from email','发送找回邮件':'Send recovery email',
    '重置密码':'Reset password','登录设备':'Signed-in devices','当前设备':'This device','其他设备':'Other device',
    '退出其他设备':'Sign out other devices','当前密码':'Current password','新密码（12–128 位）':'New password (12–128 characters)',
    '修改密码':'Change password','修改密码并退出':'Change password and sign out','邮箱与提醒':'Email notifications',
    '邮件频率':'Email frequency','即时':'Immediate','每日':'Daily','每周':'Weekly','保存提醒偏好':'Save email preferences',
    '发送验证邮件':'Send verification email','验证邮箱':'Verify email','验证或更换邮箱':'Verify or change email',
    '导出个人数据':'Export my data','清空检索与阅读记录':'Clear search and reading history','个人数据':'Personal data',
    '输入「确认注销」':'Type 确认注销 to confirm','永久注销账号':'Permanently close account','注销账号':'Close account',
    '将退出所有设备，清理私人资料、笔记、收藏、订阅和履历，解除本人门户与成果关联。公共成果、共同作者的贡献、审核材料和审计记录会保留。操作不可撤销。':
      'All devices will be signed out. This deletes your profile, notes, bookmarks and alerts and unlinks your works. Public records, coauthor contributions, review evidence and audit records remain. This cannot be undone.',
    '此站点未启用邮件服务，邮箱验证、密码找回和邮件提醒暂不可用。':
      'Email is disabled. Verification, password recovery and email alerts are unavailable.',
    '科研身份':'Research identity','编辑个人资料':'Edit profile','申诉反馈':'Appeal or report an issue',
    'ORCID 授权':'Connect ORCID','解除 ORCID 绑定':'Disconnect ORCID','名片可见内容':'Visible on your profile',
    '代表作 · 最多 5 项':'Featured works · Up to 5','公开学术名片':'Publish my profile',
    '保存履历与可见范围':'Save profile and visibility','预览访客视图与导出简历':'Preview public profile and export CV',
    '最近更新':'Recent updates','共同作者':'Coauthors','引用变化':'Citation changes','已确认成果':'Verified works',
    '导出简历 · 打印或 PDF':'Print or save CV as PDF','查看合作图谱':'View collaboration graph',
    '文献文件（可选）':'Bibliography file (optional)','DOI 清单':'DOI list','匹配目录':'Match catalog',
    '粘贴记录，DOI 每行一个':'Paste references or one DOI per line','导入 BibTeX、RIS 或 DOI 清单':'Import BibTeX, RIS or DOIs',
    '研究问题':'Research question','方法':'Method','数据集':'Dataset','样本':'Sample','实验条件':'Conditions',
    '基线':'Baseline','指标':'Metrics','开源状态':'Open source','局限':'Limitations','高亮摘录':'Highlighted text',
    '批注':'Annotation','原文页码':'Source page','编辑笔记':'Edit note','保存修改':'Save changes',
    '截止日期':'Due date','下一步待办':'Next task','移除计划':'Remove plan','更新阅读计划':'Update reading plan',
    '定位原文':'Find source page','题名、标签或笔记':'Title, tag or note','阅读状态':'Reading status',
    '待读':'To read','阅读中':'Reading','已完成':'Completed','批量操作':'Batch action','加入专题':'Add to topic',
    '移出专题':'Remove from topic','从所筛专题移动':'Move from selected topic','合并到首项':'Merge into first selection',
    '取消合并':'Unmerge','专题名称':'Topic name','撤销上一步':'Undo last change','查看成果':'View work'
  };
  for (const [label,text] of Object.entries(workspaceLabels)) if (!labels.has(label)) labels.set(label,text);
  for (const [label,text] of Object.entries({
    '头像 HTTPS 地址':'Avatar URL (HTTPS)','姓名别名':'Other names','教育经历':'Education',
    '工作经历及任职时间':'Employment and dates','现任机构':'Current institution','研究方向':'Research interests',
    'GitHub 主页':'GitHub profile','个人简介':'Bio','个人网站':'Personal websites','手填 ORCID':'Self-reported ORCID',
    '已授权 ORCID':'Verified ORCID'
  })) {
    labels.set(label,text);
    labels.set('公开'+label,'Show '+text);
  }
  for (const [zh,en] of Object.entries({
    '我的研读':'My studies','新建研读':'New study','拟定研究范围':'Research scope','研究问题':'Research question',
    '起始年':'Start year','结束年':'End year','问题拆分与纳排条件':'Subquestions and selection criteria',
    '确认范围并检索':'Confirm and search','补充候选的题名或 DOI':'Additional title or DOI','查找补充论文':'Find more papers',
    '添加候选':'Add candidate','进入纳排核对':'Review selection','处理方式':'Reading mode','纳入':'Include',
    '排除理由':'Reason for exclusion','确认纳排并创建任务':'Confirm selection and create study',
    '研读下一篇':'Read next paper','处理剩余篇目':'Read remaining papers','继续任务':'Resume study',
    '改用本地摘录':'Use local excerpts','刷新进度':'Refresh progress','删除任务':'Delete study','取消任务':'Cancel study',
    '下载纳排记录':'Download selection log','复制摘要':'Copy abstract','查看作者摘要':'Show original abstract',
    '核对摘录与修订比较字段':'Review excerpts and edit fields','保存字段修订':'Save revisions',
    '写入论文比较':'Save comparison','打开比较表':'View comparison','按修订字段重新生成':'Regenerate from edits',
    '综述草稿':'Review draft','保存到私人空间':'Save privately','下载 Markdown':'Download Markdown',
    '研究方向':'Research interests','贡献':'Contributions','方法':'Methods','基线':'Baseline','开源状态':'Open source',
    '指标与结果':'Metrics and results','实验条件':'Experimental conditions','局限':'Limitations','样本':'Sample',
    '我的课题组':'My groups','学术问答':'Academic Q&A','举报与屏蔽':'Reports and blocks','社区动态':'Community',
    '讨论这篇论文':'Discuss this paper','查看上文':'View parent post','问题或主题':'Question or topic',
    '公开正文':'Public post','发布到讨论区':'Publish','回复':'Reply','采纳':'Accept answer','屏蔽':'Block',
    '查看全部消息':'All messages','登录查看关注动态':'Sign in for updates','全部专题':'All reading lists',
    '下载榜与研究热词':'Top downloads and searches','关注动态':'Following','热门专题':'Popular lists',
    '近 7 天热词与下载':'Top searches and downloads this week','为你推荐':'Recommended for you'
  })) if(!labels.has(zh))labels.set(zh,en);
  for (const category of ['系统','审核与补件','研究动态','互动','邀请','任务','订阅摘要']) {
    labels.set('静音'+category,'Mute '+labels.get(category));
    labels.set('恢复'+category,'Unmute '+labels.get(category));
  }
  const selectors = [
    '.hub-tiles > .hub-panel > h2', '.hub-panel:has(> .hub-field) > h2',
    '.desk-block > h3', '.desk-form > .desk-hint', '.desk-block > .desk-hint', '.device-row > strong',
    '.desk-panel .action-bar > strong', '.private-note dt',
    '.skip-link', '.header-inner nav', '.header-inner nav a', '.brand', '.site-footer a', '.site-footer > span',
    '.search-intro h1', '.search-intro h1 span', '.search-intro p', '.search-line', '.search-line .sr-only',
    '.topic-search h2', '.topic-links a', '.constellation a[data-map-topic]', '.topic-hint a',
    '.research-shortcuts a', '.research-shortcuts button', '.selection-menu a', '.selection-menu button',
    '#results-heading', '#stats-heading', '.filter-content h2', '#boolean-search-help', '#external-search-form > small',
    '#search-form .sr-only', '.search-line select > option[value]', '#search-form select:not([name=institution]) > option[value]',
    '#external-search select > option[value]', '.jump-trends', '.shelf a', '.shelf h2', '.trends-head h2',
    '.trends-grid h3', '.trends-switch button', '.catalog-label [data-dataset-label]', '.summary-links a', '.summary-links button',
    '.card-info > .result-type', '.detail-flags > span', '.detail-section h3', '.detail-version', '.record-terms > span:first-child', '.trends-empty', '#result-summary', '.detail-section dt', '.detail-maintain a',
    '.detail-jump button', '.detail-toolbar a', '.stat-section h2', '.open-label', '.record-tools a:not([data-route])',
    '.primary-button', 'button.secondary-button', 'a.page-link', 'button.page-link', '.library-favorite',
    '.preview-open', '.reset-button', '.more-topics', '.map-toggle', '.library-remove', '.batch-toggle',
    'button[data-desk]', 'button[aria-label]', '.auth-switch > p', '.auth-switch a', '.auth-switch',
    '.auth-copy h2', '.auth-copy h2 span', '#auth-intro', '#auth-heading', '#auth-message', '.auth-form small',
    '#workspace-title', '.desk-section-label', '.desk-heading h2', '.desk-panel > div > h2', '.desk-panel .state-tag',
    '.desk-panel select > option[value]', '.desk-panel .desk-overview a > span', '#directory-nav a',
    '.hub-links a', '.hub-intro h1', '.hub-intro p', '.hub-panel:has(> .hub-side) > h2', '.hub-panel:has(> .muted) > h2', '.hub-empty', '.hub-panel > .muted', '.workspace-user span', '.desk-overview a > span', '.hub-intro nav a', '.hub-tabs a', '.hub-field > span',
    'input[placeholder]', 'textarea[placeholder]', '[aria-label]', 'label:not([for^=work])', 'summary'
  ].join(',');
  const exclusions = '.pref-tools, [translate=no], [contenteditable], pre, code, .result-title, .result-description, '
    + '.result-meta, .result-match, .trends-list, .person-name, .detail-abstract, .library-title, .hub-paper, '
    + '.list-preview, .private-note dd, .record-terms a, .hotspot-choice, .claim-evidence, #external-expansions, '
    + '.lab-record > label, .claim-row, .material-data, .queue-filter select[name=topic], .library-item .result-link, '
    + 'label:has(input[name^="pin-"]), #research-card a, #research-card label, option[value^="f:"]';
  const original = new WeakMap();
  const attrs = ['placeholder', 'aria-label', 'title'];
  let language = 'zh-CN';
  let appearance = 'dark';
  const tools = document.createElement('div');
  tools.className = 'pref-tools';
  const trigger = document.createElement('button');
  trigger.type = 'button';
  trigger.className = 'pref-trigger';
  trigger.setAttribute('aria-expanded', 'false');
  trigger.setAttribute('aria-controls', 'display-preferences');
  // Static icon only. All strings and stored preferences are assigned through DOM properties.
  trigger.innerHTML = '<svg aria-hidden="true" viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M3 5h12M9 3v2m4 0c-1 5-4 9-10 12m2-9c1 2 3 5 6 6m1 7 4.5-12L21 21m-7-4h5"/></svg>';
  const panel = document.createElement('section');
  panel.hidden = true;
  panel.id = 'display-preferences';
  panel.className = 'pref-panel';
  tools.append(trigger, panel);
  header.append(tools);
  const options = [];
  function choices(key, items) {
    const group = document.createElement('fieldset');
    const legend = document.createElement('legend');
    const row = document.createElement('div');
    group.append(legend, row);
    for (const [value, zh, en] of items) {
      const button = document.createElement('button');
      button.type = 'button';
      button.dataset[key] = value;
      button.addEventListener('click', () => {
        if (key === 'language') language = value;
        else appearance = value;
        try { localStorage.setItem(storageKey, JSON.stringify({language, appearance})); }
        catch { /* Private browsing still supports the current page. */ }
        render();
      });
      options.push({key, button, value, zh, en});
      row.append(button);
    }
    panel.append(group);
    return legend;
  }
  const languageLabel = choices('language', [['zh-CN','中文','中文'], ['en','English','English']]);
  const themeLabel = choices('theme', [['dark','深色','Dark'], ['light','浅色','Light'], ['auto','跟随系统','System']]);
  const notice = document.createElement('p');
  panel.append(notice);

  function localize(node, attribute) {
    const text = attribute ? node.getAttribute(attribute) : node.data;
    if (!text) return;
    const key = attribute || 'text';
    const history = original.get(node) || {};
    if (history[key]?.translated === text && language === 'en') return;
    if (language === 'zh-CN') {
      if (history[key]?.translated !== text) return;
      if (attribute) node.setAttribute(attribute, history[key].source);
      else node.data = history[key].source;
      delete history[key];
      return;
    }
    const label = text.trim();
    let target = labels.get(label);
    if (label === '研究空间' && !attribute && node.parentElement.matches('.auth-copy h2 span')) target = 'research space';
    if (!target && !attribute) {
      const control = node.parentElement;
      const count = label.match(/^共 ([\d,]+) (?:项成果|篇论文)$/);
      const exportCount = label.match(/^导出 (\d+) 条$/);
      const library = label.match(/^(我的收藏|阅读记录|检索历史)（(\d+)）$/);
      const version = label.match(/^(真实数据|演示数据) · (R\d+)$/);
      const unread = label.match(/^未读 (\d+)$/);
      const selected = label.match(/^已选 (\d+) 项$/);
      const importing = label.match(/^确认新增 (\d+) 条$/);
      if (unread && control.matches('.action-bar > strong')) target = unread[1] + ' unread';
      if (selected && control.matches('.action-bar > strong')) target = selected[1] + ' selected';
      if (importing && control.matches('button')) target = 'Import ' + importing[1] + ' records';
      if (count && control.matches('#result-summary')) target = count[1] + ' results';
      if (exportCount && control.matches('.export-bar button')) target = 'Export ' + exportCount[1];
      if (library && control.matches('.desk-heading h2')) target = labels.get(library[1]) + ' (' + library[2] + ')';
      if (version && control.matches('.detail-version')) target = labels.get(version[1]) + ' · ' + version[2];
    }
    if (!target) return;
    const translated = text.replace(label, target);
    history[key] = {source:text, translated};
    original.set(node, history);
    if (attribute) node.setAttribute(attribute, translated);
    else node.data = translated;
  }

  function localizeControl(element) {
    if (!element?.matches(selectors) || element.closest(exclusions)) return;
    for (const attribute of attrs) localize(element, attribute);
    if (element.matches('textarea, input, select, [role=textbox]')) return;
    if (element.matches('option') && (!element.hasAttribute('value') || element.closest('datalist'))) return;
    // Never replace elements, children or form data. This also preserves focus and selection.
    for (const node of element.childNodes) if (node.nodeType === Node.TEXT_NODE) localize(node);
  }
  function localizeTree(element) {
    localizeControl(element);
    element.querySelectorAll(selectors).forEach(localizeControl);
  }
  const observer = new MutationObserver(records => {
    const edits = new Set();
    const trees = new Set();
    for (const record of records) {
      if (record.type === 'childList') {
        for (const node of record.addedNodes) {
          if (node.nodeType === Node.ELEMENT_NODE) trees.add(node);
          else if (node.nodeType === Node.TEXT_NODE) edits.add(node.parentElement);
        }
      } else edits.add(record.type === 'attributes' ? record.target : record.target.parentElement);
    }
    trees.forEach(node => { if (node.isConnected) localizeTree(node); });
    edits.forEach(node => { if (node?.isConnected) localizeControl(node); });
  });
  function theme() {
    root.dataset.appearance = appearance === 'auto' ? (systemTheme.matches ? 'light' : 'dark') : appearance;
  }
  function render() {
    theme();
    const english = language === 'en';
    trigger.title = english ? 'Language & appearance' : '语言与外观 · Language';
    trigger.setAttribute('aria-label', trigger.title);
    panel.setAttribute('aria-label', trigger.title);
    languageLabel.textContent = english ? 'Interface language' : '界面语言';
    themeLabel.textContent = english ? 'Appearance' : '外观';
    for (const {key, button, value, zh, en} of options) {
      button.textContent = english ? en : zh;
      button.setAttribute('aria-pressed', String(value === (key === 'language' ? language : appearance)));
    }
    notice.textContent = english ? 'Records, user content and some service messages keep their original language.' :
      '仅切换常用界面文字，论文内容和个人资料保持原文。';
    if (root.lang === language && root.dataset.interfaceLanguage) return;
    observer.disconnect();
    const wasEnglish = root.dataset.interfaceLanguage === 'en';
    root.lang = language;
    root.dataset.interfaceLanguage = language;
    if (english || wasEnglish) localizeTree(document.body);
    if (english) {
      observer.observe(document.body, {childList:true, characterData:true, attributes:true, attributeFilter:attrs, subtree:true});
    }
  }
  function restore() {
    let saved;
    try { saved = JSON.parse(localStorage.getItem(storageKey)); } catch { /* Fall back to site defaults. */ }
    language = saved?.language === 'en' ? 'en' : 'zh-CN';
    appearance = ['dark','light','auto'].includes(saved?.appearance) ? saved.appearance : 'dark';
    render();
  }
  function dismiss() {
    panel.hidden = true;
    trigger.setAttribute('aria-expanded', 'false');
  }
  trigger.addEventListener('click', () => {
    if (!panel.hidden) return dismiss();
    panel.hidden = false;
    trigger.setAttribute('aria-expanded', 'true');
    panel.querySelector('[aria-pressed=true]').focus({preventScroll:true});
  });
  tools.addEventListener('keydown', event => {
    if (event.key === 'Escape' && !panel.hidden) {
      event.stopPropagation();
      dismiss();
      trigger.focus({preventScroll:true});
    }
  });
  for (const event of ['pointerdown', 'focusin']) {
    document.addEventListener(event, e => { if (!panel.hidden && !tools.contains(e.target)) dismiss(); });
  }
  window.addEventListener('storage', e => { if (e.key === storageKey || e.key === null) restore(); });
  systemTheme.addEventListener('change', theme);
  restore();
})();
