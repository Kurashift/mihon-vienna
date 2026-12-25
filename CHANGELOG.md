# Changelog

All notable changes to this project will be documented in this file.

The format is a modified version of [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
- `Added` - for new features.
- `Changed ` - for changes in existing functionality.
- `Improved` - for enhancement or optimization in existing functionality.
- `Removed` - for now removed features.
- `Fixed` - for any bug fixes.
- `Other` - for technical stuff.

## [Unreleased]

## [v2.4.6] - 2026-12-25
### Added
- 本地三层合集目录支持与同步闭环：数据库迁移至 schema 32（`32.sqm`，新增 `local_folders` 表），支持子合集文件夹译名、自定义封面、拖拽排位与备份往返还原（`Backup.backupLocalFolders`，`@ProtoNumber 110`）
- 跨端进度防误覆盖护栏与跳转胶囊：阅读器落盘引入基于 `chapterProgressBaselines` 的乐观 CAS 保护；当远端同步推进进度时底部弹出轻提示胶囊支持一键续读、滑动或返回键关闭，不再静默覆写远端进度
- 「PC端藏库」与藏库「已下载」切换视图：顶栏下拉支持在藏库 / PC端藏库 / 已下载之间持久化切换；未配对时展示就地配对引导页并支持进入多端同步页自动 2.5s 轻量探活；补齐右侧快速滚动条、卡片序号与筛选空态
- 退回列表视口外定位与柔和归位脉冲：新增 `ReturnAnchorTracker` 与 `Modifier.returnAnchorPulse`，从详情页或阅读器退回藏库、书架、个人清单、历史页时自动把视口外目标卡片平滑滚入并轻闪提示
- 统一「导出清单」底部面板与高危清空自动备份：整合藏库、书架与个人清单导出；执行高危清空操作前自动写入带 `_pre-clear_` 前缀的标准 `.tachibk` 备份，手动还原任意 `.tachibk` 时同步恢复最近阅读可见性

### Improved
- 重构更新提示为底部抽屉并整理关于页：新版更新抽屉自动裁掉发布正文网页附件段，关于页与 README 补齐极简中文反馈入口与 Issue 模板；检查更新在 `api.github.com` 遇到 403/429 匿名限流时自动回退至网页重定向 + `SHA256SUMS` + `raw` 正文链路
- 局域网连接与诊断体验：请求自动绕过 Clash TUN 代理并优先走物理 Wi-Fi 直连，统一局域网连接与浏览报错分类，精简多端同步主界面并将高级选项收拢为原生二级设置页；「PC端藏库」顶栏补齐 ASMR 入口
- 性能与数据库稳健性：启用 SQLite WAL 多读连接池并升级迁移前快照支持 WAL 侧伴文件；消除个人清单跨标签卡顿与随机抽选 N+1 查库；统一简繁文案并清理 49 条废弃文案
- 本地合集阅读器体验：支持双向无缝循环、消除跨篇闪现，补齐顶栏总进度与读完提示

### Fixed
- 多端同步与永久阅读账本一致性（H1–H6 专项清零）：数据库迁移至 schema 33（`33.sqm`，新增 `history.visibility_updated_at` 毫秒列），彻底解决本地已隐藏历史被远端较早打开记录复活的问题；`applyServerDurations` 改为单调 `updateReadDurationMax`、`mergeForChapterMove` 改用 `max(time_read)` 防时长翻倍；`HistoryRepositoryImpl` 合并多条重复 `record_key` 不再清零未读在读页码；`MiennaLanSource` 页图 URL 携带 `file_mtime` 版本并移除易变 `token` 参数解决删页缓存陈旧；`MiennaLanContentHandlers` 补齐 `duration_only` 与乐观 CAS，手动标已读不再伪造历史；镜像重路由接入 CAS 护栏与显式未读同步
- 阅读器状态与交互修复：修复跨端进度胶囊弹出时提前覆写基线的漏洞；切篇与预加载前刷新数据库最新进度并加入 `chapterLoadGeneration` 代际并发保护；修复工具栏上下集切篇抹除邻篇断点与条漫甩滑停稳在过渡条时漏标上一章已读的问题
- 篇目与局域网书库自然排序：对称支持无编号带副标题系列（如《魔王城的魅魔》）插入虚拟 `0.5` 序阶、全角数字 `０`–`９` 归一化自然排序，局域网书库列表与平铺篇目对齐自然排序及状态筛选，本地库篇数排序统一按实际总篇数统计，个人清单优先展示按作品去重的 `work_count`
- 本地库与 UI 细节修复：修复本地漫画导入页闪退与新建个人清单主线程崩溃、三层作品计数与 SAF 保护、详情页非本地源五按钮挤压截断、书架底部抽屉与顶部溢出菜单闪烁，以及历史页未翻页 `0/N` 进度口径

### Other
- Version: `versionCode` 233 → 234，`versionName` 2.4.5 → 2.4.6；数据库由 schema 31 迁移至 schema 33（`32.sqm` 新增 `local_folders`，`33.sqm` 新增 `history.visibility_updated_at`）

## [v2.4.5] - 2026-12-21
### Added
- 多端同步与局域网共享（Mienna）：内置 Mienna PC 局域网源（`MiennaLanSource`）、手机端轻量局域网 HTTP 共享服务（`MiennaLanServer` + 前台保活服务，私网/Tailscale 白名单与常量时间 Bearer Token 鉴权，支持电脑直连阅读与 CBZ/归档推拉传输）、免注册云同步中继与 WebDAV 离线错峰中转；新增离线 Camera2 扫码（`zxing-core`，无 GMS 依赖）、裸 IP 自签 TLS `#pin=<SHA-256>` 证书指纹固定及双栏卡片界面（局域网 / 云同步）；双向同步覆盖阅读进度、中文译名、好本子、个人清单与备注、永久阅读账本（含隐藏态）、随机冷却池（50 部 / 1 小时）、书架分类、书签、阅读时长、显式自定义主封面/篇目封面（轻量 WebP ≤420×630 q=78）以及作品详情篇目排序/显示偏好与手动拖拽排位；支持 8 秒本地变更防抖推、退阅读 2 秒防抖推、前后台自动检查与冲刷、SHA-256 未变更短路与 5 分钟时钟偏移护栏
- 自定义个人清单工作台：数据库迁移至 schema 31（`31.sqm`，新增 `personal_lists` / `personal_list_items` 表），首次启动自动将旧 `marked_chapters` 数据无损迁移至默认「标记清单」并预置「已放弃」「关注作者」两张可改名/可删清单；支持作品/篇目双粒度收纳与备注、横滑多栏工作台（自定义清单 / 好本子 / 已读完）、全部/作品/篇目筛选、列表/网格切换与多选底栏；打通作品详情页、本地库筛选与阅读器右上角爱心（短按好本子 / 长按入清单）；备份协议新增 `Backup.backupPersonalLists`（`@ProtoNumber 109`）并兼容旧版 `BackupMarks`
- 本地合集末篇向后循环：「设置 → 阅读器 → 阅读」新增「本地合集内循环」开关（默认开启），多篇本地作品末篇下滑自动衔接首篇，首篇上滑仍到头停止
- 书架搜索匹配篇目原名与译名：书架搜索一次查询同时匹配内部篇目原名与中文译名，并排除本地虚拟单篇（`.__single__`）占位名

### Improved
- 界面入口与图标文案统一：「更多 → 分类」改为「书架分类」；个人清单入口图标统一为 `ViewList`，详情页长按底栏标记分组改用 `Flag`；本地库右上角菜单「刷新本库」置于「多端同步」之前；多端同步标签页顺序调整为局域网在左、云同步在右并补齐对称脚注；「更多 → 应用权限」移除与权限列表重复的「通知管理」「后台运行帮助」入口
- 代码结构与验证流程：将三个超千行 Mienna 文件（`MiennaSyncService.kt` 2,682 行、`MiennaLanServer.kt` 1,394 行、`SettingsMiennaScreen.kt` 1,512 行）拆分为 12 个按职责划分的子文件（各 221–694 行）；PR CI 移除 Detekt 静态门禁，保留格式检查、全仓单测、SQLDelight 迁移与 3 项 SQLite 完整性校验

### Fixed
- 全局搜索排除本地图源：全局搜索不再因本地图源 `lang = "other"` 将其过滤掉，保留未禁用的本地图源并透传命中的内部篇目标签，同时将 `"other"` / `"all"` 副标题正确本地化为「其他」/「多语言」
- 篇目名称排序误判：修复末尾带数字标题排序键被拼 `"0"` 乘十（如 `7` 变 `70` 排到 `14` 后）、连字符/波浪号数字区间粘连（`1-3` / `1~7` 变 `13` / `17`）以及行首缩写与词尾单字母被误判为罗马数字卷号的问题
- 多端同步历史与已读边界：时长同步仅对本机已有可见历史的条目保留原始 `lastReadAt` 补齐差值，不再用当前时间覆写历史或复活已隐藏历史；阻止显式未读篇目被远端旧已读状态回滚，并去重累计时长桶防止膨胀

### Other
- Version: `versionCode` 232 → 233，`versionName` 2.4.4 → 2.4.5；数据库由 schema 30 迁移至 schema 31（新增 `personal_lists` / `personal_list_items` 并迁移旧标记数据）

## [v2.4.4] - 2026-12-01
### Added
- 音声下载引擎：新增 ASMR 离线下载管理器，按 `downloads/ASMR/<RJxxxxxx 作品名>/` 目录保存音频、動画版视频（mp4）、同名字幕与封面；支持临时文件 HTTP `Range` 断点续传、HTTP 416/404 自动恢复、前台服务通知、Wi-Fi 限制、剩余空间保护与失败重试；内置本地索引、SAF 瞬时返回空目录保护与磁盘元数据一键重建索引；「设置 → 下载」新增「ASMR 下载」分组（下载音质、仅 Wi-Fi、并发数与保留空间）
- 音声离线播放：播放音视频、加载字幕与封面优先读取本地已下载文件，本地缺失时自动回退在线流；正在播放或队列保护中的曲目延迟删除；详情页支持整部、文件夹、单曲下载及长按三态复选框批量操作，音质低于当前设置时支持原子替换重下
- 音声下载管理页：音声主页顶栏新增下载入口（带进行中任务数角标），收藏页多选底栏支持批量加入下载；下载页分「已下载」「下载中」两栏，支持按最近下载 / 占用空间 / 标题排序、关键字搜索（标题/RJ号/社团/声优/标签）、长按批量删除并显示可释放空间、任务暂停/恢复/置顶/取消与核对本地文件；「已下载」左下角挂载同款悬浮球，单击定位或打开最近听过的本地作品，右滑随机播放一部本地作品
- 纯本地曲目页与点击分流：「已下载」卡片点右侧主体零网络秒开独立的纯本地曲目页（单顶层文件夹自动展开、轻高亮当前或最近听过曲目、支持长按多选与删除本地、删空自动返回），点左侧封面或本地页顶栏地球图标进入完整在线详情页
- 音声存储管理：「设置 → 存储与数据」新增「ASMR 存储」分组，分开统计「ASMR 下载」占用与「ASMR 临时缓存」，支持单独清理临时缓存而不影响已下载文件

### Improved
- 音声下载速率与切换流畅度：下载进度改为 400ms 时间节流与 1 秒窗口 EMA 平滑，数值统一使用等宽数字（`tnum`），不再高速跳动；下载页与本地页首帧同步从内存索引与封面缓存初始化，进出详情不再闪出空屏或状态切换
- 音声断网直达：断网打开音声主页加载失败且本地有已下载作品时，错误页「重试」旁提供「查看已下载」快捷按钮一键进入本地下载

### Fixed
- 音声详情页断网阻塞：拿到主曲目树后立即渲染并结束加载态，相似作品（neighbors）与语言版本（editions）改为后台独立异步补齐，修复断网命中曲目缓存时卡在加载圈长达 6 秒的问题

### Other
- 测试与工程：新增 10 组音频下载引擎、索引保护、离线目录与播放解析、速率节流、临时缓存及下载页 UI 模型单元测试；同步 `base`、`zh-rCN`、`zh-rTW` 三语新增文案
- Version: `versionCode` 231 → 232，`versionName` 2.4.3 → 2.4.4；数据库仍为 schema 30，无结构迁移

## [v2.4.3] - 2026-11-27
### Improved
- 启动：数据库迁移与启动初始化移出主线程，Activity 挂载后再读取启动状态，避免冷启动迁移阻塞界面线程
- 本地库：归档元数据与页数合并为单次遍历读取，本地篇目搜索改从当前索引数据刷新
- 快速滚动条：书架网格、书架列表与作品详情页篇目列表的滑块高度按内容总长比例缩放，拖动到底部时对齐末项
- 详情页标题：漫画与音声详情页标题在重组内容未变时保留系统文本选中区，复制不再被打断

### Fixed
- 本地库：老设备文件系统遇到带特殊 emoji 或 0B 异常篇目时不再连累整库读取失败。`find` 扫描并发排空 stderr，非零退出时保留有效输出并按条目降级到 NIO 遍历；作品目录建表按作品隔离异常，0 字节直接文件短路跳过归档探测
- 本地库：修复 SAF 临时空返回误判、存储缺失区分（`FileNotFoundException` 归类为 `MISSING`）、移动/导入篇目时的同步索引更新、互斥锁顺序、点开头目录键名、临时目录递归清理与封面迁移提交时机
- 本地筛选与详情页：统一本地浏览筛选语义（空合集与「隐藏已在书架中的作品」），修复详情页切换多选时截断篇目列表的问题；章节与历史仓库的 SQLite `IN` 查询按 500 条分块，避免大批量操作触发变量上限
- 阅读器：延迟删页的数据库更新改用不可取消的 IO 作用域，退出阅读器不再丢失提交；事件通道改为带缓冲；单页式翻页区分用户主动翻页，条漫离散滚动补齐落位，切换阅读模式或横竖屏时保留当前阅读页码
- 音声播放：修复切换音质时的空指针与代际竞态，补齐过期曲目树恢复失败兜底与 `release()` 清理；播放页界面状态改用 `rememberSaveable`；所有音频进度条在手势取消时解除拖动锁死，视频区长按 2 倍速在退出或销毁时恢复原速；收藏排序补齐下载量降序，锁屏控制同步倍速
- 界面与文案：修正导出/导入与「我的清单」图标语义、本地已读复核警告着色、标记列表多选顶栏与底栏、阅读页操作弹窗两行排布及更新弹窗按钮换行；去掉冗余成功 Toast，提升音频缓冲转圈对比度，补齐密码框无障碍标签，同步繁中支持页说明与音频文案，移除 15 条未使用的 i18n 键

### Other
- 代码质量：接入 Detekt 2.0 静态检查（含 GitHub CI 与基线管理）及 CodeRabbit 审查配置；清理 11 处零调用死代码，Detekt 基线从 390 条缩减到 387 条
- 重构：5 处重复音频播放/缓冲按钮合并为 `AudioPlayPauseButton`，4 处重复 `local_source_chapter_names_index.json` 读取统一为 `LocalChapterNamesIndexStore`，本地文件传输基础操作抽离至 `LocalFileTransferOps` 并补充单测
- Version: `versionCode` 230 → 231，`versionName` 2.4.2 → 2.4.3；数据库仍为 schema 30，无结构迁移

## [v2.4.2] - 2026-11-18
### Added
- 音声播放页：带画面的曲目（DLsite「動画版」的 mp4）出画面。封面位换成 TextureView 媒体舞台，视频不进 512 MiB 音频缓存、改走 ProgressiveMediaSource 流式读取；同名 wav 与 mp4 作为同一曲目的两行保留，字幕共用；设备解不了编码时只禁视频轨、保留声音，不跳曲；视频起播缓冲超时从 20 秒放宽到 60 秒。全屏横屏、控件 3 秒淡出、全屏内切倍速；画面手势为单击显隐或切换字幕布局、双击播放暂停、长按临时加速、左右半竖滑调亮度和音量。播放队列改为手风琴，展开一个作品时其余收起
- 阅读器：条漫极宽图双击时先算两个可达缩放档位，不再被限到同一大小；动画可反向，可被双指、窗口变化和页面销毁取消
- 统计：阅读概览单行四项——读过作品、全部读完、已读篇目、累计时长；已读篇目覆盖本地与在线的保留记录，与本库的当前已读分开
- 阅读器：7z/cb7 与 tar/cbt 章节也能删页，按归档自身格式重写（tar 条目不压缩直接复制，7z 由 libarchive 重压，LZMA2 单固实块，大包明显比 ZIP 慢）；rar/cbr 仍然只读，不显示删除入口
- 本地库：删完合集的最后一篇时可以勾选「同时删除空文件夹」，删除后自动回到「本库」并显示结果；仅通过文档提供器访问的目录保留

### Changed
- 撤销胶囊改为应用级：UndoPillService 与 UndoPillHost 统一承载，切标签页、进详情页不再连倒计时一起消失；位置与底部导航栏落点对齐；替换时只换文案，不再同时画新旧两条
- 同一动作只留一条胶囊：网格左滑切换已读时删掉滑动分支补发的「已标记为未读」，chapter_marked_read / chapter_marked_unread 两条文案从 base、zh-rCN、zh-rTW 移除
- 阅读器齿轮面板收成三栏「阅读 / 显示 / 操作」，默认打开「阅读」，模式、方向和裁边排在最前；面板最高 75% → 85%，内容底部留 16dp；删掉「条漫」「导航」这类连着出现、中间没有条目的分组标题
- 阅读器侧边进度条：上下篇箭头、页码和细轨居中对齐；横屏播放器与音量条占位或大字体时整组移到底部，已保存的侧边偏好不变；「始终显示篇目过渡页」移到单页式设置
- 搜索：搜索态不再渲染页面自己的按钮，顶栏只剩返回、输入框和清除；新增 searchActions 槽位给影响结果集的按钮（书架「筛选」）；搜索历史下拉改为输入框为空才展开
- 底部面板贴住屏幕底边：窗口铺满全屏，手势条安全区挪到 Surface 内部；手机态只圆上面两角，键盘弹出时整块面板抬到键盘上方；走 TabbedDialog 的五个面板与追踪信息面板一起生效
- 本地库导入页重做：未选来源时只有两个选择入口，选好后显示目标合集、折叠选项和底部按钮；分组目标提交前校验重名；「导入成功后删除原件」直接写在底部按钮上
- 本地库：同名导入只确认一次，默认跳过，勾选「替换已有文件」才替换能唯一匹配的同格式归档；先校验再原子替换，篇目记录与阅读进度、已读、书签、标记、译名、手选封面保留
- 本地库：文件夹还在的 0 篇合集留在「全部」并显示 0/0，可被标题搜索；不完整刷新保留上次确认的条目，暂时读不到的目录不再被当成删除；刷新时生成缺失封面，移动过的篇目保留原 ID
- 统计：清空观看进度只重置当前续读；清空阅读历史只隐藏列表；删除文件、删除本地条目、移出书架不清累计记录；标为未读撤回完成认定但保留时长；在线下载从书架卡片中间移到分隔线下的小行
- 「更多」：阅读设置按模式切换，进入单页式还是条漫设置由当时编辑的模式决定；书架清单与备份操作各占一行，不再藏在两层菜单里
- 文案：清空阅读历史统一叫「阅读进度」，缩放开关改回「禁用缩小」并删掉副标题，本库刷新失败提示改回「读不到本地库文件夹」；base、zh-rCN、zh-rTW 三份同步

### Improved
- 书架：仅在追踪筛选或评分排序启用时读取追踪记录；书架内部两个数据库订阅合为一个，查询仍在后台执行
- 全局搜索：多个来源同时返回时分别保留结果；反复进入搜索不再为每个页面创建独立线程池，并发数仍为 5
- 分页阅读器：相邻篇目在首次布局前加载完成时保持当前页；双页拆分按篇目分别保存，避免同页码的拆页插入其他篇目
- 备份：逐部读写漫画，不再同时保留全库篇目和完整备份字节；恢复前完整检查文件，保留原有 .tachibk 格式、阅读进度、译名、标记与自定义封面；好本子标记直接查持久化数据，封面编码完整后原子替换
- 下载：暂停后继续先等旧网络与文件任务退出，旧任务不能再停止新一轮下载；启动恢复、扫描、改名和删除按顺序提交完整索引
- 扩展更新：按仓库签名选择更新并校验下载包身份，私有更新原子替换旧文件，取消能中断网络
- 章节刷新：来源同步只更新来源字段，保留已有篇目 ID 与用户数据；下载改名失败时逆序撤回
- 阅读计时：切章与暂停时同步取走计时，保存期间保留篇目资源；暂停后已开始的篇目加载完成不再重新启动计时
- 详情页：隐藏五秒后合并数据库通知，返回时读取最新结果
- 章节拖拽：按了但一张卡片都没换位时不再提交 custom_order，排序方式也不会被切成「手动」
- 内置网页：跨主机跳转不附带原图源请求头，过滤 WebView 不支持的请求头；渲染进程退出后关闭失效页面并释放等待任务

### Fixed
- 已下载篇目多选底栏：选中已下载的网络篇目并显示删除入口时读取下标 5 越界崩溃，改为按按钮身份记录唯一展开标签
- 重复漫画检测：空标题和全空格标题不再匹配整个书架，仍可通过追踪服务识别重复项
- 详细网络日志：遮蔽 Authorization 和 Auth 的值，请求本身不变
- 阅读记录：清历史、移走文件、删除条目后累计时长不再归零；同一记录重复恢复不重复累加

### Other
- Database: schema 29 → 30（阅读记录拆分）。迁移前把整份数据库复制到 files/backup/pre-migration-<versionCode>.db，保留最近 3 份，只复制不恢复
- Version: versionCode 229 → 230，versionName 2.4.0 → 2.4.2（中间没有 2.4.1），以便原位覆盖升级
- CI: push tag 触发构建、验签并建 Release；PR 上并行验证 assembleVienna

## [v2.4.0] - 2026-11-13
### Added
- Local library: a work whose folder holds its pages or archives directly, with no chapter folder inside, is read as one chapter. The chapter is virtual (`.__single__`) and its url never moves once stored, so the work's progress, marks and translations stay attached to it. Loose images in such a folder are that chapter's pages; `cover.jpg` / `cover.webp` written by the app are excluded, so a cover never becomes page 1
- Local library: a single-work folder with no `cover.*` uses its first page as the cover, so the card is complete without opening the work
- Reader: deleting a page from a local or downloaded chapter can be undone. Long-pressing a page deletes the ordinary image or the ZIP/CBZ entry under it — the last page and read-only formats have no delete entry. Consecutive deletes are batched, the undo window is 5 seconds after the last one, holding the pill pauses the countdown and releasing it restarts it. The pill stays after leaving the reader and the batch is committed in the background: ordinary images are not copied, archives are rewritten entry by entry, and a failed replacement rolls the original file back
- Undo: taking works off the shelf, marking read or unread (selection, swipe, 读到此篇 / 此篇之后), adding and removing bookmarks, re-flagging, good-doujin marks, removing and clearing the personal list, removing works from the marks and good-doujin lists, and marking a finished work unread now end with a 5-second pill. Undo writes the values from before the action rather than running the action backwards: read state comes back together with its resume position and finish time, marks keep their original `markedAt` so the list order does not jump, and taking a work off the shelf restores its join date and categories without refreshing the date to now
- Undo: clearing history and deleting a category act immediately and offer the same pill instead of asking first. History is restored as absolute values — not upserted, which would double every entry's read time — and a deleted category is recreated with its members, its position in the tab strip, the five category filters and the default-category setting all pointing at the new id; a category with the same name created during the window is merged into instead of duplicated
### Changed
- Undo: the confirm dialogs for taking works off the shelf, removing or clearing the personal list and marking a finished work unread are gone. Those actions are fully recoverable, so the pill says what is kept — downloads, reading progress — instead of asking a question
- Undo: marking read offers no undo when 标记为已读后删除下载 is on and this action really deletes files. The files cannot come back, so the operation reports its result in a plain notice rather than promising an undo it cannot keep
- Notices: the reader, the history page and every screen sharing the snackbar now use the same pill — sized to its text, without the swipe arrow or the close cross
### Fixed
- Local library: after a refresh commits, the 「书架有更新了」 banner no longer reappears for the change that refresh just applied. The comparison is against the signature the completed refresh committed, not against the previous read kept in memory
- Local library: deleting the only chapter of a single-work folder deletes the work itself — the row and the card go, and the action bar offers the delete entry again
- Startup: a cold start that lands on 本库 or 更多 no longer holds the branded splash for its full 5-second timeout. Those two tabs never told the activity their content was ready, so the splash fell through to `SPLASH_MAX_DURATION`; they now say so like the other tabs, 本库 when its list has been served. Measured on a 553-work library: 5.0–5.7s → 0.69–0.75s, the same range as a start on the shelf
### Other
- Local library: the listing, page counts, chapter lists and empty-folder checks share one chapter-entry pass, which removes the 1.25-second retry every single-chapter work paid
- Tests: new cases for restoring read state, category deletion and restore, the local-directory baseline, reader page deletion, and single-chapter folders
- Version: `versionCode` 228 → 229, `versionName` 2.3.9 → 2.4.0, so existing installs can update in place

## [v2.3.9] - 2026-11-05
### Changed
- Reader: 跳过已读篇目 is back to the 2.3.7 behaviour. The 2.3.8 change made the "next" slot skip forward to the first unread chapter while leaving the previous direction at the immediately adjacent chapter; going back after a forward skip landed on a neighbouring chapter that had never been opened instead of the one just read, and the two chapter-navigation buttons advanced by different amounts. The 2.3.7 chain — trimmed once when the reader opens, static for the whole session, the same step in both directions — keeps the round trip closed and the transition shape identical to an ordinary chapter change. That is the better feel, so the 2.3.8 gated version is reverted in full: static filtering, `chapterList[pos±1]` for prev/next, the three-field `ViewerChapters`, and the setting subtitle 上下方向都会跳过；想逐篇重读请先关闭 are all restored byte-for-byte to their 2.3.7 state. The 2.3.8 `Changed` entry for 跳过已读篇目 above no longer describes the shipped behaviour. All other 2.3.8 changes (webp import and cover, audio queue accordion, home tab memory) and the pinch-to-change-columns feature are untouched
### Other
- Version: `versionCode` 227 → 228, `versionName` 2.3.8 → 2.3.9, so existing installs can update in place. This is a small release and can be skipped

## [v2.3.8] - 2026-11-04
### Added
- Shelf and local library: pinching the grid changes 每行数目 — spread two fingers for fewer, larger covers per row, pinch them together for more. It writes the same 1–10 preference the display settings' slider writes, once, when the last finger lifts, so the two never disagree and a pinch does not write dozens of times on the way. A pinch that starts on 自动 first measures how many columns the adaptive grid is showing at that width, so the first frame does not jump a column, and one that ends where it started leaves 自动 alone. List mode does not respond to it, and one-finger scrolling, paging between categories, pull-to-refresh and the long press that starts a selection are untouched
### Changed
- Audio queue: expanding one work now collapses the others, so only one work is open at a time. The accordion was implemented on a feature branch that never reached main; main still used the multi-expand set from 2.3.5. Opening a work writes every other live work into the collapsed set, because an untouched row would otherwise fall back to following the current track and spring open again. Folder rows are an accordion within their own work. A work added to the queue after the accordion is in use cannot open itself by becoming current. Closing the open work leaves everything closed, and a persisted multi-expanded state from an older build converges to one on the next open
- Reader: 跳过已读篇目 now applies only when continuing forward, instead of trimming read chapters out of the whole chain when the reader opens. The old static filter made the "next" chapter a distant one in the original order and could drop half-read chapters from the chain entirely; after a random jump, which uses a preloaded chapter snapshot, the landing chapter could be several unread chapters away. The chapter chain is now left intact and only the "next" slot skips forward to the first unread chapter. Re-reading from an already-read chapter keeps the original order, going back is never skipped, half-read chapters (read = false, progress > 0) are never skipped, and when everything ahead is read the immediate neighbour is kept. The previous chapter stays adjacent, which is what avoids the viewport rebuilds that made the earlier fully dynamic version unusable. The skipped-read count is passed to both viewer adapters and the transition UI so remote sources do not report skipped read chapters as missing ones. The setting's subtitle now describes the gated behaviour
- Home: the last selected tab is persisted, so coming back from the reader lands on the tab the reader was opened from instead of always the shelf. Voyager restores the tab from saved instance state, but a cold start after process death has no saved state and HomeScreen used to fall back to a hard-coded library tab. Explicit shortcuts and notifications still take priority. The preference reuses the previously unused `local_first_last_tab` key
### Fixed
- Local library: webp import and cover handling now follow the same format table as the reader. The import whitelist was a second handwritten list of seven extensions next to `ImageType`, which is how a readable format can be silently skipped during import; it now calls `PageImageName.hasImageExtension`. A chapter's `cover.webp` used to lose the封面 priority to a hard-coded `cover.jpg` and fell back to page order; the cover name is now matched by its base name plus any image extension in `ImageType`
### Other
- Tests: 9 new unit-test cases for the webp import/cover rules, 12 for the audio queue accordion (mutual exclusion, full collapse, migration from a persisted multi-expanded state, a newly queued work, folders across works), 5 for the home tab key mapping, and 12 for the skip-read forwarding rule and chapter-transition identity

## [v2.3.7] - 2026-10-23
### Changed
- App updates: the start-up prompt now offers three separate answers — 不再提示 turns the start-up prompt off for good, 忽略这版 skips the release on screen and lets the next one ask again, 更新 downloads and installs. The old 忽略更新 and 知道了 could not be told apart by their labels: one skipped a single release, the other only closed the dialog, and the difference (whether it asks again next launch) does not fit in a button. 知道了 was also equivalent to tapping outside the dialog, so it was never a third choice. The confirm label in its idle state is 更新 instead of 下载并安装, since the download states rename it anyway
- App updates: dismissing the start-up prompt — a tap outside it or back, which are the same answer — now only silences it for that visit. The flag lived in the process, and Android keeps the process alive between visits, so a dismissal outlived the visit it was given in: the prompt vanished on its own and never came back until the process died. It is re-armed when the whole app returns to the foreground, not when an activity resumes, so walking from the library into the reader and back is still one visit and the dialog never lands on a page. The prompt is also limited to the main surface — it used to appear on top of whatever was open, and on the about screen the release of a tap on the update switch landed on its scrim and closed it — and it refuses an outside tap for its first 400 ms so a prompt that arrives mid-gesture cannot be dismissed by the tail of that gesture
- About: a new switch, 启动时提示新版本, re-enables the start-up prompt. Turning the prompt off never touches the manual check in the same screen, and the toast shown when turning it off says where the switch lives
### Fixed
- Webtoon reader: crossing into the next or previous chapter no longer makes the viewport jump. A page that has not decoded yet was laid out at the viewport height; when its image arrived it collapsed to its own height and everything below moved by the difference — on a 2772 px viewport a 1806 px page moved the content by 966 px. Slow scrolling hid that behind a full relayout that re-anchors on the first visible child, a fling does not, which is why only fast swipes showed it. Each page's size is now read from the image header while the page list is built (CBZ/ZIP, directories and downloaded chapters), so a holder is laid out at its final height before the image exists
- Webtoon reader: the same fix covers 裁切页边, which only removes blank edges and leaves the page height unchanged, and 双页拆分 / 双页旋转适应, whose `w/2 × 2h` and `h × w` results are computed from the measured size. Pages whose size cannot be measured — remote sources, where the bytes are not on disk yet — keep the old behaviour
- Webtoon reader: the first frame of a chapter is no longer shown before its position has settled. The reader is revealed only when the page rests within one pixel of its target, or when the viewport is already clamped against the content edge, and the alignment chain now matches pages by identity rather than by object: the adapter hands out new instances on every rebuild, which used to abort the chain silently and left the reader transparent behind a loading indicator
- Reader: the window is no longer held back until the first frame is ready. That gate was an `OnPreDrawListener` returning false, which cancels the traversal and leaves the window at DRAW_PENDING — when the release did not land on a fresh traversal the window never drew at all, and the uncommitted first transaction kept WindowManager's sync group open, blocking the notification shade. The loading indicator now starts hidden and appears only when a viewer reports a slow first frame
- Webtoon reader: a chapter transition that is inside the viewport is kept as a transition when the adjacent chapter finishes loading, instead of being replaced by the thin divider under the reader's finger; and the viewport anchor follows the item that actually owns the top edge, not the selected page, which can already be scrolled out of view during a fast swipe
### Other
- Tests: unit tests for the alignment settle and clamped-position rules, the page identity that survives adapter rebuilds, and the dual page extent transforms

## [v2.3.6] - 2026-10-19
### Added
- App updates: the start-up prompt downloads and installs the release itself. 下载并安装 fetches the APK for this device's ABI with the app's own client (27.0 MB for arm64), compares it against the SHA-256 GitHub publishes for that asset, and hands it to the system installer; a mismatch deletes the file instead of handing over a broken package. The verified APK stays on disk, so the one-time "allow installs" detour costs a tap rather than a second download, and the download can be cancelled from the dialog. 更新日志 moved from the confirm button into the dialog body, since the confirm slot is the download now
- App updates: the download runs in a foreground service, so leaving the app, switching tasks or locking the screen no longer ends it. The notification carries the progress and a 停止 action, and a finished download opens the installer from its own notification — the reader who walked away does not have to find their way back to a dialog
- App updates: while bytes are moving the dialog cannot be dismissed by tapping outside it or pressing back; 停止下载 is the only way out, and it closes the dialog outright. A stray tap used to throw away the download and the megabytes already spent
- App updates: a link that stops delivering for twenty seconds now fails with a retry instead of spinning indefinitely. The read timeout was sixty seconds and never fired while a slow link kept dribbling a byte at a time
### Changed
- Audio player: the queue button moved from the top bar into the transport row, to the right of the subtitle toggle, where repeat and the sleep timer already are. The top bar keeps one icon for the favourite
- Audio detail: the similar-works header no longer prints a count beside its label. The backend always sends the same 20 works, so the number never told the reader anything the row did not
### Fixed
- Audio player: dragging the progress bar no longer stops at a stale position and springs back. The gesture captured its callbacks once, at first composition, so the caller clamped every seek to the duration from when the page opened — 0 while the track was still loading, or the previous track's length after a switch — and the release seeked to that clamped value. The callbacks now read the current state, the way the reader's page bar already did; the volume row's seek bar had the same capture and is fixed with it
- Audio list: tag chips are 4 dp apart however long the tag is. They were clickable Surfaces, which reserve a 48 dp touch slot and paint the chip centred inside it, so two 2-character tags sat 17 dp apart while a 5-character tag sat 5 dp from its neighbour in the same row. Measured on a 1280 px screenshot: the strip's gaps ran 4.0, 4.9, 5.8, 6.7, 10.4, 11.3, 17.1 and 22.6 dp

## [v2.3.5] - 2026-10-18
### Added
- Audio: the player's top bar has a queue button, and the queue and the recently played list are two tabs of one screen. The button returns to a queue page already on the back stack instead of pushing a second copy, so opening it from the player and coming back does not grow the stack
- Audio: a work page lists the other language editions the backend actually holds — 日语 / 中文 / 英语 chips under the circle name, the current one filled and not tappable. Only works with more than one edition get the row. Switching replaces the page rather than pushing it, since it is the same work seen differently. The list is filtered by `other_language_editions_in_db` rather than by `language_editions`, which advertises editions this backend has no copy of: RJ335418 lists an English release whose detail request answers 404
- Audio: the browsed lists can be narrowed to works that ship subtitles, from the overflow menu ("字幕：只看" / "字幕：不限"). It is a filter rather than a sort, so it re-requests the list in place and never moves the tab, and the favourites tab does not offer it — that list is held locally and there is no request the flag could narrow. Measured against the live API: 8032 of 62897 works carry subtitles, 病み narrows from 47 to 2, the tag feed from 3534 to 443, and the popular recommender answers 41 of 100 rows with it. The two settings are separate cache entries, so flipping the flag back is a repaint rather than a round trip
- Audio: an account page behind the browse menu's account entry — the name, the bound email, and the two changes the app can make on its own. Changing the password takes a new password and a confirmation (five characters, the same minimum registration uses) with a reveal toggle, and answers with a done state; the backend asks for no current password, so no field offers one. Unlinking the email asks first and names the address. Signing out lives here, and signing out is now one operation that drops the token, the name and the rows they fetched together — two screens can sign out, and clearing the token alone would leave the favourites tab looking at a collection with no owner
- Audio queue: a work's tracks are shown once, with the folders inside it as their own rows, and only works with more than one folder get those rows. Expanding and collapsing a work or a folder is remembered across visits, as two sets per level: a row nobody has touched follows the track being played, while a row the user closed stays closed even while it is current. Keys of works and folders that left the queue are dropped on the next visit rather than accumulating in preferences
- Audio queue: swiping a work, a folder or a track to the left reveals a delete button; the button deletes, the swipe does not. Used at all three levels so the gesture reads the same wherever it is tried
- Audio detail: the similar works row starts folded, with the count beside its label and a chevron, and opening it once keeps it open on the next work. A row of cards that tall used to push the track list off the page on first open
- Local library: chapter files copied into the library from outside the app are picked up when the browse screen is entered and when the app comes back to the foreground, without a prompt or a progress bar. The scan reuses folders whose own mtime is unchanged — listing a folder's files is the expensive half of the pass — and is rate-limited to once per five minutes so returning to the shelf a few times in a row does not repeat it
- Reader: the audio bar and the chapter jump pad stay where they were dragged. Both were held only in the composition, so leaving the manga or restarting the app put them back at the left edge. Each is now stored as a fraction of the distance it can travel, so a rotation keeps the same relative place instead of clamping to an edge, and the audio bar's compact form and the one in the app bar share one spot
- App updates: the release the background check finds is now announced by a start-up dialog, not only by the red dot on the More tab. It names the version and offers three answers that mean three different things: 忽略更新 writes that release's version to preferences, so this version never asks again while the next one does; 知道了 closes the prompt for this launch only, since the state behind it is in memory; 更新日志 opens the release notes — the same dialog the About screen's own check opens, with the download button. The red dot is left alone, so the indicator and the prompt can be switched off independently, and the prompt is held back while the first-use onboarding is on screen

### Changed
- Audio: "播放列表" is now "播放队列" and "播放历史" is now "最近播放", with the removal and clear dialogs worded to match. The old names described a collection and a log; the screens show what plays next and what was heard
- Audio: the recently played list is one row per work again. Rows used to expand into their individual tracks, each with a progress bar, a date and an add-to-queue button, which made a list of works read as a log. A row now shows the work, the track it was left on, and a play button that resumes that track where it stopped — or starts it over when it was finished
- Audio: the sort menu is ordered random, sales, rating, collected, then release and date added. The two popularity measures now come before the dates, since a browse session usually starts from "what is good"; release and creation stay together at the end because they answer the same question — when the work itself appeared. "下载量" is renamed "销量", which is what `dl_count` holds: DLsite's own sales, not downloads in this app
- Audio: a queued work's tracks are kept together. Adding tracks used to splice them onto the front of the list, so a work's tracks could sit in two places and playback order was whatever the list happened to look like. The store now groups by work and folder on write and on load — works in the order they first appear, folders in theirs, tracks in theirs — and re-saves a queue written before this, once, since the grouped result equals the stored one afterwards
- Audio detail: the circle name and the voice actors share one line, separated by dots, instead of two labelled rows. They are the same kind of fact, and the second row cost a line without saying anything extra. The tag line is a single horizontally scrolling row rather than a wrapping block capped at twelve — a work carrying a dozen tags pushed the track list down by two or three lines
- Overflow menus are as wide as their longest entry. `DropdownMenuItem` lays its text out with `weight(1f)`, so an entry not told how wide to be collapsed to its padding and clipped the title; the titles are now measured up front and the menu is given that width, with every row stretched to it so the whole column is tappable
- Tab icons: the updates bell rings and the local library folder squashes when their tab is selected. Both were static outlined glyphs; each is now an animated vector driven by whether its tab is current, with the motion short enough (420 ms and 300 ms) to read as the icon settling rather than as an effect
- A local work that gains a chapter file is re-dated, so it moves to the top of the import-date order. The import screen already did this for the works it added chapters to; a file copied into an existing folder and picked up by a directory scan came through the remote-update path instead and kept the date it first appeared at. Only an addition counts — a file replaced under its own name and a deletion leave the date alone

### Fixed
- Audio: translated works show similar works again. The recommender only holds vectors for the original edition, so a details page opened from the library on a Chinese release answered with an empty list while its Japanese sibling answered with a full page. An empty direct answer now asks the sibling edition named by `other_language_editions_in_db` once, and never walks further. A direct answer takes about 1.1 s and the sibling path about 0.6 s once the detail response is cached, so the row's 2.5 s budget was raised to 6 s to cover the second request
- Audio: signing out clears what was on screen. The browse page keys "signed in" on a token and a name together, and the recommended feed is keyed by the account, so the cache is dropped and that tab reloads instead of showing the previous account's rows
- Audio: the player's immersive strip is a single target again. Cycling the subtitle display mode was bound to the 40 dp thumbnail, which left every tap to its right landing on nothing; the whole row now cycles, while the lines that own an action (copy, open the circle's works) keep theirs and pass the rest through
- Audio queue: a work whose tracks came from several folders no longer hides them. The queue header names the folder when a work has one, the folder count when it has several, and the rows underneath carry their own expand state
- History: local chapters now follow the library-wide chapter title mode. Each entry's title came from the `chapter_flags` snapshot that was written the last time that work's details screen was opened, so after switching local chapters to translated titles only the works whose details screen had been visited showed the translated name; every other entry kept the old value and fell back to the original. The preference is now applied to the display copy the way the details screen, the reader and the mark lists already do it, and nothing is written back — scrolling through history cannot change a stored setting

