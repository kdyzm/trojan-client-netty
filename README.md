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

## 一.项目运行

项目启动方法：

```bash
mvn clean package
```

打包完成之后使用`java -jar` 命令启动即可

温馨提示：windows环境无法直接使用该程序，需配合 [Proxifier](https://www.proxifier.com/download/) 软件一起使用

## 二.配置文件详解

|配置文件名|配置文件描述|
|---|---|
|config.yml|根配置文件|
|users.properties|默认的授权用户文件|
|pac.txt|默认的地址行为控制名单（v7.0 起仅用于首次迁移）|
|rules.yml|规则路由配置文件，v7.0 起实际生效的规则来源，首次启动时由 pac.txt 迁移生成（详见下文《4.rules.yml》）|
|geoip.dat / geosite.dat|GeoIP / GeoSite 数据文件，供 GEOIP、GEOSITE 规则使用，可在配置页手动或定时更新（详见下文《四、网页配置与 Geo 数据》）|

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
- 配置页可编辑规则、模式、final、域名策略，并手动或定时更新 `geoip.dat` / `geosite.dat`。
- 默认 Geo 源为 `Loyalsoldier/v2ray-rules-dat` 的 GitHub Releases，可在 `config.yml` 中用 `geo.geoip.url` / `geo.geosite.url` 替换为镜像。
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

> 安全提示：配置接口复用 `monitor.host` / `monitor.port`，默认只绑定 `127.0.0.1`。若把 `monitor.host` 改为 `0.0.0.0`，局域网内任何人都能访问配置页并修改规则；程序没有账号认证，请勿在不可信网络暴露该端口。写接口要求 `X-Routing-Admin: 1` 请求头，可阻止跨站伪造，但不能替代网络层访问控制。请使用 IP 或 localhost 访问管理页，不要使用域名（防 DNS rebinding）。

