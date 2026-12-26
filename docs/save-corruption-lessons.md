# 存档安全与升级验证

控制台负责一场演出，主世界的持久化曲库由所有维度共享。两者缺一都会造成错歌、空队列或设备失联。验证时还要检查地形，单看控制台能否打开无法确认区块完整。

## 先保护原件

- 正常退出客户端或停止服务器，确认进程已结束。在游戏目录之外保存整份世界及对应版本号。用副本排查，保留原件。模组不承担自动备份。
- 发现大片虚空、方块实体消失、保存报错或连续崩溃时，停止反复加载该世界。先在副本上用原版本检查，再从已知正常的备份恢复到另一个目录。
- 不拼接不同时间的 `region`、`entities`、`poi` 和 `data`，不在正式存档上尝试强制生成区块、清空曲库或改写区块状态。世界文件、客户端配置、浏览器缓存和完整日志留在本地。求助时只提供去掉用户名、路径、地址和临时令牌后的片段。

## 写盘期间的约束

历史实现的维护记录提到过两类问题。第一类是关服时仍在执行每秒同步和清理，客户端计时器又可能先于最后的保存退出。第二类是在 1.21.4 扩大区块写入范围后出现地形 section 全为空气的报告。这些是历史记录，新版本没有在玩家世界中重现这些破坏性操作。

| 位置 | 维护要求 |
| --- | --- |
| [MinecraftServerSaveMixin](../src/main/java/com/example/mixin/MinecraftServerSaveMixin.java) | 集成服的 `saveAll` 和 `save` 都强制 `flush=true`。独立服保留调用者的参数。1.21.4 退档可直接从 `shutdown` 进入 `save`，只检查 `saveAll` 会漏掉这条路径。 |
| [WorldSaveMutex](../src/main/java/com/example/util/WorldSaveMutex.java) | 两个保存入口共用可重入锁。允许同线程嵌套，阻止并发写。异常必须向外传递，并在 `finally` 中解除锁。 |
| [SaveSafety](../src/main/java/com/example/util/SaveSafety.java) | 保存窗口按嵌套深度配对。窗口内停止相关业务 tick 和服务端方块实体脏写。关服抑制保持到下一次启动。不要在后台回调中补一次无条件的脏写。 |
| [LoadedWorldAccess](../src/main/java/com/example/util/LoadedWorldAccess.java) | 只读已加载的完整区块。缺块时保留未知状态，避免因此删除配对或触发加载。不要改写原版 ProtoChunk 过滤条件。 |
| [WorldMusicLibraryState](../src/main/java/com/example/data/WorldMusicLibraryState.java) | 在常规保存中写回当前格式的曲库清理结果。保留曲目、收藏和队列引用的身份。不要因修复旧临时链接主动重写未知的未来格式。 |
| [版本适配](../ports/26.3/README.md) | 26.3 用对应的保存入口和命名空间文件。已存在但读不出的新曲库必须报告错误，不能悄悄退回旧文件覆盖它。维护公共源码与适配补丁。 |

关服日志中的 `shutdown EXIT` 由 `finally` 输出，单独看到这行不能证明写盘成功。集成服要在 `shutdown ENTER` 和 `shutdown EXIT` 之间找到 `save done flush=true` 和 `ok=true`。最外层 `world-save window OPEN` 与 `CLOSE` 需配对，检查同一次运行里有没有 `FAILED`、区块或数据写入失败、磁盘已满及异常退出。最后一定要重新启动并核对世界内容。

## 在隔离世界验证

先按[客户端环境说明](../verification/stagelink/linux.md)准备 `mc`、`lab`、`qa`、各版编译类路径和 `fixture.py` 生成的平坦测试世界。每个版本使用各自的世界和两个同版公开包。以下以 1.21.1 为例，交接包从 `01f8b916982f69834669e2f9ec941038182d4b04` 的单独检出构建。

```bash
version=1.21.1
old=/path/to/baseline-public.jar
new=/path/to/candidate-public.jar
python -B "$qa/linux_lab.py" --clients 1 -- python -B "$qa/persistence.py" \
  --mc "$mc" --version "$version" --cp "$lab/$version.cp" \
  --before "$old" --jar "$new" --fixture "$lab/worlds/$version/saves/probe" \
  --out "$lab/save-cycle-$version"
```

Windows 在准备好游戏、JDK 和 Rinku 后直接运行 `persistence.py`，省略 Linux 显示器包装。省略 `--before` 会在三次启动中使用同一个候选包，只覆盖自身重开。不要把这个结果当作旧版升级验证。可用 `--client-c1` 诊断启动很慢的环境，报告中单列该模式。

1. **写入**。临时实例只读取测试夹具的建世界信息。服务器放置设备、跨区块石质平台和高低两处标记，建立含重复条目的队列、两种曲库引用、灯光场景和四轨节目。使用交接包时，还会写入无效的合成临时链接。全程不访问该链接。
2. **升级**。新进程打开前一次的临时世界，检查设备参数、场景、节目和队列编号。清理过期的合成地址，保留曲目信息。修改控制台名称、总音量、音箱延时和节目长度。显式请求一次不带 flush 的保存，由探针检查集成服的实际参数。
3. **复开**。又一个新进程核对修改和地形。每次都检查四个区块内的基岩、泥土、草方块和平台，以及两个不同高度的标记。检查每次退出后的实际曲库文件及关服日志，避免只验证内存状态。

以 `persistence.json` 中 `verified=true`、三轮进程正常退出、所有保存窗口闭合、曲库合成链接在升级后消失、队列编号逐项不变为通过条件。原始日志只供本地排障。测试只在自己的临时目录中移动世界，不会写回夹具。它覆盖正常保存与重开，未模拟断电、损坏磁盘、跨游戏版本迁移或多人独立服同时编辑。

另用 `-PworldArchiveScanSaves` 指向隔离的 `saves` 目录运行各版 `test`，检查地形 region 的结构和可读性。线上 CI 的合成样本、实际客户端生成世界的只读扫描、上述三次启动各自回答不同问题，请分别记录结果。
