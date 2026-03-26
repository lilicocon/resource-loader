# Resource Loader 项目说明

## 1. 项目定位

`resource-loader` 是一个用于模拟和维持服务器资源占用的 Spring Boot 应用。它会持续调节 `CPU`、`内存`、`磁盘` 三类资源，使整体使用率尽量维持在配置区间内。当前默认值为：`CPU 40% ~ 70%`，`内存 60% ~ 80%`，`磁盘 60% ~ 80%`，默认硬上限是 `85%`。

这个项目的典型用途不是承载业务，而是：

- 验证政务云、专有云、虚拟机、容器环境下的资源告警阈值
- 模拟中高负载运行状态
- 配合监控平台、巡检平台、容量评估流程做联调
- 复现高负载场景下的系统行为

不建议把它和核心业务服务长期混跑在同一台关键生产主机上。原因很简单：它的目标就是主动消耗资源，即使实现上做了安全收敛，也不适合作为普通业务进程共存。

## 2. 当前技术栈

- JDK: `17`
- Spring Boot: `3.5.11`
- Web 框架: Spring MVC
- 调度方式: 单线程动态控制循环
- 主要运行环境: Linux / Kylin V10 / ARM 或 x86 均可

## 3. 项目结构

```text
resource-loader/
├── pom.xml
├── start.sh
├── stop.sh
├── stats.sh
├── src/main/java/com/resourceloader/
│   ├── ResourceLoaderApplication.java
│   ├── LoaderProperties.java
│   ├── LoaderService.java
│   ├── LoaderController.java
│   ├── SystemMonitor.java
│   ├── ResourceTarget.java
│   ├── CpuLoader.java
│   ├── MemoryLoader.java
│   └── DiskLoader.java
└── src/main/resources/
    └── application.yml
```

## 4. 核心设计思路

### 4.1 控制闭环

项目每隔一个固定周期执行一次控制循环，默认周期为 `5000ms`。

每一轮循环都会做三件事：

1. 读取当前 CPU、内存、磁盘使用率
2. 为 CPU、内存、磁盘分别计算新的随机目标值
3. 根据“当前值”和“目标值”的偏差决定是增加、减少还是保持负载

控制入口在 `LoaderService.controlLoop()`。

### 4.2 三个资源维度独立控制

CPU、内存、磁盘各自维护一套独立目标，不共用同一个目标值。

- CPU 目标变化较快：每 `20 ~ 60s` 改变一次
- 内存目标变化中等：每 `60 ~ 180s` 改变一次
- 磁盘目标变化较慢：每 `120 ~ 300s` 改变一次

同时每类资源都有自己的漂移速率限制：

- CPU: 每轮最多变化 `3%`
- 内存: 每轮最多变化 `1%`
- 磁盘: 每轮最多变化 `0.5%`

为了避免曲线过于机械，目标值在返回前还会叠加一个较小的高斯噪声。

### 4.3 安全边界

默认安全边界如下：

- CPU 目标区间：`60% ~ 80%`
- 内存目标区间：`60% ~ 80%`
- 磁盘目标区间：`60% ~ 80%`
- 预警区：各资源的 `hard-limit - 3%`
- 硬上限：默认都是 `85%`

也就是说，程序不是等到超过 `85%` 才处理，而是在 `85% - 3% = 82%` 左右就开始减速或回收。

## 5. 各模块职责

### 5.1 ResourceLoaderApplication

应用启动入口。

职责：

- 启动 Spring Boot
- 开启调度任务
- 启用 `loader.*` 配置绑定

### 5.2 LoaderProperties

负责承载运行参数，包括：

- 全局控制间隔 `interval`
- 填充目录 `fill-dir`
- 停机清理开关 `clean-on-shutdown`
- `cpu` 独立配置
- `memory` 独立配置
- `disk` 独立配置

注意：

- Java 类中的字段默认值只是兜底值
- 真正运行时优先使用 `application.yml`
- 如果通过 `start.sh` 启动，脚本还会显式覆盖 `loader.fill-dir`

