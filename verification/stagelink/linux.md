# Linux 客户端实验室

本页面向有权使用相应 Minecraft 版本、已有 Fabric 客户端的维护者。测试只使用临时世界、离线测试用户名和合成音视频。无需填写账号或粘贴服务凭据。不要指定个人存档、日用浏览器目录或公网服务。以下命令在仓库根目录执行。

## 配置一次

准备 Git、Python 3.10 以上、JDK 21 和 JDK 25。Gradle Wrapper 自带。推荐 Linux x86_64、Node.js 22 或 24，测试目录预留数 GB 可用空间。JPEG、字体、声音和本地库需要对应版本的完整游戏资源。图形环境需要 Mesa、GLX、Vulkan ICD 和 JCEF 所需的系统库。Ubuntu / Debian 上的常用软件包如下。

```bash
sudo apt-get install xvfb xauth x11-utils pulseaudio pulseaudio-utils libasound2-plugins \
  mesa-vulkan-drivers libgl1-mesa-dri ffmpeg python3-venv
lab=$(mktemp -d)
qa="$PWD/verification/stagelink"
python3 -m venv "$lab/venv"
source "$lab/venv/bin/activate"
python -m pip install Pillow
npm ci --prefix "$qa" --ignore-scripts --no-audit --no-fund
"$qa"/node_modules/.bin/playwright install --with-deps chromium
python -B "$qa/linux_lab.py" --clients 3 --smoke
```

`linux_lab.py` 创建独立 Xvfb、Xauthority 和 48 kHz 双声道 PulseAudio 空输出，禁用 OpenAL 物理输出。它对每次运行分配独立显示，用零样本维持播放时钟。结束时关闭由本次创建的进程。容器没有回收孤儿进程的 init 时，两个命令行入口也会在 Linux 上尝试接管本次启动的孤儿子进程，在正常清理后回收退出状态。这不会向其它进程发信号。每个客户端另有独立 HOME、JCEF 配置和游戏工作目录。只使用模拟音频，不能据此评估实体话筒、声卡、AEC 回授或耳到耳延迟。用桌面 GPU 和真实声卡做人工验收时跳过此脚本。

| 游戏 | Loader | 本轮使用的 Fabric API | Java | 渲染 |
| --- | --- | --- | --- | --- |
| 1.21.1 | 0.18.6 | 0.116.8+1.21.1 | 21 | OpenGL |
| 1.21.4 | 0.19.1 | 0.119.4+1.21.4 | 21 | OpenGL |
| 26.3 | 0.20.1 | 0.167.0+26.3 | 25，迁移另需 21 | RenderPearl，本轮使用软件 Vulkan |

将以下路径换成本机安装位置。游戏根目录应有 `assets`、`libraries`、`versions`。支持启动器合并目录 `<版本>-Fabric <Loader>`，或 Fabric 安装程序创建的 `fabric-loader-<Loader>-<版本>` 加包含客户端 JAR 的同版本原版父目录。后者只接受对应版本的一级继承，不解析任意父路径。把对应的 `fabric-api-<发行号>+<游戏版本>.jar` 放入测试版本或测试根目录的 `mods`。只复制 Fabric API 和待测包，不加载其它日用模组。

首次正常启动相应公开包，等 Rinku 安装完毕再退出。设置 `STAGELINK_RINKU` 指向含 `jcef-v1/linux_amd64/2eb4ca2648bda91d1dfed81e9a37ba92e757aff9` 的 `rinku-libraries`，脚本会检查 `.complete`、发行清单和 `libcef.so`。只有这份原生运行库会复制到临时实例。不要把 JCEF、游戏资源、光影或其它下载的依赖提交进仓库。

```bash
export JAVA21_HOME=/path/to/jdk-21 JAVA25_HOME=/path/to/jdk-25
export STAGELINK_RINKU=/path/to/rinku-libraries
mc=/path/to/isolated-minecraft
relay=/path/to/mediamtx
```

## 生成隔离存档及客户端参数

