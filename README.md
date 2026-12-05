# MiningQwQ Speaker

[下载公开版](https://github.com/guangtw/MiningQwQSpeakerPublic/releases/tag/v1.0.0-public.2)

在 Minecraft 里搭建有空间声场的音乐现场。控制台管理世界曲库与播放队列，四类音箱提供距离衰减、遮挡和房间反射。网页巨幕可拼接，支持本地交互、舞台歌词及 B 站观看页同步。

需要 Minecraft Java 1.21.4、Java 21、Fabric Loader 0.16.10 或更新版本及 Fabric API 0.119.4+1.21.4。把发行 ZIP 中的普通模组 JAR 放进 `mods/`。Rinku 随模组提供，客户端首次打开时可能需要下载浏览器运行时。联机时服务器和客户端都安装同一公开版。

- 放置控制台和音箱后，设备归属最近的同世界控制台。空间声场由各客户端独立计算。
- 曲库支持 HTTP(S) 音频链接。控制台音源页可以切换到网易账号直连，用网易云音乐 App 扫码登录后搜索、导入歌单和播放。匿名中转可选，由管理员填写，初始为空。专用服配置位于 `config/miningqwq/netease_source_public.json`。
- 巨幕打开玩家选择的网页。参加联机时，客户端可能访问服务器同步的页面和媒体地址；网页服务按各自的条款和隐私规则工作。

用 `gradlew.bat build` 生成模组与源码 JAR。用 `python scripts/release/package.py build/libs/MiningQwQ-1.0.0-public.2.jar` 生成包含依赖源码及许可的发行 ZIP。设备模型可用 `python -B scripts/mq_field/build.py` 重建。

[第三方声明](THIRD_PARTY_NOTICES.md) · [发布来源审计](docs/public-release-audit.md)

26.3 开发分支已接入 Java 25、Fabric Loader 0.20.1、Fabric API 0.167.0+26.3 和 Rinku 3.0.5。构建命令、产物位置及版本适配约定见 [26.3 开发说明](ports/26.3/README.md)。