### Other
- Tests: unit tests for the queue's work-and-folder grouping, the store's reordering on add, the local re-dating on a chapter addition, and the history entry's display mode

## [v2.3.3] - 2026-10-15
### Added
- First-use guides: the local library's bottom-start button explains its three gestures the first time it is seen — tap to return to the last read work, drag up for a good doujin, drag right for a random one — as three capsules carrying a Material icon, each placed where its gesture happens, over a scrim with a hole cut for the button. A tap anywhere moves on and Back ends the whole thing; an empty library waits (bounded at 5 s) for the list and the button to exist before showing it, and leaves the flag untouched so a later visit retries. The flag lives in app state rather than in preferences, so a backup does not carry it
- First-use guides: the reader's tap-zone overlay carries the swipe-to-jump directions as a smaller line under its MENU label, which is where the finger lands to steer — up/down for the paged viewer, left/right for the continuous one. Local works only, since the random pools are local-only, and a line wider than the screen steps its size down until it fits. It is drawn on the overlay itself, so the first-use education is one overlay rather than a second guide chasing it
- Settings: Advanced gains "Show the feature guides again", which re-arms both guides (and the native tap-zone overlay) and answers with a short "Feature guides reset" capsule. The entry carries no subtitle — the capsule is the confirmation
- Audio: searching inside a category page now keeps that category. The tag is pinned by name (`$tag:Name$`) with the typed terms appended after it, space-separated (an AND), so re-searching inside a tag narrows that same tag instead of replacing it, and clearing the box returns to the tag's own listing. The old path held the tag only when the dictionary happened to resolve the name to an id; when it did not — not loaded yet, an alias spelling, an ambiguous name — the search silently became a plain keyword search, and the next search discarded the tag
- Audio: search terms are matched against the category dictionaries through the local normalizer (simplified/traditional, shinjitai/kyujitai, full/half width, case), and a term that matches only under normalization is rewritten to the dictionary's own spelling before it is sent. The traditional 處女 answers 2 works against the backend where the tag's simplified alias 处女 answers 2640, because the backend folds nothing; the rewrite sends the spelling the index actually holds. Everything else goes out exactly as typed — there is deliberately no blind traditional→simplified conversion (愛 answers 5235 works, 爱 3553), and a term carrying `$` is left alone so a pinned marker cannot be corrupted
- Audio: free-text search returns the union the backend has always had. Its index covers work titles and tag names — the bare word 耳かき answers 4798 works where the tag's own filter answers 4533, and the tagged works are all inside the free-text result — so a word that names a tag now finds the tagged works and the title matches together. Strict tag-only filtering is what the category pages are for
- Audio: the detail page's title supports selection. A long press opens the native selection with a menu offering copy and search-ASMR, both acting on the selected text, while a tap still searches the whole title. The machinery was extracted from the manga info header into a shared component, so the manga page keeps its entries and its behaviour
- Audio: the detail page fills in its own header when it opens from a snapshot. Arriving from the player, the mini bar, history, a playlist or the reader handoff used to carry an id, title, circle and cover but no tags or voice actors, so both were missing from the page; it now fetches the work by id and uses the completed record for favourites as well. A failed fetch is silent and the page stays usable
- Audio: the player's track title and the circle name on the detail and player pages can be long-pressed to copy, and the circle name on the player taps through to that circle's works
### Improved
- Incognito mode stays on across restarts. Relaunching the app used to switch it off, so a mode meant to be left on had to be re-armed at every launch
- Incognito mode no longer announces itself with a banner. The bar across the top, the status-bar tint and the ongoing notification with its own channel are gone, and the state is carried by a glasses mark on the More tab's icon instead: drawn in the icon's own colour in the empty upper half of the glyph, fading in when the mode is switched on and riding the glyph's own bounce when the tab is selected or left. The history screen shows a one-line note while the mode is on, which is where a reader notices the entries are not arriving; the mark reflects the global switch only, and a per-extension incognito does not show it
- Reader: a finished chapter reopens at its first page. It used to open on its last page, so re-reading a chapter that was already marked read started at its end; the read mark and the stored progress are unchanged, and a chapter that is only part-read still resumes where it was left
- Chapter list: rows without a cover were rebuilt around a fixed title line. The reading progress shares the title's line, right-aligned on the same baseline, and the row is top-aligned with a fixed title inset, so the title and the progress stay exactly where they are whether or not the row carries marks or a scanlator, and a progress value appearing after a chapter is opened no longer moves them. The marks (heart, bookmark, flag) moved off the right-hand rail into the row itself: they sit at the right end of the second line, directly under the progress, with the scanlator on its left, and that line is laid out only when it has something to show — a plain online chapter is a single line of title and progress. The rail's read tick is gone from these rows too: a read chapter is the dimmed title and its x/y progress. Rows with a cover keep the rail and its reserved slots, where the marks have the room
- Chapter list: the downloaded marker changed from a filled check circle to the download-complete glyph, so it can no longer be taken for the read tick; the updates list draws the same indicator and follows along
### Fixed
- Reader: dragging the seek bar to the end of a long-strip chapter now enters the next chapter. The drag landed through a path that bypassed the "preload the neighbour when the end is near" logic, and with the next chapter unloaded the adapter ended on a transition card that can never become the selected item, so the view stayed clamped at the end and no further dragging started the preload. Landing at the end now preloads the adjacent chapter explicitly; verified on the emulator with a three-chapter local work, where the same drag did nothing before and now brings the next chapter in. The paged viewer is unaffected
### Other
- Format: import ordering in the coach-mark overlay and the browse source screen, which had kept the code-format check failing