`$lab` 与 `$qa` 沿用上面的临时目录和脚本目录。先从干净检出构建。以下命令也可以只执行其中一版。默认选择该版本输出目录中最新的公开包。每次应核对 JSON 的 `jarSha256`，有多个构建时向 `fixture.py` 和 `concert.py` 明确传入同一个 `--jar`。

```bash
set -e
for version in 1.21.1 1.21.4 26.3
do
  case "$version" in
    1.21.1) project=ports/1.21.1; wrapper=./gradlew; export JAVA_HOME="$JAVA21_HOME" ;;
    1.21.4) project=.; wrapper=./gradlew; export JAVA_HOME="$JAVA21_HOME" ;;
    26.3) project=ports/26.3; wrapper=./ports/26.3/gradlew; export JAVA_HOME="$JAVA25_HOME" ;;
  esac
  "$wrapper" -p "$project" assemble -I "$qa/classpath.gradle" \
     "-PstageLinkClasspath=$lab/$version.cp" stageLinkClasspath
  python -B "$qa/linux_lab.py" --clients 1 -- python -B "$qa/fixture.py" \
    --version "$version" --mc "$mc" --cp "$lab/$version.cp" --out "$lab/worlds/$version"
done
python -B verification/ci/check.py --saves-root "$lab/worlds" --out "$lab/build-checks"
```

`fixture.py` 使用实际客户端创建固定种子的平坦测试世界，退出后检查已保存地形。已有 `saves` 目录就拒绝覆盖。后续 `concert.py` 每场只取测试元数据和 26.3 所需的世界数据，在临时实例重建地形。公开持续集成使用的[合成 Anvil 样本](../ci/README.md)不能代替此步骤。

## 首帧回归

使用本地 MediaMTX 1.22.1 可执行文件，脚本会生成仅监听回环地址的临时配置和随机凭据。不要传入生产服务地址。先跑无探针场次，再独立跑诊断场次。

```bash
version=1.21.1
args=(--mc "$mc" --version "$version" --cp "$lab/$version.cp"
      --fixture "$lab/worlds/$version/saves/probe")
film=(--film --source show --relay "$relay" --clip-cache "$lab/clips")
python -B "$qa/linux_lab.py" -- python -B "$qa/concert.py" "${args[@]}" "${film[@]}" \
  --out "$lab/$version-first"
python -B "$qa/linux_lab.py" -- python -B "$qa/concert.py" "${args[@]}" "${film[@]}" \
  --sample-pixels --out "$lab/$version-probe"
```

每次用新目录。可再跑 `--observe-paint`，仅旁观合成片在 CEF 的绘制，不注入网页采样或读回 GPU。用 `--revoke-relay` 检查管理员关闭转播服务后主持页停止、席位与邀请消失、旧配置移除，且 MediaMTX 所有会话在游戏和转播服务退出前关闭。普通散场也必须单独跑。

将上述两次原始 JSON 连同各自目录里的截图保留在测试机上。用同一次构建生成的 `verified.json` [校对包摘要](../ci/README.md)，把失败的场次一同传入。命令会重读 PNG、按版本、网络模拟、JVM 和探针分组。输出只含白名单字段。任一场未完整通过，写入汇总后退出码为 1。超时到连原始报告都没有产生的场次需要另外记录。

```bash
python -B "$qa/film_report.py" --build "$lab/ci/verified.json" --out "$lab/film-summary.json" \
  "$lab/$version-first/$version.json" "$lab/$version-probe/$version.json"
```

四核云主机上同时渲染两个游戏、JCEF 和 Chromium 时可能出现严重调度延迟。避免同时编译或压测。资源受限时另跑 `--client-c1`，只为游戏 JVM 添加 `-XX:TieredStopAtLevel=1`。保留默认编译策略的对照，禁止把两种配置合并成一个通过率。通过环境变量 `STAGELINK_TRACE=1` 可在合成时间轴测试的主持端观察定位次数、当前时间、丢帧和音轨能量。跟踪会改变时序，另开目录。

## 检查缓存起播与音箱热调

