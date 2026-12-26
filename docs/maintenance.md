# 公开版维护与回归

交接点为 `codex/stagelink-cloud-test` 的 `01f8b916982f69834669e2f9ec941038182d4b04`。查看[本轮状态和路线图](../.agent/STATE.md)与[公开版来源审计](public-release-audit.md)。诊断时要记下实际测试包的 SHA-256，同一版本号可能对应多次本地构建。

## 从故障回到代码

| 现象 | 先查哪一侧 | 状态和数据经过哪里 |
| --- | --- | --- |
| 两人看到不同的队列、配对或开播进度 | 服务器主线程 | 控制台包经 `ConsoleAccessControl` 校验，再到 `MusicConsoleBlockEntity`、`ConsolePlaybackQueue`、`WorldMusicLibraryService`。检查 `SpeakerConsoleBinder` 选台及 `ConcertAudioManager` 的起播时间 |
| 切维度后继续响，晚加入没有声音 | 客户端世界切换、音频线程 | `ClientConcertAudioManager` 的共享会话与音箱挂接、当前世界及播放代次，接着看 `SoundfieldMixCoordinator` 中声源的所属控制台和排队时长 |
| 遮挡不自然、回声位置错误或多箱失衡 | 客户端世界线程和混音线程分开查 | `WorldProbe` 取已加载几何，`ListenerPathTracer` 追踪射线，`DirectPathSolver`、`WallReturnSolver`、`TracedDecay` 求直达、反射与衰减。通过 `ParameterBank` 把快照交给 `SoundfieldRenderer` 和 `SoundfieldPipeline` |
| 本地歌曲只在一台机器响 | 曲库、授权、传输和本地缓存分别查 | `StageDirectory` 管理会话及可用分享者，`StageClient`、`StagePeer`、`AssetTransfers` 执行传输，`AssetStore` 校验内容后提交缓存。云存储走 `StorageDirectory`，游戏通道受 `RelayBudget` 限制 |
| 有伴音但屏幕黑、复看时卡住 | 先核对时间轴，再逐段检查媒体 | `ShowDirectory` → `ScreeningDirectory` → `ScreeningClient` → 本地 `ScreeningBridge`。浏览器 `host.js` 上行，`viewer.js` 解码，`stereo.js` 交给 `ScreeningAudio`。图像由 Rinku 上传，`StagePresentationDelay` 对齐音频队列，`WebScreenBlockEntityRenderer` 绘制拼接单元 |
| 话筒回授、延迟、串台或撤销后仍有声音 | 对照发言权、采集线程和混音会话 | `MicDirectory` 决定授权和路由，`MicClient`、`MicInput`、`MicPipe` 处理输入和传输。检查 `SpeakerEcho` 播放参考、`VoiceDenoiser`、`MicDucking` 和电平。合成输入不能证明实体声卡的回授表现 |
| 灯阵顺序错误、光束穿墙或模型丢失 | 分清编组、运动、几何和图形后端 | `LampDesk`、`LampEditPacket`、`StageLampEntity` 和 `LightCue` 管目标与动作。`client/render/field` 管模型、层级、安装和光束。26.3 另查对应的渲染提取和后端适配 |
| 定位、倒回或结束后状态错误 | 对照服务器时间、节目版本和各轨道状态 | `ShowTimeline.Program` 保存编排，`ShowDirectory` 维护运行中的演出，`StageClock`、`ShowClient` 对齐本机。分别核对歌曲偏移、灯具快照、放映动作和话筒推子。不得以任一客户端的就绪信号改写全场时间 |

## 放映诊断

- 邀请弹出、用户接受和服务器分配席位是三个不同事件。连接前不得把点击邀请当作已经有媒体。
- WHIP 负责主持人上行，WHEP 的音频、视频可分别订阅。转播服务凭据和会话删除地址只由服务端处理。接收端省流关闭视频时，音频应继续，恢复后要检查新的订阅。
- 跟随时间轴的本地文件在场外保持音视频内容关闭。`hold` 允许传当前定格画面，伴音仍静音。`play` 使用权威位置与时间戳。不能通过提前播放文件来预热首帧。
- WebRTC 已连接、收到视频轨、浏览器提交帧、Rinku 已有纹理、纹理含片源像素、世界画面已显示是不同条件。浏览器回调可能来自待场时的黑色帧。只有合成测试片可以使用色带作判断，正式版不得分析用户画面来猜测黑场是否正常。
- 对比时保留原场次和截图时点，另跑一次带诊断的场次。GPU 读回可能影响帧时间。步骤、采样定义、颜色门槛见[联机验证](../verification/stagelink/README.md)。

## 修改约束

1. 共享逻辑和网页资源改在根目录 `src`。1.21.1 用 `ports/1.21.1/prepare.py` 及补丁。26.3 用 Java 21 迁移映射、Java 25 编译，差异留在 `ports/26.3`。检查生成结果，但所有修复都要能从干净检出重建。
2. 服务器拥有世界曲库、队列、配对和演出控制权。运行时席位、授权、凭据、临时媒体 URL 和设备选择不写入节目。新增网络消息检查旧枚举顺序、长度、权限、生命周期和总预算。
3. 世界读取只在所属线程进行，不强制载入区块。保存窗口保留脏写抑制，集成服保存保留 flush，不扩大 ProtoChunk 写入范围。退出和断线要实测重开。
4. 混音回调不读世界，不做设备关闭和网络 I/O。设备关闭在后台完成。所有图形资源在渲染线程释放，换画面来源、停播、断线和退出世界均需检查。
5. 新调音同时提供兼容路径指纹、同源对照试听、峰值、尾声、定位和成本。场景名称只用作测试标签。不得用标签切换混响参数。
6. 只提交可公开的源码、说明和脱敏统计。禁止提交测试世界、原始日志、Rinku 缓存、网络协商文本、真实录音、浏览器配置和第三方运行包。发布前复核[服主配置](self-hosting.md)中的默认关闭项。

## 发版前的人工检查

- [ ] 在三个版本的新世界和可丢弃的旧世界副本中测试建台、跨维度、卸载、保存、退出及重开。核对旧 ID、队列和设备配对。
- [ ] 复跑全部自动测试与真实客户端关键路径。确认断网、换席、授权撤回、迟到、暂停、定位、倒回、继续、散场和主持人退出不残留流或缓存临时文件。
- [ ] 在实体 GPU 上分别测原版、Sodium、Iris 和有授权的光影。对照近景与远景、动态阴影、遮挡和明暗环境。在相同相机轨迹下记录设备数、显存、帧时间中位数及第 95、99 百分位，重复进退世界。
- [ ] 测低分辨率与多档 GUI 缩放，检查中文、长歌名、输入法、滚动、焦点、弹窗、误触防护和四轨拖动。鼠标与键盘都要能返回上一步。
- [ ] 以真实声卡、话筒和扬声器测多路回授、削波、延迟、设备热插拔和长时听感。另用经授权的不同网络做跨 NAT、校园网、TURN、对象存储和真实多人验证。
- [ ] 对照各包摘要、版本号、许可证、来源、更新说明和未验证边界。单独确认合并与正式发布权限。