## [v2.3.2] - 2026-10-03
### Added
- Extensions: source extensions are found again on ROMs that gate package visibility behind their own permission. MIUI/HyperOS, ColorOS, OriginOS and HarmonyOS define `com.android.permission.GET_INSTALLED_APPS` and ignore the AOSP `QUERY_ALL_PACKAGES` declaration, so `getInstalledPackages` returned nothing and every installed extension silently vanished. The app now declares and requests that permission too, offered as "Installed apps access" in the onboarding's permission step and on a standalone "App permissions" screen under More; granting it rescans the extensions on the spot instead of needing a restart
- Settings: a standalone "App permissions" screen under More lists the install-apps, notification, background-battery, installed-apps and local-library-access permissions. Each row is a switch that can be tapped either way: ungranted opens the request (a runtime prompt where the platform provides one, the matching system screen otherwise), granted opens the system screen where it can be turned back off. The onboarding's permission step shares the same list

### Improved
- Reader: a long-strip chapter entered from the previous one now keeps the progress it already had. Sliding forward into a chapter that was left part-read rewrote its stored position with wherever the scroll happened to land, so the chapter's own bookmark was lost the moment it was re-entered; the write is now held until the position reaches the stored page again, and a flick that lands past the end still counts. Opening a chapter directly and scrolling back to an earlier page is unaffected
- Reader: refreshing the viewport while a chapter transition is on screen no longer jumps position. The transition was matched by object identity, but the object is rebuilt every time, so the match always failed; it is now matched by its from/to chapters
- Settings: the "skip read chapters" switch gained a subtitle saying it applies in both directions and must be turned off to re-read a chapter
- Localisation: the local import screen no longer shows Chinese to readers of other languages. Its 49 strings, the chapter-move screen, the collection picker, the audio notification buttons and the export filename suffix were hardcoded in the code and are now resources, so they follow the app language like everything else

### Fixed
- Local library: a restored or newly added chapter no longer shows a wrong page ratio. The insert that creates a chapter writes the page count and the reading progress side by side, and its last_page_read value is a CASE that mentions the page count first — so the generated parameters put the page count before the progress while both callers passed them positionally in column order, and the two were stored swapped. A 22-page chapter restored at page 2 read "1/2", one at page 1 read "0/1", and one never opened showed no ratio at all; opening such a chapter also reset its progress, because the reader rewrote the real page count over the number that had been stored as the page count and cleared the progress that was sitting there. Both callers now pass the two by name, and a one-time migration swaps the pairs already stored, using the page count in the chapter's memo as proof so a legal row is never given a made-up denominator
- Local library: restoring a backup now recognizes a file written while that swap existed, so a chapter's progress and its page count come back the right way round instead of a chapter showing a denominator made of its own progress. The page count the local scan recorded in the chapter's memo is what proves the swap — in an affected row the stored progress equals that count exactly, which an unread chapter can never hold — so a row without that proof, such as a cloud chapter whose memo is empty, is still restored exactly as it was written
- Local library: a restore no longer lets a chapter's own damaged state overwrite the file's. The merge that picks between the two used to take whichever progress was non-zero, so a row left with its progress at or past its page count — the footprint of the swap above, and not a page a reader can be on — could be kept in preference to the file's valid value. The device's position now only wins when it is a readable one and further along, so a good value can never be replaced by a broken one
- Local library: a single damaged chapter file no longer takes a whole work's chapter list down with it. Format detection ran unguarded, so one unreadable file aborted the build of the listing; the file is now kept as a name-only entry — still visible, still deletable — and the failure is logged instead
- Local library: an empty scan is no longer written to disk, and a readable folder no longer trusts an empty index. After a reinstall the library could come back empty and stay that way for up to a day, because the empty result was persisted over a good index; an empty scan now leaves the index alone, and a readable folder that finds an empty index rescans and repairs it
- Local library: a failed refresh no longer claims the shelf has updates. The banner told the reader to refresh from the menu while the reason it could not be read was the same failure; it now says only that the folder could not be read, and the update flag is left as it was
- Local library: importing chapters whose names need cleaning no longer fails on external storage. The preview and the import now derive the destination name through the same routine — trimmed, length-capped, with the extension reserved — so a name that FAT or exFAT would reject no longer aborts the import with "Cannot commit imported chapter"
- Local import: a rejected source's message no longer stays on screen after a later pick succeeds. The rejection list only ever grew, so one bad pick kept its red line up for the rest of the visit even once a usable source had been chosen

### Other
- Chinese (Simplified): corrected mistranslations (unfinished list, free rotation, source search), unified terminology (chapters, lists, restore) and fixed punctuation and spacing
- Chinese (Traditional): filled in 149 missing strings — the local library, lists, chapter title translations and audio screens previously fell back to English — and corrected Taiwan wording throughout
- Dialogs: confirmation titles now name the action instead of a generic "Are you sure?", and bodies state what happens instead of asking the same question again
- Empty states: the caption under the face now reads as an invitation rather than a report ("nothing to clear" became "there is nothing to clear yet")
- Removed three stale string keys that no code referenced

## [v2.3.1] - 2026-09-27
### Added
- Audio player: the progress bar now shows how much is buffered, as a second segment between the played and the not-yet-loaded parts. The player had been publishing that position every half second all along with nothing drawing it, so the bar could only say where the track was, never how far ahead it had read

### Improved
- Audio player: the progress and volume controls are drawn as one thin line instead of Material's stock slider. They were unstyled defaults — a 16dp pill under a 4×44dp vertical bar — where the handle sat on a track wider than itself and the current value could not be read at all. The track is now 4dp, the handle a dot ringed in the page's own background so it reads as sitting on top of the line, and the player page and the floating reader bar are drawn by the same routine so they cannot drift apart
- Audio player: the volume control is a row of thin dashes rather than a second copy of the progress line. The two answer different questions — where in time the track is, versus how many of a fixed set of levels are set — and drawn identically they were indistinguishable at a glance. The filled count is also the volume, readable without knowing the maximum
- Audio player: the volume control no longer disappears at zero. A dot parked at the start of an empty track was suppressed as a rendering artifact, but there zero is a setting the user chose, and a control with no visible handle reads as broken rather than muted
- Audio player: seeking no longer waits on a network round trip before it can start. Every start resolved the work's streams through the API first, because a stored address may predate the current quality setting or the file layout behind it — that step is correct, but the only thing making it cheap was a five-minute HTTP cache, which expired exactly when it was needed most: opening a track from history or a playlist hours later. The track tree is now held in memory, so the resolve is a lookup instead of a request. Measured against the live backend, the tree endpoint answers in ~336ms and the media CDN in ~120ms with 5–9 MB/s throughput, so the wait was never the server being slow
- Audio player: a stream whose address has genuinely gone now re-resolves instead of skipping the track. Because the resolve can now be up to 30 minutes old, a track can be handed an address the backend has since replaced; that failure was previously treated as non-transient and advanced to the next track, so asking for track 3 played track 4. It now drops the cached tree, asks once more, and resumes in place
- Audio player: media no longer fills the JSON cache. The CDN answers audio with a four-hour max-age, so the 20 MiB cache was collecting multi-megabyte tracks and pushing out the work and track trees it was sized for. Media is cached once, by the player's own 512 MiB cache

### Fixed
- Work page: long-pressing the work's own title no longer selects a chapter. In the local library's cover grid the long press is arbitrated by the grid itself, and it resolved the card under the finger through the same hit test a drag uses — one that falls back to the nearest cell from anywhere in the list. A press on the title, the description or the chapter header was therefore answered with whichever chapter happened to be closest, so the title's own copy/search selection came up together with a chapter selection. A press now has to land on a card to be claimed; the fallback still applies to a drag, where the finger legitimately leaves the cards
- Local library: selecting all no longer leaves one work out. The url-to-id translation behind select all, invert, range selection and the random pool was derived from a query that joins chapters, so a work with no chapter rows — one that has been scanned into the listing but never opened — simply did not exist in it. The list went on showing that work while the selection quietly skipped it. The mapping now comes from the works themselves
- Local library: the count no longer lags behind the list. Browsing the library uses an empty query, where the search state means "everything", and that branch carried no url — so a listing change produced parameters identical to the previous ones, was filtered out as a duplicate, and the count only caught up on the next filter change
- Local library: a deleted work no longer comes back after a restart. Removing a card cleared the listing index but left the chapter-name index, which is what the listing is rebuilt from when that index is missing or older than a day
- Local library: deleting a work no longer fails because a file is already gone. The delete path treated "this file is not there" as an error, so a work whose folder had partly disappeared could not be removed at all, and the count and the list kept disagreeing with what was on disk
- Local library: moving chapters out of a folder no longer leaves the emptied folder behind. It was the source of the leftover cards above: the directory was removed without touching the indexes or the database row

### Other
- Dependencies: flexible-adapter moved from a jitpack commit hash to the Maven Central release upstream uses. The pinned commit is a 2021 build whose artifact jitpack no longer serves, which left the project unable to resolve its dependencies at all once the local cache was cleared
- **Signing key changed.** The release key was lost, so builds from this version on are signed with a new one. It cannot overwrite an existing install: Android refuses a package whose signature differs, and the app's own data cannot be carried across. Updating therefore means uninstalling first, which erases reading progress, read marks and shelves unless a backup is made beforehand. See the release notes for the exact steps

## [v2.3.0] - 2026-09-21
### Added
- Local library: PDF files are read as chapters. A PDF has no image files to list, so each page is rendered on demand and then treated exactly like a page from any other format, which keeps dual-page splitting, zoom, the automatic background and save/share/set-as-cover working with no format-specific code. A PDF can be imported like an archive, and a folder of them is a folder of chapters
- Local library: the filter row can show only the works that are not on a shelf yet, so a batch of newly added folders can be sorted into shelves in one pass
- Local library: a long press now starts a selection. Several works can be put on a shelf, marked read, taken off the shelf or deleted at once
- Shelf picker: the default shelf is offered as an explicit choice, so a work can be put on a shelf without also being filed under a category
- Work page: opening a work from the local library while it is filtered to 标记 or 好本子 now shows only those chapters, so the few that put the work on that list are not hidden among all of them. It is a property of that visit rather than a setting: the filter sheet offers 全部 / 标记 / 好本子 under 显示范围, reaching the work from an unfiltered list or from the shelf still shows everything, and following a random pick keeps the same part
- My lists: opening a work from the marks list or the good-doujin list shows that list's chapters, the same way the library's mark filters do
- Work page: the bottom-left random gesture now stays inside 标记 / 好本子 when the page is narrowed to one of them, and says "No other marked works available" instead of opening an empty page. Two things had to line up for the jump to land somewhere readable — the candidates inherited from the browse list were the ones that list had at the time, so they are now narrowed by the scope in force (the filter sheet can switch it after arriving), and the fallback pool used when there is no browse list to inherit was the whole library with the reading filter alone. A jump that lands outside the scope opens a work carrying none of the chapters the destination then tries to show
- Work page: which chapters a random jump opens with is decided by the mode you picked, never by the gesture. Only 标记 and 好本子 narrow a page, so a random good-doujin jump keeps 好本子 when that is the mode in force and opens the work whole otherwise — including from an unfiltered list, where it used to narrow to 好本子 on its own. That gesture always draws from the good-doujin list whichever filter the screen carries, so under 标记 it would land on a work with no marked chapters and open an empty page; the reader did not ask for a mark-narrowed page by dragging from a screen that says nothing about which chapters to show. The other gesture still keeps whatever mode the page is in
- History: each entry now shows how far into the chapter you left off — the same x/y page progress the reader shows, next to the date, and only for an unfinished chapter that was actually opened, matching the updates list
- Work page: an empty chapter list now says so in the list area, in the same face-and-caption style the other empty screens use. It used to just stop under the header, which read as still loading. It names the right reason too: a work whose chapters are all hidden by the filters or the display scope says "No chapters under the current filters", while a work that genuinely has none keeps the existing message — telling the first one "no chapters" would read as the work's files having gone missing. The line stays hidden while a fetch is in flight, when an empty list only means the chapters have not been read yet
- Main screen: backing out of the shelf tab with the system back shows a short centered "press back again to exit" capsule floating above the bottom bar; it lets taps through, and a second press within two seconds leaves the app. Deeper screens and dialogs keep their own back behavior

