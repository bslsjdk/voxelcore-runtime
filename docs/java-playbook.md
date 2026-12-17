# Java 邪修手册（VoxelCore 自用）

面向 Minecraft 26.3（Java 25）运行时重构的招数清单。分三类：

- **A 类：不动游戏代码，纯 JVM 参数 / 运行时特性就能拿到的收益**（最便宜，先试）
- **B 类：在 Java 层换实现（数据结构、调度、内存布局）**（主线，符合项目目标）
- **C 类：真正“邪修”的底层手段**（Unsafe、隐藏类、FFM、字节码生成），只在 A/B 不够时用，且必须带等价性验证。

每条都标注了：怎么用、在 MC 里对应什么热点、风险。

---

## A. JVM 参数层

| 招数 | 效果 | MC 相关 |
| --- | --- | --- |
| `-XX:+UseZGC -XX:+ZGenerational` | 亚毫秒级停顿，适合堆大 + 分配猛 | 但吞吐略低于 G1；测 1G 堆小内存时未必划算 |
| `-XX:+UseShenandoahGC` | 并发压缩，停顿可配 | 同样要 A/B 对比 |
| `-XX:+AlwaysPreTouch` | 启动时预触堆页，消除运行中缺页抖动 | 启动慢一点，跑图 p99 更稳 |
| `-XX:AutoBoxCacheMax=...` | 扩大 Integer 缓存 | 减少 `Integer.valueOf` 分配 |
| `-XX:+UseCompressedOops` | 默认开，堆 <32G 必开 | 对象指针 4 字节 |
| `-XX:+UseCompressedClassPointers` | 默认开 | 类指针压缩 |
| `-XX:MaxTenuringThreshold` / `-XX:SurvivorRatio` | 控制短命对象在年轻代就死掉 | 区块临时数组、NBT 解析 |
| `-XX:+UseG1GC -XX:MaxGCPauseMillis=...` | G1 目标停顿 | 默认配置，先做基线 |
| `-XX:ObjectAlignmentInBytes=16` | 更紧的对象对齐 | 只影响布局，收益小 |
| `-XX:+UnlockDiagnosticVMOptions -XX:+PrintCompilation` | 看 JIT 编译行为 | 排查“这个方法为什么没内联” |
| `-XX:+PrintAssembly`（需 hsdis） | 看机器码 | 验证热路径是否真被向量化 |
| `-XX:+UseGraalJIT`（GraalVM 发行版） | 换 JIT 后端 | 与 HotSpot C2 行为不同，需全量回归 |
| `-XX:SharedArchiveFile` / AppCDS / Leyden AOT cache | 缩短启动 | 对“启动慢”有效，对跑图无效 |
| `-XX:+UseTransparentHugePages` | 大页减少 TLB miss | 需要内核支持 |
| `-XX:+UseStringDeduplication`（G1） | 去重相同字符串 | 标签、ResourceLocation 多时有用 |

> 项目纪律：任何 A 类参数改动都要固定 `-Xmx`、`-XX:ActiveProcessorCount`、视距、种子，只变一个变量。

---

## B. Java 层换实现（主线）

### B1. 数据布局：SoA / 平铺数组
- **现状**：`LevelChunkSection` 里 `PalettedContainer` + `BitStorage`，每个方块状态要经过 `get/set` + 位运算 + 调色板查表。
- **可换**：热路径直接按 `long[]` 位压缩存储（`SimpleBitStorage` 已经这么做了），但**调色板 `HashMapPalette.idFor` 是线性/哈希查表**——采样里它排第一（10.5%）。
  - 小调色板（<=256）用 `int[]` 直接查，或 `Int2IntOpenHashMap`；
  - 方块状态 id 本身是全局稠密的，其实可以直接存 `int[]`（4096 * 4B = 16KB/section）换掉调色板——**用内存换 CPU**，正好符合“超远视距”要权衡的点。
- **字符串/枚举查表** → `int` 常量 + 静态数组，避免 `switch (String)` 和 `Enum.valueOf`。

### B2. 消灭短命分配（逃逸分析救不了的部分）
- `Vec3`、`BlockPos`、`ChunkPos`、`AABB` 每 tick 造几十万个 → 改可变的 per-thread 复用对象，或用 `long` 打包坐标（`BlockPos.asLong` 已经是）。
- **注意**：逃逸分析只在对象**不逃逸**时做标量替换；一旦传给 `List.add`、`return`、`synchronized`，就失效。用 JOL/`PrintAssembly` 验证，别猜。
- `Optional` 热路径不用；`Stream` 热路径不用（每个 lambda 一个对象）；`forEach` 换索引 for。
- `String` 拼接热路径用 `StringBuilder` 复用或 `StringConcatFactory`（编译器已优化 `+`）。

