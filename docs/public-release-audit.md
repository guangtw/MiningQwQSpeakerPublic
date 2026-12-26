# 公开版来源审计

本仓库从已验证的项目工作副本按清单建立，采用独立 Git 历史。保留四类音箱、控制台、世界曲库、队列与同步、空间音频、巨幕、拼屏输入、舞台歌词、B 站同看和 FIELD 模型。方块和物品注册 ID 沿用原项目。

## 私人部分

| 项目 | 处理 |
| --- | --- |
| 私人音源服务 | 从默认值、地址判断、表单提示和日志称谓移除。自定义匿名中转初始为空，由管理员配置。 |
| 私人解灰 | 删除控制台与独立设置页的开关、请求参数和本地配置字段。历史配置不会自动导入。 |
| 账号和游戏运行资料 | 文件清单排除旧配置、账号会话、日志、存档、缓存、测试视频与音频、截图、光影包、开发机和发行站凭据。 |
| 历史及参考目录 | 原仓库 Git 历史、实验脚本、WebDisplays 参考树和第三方扩展下载件不进入公开仓库。 |

## 第三方代码与界面

| 项目 | 证据和处理 |
| --- | --- |
| Mineradio 桌面版 | 旧舞台歌词页明确参考过桌面版。上游 v1.3.1 采用 GPL-3.0。后续独立实现的 HTML、CSS、JavaScript 与 LRC 解析沿用，旧页面、桌面应用数据、字体、壁纸和图标均不进发行树。 |
| Mineradio Bridge | 参考对象为旧 Chrome/Edge 扩展 v1.3.1。该本地 ZIP 没有许可证文件。Firefox 商店的 1.4.2 与之存在大量对应，其中 `api/weapi.js` 在统一换行后完全一致；`api/eapi.js`、`api/netease.js`、`api/cookies.js` 仍有差异。当前商店 MIT 是该版本的证据。它不足以推断旧 ZIP 中不同段落的许可。模组界面不使用 Mineradio 品牌名称。 |
| 兼容 API | NeteaseCloudMusicApi 衍生项目的协议参考及匿名中转由用户主动配置。原作者 Binaryify 的 MIT 许可随代码说明提供。网易自己的服务条款另行判断。 |
| 网易账号直连 | 首发包含已由项目权利人确认获准公开的网易扫码、搜索、歌单、歌词和播放链路。去掉来源不足的 `xeapi` 备用取链实现。常用音质、试听策略与正常播放路径有本地合同测试。 |
| WebDisplays | 私有版含单独的参考树，未参与当前模组构建。此前的同构筛查在主要拼屏、交互类里只得到 Fabric 通用方块注册与同步写法的较长匹配。公开仓库排除完整参考树、代码包及素材。 |
| WaterFrames | 世界贴图旧实现有明确技术参考，涉及 `TextureManager` 贴图包装和半透明实体渲染。WaterFrames 上游权利声明保留权利。公开版删除外部纹理包装类及绑定器，用自己的 `RenderLayer` 在世界阶段直接采样 Rinku 纹理，保留深度测试、原投影和输入坐标。 |
| Rinku、JCEF 与 MCEF | Rinku 是实际浏览器后端，保留并提供对应源码与许可证。MCEF 的来源通过 Rinku 上游记录，未打包独立 MCEF 模组。浏览器原生运行时由 Rinku 下载。 |
| Channel / OpenAL Soft / Steam Audio | 私有早期声学引擎曾移植 Channel 的材质、路径和统计。该引擎与旧 HRTF 工具已整组退出。把当前 54 个声场 Java 文件同旧引擎 27 个和 Channel 指定提交的 99 个文件做 28 个以上连续词法单元比对，旧引擎命中均为常规 import，Channel 有一个球面采样代码块命中。`1.0.0-public.2` 与私有版共用原斐波那契球面采样实现。相关来源仍保留署名，房间模型记录了混响发送曲线、三个 EFX 标准预设数值和 Steam Audio 时间尺度。 |
| FIELD 模型与贴图 | 用户确认模型自制。保留 Python 生成器、顶点色几何、模型展示变换及自写着色程序。旧 PNG、旧图标和对旧图集的过滤规则均已撤下。游戏原版粒子只引用资源 ID。 |
| B 站与光影 | B 站同看同步用户选择的网页和播放时间，依赖网页自己的媒体能力。不得把页面内容、第三方脚本或着色器包当作模组素材。IterationRP 本地兼容包和生成补丁均留在发行树外。 |
| 音频解码、拼音、二维码 | [第三方声明](../THIRD_PARTY_NOTICES.md) 列明第三方库。旧 pinyin4j 的 Maven BSD 标记与包内的 GPL/LGPL 源文件许可证不能一概而论，已换用 Minecraft 随附的 ICU4J，仍支持拼音和首字母搜索。多音字按 ICU 数据处理。 |
| 通用组件 | Fabric、MixinExtras、Minecraft 原版渲染和资源接口、Gradle Wrapper 正常使用。Minecraft 本体和第三方参考模组不进发行包。 |

