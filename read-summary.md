# Resource Loader 概要说明

## 1. 项目是什么

`resource-loader` 是一个用于模拟服务器资源占用的 Java 应用。它会持续调节 `CPU`、`内存`、`磁盘` 三类资源，使系统尽量稳定在设定区间。当前默认值为：`CPU 40% ~ 70%`，`内存 60% ~ 80%`，`磁盘 60% ~ 80%`，默认硬上限为 `85%`。

适用场景：

- 政务云资源告警联调
- 容量评估与巡检验证
- 高负载场景模拟
- 监控阈值和自动化运维流程测试

## 2. 当前版本基线

- JDK: `17`
- Spring Boot: `3.5.11`
- 管理地址: `127.0.0.1:9090`
- 默认填充目录: 项目目录下 `resource-loader-fill/`
- CPU / 内存 / 磁盘支持分别配置目标区间和硬上限

## 3. 核心能力

- CPU 负载模拟
- 堆外内存占用模拟
- 磁盘文件填充模拟
- 动态目标漂移与随机扰动
- 本地接口控制运行参数和模块开关
- 启停脚本与资源统计脚本

## 4. 运行机制

系统每 `5s` 执行一轮控制：

1. 读取当前 CPU / 内存 / 磁盘使用率
2. 分别计算三个资源的下一目标值
3. 按目标差值增减负载

三个资源相互独立：

- CPU 变化快
- 内存变化中等
- 磁盘变化慢

这样可以让曲线更接近真实生产负载，而不是机械跳变。

## 5. 安全控制

当前实现具备以下保护：

- `82%` 进入预警区，开始主动减速
- `85%` 达到硬上限时，立即收缩或回收
- CPU 超限后 `dutyCycle` 直接减半
- 内存使用 `DirectByteBuffer`，关闭时主动释放
- 磁盘写入采用 `.tmp -> 原子改名`，避免半成品文件
- 磁盘写入过程中实时复检可用空间，进入预警区立即停写
- `/proc` 采集失败时回退到上次有效值
- 管理接口仅允许本机访问
- 停机时释放内存、停止写盘线程、按配置清理文件

## 6. 提供的脚本

### `start.sh`

- 校验 `JDK 17+`
- 计算 JVM Heap 和 DirectMemory
- 启动应用并写 PID 文件

### `stop.sh`

- 先发 `SIGTERM`
- 等待 `30s`
- 超时后再 `SIGKILL`

### `stats.sh`

- 输出当前机器 CPU 使用率
- 输出当前机器内存使用率
- 输出目标目录所在磁盘使用率

## 7. 本地接口

### 查询状态

```bash
curl http://127.0.0.1:9090/api/status
```

### 修改目标区间和间隔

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

### 开关模块

```bash
curl -X POST http://127.0.0.1:9090/api/module/cpu \
  -H 'Content-Type: application/json' \
  -d '{"enabled":false}'
```

### 清理填充文件

```bash
curl -X POST http://127.0.0.1:9090/api/disk/clean
```

## 8. 快速使用

```bash
cd resource-loader
mvn clean package -DskipTests
cp target/resource-loader.jar .
./start.sh
./stats.sh
curl http://127.0.0.1:9090/api/status
./stop.sh
```

## 9. 运行产物

运行后会生成：

- `resource-loader.log`
- `resource-loader.pid`
- `resource-loader-fill/`

这些文件已加入 `.gitignore`。

## 10. 使用建议

建议部署到专用测试节点或验证节点，不建议和核心业务长期混跑。原因不是程序失控，而是它本身的目标就是持续占用资源。

## 11. 详细文档

详细说明见同目录下：

- `README.md`
