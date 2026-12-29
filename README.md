# trojan-client-netty

一直想用java写一个trojan客户端，但是似乎一直没人搞，连个借鉴都没有。。。
研究了下trojan协议，仔细看下其实比socks5协议简单很多，
这里使用socks5或者http协议做本地服务器代理，使用trojan协议作为科学上网客户端，如果启用trojan，一定要确保有个远端trojan服务端。

相关设计详见我的博客文章：

[使用netty实现socks5协议](http://blog.kdyzm.cn/post/70)

[使用netty实现socks5+trojan混合协议trojan客户端](http://blog.kdyzm.cn/post/71)

|版本号|说明|
|---|---|
|v1.0|实现Socks5无认证服务端|
|v2.0|1. 集成spring<br/>2. 新增配置文件<br/>3. 实现用户认证|
|v3.0|新增黑名单功能|
|v4.0|socks5代理集成trojan客户端|
|v5.0|实现pac模式，删除黑名单功能，统一集成到pac文件|
|v5.1|集成http/https本地代理|
|v6.0|http/https代理集成trojan客户端|
|v7.0|完整规则路由：域名/IP/Geo 规则、rules.yml、Geo 数据下载与网页配置|
|v7.1|运行期文件统一到 data 目录，blacklist.html 随 jar 发布|

## 一.项目运行

项目启动方法：

```bash
mvn clean package
```

打包完成之后使用`java -jar` 命令启动即可

温馨提示：windows环境无法直接使用该程序，需配合 [Proxifier](https://www.proxifier.com/download/) 软件一起使用

### 首次启动

```bash
mkdir -p data
cp config.example.yml data/config.yml
cp users.properties.example data/users.properties
cp pac.txt.example data/pac.txt
# 编辑 data/config.yml 填写 trojan.server.host / password
java -jar target/trojan-client-netty-1.0-SNAPSHOT.jar
```

> 发布时把 `target/trojan-client-*.jar` 与三个 `.example` 复制到同一目录，之后所有命令都基于该目录执行。

PowerShell：

```powershell
New-Item -ItemType Directory -Force data | Out-Null
Copy-Item config.example.yml data/config.yml
Copy-Item users.properties.example data/users.properties
Copy-Item pac.txt.example data/pac.txt
# 编辑 data/config.yml 填写 trojan.server.host / password
java -jar target/trojan-client-netty-1.0-SNAPSHOT.jar
```

`config.yml` 与 `users.properties` 含密码，Linux/多用户主机建议限制权限：

```bash
chmod 700 data
chmod 600 data/config.yml data/users.properties
```

数据目录默认是启动目录下的 `data/`（v7.1 起全部运行期文件都放在这里），可通过以下任一方式覆盖（优先级从高到低）：

```bash
java -Dtrojan.data.dir=/opt/trojan/data -jar target/trojan-client-netty-1.0-SNAPSHOT.jar
TROJAN_DATA_DIR=/opt/trojan/data java -jar target/trojan-client-netty-1.0-SNAPSHOT.jar
```

PowerShell 环境变量写法：`$env:TROJAN_DATA_DIR = 'D:\trojan\data'`，随后正常 `java -jar ...`。

使用自定义数据目录时，把下文所有 `data` 替换成实际目录（程序启动报错时会打印解析后的绝对路径与可直接执行的命令）。

`data/config.yml` 内的相对路径（`users.properties`、`pac.txt`、rules、geo）一律相对数据目录解析；需要引用数据目录之外的文件时写绝对路径。

### 从旧版（根目录散放）迁移

新版启动时若发现根目录仍有 `config.yml`、`users.properties`、`pac.txt`、`rules.yml`、`geoip.dat`、`geosite.dat`、`geo-meta.properties` 或 `logs/`，且数据目录还没有 `config.yml`，会直接报错并打印迁移命令，不会自动移动文件；数据目录已就绪时这些旧文件只会告警并被忽略。手动迁移示例（`DATA_DIR` 填实际数据目录，默认 `./data`）：

Git Bash / macOS / Linux：

```bash
DATA_DIR="$(pwd)/data"
mkdir -p "$DATA_DIR"
for f in config.yml users.properties pac.txt rules.yml geoip.dat geosite.dat geo-meta.properties; do
  [ -e "$f" ] && mv "$f" "$DATA_DIR"/
done
[ -d logs ] && mv logs "$DATA_DIR"/logs
```

PowerShell：

```powershell
$DATA_DIR = Join-Path (Get-Location) 'data'
New-Item -ItemType Directory -Force $DATA_DIR | Out-Null
$files = 'config.yml','users.properties','pac.txt','rules.yml','geoip.dat','geosite.dat','geo-meta.properties'
foreach ($f in $files) { if (Test-Path $f) { Move-Item $f $DATA_DIR } }
if (Test-Path logs) { Move-Item logs (Join-Path $DATA_DIR 'logs') }
```

### Docker

```bash
docker build -t trojan-client .
docker run --rm -v "$(pwd)/data:/app/data" -p 10808:10808 -p 10809:10809 -p 10810:10810 trojan-client
```

> `-p` 冒号后的容器端口必须与 `data/config.yml` 的 `server.port.socks5` / `server.port.http` 一致（仓库示例是 10808/10809；如果你沿用旧的 10818/10819，请同步调整）。

镜像工作目录为 `/app`，运行期数据固定读取 `/app/data`（镜像内已设置 `TROJAN_DATA_DIR=/app/data`）。镜像本身不包含运行期文件或 `.example` 模板，首次使用必须先在宿主机准备好 `data/config.yml`、`data/users.properties`、`data/pac.txt`（可复制仓库根目录的示例文件）再挂载启动；`data/` 为空时容器会打印初始化指引后退出。

> 启动时必须挂载数据目录（`-v <host>/data:/app/data`）。不挂载时数据会写入容器层，`--rm` 后会丢失。

> 旧版按文件挂载的方式（`-v config.yml:/config.yml`、`-v users.properties:/users.properties`）已不再适用，请改为挂载整个 `data/` 目录。

> 容器内管理页默认绑定 `127.0.0.1`，要让宿主机通过 `-p 10810:10810` 访问，需要把 `data/config.yml` 的 `monitor.host` 改为 `0.0.0.0`。该端口没有账号认证，暴露后同网络任何人都能修改规则；不需要管理页时请去掉 `-p 10810:10810`。

## 二.配置文件详解

|配置文件名|配置文件描述|
|---|---|
|trojan-client-netty-*.jar|程序本体，内部已包含管理页面与 blacklist.html|
|config.example.yml / users.properties.example / pac.txt.example|首次安装模板，复制到 data/ 后按需修改|
|data/config.yml|主配置（含 trojan 凭据，勿提交）|
|data/users.properties|默认的授权用户文件|
|data/pac.txt|默认的地址行为控制名单（v7.0 起仅用于首次迁移，可为空）|
|data/rules.yml|规则路由配置文件，v7.0 起实际生效的规则来源，首次启动时由 pac.txt 迁移生成（详见下文《4.rules.yml》）|
|data/geoip.dat / data/geosite.dat / data/geo-meta.properties|GeoIP / GeoSite 数据与元信息，可在配置页手动或定时更新（详见下文《四、网页配置与 Geo 数据》）|
|data/geo-settings.yml|Geo 下载方式（直连 / 本地 HTTP 代理 / 自定义 HTTP 代理，含可选的代理用户名密码）与定时更新计划（启用开关 + cron），由配置页保存|
|data/geo-history.jsonl|Geo 更新历史（JSON Lines），最多保留最近 100 条，由配置页展示|
|data/nodes.yml|节点与订阅记录（手动新增的 VLESS / Hysteria2 节点、订阅来源节点与订阅元信息），原生 Trojan 不写入此文件|
|data/core/|sing-box 内核目录：`core/<platform>/sing-box(.exe)` 为内核二进制，`core/sing-box/config.json` 为当前节点运行配置，`core/sing-box/sing-box.log` 为内核日志|
|data/core-settings.yml|内核设置（手动指定的 sing-box 二进制路径）|
|data/logs/|运行日志|

> 所有相对路径均相对数据目录（默认 `./data`）。旧版根目录散放的文件需要手动迁移，见上文《从旧版（根目录散放）迁移》。

### 1.config.yml

```yaml
#设置端口号
server:
  port:
    socks5: 10808
    http: 10809

#代理模式有 pac|global|direct三种
proxy:
  mode: global

socks5:
  authentication:
    #true或者false，是否启用认证的开关
    enabel: true
    #socks5认证信息文件，当authentication配置项为true时生效，表示授权用户文件路径，存储着用户名:密码键值对
    #相对路径以 data 目录为基准；需要放到 data 之外时请写绝对路径
    path: ./users.properties

trojan:
  #trojan密码，用于trojan协议握手
  password: 密码
  server:
    #trojan服务端域名
    host: 服务器域名
    #trojan服务端tls端口号
    port: 443

#pac文件路径，0：直连；-1：拒绝连接；1：代理连接
pacfile:
  path: ./pac.txt
```

### 2.users.properties

用户授权文件，里面为`用户名=密码`格式的键值对，用于socks5认证

### 3.pac.txt

> 注意：v7.0 起 pac.txt 仅用于首次迁移，实际生效的是 rules.yml（见 4.rules.yml）。

该文件是pac文件，里面均为`域名:1|0|-1`格式的记录,1表示使用代理连接，0表示直连，-1表示拒绝连接。 例如`baidu.com:-1`表示不允许连接baidu.com域名。

请求地址在pac名单中的按照名单中指定的值确定行为，如果请求的地址不在该名单中，默认行为取决于代理模式

- 如果代理模式是global，默认行为是走代理
- 如果代理模式是pac，默认行为是直连
- 如果代理模式是direct，默认行为是直连

该文件也是域名黑名单配置文件，在`proxy.mode`的三种代理模式之前生效

在黑名单中的请求，如果是http请求，则会返回一个提示页面在黑名单中拒绝访问；如果是https请求或者其它任何协议的请求，直接拒绝连接。

### 4.rules.yml

首次启动时若 `rules.yml` 不存在，程序会自动把 `pac.txt` 迁移为按域名长度降序排列的 `DOMAIN-SUFFIX` 规则；之后以 `rules.yml` 为唯一事实来源，`pac.txt` 不再生效。

`rules.yml` 由 `/config` 页面维护，格式如下：

```yaml
mode: rule            # rule | global | direct；pac 是 rule 的兼容别名
final: direct         # 仅 rule 模式使用
domainStrategy: as-is # as-is | ip-if-non-match
rules:
  - "GEOSITE,category-ads-all,BLOCK"
  - "DOMAIN-SUFFIX,google.com,PROXY"
  - "IP-CIDR,192.168.0.0/16,DIRECT"
  - "GEOIP,cn,DIRECT"
  - "DOMAIN-REGEX,^.*[.]cn$,DIRECT"
```

- 规则按顺序匹配，首条命中即生效：域名规则按顺序先匹配；未命中且策略为 `ip-if-non-match` 时，再按顺序匹配 IP 规则（因此靠前的 IP 规则不会先于后面的域名规则生效）。
- 支持 `DOMAIN`、`DOMAIN-SUFFIX`、`DOMAIN-KEYWORD`、`DOMAIN-REGEX`、`IP-CIDR`、`IP-CIDR6`、`GEOIP`、`GEOSITE`。
- `direct` 模式只保留 `BLOCK` 规则，其余一律直连；`global` 未命中一律代理。
- `rules.yml` 中缺失的 `mode` / `final` / `domainStrategy` 按 `config.yml` 的 `routing.*` 逐字段兜底；`routing.*` 也缺省时，mode 沿用 `proxy.mode`（`pac` 视作 `rule`），final=direct、domainStrategy=as-is（详见下文《四、网页配置与 Geo 数据》）。
- `ip-if-non-match` 会在域名规则未命中时本地解析 DNS，再匹配 IP 规则；会产生本地 DNS 查询。

## 三、注意事项

### 1.连接速度缓慢，有些网页打不开

使用官方提供的v2rayN等工具速度很快，但是使用这个程序速度很慢甚至打不开一些网页，造成这个的原因在于 Proxifier没设置好，一定要注意使用代理的dns设置，菜单：Profile->Name Resolution
取消`Detect DNS settings automatically`选项，勾选`Resolve hostnames through proxy`，之后就好了


### 2.补充本项目的作用图例：

![image-20250123171816933](https://blog.kdyzm.cn/blog/public/2025/01/23/143e44b6-e023-4dab-b516-1ee1ccc5fb9e.png)

## 四、网页配置与 Geo 数据

- 连接监控：`http://127.0.0.1:10810/`
- 规则配置：`http://127.0.0.1:10810/config`
- 代理节点：`http://127.0.0.1:10810/nodes`（多协议节点、订阅导入与内核设置，详见下文《六、多协议节点》）
- 配置页可编辑规则、模式、final、域名策略，并手动或定时更新 `geoip.dat` / `geosite.dat`。
- 默认 Geo 源为 `Loyalsoldier/v2ray-rules-dat` 的 GitHub Releases，可在 `config.yml` 中用 `geo.geoip.url` / `geo.geosite.url` 替换为镜像。
- Geo 页签的“下载设置”可选择下载方式：
  - `直连下载`：直接访问 Geo 源；
  - `本地 HTTP 代理`：通过本机正在运行的 HTTP 代理端口（`server.port.http`）下载，适合需要经代理访问 GitHub 的环境；
  - `自定义 HTTP 代理`：填写 `http://host:port`，可选填写代理用户名/密码（HTTP Basic）。密码保存后不会回显；留空表示保持原密码，勾选“清除已保存密码”可删除。修改用户名后留空密码会清除旧密码，避免把旧密码配给新用户名。
  - 使用带认证的 HTTP 代理下载 `https://` 源时，程序会在启动早期放开 JDK 8 默认禁用的 CONNECT 隧道 Basic 认证（`jdk.http.auth.tunneling.disabledSchemes`）；如你在启动参数中显式设置了该属性，则尊重你的设置。
  - 设置保存在 `data/geo-settings.yml`，下次下载生效。首次启动且 dat 缺失时，下载会推迟到代理端口绑定完成后执行，因此“本地 HTTP 代理”模式在首次启动时也可用。
- Geo 页签「检查并更新」右侧的「自动更新」按钮可设置定时计划：
  - Cron 表达式采用 Quartz 风格 6~7 字段（秒 分 时 日 月 周 [年]），支持 `* ? , - / L W #`；弹框内置 7 个页签的图形生成器，并实时显示未来 5 次运行时间。
  - 保存后立即重排任务、无需重启；`scheduleEnabled` 与 `scheduleCron` 保存在 `data/geo-settings.yml`（手写该文件时建议给 cron 加单引号，程序也能兼容未加引号的写法）。
  - 按上次成功下载时间推算错过的触发点：容器停机错过某次计划时，启动后会补一次；频繁重建容器也不会因为倒计时被清零而永不更新。
  - 页面保存过调度配置后以其为准；从未保存过时回退 `config.yml` 的 `geo.update.intervalHours`：0 关闭；小于 24 按小时生成；大于等于 48 按 `N/24` 天间隔近似生成（cron 步长在自然月/日边界会归零，跨月最后一段间隔可能略短）；24~47 每天 03:00。
  - Cron 表达式必须包含 6 或 7 个字段，且必须存在未来触发时间；语法合法但永不运行的表达式（如 2 月 31 日、已过去的年份）会被拒绝保存。
  - Cron 解析使用从 [xxl-job](https://github.com/xuxueli/xxl-job)（Apache License 2.0）引入的 Quartz `CronExpression`，源码在 `geo/cron/CronExpression.java`。
- 每次启动下载、定时更新或手动更新都会向 `data/geo-history.jsonl` 追加一条 JSON 记录（时间、触发方式、结果、耗时、两个文件大小、下载方式、错误信息），最多保留 100 条，配置页 Geo 页签底部展示最近 50 条。
- `config.yml` 新增可选配置（不写则使用下述默认/兜底值）：

```yaml
rules:
  path: ./rules.yml

geo:
  geoip:
    path: ./geoip.dat
    url: https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat
  geosite:
    path: ./geosite.dat
    url: https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat
  update:
    # 仅作为页面未保存过定时计划时的默认值；页面保存后以 geo-settings.yml 为准
    intervalHours: 24
  download:
    timeoutMillis: 60000

dns:
  servers: ""           # 逗号分隔，如 "1.1.1.1,8.8.8.8:53"；空 = 系统 DNS
  timeoutMillis: 3000
  cacheTtlSeconds: 300
  resolveIpv6: false

routing:                # 可选；rules.yml 首次生成时的初始值，并作为缺失字段的兜底
  mode: rule
  final: direct
  domainStrategy: as-is
```

省略 `routing.*` 时，初始 mode 沿用 `proxy.mode`（`pac` 视作 `rule`），final=direct、domainStrategy=as-is；这些值也会作为 rules.yml 缺失字段的兜底（每次加载都按字段逐个兜底，并非只在首次生成时生效）。

上面 `rules.path`、`geo.geoip.path`、`geo.geosite.path` 的相对路径同样以数据目录为基准，默认即 `data/rules.yml`、`data/geoip.dat`、`data/geosite.dat`。

> 安全提示：配置接口复用 `monitor.host` / `monitor.port`，默认只绑定 `127.0.0.1`。若把 `monitor.host` 改为 `0.0.0.0`，局域网内任何人都能访问配置页并修改规则；程序没有账号认证，请勿在不可信网络暴露该端口。写接口要求 `X-Routing-Admin: 1` 请求头，可阻止跨站伪造，但不能替代网络层访问控制。请使用 IP 或 localhost 访问管理页，不要使用域名（防 DNS rebinding）。

> Geo 下载设置里的代理密码以明文保存在 `data/geo-settings.yml`，请像 `config.yml` 一样保护数据目录，不要提交到版本库或分享给他人。

## 五、JVM 监控

连接监视页（`http://127.0.0.1:10810/`）顶部新增 JVM 监控区：

- 每 1 秒采样一次，保留最近 1 小时的原始样本（3600 个）；页面提供 5m / 15m / 30m / 1h 时间窗，曲线每秒左移。
- 启动至今汇总包括：运行时长、进程/系统 CPU、堆使用与峰值、线程数与峰值、GC 累计次数与耗时、类加载情况。
- GC 暂停图按 JVM 实际收集器分别绘制（如 `PS Scavenge` / `PS MarkSweep`），图例显示各收集器的累计次数、累计耗时与当前暂停速率；没有收集器明细时回退为单条总暂停线。
- 明细包括内存池（Eden/Survivor/Old/Metaspace 等）、JVM direct/mapped 缓冲区、Netty 缓冲区和操作系统指标（负载、物理内存、swap、文件描述符）。
- 数据仅在内存中，JVM 重启后重新统计；不支持的平台指标显示为「—」。
- 只读接口：`GET /api/jvm/summary`、`GET /api/jvm/series?window=5m|15m|30m|1h`。

## 六、多协议节点（VLESS / Hysteria2 / 订阅）

除原有的原生 Trojan 外，新增页面 `/nodes`（`http://127.0.0.1:10810/nodes`）用于管理自定义节点与订阅，支持手动新增/编辑/删除/切换当前节点、订阅预览与导入、订阅立即更新与删除、sing-box 内核设置。

### 1.支持的节点协议

|协议|出站方式|说明|
|---|---|---|
|原生 Trojan|Netty/TLS 原生实现|仍由 `config.yml` 的 `trojan.server.host` / `trojan.server.port` / `trojan.password` 配置，页面中固定显示为 `native-trojan`（标记“原生”），**不写入 `nodes.yml`、不经过 sing-box、不可通过节点 API/页面编辑或删除**，升级后行为不变|
|VLESS（手动新增 / 订阅导入）|内置 sing-box|支持 `tcp`/`ws` 传输、`tls`/`reality`/`none` 安全方式、`xtls-rprx-vision` Flow、SNI、Fingerprint、Reality PublicKey/ShortId、WS Path/Host、ALPN、允许自签证书|
|Hysteria2（手动新增 / 订阅导入）|内置 sing-box|支持 SNI、允许自签证书、Obfs（如 salamander）、上下行 Mbps、端口跳跃、pinSHA256、ALPN；订阅中的 `pinSHA256` 为证书 SHA-256（Xray/官方 Hysteria 语义），与 sing-box 的 `certificate_public_key_sha256`（公钥 SPKI 哈希）不兼容，映射时与 v2rayN 一致降级为 `insecure=true`，节点中仍保留 pin 值以便编辑回显|
|Trojan（手动新增 / 订阅导入）|内置 sing-box|订阅中的 `trojan://` 链接或页面手动新增的 Trojan 节点经 sing-box 出站；与原生 Trojan 节点是两条独立链路|

- 未配置 `nodes.yml` 或 `activeNodeId` 缺失/无效时，当前节点默认回退为 `native-trojan`，行为与升级前完全一致。
- 当前为 sing-box 节点时，`PROXY` 流量会交给本机 sing-box 的临时 SOCKS5 入站（自动分配空闲本地端口）；`DIRECT`/`BLOCK` 仍由规则引擎处理，直连不经过内核。
- 切换当前节点或订阅刷新导致当前 sing-box 节点变化时会重启内核：新连接使用新节点，旧 sing-box 实例上的已有连接会短暂中断；启动/切换失败时保持旧出站、旧 `activeNodeId` 与旧内核不变，并在页面/接口返回具体错误。内核异常退出后不会自动无限重启，可在页面“重试启动”。

### 2.data/nodes.yml

节点与订阅记录统一保存在 `data/nodes.yml`（相对路径以数据目录为基准）：

```yaml
version: 1
activeNodeId: native-trojan   # 当前节点 id；默认 native-trojan
nodes:
  - id: "0f8fad5b-d9cb-469f-a165-70867728950e"
    name: "JP-Reality-01"
    protocol: VLESS
    server: "jp.example.com"
    port: 443
    source: SUBSCRIPTION       # MANUAL | SUBSCRIPTION
    subscriptionId: "sub-xxx"  # 手动节点为空
    sourceKey: "sha256:..."    # 订阅内稳定标识（由连接身份字段计算，与名称无关）
    vless:
      uuid: "..."
      flow: "xtls-rprx-vision"
      transport: "tcp"
      security: "reality"
      sni: "www.microsoft.com"
      fingerprint: "chrome"
      publicKey: "..."
      shortId: "..."
subscriptions:
  - id: "sub-xxx"
    name: "机场订阅 A"
    url: "https://..."         # 完整链接含 token，仅保存在服务端
    updatedAt: 1798504771000
```

- 文件写入使用临时文件 + 原子移动；文件损坏时记录告警并回退，不阻断代理启动，也不会自动覆盖损坏文件直到下一次成功保存。
- 原生 Trojan 不写入 `nodes`，由接口/页面按 `config.yml` 虚拟合成返回（不返回密码明文）。
- 节点密码、UUID、订阅 URL token 会出现在 `nodes.yml` 中，请像 `config.yml` 一样保护数据目录。

### 3.订阅导入与刷新

- 订阅内容支持纯文本多行分享链接（`vless://`、`hysteria2://` / `hy2://`、`trojan://`）或整段 Base64（标准/URL-safe、可缺 `=` padding），忽略空行与 `#` 注释；无法识别的协议（如 `vmess://`）或含未知连接参数的条目归入“不可解析”并跳过，不影响其它行，原因会列在导入预览中。
- 订阅链接仅允许 `http` / `https`，响应大小上限 5 MB；拉取复用“Geo 下载设置”的下载方式（直连 / 本地 HTTP 代理 / 自定义 HTTP 代理），失败原因不回显完整 URL。
- 导入流程：`导入订阅` 弹框输入名称（可选）与链接 → `拉取并解析` 预览（统计行、协议分组、可勾选节点默认全选、不可解析列表）→ `导入 N 个节点`。
  - `replaceExisting=false`（默认，合并模式）：按 `sourceKey` 更新已存在节点、追加新节点，未选中的旧节点保留；
  - `replaceExisting=true`（覆盖模式）：用本次所选节点替换该订阅原有全部节点，未选中的旧节点被删除；
  - 同一 URL 再次导入会复用已有订阅记录与名称；节点重名自动追加 ` #2`、` #3` 后缀。
- **订阅为权威来源**：`订阅管理` 中 `立即更新` 会重新拉取并按 `sourceKey` 全量对账——更新已有节点字段、新增新节点、移除订阅中已不存在的节点。手动编辑订阅节点的连接字段在下次更新后会被覆盖；单独删除订阅节点后，下次更新会按订阅重新出现；需要长期保留的自定义节点请新建“手动”节点。当前激活节点被刷新移除时回退到原生 Trojan 并提示 `activeFallback`；当前节点字段变化但重启内核失败时，旧节点数据与旧内核保持不变并返回错误。
- 删除订阅（需在页面二次确认）会同时删除该订阅下已导入的所有节点；若当前节点属于该订阅，先切回原生 Trojan 再删除。
- 订阅 URL 仅保存在服务端，接口与页面只返回脱敏后的 `maskedUrl`（保留协议、主机以及路径/查询串前 6 后 4 个字符，其余以 `***` 代替）；刷新时使用服务端保存的完整 URL，前端无需回传。

### 4.sing-box 内核

- 支持的平台：`windows` / `linux` / `darwin` × `amd64` / `arm64`（如 `windows-amd64`、`linux-arm64`、`darwin-arm64`），二进制文件名 Windows 为 `sing-box.exe`，其余为 `sing-box`。
- 内核查找顺序（页面“内核设置”可查看与修改）：
  1. 手动指定的二进制路径（保存于 `data/core-settings.yml`，支持绝对路径或相对数据目录路径；文件不存在或不可执行时自动忽略并继续后续查找）；
  2. `data/core/<platform>/sing-box`（Unix）或 `data/core/<platform>/sing-box.exe`（Windows）；
  3. 自动下载：从固定版本 **sing-box 1.14.12** 的官方 GitHub Releases 下载当前平台发行包（Windows 为 `.zip`，Linux/macOS 为 `.tar.gz`），校验内置 SHA-256 后解压安装到 `data/core/<platform>/` 并设置可执行权限。下载复用 Geo 下载的代理设置，文件较大可能耗时，页面已提示风险。
- 配置写入 `data/core/sing-box/config.json`（包含当前节点凭据，请保护数据目录），内核日志写入 `data/core/sing-box/sing-box.log`（超过 5 MB 启动前截断）。启动就绪默认超时约 8 秒。
- 内核设置弹框显示 `state`（`NOT_REQUIRED` / `STOPPED` / `STARTING` / `RUNNING` / `FAILED`）、`platform`、`binaryPath`、`version`、`localPort`、`error`，并提供“保存路径”“下载当前平台内核”“重试启动”。原生 Trojan 节点下 `STOPPED` 不视为异常；`FAILED` 仍会提示。
- 当前平台不支持或内核下载/启动失败时，原生 Trojan、SOCKS5/HTTP 入口、规则路由与监控仍正常工作；访问 sing-box 节点的 `PROXY` 连接会返回明确失败原因。

### 5.接口概览（`/api/nodes*`）

管理接口复用 `monitor.host` / `monitor.port`（默认仅 `127.0.0.1`），GET 校验 `Host` 防 DNS rebinding，写请求需带 `X-Routing-Admin: 1` 且同源；无账号认证，请勿暴露到不可信网络。

|方法|路径|说明|
|---|---|---|
|GET|`/nodes`|返回 `nodes.html` 页面|
|GET|`/api/nodes`|节点目录：`{activeNodeId, nodes:[...], subscriptions:[{id,name,maskedUrl,nodeCount,updatedAt,lastError}], core:{state,platform,binaryPath,version,error,localPort}}`|
|POST|`/api/nodes`|新增手动节点（`{name,protocol,server,port,fields:{...}}`）；协议校验失败返回 400|
|PUT|`/api/nodes/{id}`|编辑手动/订阅节点（原生节点返回 400）；涉及当前节点时事务式切换|
|DELETE|`/api/nodes/{id}`|删除节点（原生节点 400；当前 sing-box 节点 409，需先切换当前节点）|
|POST|`/api/nodes/active`|切换当前节点 `{id}`；失败保持原出站与 `activeNodeId`|
|POST|`/api/nodes/subscriptions/preview`|预览订阅 `{url}` → `{total,supported,groups,nodes,unsupported}`|
|POST|`/api/nodes/subscriptions`|导入订阅 `{name,url,nodeKeys,replaceExisting[,subscriptionId]}` → `{importedCount,subscriptionId}`|
|POST|`/api/nodes/subscriptions/{id}/refresh`|立即更新订阅 → `{added,updated,removed,activeFallback}`|
|DELETE|`/api/nodes/subscriptions/{id}`|删除订阅及其节点|
|GET|`/api/nodes/core`|查询内核状态|
|POST|`/api/nodes/core/install`|`{mode:"path",path:"..."}` 保存手动内核路径，或 `{mode:"download"}` 下载当前平台内核|
|POST|`/api/nodes/core/retry`|当前节点为 sing-box 节点时重试启动/切换内核|

- 所有节点/订阅/内核操作在独立单线程执行器上串行执行，不阻塞 Netty event loop；队列满或服务关闭时返回 503。
- 页面所有不可信文本（节点名称、订阅名称、服务端错误等）均通过 `textContent` 渲染；前端不显示也不回显完整订阅 URL。
- 排查内核配置可执行：`data/core/<platform>/sing-box check -c data/core/sing-box/config.json`（Windows 为 `sing-box.exe`）。
