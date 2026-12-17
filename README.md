# 生鲜即时配送调度系统

面向中小型生鲜零售 / 前置仓企业的调度管理系统，覆盖 **下单 → 自动派单 → 配送 → 库存** 全流程，提供 **PC 管理端** 与 **移动端（客户 / 配送员）** 两套界面。

- PC 管理端（Element Plus）：管理员、调度员使用，负责商品、订单、调度、配送、库存、统计、系统管理
- 移动端（Vant 4，`/m` 路由）：客户浏览商品、地图选点下单、查看/取消订单；配送员接收并处理自己的配送任务、导航、异常上报
- 客户下单后（PC 或移动端）立即自动派单；没有可用配送员时进入「待调度」，由调度员在 PC 端兜底分配

> 项目由原「预制菜调度管理系统」改造而来。商品模型已切换为生鲜商品（`t_dish`、`Dish`、`/dish` 等英文标识保持不变，历史数据与接口无需迁移）。

## 技术栈

| 层次 | 选型 |
| --- | --- |
| 后端 | JDK 17、Spring Boot 3.2.0、MyBatis-Plus 3.5.5、Druid、MySQL 8.0+、JWT（jjwt 0.12.3）、Knife4j 4.4（Swagger）、Hutool、Lombok |
| 前端 | Vue 3.3、Vite 4、TypeScript 5、Element Plus 2.11（PC）、Vant 4（移动端）、Pinia、Vue Router 4、Axios、ECharts 6、Sass、高德地图 JS SDK 2.0 |
| CI | GitHub Actions：push / PR 到 master 时执行 `npm ci` + `npm run build` |

> 不需要 Redis（代码与配置中无任何 Redis 依赖）。

## 环境要求

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | **17**（≥17，Spring Boot 3.2 要求） | 后端编译与运行 |
| Maven | 3.6+ | 后端构建 |
| Node.js | **18+**（建议 18 / 20 LTS） | 前端构建与 dev server |
| MySQL | **8.0+** | 业务数据库，库名 `goods_schedule`，字符集 `utf8mb4` |
| 网络 | 可访问外网 | 高德地图 SDK（`webapi.amap.com`） |

## 快速开始

### 1. 数据库

新建库（生成表结构 + 基础种子数据）：

```bash
mysql -uroot -p --default-character-set=utf8mb4 < backend/sql/init.sql
```

可选导入演示订单数据：

```bash
mysql -uroot -p --default-character-set=utf8mb4 goods_schedule < backend/sql/test_data.sql
```

已有库升级（按需执行，脚本可重复执行）：

```bash
mysql -uroot -p --default-character-set=utf8mb4 goods_schedule < backend/sql/upgrade_mobile.sql          # 客户账号 + 角色说明 + 配送员档案
mysql -uroot -p --default-character-set=utf8mb4 goods_schedule < backend/sql/upgrade_order_location.sql  # 订单经度/纬度字段
mysql -uroot -p --default-character-set=utf8mb4 goods_schedule < backend/sql/fix_demo_passwords.sql      # 演示账号密码统一为 123456
```

> `backend/sql/goods_schedule.sql` 是当前数据库的完整快照（DBX 导出，含 14 张表的建表语句与数据，不含 DROP TABLE），适合直接导入空库。已有旧「预制菜」库需保留历史订单时执行 `upgrade_to_fresh_goods.sql`。

### 2. 后端（8888）

修改 `backend/src/main/resources/application.yml` 中的数据库连接（默认 `root / 123456`，端口 3306），然后：

```bash
cd backend
mvn spring-boot:run
```

- 服务端口 `8888`，context-path `/api`
- 接口文档：http://localhost:8888/api/doc.html
- Druid 监控：http://localhost:8888/api/druid/（admin / admin123）
- 启动成功日志：`Started PrefabDishScheduleApplication`

### 3. 前端（8088，PC 与移动端共用）

```bash
npm install
npm run dev
```

- Vite 端口 `8088`（`vite.config.ts`），`/api` 代理到 `http://localhost:8888`
- PC 端：http://localhost:8088/
- 移动端登录页：http://localhost:8088/m/login（浏览器 F12 手机模拟即可查看）
- 真机访问：把 `vite.config.ts` 的 `host: 'localhost'` 改为 `'0.0.0.0'`，手机与电脑同一局域网访问 `http://<电脑IP>:8088/m/login`（HTTP 下浏览器定位不可用时会自动回退 IP 定位，仍可搜索/点选地图）