### Changed
- Local library: the date sort is now a sort key of its own, chosen from the menu, instead of one whose meaning followed the filters. It offers 最近在看 under 在看, 看完时间 under 看完, 标记时间 under 标记, 好本时间 under 好本子, and 导入日期 always — the dates the filter actually guarantees exist, with 导入日期 trailing since a list narrowed by an event is usually about that event. So 好本子 can be ordered by import date, and 剩余 is never offered a finish time it cannot have
- Local library: 标记 and 好本子 keep their own dates. They are two marks on two different stores — a work can be flagged without being a good doujin — so ordering a good-doujin list by flag times would have read a store that list was never filtered against
- Local library: 在看 (formerly 在读) is now ordered by when the reader last opened a chapter, not by when they last read one far enough to count. The old rule required finishing a chapter or reading past its second page, so a work the reader dipped into and left kept its old position — only works already read to the end ever moved. Any visit to the reader now moves the work to the top
- Local library: a date follows only within its own filter. 最近在看 follows the reading filter to 看完时间, and 标记时间 follows the mark filter to 好本时间 — but a change to the other filter leaves the date alone. Looking at 好本时间 and switching 在读 against 读完 is comparing the same marked works by the same date, so the date no longer moves out from under the reader on every switch; only the filter that supplies the date can move it. 导入日期 belongs to no filter and never follows
- Local library: every date sorts newest-first by default, including 导入日期. The import date used to share its direction with 标题 and 篇数, so it could never be newest-first while the title list was A-to-Z — and turning one turned the other. It now has a slot of its own, like every other date, and the ordering is applied to the list rather than left to the source
- Local library: when a filter change leaves the date key with no date to mean (全部 or 剩余 with no mark), the ordering falls back to the title key rather than to 导入日期. A reader who was on 最近在看 and lands on 全部 did not ask to see the library in arrival order
- Local library: the filters, the sort key, the date it means and each date's direction are now one value that changes in one write. They used to be separate, so a filter tap that also moved the date rebuilt the list twice — the first rebuild paired the new filter with the date being left, which that filter cannot order by, and the list briefly showed an order that never existed before the second rebuild replaced it. The listing is also derived in one pass instead of two chained ones, for the same reason
- Local library: the sort chip names its date in two characters (导入 / 在看 / 看完 / 标记 / 好本), the same width as 标题 and 篇数, with a calendar icon badged by the event. The sort menu's own rows stay two characters too — 标题 / 篇数 / 日期 — so that list reads as one set; only the date's second level and the chip's long press spell a date out in full
- Local library: the chosen entry in a filter or sort menu is a tinted row rather than a trailing tick. The tint fills the row, so the label and icon keep the same left edge as every other row — an inset band shifted the chosen row's content sideways and made it look misaligned against its neighbours
- Local library: the sort menu's date entry opens a second level listing the available dates, so the menu stays the size it always was instead of growing to five flat rows
- Local library: the sort direction has its own button beside the sort chip. Flipping it used to mean opening the menu and re-picking the active row — two taps and a popup for the half of the ordering that changes most often
- Local library: each sort key resumes the direction it was last left in, so arriving at a date sort from another key no longer inherits a direction that reads backwards — and the one tap that fixed it used to overwrite the direction of the list you came from. The title and chapter-count keys keep sharing one direction as before
- Local library: changing the sort now says what it left the list ordered by ("排序：日期 · 在看 · 降序"), where it used to say nothing at all. The filter notice says only what the filter did, since the sort is no longer a consequence of it
- Local library: the filter row's "recent" button is gone. It selected the same works the date sort already orders by, and the slot now carries the "not on a shelf" filter
- Local library: the filter buttons can be turned off again by tapping the active one, which is what returns the list to showing everything
- Local library: deleting a selection now reports how many works went and names the ones that failed
- Local library: the date separators now follow the date sort instead of the "recent" view, so sorting by date shows "Today" / "3 days ago" headings directly. Days older than a week are grouped by month, so a library spanning years does not turn into one heading per day
- Local library: taking works off the shelf is now part of the shelf picker — unchecking every shelf and confirming does it — instead of a separate button, and the picker's own icon is the library mark rather than the tag that the chapter menus use
- Local library: the "not on a shelf" filter uses the crossed-out bookmark rather than an empty one, which read as "on a shelf" to anyone who never saw the two side by side
- Local library: marking a selection read or unread now asks first and says how many works it covers, because one tap moves every chapter of every picked work
- Local library: picking a filter says which one is active in a short notice, since the controls are icons only
- Local library: covers of works already on a shelf are no longer dimmed. Everything here is browsed to be read, so graying most of the grid only made it harder to read; the shelf badge still marks them
- Shelf picker: the shelf's own picker now offers the default shelf too, so a work that is on the shelf but filed nowhere shows as such instead of looking like nothing is selected
- Bottom action rows: the destructive action is filled, set apart by a rule and sized to its icon, so it cannot be hit while aiming at its neighbour
- Bottom action rows: the read-status slot always opens its menu, whatever the selection. A selection with only one direction left used to run on the first tap while a mixed one asked, so the same button behaved two ways depending on what was picked
- Notices: the filter notice is a short capsule now, sized to its text and gone in about a second and a half, instead of a bar stretched across the screen
- Notices: a new filter notice replaces the one still on screen and restarts its timer, instead of queueing behind it — tapping through the filter controls reads as one message changing rather than as a backlog played out one after another
- Library: the selection's delete button is named "Delete downloaded chapters" and only appears when the picked works actually hold downloads. A red trash can sitting beside the shelf actions read as "take these off the shelf", which is the one thing it does not do
- Library: "Remove from shelf" is a plain button in the selection row again. The shelf picker goes back to filing works only, so picking just the default shelf files them there instead of doubling as a second way off the shelf
- Shelf picker: a pick that names no shelf leaves the confirm button disabled instead of quietly filing the works nowhere. Works come off the shelf through the library's own button, which says what it keeps
- Shelf picker: the local library's picker no longer doubles as "take these off the shelf" either, so both pickers file and only file
- Delete confirmations: the dialogs that erase files now open with a warning icon beside the title, and their titles wrap on phrase boundaries, so a Chinese sentence breaks between phrases instead of leaving a stray character on the last line or splitting one in half
- Delete confirmations: the local-files dialog opens with a short title that stays on one line and names what is erased — "Delete collection files?" or "Delete chapter files?" — while the count or the work's name sits in the body
- Library: the selection row now runs download, remove-from-shelf, then the overflow menu holding migrate and delete, so the most used action is not the one hidden behind "more"
- Local library: the listing is now served complete rather than a page at a time, so a reorder or a filter change no longer rebuilds the pager and walks the pages again. The import date is no longer fixed to the direction the title list was left in, and a shelf change no longer re-dates a local work: putting a work on the shelf or taking it off leaves its import date alone, so it stops jumping into today's section the moment it is shelved
- Local library: importing chapters into an existing work now re-dates it to that import, so under 导入日期 it rises to the top with the rest of today's arrivals instead of staying at the position it entered the library at. A work that gained chapters is as new as one that just arrived, and it is the same date the whole screen already reads — the date sort, the date headers, the local search order and the shelf's 收藏日期 — so there is still one answer for it rather than a second date used only by the listing. The timestamp is taken when the import starts, because the updates view shows a chapter only while its fetch time is newer than the work's date: stamping the finish would hide the very chapters just added. An import that brought nothing (every candidate already present) leaves the date alone, and shelving still does not touch it

### Fixed
- Local library: changing the sort is instant again after chapters have been imported into an existing work. The source's "listing invalidated" flag was raised by every import, and the read that followed re-confirmed the cache against the base directory and returned it — but left the flag raised. Every later read then skipped the cheap age-only path and paid a full directory walk to reach the same answer, so each sort change (which re-derives the listing) took seconds to redraw. The flag is now cleared the moment the cache is re-confirmed, which is safe because an added, removed or renamed manga folder necessarily changes the base directory's own timestamp — that case still rebuilds, and the rebuild clears the flag itself. An import into an existing work only touches a subdirectory, which is why the flag used to stick: importing a new collection changed the base directory and cleared it by accident
- Local library: an import now shows up the moment it finishes, and a deletion disappears the moment it happens. Both left the screen stale until the reader tapped a filter or pulled to refresh, because the only signal either produced was the source's "listing invalidated" flag — and a flag has no observer. The import runs in a WorkManager worker that cannot rebuild a list itself, and the delete path relied on the pager's own refresh, which is a no-op for a listing served whole (`PagingData.from` carries no ui receiver, so `refresh()` does nothing). The flag is now a revision the screen collects, so one real change is one rebuild
- Local library: a folder picked for import is now the collection, named after itself, so several folders picked together become several collections instead of being merged into one. The rule used to require the picked folder to contain further container folders (a 根目录/作者/本子 layout), which left the most ordinary case out: a folder holding the works directly has no containers, so it fell through to a manually typed name, and several such folders went into one collection. A batch that includes a file still keeps the manual target, since a file is one chapter of a collection the reader names
- Local library: the import no longer refuses a folder whose layout differs from the ones already picked. That filter existed because a batch was imported through one target, which a 根目录/作者/本子 folder and a folder holding works directly could not share — a folder now names its own collection, so the two no longer conflict
- Local library: an import no longer makes the list rebuild twice. The listing served whole recorded what it had served only when it was invalidated, which recorded the listing as it stood *before* the change: the rebuild that followed then read as another change, so returning to the tab rebuilt the whole list again for the one event — visible as the list stuttering and settling into its new order late
- Random: a small pool no longer rotates through the same handful of works in a fixed order. The anti-repeat window kept `poolSize - 1` of them cooling and only stepped in once the pool ran completely dry, so it grew until exactly one work was still drawable — and a single candidate means the pick is not random at all, because the index is drawn against a list of one. With a few marks or good doujins, every hop after the first pass came out of that one survivor: the same work back every other hop. The window now holds back only the newest pick from the pool and starts a fresh round, so every hop is drawn from at least two works; a pool of two, where a hop has to be followed by the one other work, is unchanged. Larger libraries never reached this — the window holds 50 entries, so a pool bigger than that never runs dry
- Local library: the filters, the sort direction and the date choices are three controls again. The screen's control state became one value, but the decisions kept reading the per-field copies it replaced — copies that after that change were never written again, so they stayed at whatever the screen opened with. Three symptoms, one cause: picking a reading filter reset the mark filter to its startup value (so 未加入书架 could not be combined with 在看 or 看完), the sort direction button compared against a stale key (so it flipped the wrong one and the arrow appeared dead), and choosing a date was rejected by a guard that checked the stale filter pair (so the date menu did nothing). All decisions now read the one value
- Local library: a work imported through the import screen now gets a real import date. Its row was created with `date_added = 0`, which is 1970 — so it sorted as the oldest entry in the library and its date header read "unknown", while the same work discovered by browsing the folder got a real date. New imports are dated on creation, and the works already in the library are repaired once by a migration using their chapters' earliest fetch time. **This reorders the import-date sort once**, for libraries that imported rather than browsed their local works
- Local library: covers no longer flash white when a chapter is opened. The history list, the marks list and the read-review list folded the chapter's `last_modified_at` into their cover cache key, and a trigger rewrites that column on any chapter update — opening the reader, reordering, marking a good doujin — so every cover they showed was re-decoded at once. The detail screen already excluded it; all five now share one definition of the key
- Local library: marking a selection read or unread now updates the list immediately. The reading filter matches against a progress snapshot that was only reread when the screen was shown again, so a work marked unread under 看完 stayed in the list — and one marked read under 剩余 stayed out — until the reader left the screen and came back. Clearing reading history had the same lag
- Fixed the crash when importing local books, and the repeated "importing" banner that followed it. A work order above 10 KB — a folder import of a few dozen books with long paths, or a move of a thousand chapters — was passed through WorkManager, which rejects input data that large, so the app died the moment the import started and retried at the same spot on every relaunch. The job now writes its work order to a file and hands WorkManager only the file name, so import and move sizes are no longer capped
- Reader: a download client's leftover `.thumb` thumbnail is no longer shown as the last page of a local chapter. It is a JPEG with no image extension, so the header sniff accepted it; a name that carries an extension now has to match the image whitelist, and archive entries under a dot-prefixed folder are skipped
- Fixed the page count and the generated cover disagreeing with the reader for the same chapters: they now apply the same page rule, so a work whose last page was a thumbnail no longer reports a page more than it can open
- Local import: a `.thumb` folder is no longer staged as a chapter, which also stops a folder of loose images from being mistaken for a container
- Fixed the shelf picker writing the default shelf as if it were a real category. Confirming with only "default" checked stored a row pointing at that shelf's id, and the default shelf is defined as the absence of a row — so a work filed nowhere came back reported as filed, and the picker stopped being able to tell the two apart
- Local library: switching the reading filter or the order now opens the list at its top and keeps it there, instead of showing the top for an instant and then landing around the end of the first page. A reload replaces the content underneath a list that is still showing the previous result set, and the list follows the card it had remembered to wherever that card sits in the replacement — fifty rows down, with no scrolling involved. A card's identity now carries the result set it came from, so a replacement's cards cannot be matched against the previous set's, while a page simply being appended still leaves the reader exactly where they were
- Local library: leaving the tab and coming back returns to where the reader left off instead of opening at the top. The list is now kept under what it shows - listing, filters and order - so coming back to the same one reuses its state and its saved position, and only a different one starts fresh
- Local library: the fast scroller no longer strands its thumb at the top after a filter change. The thumb deliberately holds its ground when the entry count grows, since that is how a landing page looks, and a filter change grows the count the same way; the thumb kept the position of the list that had just been replaced and could not be brought back by scrolling, because the track clamps it at the top. It re-anchors together with the list it belongs to now that the list itself is rebuilt per listing
- Fixed the local library's date order ignoring its direction when every row shares one date: rows created before import dates were recorded all carry 0, and the name tiebreaker stayed ascending in both directions, so flipping the arrow reordered nothing. The undated group now reads "Unknown date" instead of N/A
- Fixed the library selection row flashing the default button set for the length of its collapse after the selection was cleared; the shrinking row now keeps the buttons it had
- My lists: the "read entries" list no longer re-dates a finished work every time you open it. Its date came from a column that only means "first finished", but a chapter that had been marked read without recording one fell back to the last-read time in history, which the reader refreshes on every open — so a stray tap on the last page moved the entry to the top with a fresh date. Every path that marks a chapter read now records that date, a backup carries it, moving or de-duplicating local chapters keeps it, and a migration fills it in for entries that never got one; the list reads the column alone, so the date and the order hold still. A restored backup also no longer clears a date the device already had
- Fixed "clear reading records" on a source's listing leaving the finish date behind. It reset the read flag and the page progress but not the date, so the same action cleared the date from a work's own menu and kept it from the source listing — the work dropped out of the read-entries list either way, but the leftover date stayed in the database. Both paths now clear it, and a migration clears any already left behind
- My lists: a selection in a work's read entries is now managed like the shelf's — select all, invert and cancel in the top bar, with mark-as-unread moved to the bottom row behind the same long-press guard the other destructive actions use. The screen's own time field was also renamed, since it holds the finish date rather than the last time the work was opened
- Fixed History crashing on launch for installs upgraded from earlier versions (since 2.2.5): the reading-progress columns were added to the historyView definition without a migration, so existing databases kept the old view and the history query failed with a missing column; a migration now recreates the view
- The library's random button now shares the same "recently shown" memory every other random entry point already had, so pressing it twice in a row no longer offers the same work again on a small shelf. It was the one random pick that drew with no memory at all, which is why it felt repetitive while the dice on a work's page did not. The shared memory also no longer wipes itself when a shelf is smaller than the window: it keeps the newest pick aside, so a shelf of a dozen works cannot collapse into a fixed rotation
- Reader: swiping for a random work no longer keeps landing on the same one. The memory behind it cooled a single chapter rather than the work, so a work you had just left came straight back wearing one of its other unread chapters, and the window held only ten entries against a library of thousands of chapters — measured on a library of 405 works, a third of the swipes repeated a work already seen. It now cools the work, holds fifty of them, and never jumps to the one you are reading; on that same library the first 35 swipes are now all different works

## [v2.2.5] - 2026-09-14
### Added
- Local library: the toolbar menu now offers "Import/export title translations", reaching the same screen as the entry in Data and storage

### Fixed
- Fixed the local library translation export dropping works that were never opened. Those folders have no database rows, and the export used to skip them entirely, so a library of hundreds could export only a fraction. The export now lists every chapter file the scan confirms
- Fixed the export reading a narrower set than the count it reported, so it could promise more chapters than the file contained
- Fixed importing a template for an unopened work: its chapters are now registered from disk first, so the filled-in translations are stored instead of being discarded as unmatched

## [v2.2.4] - 2026-09-13
### Added
- Reader: previous and next chapter buttons are back, above the seek bar and draggable left and right
- Library: an "Edit categories" entry in the shelf menu, reaching the same screen as the library settings
- Local import: a source that contributes nothing now says why — unreadable, no content, already in the library, or a different layout

### Improved
- Local import: importing a folder inside the local library is refused instead of copying the library onto itself
- Local import: a folder the provider refuses to list is reported as unreadable rather than as empty
- Local import: sources that cannot join the current batch are listed by name instead of being dropped silently
- Reader seek bar: a drag moves relative to the current page, so a stray press on a long chapter no longer skips dozens of pages
- Reader seek bar: lifting the finger off the bar slows the scrub for page-by-page adjustment, with a halo showing it is active
- Reader seek bar: tapping the bar still jumps to that position
- Random manga now stays inside the shelves of the work it was started from, instead of drawing from the whole local source
- Delete confirmation: spacing between the warning, the list and the notes, so the three no longer run together
- Delete confirmation: reassurances are no longer coloured as warnings

### Fixed
- Fixed the reader seek bar thumb shaking while dragging a long chapter: the page label changed width across a digit boundary, which shifted the bar under the finger
- Fixed a seek drag writing reading progress for every page it passed through, instead of only where it ended
- Fixed the menu no longer hiding and page transitions stopping after using the seek bar once
- Fixed a dragged seek thumb fighting the asynchronously reported page
- Fixed fine seeking flickering on and off during an ordinary drag
- Fixed the chapter jump pad covering the ASMR playback bar, which made the audio bar look like it had vanished
- Fixed the chapter jump pad not moving when dragged
- Fixed long work titles overflowing the delete confirmation title
- Fixed the delete confirmation repeating the work title when only one work is deleted

### Other
- Reader: removed the dead bottom bar, the unreachable horizontal chapter navigator and six unused app bar parameters
- Deduplicated the two identical confirmation dialogs into one shared component
- Repaired pre-existing spotless violations in the fast scroller, audio player, local browse and local source

## [v2.2.3] - 2026-09-08
### Added
- ASMR player: repeat now cycles through off, repeat track and repeat queue, each with its own icon

### Improved
- Manga details: the delete entry and its confirmation now say collection instead of chapters, matching what is actually deleted

## [v2.2.2] - 2026-09-04
### Added
- Local library: sort (title, chapter count, date) now sits on the filter bar
- Manga details: chapter covers can be rearranged by dragging in the grid, the same way as in the list
- ASMR history now shows where a track was left, with a progress bar

### Improved
- Manga details read-status menu uses one row per scope (this chapter, before, after) with read and unread side by side; a direction with nothing left to change is hidden instead of greyed out
- Chapter cover grid is now the default layout
- Local import: choosing an existing collection no longer clears the files already picked
- Local library: mark and good-doujin filters no longer empty the grid after a sort change, and the count next to the source name matches what is on screen
- Random dice: a sideways swipe is less likely to be read as the upward action
- ASMR: pull to refresh actually draws a new random list; playback resumes where you left off, including after switching audio quality

### Fixed
- Fixed importing into an existing collection wiping the selected files, and the picker crashing the app when it was sent to the background
- Fixed the ASMR browse page crashing when the app was sent to the background
- Fixed a ComicInfo.xml that could not be read taking down the whole scan of that manga
- Fixed a deleted local manga leaving a spinning details screen
- Fixed ASMR history being lost when switching between fluent and high quality, and finished tracks resuming at the last second

## [v2.2.1] - 2026-09-02
### Added
- Local source: a "Chapter count" option in the order-by filter, so a shelf can be sorted by how many chapters a manga has
- ASMR: tags on a work card are tappable and open that tag's works

### Improved
- Random manga now walks the whole filtered result instead of only the pages already loaded, so it stops offering the same first entries
- ASMR: each tab remembers its own sort, and a tab is named after the sort it is using
- ASMR: pull to refresh now reaches the backend, so a random listing can actually be redrawn
- Update prompt is now a compact dialog that shows the changelog inline
- Shorter labels in the manga details and local browse menus, with the refresh entry moved up

### Fixed
- Fixed local manga whose filename starts with dots being treated as hidden files and never shown, which dropped works whose title begins with an ellipsis
- Fixed random manga opening a leftover entry whose files were already deleted, landing on a blank details screen
- Fixed work cards without tags rendering taller than the rest because their tag strip was dropped
- Fixed ASMR favorites being silently re-shuffled by a background reload

### Other
- Chapter-recognition rules shared by scanning, page counts, covers and deletion now live in one place, so the four callers cannot disagree about what counts as a chapter

## [v2.2.0] - 2026-09-01
### Added
- Bottom-left locate button now supports gestures: swipe up for a random good doujin, swipe right for a random manga; it stays visible as a dice fallback when there is nothing to locate
- App bar titles are now clickable to open the manga details screen, with a small arrow hint
- ASMR floating subtitles and Bluetooth/headset media button support
- Marks list, good doujin list, and completed local chapters review now support search, multi-select, and export
- History entries for local chapters now show the specific chapter cover and title instead of only the manga
- Delete local files: erase a whole local manga from the manga details menu, or delete selected chapters from the chapter selection bar and the marks list; every deletion asks for confirmation, lists what will go, and cleans up covers, marks, history and database rows along with the files
- Marks list: non-local entries are greyed out and cannot be selected for deletion, and long-pressing a group header selects every local chapter under it
- Marks list export now covers only the selected entries when something is selected

### Improved
- ASMR pages load faster and the player UI is more convenient
- Reader entry/exit transitions no longer flash, and back navigation is more intuitive
- Search experience improved
- Local manga filters and chapter title translation import/export improved

### Fixed
- Fixed marked chapters that no longer exist opening the wrong manga
- Fixed manga detail title disappearing while scrolling
- Fixed migration search failing to match CJK titles

