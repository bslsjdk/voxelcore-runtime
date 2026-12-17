# 批量生成新区块：各阶段耗时占比（JFR，26.3 真实服务端）

测量对象：`bslsjdk/voxelcore-runtime` 注入 26.3 dedicated server，`ChunkRunner` batch 模式。

## 测法

- 一次向 `ServerChunkCache` 下 `batch` 个 radius 0 ticket（64 宽条带，避开已加载区），轮询到全部 FULL，记录 wall time 与每区块延迟。
- 跑图世界：`level-type=minecraft:normal`，`generate-structures=true`，`level-seed=1337`，`view-distance=4`，`-Xmx2G`，G1。
- JFR：`jdk.ExecutionSample` 10ms（所有线程）、`jdk.ObjectAllocationSample`、`jdk.CPULoad` / `jdk.ThreadCPULoad` / `jdk.ThreadPark` / `jdk.JavaMonitorEnter` 1s。
- `voxelcore.Marker`（batch-start / batch-end）把统计限定在 batch 窗口内，排除启动噪声。
- 阶段归因：按整个调用栈匹配（不是只看栈顶），规则优先级 structures → biomes → surface → carvers → terrain → features → light → spawn → heightmap → scheduling；scheduling 最低，只有找不到真实阶段时才命中。
- 世界生成器校验：窗口内 `NoiseBasedChunkGenerator` 帧数 > 0 且 `FlatLevelSource` 为 0，否则直接失败（防止复用旧 world 的 level.dat 静默退回超平坦）。

数据来源：run `50142602334`（commit `c64ce5c`）的 `server-live-ab` job，两次 2000 区块 A/B 交替（palette 开/关）。

## 阶段占比（2000 fresh chunks，两次运行）

| 阶段 | run1 占比 | run2 占比 | 主要栈（窗口内最内层游戏帧） |
| --- | --- | --- | --- |
| terrain（噪声/密度/地形） | 35.4% | 35.8% | `GradientNoise.permute` 13.4%、`NoiseBasedAquifer.computeSubstance` 6.9%、`NoiseBasedChunkGenerator.doFill` 3.6%、`DensityVolume.indexOfBlock` 3.2%、`DensityBuffer.set` 1.9%、`Beardifier` 1.7% |
| surface（地表材料规则） | 28.1% | 28.8% | `SequenceRule.lambda$compile$0` 5.8%、`ConditionRule.lambda$compile$0` 4.1%、`MaterialRuleContext$LazyYCondition.test` 2.9%、`FluidState.isEmpty` 3.2% |
| features（装饰/矿/树） | 15.1% | 14.4% | `BulkSectionAccess.getSection` 1.6%（`OreFeature.doPlace`） |
| biomes | 6.8% | 7.1% | `Climate$RTree$SubTree.search` 3.5%、`BiomeManager.getBiome` 2.8% |
| light | 4.4% | 4.3% | `LightEngine.enqueueIncrease` 等 |
| structures | 3.0% | 3.0% | 结构生成/模板 |
| scheduling（调度/排队，非计算） | 2.3% | 2.2% | `ChunkGenerationTask.scheduleChunkInLayer`、`GenerationChunkHolder.*` |
| carvers | 1.3% | 1.2% | `Carver`/`CarvingMask` |
| serialization | 1.0% | 0.7% | `CompoundTag.write` 等 |
| other | 1.9% | 1.7% | — |
| heightmap | 0.5% | 0.5% | `Heightmap.primeHeightmaps` |
| spawn | 0.4% | 0.3% | `NaturalSpawner` |

结论：**terrain + surface = 约 64%**，是唯一值得整块重构的部分；features 15% 第二。

## 多线程与 CPU 是否跑满

- 采样线程：`Worker-Main-1/2/3` 各 32–33%，`Server thread` 1.5%，IO worker <0.5%。**生成确实在 3 个 worker 线程上并行跑**（`workerThreads=3`，`cpus=4`）。
- `VOXELCORE_JFR_CPU`：batch 窗口内 `avgMachineTotal ≈ 0.82`、`maxMachineTotal ≈ 0.99`。即**平均约 82%，峰值 99%，没有长期跑满 4 核**。
- 每线程 CPU 秒（窗口内，`jdk.ThreadCPULoad` 累加）：Worker-Main-1/2/3 各约 6.4–6.5s（各 21%），C2 CompilerThread0+1 合计约 10.4s（33%），Server thread 0.46s。说明约三分之一 CPU 花在 JIT 编译上（冷启动效应），worker 侧实际占用约 3 个核。
- 锁/阻塞：`jdk.JavaMonitorEnter` 窗口内只有 1–4 次、合计 13–39ms，**monitor 锁不是瓶颈**。`jdk.ThreadPark` 主要发生在 IO-Worker 与 Server thread（等主线程 tick 和磁盘/队列），Worker-Main 的 park 时间约 9s（单 worker 口径），而 worker 有效 CPU 时间约 19.5s，说明 worker 有部分空闲等待，但 `scheduling` 栈只占 2.2%。
- 结论：瓶颈不在锁，也不在调度；**约 64% 时间花在 terrain+surface 的纯计算上**，且 worker 数量只有 3 个、机器有 4 核，加上 JIT 抢核，所以平均 CPU 停在 ~82%。

## 关于 `PalettedContainer.reencodeContents` 的分配点

`ObjectAllocationSample` 里 `[I` 数组占 48–50%，最大分配点长期是 `PalettedContainer.reencodeContents`（约 46% 分配字节）。但它是**分配字节占比**，不是耗时占比：窗口内它的 ExecutionSample 只有约 1%，在阶段表里落在 features/terrain 的边角。所以它是 GC 压力的主因，不是本场景墙钟时间的主因，单独重构它对 2000 区块总耗时影响有限。

## 下一步候选

1. **terrain 35%**：`GradientNoise.permute` 13.4% + `Aquifer.computeSubstance` 6.9% 是明确热点；Perlin 噪声是纯计算，适合 SIMD/向量化或缓存采样点，但需保证与原版位级等价。
2. **surface 28%**：`SequenceRule/ConditionRule` 的 lambda 每方块逐条规则测试，`MaterialRuleContext$LazyYCondition` 重复求值；可做规则编译期特化/短路，同样要求方块结果逐位一致。
3. 任何改动前先加区块数据一致性校验（同 seed 逐区块 blockState/heightmap/biome 比对），再用同一 batch workload A/B。
4. 若追求 CPU 跑满：可评估 worker 线程数（当前 3）与 `-XX:ActiveProcessorCount`，但先把 terrain/surface 计算量降下来更划算。