### 4. 演示账号（密码均为 `123456`）

| 角色 | 账号 | 入口 | 说明 |
| --- | --- | --- | --- |
| 管理员（role=0） | `admin` | PC `/` | 全部功能 |
| 调度员（role=1） | `scheduler01` / `scheduler02` | PC `/` | 订单、调度、配送、库存、统计 |
| 配送员（role=2） | `delivery01` ~ `delivery05` | 移动端 `/m/login` → 配送任务 | 只看/处理分配给自己的任务 |
| 客户（role=3） | `customer01` / `customer02` | 移动端 `/m/login` → 生鲜商城 | 下单、我的订单、取消 |

角色隔离：客户账号在 PC 登录会被引导到移动端；管理员/调度员没有移动端页面，会提示使用电脑端；客户与配送员的移动端接口在服务端按 JWT 角色校验，且只能访问自己的订单/任务。

## 功能说明

### PC 管理端

| 模块 | 功能 |
| --- | --- |
| 系统首页 | 今日订单/完成/待调度/配送中数量、库存预警、营业额、近 7 天趋势、订单状态分布、快捷入口 |
| 订单管理 | 订单列表（编号/客户/状态筛选）、新增订单（高德地图选点、商品明细）、订单详情、取消、状态更新 |
| 调度管理 | 调度任务列表、待调度订单（**自动分配** / 批量调度 / 单个调度）、任务分配（选择配送员，弹窗显示任务数） |
| 配送管理 | 配送任务列表与详情、配送人员管理、空闲/配送中/休息状态切换、轨迹页面（占位） |
| 库存管理 | 库存列表、出入库记录、预警列表 |
| 统计分析 | 数据概览、订单统计、调度统计、库存统计 |
| 系统管理 | 用户管理（含客户角色）、数据字典、商品管理（分类、上下架、生鲜属性、库存） |

### 移动端（`/m`）

| 角色 | 页面 | 功能 |
| --- | --- | --- |
| 客户 | 生鲜商城 `/m/customer/home` | 分类筛选、搜索、加购物车、按库存限购、确认订单面板（联系人/手机号/配送区域/配送地址/期望送达时间/备注）、**地图选点**、提交订单（自动派单） |
| 客户 | 我的订单 `/m/customer/orders` | 按状态分页筛选、查看详情、取消订单（待调度/已调度可取消） |
| 客户 | 订单详情 `/m/customer/order/:id` | 状态卡片、进度步骤、商品清单、配送信息、地图位置查看、取消 |
| 客户 | 我的 `/m/customer/mine` | 个人资料、我的订单、去下单、退出登录 |
| 配送员 | 配送任务 `/m/courier/tasks` | 工作台统计（待取货/配送中/今日完成）、按状态分页（待取货/配送中/已送达/异常）、开始配送、确认送达、异常上报、联系客户 |
| 配送员 | 任务详情 `/m/courier/task/:id` | 客户信息、订单信息、开始配送/确认送达、**导航**（唤起高德地图）、联系客户 |
| 配送员 | 我的 `/m/courier/mine` | 接单状态开关（上班/休息）、配送数据、退出登录 |

## 业务规则

### 订单与库存

- 订单状态：`0-待调度 1-已调度 2-配送中 3-已完成 4-已取消`
- 下单时按商品当前库存扣减（`t_inventory`）并写入库存流水；库存不足报错
- 取消订单（仅状态 0/1）时补回库存；状态 ≥2 不允许取消
- 完成配送后订单状态置 3，记录实际送达时间

### 调度与自动派单

调度任务状态：`0-待分配 1-已分配 2-执行中 3-已完成 4-已取消`；配送任务状态：`0-待取货 1-配送中 2-已送达 3-异常`。

PC 端新增订单、移动端客户下单后，都会调用 `AutoDispatchService` 立即自动派单：

1. 复用/创建调度任务
2. 选择配送员：已绑定登录账号（`t_delivery_person.user_id` 非空）、未处于「休息」（`status != 2`），按当前任务数升序、id 升序取第一个
3. 创建配送任务（待取货），订单状态置「已调度」，配送员 `current_task_count + 1`、`status = 1`
4. 没有可用配送员时，订单保留「待调度」，返回提示「暂无可用配送员」；PC「待调度订单」页可点「自动分配」批量补救