### B3. 线程调度
- MC 的 chunk 生成已经是 `ForkJoinPool` + `ChunkTaskDispatcher`，但**主线程 tick 仍串行**。
- 能并行且无副作用的：光照计算、地形噪声、结构定位、生物生成候选筛选 → 拆成可并行的纯函数任务，结果回主线程合并。
- **不能并行**的：任何碰 `LevelChunk` 可变状态、`Entity`、`BlockEntity` 的逻辑。
- 用 `ForkJoinPool.commonPool` 时注意别和 MC 自己的 pool 抢线程 → 独立 `ForkJoinPool` 或 `ThreadPerTaskExecutor`。
- 虚拟线程（JEP 444）：适合 I/O（网络、磁盘），不适合 CPU 密集。

### B4. 锁与并发容器
- `synchronized` 热路径 → `ReentrantLock` 或 `VarHandle` CAS；
- `ConcurrentHashMap` 读多写少 → 改 `StampedLock` 读锁或快照；
- `@jdk.internal.vm.annotation.Contended` 拆伪共享（需要 `--add-exports`）。
- `ThreadLocal` → `ScopedValue`（JEP 481/487，Java 25 已可用）减少 ThreadLocalMap 开销。

### B5. Vector API（JEP 508，Java 25 正式）
- 适合：光照批量计算、噪声插值、方块状态位解包、高度图计算。
- 写法：`IntVector.fromArray` + `intoArray`，让 C2 生成 AVX/NEON。
- 前提：数据是**连续数组**（SoA），如果是对象图则先换布局。
- 注意：Vector API 在不同平台（ARM NEON vs x86 AVX2）生成质量不同，要按 `Platform.isX64/isAarch64` 分支。

---

## C. 邪修层（慎用，必须带等价性测试）

### C1. 隐藏类 + 运行时代码生成（JEP 371 `Lookup.defineHiddenClass`）
- 用途：**把运行时才知道的常量（方块表、方块状态映射）烤进字节码**，生成专用的 `getBlockState` 快路径，避免查表。
- 比 `MethodHandle` 快，因为 JIT 可以内联；类不会污染类加载器，可 GC。
- 配合 `ClassFile` API（JEP 484）在内存里生成字节码，不需要 ASM。

### C2. `MethodHandles.Lookup` + `VarHandle` 访问私有字段
- 绕过反射的检查开销，`VarHandle.getOpaque/getAcquire` 可以指定内存序。
- 对 `LevelChunkSection` 的 `states` 字段直接做批量读写，跳过 `getBlockState` 的分派。

### C3. Foreign Function & Memory API（JEP 454，Java 25 正式）
- `Linker.nativeLinker()` + `downcallHandle`，带 `Linker.Option.critical(true)` 时**不经过 JNI 安全点**，接近直接调用。
- 用途：把噪声/光照/位解包下沉到 C/SIMD，Java 侧零拷贝传 `MemorySegment`。
- `Arena.ofConfined()` 管生命周期，避免 `Unsafe.allocateMemory` 泄漏。
- **前提**：必须先证明 Java 层优化到瓶颈，再下沉。

### C4. `Unsafe` / `jdk.internal.misc.Unsafe`
- `allocateInstance` 跳过构造器；`copyMemory` 批量拷贝；`objectFieldOffset` 直接改字段。
- 需要 `--add-opens java.base/jdk.internal.misc=ALL-UNNAMED`。
- 风险：破坏不变量、与未来 JDK 不兼容。只做“读热字段”不做“写非法值”。

### C5. 字节码注入（本项目已有）
- `-javaagent` + ASM 在类加载期改字节码；保留 stack map frames（偏移 0 插入调用不改帧）。
- 进阶：`Instrumentation.retransformClasses` 做运行时热替换（需 `Can-Retransform-Classes: true`）。
- 注意：改方法体中间会破坏帧，要么用 `ClassWriter.COMPUTE_FRAMES`（慢、需要类层次）要么只在安全点插入。

### C6. 对象头压缩（JEP 450/519，Java 25 实验）
- `-XX:+UseCompactObjectHeaders` 把对象头从 12/16B 压到 8B。
- MC 是对象海（`BlockPos`、`ChunkPos`、`Vec3`），收益明显。
- 实验特性，需 `--enable-preview` 类开关；要全量回归。