## 证据出处

- [Mineradio 桌面 v1.3.1 许可](https://github.com/oirge/Mineradio/blob/v1.3.1/LICENSE) · [Mineradio Bridge 商店与许可](https://addons.mozilla.org/en-US/firefox/addon/mineradio-bridge/) · [NeteaseCloudMusicApi Enhanced 的 MIT 许可](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/LICENSE)
- [网易云音乐服务条款](https://y.music.163.com/g/yida/36a81250504747a19283b29e4e9ff38c)
- [WaterFrames 上游权利声明](https://github.com/SrRapero720/waterframes/#copyright-and-permissions) · [WebDisplays](https://github.com/Montoyo/WebDisplays) · [Rinku 模组源和许可](https://modrinth.com/mod/rinku)

## 当前开发分支的发行检查

- [ ] 从干净检出按[三版校验](../verification/ci/README.md)构建，留存提交与包摘要。区分托管 CI 格式样本和真实客户端创建的隔离世界。使用同版的服务器和客户端。
- [ ] 验证拒绝、撤回、退出和换服后不再共享，迟到的异步回调也不能恢复授权。复测账号临时链接、曲库、麦克风、放映、TURN 和云存储的边界。合成凭据标记不能进入持久节目、日志、截图或公开报告。已发出的临时链接在到期前仍可能可用。
- [ ] 在旧版创建的可丢弃世界上升级并重开。核对地形、设备、队列、节目、显式 flush、保存窗口与客户端残留资源。保留失败场次。
- [ ] 复测三版 MediaMTX 时间轴开场、省流恢复和切换纯音频席位。保留原截图时机、每条色带和本次视频交接的证据。真实跨网、实体声卡外放及 GPU 组合分列验收。
- [ ] 复核最终依赖版本、许可声明和源码归档，剔除账号数据、第三方测试素材、测试服务和本机配置。开发分支通过构建不会触发正式发布。

当前证据和未过项见[项目状态](../.agent/STATE.md)。这些检查需要在最终发行包上完成。

## 历史公开版的验证记录

Java 21 构建和 90 套 JUnit 测试通过，共 344 项，零失败、零跳过。明确传入新测试世界和合成 PCM 输出目录。`1.0.0-public.2` 与私有版的 54 个声场 Java 文件逐字节一致。

成品 Fabric 客户端用新世界和本地合成网页测试巨幕。四个朝向、跨块投影、视频裁切等共 30 个光学和浏览器点击点通过。越过遮挡墙的连续采样中，屏幕可见 50 帧，红色信号为 186；墙后 29 帧均为 0。Iris 1.8.8、Sodium 0.6.13 和本机现有光影测试配置复测遮挡，有画面 49 帧，墙后 29 帧无红屏信号。客户端进程正常退出。FIELD 检查覆盖 7 个方块、8 个物品、18 份主几何及 5 个别名。

合成中转在真实 Fabric 客户端收到七次本地请求，验证搜索降级、取链有无结果、歌单和歌词，未收到 Cookie 或解灰参数。真实账号登录、线上网易曲目、双机音响和其他光影组合仍待验收。