在常规双人曲库测试的参数中加上 `--check-clock`。同一台控制台、同一只环绕音箱，首次播放中由房主发出 37 ms 和左声道设置，缓存重播后改为 61 ms 和右声道。两轮操作都要求两端在同一个播放会话上前进至少 600 ms，方块实体和声场快照均收到新参数。切歌后应各有且只有两个主时钟开播记录，缓存曲目的 `seekBaseMs` 应为零。首次加入可能已经晚于节目起点，这时保留真实追帧量。本项验证解码器与参数发布，声卡送达时刻需独立测量。

用 `--check-clock --inband only --stall-relay` 增加一次确定的服务端停顿。仅在隔离的游戏中转音乐场次启用。测试模组在两首歌均传输后让集成服线程停顿 650 ms，两个游戏客户端仍正常运行。检查 `serverStallMs`、`relayWindowArrivals` 和 `retainedTransfers`。一个 20 tick 窗口内两个原会话必须合计接收超过 48 个顺序分片且保持原身份。没有形成足量积压同样判失败。原来的预取时间、文件校验、未授权接收和缓存重播断言全部保留。

## 虚拟话筒采集与释放

以下命令单独运行公开包的 Java Sound 采集代码。需要 Linux、ALSA 的 Pulse 插件、PulseAudio 命令行工具，以及能枚举 ALSA 默认设备的 OpenJDK。选择刚构建的三个 JAR，确保每个通配符只匹配一个文件。

```bash
python -B "$qa/virtual_mic.py" --jar build/minecraft-1.21.1/libs/*public.jar --jdk "$JAVA21_HOME"
python -B "$qa/virtual_mic.py" --jar build/libs/*public.1.jar --jdk "$JAVA21_HOME"
python -B "$qa/virtual_mic.py" --jar build/minecraft-26.3/libs/*public.jar --jdk "$JAVA25_HOME"
```

脚本另起仅有一个空输出的私有 PulseAudio 服务，使测试进程的 ALSA 默认设备只指向它的监听源。没有该设备时直接失败。向空输出播放 550 Hz 合成音，三次开启采集，每次至少 20 个 20 ms 单声道帧中目标频率能量超过 95%。松键后计量归零且停止发包。每次都在 JVM 运行中核对已无读取端，再允许下一次开启或退出。只输出计数和包摘要。它单独覆盖采集、门限和释放。`--mics` 的三人场次另行测试编码、传输、混音、追光和闪避。实体设备切换、驱动热插拔和扬声器回授需要在现场验证。

## 其它入口

- 去掉 `"${film[@]}"`，改用[场景表](README.md)中的参数。控制台用 `--clients 1`，三人话筒及歌曲接力用 `--clients 3`。普通音乐共听不用附加模式。对象存储模拟需要 `botocore`。
- 投放标签页需要完整 Chromium。可执行 `export STAGELINK_CHROMIUM="$(cd "$qa" && node -p "require('playwright').chromium.executablePath()")"`。脚本只选隔离浏览器中具有唯一标题的测试页。
- 仅验证网页及回环转播时无需 Minecraft。运行 `python -B "$qa/local_relay.py" "$relay" --opening --jar "$jar" --clip-cache "$lab/clips"`。缓存只存合成片，首轮生成后按配方和校验和复用。不传 `--jar` 时读当前源码。改用 `--count 100` 做传输扇出，只有模拟接收器，没有 100 名玩家、游戏渲染或服务端席位协商。
- 本地强制 TURN 用下方生成的 `$lab/turn/turnqa` 配合 `--film --turn "$lab/turn/turnqa"`。只允许回环地址。它不能证明不同 NAT、校园网或公网覆盖。

```bash
mkdir "$lab/turn"
cp "$qa/turn.go.in" "$lab/turn/main.go"
(cd "$lab/turn" && go mod init local/turnqa && go get github.com/pion/turn/v5@v5.1.4 && go build -o turnqa .)
```

仅保存脱敏后的统计。游戏日志、命令参数文件、测试世界、网络协商、缓存、客户端标识、私有路径、配置和浏览器数据均留在隔离目录。正式硬件及网络验收另见[维护清单](../../docs/maintenance.md)。

## 取消、缓存、控制台与灯阵