### 5.3 SystemMonitor

负责采集当前机器资源占用。

采集方式：

- CPU: 读取 `/proc/stat`
- 内存: 读取 `/proc/meminfo`
- 磁盘: 读取目标目录所在文件系统的总空间与可用空间

关键特性：

- `getCpuUsage()` 是同步方法，避免多线程同时更新上次采样值
- 当 `/proc/stat` 或 `/proc/meminfo` 读取失败时，优先返回“上一次有效值”
- 如果从未成功采集过，则按保守策略返回高占用值，避免误判后继续加压
- 已兼容 `cgroup` / 容器 / systemd 限制内存场景

### 5.4 ResourceTarget

负责生成“动态目标值”。

它不是简单返回一个固定值，而是维护：

- 当前目标 `current`
- 最终目标 `goal`
- 下次换目标时间 `nextChangeTime`

这样做的好处是：

- 曲线更像真实负载
- 不会瞬间从低负载跳到高负载
- 每轮只做有限步长变化，更平滑

### 5.5 CpuLoader

负责制造 CPU 负载。

实现方式：

- 按 CPU 核数创建后台线程
- 每个线程用“忙等 + 休眠”的 duty cycle 模型来控制负载
- 每轮最大调整步长 `2.5%`

安全控制：

- 超过硬上限时，`dutyCycle` 直接减半
- 进入预警区时，按更激进方式下调
- 禁用模块时，立即将 `dutyCycle` 清零

### 5.6 MemoryLoader

负责制造内存占用。

实现方式：

- 使用 `ByteBuffer.allocateDirect()` 分配堆外内存
- 默认块大小 `64MB`
- 每分配一个块，会按页写入，确保真正占用物理内存

为什么使用堆外内存：

- 避免大量 `byte[]` 导致 Java 堆直接膨胀
- 更符合“应用负载模拟器”场景

回收策略：

- 进入预警区或超过硬上限后会释放块
- 关闭模块或应用停止时会释放全部块
- 释放时会主动尝试清理 DirectBuffer

### 5.7 DiskLoader

负责制造磁盘占用。

实现方式：

- 默认每次写入一个 `512MB` 的填充文件
- 文件名格式为 `fill_%08d.dat`
- 写入阶段先落到 `.fill_%08d.tmp`
- 写完后使用原子移动改名为正式文件

关键安全机制：

- 启动时会清理孤儿 `.tmp` 文件
- 超过预警区或硬上限时会删除最近写入的文件
- 写入过程中会持续检查是否还允许继续写
- 如果中途进入预警区，会立即停止并删除未完成临时文件
- 使用单线程执行器和 `AtomicBoolean busy` 避免并发重复写盘

### 5.8 LoaderService

这是项目的调度中枢。

职责：

- 校验配置合法性
- 初始化磁盘目录
- 启停各资源模块
- 定时采样
- 定时调节
- 暴露当前状态快照

配置校验规则：

```text
0 < targetMin < targetMax < hardLimit <= 90%
interval >= 1000ms
```

### 5.9 LoaderController

提供本地管理接口。

暴露能力：

- 查询状态
- 修改目标配置
- 开关 CPU / 内存 / 磁盘模块
- 清理填充文件

安全限制：

- 管理接口只允许 `localhost / 127.0.0.1 / ::1`
- `application.yml` 已绑定 `server.address: 127.0.0.1`

## 6. 默认配置

`src/main/resources/application.yml`

```yaml
server:
  port: 9090
  address: 127.0.0.1

loader:
  interval: 5000
  fill-dir: ./resource-loader-fill
  clean-on-shutdown: true
  cpu:
    enabled: true
    target-min: 0.40
    target-max: 0.70
    hard-limit: 0.85
  memory:
    enabled: true
    target-min: 0.60
    target-max: 0.80
    hard-limit: 0.85
  disk:
    enabled: true
    target-min: 0.60
    target-max: 0.80
    hard-limit: 0.85
```

说明：