- 开关：`application.yml` 中 `dispatch.auto-assign-on-create`（默认 `true`），设为 `false` 则全部回到人工调度
- 客户取消订单 / 配送员上报异常：未完成的配送任务置为异常、调度任务取消并清空指派人、配送员任务额度归还；异常单的订单退回「待调度」，可重新自动分配
- `/schedule/available-persons` 返回「已绑定账号且未休息」的配送员，按任务数升序
- 配送员在移动端切换「休息」后不再参与自动派单和手工待选列表

### 地图选点

- PC 端 `src/components/MapPicker.vue`（Element Dialog）与移动端 `src/components/MobileMapPicker.vue`（Vant 全屏弹层）共用 `index.html` 加载的高德 SDK（Geocoder / PlaceSearch）
- 支持：关键字搜索、地图点击/拖动选点、重新定位（浏览器定位失败回退 IP + 城市中心）、逆地理编码回填地址与区县
- 选点结果写入订单 `t_order.longitude / latitude`；配送员任务详情据此显示「导航」按钮，客户订单详情显示「查看地图选点」
- 高德 Key 与安全密钥在 `index.html` 中配置（`key` 与 `window._AMapSecurityConfig.securityJsCode`），换 Key 时需在高德控制台配置域名白名单

## 数据库

库名 `goods_schedule`，共 14 张表：

| 表 | 说明 |
| --- | --- |
| `t_user` | 用户，role：0 管理员 / 1 调度员 / 2 配送员 / 3 客户 |
| `t_dict_type` / `t_dict_data` | 数据字典 |
| `t_dish_category` / `t_dish` | 生鲜商品分类、商品（含规格、保质期、储存温层、产地、损耗率） |
| `t_inventory` / `t_inventory_record` | 库存、出入库流水 |
| `t_order` / `t_order_item` | 订单（含 `longitude` / `latitude`）、订单明细 |
| `t_schedule_task` / `t_schedule_log` | 调度任务、调度日志 |
| `t_delivery_person` / `t_delivery_task` / `t_delivery_track` | 配送人员、配送任务、轨迹表 |

`t_user.role` 说明：0-管理员、1-调度员、2-配送员、3-客户。`t_delivery_person.user_id` 关联登录账号（自动派单只选已关联账号的配送员）。

## 后端接口概览

所有接口前缀 `/api`（服务端口 8888）。除登录、注册、接口文档、商品图片（`/file/image/**`）外均需请求头 `Authorization: Bearer <token>`，JWT 有效期 7 天。

| 模块 | 路径前缀 | 说明 |
| --- | --- | --- |
| 用户 | `/user/**` | 登录、注册、当前用户、用户管理、改密 |
| 商品 | `/dish/**` | 商品/分类 CRUD、上架列表、状态 |
| 订单 | `/order/**` | 列表、详情、创建（自动派单）、取消、待调度列表 |
| 调度 | `/schedule/**` | 任务列表/创建、待分配、分配、批量调度、自动分配、可用配送员 |
| 配送 | `/delivery/**` | 配送人员与任务管理、开始/完成配送、状态 |
| 库存 | `/inventory/**` | 库存列表、预警、记录、出入库 |
| 统计 | `/statistics/**` | 概览、订单、调度、库存统计 |
| 字典 | `/dict/**` | 字典类型与数据 |
| 文件 | `/file/**` | 图片上传与访问 |
| 移动端 | `/mobile/**` | 移动端专用接口（见下） |

移动端接口（`MobileController`）：