## [v0.20.4] - 2026-08-05
### Fixed
- Fixed some dates being wrongly shown as "Today" or otherwise closer in time ([@MajorTanya](https://github.com/MajorTanya)) ([#3696](https://github.com/mihonapp/mihon/pull/3696))

## [v0.20.3] - 2026-08-04
### Added
- Add Category filtering for the Updates tab ([@MajorTanya](https://github.com/MajorTanya)) ([#3589](https://github.com/mihonapp/mihon/pull/3589))
- Add Category filtering for the Upcoming calendar ([@MajorTanya](https://github.com/MajorTanya)) ([#3607](https://github.com/mihonapp/mihon/pull/3607))

### Changed
- Update default user agent to Chrome 149 ([@AntsyLich](https://github.com/AntsyLich)) ([#3678](https://github.com/mihonapp/mihon/pull/3678))

### Improved
- Spoof `Sec-CH-UA` client hints in WebView to match the user agent ([@AntsyLich](https://github.com/AntsyLich)) ([#3678](https://github.com/mihonapp/mihon/pull/3678))

### Fixed
- Fixed extension installation with shizuku installer ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#3676](https://github.com/mihonapp/mihon/pull/3676))
- Fixed `X-Requested-With` spoofing leaking to unrelated callers ([@AntsyLich](https://github.com/AntsyLich)) ([#3678](https://github.com/mihonapp/mihon/pull/3678))
- Fixed reader loading indefinitely in some scenarios ([@AntsyLich](https://github.com/AntsyLich)) ([#3686](https://github.com/mihonapp/mihon/pull/3686))
- Fix MyAnimeList error for list entries with partial start/finish reading dates by setting those dates to either Jan 1st or 1st of the month ([@MajorTanya](https://github.com/MajorTanya)) ([#3573](https://github.com/mihonapp/mihon/pull/3573))

## [v0.20.2] - 2026-08-01
### Added
- Support resumable image downloads if supported by source ([@xMohnad](https://github.com/xMohnad)) ([#3167](https://github.com/mihonapp/mihon/pull/3167))
  - Fix HTTP Error 416 not being handled properly ([@AntsyLich](https://github.com/AntsyLich)) ([#3563](https://github.com/mihonapp/mihon/pull/3563))
  - Fix incorrect progress when resuming downloads ([@xMohnad](https://github.com/xMohnad)) ([#3616](https://github.com/mihonapp/mihon/pull/3616))
- Add Tokyo Night Theme ([@xMohnad](https://github.com/xMohnad)) ([#3502](https://github.com/mihonapp/mihon/pull/3502))

### Changed
- Detect Shizuku with permission check ([@Small-Ku](https://github.com/Small-Ku)) ([#3565](https://github.com/mihonapp/mihon/pull/3565))
- Check for app and extension update on every cold start ([@AntsyLich](https://github.com/AntsyLich)) ([#3658](https://github.com/mihonapp/mihon/pull/3658))

### Improved
- Library search ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#3554](https://github.com/mihonapp/mihon/pull/3554))
  - Support logical operators (`&&`, `||`, `-`), implicit `AND` separators, and nested expressions with `()`
  - Add comparison operators (`>`, `>=`, `<`, `<=`, `=`) for `id`, `added`, `fetchinterval` / `fi`, `nextupdate` / `nu`, `unread`, `read`, and `total` (Uses `yyyy-MM-dd` dates for `added` and `nextupdate`)
  - Support field-specific prefixes (`title`, `author`, `artist`, `description` / `desc`, `genre` / `tag`, `source` / `src`, `source_id` / `src_id`, `notes` / `note`, `language` / `lang`) and empty field matching (`""`, `''`)
- Always use Private installer to update privately installed extensions ([@MajorTanya](https://github.com/MajorTanya)) ([#3614](https://github.com/mihonapp/mihon/pull/3614))
- App update prompt flow experience ([@AntsyLich](https://github.com/AntsyLich)) ([#3669](https://github.com/mihonapp/mihon/pull/3669))

### Fixed
- Fixed app bars remaining visible after changing pages by tapping in the paged reader after using the chapter navigator slider ([@AntsyLich](https://github.com/AntsyLich)) ([#3567](https://github.com/mihonapp/mihon/pull/3567))
- Fixed MangaBaka User Agent string ([@MajorTanya](https://github.com/MajorTanya)) ([#3578](https://github.com/mihonapp/mihon/pull/3578))
- Fixed extension installation with shizuku installer ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#3630](https://github.com/mihonapp/mihon/pull/3630))
- Fixed backup restore dropping library entries when the backup contains duplicate chapters ([@na-ji](https://github.com/na-ji)) ([#3667](https://github.com/mihonapp/mihon/pull/3667))

## [v0.20.1] - 2026-07-09
### Added
- [Hikka](https://hikka.io/) tracker support ([@Lorg0n](https://github.com/Lorg0n)) ([#1386](https://github.com/mihonapp/mihon/pull/1386))
  - Fix Hikka not defaulting to "Plan to Read" for unread titles ([@MajorTanya](https://github.com/MajorTanya)) ([#3534](https://github.com/mihonapp/mihon/pull/3534))
  - Fix Hikka search throwing error due to unclosed response ([@MajorTanya](https://github.com/MajorTanya)) ([#3548](https://github.com/mihonapp/mihon/pull/3548))
- Add support for [MangaBaka](https://mangabaka.org) tracker ([@MajorTanya](https://github.com/MajorTanya)) ([#3047](https://github.com/mihonapp/mihon/pull/3047))
- Display authors and description in Shikimori search results ([@MajorTanya](https://github.com/MajorTanya)) ([#3499](https://github.com/mihonapp/mihon/pull/3499))
- Invalidate download cache after backup restore ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3096](https://github.com/mihonapp/mihon/pull/3096))
- Add setting to control vertical chapter navigator height ([@AntsyLich](https://github.com/AntsyLich)) ([#3528](https://github.com/mihonapp/mihon/pull/3528))
- Add option to set which readers use vertical chapter navigator ([@AntsyLich](https://github.com/AntsyLich)) ([#3528](https://github.com/mihonapp/mihon/pull/3528))

### Changed
- Don't use GMS to detect if GMS is available ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3525](https://github.com/mihonapp/mihon/pull/3525))

### Improved
- Show usernames in Tracking settings ([@MajorTanya](https://github.com/MajorTanya)) ([#3533](https://github.com/mihonapp/mihon/pull/3533))

### Fixed
- Fix Shikimori tracking not working ([@MajorTanya](https://github.com/MajorTanya)) ([#3497](https://github.com/mihonapp/mihon/pull/3497))
- Fix crash trying to select text in notes screen ([@AntsyLich](https://github.com/AntsyLich)) ([#3516](https://github.com/mihonapp/mihon/pull/3516))
- Fix crash when putting app in background ([@AntsyLich](https://github.com/AntsyLich)) ([#3523](https://github.com/mihonapp/mihon/pull/3523))
- Fix support for non-system SAF providers ([@AntsyLich](https://github.com/AntsyLich)) ([#3530](https://github.com/mihonapp/mihon/pull/3530))
- Fix chapter's `memo` field not being updated for existing chapters ([@cuong-tran](https://github.com/cuong-tran)) ([#3538](https://github.com/mihonapp/mihon/pull/3538))
- Fix app not reading `tachiyomix.extensionLib` extension metadata ([@AntsyLich](https://github.com/AntsyLich)) ([#3545](https://github.com/mihonapp/mihon/pull/3545), [#3559](https://github.com/mihonapp/mihon/pull/3559))
- Fix reader navigator slider steps not updating after changing chapter ([@AntsyLich](https://github.com/AntsyLich)) ([#3549](https://github.com/mihonapp/mihon/pull/3549))

## [v0.20.0] - 2026-06-27
### Added
- Add support for `tachiyomix` 1.6 extensions ([@AntsyLich](https://github.com/AntsyLich))
- Add support for `tachiyomix` extension index format ([@AntsyLich](https://github.com/AntsyLich)) ([#3349](https://github.com/mihonapp/mihon/pull/3349))
- Add vertical chapter navigator for long strip mode ([@AntsyLich](https://github.com/AntsyLich)) ([#3377](https://github.com/mihonapp/mihon/pull/3377))
- Add option to open app settings from system settings ([@JFronny](https://github.com/JFronny)) ([#3180](https://github.com/mihonapp/mihon/pull/3180))

### Changed
- Change the term "extension repo" to "extension store" ([@AntsyLich](https://github.com/AntsyLich)) ([#3349](https://github.com/mihonapp/mihon/pull/3349))
- Change the term "Obsolete" to "Orphaned" for extensions ([@AntsyLich](https://github.com/AntsyLich)) ([#3383](https://github.com/mihonapp/mihon/pull/3383))
- Remove text limit of manga notes ([@AntsyLich](https://github.com/AntsyLich)) ([#3410](https://github.com/mihonapp/mihon/pull/3410))
- Tweak Catppuccin color scheme for clarity ([@xenitane](https://github.com/xenitane)) ([#3436](https://github.com/mihonapp/mihon/pull/3436))
- Update app shortcuts to use app icon color scheme ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2835](https://github.com/mihonapp/mihon/pull/2835))

### Improved
- Batch database operations during backup restore for improved performance ([@Lolle2000la](https://github.com/Lolle2000la)) ([#3267](https://github.com/mihonapp/mihon/pull/3267))

### Fixed
- Add missing `outlineVariant` color to Nord theme ([@CompileConnected](https://github.com/CompileConnected)) ([#3184](https://github.com/mihonapp/mihon/pull/3184))
- Continue reading button missing when unread filter is off ([@AntsyLich](https://github.com/AntsyLich)) ([#3382](https://github.com/mihonapp/mihon/pull/3382))
- Fix random `FileNotFoundException` when reading chapters ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3154](https://github.com/mihonapp/mihon/pull/3154))

## [v0.19.9] - 2026-04-11
### Fixed
- Regression with installing/updating extension ([@AntsyLich](https://github.com/AntsyLich))

## [v0.19.8] - 2026-04-11
### Added
- Add dedicated "Support Us" screen ([@AntsyLich](https://github.com/AntsyLich)) ([#3200](https://github.com/mihonapp/mihon/pull/3200))
- Add a one time popup asking for donation from long time users ([@AntsyLich](https://github.com/AntsyLich)) ([#3203](https://github.com/mihonapp/mihon/pull/3203))

### Changed
- Don't prompt users to enable Google Play services if disabled or unavailable ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3152](https://github.com/mihonapp/mihon/pull/3152))
- Make "Support Us" more prominent in More screen ([@AntsyLich](https://github.com/AntsyLich)) ([#3196](https://github.com/mihonapp/mihon/pull/3196))

### Improved
- Show informative error when trying to add unapproved titles to list on MAL ([@MajorTanya](https://github.com/MajorTanya)) ([#3155](https://github.com/mihonapp/mihon/pull/3155))
- Show AniList publishing type based on country of origin ([@zweimach](https://github.com/zweimach)) ([#3100](https://github.com/mihonapp/mihon/pull/3100))

### Fixed
- Fix app trying to split long strip when not needed ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3121](https://github.com/mihonapp/mihon/pull/3121))

### Removed
- Remove the empty "Updated to X.Y.Z" popup after app update ([@AntsyLich](https://github.com/AntsyLich)) ([#3203](https://github.com/mihonapp/mihon/pull/3203))

## [v0.19.7] - 2026-03-23
Same as v0.19.6

## [v0.19.6] - 2026-03-23
### Fixed
- Fix app crashing when trying to add extension repo with existing signature ([@AntsyLich](https://github.com/AntsyLich)) ([`cb0e329`](https://github.com/mihonapp/mihon/commit/cb0e329))
- Potentially fix 'database is locked' crash ([@AntsyLich](https://github.com/AntsyLich)) ([`f8e82b9`](https://github.com/mihonapp/mihon/commit/f8e82b9))
- Fix occasional crash when mass installing/uninstalling extension using `PackageManager` ([@AntsyLich](https://github.com/AntsyLich)) ([`42daa3f`](https://github.com/mihonapp/mihon/commit/42daa3f))
- Fix app crash on startup on some Android TV ([@AntsyLich](https://github.com/AntsyLich)) ([`b40f1d3`](https://github.com/mihonapp/mihon/commit/b40f1d3))

## [v0.19.5] - 2026-03-20
### Changed
- Retry in reader now redownloads image ([@AntsyLich](https://github.com/AntsyLich)) ([#3089](https://github.com/mihonapp/mihon/pull/3089))

### Fixed
- Fix performance regression introduced in v0.19.4 ([@AntsyLich](https://github.com/AntsyLich)) ([#3082](https://github.com/mihonapp/mihon/pull/3082))
- Fix duplicate key crash in duplicate detection ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3040](https://github.com/mihonapp/mihon/pull/3040))
- Fix MangaUpdates HTTP 4XX errors ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3021](https://github.com/mihonapp/mihon/pull/3021))
- Fix WebView JavaScript dialogs popup after screen is closed ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3041](https://github.com/mihonapp/mihon/pull/3041))
- Fix extension actions disappearing after installing and uninstalling in same session ([@leodyversemilla07](https://github.com/leodyversemilla07)) ([#3049](https://github.com/mihonapp/mihon/pull/3049))

## [v0.19.4] - 2026-02-25
### Added
- Automatically remove downloads on Suwayomi after reading, configurable via extension settings ([@cpiber](https://github.com/cpiber)) ([#2673](https://github.com/mihonapp/mihon/pull/2673))
- Display author & artist name in MAL search results ([@MajorTanya](https://github.com/MajorTanya)) ([#2833](https://github.com/mihonapp/mihon/pull/2833))
- Add filter options to Updates tab ([@MajorTanya](https://github.com/MajorTanya)) ([#2851](https://github.com/mihonapp/mihon/pull/2851))
- Add bookmarked chapters to chapter download options ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#2891](https://github.com/mihonapp/mihon/pull/2891))
- Add `src:` prefix to search the library by source ID ([@MajorTanya](https://github.com/MajorTanya)) ([#2927](https://github.com/mihonapp/mihon/pull/2927))
  - Add `src:local` as a way to search for Local Source entries ([@MajorTanya](https://github.com/MajorTanya)) ([#2928](https://github.com/mihonapp/mihon/pull/2928))

### Improved
- Minimize memory usage by reducing in-memory cover cache size ([@Lolle2000la](https://github.com/Lolle2000la)) ([#2266](https://github.com/mihonapp/mihon/pull/2266))
- Optimize MAL search queries ([@MajorTanya](https://github.com/MajorTanya)) ([#2832](https://github.com/mihonapp/mihon/pull/2832))
- Reword download reindexing message to avoid confusion ([@MajorTanya](https://github.com/MajorTanya)) ([#2874](https://github.com/mihonapp/mihon/pull/2874))
- Optimize tracked library filter ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#2977](https://github.com/mihonapp/mihon/pull/2977))
- Utilize tracker for library duplicate detection ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#2978](https://github.com/mihonapp/mihon/pull/2978))

### Changed
- Update tracker icons ([@AntsyLich](https://github.com/AntsyLich)) ([#2773](https://github.com/mihonapp/mihon/pull/2773))
- Add a small increment to chapter number before comparison to fix progress sync issues for Suwayomi ([@cpiber](https://github.com/cpiber)) ([#2657](https://github.com/mihonapp/mihon/pull/2675))
- Add all pages of adjacent chapters in the UI instead of only the first or last three ([@AntsyLich](https://github.com/AntsyLich)) ([#2995](https://github.com/mihonapp/mihon/pull/2995))
- Going back now first clears search query on browse extension tab ([@cuong-tran](https://github.com/cuong-tran)) ([#2906](https://github.com/mihonapp/mihon/pull/2906))
- Automatic library updates now run even when connected to a VPN ([@AntsyLich](https://github.com/AntsyLich)) ([#2773](https://github.com/mihonapp/mihon/pull/2773))

### Fixed
- Fix reader tap zones triggering after scrolling is stopped by tapping ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2680](https://github.com/mihonapp/mihon/pull/2680))
- Fix shizuku installer not updating installed extensions ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2697](https://github.com/mihonapp/mihon/pull/2697))
- Fix mass migration not using the same search queries as individual migration ([@AntsyLich](https://github.com/AntsyLich)) ([#2736](https://github.com/mihonapp/mihon/pull/2736))
- Fix reader not saving read duration when changing chapter ([@AntsyLich](https://github.com/AntsyLich), [@KotlinHero](https://github.com/KotlinHero)) ([#2784](https://github.com/mihonapp/mihon/pull/2784))
- Fix pre-1970 upload date display in chapter list ([@MajorTanya](https://github.com/MajorTanya)) ([#2779](https://github.com/mihonapp/mihon/pull/2779))
- Fix crash when trying to install/update extensions while shizuku is not running ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2837](https://github.com/mihonapp/mihon/pull/2837))
- Fix Add Repo input not taking up the full dialog width ([@cuong-tran](https://github.com/cuong-tran)) ([#2816](https://github.com/mihonapp/mihon/pull/2816))
- Fix migration's selected sources order not preserved ([@AntsyLich](https://github.com/AntsyLich)) ([#2993](https://github.com/mihonapp/mihon/pull/2993))
- Fix migration dialog not showing for consecutive prompts from the same screen ([@AntsyLich](https://github.com/AntsyLich)) ([#2994](https://github.com/mihonapp/mihon/pull/2994))
- Fix extension install/update stuck at pending ([@AntsyLich](https://github.com/AntsyLich)) ([#3000](https://github.com/mihonapp/mihon/pull/3000))
- Fix crash when downloading multiple chapters with Arabic locale ([@MajorTanya](https://github.com/MajorTanya)) ([#2676](https://github.com/mihonapp/mihon/pull/2676))

### Other
- Enable logcat logging on stable and debug builds without enabling verbose logging ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2836](https://github.com/mihonapp/mihon/pull/2836))

## [v0.19.3] - 2025-11-07
### Improved
- Improved various aspects of the WebView multi window support ([@TheUnlocked](https://github.com/TheUnlocked)) ([#2662](https://github.com/mihonapp/mihon/pull/2662))

### Removed
- Revert "Fix reader tap zones triggering after scrolling was stopped by the user" due to introduction of regression ([@AntsyLich](https://github.com/AntsyLich)) ([#2670](https://github.com/mihonapp/mihon/pull/2670))

### Fixed
- Fix WebView crash introduced in 0.19.2 ([@bapeey](https://github.com/bapeey)) ([#2649](https://github.com/mihonapp/mihon/pull/2649))
- Fix extra padding appearing in reader after user interactions ([@AntsyLich](https://github.com/AntsyLich)) ([#2669](https://github.com/mihonapp/mihon/pull/2669))
- Fix long strip reader not scrolling on consecutive taps ([@AntsyLich](https://github.com/AntsyLich)) ([#2670](https://github.com/mihonapp/mihon/pull/2670))

## [v0.19.2] - 2025-11-02
### Added
- Advanced setting to limit download filenames to ASCII characters. This is provided only as a workaround for OSes that do not properly handle standard Unicode filenames. This setting is generally not recommended and should only be used as a last resort ([@raxod502](https://github.com/radian-software)) ([#2305](https://github.com/mihonapp/mihon/pull/2305))
- Option to customize the number of concurrent source and page downloads ([@AntsyLich](https://github.com/AntsyLich)) ([#2637](https://github.com/mihonapp/mihon/pull/2637))

### Changed
- Increased default concurrent page downloads to 5 ([@AntsyLich](https://github.com/AntsyLich)) ([#2637](https://github.com/mihonapp/mihon/pull/2637))

### Improved
- Spoofing of `X-Requested-With` header to support newer WebView versions ([@Guzmazow](https://github.com/Guzmazow)) ([#2491](https://github.com/mihonapp/mihon/pull/2491))
- Download support for chapters with the same metadata. Now a hash based on chapter's url is appended to download filename to tell them apart, letting you download both. Existing downloaded chapters will continue to work normally ([@raxod502](https://github.com/radian-software)) ([#2305](https://github.com/mihonapp/mihon/pull/2305))
- Auto refresh extension list whenever a repository is added or removed ([@c2y5](https://github.com/c2y5)) ([#2483](https://github.com/mihonapp/mihon/pull/2483))
- Added proper multi window support in WebView instead of treating everything as a redirect ([@TheUnlocked](https://github.com/TheUnlocked)) ([#2584](https://github.com/mihonapp/mihon/pull/2584))

### Fixed
- Fix height of description not being calculated correctly if images are present ([@Secozzi](https://github.com/Secozzi)) ([#2382](https://github.com/mihonapp/mihon/pull/2382))
- Fix migration progress not updating after manual search ([@Secozzi](https://github.com/Secozzi)) ([#2484](https://github.com/mihonapp/mihon/pull/2484))
- Fix category migration flag being ignored due to incorrect check against chapter flag ([@Secozzi](https://github.com/Secozzi)) ([#2484](https://github.com/mihonapp/mihon/pull/2484))
- Fix disabling incognito mode from notification ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#2512](https://github.com/mihonapp/mihon/pull/2512))
- Fix mass migration advanced search query building ([@AntsyLich](https://github.com/AntsyLich)) ([#2629](https://github.com/mihonapp/mihon/pull/2629))
- Fix migration dialog migrating to wrong entry ([@AntsyLich](https://github.com/AntsyLich)) ([#2631](https://github.com/mihonapp/mihon/pull/2631))
- Fix migration "Attempt to invoke virtual method" crash ([@AntsyLich](https://github.com/AntsyLich)) ([#2632](https://github.com/mihonapp/mihon/pull/2632))
- Fix reader "Unable to edit key" error ([@AntsyLich](https://github.com/AntsyLich)) ([#2634](https://github.com/mihonapp/mihon/pull/2634))
- Fix extension download stuck in pending state in some cases ([@c2y5](https://github.com/c2y5)) ([#2483](https://github.com/mihonapp/mihon/pull/2483))
- Fix scrollbar not showing when animator duration scale animation is turned off ([@anirudhsnayak](https://github.com/anirudhsnayak)) ([#2398](https://github.com/mihonapp/mihon/pull/2398))
- Fix date picker not allowing the same start and finish date in negative time zones ([@AntsyLich](https://github.com/AntsyLich), [@kashish-aggarwal21](https://github.com/kashish-aggarwal21)) ([#2617](https://github.com/mihonapp/mihon/pull/2617))
- Fix reader tap zones triggering after scrolling was stopped by the user ([@Naputt1](https://github.com/Naputt1), [@AntsyLich](https://github.com/AntsyLich)) ([#2518](https://github.com/mihonapp/mihon/pull/2518))
- Fix reader page indicator being partially visible on some devices ([@AntsyLich](https://github.com/AntsyLich)) ([#1908](https://github.com/mihonapp/mihon/pull/1908))
- Fix inconsistent system bar and reader app bar background ([@AntsyLich](https://github.com/AntsyLich)) ([#1908](https://github.com/mihonapp/mihon/pull/1908))
- Fix transparent system bar background in reader on Android 15+ ([@AntsyLich](https://github.com/AntsyLich)) ([#1908](https://github.com/mihonapp/mihon/pull/1908))

### Other
- Delegate Suwayomi tracker authentication to extension ([@cpiber](https://github.com/cpiber)) ([#2476](https://github.com/mihonapp/mihon/pull/2476))
- Fix Kitsu tracker to conform to tracker data structure properly ([@cpiber](https://github.com/cpiber)) ([#2609](https://github.com/mihonapp/mihon/pull/2609))
- Update Suwayomi tracker to use GraphQL API instead of REST API ([@cpiber](https://github.com/cpiber)) ([#2585](https://github.com/mihonapp/mihon/pull/2585))

## [v0.19.1] - 2025-08-07
### Changed
- LocalSource now reads ComicInfo.xml file for chapter (if available) to display chapter title, number and scanlator ([@raxod502](https://github.com/radian-software)) ([#2332](https://github.com/mihonapp/mihon/pull/2332))

### Removed
- Predictive back support ([@AntsyLich](https://github.com/AntsyLich)) ([#2362](https://github.com/mihonapp/mihon/pull/2362))

### Fixed
- Fix scrollbar sometimes not showing during scroll or not reaching the bottom with few items ([@anirudhsnayak](https://github.com/anirudhsnayak)) ([#2304](https://github.com/mihonapp/mihon/pull/2304))
- Fix local source EPUB files not loading ([@AntsyLich](https://github.com/AntsyLich)) ([#2369](https://github.com/mihonapp/mihon/pull/2369))
- Fix title text color in light mode on mass migration list ([@AntsyLich](https://github.com/AntsyLich)) ([#2370](https://github.com/mihonapp/mihon/pull/2370))
- Fix 'Default' category showing in library with no user-added categories ([@AntsyLich](https://github.com/AntsyLich)) ([#2371](https://github.com/mihonapp/mihon/pull/2371))
- Fix crash when opening filter sheet with an empty library ([@krysanify](https://github.com/krysanify/)) ([#2355](https://github.com/mihonapp/mihon/pull/2355))
- Fix mark as read/unread not working for selected library items ([@krysanify](https://github.com/krysanify/)) ([#2355](https://github.com/mihonapp/mihon/pull/2355))

## [v0.19.0] - 2025-08-04
### Added
- Add more Kaomoji for empty/error screens ([@ianfhunter](https://github.com/ianfhunter/)) ([#1909](https://github.com/mihonapp/mihon/pull/1909))
- Add user manga notes ([@imkunet](https://github.com/imkunet), [@AntsyLich](https://github.com/AntsyLich)) ([#428](https://github.com/mihonapp/mihon/pull/428))
  - Fix user notes not restoring when manga doesn't exist in DB ([@AntsyLich](https://github.com/AntsyLich)) ([#1945](https://github.com/mihonapp/mihon/pull/1945))
- Add markdown support for manga descriptions ([@Secozzi](https://github.com/Secozzi)) ([#1948](https://github.com/mihonapp/mihon/pull/1948))
  - Use simpler markdown flavour ([@Secozzi](https://github.com/Secozzi)) ([#2000](https://github.com/mihonapp/mihon/pull/2000))
  - Use Github markdown flavour for Github releases & fix bullet list alignment ([@Secozzi](https://github.com/Secozzi)) ([#2024](https://github.com/mihonapp/mihon/pull/2024))
  - Add option to toggle image loading ([@Secozzi](https://github.com/Secozzi)) ([#2076](https://github.com/mihonapp/mihon/pull/2076))
- Add Nord Theme ([@Riztard](https://github.com/Riztard)) ([#1951](https://github.com/mihonapp/mihon/pull/1951))
- Option to keep read manga when clearing database ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#1979](https://github.com/mihonapp/mihon/pull/1979))
- Add advanced option to always update manga title from source ([@FlaminSarge](https://github.com/FlaminSarge)) ([#1182](https://github.com/mihonapp/mihon/pull/1182))
- Full predictive back support ([@AntsyLich](https://github.com/AntsyLich)) ([#2085](https://github.com/mihonapp/mihon/pull/2085))
- Add Catppuccin theme (mocha for dark and latte for light, mauve accent) ([@claymorwan](https://github.com/claymorwan/)) ([#2117](https://github.com/mihonapp/mihon/pull/2117))
- Manga mass migration ([@AntsyLich](https://github.com/AntsyLich), [@jobobby04](https://github.com/jobobby04)) ([#2110](https://github.com/mihonapp/mihon/pull/2110), [#2336](https://github.com/mihonapp/mihon/pull/2336), [#2338](https://github.com/mihonapp/mihon/pull/2338), [`f119386`](https://github.com/mihonapp/mihon/commit/f119386))

### Improved
- Significantly improve browsing speed (near instantaneous) ([@AntsyLich](https://github.com/AntsyLich)) ([#1946](https://github.com/mihonapp/mihon/pull/1946))
- Deduplicate entries when browsing ([@AntsyLich](https://github.com/AntsyLich)) ([#1957](https://github.com/mihonapp/mihon/pull/1957))
- Update non-library manga data when browsing ([@AntsyLich](https://github.com/AntsyLich)) ([#1967](https://github.com/mihonapp/mihon/pull/1967))
- Surface image loading error in Reader ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#1981](https://github.com/mihonapp/mihon/pull/1981))
- Include source headers when opening failed images from reader ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2004](https://github.com/mihonapp/mihon/pull/2004))
- Added autofill support to tracker login dialog ([@AntsyLich](https://github.com/AntsyLich)) ([#2069](https://github.com/mihonapp/mihon/pull/2069))
- Added option to hide missing chapter count ([@User826](https://github.com/User826), [@AntsyLich](https://github.com/AntsyLich)) ([#2108](https://github.com/mihonapp/mihon/pull/2108))
- Use median to determine smart update interval, making it more resilient to long hiatuses ([@Kladki](https://github.com/Kladki)) ([#2251](https://github.com/mihonapp/mihon/pull/2251))
- Optimize library code to potentially better handle big user libraries ([@AntsyLich](https://github.com/AntsyLich)) ([#2329](https://github.com/mihonapp/mihon/pull/2329), [#2341](https://github.com/mihonapp/mihon/pull/2341))

### Changed
- Display all similarly named duplicates in duplicate manga dialogue ([@NarwhalHorns](https://github.com/NarwhalHorns), [@AntsyLich](https://github.com/AntsyLich)) ([#1861](https://github.com/mihonapp/mihon/pull/1861))
  - Display chapter count on items in duplicate manga dialogue ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#1963](https://github.com/mihonapp/mihon/pull/1963))
- Update Facebook and Reddit icons ([@Joehuu](https://github.com/Joehuu)) ([#1994](https://github.com/mihonapp/mihon/pull/1994))
- Switch default user agent to Android Chrome ([@AntsyLich](https://github.com/AntsyLich)) ([#2048](https://github.com/mihonapp/mihon/pull/2048))
- Changed log in button text when processing tracker login ([@AntsyLich](https://github.com/AntsyLich)) ([#2069](https://github.com/mihonapp/mihon/pull/2069))
- Disable reader's 'Keep screen on' setting by default ([@AntsyLich](https://github.com/AntsyLich)) ([#2095](https://github.com/mihonapp/mihon/pull/2095))
- Update manga without chapters even if restricted by source ([@AntsyLich](https://github.com/AntsyLich)) ([#2224](https://github.com/mihonapp/mihon/pull/224))
- Make local source default chapter sorting match file explorer behavior ([@AntsyLich](https://github.com/AntsyLich)) ([#2224](https://github.com/mihonapp/mihon/pull/224))
- Include Manga `initialized` status in backup ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2285](https://github.com/mihonapp/mihon/pull/2285))

### Fixed
- Fix Bangumi search results including novels ([@MajorTanya](https://github.com/MajorTanya)) ([#1885](https://github.com/mihonapp/mihon/pull/1885))
- Fix next chapter button occasionally jumping to the last page of the current chapter ([@perokhe](https://github.com/perokhe)) ([#1920](https://github.com/mihonapp/mihon/pull/1920))
  - Fix page number not appearing when opening chapter ([@perokhe](https://github.com/perokhe)) ([#1936](https://github.com/mihonapp/mihon/pull/1936))
- Fix backup sharing from notifications not working when app is in background ([@JaymanR](https://github.com/JaymanR))([#1929](https://github.com/mihonapp/mihon/pull/1929))
- Fix mark existing duplicate read chapters as read option not working in some cases ([@AntsyLich](https://github.com/AntsyLich)) ([#1944](https://github.com/mihonapp/mihon/pull/1944))
- Fix app bar action tooltips blocking clicks ([@Bartuzen](https://github.com/Bartuzen)) ([#1928](https://github.com/mihonapp/mihon/pull/1928))
- Fix unintended app permissions due to Firebase misconfiguration ([@AntsyLich](https://github.com/AntsyLich)) ([#1960](https://github.com/mihonapp/mihon/pull/1960))
- Fix navigation issue after migrating a duplicated entry from History tab ([@cuong-tran](https://github.com/cuong-tran)) ([#1980](https://github.com/mihonapp/mihon/pull/1980))
- Fix duplicate requests in WebView due to empty reasonPhrase ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2003](https://github.com/mihonapp/mihon/pull/2003))
- Fix content under source browse screen top appbar is interactable ([@AntsyLich](https://github.com/AntsyLich)) ([#2026](https://github.com/mihonapp/mihon/pull/2026))
- Fix crash when trying use source sort filter without a pre-selection ([@AntsyLich](https://github.com/AntsyLich)) ([#2036](https://github.com/mihonapp/mihon/pull/2036))
- Fix empty layout not appearing in browse source screen in some cases ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#2043](https://github.com/mihonapp/mihon/pull/2043))
- Fix Pill not following the local text style ([@AntsyLich](https://github.com/AntsyLich)) ([`f8cb506`](https://github.com/mihonapp/mihon/commit/f8cb506))
- Fix downloader stopping after failing to create download directory of a manga ([@AntsyLich](https://github.com/AntsyLich)) ([#2068](https://github.com/mihonapp/mihon/pull/2068))
- Fix pressing `Enter` while searching also triggering navigation back on physical keyboards ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2077](https://github.com/mihonapp/mihon/pull/2077))
- Ensure app waits for Cloudflare challenge to complete before continuing ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2200](https://github.com/mihonapp/mihon/pull/2200))

### Removed
- Remove Okhttp networking from WebView Screen ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#2020](https://github.com/mihonapp/mihon/pull/2020))

## [v0.18.0] - 2025-03-20
### Added
- Add option to always decode long strip images with SSIV ([@AntsyLich](https://github.com/AntsyLich)) ([`c5655e8`](https://github.com/mihonapp/mihon/commit/c5655e8803bc32d0931657f0b7bc6afeab70feaf))
  - Change option label ([@AntsyLich](https://github.com/AntsyLich)) ([#1835](https://github.com/mihonapp/mihon/pull/1835))
- Added option to enable incognito per extension ([@sdaqo](https://github.com/sdaqo), [@AntsyLich](https://github.com/AntsyLich)) ([#157](https://github.com/mihonapp/mihon/pull/157))
- Add button to favorite manga from history screen ([@Animeboynz](https://github.com/Animeboynz)) ([#1733](https://github.com/mihonapp/mihon/pull/1733))
- Add Monochrome theme (made with e-ink displays in mind) ([@MajorTanya](https://github.com/MajorTanya)) ([#1752](https://github.com/mihonapp/mihon/pull/1752))
- Support for private tracking with AniList and Bangumi ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#1736](https://github.com/mihonapp/mihon/pull/1736))
  - Add private tracking support for Kitsu ([@MajorTanya](https://github.com/MajorTanya)) ([#1774](https://github.com/mihonapp/mihon/pull/1774))
- Add option to export minimal library information to a CSV file ([@Animeboynz](https://github.com/Animeboynz), [@AntsyLich](https://github.com/AntsyLich)) ([#1161](https://github.com/mihonapp/mihon/pull/1161))
- Add back support for drag-and-drop category reordering ([@cuong-tran](https://github.com/cuong-tran)) ([#1427](https://github.com/mihonapp/mihon/pull/1427))
- Add option to mark duplicate read chapters as read after library update or while reading ([@AntsyLich](https://github.com/AntsyLich)) ([#1785](https://github.com/mihonapp/mihon/pull/1785), [#1791](https://github.com/mihonapp/mihon/pull/1791), [#1870](https://github.com/mihonapp/mihon/pull/1870))
- Display staff information on Anilist tracker search results ([@NarwhalHorns](https://github.com/NarwhalHorns)) ([#1810](https://github.com/mihonapp/mihon/pull/1810))
- Add `id:` prefix search to library to search by internal DB ID ([@MajorTanya](https://github.com/MajorTanya)) ([#1856](https://github.com/mihonapp/mihon/pull/1856))
- Add back option to disable unread chapter badge in library ([@AntsyLich](https://github.com/AntsyLich)) ([#1871](https://github.com/mihonapp/mihon/pull/1871))

### Changed
- Sliders UI ([@AntsyLich](https://github.com/AntsyLich)) ([#1840](https://github.com/mihonapp/mihon/pull/1840))
- Apply "Downloaded only" filter to all entries regardless of favourite status ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#1603](https://github.com/mihonapp/mihon/pull/1603))
- Ignore hidden files/folders for Local Source chapter list ([@BrutuZ](https://github.com/BrutuZ)) ([#1763](https://github.com/mihonapp/mihon/pull/1763))
- Migrate to newer Bangumi API ([@MajorTanya](https://github.com/MajorTanya)) ([#1748](https://github.com/mihonapp/mihon/pull/1748))
  - Now showing manga starting dates in search
  - Reduced request load by 2-4x in certain situations
- Bump default user agent ([@AntsyLich](https://github.com/AntsyLich)) ([#1833](https://github.com/mihonapp/mihon/pull/1833))
- Changed the label of chapter swipe settings and renamed the group to "Behavior" ([@AntsyLich](https://github.com/AntsyLich)) ([#1870](https://github.com/mihonapp/mihon/pull/1870))

### Fixed
- Fix MAL `main_picture` nullability breaking search if a result doesn't have a cover set ([@MajorTanya](https://github.com/MajorTanya)) ([#1618](https://github.com/mihonapp/mihon/pull/1618))
- Fix Bangumi and MAL tracking 401 errors due to Mihon sending expired credentials ([@MajorTanya](https://github.com/MajorTanya)) ([#1681](https://github.com/mihonapp/mihon/pull/1681), [#1682](https://github.com/mihonapp/mihon/pull/1682))
- Fix certain Infinix, Xiaomi devices being unable to use any "Open link in browser" actions, including tracker setup ([@MajorTanya](https://github.com/MajorTanya)) ([#1684](https://github.com/mihonapp/mihon/pull/1684)) ([#1776](https://github.com/mihonapp/mihon/pull/1776))
- Fix App's preferences referencing deleted categories ([@cuong-tran](https://github.com/cuong-tran)) ([#1734](https://github.com/mihonapp/mihon/pull/1734))
- Fix backup/restore of category related preferences ([@cuong-tran](https://github.com/cuong-tran)) ([#1726](https://github.com/mihonapp/mihon/pull/1726))
- Fix WebView sending app's package name in `X-Requested-With` header, which led to sources blocking access ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#1812](https://github.com/mihonapp/mihon/pull/1812))
- Fix an issue where tracker reading progress is changed to a lower value ([@Animeboynz](https://github.com/Animeboynz)) ([#1795](https://github.com/mihonapp/mihon/pull/1795))
- Attempt to fix crash when migrating or removing entries from library ([@FlaminSarge](https://github.com/FlaminSarge)) ([#1828](https://github.com/mihonapp/mihon/pull/1828))

### Removed
- Remove alphabetical category sort option ([@AntsyLich](https://github.com/AntsyLich)) ([#1781](https://github.com/mihonapp/mihon/pull/1781))

### Other
- Add zoned "Current time" to debug info and include year & timezone in logcat output ([@MajorTanya](https://github.com/MajorTanya)) ([#1672](https://github.com/mihonapp/mihon/pull/1672))
- Add application package ID to debug info ([@MajorTanya](https://github.com/MajorTanya)) ([#1847](https://github.com/mihonapp/mihon/pull/1847))

## [v0.17.1] - 2024-12-06
### Changed
- Bump default user agent ([@AntsyLich](https://github.com/AntsyLich)) ([`76dcf90`](https://github.com/mihonapp/mihon/commit/76dcf903403d565056f44c66d965c1ea8affffc3))

### Improved
- Bangumi search now shows the score and summary of a search result ([@MajorTanya](https://github.com/MajorTanya)) ([#1396](https://github.com/mihonapp/mihon/pull/1396))
- Extension repo URLs are now auto-formatted ([@AntsyLich](https://github.com/AntsyLich), [@MajorTanya](https://github.com/MajorTanya)) ([`22d8aad`](https://github.com/mihonapp/mihon/commit/22d8aad598bea8f00f2831779e45a6645392ca0f))

### Fixed
- Fix "currentTab was used multiple times" ([@AntsyLich](https://github.com/AntsyLich)) ([`371c143`](https://github.com/mihonapp/mihon/commit/371c1432e218f6dcf129f05405dceb2cd351c647))
- Fix a rare crash when invoking "Mark previous as read" action ([@AntsyLich](https://github.com/AntsyLich)) ([`f508d10`](https://github.com/mihonapp/mihon/commit/f508d10ad13560d7316df8642bc93fe66c05b9a8))
- Fix long strip images not loading in some old devices ([@AntsyLich](https://github.com/AntsyLich)) ([`06efc3b`](https://github.com/mihonapp/mihon/commit/06efc3b25c5af51f42448af27a269ee459d9093d))
  - Switch to hardware bitmap in reader only if device can handle it ([@AntsyLich](https://github.com/AntsyLich)) ([`e6d96bd`](https://github.com/mihonapp/mihon/commit/e6d96bd348ea5d18a005d6465222ad5f5123103e))
  - Add option to lower the threshold for hardware bitmaps ([@AntsyLich](https://github.com/AntsyLich)) ([`dcddac5`](https://github.com/mihonapp/mihon/commit/dcddac5daaff3ec89c8507c35dc13d345ffdb6d7))
    - Improve hardware bitmap threshold option ([@AntsyLich](https://github.com/AntsyLich)) ([`d6dfd24`](https://github.com/mihonapp/mihon/commit/d6dfd24548eaa05a8c3e478068fe2e08f2ee4473))
  - Always use software bitmap on certain devices ([@MajorTanya](https://github.com/MajorTanya)) ([#1543](https://github.com/mihonapp/mihon/pull/1543))
- Fix crash after removing last category while it's active in library ([@cuong-tran](https://github.com/cuong-tran)) ([#1450](https://github.com/mihonapp/mihon/pull/1450))
- Fix reader transition color scheme in auto background mode ([@cuong-tran](https://github.com/cuong-tran)) ([#1487](https://github.com/mihonapp/mihon/pull/1487))
- Fix app update error notification disappearing ([@cuong-tran](https://github.com/cuong-tran)) ([#1476](https://github.com/mihonapp/mihon/pull/1476))
- Fix browser not opening in some cases in Honor devices ([@AntsyLich](https://github.com/AntsyLich), [@MajorTanya](https://github.com/MajorTanya)) ([#1520](https://github.com/mihonapp/mihon/pull/1520))

## [v0.17.0] - 2024-10-26
### Added
- Option to disable reader zoom out ([@Splintorien](https://github.com/Splintorien)) ([#302](https://github.com/mihonapp/mihon/pull/302))
- Source name and tracker urls to app generated `ComicInfo.xml` file ([@Shamicen](https://github.com/Shamicen)) ([#459](https://github.com/mihonapp/mihon/pull/459))
- Option to migrate in Duplicate entry dialog ([@sirlag](https://github.com/sirlag)) ([#492](https://github.com/mihonapp/mihon/pull/492))
- Upcoming screen to visualize expected update dates ([@sirlag](https://github.com/sirlag)) ([#420](https://github.com/mihonapp/mihon/pull/420))
  - Only show upcoming updates in the future ([@sirlag](https://github.com/sirlag)) ([#606](https://github.com/mihonapp/mihon/pull/606))
  - Add Quantity Badge to Upcoming Screen ([@Animeboynz](https://github.com/Animeboynz), [@AntsyLich](https://github.com/AntsyLich)) ([#1250](https://github.com/mihonapp/mihon/pull/1250))
- Crash screen error message to the top of the crash log generated from that screen ([@FooIbar](https://github.com/FooIbar)) ([#742](https://github.com/mihonapp/mihon/pull/742))
- Support for 7Zip and RAR5 archives ([@FooIbar](https://github.com/FooIbar)) ([#949](https://github.com/mihonapp/mihon/pull/949))
- Extra configuration options to e-ink page flashes ([@sirlag](https://github.com/sirlag)) ([#625](https://github.com/mihonapp/mihon/pull/625))
- 8-bit+ AVIF image support ([@WerctFourth](https://github.com/WerctFourth)) ([#971](https://github.com/mihonapp/mihon/pull/971))
- Smart update dialog message when no predicted released date exists ([@Animeboynz](https://github.com/Animeboynz)) ([#977](https://github.com/mihonapp/mihon/pull/977))
- Option to copy reader panel to clipboard ([@Animeboynz](https://github.com/Animeboynz)) ([#1003](https://github.com/mihonapp/mihon/pull/1003))
- Copy Tracker URL option to tracker sheet ([@mm12](https://github.com/mm12)) ([#1101](https://github.com/mihonapp/mihon/pull/1101))
- A button to exclude all scanlators in exclude scanlators dialog ([@AntsyLich](https://github.com/AntsyLich)) ([`84b2164`](https://github.com/mihonapp/mihon/commit/84b2164787a795f3fd757c325cbfb6ef660ac3a3))
- Open in browser option to reader menu ([@mm12](https://github.com/mm12)) ([#1110](https://github.com/mihonapp/mihon/pull/1110))
  - Reorder reader menu overflow items ([@AntsyLich](https://github.com/AntsyLich)) ([`788235f`](https://github.com/mihonapp/mihon/commit/788235feeca241228eac0561339dd07b5ea0b77d))
- Option to skip downloading duplicate read chapters ([@shabnix](https://github.com/shabnix)) ([#1125](https://github.com/mihonapp/mihon/pull/1125))
- Add confirmation dialog when adding repo via URI ([@Animeboynz](https://github.com/Animeboynz)) ([#1158](https://github.com/mihonapp/mihon/pull/1158))
- Add "show entry" action to download notifications ([@mm12](https://github.com/mm12), [@AntsyLich](https://github.com/AntsyLich)) ([#1159](https://github.com/mihonapp/mihon/pull/1159))
- Option to update trackers when chapter marked as read ([@Animeboynz](https://github.com/Animeboynz), [@AntsyLich](https://github.com/AntsyLich)) ([#1177](https://github.com/mihonapp/mihon/pull/1177), [#1365](https://github.com/mihonapp/mihon/pull/1365), [#1374](https://github.com/mihonapp/mihon/pull/1374))
- Toast to restart app when User-Agent is changed ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken)) ([#1204](https://github.com/mihonapp/mihon/pull/1204))
- Added more profile compilation status (p) ([`c8bb78d`](https://github.com/mihonapp/mihon/commit/c8bb78d91afc2824baaca999f0095559c49d1306))
- Add option to opt out of Analytics and Crashlytics ([@Animeboynz](https://github.com/Animeboynz)) ([#1237](https://github.com/mihonapp/mihon/pull/1237))
  - Rework Firebase setup ([@AntsyLich](https://github.com/AntsyLich)) ([`15e3f28`](https://github.com/mihonapp/mihon/commit/15e3f28aa36bec3c31f212c572ab57ce960cc862))
- Added random library sort ([@jackhamilton](https://github.com/jackhamilton)) ([#1317](https://github.com/mihonapp/mihon/pull/1317))
  - Make sure random library sort is at the bottom ([@AntsyLich](https://github.com/AntsyLich)) ([`2e2c8d3`](https://github.com/mihonapp/mihon/commit/2e2c8d36c1e23bf274c7c19f1242e14b0c7afbc1))
- Confirmation dialog when removing privately installed extensions ([@Animeboynz](https://github.com/Animeboynz), [@AntsyLich](https://github.com/AntsyLich)) ([#1320](https://github.com/mihonapp/mihon/pull/1320))
- Option to backup non-library read entries ([@Animeboynz](https://github.com/Animeboynz), [@jobobby04](https://github.com/jobobby04), [@AntsyLich](https://github.com/AntsyLich)) ([#1324](https://github.com/mihonapp/mihon/pull/1324))

### Changed
- Read archive files from memory instead of temporarily extracting to internal storage ([@FooIbar](https://github.com/FooIbar)) ([#326](https://github.com/mihonapp/mihon/pull/326))
  - Fix dual page split ([@FooIbar](https://github.com/FooIbar)) ([#485](https://github.com/mihonapp/mihon/pull/485))
- Bump default user agent ([@AntsyLich](https://github.com/AntsyLich)) ([`8160b47`](https://github.com/mihonapp/mihon/commit/8160b47ff5fbbd9b32caeb462b5be881fabd3449))
- Wait for sources to be initialized before performing source related tasks ([@jobobby04](https://github.com/jobobby04)) ([`a08e03f`](https://github.com/mihonapp/mihon/commit/a08e03f5cbf3f4e6be1de35f97ef8ebb26a1210e))
- Duplicate entry dialog UI ([@sirlag](https://github.com/sirlag)) ([#492](https://github.com/mihonapp/mihon/pull/492))
- Extension trust system
  - Store extension repo details from `repo.json` in database ([@sirlag](https://github.com/sirlag)) ([#506](https://github.com/mihonapp/mihon/pull/506))
    - Fix extension repo migration not triggering ([@AntsyLich](https://github.com/AntsyLich)) ([`9672ea8`](https://github.com/mihonapp/mihon/commit/9672ea8b1b06f464800e310c96e060ead182f7ca))
    - Refactor the ExtensionRepoService to use DTOs ([@MajorTanya](https://github.com/MajorTanya)) ([#573](https://github.com/mihonapp/mihon/pull/573))
    - Fix extension repo name is used to construct URL instead of baseUrl ([@MajorTanya](https://github.com/MajorTanya)) ([#572](https://github.com/mihonapp/mihon/pull/572))
    - Fix crash with `TypeReference` issue when creating extension repo ([@AntsyLich](https://github.com/AntsyLich)) ([#574](https://github.com/mihonapp/mihon/pull/574), [`e020ae5`](https://github.com/mihonapp/mihon/commit/e020ae5ed558e80742ef0ad8bfa0f69af0959d5a))
      - Fix mishap in [`e020ae5`](https://github.com/mihonapp/mihon/commit/e020ae5ed558e80742ef0ad8bfa0f69af0959d5a) ([@AntsyLich](https://github.com/AntsyLich)) ([`6965e59`](https://github.com/mihonapp/mihon/commit/6965e59a643c67a2bf81b3c69ec70268e5da5797))
    - Backup and Restore ([@Animeboynz](https://github.com/Animeboynz)) ([#1057](https://github.com/mihonapp/mihon/pull/1057))
  - Trust extension by repo ([@AntsyLich](https://github.com/AntsyLich)) ([#570](https://github.com/mihonapp/mihon/pull/570))
- From M2 ripple to M3 ([@FooIbar](https://github.com/FooIbar)) ([#675](https://github.com/mihonapp/mihon/pull/675))
- Increased continue reading button size ([@AntsyLich](https://github.com/AntsyLich), [@Animeboynz](https://github.com/Animeboynz)) ([`e17f70f`](https://github.com/mihonapp/mihon/commit/e17f70f7226ea031fc1f962c9dfea3e404ba53ad))
- Global search "Has result" choice is now sticky ([@AntsyLich](https://github.com/AntsyLich)) ([`5a61ca5`](https://github.com/mihonapp/mihon/commit/5a61ca5535fe0d9e8e7bcb9e665ba2f9cb0cf649))
- Make category backup/restore not dependant on library backup ([@AntsyLich](https://github.com/AntsyLich)) ([`56fb4f6`](https://github.com/mihonapp/mihon/commit/56fb4f62a152e87a71892aa68c78cac51a2c8596))
- Rename backup restore error log file ([@AntsyLich](https://github.com/AntsyLich)) ([`2858ef8`](https://github.com/mihonapp/mihon/commit/2858ef835fec8d7278b1d0cad1b5664104d1e4b0))
- Keyboard type in add extension repo dialog ([@xbjfk](https://github.com/xbjfk)) ([#764](https://github.com/mihonapp/mihon/pull/764))
- Adjust collapse/open animation on manga description ([@AntsyLich](https://github.com/AntsyLich), [@ivaniskandar](https://github.com/ivaniskandar)) ([`1c16fc7`](https://github.com/mihonapp/mihon/commit/1c16fc79c2ac4c4be30308fed84ffb371dab5902))
- Kitsu domain to `kitsu.app` ([@MajorTanya](https://github.com/MajorTanya)) ([#1106](https://github.com/mihonapp/mihon/pull/1106))
- Respect privacy settings in extension update notification ([@Animeboynz](https://github.com/Animeboynz)) ([#1156](https://github.com/mihonapp/mihon/pull/1156))
- Hide keyboard when a Tracker SearchResultItem is clicked ([@Animeboynz](https://github.com/Animeboynz)) ([#1168](https://github.com/mihonapp/mihon/pull/1168))
- Enable 'Split Tall Images' by default ([@Smol-Ame](https://github.com/Smol-Ame)) ([#1185](https://github.com/mihonapp/mihon/pull/1185))
- Ignore "intent://" urls on webview ([@bapeey](https://github.com/bapeey)) ([#1193](https://github.com/mihonapp/mihon/pull/1193))
- Make reader chapter navigator slightly wider on small screens (p) ([#1202](https://github.com/mihonapp/mihon/pull/1202))
- Re-enable fetching chapters list for entries with licenced status ([@Animeboynz](https://github.com/Animeboynz)) ([#1230](https://github.com/mihonapp/mihon/pull/1230))
- Change casing for Extention Repos String ([@Animeboynz](https://github.com/Animeboynz)) ([#1248](https://github.com/mihonapp/mihon/pull/1248))
- Retain remote last chapter read if it's higher than the local one for EnhancedTracker ([@brewkunz](https://github.com/brewkunz)) ([#1301](https://github.com/mihonapp/mihon/pull/1301))
- Adjust expandable fab animation (p) ([`eb6092b`](https://github.com/mihonapp/mihon/commit/eb6092bd0cfa09694985a8bafdd8bbf2815190a1))
- "Invalidate downloads index" to "Reindex downloads" ([@AntsyLich](https://github.com/AntsyLich)) ([`d2afbfe`](https://github.com/mihonapp/mihon/commit/d2afbfe4ede283076aae40633c79c3f90b4390e7))

### Improved
- Reader performance
  - Avoid unnecessary copying when processing reader image ([@FooIbar](https://github.com/FooIbar)) ([#691](https://github.com/mihonapp/mihon/pull/691))
  - Significantly improve performance when loading extremely long images in long strip mode ([@FooIbar](https://github.com/FooIbar)) ([#692](https://github.com/mihonapp/mihon/pull/692))
  - Use `Bitmap.Config.HARDWARE` if possible to improve image loading speed ([@wwww-wwww](https://github.com/wwww-wwww)) ([#687](https://github.com/mihonapp/mihon/pull/687))
  - Improve preloading in long strip mode ([@FooIbar](https://github.com/FooIbar)) ([#1076](https://github.com/mihonapp/mihon/pull/1076))
- Performance when looking up specific files ([@raxod502](https://github.com/raxod502)) ([#728](https://github.com/mihonapp/mihon/pull/728))
- Chapter number parsing ([@Naputt1](https://github.com/Naputt1)) ([`6a80305`](https://github.com/mihonapp/mihon/commit/6a80305d6c572da6c08c0c69f5c25ff26ecf7383))
- Error message on restoring if backup decoding fails ([@vetleledaal](https://github.com/vetleledaal)) ([#1056](https://github.com/mihonapp/mihon/pull/1056))

### Removed
- Legacy download folder names no longer supported ([@AntsyLich](https://github.com/AntsyLich)) ([`e55e5f6`](https://github.com/mihonapp/mihon/commit/e55e5f6f64f872475d370d6ce0c186e2601776e4))
- Remove legacy broken source and history backup ([@AntsyLich](https://github.com/AntsyLich)) ([`518abf0`](https://github.com/mihonapp/mihon/commit/518abf032ccb9bb45d197927be2a5faca4167d29))
- Remove more unnecessary permissions from Firebase dependency ([@AntsyLich](https://github.com/AntsyLich)) ([`02af9b1`](https://github.com/mihonapp/mihon/commit/02af9b1acf9f590d29560bc3fc90d206e8e6e1af))
  - Fix mishap in `02af9b1` ([@AntsyLich](https://github.com/AntsyLich)) ([`f22767d`](https://github.com/mihonapp/mihon/commit/f22767d863a0fa001f93f24092cd5ade87350502))

### Fixed
- Extracting `ComicInfo.xml` from local source archives ([@FooIbar](https://github.com/FooIbar)) ([#325](https://github.com/mihonapp/mihon/pull/325))
- Chapter download indicator ([@ivaniskandar](https://github.com/ivaniskandar)) ([`d8b9a9f`](https://github.com/mihonapp/mihon/commit/d8b9a9f593911569ff2bceb49b4f020978d0d2e1))
- Issues with shizuku in a multi user setup ([@Redjard](https://github.com/Redjard)) ([#494](https://github.com/mihonapp/mihon/pull/494))
- Fix reader page image not being decoded until it's visible ([@FooIbar](https://github.com/FooIbar)) ([#563](https://github.com/mihonapp/mihon/pull/563))
- Reader chapter progress slider visuals ([@FooIbar](https://github.com/FooIbar)) ([#674](https://github.com/mihonapp/mihon/pull/674))
- Extension being marked as not installed instead of untrusted after updating with private installer ([@AntsyLich](https://github.com/AntsyLich)) ([`2114514`](https://github.com/mihonapp/mihon/commit/21145144cdf550aa775047603e06e261951ebc42))
- Extension update counter not updating due to extension being marked as untrusted ([@AntsyLich](https://github.com/AntsyLich)) ([`2114514`](https://github.com/mihonapp/mihon/commit/21145144cdf550aa775047603e06e261951ebc42))
- `Key "extension-XXX-YYY" was already used` crash ([@AntsyLich](https://github.com/AntsyLich)) ([`2114514`](https://github.com/mihonapp/mihon/commit/21145144cdf550aa775047603e06e261951ebc42))
- Navigation layout tap zones shifting after zooming out in webtoon readers ([@FooIbar](https://github.com/FooIbar)) ([#767](https://github.com/mihonapp/mihon/pull/767))
- Some extension not loading due to missing classes ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#783](https://github.com/mihonapp/mihon/pull/783))
- Theme colors in accordance to upstream changes ([@CrepeTF](https://github.com/CrepeTF), [@AntsyLich](https://github.com/AntsyLich)) ([#766](https://github.com/mihonapp/mihon/pull/766), [#963](https://github.com/mihonapp/mihon/pull/963), [#976](https://github.com/mihonapp/mihon/pull/976), [9a34ace](https://github.com/mihonapp/mihon/commit/9a34ace09c66274e6c2b3f9446058a0fa99d4bd0))
- Crash when requesting folder access on non-conforming devices ([@mainrs](https://github.com/mainrs)) ([#726](https://github.com/mihonapp/mihon/pull/726))
- Fix unexpected skips in strong skipping mode ([@FooIbar](https://github.com/FooIbar)) ([#940](https://github.com/mihonapp/mihon/pull/940))
- Bugged color for Date/Scanlator in chapter list for read chapters ([@ivaniskandar](https://github.com/ivaniskandar)) ([`15d9992`](https://github.com/mihonapp/mihon/commit/15d999229fcce865001d5fa77d0163e6e80e38db))
- Categories having same `order` after restoring backup ([@Cologler](https://github.com/Cologler)) ([`119bcbf`](https://github.com/mihonapp/mihon/commit/119bcbf8ed2415664922ea77fadf0da1165d1732))
- Filter by "Tracking" temporarily stuck after signing out of tracker ([@AntsyLich](https://github.com/AntsyLich)) ([#987](https://github.com/mihonapp/mihon/pull/987))
  - Fix login prompts despite being logged in to trackers in Manga screen ([@AntsyLich](https://github.com/AntsyLich)) ([`cbcd8bd`](https://github.com/mihonapp/mihon/commit/cbcd8bd6682023f728568f2b44da26124618aed7))
- JXL image downloading and loading ([@FooIbar](https://github.com/FooIbar)) ([#993](https://github.com/mihonapp/mihon/pull/993))
- Crash when using `%` in category name ([@Animeboynz](https://github.com/Animeboynz), [@FooIbar](https://github.com/FooIbar)) ([#1030](https://github.com/mihonapp/mihon/pull/1030))
- Fix item disappearing when fast scrolling ([@cuong-tran](https://github.com/cuong-tran)) ([#1035](https://github.com/mihonapp/mihon/pull/1035))
- Library is backed up while being disabled ([@AntsyLich](https://github.com/AntsyLich)) ([`56fb4f6`](https://github.com/mihonapp/mihon/commit/56fb4f62a152e87a71892aa68c78cac51a2c8596))
- Crash on list with only sticky header ([@cuong-tran](https://github.com/cuong-tran)) ([#1083](https://github.com/mihonapp/mihon/pull/1083))
- Crash when trying to clear cookies of some source ([@FooIbar](https://github.com/FooIbar)) ([#1084](https://github.com/mihonapp/mihon/pull/1084))
- MAL search results not showing start dates ([@MajorTanya](https://github.com/MajorTanya)) ([#1098](https://github.com/mihonapp/mihon/pull/1098))
- Android SDK 35 API collision ([@AntsyLich](https://github.com/AntsyLich)) ([`fdb9617`](https://github.com/mihonapp/mihon/commit/fdb96179c6373eb0a8e7d6daea671a315d5ce5f0))
- Manga next update calculation when considering custom fetch interval ([@cuong-tran](https://github.com/cuong-tran)) ([#1206](https://github.com/mihonapp/mihon/pull/1206))
- WheelPicker Manual Input ([@Animeboynz](https://github.com/Animeboynz)) ([#1209](https://github.com/mihonapp/mihon/pull/1209))
- EnhancedTracker not auto binding when adding manga to library ([@brewkunz](https://github.com/brewkunz)) ([#1298](https://github.com/mihonapp/mihon/pull/1298))
- Step count in settings slider ([@abdurisaq](https://github.com/abdurisaq)) ([#1356](https://github.com/mihonapp/mihon/pull/1356))
- Freezing in some screens due to blocking call ([@cuong-tran](https://github.com/cuong-tran)) ([#1364](https://github.com/mihonapp/mihon/pull/1364))
- Crash when removing non-existent tracked entry from tracker ([@cuong-tran](https://github.com/cuong-tran)) ([#1380](https://github.com/mihonapp/mihon/pull/1380))

### Other
- Code cleanup
  - Minor refactor of theming when expressions ([@MajorTanya](https://github.com/MajorTanya)) ([#396](https://github.com/mihonapp/mihon/pull/396))
  - Inside `WorkerInfoScreen` ([@AntsyLich](https://github.com/AntsyLich)) ([`5aec8f8`](https://github.com/mihonapp/mihon/commit/5aec8f8018236a38106483da08f9cbc28261ac9b))
  - Inside `ChapterDownloadIndicator`, `MangaChapterListItem` ([@AntsyLich](https://github.com/AntsyLich)) ([`b7e091d`](https://github.com/mihonapp/mihon/commit/b7e091d5d039e00cababc7daf555280df6cf9c03))
  - MangaCoverFetcher ([@ivaniskandar](https://github.com/ivaniskandar)) ([`1365695`](https://github.com/mihonapp/mihon/commit/13656959ae0606736f6ca9eb62699dc23e467c2f))
- Cleanup `LibraryScreenModel` `LibraryMap.applySort` and some more ([@AntsyLich](https://github.com/AntsyLich)) ([`2beb89d`](https://github.com/mihonapp/mihon/commit/2beb89d53163a6d288f8acdebe0f5d26fea8ab3e))
- Address `overridePendingTransition` deprecation ([@MajorTanya](https://github.com/MajorTanya)) ([#410](https://github.com/mihonapp/mihon/pull/410))
- Prioritize extension classes and files over app ([@beer-psi](https://github.com/beer-psi)) ([#433](https://github.com/mihonapp/mihon/pull/433))
- Use compose pager implementation ([@ivaniskandar](https://github.com/ivaniskandar)) ([`84984ef`](https://github.com/mihonapp/mihon/commit/84984ef7e1d7242924120cd2f171cb9dd75bc916))
- Switch to coil3 from coil2 ([@ivaniskandar](https://github.com/ivaniskandar)) ([`f72b6e4`](https://github.com/mihonapp/mihon/commit/f72b6e4d7c1f2f93d705402e4d80c94160bef54d))
  - Fix GIF not playing ([@jobobby04](https://github.com/jobobby04)) ([`59bedb3`](https://github.com/mihonapp/mihon/commit/59bedb33ff59ad5db1df2e93567a2266fb63eacc))
- Accommodate db for sync support ([@kaiserbh](https://github.com/kaiserbh)) ([#450](https://github.com/mihonapp/mihon/pull/450))
- Fix webtoon last visible item position calculation ([@FooIbar](https://github.com/FooIbar)) ([#562](https://github.com/mihonapp/mihon/pull/562))
- Migrate from `com.google.accompanist:accompanist-webview` to `io.github.kevinnzou:compose-webview` ([@sirlag](https://github.com/sirlag)) ([#569](https://github.com/mihonapp/mihon/pull/569))
- Rewrite migrations ([@ghostbear](https://github.com/ghostbear)) ([#577](https://github.com/mihonapp/mihon/pull/577))
  - Further improve migration ([@ghostbear](https://github.com/ghostbear)) ([#588](https://github.com/mihonapp/mihon/pull/588))
  - Fix migrations not running ([@ghostbear](https://github.com/ghostbear)) ([#604](https://github.com/mihonapp/mihon/pull/604))
  - Fix MigratorTest after updating to Kotlin 2 ([@cuong-tran](https://github.com/cuong-tran)) ([#896](https://github.com/mihonapp/mihon/pull/896))
  - Add MigratorTest to build script ([@cuong-tran](https://github.com/cuong-tran)) ([#896](https://github.com/mihonapp/mihon/pull/896))
  - Fix UI freeze after migration ([@AntsyLich](https://github.com/AntsyLich)) ([`3f1d28c`](https://github.com/mihonapp/mihon/commit/3f1d28c3833e6b868152149ed02b3fb8c54eccef))
  - Fix some migrations never running ([@MajorTanya](https://github.com/MajorTanya), [@AntsyLich](https://github.com/AntsyLich)) ([#1030](https://github.com/mihonapp/mihon/pull/1030))
- Add ProGuard rule to keep `mihon` namespace classes ([@MajorTanya](https://github.com/MajorTanya)) ([#605](https://github.com/mihonapp/mihon/pull/605))
- Use gradle plugins to share build configuration instead of subprojects ([@AntsyLich](https://github.com/AntsyLich)) ([`e448e40`](https://github.com/mihonapp/mihon/commit/e448e40406e8d9916120a278e42829a6f1b25a7a))
- Remove dependency on compose material 2 components ([@AntsyLich](https://github.com/AntsyLich)) ([`fb94230`](https://github.com/mihonapp/mihon/commit/fb9423028eb017c110cb805f2d0601e5b02e50f9))
- Upload PR build artifacts to GitHub ([@FooIbar](https://github.com/FooIbar)) ([#941](https://github.com/mihonapp/mihon/pull/941))
- Refactor archive support with libarchive ([@FooIbar](https://github.com/FooIbar)) ([#949](https://github.com/mihonapp/mihon/pull/949))
  - Add safeguard to prevent ArchiveInputStream from being closed twice ([@null2264](https://github.com/null2264)) ([#967](https://github.com/mihonapp/mihon/pull/967))
  - Move archive related code to :core:archive ([@AntsyLich](https://github.com/AntsyLich)) ([`bd7b354`](https://github.com/mihonapp/mihon/commit/bd7b35419861df6d426d6ec0a188391910d0f615))
- Replace detekt with ktlint via spotless ([@AntsyLich](https://github.com/AntsyLich)) ([#1130](https://github.com/mihonapp/mihon/pull/1130), [#1136](https://github.com/mihonapp/mihon/pull/1136), [#1138](https://github.com/mihonapp/mihon/pull/1138))
  - Refrain from running spotless on weblate files ([@AntsyLich](https://github.com/AntsyLich)) ([`32d2c2a`](https://github.com/mihonapp/mihon/commit/32d2c2ac1bc224cbda2f09a4023d7d120ea0e954))
- Use feature flags in compose compiler plugin ([@AntsyLich](https://github.com/AntsyLich)) ([`8f9a325`](https://github.com/mihonapp/mihon/commit/8f9a325895bb7b94c2ec92dd969094fc30b3b5e2))
- PagerPageHolder: lazy init loading indicator ([@AntsyLich](https://github.com/AntsyLich), [@ivaniskandar](https://github.com/ivaniskandar)) ([`a45eb5e`](https://github.com/mihonapp/mihon/commit/a45eb5e5288159dbbbbb5f92140ce0dd32a8f3ab))
- Collect MangaScreen state with lifecycle ([@AntsyLich](https://github.com/AntsyLich), [@ivaniskandar](https://github.com/ivaniskandar)) ([`03eb756`](https://github.com/mihonapp/mihon/commit/03eb756ecba0692d88d3a76254afc4c157fa225b))
- Add stable marker to Manga data class ([@AntsyLich](https://github.com/AntsyLich), [@ivaniskandar](https://github.com/ivaniskandar)) ([`03eb756`](https://github.com/mihonapp/mihon/commit/03eb756ecba0692d88d3a76254afc4c157fa225b))
- Use DTOs to parse tracking API responses ([@MajorTanya](https://github.com/MajorTanya)) ([#1103](https://github.com/mihonapp/mihon/pull/1103))
  - Fix Kitsu ratingTwenty being typed as String ([@MajorTanya](https://github.com/MajorTanya)) ([#1191](https://github.com/mihonapp/mihon/pull/1191))
  - Fix Kitsu `synopsis` nullability ([@MajorTanya](https://github.com/MajorTanya)) ([#1233](https://github.com/mihonapp/mihon/pull/1233))
  - Fix AniList `ALSearchItem.status` nullibility ([@Secozzi](https://github.com/Secozzi)) ([#1297](https://github.com/mihonapp/mihon/pull/1297))
- Migrate some classpaths to gradle plugins ([@AntsyLich](https://github.com/AntsyLich)) ([`fc1c804`](https://github.com/mihonapp/mihon/commit/fc1c804bfda1d76c0399bbb6214e75b3def951cc))
- Add crashlytics to standard builds ([@AntsyLich](https://github.com/AntsyLich)) ([`3c611b9`](https://github.com/mihonapp/mihon/commit/3c611b95fb79e5ac972019b76c7b24f46a3087fd))
- Switch to stable compose ([@AntsyLich](https://github.com/AntsyLich)) ([`2baffa6`](https://github.com/mihonapp/mihon/commit/2baffa62cade1abd978d5fd03151b47fc87fd31e))
- Switch from inorichi injekt to kohesive Injekt ([@AntsyLich](https://github.com/AntsyLich)) ([#1205](https://github.com/mihonapp/mihon/pull/1205))
  - Use custom injekt register with inorichi patch ([@AntsyLich](https://github.com/AntsyLich)) ([`83fd474`](https://github.com/mihonapp/mihon/commit/83fd4746eda1b99f35292b0c2211e606a421b3eb))
- Use TextFieldState in BasicTextField where applicable (p) ([#1201](https://github.com/mihonapp/mihon/pull/1201))
- Bump NDK version ([@AntsyLich](https://github.com/AntsyLich)) ([#1203](https://github.com/mihonapp/mihon/pull/1203))
- Move firebase permission removal to standard flavor ([@AntsyLich](https://github.com/AntsyLich)) ([`be671b4`](https://github.com/mihonapp/mihon/commit/be671b42cefd70180644e01bb065a18cb7701bf9))
- Adjust distinct checker in WidgetManager and run on default dispatcher (p) ([`9b8ab6a`](https://github.com/mihonapp/mihon/commit/9b8ab6acc25a5f99c9c5eebf9cc250975931c57c))
- Update resources exclusion rules (p) ([`481cfed`](https://github.com/mihonapp/mihon/commit/481cfedf08576cecfbb35616837bd8f627d8f959))
- Bump compile sdk to 35 (p) ([`37419cd`](https://github.com/mihonapp/mihon/commit/37419cdc26c2b5c4f8583fc2ba439b08fab42856))
- ChapterNavigator: dispatch page change only when needed (p) ([`f84d9a0`](https://github.com/mihonapp/mihon/commit/f84d9a08b4af768b1e9920c43cc445c86f5427fc))
- Remove usage of deprecated accompanist SystemUiController ([@AntsyLich](https://github.com/AntsyLich)) ([`2ba3f06`](https://github.com/mihonapp/mihon/commit/2ba3f0612c08c7021fed2f6d96cd538da2f34a13))
- Run PR check when base strings are changed ([@AntsyLich](https://github.com/AntsyLich)) ([`4051f18`](https://github.com/mihonapp/mihon/commit/4051f180a2e36e8a2cde6c55f0bea7952fdc4704))
  - Fix PR build check ([@AntsyLich](https://github.com/AntsyLich)) ([`9503082`](https://github.com/mihonapp/mihon/commit/9503082d44b5bd868ee1bfc42741dc978d1d9047))
- Cleanup .gitignore files ([@AntsyLich](https://github.com/AntsyLich)) ([`afa5002`](https://github.com/mihonapp/mihon/commit/afa50029882655af8d5eea40aed7644fce4564d8))
- Pass uncaught exception to default handler in GlobalExceptionHandler (so it's reported to crashlytics) ([@AntsyLich](https://github.com/AntsyLich)) ([`f3a2f56`](https://github.com/mihonapp/mihon/commit/f3a2f566c8a09ab862758ae69b43da2a2cd8f1db))

## [v0.16.5] - 2024-04-09
### Added
- Relative date for up to a week in the future ([@sirlag](https://github.com/sirlag)) ([#415](https://github.com/mihonapp/mihon/pull/415))
- Advance setting to install custom color profiles ([@wwww-wwww](https://github.com/wwww-wwww)) ([#523](https://github.com/mihonapp/mihon/pull/523))

### Changed
- Permanently enable 32-bit color mode ([@wwww-wwww](https://github.com/wwww-wwww)) ([#523](https://github.com/mihonapp/mihon/pull/523))

### Fixed
- Wrong dates in Updates and History tab due to time zone issues ([@sirlag](https://github.com/sirlag)) ([#402](https://github.com/mihonapp/mihon/pull/402))
  - Fix extra date header introduced by parent PR ([@sirlag](https://github.com/sirlag)) ([#415](https://github.com/mihonapp/mihon/pull/415))
  - Fix build time in about screen displayed in UTC ([@AntsyLich](https://github.com/AntsyLich)) ([`aed53d3`](https://github.com/mihonapp/mihon/commit/aed53d3bdc85ce0e899fbb90b9f9cad0f1b86480))
- App infinitely retries tracker update instead of failing after 3 tries ([@MajorTanya](https://github.com/MajorTanya)) ([#411](https://github.com/mihonapp/mihon/pull/411))
- Crash on Pixel devices (was introduced due to compose update) ([@AntsyLich](https://github.com/AntsyLich)) ([`ab06720`](https://github.com/mihonapp/mihon/commit/ab067209661eceefc04c65f6bdbfcaa8a1264651))
- Crash when opening some heif/heic images ([@az4521](https://github.com/az4521)) ([#466](https://github.com/mihonapp/mihon/pull/466))
- Crash when putting app in background while track date selection dialog is open ([@ivaniskandar](https://github.com/ivaniskandar)) ([`c348fac`](https://github.com/mihonapp/mihon/commit/c348fac78fac479fb123bd617c01c78b9ca851d5))
- Dates for saved images not following the specification (fixes date issue mainly on Samsung devices) ([@MajorTanya](https://github.com/MajorTanya)) ([#552](https://github.com/mihonapp/mihon/pull/552))
- Colors getting distorted when opening CMYK jpeg images ([@wwww-wwww](https://github.com/wwww-wwww)) ([#523](https://github.com/mihonapp/mihon/pull/523))

## [v0.16.4] - 2024-02-27
### Changed
- Don't include custom user agent for MAL (circumvents MAL block) ([@AntsyLich](https://github.com/AntsyLich)) ([`085ad8d`](https://github.com/mihonapp/mihon/commit/085ad8d44637c375a8ed24aba3a6f75f5b0cc9ee))

## [v0.16.3] - 2024-01-30
### Added
- Copy extension debug info when clicking logo or name in the extension details screen ([@MajorTanya](https://github.com/MajorTanya)) ([#271](https://github.com/mihonapp/mihon/pull/271))

### Changed
- Hide display cutoff setting in reader settings sheet if fullscreen is disabled ([@Riztard](https://github.com/Riztard)) ([#241](https://github.com/mihonapp/mihon/pull/241))
- Library update error filename to `mihon_update_errors.txt` from `tachiyomi_update_errors.txt` ([@mjishnu](https://github.com/mjishnu)) ([#253](https://github.com/mihonapp/mihon/pull/253))

### Fixed
- Bottom sheet UI issues on non-tablet devices ([@theolm](https://github.com/theolm)) ([#182](https://github.com/mihonapp/mihon/pull/182))
- Crash when switching screen while a list is scrolling ([@theolm](https://github.com/theolm)) ([#272](https://github.com/mihonapp/mihon/pull/272))
- Newly installed extensions not being recognized by Mihon ([@AwkwardPeak7](https://github.com/AwkwardPeak7)) ([#275](https://github.com/mihonapp/mihon/pull/275))
- Failing to refresh MAL token being inferred as token expiration ([@AntsyLich](https://github.com/AntsyLich)) ([`0f4de03`](https://github.com/mihonapp/mihon/commit/0f4de03d7a77b52490dc9a95e96a308b93b26e4f))

### Other
- Add `detekt` (kotlin code analyzer) to the project ([@theolm](https://github.com/theolm)) ([#216](https://github.com/mihonapp/mihon/pull/216))

## [v0.16.2] - 2024-01-28
### Changed
- Backup now contains scanlator filter of a series ([@jobobby04](https://github.com/jobobby04)) ([#166](https://github.com/mihonapp/mihon/pull/166))
- App icon scaling ([@AntsyLich](https://github.com/AntsyLich)) ([`26815c7`](https://github.com/mihonapp/mihon/commit/26815c7356111394665467c1e81255ac9ee33c1a))
- Tracker OAuth client to Mihon's (fixes login issue for Shikimori tracker) ([@AntsyLich](https://github.com/AntsyLich)) ([`e3f33e2`](https://github.com/mihonapp/mihon/commit/e3f33e24f5e928ac8a85d1f500fd42d4715fc6b5))
- Tracker user agents ([@AntsyLich](https://github.com/AntsyLich), [@kitsumed](https://github.com/kitsumed)) ([`e3f33e2`](https://github.com/mihonapp/mihon/commit/e3f33e24f5e928ac8a85d1f500fd42d4715fc6b5))
- Crash log filename to `mihon_crash_logs.txt` from `tachiyomi_crash_logs.txt` ([@MajorTanya](https://github.com/MajorTanya)) ([#234](https://github.com/mihonapp/mihon/pull/234))
- Don't try to refresh MAL token after refresh token expires ([@AntsyLich](https://github.com/AntsyLich)) ([`32188f9`](https://github.com/mihonapp/mihon/commit/32188f9f65009a18250674ef1bd6e57d351c1fba))

### Fixed
- "Flash screen on page change" making the screen full black ([@AntsyLich](https://github.com/AntsyLich)) ([`38d6ab8`](https://github.com/mihonapp/mihon/commit/38d6ab80ce868707829dbc81de4170afe3c2f2a5))
- Faulty MangaUpdates score in database ([@AntsyLich](https://github.com/AntsyLich)) ([`a024218`](https://github.com/mihonapp/mihon/commit/a024218410953a389b8af4880fa7ae6cc30124a2))
- Updating extension not reflecting correctly ([@AntsyLich](https://github.com/AntsyLich)) ([`cb06898`](https://github.com/mihonapp/mihon/commit/cb068984303f811692531bf6f14902ae118d8ac7))
- Inconsistent button height in "Data and storage" for some languages ([@theolm](https://github.com/theolm)) ([#202](https://github.com/mihonapp/mihon/pull/202))
- Chapter not being marked as read locally when refreshing Enhanced Trackers ([@Secozzi](https://github.com/Secozzi)) ([#219](https://github.com/mihonapp/mihon/pull/219))

### Other
- Make `last_modified_at` field in database be `0` on insert ([@kaiserbh](https://github.com/kaiserbh)) ([#113](https://github.com/mihonapp/mihon/pull/113))
- Remove usage of `.not()` where possible in code ([@AntsyLich](https://github.com/AntsyLich)) ([`3940740`](https://github.com/mihonapp/mihon/commit/39407407f282dbb7fa972b12053c26b3e3bd66d8))
- Use type-safe project accessors ([@theolm](https://github.com/theolm)) ([#194](https://github.com/mihonapp/mihon/pull/194))
- Legacy tracker model properties now has the same type as the domain ones ([@AntsyLich](https://github.com/AntsyLich)) ([#245](https://github.com/mihonapp/mihon/pull/245))

## [v0.16.1] - 2024-01-18
### Changed
- Branding to Mihon (for references we missed) ([@AntsyLich](https://github.com/AntsyLich)) ([`6539406`](https://github.com/mihonapp/mihon/commit/653940613d661eb371aab3b3c3a8181e4e308c43))
- Preview builds are now called Beta builds ([@AntsyLich](https://github.com/AntsyLich)) ([`3c3a1cd`](https://github.com/mihonapp/mihon/commit/3c3a1cd448ab1f653ddd12b2afe0cba38968d1b9))

### Fixed
- App icon not following the [specification](https://developer.android.com/develop/ui/views/launch/icon_design_adaptive) ([@AntsyLich](https://github.com/AntsyLich)) ([`1849715`](https://github.com/mihonapp/mihon/commit/18497154183356bb0d469b27827f9f7d6b7a3130))
- MangaUpdates default score being set to -1.0 ([@AntsyLich](https://github.com/AntsyLich)) ([`99fd273`](https://github.com/mihonapp/mihon/commit/99fd2731f5d9d374700e89fa67d4d5bf611bbafa))

## [v0.16.0] - 2024-01-16
### Changed
- Branding to Mihon ([@AntsyLich](https://github.com/AntsyLich))
- Minimum supported Android version to 8 ([@AntsyLich](https://github.com/AntsyLich)) ([`dfb3091`](https://github.com/mihonapp/mihon/commit/dfb3091e380dda3e9bfb64bf5c9a685cf3a03d0e))

[unreleased]: https://github.com/mihonapp/mihon/compare/v0.20.4...main

[v0.20.4]: https://github.com/mihonapp/mihon/compare/v0.20.3...v0.20.4
[v0.20.3]: https://github.com/mihonapp/mihon/compare/v0.20.2...v0.20.3
[v0.20.2]: https://github.com/mihonapp/mihon/compare/v0.20.1...v0.20.2
[v0.20.1]: https://github.com/mihonapp/mihon/compare/v0.20.0...v0.20.1
[v0.20.0]: https://github.com/mihonapp/mihon/compare/v0.19.9...v0.20.0
[v0.19.9]: https://github.com/mihonapp/mihon/compare/v0.19.8...v0.19.9
[v0.19.8]: https://github.com/mihonapp/mihon/compare/v0.19.7...v0.19.8
[v0.19.7]: https://github.com/mihonapp/mihon/compare/v0.19.6...v0.19.7
[v0.19.6]: https://github.com/mihonapp/mihon/compare/v0.19.5...v0.19.6
[v0.19.5]: https://github.com/mihonapp/mihon/compare/v0.19.4...v0.19.5
[v0.19.4]: https://github.com/mihonapp/mihon/compare/v0.19.3...v0.19.4
[v0.19.3]: https://github.com/mihonapp/mihon/compare/v0.19.2...v0.19.3
[v0.19.2]: https://github.com/mihonapp/mihon/compare/v0.19.1...v0.19.2
[v0.19.1]: https://github.com/mihonapp/mihon/compare/v0.19.0...v0.19.1
[v0.19.0]: https://github.com/mihonapp/mihon/compare/v0.18.0...v0.19.0
[v0.18.0]: https://github.com/mihonapp/mihon/compare/v0.17.1...v0.18.0
[v0.17.1]: https://github.com/mihonapp/mihon/compare/v0.17.0...v0.17.1
[v0.17.0]: https://github.com/mihonapp/mihon/compare/v0.16.5...v0.17.0
[v0.16.5]: https://github.com/mihonapp/mihon/compare/v0.16.4...v0.16.5
[v0.16.4]: https://github.com/mihonapp/mihon/compare/v0.16.3...v0.16.4
[v0.16.3]: https://github.com/mihonapp/mihon/compare/v0.16.2...v0.16.3
[v0.16.2]: https://github.com/mihonapp/mihon/compare/v0.16.1...v0.16.2
[v0.16.1]: https://github.com/mihonapp/mihon/compare/v0.16.0...v0.16.1
[v0.16.0]: https://github.com/mihonapp/mihon/compare/a9c7cbf...v0.16.0
