# 可复现的声场试听

四段使用同一条合成乐句、一个位于 `(-2, 0, 7)` 的声源、原点处的听者和相同的增益。每段 6.5 秒，前 4 秒有声音，接着给反射和尾音留 2.5 秒。习惯大音量监听时，请先调低设备音量。合并版保留原始相对电平。

| 开始 | 文件 | 射线可碰到的表面 |
| --- | --- | --- |
| 0 秒 | `open.wav` | 听者下方两格的一块 256 × 256 砖地，无侧墙或顶棚 |
| 6.5 秒 | `hall.wav` | 18 × 10 × 28 格的封闭砖厅 |
| 13 秒 | `rock.wav` | 30 × 19 × 46 格深板岩腔体，四块错落的侧壁和顶板突出物 |
| 19.5 秒 | `lined.wav` | 与砖厅相同的几何，所有表面换成白色羊毛 |

`GeometryListeningTest` 只提供有限平面交点和可见性，场景名字只决定导出文件名。材质来自 `MaterialTable`，由正式的 `ListenerPathTracer`、`DirectPathSolver.tracedSend`、`WallReturnSolver`、`SoundfieldRenderer` 求出反射和立体声输出。没有给房间写入预设的衰减时间。它是可重复的合成几何测试，不能证明游戏分块加载、真实设备响应或人的听感。

## 导出

在仓库根目录使用已配置 JDK 21 和 JDK 25 的环境。每次选择新的目录，并确保 Gradle 重新执行声音测试。此处只运行三个测试类，不依赖个人存档。

```bash
export JAVA_HOME="$JAVA21_HOME"
capture="$(mktemp -d)"
MQ_AUDIO_CAPTURE="$capture/1.21.1" ./gradlew -p ports/1.21.1 test --rerun \
  --tests '*.GeometryListeningTest' --tests '*.ConcertListeningFixtureTest' --tests '*.SpeakerAlignmentTest'
MQ_AUDIO_CAPTURE="$capture/1.21.4" ./gradlew test --rerun \
  --tests '*.GeometryListeningTest' --tests '*.ConcertListeningFixtureTest' --tests '*.SpeakerAlignmentTest'
JAVA_HOME="$JAVA25_HOME" MQ_AUDIO_CAPTURE="$capture/26.3" \
  ./ports/26.3/gradlew -p ports/26.3 acousticParity --rerun \
  --tests '*.GeometryListeningTest' --tests '*.ConcertListeningFixtureTest' --tests '*.SpeakerAlignmentTest'
python3 verification/listening/compare.py "$capture/1.21.1" "$capture/1.21.4" "$capture/26.3" \
  --out "$capture/listen"
```

脚本只用 Python 标准库。它逐字节比对三版的四个场景，核对历史 `concert.pcm` 的 SHA-256，并回读 48 kHz、16 位立体声 WAV。每个目录的导出次序与 `metrics.json` 的 `captures` 顺序一致。单独提供一个目录也能试听。历史文件和旧测试继续使用原指纹。

- `programRmsDbfs` 取前 4 秒，`tailRmsDbfs` 取 4.35 秒到结尾。精确量化为全零的窗口记作 `null`，不能读成 0 dBFS。
- `trace.tailEnergy` 是量化前同一尾音窗口内左右声道平方和。`trace.rt60Sec` 是追踪模型的估计值。该乐句没有提供实测脉冲响应。
- `stereoCosine` 为左右声道零延时归一化内积。不能单独用它判断定位质量。
- `timings512Frames` 来自旧的回调基准，每块 512 帧，48 kHz 下预算约 10.67 毫秒。比较时保持机器、JVM、负载一致，避免和多客户端验证同时运行。JIT、系统调度及共享云机负载都会影响尾延迟。

## 音箱时间校准

`alignment.wav` 是另一个独立短例。48 kHz、双声道、2.5 秒、440 Hz。声源不动，初始手动延迟 37 ms，1.25 秒时改成零。使用正式的 `ConcertFieldRenderer`，不向混响总线送音。水平正中两个耳朵共享一个采样的因果延迟。首个输出样本的零基下标应为 1777，等于 1776 个手动延迟采样加 1。基于浮点输出判断极小信号，另报量化为 S16 后第一个非零样本的位置，两者可能不同。

`metrics.json` 中 `alignment` 的两个频率来自左声道第 0.25 至 1.25 秒和第 1.5 至 2.5 秒的过零点。切换的 25 ms 内可能出现相关信号相消，测试只要求固定读头、权重和为一、拖动期间增益有界、切换后音高稳定，不声称任意相位都能无损切换。三版及独立声学工程按字节比对这一新样本。`concert.pcm` 仍用原指纹。