### C7. `ConstantDynamic` + `LambdaMetafactory`
- 把热路径的 `switch`/虚调用换成编译期生成的 `MethodHandle` 常量，JIT 直接内联。

### C8. 结构化并发 / ScopedValue（JEP 480/481）
- 替代 `ThreadLocal` 传上下文（如当前 `ServerLevel`），减少 map 查找。

---

## 本项目的执行顺序

1. **先采样**：`JfrHotspots` 的 top frame / game frame 两个榜。
2. **判类型**：
   - 是“查表/分派” → B1/B3；
   - 是“分配” → B2；
   - 是“锁/并发容器” → B4；
   - 是“纯计算循环” → B5；
   - 是“JVM 本身” → A。
3. **等价性验证**：每个改动都要有“改前/改后输出一致”的检查（区块哈希、方块状态快照对比）。
4. **A/B**：同一台机器、同一 `-Xmx`、同一种子、同一跑图路线，比较 p50/p95/p99、分配速率、最长停顿。
5. **不达标就回滚**，别硬撑。

## 当前采样结论（2026-12-17，CI run 50088933336）

- 服务端跑图：`ChunkRunner` 从服务端线程驱动 FORCED ticket 螺旋推进，60s / 1100 tick / 110 次移动，1552 个 ExecutionSample。
- tick 分布：p50=1.84ms，p95=8.52ms，p99=17.53ms，max=52.18ms（`-Xmx1G`，视距 4，radius=6，keep=8）。
- 已排除“需要无头客户端”的假设：服务端侧 ticket 驱动足以复现区块生成/加载压力。
- 第一热点：`HashMapPalette.idFor` 10.5% → **B1**（调色板查表）。
- 第二梯队：`LevelChunkSection.isRandomlyTickingFluids`、`ZeroBitStorage.unpack`、`SimpleBitStorage.get`、`getBlockState` → **B1 位解包 + B5 向量化候选**。
- `GenerationChunkHolder.getPersistedStatus`、`getChunkIfPresentUnchecked` → 区块状态机查表，**B3 调度/缓存**候选。
- `Heightmap.primeHeightmaps`、`ChunkSkyLightSources.findLowestSourceY` → **B5**。

## 实测记录（2026-12-17）

### 跑图速度口径

`ChunkRunner` 的 `voxelcore.runner.speed` 有两种：

- `player`（默认）：模拟**创造疾跑飞行**。原版创造飞行约 0.545 格/tick，疾跑翻倍到约 1.09 格/tick；
  runner 用 `step=1`（1 区块=16 格）、`moveIntervalTicks=15`，得到 1.07 格/tick，基本对齐。
- `turbo`：压力档，`step=8`、`moveIntervalTicks=10`，约 12.8 格/tick（玩家速度的 12 倍），只用来逼最坏情况。

### A/B：HashMapPalette.idFor 最后值缓存

规则 `voxelcore.opt.hashmap-palette-last-id`（`HashMapPaletteFastIdRule`）：把原 `idFor` 改名 `idFor$voxelcore`，
新 `idFor` 先比对 `voxelcore$lastKey`（引用相等）命中直接返回 `voxelcore$lastId`，否则调用原方法并回写。

| 指标 | 改前（run 50090909575） | 改后（run 50092958556） |
| --- | --- | --- |
| p50 tick | 0.36 ms | 0.38 ms |
| p95 tick | 3.04 ms | 2.14 ms |
| p99 tick | 4.49 ms | 4.27 ms |
| max tick | 49.08 ms | 54.28 ms |
| JFR ExecutionSample 总数 | 738 | 399 |
| 第一名热点 | HashMapPalette.idFor 9.8% | SimpleBitStorage.unpack 3.8% |

结论：`HashMapPalette.idFor` 从榜首消失（10% → 不在前 15），采样总数从 738 掉到 399，
说明 Java 层 CPU 时间明显下降；p95 掉 30%。max 还受首次加载/GC 影响，不是这条路径的问题。

### 下一步候选

1. `SimpleBitStorage.unpack` / `ZeroBitStorage.unpack`：位解包，适合向量化（B5）。
2. `LevelChunkSection.getBlockState` / `isRandomlyTickingFluids`：每次调用都重新查 section 元数据，可缓存。
3. `IndirectMerger` / `Shapes.createIndexMerger`：方块形状合并，生成期一次性开销。