| 方法 | 路径 | 角色 | 说明 |
| --- | --- | --- | --- |
| GET | `/mobile/profile` | 登录用户 | 当前用户资料 |
| GET | `/mobile/customer/home` | 客户 | 分类 + 上架商品（含库存） |
| POST | `/mobile/customer/orders` | 客户 | 下单并自动派单，返回派单结果 |
| GET | `/mobile/customer/orders` | 客户 | 我的订单（分页 + 状态筛选） |
| GET | `/mobile/customer/orders/{id}` | 客户 | 我的订单详情（仅本人） |
| PUT | `/mobile/customer/orders/{id}/cancel` | 客户 | 取消我的订单（同步释放配送任务） |
| GET | `/mobile/courier/tasks` | 配送员 | 我的配送任务（分页 + 状态筛选） |
| GET | `/mobile/courier/tasks/{id}` | 配送员 | 我的任务详情（仅本人） |
| PUT | `/mobile/courier/tasks/{id}/start` | 配送员 | 开始配送 |
| PUT | `/mobile/courier/tasks/{id}/complete` | 配送员 | 确认送达 |
| PUT | `/mobile/courier/tasks/{id}/exception` | 配送员 | 异常上报（释放额度、订单退回待调度） |
| GET | `/mobile/courier/summary` | 配送员 | 工作台统计 |
| PUT | `/mobile/courier/status/{status}` | 配送员 | 工作状态 0-空闲 1-配送中 2-休息 |

## 目录结构

```
a-a-a/
├── backend/                           # Spring Boot 后端
│   ├── sql/                           # 建库、升级、修复与数据库快照脚本
│   ├── src/main/java/com/prefab/
│   │   ├── controller/                # Order / Schedule / Delivery / Mobile / Dish / Inventory / Statistics / User / Dict / File
│   │   ├── service/                   # AutoDispatchService（自动派单）、OrderService、UserService
│   │   ├── entity/ mapper/ dto/ vo/   # 数据模型与查询对象
│   │   ├── config/                    # CORS、拦截器、MyBatis-Plus、Jackson
│   │   ├── interceptor/               # JWT 拦截器
│   │   └── common/ exception/ utils/  # 统一响应、异常处理、JWT 工具
│   └── src/main/resources/application.yml
├── src/                               # Vue 3 前端（PC + 移动端）
│   ├── api/                           # 接口封装（mobile.ts 移动端、order.ts、schedule.ts 等）
│   ├── components/                    # MapPicker（PC 地图选点）、MobileMapPicker（移动端）
│   ├── router/                        # 路由与权限守卫（PC / 移动端分流）
│   ├── stores/                        # Pinia 状态
│   ├── styles/                        # main.scss（PC 主题）、mobile.scss（移动端）
│   ├── types/                         # 全局类型（含 AMap 声明、移动端类型）
│   ├── utils/                         # request.ts（Axios 封装）、mobileStatus.ts
│   └── views/
│       ├── dashboard/ order/ schedule/ delivery/ inventory/ statistics/ system/ login/ register/
│       └── mobile/
│           ├── login/ layout/
│           ├── customer/              # home / orders / order-detail / mine
│           └── courier/               # tasks / task-detail / mine
├── docs/mobile-preview/               # 移动端页面预览截图
├── .github/workflows/ci.yml           # GitHub Actions：npm ci + npm run build
├── index.html                         # 高德地图 SDK 引入
├── vite.config.ts                     # 端口 8088、/api 代理到 8888
└── package.json                       # 前端脚本与依赖
```

## 脚本与构建

```bash
npm run dev         # 启动前端开发服务器（8088）
npm run build       # 类型检查 + 打包（输出 dist/）
npm run build-only  # 仅打包
npm run type-check  # 仅类型检查（vue-tsc）
npm run preview     # 预览构建产物
```

后端打包：`cd backend && mvn -DskipTests package`（生成可执行 jar）。

移动端预览截图脚本：`node screenshot-mobile.js`（需先启动前端，Playwright Chromium 已安装），输出到 `docs/mobile-preview/`。PC 端架构/ER/流程图可打开仓库根目录的 `architecture.html`、`er-diagram.html`、`flowchart.html`，或用 `node screenshot.js` 生成 PNG。

CI：`.github/workflows/ci.yml` 在 push / PR 到 `master` 时运行 `npm ci` + `npm run build`。

## 已知限制

- 配送轨迹（`/delivery/task/{id}/track`、`/delivery/task/location`）与调度日志当前为占位实现，返回空数据
- 订单导入/导出、超时订单接口目前为占位/简化实现
- 移动端暂未提供客户注册入口，新客户账号需在 PC「系统管理 → 用户管理」中创建（角色选「客户」）
- 配送员异常单重新自动分配时按「最闲」选人，不排除刚报异常的配送员
