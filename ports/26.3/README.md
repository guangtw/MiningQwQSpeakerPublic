# Minecraft 26.3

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
