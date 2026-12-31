<#
.SYNOPSIS
    Windows 发布包（order-system-windows）共享配置：目录、工具路径、服务清单与数据库清单。

.DESCRIPTION
    本文件位于包内 <包根>\lib，被包内 order-system.ps1 与 deploy-common.ps1 dot-source。
    采用 ThingsBoard 同款"就地安装"形态：解压目录即部署目录，服务指向该目录，路径尽量用相对量，整包替换即可升级。

    所有可调项都支持环境变量覆盖，便于在不同机器上安装到不同盘符而无需改包内脚本：
      ORDER_JAVA_HOME    JDK 安装根目录
      ORDER_WINSW_EXE    WinSW.exe 路径（默认用包内 assets\WinSW.exe）
      ORDER_SW_AGENT     SkyWalking agent jar 路径（留空表示不接入链路追踪）
      ORDER_SW_BACKEND   SkyWalking OAP 上报地址
      ORDER_MYSQL_EXE    mysql.exe 路径
      ORDER_MYSQL_HOST   MySQL 主机（默认 127.0.0.1）
      ORDER_MYSQL_PORT   MySQL 端口（默认 9095）

.NOTES
    本文件被 dot-source，禁止在其中 Exit 或改动调用方工作目录。
#>

# 包根目录：本文件位于 <包根>\lib，向上一级即包根。就地安装下等同部署根目录。
$PackageRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$DeployRoot = $PackageRoot

# 包内固有目录：jar 直接放在 services\<服务名>\ 下，安装时不再搬移，与 TB 把 jar 放在 lib\ 同理。
$ServicesRoot = Join-Path $PackageRoot 'services'
$AssetsRoot = Join-Path $PackageRoot 'assets'
$MigrationsRoot = Join-Path $PackageRoot 'sql\migrations'
$ConfigDir = Join-Path $PackageRoot 'config'
$LogRoot = Join-Path $PackageRoot 'logs'
$GatewayRouteYaml = Join-Path $AssetsRoot 'gateway-service.yaml'

# 运行期变量集中文件：所有服务共读一份，秘密只落这里，不写进各服务的服务定义。
$DeployEnvFile = Join-Path $ConfigDir 'deploy.env'
# 变量模板：首次安装时若 deploy.env 不存在，则以模板生成，避免把真实密码提交进仓库。
$EnvTemplate = Join-Path $ConfigDir 'deploy.env.example'

# JDK：服务以无登录会话方式运行，得不到用户级 PATH，因此必须写绝对路径。
$JavaHome = if ($env:ORDER_JAVA_HOME) { $env:ORDER_JAVA_HOME } else { 'F:\Eclipse Temurin JDK_25.0.5.1' }
# 路径用字符串拼接而非 Join-Path：ORDER_JAVA_HOME 指向不存在的盘符时，Join-Path 会直接抛
# "找不到驱动器"，且这里会因 $ErrorActionPreference=Stop 中断 dot-source，把真正该给的提示盖住。
# 存在性与版本统一交给 Assert-JavaVersion 判断，此处只负责拼出路径。
$JavaExe = "$JavaHome\bin\java.exe"

# 运行时要求的 JDK 大版本，必须与根 pom 的 <java.version> 保持一致。
# WinSW 直接把 $JavaExe 当作服务的 executable，路径在安装期就烘焙进服务定义：
# 装错版本不会在安装阶段报错，只会在服务启动时以"找不到文件"或 UnsupportedClassVersionError 失败，
# 因此由 Assert-JavaVersion 在会拉起服务的子命令里先校验一次。
$RequiredJavaMajor = 25

# WinSW：把 java 进程包装成 Windows 服务。默认用包内自带副本，也可指向外部路径。
$WinSwExe = if ($env:ORDER_WINSW_EXE) { $env:ORDER_WINSW_EXE } else { Join-Path $AssetsRoot 'WinSW.exe' }

# 业务服务启动所依赖的中间件 Windows 服务名。
# install-services.ps1 注册的 Nacos 服务名就是 NacosServer；若中间件不是以服务方式安装，请置为空数组 @()。
$ServiceDependencies = @('NacosServer')

# SkyWalking 链路追踪（可选）。$SkyWalkingAgent 指向 skywalking-agent.jar 后，所有服务附加 -javaagent。
$SkyWalkingAgent = if ($env:ORDER_SW_AGENT) { $env:ORDER_SW_AGENT } else { '' }
$SkyWalkingBackend = if ($env:ORDER_SW_BACKEND) { $env:ORDER_SW_BACKEND } else { '127.0.0.1:11800' }

# 单机内存有限，统一收敛堆大小；服务级可用 ORDER_JVM_OPTS_<服务名大写> 覆盖（见 Get-ServiceJvmOpts）。
$DefaultJvmOpts = @(
    '-Xms256m',
    '-Xmx512m',
    '-XX:+UseG1GC',
    '-Dfile.encoding=UTF-8',
    '-Duser.timezone=Asia/Shanghai'
)

