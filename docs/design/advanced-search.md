# 高级检索与分类版本（E01）

对应FR-SEARCH-001～010、SPEC-SEARCH-01。保留BM25、精确标识优先和目录版本，补多选、子树、独立出版/OA条件、专属字段及日期升序；当前默认每页10，支持10/20/50/100，按SRS覆盖此前E02默认20的阶段约定。

## 布尔表达式、开放全文和等级

网页版在「更多筛选」打开布尔表达式。例 `("mutation testing" OR "fault injection") AND Java AND NOT Android`。运算顺序为 `NOT`、`AND`、`OR`，括号可以改写顺序。引号要求题名或摘要包含连续的原短语。布尔表达式和年份、数据集、目录版本等条件同时生效。PostgreSQL 用倒排索引计算交集、并集和差集，之后再读取命中的成果。只填布尔表达式时，相关度按命中的正向词项权重计算。`/api/works` 接受可选参数 `booleanQuery`、`openFulltext=true` 和 `ccfTier=A|B|C`。

「有免费全文直达链接」使用目录中开放论文的来源记录，接受标注为 PDF 的公开链接或可直接打开的 arXiv HTML。仅有出版首页的论文仍可通过原开放状态筛选。CCF 目前按公开目录的软件工程、系统软件和程序设计语言期刊全名匹配，结果详情显示来源。JCR 和中科院分区接入依赖获准对外展示的数据。 [CCF 官方目录](https://www.ccf.org.cn/Academic_Evaluation/TCSE_SS_PDL/)

## 作者、机构与精确标识

在「更多筛选」输入部分作者姓名即可查论文。`author` 只匹配论文署名中的作者，和学者编号同时使用时要求同一人。历史署名机构遵守下文的机构匹配范围。`sourceInstitution` 匹配论文来源标注的机构名称片段或完整来源编号，例如 ROR 标识前加 `ror:`。来源机构只能说明它出现在这篇论文中，不能据此认定某位作者就职于这家机构。

`GET /api/reference?dataset=real&revision=版本号` 返回同版目录中的历史署名机构、研究领域、最多 100 家来源机构候选和已发布的期刊分区。指定 `dataset=demo` 可读取演示目录。来源机构检索覆盖该版本的全部已核验记录，候选列表只用于提示。没有匹配记录的目录会显示空状态。未传 `dataset` 时仍保留原有目录维护接口。

主检索框支持完整 arXiv 编号、带版本后缀的编号、`arXiv:` 前缀、论文页或 PDF 地址，以及 arXiv 预印本 DOI。系统按基础编号匹配本库中的 DOI、归并前的 DOI 或开放获取地址。只在标题、摘要或参考文献出现的编号不会命中。跨库检索按编号请求 arXiv 并核对返回的版本。普通中英文问句可从内置术语表提取等价检索词，保留 Java 等限定词。每条扩展结果会标出所用检索词。

`maxPage` 是接口可请求的最大页码，从 0 开始。每页 10 条时，最大偏移量为 10,000 条，网页最多展示第 1,001 页。完整检索保留真实总数。点击「最新目录首页」保留当前条件，读取最新版本第一页。「复制快照链接」保留当前版本和页码，版本过期后可改查最新目录。

## 发布获准展示的期刊分区

应用不附带 JCR 或中科院分区名录，也不会自动下载。管理员先确认名录允许对外展示，再从「管理与治理」进入「导入与审计」，展开「发布已授权的期刊分区名录」。选择不超过 12 MB 的 UTF-8 JSON 文件，核对年份、体系、来源和记录数后确认发布。文件应包含字符串 `scheme`（JCR 或 CAS）以及下表的 `editionYear`、`sourceName`、`sourceUrl`、`entries`。网页自动读取当前版本并要求管理员明确确认授权。

也可使用管理员登录凭证调用 `PUT /api/admin/journal-rankings/JCR` 或 `PUT /api/admin/journal-rankings/CAS`。请求体为 JSON。

| 字段 | 内容 |
| --- | --- |
| `baseRevision` | 当前目录版本号，数值取自最新的 `GET /api/reference`。目录已变更时返回 409 |
| `editionYear` | 名录版本年份，整数 |
| `sourceName`、`sourceUrl` | 可核对的来源名称和网页链接，显示在论文详情中 |
| `publishAuthorized` | 管理员已核对公开展示授权后传布尔值 `true` |
| `entries` | 最多 50,000 条记录，每条包含期刊全称 `venue`、学科 `subject` 和字符串分区 `tier`。JCR 可填 Q1 至 Q4，中科院分区可填 1 至 4 |

每次发布整表替换同一体系的上一版并记录审计。网页拒绝空名录。只有管理员直接调用接口并同时提交 `withdraw=true` 和 `entries=[]` 才能从新目录撤下该体系，仍有效的历史快照保留当时的数据。期刊名按 Unicode 规范化后的全名匹配，忽略大小写和多余空白。同一期刊在不同学科可有多个分区，任一学科满足该体系的条件即可命中。网页仅展示本版已导入的分区，检索时用 `jcr` 和 `cas`，两项同时提交时需同时满足。详情列出具体学科和名录年份。

## 扩展数据源

「跨库检索」接受中文科研问题。系统在用户确认前提供中英文术语扩展，选中的扩展词随显式搜索发送。OpenAlex 语义接口以多语言模型匹配，关键词模式启用来源重排序。勾选 arXiv 后并行调取，两方结果按排名融合。同 DOI、同 arXiv 编号或来源提供的正式版本链接可合组，正式版优先展示并保留版本入口。

外部检索独立返回来源状态。各来源请求数和租约保存在数据库。OpenAlex 默认每天最多 50 次显式外部查询，可通过 `OPENALEX_SEARCH_DAILY_LIMIT` 配置，发出搜索前查询当天免费额度。arXiv 查询使用官方 Atom API，至少间隔三秒并维持单连接。某一来源达到限额时仍可显示另一来源返回的论文。 [OpenAlex 语义检索](https://help.openalex.org/api/semantic-search/) · [arXiv API 规则](https://info.arxiv.org/help/api/tou.html)

GET /api/works与/statistics共用SearchCriteria。type、scholar、institution、field、venue、publisher、oa用重复参数传多值，同维度OR、跨维度AND，各维度去重后最多20项，不拆实体名中的逗号。人物手选独立ID；默认institutionScope=same_contribution把人物和机构落到同一署名及V18多机构映射，any_contribution明确改为成果包含人物与任一机构。未选人物时均按成果机构集合。

领域默认includeDescendants=true，可改精确标签；__UNCLASSIFIED__专指无任何领域关系。树外原标签仍可精确检索，标明未登记分类层级。出版商/OA只筛论文，显式类型不含论文时返回400。

专属参数须明确且唯一选择对应类型，字段内多个片段OR、字段间AND；不适用返回400：

| 类型 | 参数 | 语义边界 |
| --- | --- | --- |
| PATENT | patentInventor、patentApplicant、patentHolder、patentNumber、grantBasis | 发明人、申请人、权利人分开；真实编号及授权依据有来源 |
| PROJECT | projectLead、funder、projectNumber | PI署名、资助机构、原编号或明确项目号；批准号/科学部/来源编号保留实际类型，其他部门字段不冒充项目号 |
| AWARD | awardName、awardAuthority、awardObject | 明确奖名、awardingBody/awardingInstitution、完成人或明确单位获奖对象；奖励体系/MOST发布者、提名者、个人署名单位不冒充授奖机构或单位获奖对象 |

year_asc新增日期升序，year保留降序，未知置后；日期保留四类业务语义和精度，不补造月日。完全空条件按原始created_at降序展示最新收录，修订不改变收录时间。结果返回effectiveFilters、orderDescription、taxonomyRevision，展示DOI/原编号及类型、OA、引用未知、摘要片段、来源和更新时间。hasConflict/conflictAsOf为当前待复核状态，另批查询并复制返回，不进入固定目录缓存；它不是历史冲突快照。

V19新增work_search_value与work_search_projection，按作品/修订保存原文、NFKC/大小写/空白规范值及规则标记；TEXT完整保留字段，只索引有界的作品/修订/字段键。发布事务同步写文本和筛选投影，启动时独立按投影规则补建旧修订，不能因旧search_document存在跳过。work_revision增加主来源及来源更新时间，旧值从当时已接受source_record回填，不用当前work污染历史。

field_taxonomy_release/node/closure保存整树、来源、依据、操作者和祖先闭包。GET /api/fields/tree?revision取不晚于所选目录的最近树；POST /api/admin/fields/tree带baseRevision/sourceName/sourceUrl/reason/nodes明确替换。最多500节点、20层，拒绝缺父、环、规范名重复、保留键和控制字符；父先子后插入，闭包、审计及目录指针同事务。原有成果标签不改，旧目录继续读旧树。

桌面高级弹窗以当前条件初始化，应用后替换基础四维；改变基础下拉退出高级，关键词/年份/排序保留。类型变化清不适用专属字段并提示；取消不落地、重置全清，失败/返回/取消登录保持任务与上一结果。统计和共著请求复用最近成功检索的完整条件，共著额外限制论文，不能丢多选或将专利发明人当论文共著；E05完整网络交互仍待完成。人物候选分页手选，/scholars省略page保留旧数组。管理员“领域分类树”可读旧版、编辑父子及来源、明确确认后整树发布。

固定模拟集search-queries-v1.json包含明确请求与预期ID集/顺序/总数/错误，报告随两种数据库CI附件上传。它不替代真实数据人工相关度、500条人工抽样或1万条/20并发性能门槛。[验证记录](../verification/advanced-search-2026-12-03.md)另记实际结果。