以下命令沿用上面的变量。切换版本时同步更新 `args`、`version` 和编译类路径。每次选择新的输出目录。

```bash
one=(python -B "$qa/linux_lab.py" --clients 1 -- python -B)
"${one[@]}" "$qa/lifecycle.py" --mc "$mc" --version "$version" --cp "$lab/$version.cp" \
    --count 16 --out "$lab/$version-close"
"${one[@]}" "$qa/concert.py" "${args[@]}" --console 640x480@2 --out "$lab/$version-desk"
"${one[@]}" "$qa/concert.py" "${args[@]}" --lamp-bank 128 --out "$lab/$version-grid"
python -B "$qa/linux_lab.py" --clients 2 -- python -B "$qa/concert.py" "${args[@]}" \
    --repair-cache --out "$lab/$version-cache"
```

- `lifecycle.py` 在标题界面测试创建后立即取消。旧版可能导致整个测试 JVM 退出。仅在隔离实例运行。接受条件包括至少一次未就绪和待创建的浏览器、重复关闭不产生信令、全部实例从原生集合移除、触发关闭回调、Rinku 清理渲染资源、JVM 正常退出。仅测试模组反射读取随包 Rinku 的内部状态。升级库时先核对字段和语义。故障转中转另跑两客户端 `--inband fallback`。
- `--repair-cache` 在拒绝接收后，仅在临时客户端目录内放入首曲截断文件和有正确头部但内容已损坏的下一曲。授权后要求归档及预取都恢复到完整摘要，且没有残留的下载临时文件。
- `--console` 检查键盘、弹层、停止后立即编辑、慢速拖动、取消和冲突保护。用 `--help` 查看尺寸组合。窗口尺寸和 GUI 缩放都写在选项中。实机还要分别检查中文字体、长文本、按键重复和无障碍导航。
- `--lamp-bank` 可选 16、64、128、256 或 512。固定视点，等全部灯的客户端状态与目标一致后，每档预热 3 秒，记录 120 个连续世界渲染间隔和亮灭截图，保留尖峰。启动和方块搭建不计入窗口。比较均值、中位数、P95、P99、最大值及截图，单独记录 JVM 参数和图形栈。亮度变化只说明有可见输出，不能据此认定画质合格或达到特定帧率。
- 放映的 `openingMs` 以观众首次看到邀请为零点。转播的 `videoOffer`、`videoSent`、`videoAnswer`、`videoTrack` 和 `refresh` 分别对应本地桥接收到视频提议、请求交给游戏网络、应答交给网页、网页报告视频轨和首次请求关键帧。只记录本地时间。轨道已建立、视频回调、CEF 绘制、世界渲染接手及最终屏幕出现可见内容须分别判断。
- 只有 `--sample-pixels` 诊断场次会附加 `videoReceiver`。每次收到视频应答并调用 `setRemoteDescription` 时重新计时。依次观察 ICE、DTLS、帧接收和提交合成。浏览器不支持某项时记录 -1。解码耗时独立记录，接收抖动缓冲时间是累计值，结合放出的帧数判断。主持端 `STAGELINK_TRACE=1` 的 `Fixture encoder` 输出关键帧请求前后编码计数，时间相对本机发布或恢复标记。只在一次性测试页观察，跨进程时间仅供定位。
- 省流恢复另看 `resumeMs`。从恢复指令起，检查本轮 WHEP 应答、浏览器视频回调、CEF 绘制、世界渲染交接都早于原截图。短暂停且只启用本地 ICE 时，网页可将一份未交换的本地提议交给回环桥接。最多保留两秒的发送资格，三秒后关闭未用的浏览器连接。只有恢复时才会发送，`videoOffer` 和 `videoSent` 可能同为 0。测试过程中不要把机器或公网凭据写入采样报告。
- 独立网页检查在恢复时注入一次上一轮应答，要求只有一个新视频订阅、450 毫秒内出现新色带、之后仍有运动和伴音。可分别添加 `--media-path delay`、`--media-path loss`，只扰动这次回环转播的 UDP 数据报。它们不模拟公网 NAT、TCP 游戏信令或不同设备时钟。
