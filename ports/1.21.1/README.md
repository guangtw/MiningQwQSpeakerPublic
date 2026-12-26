# Fabric 1.21.1 完整模组候选

使用 JDK 21、Python 3.10 以上和 Git。在仓库根目录执行以下命令。首次构建需要下载 Gradle 和游戏依赖。

~~~powershell
.\gradlew.bat -p ports/1.21.1 build
.\gradlew.bat -p verification/acoustics-1.21.1 test
~~~

完整验收时给第一条命令附加 `"-PworldArchiveScanSaves=C:\TestInstance\saves"`，指向含实际区域文件的隔离测试存档目录。独立声学测试仍支持真实方块注册表材质验证。两个入口均使用共享声学测试与固定输入参考。

成品在 `build/minecraft-1.21.1/libs/`。选择结尾为 `-public.jar` 的文件，安装到独立的 Minecraft 1.21.1 Fabric 实例。需要 Fabric Loader 0.16.10 或更新版本和 Fabric API 0.116.8+1.21.1。客户端和服务器使用相同模组版本。不要在较旧的游戏中打开高版本存档。

## 维护

`prepare.py` 只在 `build/minecraft-1.21.1/generated/src` 中组合共享源码、测试、资源和版本差异。`java/` 内的踏步声访问器也供独立声学工程使用。`api.patch` 处理物品渲染、方块更新、界面、着色器与相机等 API 差异。共享实现改变后，如果补丁不能应用，构建会失败。应检查新接口并更新补丁，避免编辑生成目录。

资源转换保留装备模型的显示变换，按旧版格式生成配方、物品和着色器。JUnit 检查生成的源码及重映射后的成品。光影兼容范围见[舞台与声场](../../docs/stage-and-acoustics.md)。专服初始化仅验证注册，仍需单独验收多人连接与存档重启。公开分发还需完成来源及依赖许可审核。