- `fill-dir` 在配置文件里是相对路径
- 如果使用 `start.sh` 启动，脚本会把它固定为项目目录下的 `resource-loader-fill`
- 因此实际运行目录稳定，不依赖当前 shell 所在路径

### 6.1 参数中文说明

| 参数 | 含义 | 示例 |
|------|------|------|
| `loader.interval` | 全局控制循环间隔，单位毫秒。数值越小，调节越频繁 | `5000` |
| `loader.fill-dir` | 磁盘填充文件目录 | `./resource-loader-fill` |
| `loader.clean-on-shutdown` | 进程停止时是否自动清理填充文件 | `true` |
| `loader.cpu.enabled` | 是否启用 CPU 负载模块 | `true` |
| `loader.cpu.target-min` | CPU 目标使用率下限 | `0.40` |
| `loader.cpu.target-max` | CPU 目标使用率上限 | `0.70` |
| `loader.cpu.hard-limit` | CPU 硬上限，达到后立即停止增长并强制收缩 | `0.85` |
| `loader.memory.enabled` | 是否启用内存负载模块 | `true` |
| `loader.memory.target-min` | 内存目标使用率下限 | `0.60` |
| `loader.memory.target-max` | 内存目标使用率上限 | `0.80` |
| `loader.memory.hard-limit` | 内存硬上限，达到后停止继续分配并开始回收 | `0.85` |
| `loader.disk.enabled` | 是否启用磁盘负载模块 | `true` |
| `loader.disk.target-min` | 磁盘目标使用率下限 | `0.60` |
| `loader.disk.target-max` | 磁盘目标使用率上限 | `0.80` |
| `loader.disk.hard-limit` | 磁盘硬上限，达到后停止写盘并开始删除最近的填充文件 | `0.85` |

`hard-limit` 的核心含义：

- 它是每类资源的“硬控制阈值”
- 当前使用率一旦达到或超过这个值，系统就不再继续加压
- 同时会触发更激进的收缩或回收逻辑，防止资源继续上涨
- 例如 `0.85` 就表示 `85%`

## 7. 运行脚本说明

### 7.1 start.sh

用途：

- 校验是否存在 `java`
- 校验 JDK 版本是否至少为 `17`
- 计算 JVM Heap 和 DirectMemory
- 启动应用
- 写入 `resource-loader.pid`

脚本特点：

- Heap 默认按有效总内存的 `30%` 计算
- Direct Memory 默认按有效总内存的 `60%` 计算
- 会优先识别 `cgroup` 的内存限制，而不是只看宿主机总内存
- 默认填充目录为 `$SCRIPT_DIR/resource-loader-fill`

启动方式：

```bash
cd resource-loader
./start.sh
```

### 7.2 stop.sh

用途：

- 读取 PID 文件
- 校验 PID 是否真的是当前项目进程
- 先发 `SIGTERM`
- 最多等待 `30s`
- 超时后发送 `SIGKILL`

停止方式：

```bash
cd resource-loader
./stop.sh
```

### 7.3 stats.sh

用途：

- 输出当前服务器 CPU 使用率
- 输出当前服务器内存使用率
- 输出指定目录所在文件系统的磁盘使用率

默认行为：

- 不带参数时，默认统计 `resource-loader-fill` 所在挂载点
- 也可以手工指定一个目录路径

示例：

```bash
cd resource-loader
./stats.sh
./stats.sh /data
./stats.sh ./resource-loader-fill
```

## 8. 对外接口

所有接口都挂在 `/api` 下。

### 8.1 查询状态

```http
GET /api/status
```

示例：

```bash
curl http://127.0.0.1:9090/api/status
```

返回内容包含：

- CPU 当前值、目标值、goal、dutyCycle
- 内存当前值、目标值、块数、已使用 GB
- 磁盘当前值、目标值、文件数、已使用 GB、是否正在写
- 当前运行配置

### 8.2 动态修改配置

```http
POST /api/config
Content-Type: application/json
```

示例：

