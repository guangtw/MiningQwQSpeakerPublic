# 三版公开包回归

在仓库根目录运行。使用 64 位 JDK 21、JDK 25、Python 3.10 以上和 Git。版本适配器调用名为 `python` 的解释器。先设置 `JAVA21_HOME` 与 `JAVA25_HOME`，两者均指向含 `bin` 的 JDK 安装目录。Gradle Wrapper 校验分发包摘要。首次执行会下载公开依赖，已预热的独立缓存可加 `--offline`。

## 日常改动

```bash
python -B -m unittest discover -s verification/ci
root="$(mktemp -d)"
python -B verification/ci/check.py --format-samples --out "$root/ci"
```

这个模式用临时 Anvil 文件验证读档器。两种目录布局各有四个含真实 NBT 区段和方块调色板的区块。覆盖负坐标、gzip、zlib、原始负载和外置 `.mcc`。这些文件没有 `level.dat`，不可在游戏中打开。结果标记为 `synthetic-anvil`。

共享 GitHub 运行器另加 `--maven-backoff`。只有 Gradle 解析依赖时收到 Maven Central 的 HTTP 429，才保留原日志、等待 60 秒、用相同参数重试该次 Gradle 调用一次。测试失败和编译错误直接报错。离线构建使用 `--offline`，两项互斥。

## 客户端生成的存档

按[客户端说明](../stagelink/README.md)分别创建三个可丢弃的平坦世界。每个 `saves` 目录只放专用的 `probe` 世界，避免扫描个人存档。三版目录应为 `$worlds/1.21.1/saves/probe`、`$worlds/1.21.4/saves/probe` 和 `$worlds/26.3/saves/probe`。

```bash
python -B verification/ci/check.py --saves-root "$worlds" --out "$root/worlds"
```

结果标记为 `isolated-saves`。脚本拒绝复用输出目录、跳过用例、混入其他存档或用链接重定向到其他世界。读档器只读取区域文件。要验证保存与退出时序，仍需客户端重复进出世界的测试。

## 判定与结果

- 默认依次构建 1.21.1、1.21.4、26.3，分别运行完整模组，另跑 1.21.1 的独立声学及材质注册和 26.3 的独立声学。用 `--edition 1.21.4` 可单测一版。只有同时运行三版才检查跨版一致性。
- 强制重新运行测试任务。解析 Gradle JUnit XML，核对总数、重复项、失败、错误、跳过以及关键回归用例。独立测试与整包覆盖有重叠，单列。检查成品包的标识、Minecraft 与 Java 依赖、Rinku 和放映页是否与源码一致。请用干净检出，避免多份历史包造成歧义。
- 两个独立工程共用[生产源码清单](../acoustics.sources)和[测试范围](../acoustics.tests)。检查三版整包中声场与性能模式的类名和测试方法名，再与各自独立套件逐项比较。`acousticCaseSha256` 记录排序后的测试标识摘要。1.21.1 通过 Knot 运行的材质注册单独列出。
- [声学对比](../listening/README.md)检查历史指纹、四组 PCM 和射线统计，保留未经增益归一化的 WAV。成功后输出 `verified.json` 与 `listening/metrics.json`。共享运行器的耗时仅供排查，不能证明实体声卡或大型演出的实时性。
- [工作流](../../.github/workflows/public-checks.yml)另跑 Python、JavaScript 和本机 Chromium + MediaMTX 验证。网页从本次 JAR 读取，服务器时间和游戏桥接由测试程序模拟。它不登录游戏，不上传世界、日志和制品，不发布版本。
- 三版 JAR 还会在各自 JDK 上运行[虚拟采集与释放](../stagelink/linux.md#虚拟话筒采集与释放)。使用临时 PulseAudio 空输出的监听源，检查合成信号和每次松键后的设备关闭。实体麦克风、驱动热插拔和外放回授另行验收。
- 出错时先看触发失败的任务及本地测试报告。外发资料只取脱敏统计，保留失败记录。不要通过降低阈值、更新旧参考值或复用成功截图修补报告。

`jarSha256` 校验整个文件。`contentsSha256` 另外按路径排序，对每项的 UTF-8 路径长度、路径和解压后内容的 SHA-256 汇总。分组包含字节码、内嵌依赖、元数据和其它资源。若文件摘要不同，先检查分组。内嵌依赖按整个嵌套 JAR 计算，重复 ZIP 条目会被拒绝。内容相同不能替代分发时的整包校验。