# 业务服务清单。
#   Name   同时作为 Nacos 服务名、Windows 服务名与安装目录名；必须与各服务 spring.application.name 一致。
#   Module 仓库子模块名，构建脚本据此定位 target\*.jar；运行期不直接使用。
#   Port   服务监听端口，用于健康检查与端口占用检查，与各服务 application.yml 的默认端口一致。
# 列表顺序即默认启动顺序：先认证与基础域，网关最后（网关未就绪时下游仍可互相调用）。
$Services = @(
    [pscustomobject]@{ Name = 'auth-service';           Module = 'auth-service';           Port = 9094 }
    [pscustomobject]@{ Name = 'user-service';           Module = 'user-service';           Port = 9092 }
    [pscustomobject]@{ Name = 'product-service';        Module = 'product-service';        Port = 9093 }
    [pscustomobject]@{ Name = 'stock-service';          Module = 'stock-service';          Port = 9104 }
    [pscustomobject]@{ Name = 'coupon-service';         Module = 'coupon-service';         Port = 9113 }
    [pscustomobject]@{ Name = 'cart-service';           Module = 'cart-service';           Port = 9103 }
    [pscustomobject]@{ Name = 'order-service';          Module = 'order-service';          Port = 9091 }
    [pscustomobject]@{ Name = 'payment-service';        Module = 'payment-service';        Port = 9101 }
    [pscustomobject]@{ Name = 'file-service';           Module = 'file-service';           Port = 9102 }
    [pscustomobject]@{ Name = 'comment-service';        Module = 'comment-service';        Port = 9105 }
    [pscustomobject]@{ Name = 'search-service';         Module = 'search-service';         Port = 9106 }
    [pscustomobject]@{ Name = 'notification-service';   Module = 'notification-service';   Port = 9107 }
    [pscustomobject]@{ Name = 'statistics-service';     Module = 'statistics-service';     Port = 9111 }
    [pscustomobject]@{ Name = 'recommendation-service'; Module = 'recommendation-service'; Port = 9112 }
    [pscustomobject]@{ Name = 'support-service';        Module = 'support-service';        Port = 9114 }
    [pscustomobject]@{ Name = 'audit-service';          Module = 'audit-service';          Port = 9115 }
    [pscustomobject]@{ Name = 'ai-service';             Module = 'ai-service';             Port = 9116 }
    [pscustomobject]@{ Name = 'gateway-service';        Module = 'gateway-service';        Port = 9090 }
)

# 健康检查路径：各服务 management.endpoints.web.exposure.include 含 health，故固定为 /actuator/health。
$HealthPath = '/actuator/health'

# 数据库清单（库名 → 服务账号 → 密码变量 → 迁移来源子目录 → 授权范围）。
#   所有迁移脚本统一放在 <迁移根目录>\<库名>\ 下，Sources 只写本库子目录名，不再有根目录散装脚本。
#   同一库内版本号必须唯一；部署脚本按版本号数字升序执行，重复版本会直接中止。
#   密码变量名与各服务 application.yml 中 ${XXX_DB_PASSWORD} 的变量名保持一致。
#   Privileges 为建号时授予的库内权限，缺省为 ALL PRIVILEGES；audit_db 例外，只给 INSERT/SELECT，
#   确保写审计的账号删不掉审计记录（该库的设计底线）。建号与授权由部署工具统一执行，
#   迁移脚本不再硬编码账号与密码。
$Databases = @(
    [pscustomobject]@{ Name = 'order_db';          Account = 'order_user';           PasswordVar = 'MYSQL_PASSWORD';               Sources = @('order_db') }
    [pscustomobject]@{ Name = 'user_db';           Account = 'user_service';         PasswordVar = 'USER_DB_PASSWORD';             Sources = @('user_db') }
    [pscustomobject]@{ Name = 'product_db';        Account = 'product_service';      PasswordVar = 'PRODUCT_DB_PASSWORD';          Sources = @('product_db') }
    [pscustomobject]@{ Name = 'payment_db';        Account = 'payment_service';      PasswordVar = 'PAYMENT_DB_PASSWORD';          Sources = @('payment_db') }
    [pscustomobject]@{ Name = 'file_db';           Account = 'file_service';         PasswordVar = 'FILE_DB_PASSWORD';             Sources = @('file_db') }
    [pscustomobject]@{ Name = 'stock_db';          Account = 'stock_service';        PasswordVar = 'STOCK_DB_PASSWORD';            Sources = @('stock_db') }
    [pscustomobject]@{ Name = 'coupon_db';         Account = 'coupon_service';       PasswordVar = 'COUPON_DB_PASSWORD';           Sources = @('coupon_db') }
    [pscustomobject]@{ Name = 'comment_db';        Account = 'comment_service';      PasswordVar = 'COMMENT_DB_PASSWORD';          Sources = @('comment_db') }
    [pscustomobject]@{ Name = 'notification_db';   Account = 'notification_service'; PasswordVar = 'NOTIFICATION_DB_PASSWORD';     Sources = @('notification_db') }
    [pscustomobject]@{ Name = 'statistics_db';     Account = 'statistics_service';   PasswordVar = 'STATISTICS_DB_PASSWORD';       Sources = @('statistics_db') }
    [pscustomobject]@{ Name = 'recommendation_db'; Account = 'recommendation_service'; PasswordVar = 'RECOMMENDATION_DB_PASSWORD'; Sources = @('recommendation_db') }
    [pscustomobject]@{ Name = 'support_db';        Account = 'support_service';      PasswordVar = 'SUPPORT_DB_PASSWORD';          Sources = @('support_db') }
    [pscustomobject]@{ Name = 'ai_db';             Account = 'ai_service';           PasswordVar = 'AI_DB_PASSWORD';               Sources = @('ai_db') }
    [pscustomobject]@{ Name = 'audit_db';          Account = 'audit_writer';         PasswordVar = 'AUDIT_DB_PASSWORD';            Sources = @('audit_db'); Privileges = 'INSERT, SELECT' }
)

