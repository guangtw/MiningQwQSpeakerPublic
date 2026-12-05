# 仓库协作说明

- 新增游戏版本时，保留同一套声场和播放测试。1.21.1 声学子系统验证入口是 `gradlew.bat -p verification/acoustics-1.21.1 test`，完整模组当前仍以 1.21.4 为基线。固定输入的左右声道和混响发送参考值来自迁移前的 Private。

- 以 Java 21、Minecraft 1.21.4 和 Fabric 为基线。源码及资源统一使用 UTF-8。
- 服务端拥有世界曲库、播放队列、设备配对与阶段状态。客户端负责实际播放及渲染。
- 快编 `gradlew.bat compileJava -x test`。测试 `gradlew.bat test`，它会等 remapJar。用新测试世界验证存档和屏幕。
- 保存窗口抑制方块实体脏写，集成服保存强制 flush。区块观测只读取已载入区块，不能扩展 ProtoChunk 写入范围。音频设备关闭在后台执行。
- 项目状态和仍待验证的边界见 `.agent/STATE.md` 与 `docs/public-release-audit.md`。
