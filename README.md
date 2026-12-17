# VoxelCore

VoxelCore 是一个 Java 优先的 Minecraft Java Edition 26.3 运行时优化项目。

它不改写、不重新分发游戏本体，而是通过 JVM 启动期注入进入原版 Minecraft 的运行环境，在类加载阶段用字节码变换改造关键路径，并把优化拆成可独立开关的模块。

## 目标

- 以原版 Minecraft 26.3 为研究和改造对象，先理解真实调用链、数据结构和热点，再动手。
- 优先 Java 与 HotSpot 本身的能力（内联、逃逸分析、数据布局、SIMD 等），只有测量证明必要时才引入其他技术。
- 交付形态是能在自己合法取得的游戏环境中生效的补丁，不对外分发修改版游戏。
- 原版直接可用：不依赖任何模组加载器。

## 当前能力

- **启动注入**：`-javaagent:voxelcore-loader.jar` 加载 `VoxelCoreAgent.premain`，在类加载期挂上 `VoxelCoreTransformer`。
- **原版入口**：`EntryPointRule` 在客户端 `net.minecraft.client.main.Main#main` 与服务端 `net.minecraft.server.Main#main` 方法开头插入回调，此时没有任何 Minecraft 类被初始化，模块注册的规则能覆盖后续加载的全部游戏类。
- **模块运行时**：从 `voxelcore/mods` 目录（或 `-Dvoxelcore.modsDir`）用 `ServiceLoader` 发现模块 JAR，按依赖顺序初始化，规则先暂存、全部成功后原子提交。
- **变换管线**：规则按注册顺序串联执行；任一规则失败则整条管线放弃并保留原字节码；未匹配的类原样通过。
- **JFR 采样**：`-Dvoxelcore.jfr=<file>` 在入口处开始录制，退出时写入 `.jfr` 文件，用于找真实热点。
- **Fabric 适配**：保留 Fabric Loader 0.20.1 `Knot.init` 返回点的交接规则（仅作兼容路径，不是前提）。

尚未完成：真实 Minecraft 客户端带 agent 的完整启动验证、真实世界下的采样数据、任何性能优化。当前不声称有性能收益。

## 构建与验证

需要 JDK 25：

```sh
./gradlew clean check build
```

CI 会另外跑真实形状校验：从 Mojang 官方 manifest 下载 26.3 的客户端与服务端 jar，把入口规则应用到真实的 `Main.class` 上，确认方法形状匹配且变换后常量池出现回调引用：

```sh
./gradlew mcShapeCheck                      # 自动下载并缓存 26.3 jar
./gradlew mcShapeCheck -PminecraftClientJar=/path/to/26.3-client.jar
```

## 启动方式

```sh
java -javaagent:build/libs/voxelcore-loader-0.1.0.jar \
     -Dvoxelcore.jfr=build/profiles/game.jfr \
     <原版启动参数>
```

## 约束

- 没测量过的热点不改。
- 每次优化都要有行为等价验证，再做性能对比。
- 记录可复现的测量：工作负载、JVM、预热、方差、分配、帧时间分位。
- 仓库不保存 Minecraft 二进制、资源、凭据与存档。