# MySQL 客户端与管理员连接信息；管理员密码从 deploy.env 的 MYSQL_ROOT_PASSWORD 读取。
$MySqlExe = if ($env:ORDER_MYSQL_EXE) { $env:ORDER_MYSQL_EXE } else { 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe' }
$MySqlHost = if ($env:ORDER_MYSQL_HOST) { $env:ORDER_MYSQL_HOST } else { '127.0.0.1' }
$MySqlPort = if ($env:ORDER_MYSQL_PORT) { [int]$env:ORDER_MYSQL_PORT } else { 9095 }
$MySqlAdminUser = 'root'
$MySqlAdminPasswordVar = 'MYSQL_ROOT_PASSWORD'

# 迁移记录表：每个库内维护一张，避免重复执行非幂等迁移（如 product_db/V2 的裸 ADD COLUMN）。
# 存量库首次接入时也使用同一张表登记基线，记录 name 为相对迁移根目录的路径（例如 order_db/V1__create_orders_table.sql）。
$MigrationTable = 'schema_migration'

<#
.SYNOPSIS
    按服务名取服务清单条目；不存在时返回 $null。
#>
function Get-ServiceEntry {
    param([Parameter(Mandatory)][AllowEmptyString()][string]$Name)
    return ($Services | Where-Object { $_.Name -eq $Name } | Select-Object -First 1)
}

<#
.SYNOPSIS
    返回指定服务在包内的目录（就地安装下同时也是安装目录）。
#>
function Get-ServiceDir {
    param([Parameter(Mandatory)][string]$Service)
    return (Join-Path $ServicesRoot $Service)
}

<#
.SYNOPSIS
    返回指定服务的当前 jar 路径（服务目录下的 <服务名>.jar）。
.DESCRIPTION
    固定用 <服务名>.jar 命名，不把版本号写进服务定义；历史版本放在 releases\<时间戳>\ 下。
#>
function Get-ServiceJarPath {
    param([Parameter(Mandatory)][string]$Service)
    return (Join-Path (Get-ServiceDir -Service $Service) "$Service.jar")
}

<#
.SYNOPSIS
    返回指定服务的 JVM 参数数组。
.DESCRIPTION
    默认用 $DefaultJvmOpts；允许通过环境变量 ORDER_JVM_OPTS_<服务名大写下划线> 整体覆盖。
    例：$env:ORDER_JVM_OPTS_AI_SERVICE = '-Xmx1g' 覆盖 ai-service 的堆大小。
#>
function Get-ServiceJvmOpts {
    param([Parameter(Mandatory)][string]$Service)
    $key = 'ORDER_JVM_OPTS_' + ($Service.ToUpper() -replace '[^A-Z0-9]', '_')
    # 变量名由服务名动态拼出，不能用 $env:<名称> 这种字面量语法（它要求名称直接写在源码里），
    # 故按字符串名取值；未设置时返回空串，回落到默认 JVM 参数。
    $override = [Environment]::GetEnvironmentVariable($key)
    if ($override) {
        return $override.Split(' ', [System.StringSplitOptions]::RemoveEmptyEntries)
    }
    return $DefaultJvmOpts
}

<#
.SYNOPSIS
    返回指定数据库在包内的迁移来源目录（绝对路径，按执行顺序）。
.DESCRIPTION
    每个库的迁移脚本都放在 <迁移根目录>\<库名> 子目录，Sources 描述一个或多个来源目录；
    当前每个库只有一个来源目录，保留数组结构便于将来扩展。
#>
function Get-MigrationSourceDirs {
    param([Parameter(Mandatory)]$Database)
    $dirs = @()
    foreach ($src in $Database.Sources) {
        $dirs += (Join-Path $MigrationsRoot $src)
    }
    return $dirs
}
