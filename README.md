<div align="center">

<img src="docs/images/cover.png" alt="ZhiPai APS Cover" width="100%" />

# 智排 APS · ZhiPai APS

**基于 Java 17 + OptaPlanner 9.44 (Bavet) 的开源有限产能排程引擎与在线交互沙盘**

零数据库依赖 · 一行 Docker 10 秒跑起 · 纯 Java 低内存约束求解 · 单表 Excel 智能列名映射

[![CI](https://github.com/chaoking320/zhipai-aps/actions/workflows/ci.yml/badge.svg)](https://github.com/chaoking320/zhipai-aps/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](#)
[![OptaPlanner](https://img.shields.io/badge/OptaPlanner-9.44%20Bavet-10b981.svg)](#)
[![React](https://img.shields.io/badge/React-19%20%2B%20TypeScript-38bdf8.svg)](#)
[![Live Demo](https://img.shields.io/badge/Live%20Demo-aps.demo.shanyiai.site-2563eb.svg)](https://aps.demo.shanyiai.site)

**[⚡ 在线免登录体验沙盘](https://aps.demo.shanyiai.site)** &nbsp;|&nbsp; **[📖 深度设计长文](https://shanyiai.site/article/zhipai-aps)** &nbsp;|&nbsp; **[🌐 作者站点](https://shanyiai.site/opensource)**

**简体中文** | [English](README_EN.md)

</div>

---

## 为什么做 ZhiPai APS？

很多离散制造车间（机加、注塑、电子 SMT）每天都被同一组问题折磨：

1. **在制品（WIP）不能乱动**：车间已经开干的半成品必须锁定，重排绝不能把正在跑的机台打断；
2. **停工待料**：Excel 排产只管往空闲机台上塞，忘了采购毛坯/芯片还没到厂；
3. **换模换色浪费**：注塑厂黑料换白料洗机 120 分钟、机加钛合金换铝合金换刀 75 分钟，人工靠拍脑袋排序白白烧掉产能；
4. **老板临时插急单**：口头答应交期后，才发现连累了 3 张老订单延期。

**ZhiPai APS** 用工业级组合优化求解器 **OptaPlanner 9.44（纯 Java Bavet 引擎）** 把上述 4 个痛点全部落成可验证、可解释的约束求解模型，并配上自研 SVG 交互甘特图和**浏览器本地单表 Excel 智能映射**——无需先建五张基础表，拖入任意 Excel 表头 30 秒就能跑出优化方案。

---

## 实机截图预览

### 1. 精密机加工厂（7 台机台 × 47 道待排工序 + 4 道 WIP 锁单 + 3 项 PO 到货卡点）
![精密机加工厂全览](docs/images/shot-01-cnc-overview.png)

### 2. 一键切换「传统人工 / Excel 排队翻车态」（直观暴露缺料虚排红框）
![传统排队缺料虚排](docs/images/shot-02-greedy-disaster.png)

### 3. 注塑模具车间（自动同色合批，直接算出省下的洗机换色成本 ¥）
![注塑车间换色省钱](docs/images/shot-03-injection-savings.png)

### 4. What-if 老板插 VIP 急单波及清单 + 一键开启加班救火
![VIP 急单波及清单](docs/images/shot-04-rush-overtime.png)

### 5. 100% 真后端 OptaPlanner (Bavet) 实算遥测 & 10 条约束校验报告
![后端求解遥测报告](docs/images/shot-05-telemetry-modal.png)

### 6. 极简单表 Excel 导入（浏览器本地 SheetJS 解析，任意 ERP 表头自动猜列）
![Excel 智能列名映射](docs/images/shot-06-excel-mapping.png)

---

## 10 秒快速启动（零 MySQL / 零 Redis 依赖）

### 方式一：Docker Compose（推荐）

```bash
git clone https://github.com/chaoking320/zhipai-aps.git
cd zhipai-aps
docker compose up -d
```

启动完成后访问：`http://localhost:8088`

### 方式二：本地开发模式

```bash
# 1. 启动后端（端口 8080，纯内存无状态求解）
cd backend
mvn spring-boot:run

# 2. 启动前端（端口 5173，自动代理 /api -> 8080）
cd ../frontend
npm install --legacy-peer-deps
npm run dev
```

---

## 核心约束模型（6 硬约束 + 4 软目标）

| 级别 | 编号 | 约束名称 | 说明 |
|---|---|---|---|
| 硬约束 | H1 | 资源有效性 | 工序只能分配给其合法可选机台列表 |
| 硬约束 | H2 | 资源时间互斥 | 同一机台任意两道工序时间绝不重叠 |
| 硬约束 | H3 | 工序顺序依赖 | 同一工单内后道工序不得早于前道工序结束 |
| 硬约束 | H4 | 班次日历 / 停机避让 | 支持多时段班次、午休跳过、周末停工、加班与故障停机窗 |
| 硬约束 | H5 | 设备技能匹配 | 例如五轴精铣只能分配给具备 `S_5AXIS` 技能的机台 |
| 硬约束 | H6 | 物料齐套 & 在制锁定 | 支持 `earliestStartMillis` 采购 PO 到货时间窗与 WIP 锁定 |
| 软目标 | S1 | 交期拖期加权惩罚 | 高优/特急工单拖期惩罚倍增 |
| 软目标 | S2 | 加权总工期最小化 | 压缩整体 Makespan，高优工单尽量早完工 |
| 软目标 | S3 | 首选设备偏好 | 优先分配到主推荐设备（`is_primary`） |
| 软目标 | S4 | 换线/洗机损耗最小化 | 鼓励同品类/同色号在同机台连续成批生产 |

---

## 常见技术疑问（FAQ）

### Q1：排程系统有用 Java 的吗？一般不是都用 C++ 吗？

这两类场景在工业界分工非常明确：
- **C++ 主场**：通用数学规划求解器内核（如 Gurobi、CPLEX、Google OR-Tools CP-SAT、HiGHS），面对数万变量以上的线性/整数规划，微秒级 SIMD 矩阵运算是刚需。
- **Java (JVM) 主场**：企业级离散制造 APS 与元启发式排程。红帽开源的 **OptaPlanner** 及其后续演进 **Timefold Solver** 都是纯 Java。对于离散制造单车间（几十台机台、数百到数千道工序），真正的工程瓶颈在于**非标准工艺约束的频繁变更**以及模型的可读性与长期可维护性。纯 Java 配合 **Bavet** 增量约束流引擎在 JIT 预热后每秒即可评估数百到数千次排程移动，既避免了跨进程序列化与 C++ 维护成本，也足够覆盖绝大多数离散车间。

### Q2：部署这套排程引擎需要独立集群或高配服务器吗？

不需要。ZhiPai APS 以零外部数据库依赖的单体方式独立运行，并内置三层轻量化工程护栏：
1. **纯 Java Bavet 引擎**：将 `ConstraintStreamImplType` 切到 `BAVET`，去掉 Drools 运行时动态编译开销，实测求解器常驻内存增量仅约 **`20.4 MiB`**；
2. **串行求解保护**：`Semaphore(1)` + 单次 `3s`（`1s` 无改进提前收敛）硬熔断，杜绝并发打爆 CPU 与堆内存；
3. **SHA-256 问题哈希 LRU 缓存**：相同剧本与参数组合自动命中服务端内存缓存（实测 `3,853ms → 232ms`）。

---

## Open-Core 边界说明：社区开源版 vs 商业增强版

| 能力模块 | 社区开源版（本仓库 · Apache-2.0） | 商业增强版 / 源码授权 |
|---|---|---|
| 求解内核 | OptaPlanner 9.44 Bavet（6硬4软 + 单层 PO 齐套） | 双/多资源联合约束（机台+模具+技工）、拆批搭接、正倒排混合 |
| 物料与计划 | 单表 Excel 智能列名映射导入/导出 | 多级 BOM（LLC 低层码）MRP 联动动态齐套、增量局部重排 |
| 车间闭环 | 3 套高密度行业剧本 + 交互 SVG 甘特图 | 多租户权限、MES 扫码报工 + 异常安灯呼叫自动重排 |
| 外部集成 | 纯内存无状态 API | 金蝶 / 用友 / 钉钉 / REST / JDBC 双向连接器 |

如需商业源码授权、高级多资源约束定制或车间排产落地交流，欢迎访问：**[https://shanyiai.site/about](https://shanyiai.site/about)**

---

## 开源许可

本项目基于 [Apache-2.0](LICENSE) 协议开源。如果对你有帮助，欢迎点一个 ⭐ Star！
