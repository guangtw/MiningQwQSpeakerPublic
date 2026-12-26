# Minecraft 26.3

## 1.0.1-alpha.6 本地候选

加入 MQ/FIELD 舞台射灯、分支桁架和按射线返回能量驱动的混响。包含播放会话、存档、巨幕拆分、输入草稿和资源回收等修复。[搭建与试听说明](../../docs/stage-and-acoustics.md)包含回退选项。下方为此前版本记录。

## 1.0.1-alpha.5 退档停播

修复了开启 Iris 光影并看过音箱后，退出存档回到菜单仍可能继续播放的问题。旧版在网络线程处理断开时尝试释放音箱的 OpenGL 资源，可能打断后续停播通知。新版在客户端渲染线程回收这些资源，继续复用 alpha.4 的完整音箱网格。

公开版已在 Iris 1.11.7、Sodium 0.9.2 与 iterationRP 0.8.31 下实测。播放时断线回菜单后，声卡和播放管线均已关闭，音箱缓存也已释放。重进同一存档可以重新播放，正常保存退出也能停声。

## 1.0.1-alpha.4 光影下的音箱帧率

开启 Iris 光影时，世界中放置的音箱在主画面和阴影通道复用原模型的 GPU 顶点。网罩、振盆、铭牌及近中远三档沿用原有资源。光照或位置变化时，GPU 更新当前帧需要的顶点属性。

加速路径已适配 Iris 1.11.7，要求驱动支持 OpenGL 计算着色器与着色器存储缓冲扩展。其他 Iris 版本和缺少这些能力的驱动继续使用兼容渲染路径。使用 PCL 的 26.3 实例时，已验证的组合为 Fabric API 0.169.0+26.3、Sodium 0.9.2 和 Iris 1.11.7。

在 RTX 4070 Laptop、1280×720、iterationRP 0.8.31 上，正对九台环绕音箱的世界渲染中位数从 31.90 降到 3.97 毫秒，同机位背对从 3.81 降到 3.51 毫秒。连续横移时从 21.19 降到 4.76 毫秒。四类箱体的地面阴影与上版轮廓重合度为 99.75%。

## 1.0.1-alpha.3 光影兼容修复

Iris 开启光影时，旧版在绘制手持音箱或巨幕阴影时可能报 `Missing elements in vertex`。本版为这些模型补齐法线与纹理坐标。在 Fabric Loader 0.20.1、Fabric API 0.169.0+26.3、Iris 1.11.7 和 Sodium 0.9.2 上，已用 iterationRP 0.8.9 和 0.8.31 验证六种手持设备、世界设备和游戏内重新开启光影。公开版 367 项自动测试全部通过。

## 从源码构建

从仓库根目录运行以下命令。需要 Python 3、Git、JDK 21 与 JDK 25。将 `JAVA21_HOME` 和 `JAVA25_HOME` 设为对应 JDK 路径，在当前终端将 `JAVA_HOME` 设为 `JAVA25_HOME`。

```powershell
.\ports\26.3\gradlew.bat -p ports/26.3 build acousticParity
$version = (Get-Content ports/26.3/version.txt).Trim()
python scripts/release/package.py "build/minecraft-26.3/libs/MiningQwQ-$version-mc26.3-public.jar"
```

安装 `build/minecraft-26.3/libs/` 中以 `-mc26.3-public.jar` 结尾的文件，与 26.3 对应的 Fabric API 一起放进客户端和服务端。Gradle 的 `runClient` 和 `runServer` 分别使用此目标独立的开发目录。公开分发 ZIP 同时包含源码、依赖源码与许可。

## 以后怎样更新

公共功能和声学算法在原源码中维护。构建先按发行版的 Gradle source set 选源，在 Java 21 下通过 Loom 把 Yarn 名称迁移到 Mojang 官方名称，再在 Java 25 下应用 `patches/` 中的游戏 API 变更，编译 26.3 源码。对整类改写的渲染和输入功能使用 `src/main/java` 中的专用实现。修改基础源码后，如果补丁的上下文失效，构建会指出路径，需要同步复核对应逻辑。开发产物位于各自发行版的构建目录。

`acousticParity` 验证 1、8、32 个音箱和双场馆的左右声道、混响与音乐 PCM。`build` 还检查 26.3 的输入、材质、真实顶点布局、存档和成品内容。可传 `-PworldArchiveScanSaves=<隔离测试存档目录>` 启用额外存档扫描。

## alpha.2 游玩与验证

生存模式可合成全部八种设备和工具，挖掘七种设备方块时会掉落对应物品。取得铁锭或环绕音箱会解锁相应配方。播放途中到场、离场后返回和跨维度返回，服务端会为到场玩家恢复当前时间线上的音箱。独立服可直接打开控制台和四种音箱菜单。

26.3 音箱用静态顶点缓冲绘制，资源重载时释放。巨幕延迟帧在整面屏幕之间共享，改变分辨率或结束播放时回收纹理。OpenGL 与 Vulkan 都经过游戏客户端检验。