```bash
curl -X POST http://127.0.0.1:9090/api/config \
  -H 'Content-Type: application/json' \
  -d '{
    "intervalMs": 3000,
    "cpu": {"targetMin":65,"targetMax":78,"hardLimit":85},
    "memory": {"targetMin":55,"targetMax":70,"hardLimit":80},
    "disk": {"targetMin":70,"targetMax":82,"hardLimit":86}
  }'
```

校验规则：

```text
0 < min < max < hardLimit <= 90
intervalMs >= 1000
```

兼容说明：

- 仍支持旧格式 `targetMin / targetMax / hardLimit`
- 旧格式会同时应用到 CPU、内存、磁盘三类资源
- 如果同时传旧格式和分资源配置，分资源配置优先

### 8.3 开关模块

```http
POST /api/module/{name}
Content-Type: application/json
```

可选模块：

- `cpu`
- `mem`
- `disk`

示例：

```bash
curl -X POST http://127.0.0.1:9090/api/module/cpu \
  -H 'Content-Type: application/json' \
  -d '{"enabled":false}'
```

### 8.4 清理磁盘填充文件

```http
POST /api/disk/clean
```

示例：

```bash
curl -X POST http://127.0.0.1:9090/api/disk/clean
```

## 9. 构建与测试

### 9.1 构建

```bash
cd resource-loader
mvn clean package -DskipTests
```

### 9.2 测试

```bash
cd resource-loader
mvn test
```

当前项目已包含以下类型测试：

- 磁盘写入安全回归测试
- 本地接口安全限制测试
- 内存分配边界测试
- cgroup 内存感知测试

## 10. 运行产物

运行过程中会在项目目录生成以下文件：

- `resource-loader.log`
- `resource-loader.pid`
- `resource-loader-fill/`

其中：

- `resource-loader-fill/` 用于存放磁盘填充文件
- 正式文件名为 `fill_%08d.dat`
- 临时文件名为 `.fill_%08d.tmp`

这些内容已经写入 `.gitignore`，不会被误提交。

## 11. 部署建议

建议：

- 优先部署到专用测试节点、巡检节点、验证节点
- 不要与关键数据库、中间件、核心业务 JVM 长期混跑
- 磁盘路径建议使用独立数据盘或至少保证可控
- 监控上建议同时关注：
  - CPU 总使用率
  - MemAvailable 或 cgroup memory.current
  - 填充目录所在挂载点空间
  - 进程退出与 PID 文件残留

不建议：

- 在共享业务数据盘上长时间启用磁盘填充
- 在低内存容器中使用过高 `target-max`
- 在没有监控和自动清理策略的环境长期运行

## 12. 已实现的安全收敛点

当前代码已经具备以下收敛机制：

- CPU 在预警区开始收缩，超过硬上限后直接减半
- 内存使用堆外分配，并在关闭时主动回收
- 磁盘使用 `.tmp -> atomic move` 模式，避免半成品文件落盘
- 启动时清理孤儿临时文件
- 磁盘写入过程中会实时复检是否还有写入余量
- `/proc` 采集失败时回退到上次有效值，不会误报 `0`
- 管理接口仅允许本机访问
- 停机时会释放内存、停止写盘线程并按配置清理文件
- 启动脚本会校验 JDK 17+

## 13. 快速操作示例

### 启动

```bash
cd resource-loader
./start.sh
```

### 查看状态

```bash
curl http://127.0.0.1:9090/api/status
./stats.sh
```

### 关闭 CPU 模块

```bash
curl -X POST http://127.0.0.1:9090/api/module/cpu \
  -H 'Content-Type: application/json' \
  -d '{"enabled":false}'
```

### 清理磁盘文件

```bash
curl -X POST http://127.0.0.1:9090/api/disk/clean
```

### 停止

```bash
./stop.sh
```

## 14. 一句话总结

这是一个面向 Linux 环境的资源负载模拟器，通过受控方式调节 CPU、内存和磁盘占用，把系统维持在目标负载区间，并尽量避免资源失控、误写盘、误暴露管理接口或停机不彻底等问题。
