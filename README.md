# MiningQwQ Speaker

在 Minecraft 里搭建有空间声场的音乐现场。控制台管理世界曲库与播放队列，四类音箱提供距离衰减、遮挡和房间反射。网页巨幕可拼接，支持本地交互、舞台歌词及 B 站观看页同步。

| Minecraft Java 版 | 模组下载 | 运行环境 |
| --- | --- | --- |
| 26.3 | [1.0.1-alpha.5 开发版](https://github.com/guangtw/MiningQwQSpeakerPublic/releases/tag/v1.0.1-alpha.5-mc26.3) | Java 25，Fabric Loader 0.20.1 或更新，Fabric API 0.167.0+26.3 或更新的 26.3 构建 |
| 1.21.4 | [1.0.0-public.2](https://github.com/guangtw/MiningQwQSpeakerPublic/releases/tag/v1.0.0-public.2) | Java 21，Fabric Loader 0.16.10 或更新，Fabric API 0.119.4+1.21.4 |

开发构建新增 [FIELD 话筒、接收机和调音台](docs/microphones.md)，支持四路现场扩声。请使用同一批构建联机。上方已发布版本尚未包含此功能。

当前源码候选为 [1.21.1](ports/1.21.1/README.md) 的 `1.0.1-alpha.1-mc1.21.1-public`、1.21.4 的 `1.0.1-public.1` 和 26.3 的 `1.0.1-alpha.6`。上表保留已发布版本。候选中的舞台灯、声场变化和兼容选项见[试听与搭建说明](docs/stage-and-acoustics.md)。

从对应版本的发布页下载模组 JAR，放进该实例的 `mods/` 文件夹。升级时只保留一份启用的 MiningQwQ Speaker JAR。Rinku 随模组提供，客户端首次打开时可能需要下载浏览器运行时。联机时服务器和客户端都安装同一公开版。

- 放置控制台和音箱后，设备归属最近的同世界控制台。空间声场由各客户端独立计算。
- [StageLink 共听与同屏](docs/stagelink.md)支持已授权听众之间接力分享歌曲、本地视频和浏览器标签页投放。可选服务见[服主指南](docs/self-hosting.md)。
- [演出时间轴](docs/show.md)可以同时编排音乐、灯光、视频和话筒推子。[现场话筒](docs/microphones.md)提供手持麦、立麦、四路接收机和调音台。
- 曲库支持 HTTP(S) 音频链接。控制台音源页可以切换到网易账号直连，用网易云音乐 App 扫码登录后搜索、导入歌单和播放。匿名中转可选，由管理员填写，初始为空。专用服配置位于 `config/miningqwq/netease_source_public.json`。
- **账号曲目共享默认关闭**。在「设置 → 高级音源 → 账号共享」确认后，服务器可在本次连接中请求临时播放链接并发给其他玩家。请先看[授权范围与撤回](docs/stagelink.md#账号曲目共享)。
- 巨幕打开玩家选择的网页。参加联机时，客户端可能访问服务器同步的页面和媒体地址。网页服务按各自的条款和隐私规则工作。

1.21.4 用 `gradlew.bat build` 生成模组与源码 JAR。用 `python scripts/release/package.py build/libs/MiningQwQ-1.0.1-public.1.jar` 生成包含依赖源码及许可的发行 ZIP。设备模型可用 `python -B scripts/mq_field/build.py` 重建。

## 云端测试开发版

[开发状态](.agent/STATE.md) · [路线图](docs/roadmap.md) · [维护与回归](docs/maintenance.md) · [三版构建与校验](verification/ci/README.md) · [Linux 双客户端验证](verification/stagelink/linux.md)

在仓库根目录执行对应版本的命令。Linux 环境需要 Git、Python 3.10 以上（命令名 `python`）及对应的 JDK。将 `JAVA21_HOME` 和 `JAVA25_HOME` 分别设为 JDK 安装目录并导出。仅测 1.21.x 时只需 JDK 21。首次构建需要联网下载 Gradle、游戏和模组依赖。

```sh
# 1.21.4
JAVA_HOME="$JAVA21_HOME" ./gradlew test
# 1.21.1
JAVA_HOME="$JAVA21_HOME" ./gradlew -p ports/1.21.1 test
# 26.3 还会调用 JDK 21 迁移共享源码
JAVA_HOME="$JAVA25_HOME" ./ports/26.3/gradlew -p ports/26.3 build acousticParity
```

三个版本的模组依次在 `build/libs/`、`build/minecraft-1.21.1/libs/`、`build/minecraft-26.3/libs/`。请选取与游戏版本匹配的 JAR，排除 `-sources.jar`。未指定 `-PworldArchiveScanSaves` 时会跳过真实存档扫描。联机实测另见[复现步骤与已知问题](verification/stagelink/README.md)，其中 1.21.1 的转播与时间轴组合曾出现开场黑帧。

[26.3 源码和构建说明](ports/26.3/README.md) · [第三方声明](THIRD_PARTY_NOTICES.md) · [发布来源审计](docs/public-release-audit.md)
