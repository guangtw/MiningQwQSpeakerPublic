# 第三方声明 / Third-Party Notices

项目自有源文件使用根目录的 MIT 许可。下列库按各自的条款提供。源码分类器与二进制制品对应，可在发行 ZIP 的 `upstream-sources/` 查找。`scripts/release/upstream-sources.json` 记录下载地址和 SHA-256。LGPL 库作为独立的 Fabric 嵌套 JAR 被加载，未合并到项目类中，可用同接口、同模组 ID 的构件替换。`licenses/` 收录相关通用许可文本，嵌套包及其源文件保留上游自带的声明。

| 构件 | 用途与许可依据 |
| --- | --- |
| [Rinku 3.0.4](https://github.com/Keksuccino/Rinku) | Keksuccino，以及 MCEF 的 ds58 和其他贡献者。Chromium 屏幕、输入、视频和音频，LGPL-2.1-or-later。精确的 1.21.1 Fabric 制品含 `LICENSE_Rinku` 和 JCEF 声明，1.21.4 是本模组的实测配置。JCEF 原生运行时由 Rinku 从上游取得。 |
| [JCEF](https://github.com/Keksuccino/jcef-rinku) | Rinku 中含 JCEF Java 桥接，BSD 风格许可证保留于嵌套 JAR 的 `META-INF/licenses/jcef/LICENSE.txt`。Rinku 源码附件也含对应 JCEF Java 源码。 |
| [MixinExtras 0.4.1](https://github.com/LlamaLad7/MixinExtras) | Fabric 注入辅助，MIT，嵌套包自带 `LICENSE_MixinExtras`。 |
| [Soundlibs](https://github.com/pdudits/soundlibs) | `mp3spi` 1.9.5.4、`jlayer` 1.0.1.4、`tritonus-share` 0.3.7.4。JavaZoom、Tritonus 作者及项目贡献者，LGPL。历史版权声明也位于源文件头。 |
| [jFLAC 1.5.2](https://central.sonatype.com/artifact/org.jflac/jflac-parent/1.5.2) | jFLAC 项目和 Josh Coalson。FLAC 解码，LGPL-2.1。部分 JavaSound SPI 文件使用 Apache-2.0。 |
| [JavaSound AAC 0.9.8](https://central.sonatype.com/artifact/com.tianscar.javasound/javasound-aac/0.9.8) | Tianscar 发布的 AAC/MP4 解码库，构件声明 Apache-2.0。所含 JAAD 文件有 in-somnia 等作者的 LGPL 声明，按源文件区分并保留。 |
| [JavaSound ResourceLoader 0.1.3](https://central.sonatype.com/artifact/com.tianscar.javasound/javasound-resloader/0.1.3) | Karstian Lee，JavaSound 扩展 SPI。发布构件声明 MIT。 |
| [ZXing 3.5.3](https://github.com/zxing/zxing/tree/zxing-3.5.3) | ZXing 作者，二维码编码，Apache-2.0。 |
| [ICU4J](https://github.com/unicode-org/icu) | Minecraft 自带的 ICU4J 为曲库提供拼音搜索。本模组没有附带其二进制文件。 |
| [Fabric](https://fabricmc.net/) 与 [Gradle](https://gradle.org/) | Fabric Loader、Fabric API、Loom、Yarn 与 Gradle Wrapper 提供运行和构建工具。Fabric 与 Minecraft 须在正常游戏安装中获取。 |

## 参考关系

Minecraft 26.3 构建使用 Rinku 3.0.5、其固定的 JCEF 源码与内嵌的 MixinExtras 0.5.4。音源所需的 Apache HttpClient 4.5.14、HttpCore 4.4.16、Commons Logging 1.2 以独立嵌套 JAR 随包提供，各自保留 Apache-2.0 许可和相关声明。26.3 公开发行 ZIP 的完整源码地址、Rinku 和 JCEF 的 Git 提交及 SHA-256 见 [26.3 源码清单](scripts/release/upstream-sources-26.3.json)。

- 网易协议和音质策略曾参考 [Mineradio Bridge](https://addons.mozilla.org/en-US/firefox/addon/mineradio-bridge/) 与 [NeteaseCloudMusicApi](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/LICENSE)。Bridge 作者发布的 1.4.2 标记为 MIT。旧 1.3.1 ZIP 的许可依据详见来源审计。此项目独立于两者。
- 舞台歌词的旧稿曾参考 [Mineradio 桌面版](https://github.com/oirge/Mineradio/blob/v1.3.1/LICENSE)。发行树使用后续独立实现的歌词解析及页面。
- 巨幕设计曾查阅 [WebDisplays](https://github.com/Montoyo/WebDisplays)。早期世界贴图适配参考了 [WaterFrames](https://github.com/SrRapero720/waterframes/) 的渲染方式。当前渲染层直接使用 Minecraft 的缓冲与渲染阶段，引用的是 Rinku 浏览器纹理。
- 声场的公开技术参考包括 [Channel](https://github.com/USS-Shenzhou/Channel/tree/c1b882d0a5135229d5fec8ed562f48e9f7b1e483) 的发送曲线、[OpenAL Soft EFX](https://github.com/kcat/openal-soft/blob/master/include/AL/efx-presets.h) 的 CAVE、CONCERTHALL、HANGAR 预设参数，以及 [Steam Audio](https://valvesoftware.github.io/steam-audio/doc/capi/simulation.html) 的混响时间尺度。三者均不作为本模组依赖项。
