<#
.SYNOPSIS
    order-system-cloud 后端服务的 Windows 单机部署入口（发布包内脚本）。

.DESCRIPTION
    一个入口带子命令，覆盖安装、更新、回滚、数据库迁移与运行状态巡检；与 ThingsBoard 的单一控制脚本同思路。
    发布包已把 18 个服务的 jar、数据库迁移 SQL、Nacos 网关路由与 WinSW 一并打好，目标机解压即可用，不需要源码仓库与 Maven。

    子命令：
      install    初始化部署目录与变量文件 → 建库建号并跑迁移 → 发布 Nacos 路由 → 安装并启动服务
      update     备份当前 jar → 跑增量迁移 → 覆盖 jar 并重启 → 健康检查失败自动回滚
      rollback   回退到上一版 jar 并重启
      migrate    只执行数据库迁移
      status     查看服务状态、端口与健康检查结果
      start/stop/restart   批量启动/停止/重启目标服务
      uninstall  停止并移除服务（保留数据与 jar）
      help       帮助

    常用参数：
      -Only <服务名...>   只对指定服务执行（默认全部 18 个）
      -SkipDb            跳过数据库建库与迁移
      -SkipNacos         跳过 Nacos 路由自动发布
      -HealthTimeout <秒> 单服务健康检查等待上限（默认 180）

.NOTES
    需要管理员 PowerShell。数据库迁移读取 config\deploy.env 中的管理员密码（MYSQL_ROOT_PASSWORD）。
#>
param(
    [Parameter(Position = 0)]
    [ValidateSet('install', 'update', 'rollback', 'migrate', 'status', 'start', 'stop', 'restart', 'uninstall', 'help')]
    [string]$Action = 'help',
    [string[]]$Only = @(),
    [switch]$SkipDb,
    [switch]$SkipNacos,
    [int]$HealthTimeout = 180
)

$ErrorActionPreference = 'Stop'

# dot-source 共享配置与公共函数：两者只定义常量与函数，不做任何副作用动作。
. (Join-Path $PSScriptRoot 'lib\config.ps1')
. (Join-Path $PSScriptRoot 'lib\deploy-common.ps1')

# ============================== 通用辅助 ==============================

<#
.SYNOPSIS
    解析本次要操作的服务清单；未指定 -Only 时返回全部服务（保持默认启动顺序）。
#>
function Resolve-TargetServices {
    param([string[]]$Names)
    if (-not $Names -or $Names.Count -eq 0) { return $Services }
    $result = @()
    foreach ($name in $Names) {
        $entry = Get-ServiceEntry -Name $name
        if (-not $entry) { throw "未知服务名：$name" }
        $result += $entry
    }
    return $result
}

<#
.SYNOPSIS
    确保部署目录与变量文件存在；变量文件缺失时以模板生成。
.DESCRIPTION
    模板只含占位密码，首次生成后必须由运维填写真实值；此处不校验占位串，避免把判断逻辑写死在安装流程里。
#>
function Initialize-DeployLayout {
    foreach ($dir in @($DeployRoot, $ConfigDir, $LogRoot, $ServicesRoot)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    if (-not (Test-Path -LiteralPath $DeployEnvFile)) {
        if (-not (Test-Path -LiteralPath $EnvTemplate)) { throw "缺少变量模板：$EnvTemplate" }
        Copy-Item -LiteralPath $EnvTemplate -Destination $DeployEnvFile
        Write-Warn "已从模板生成变量文件：$DeployEnvFile；请填写数据库、Redis、Nacos 等密码后再执行安装。"
    }
}

<#
.SYNOPSIS
    组装单个服务的环境变量表：deploy.env 全量变量 + 服务专属自动变量。
.DESCRIPTION
    变量统一烘焙进服务定义（WinSW 不支持 EnvironmentFile），因此这里把 deploy.env 的每一项都并入；
    同名变量以自动变量（如 SW_AGENT_NAME）为准，避免运维漏配导致链路追踪服务名缺失。
#>
function Build-ServiceEnv {
    param([Parameter(Mandatory)]$EnvMap, [Parameter(Mandatory)]$Service)
    $table = [ordered]@{}
    foreach ($key in $EnvMap.Keys) { $table[$key] = $EnvMap[$key] }
    if ($SkyWalkingAgent -ne '') {
        $table['SW_AGENT_NAME'] = $Service.Name
        $table['SW_AGENT_COLLECTOR_BACKEND_SERVICES'] = $SkyWalkingBackend
    }
    return $table
}

<#
.SYNOPSIS
    调用 mysql.exe 执行 SQL；密码经环境变量 MYSQL_PWD 传入，不出现在命令行与进程表。
.DESCRIPTION
    支持两种模式：-Query 直接执行一段 SQL；-InputFile 把脚本文件内容通过标准输入喂给客户端（迁移脚本走此路径）。
    输入文件以 UTF-8 读取，客户端固定 --default-character-set=utf8mb4，配合脚本首行 SET NAMES utf8mb4 保证中文注释不乱码。
#>
function Invoke-MySql {
    param(
        [Parameter(Mandatory)][string]$Password,
        [string]$Database = '',
        [string]$Query = '',
        [string]$InputFile = ''
    )
    if (-not (Test-Path -LiteralPath $MySqlExe)) { throw "找不到 mysql 客户端：$MySqlExe。可用 ORDER_MYSQL_EXE 指定。" }
    # $clientArgs 刻意不叫 $args：$args 是 PowerShell 自动变量（承载未绑定的位置参数），
    # 覆盖它虽能工作，但属反模式且易在后续改动中踩坑。
    $clientArgs = @('-h', $MySqlHost, '-P', "$MySqlPort", '-u', $MySqlAdminUser, '--default-character-set=utf8mb4')
    if ($Database -ne '') { $clientArgs += "--database=$Database" }

    $previous = [Environment]::GetEnvironmentVariable('MYSQL_PWD')
    [Environment]::SetEnvironmentVariable('MYSQL_PWD', $Password)
    try {
        if ($InputFile -ne '') {
            # 以原始文本喂入，避免逐行处理破坏多行语句与注释。
            $OutputEncoding = [System.Text.Encoding]::UTF8
            Get-Content -LiteralPath $InputFile -Raw -Encoding UTF8 | & $MySqlExe @clientArgs
        } else {
            & $MySqlExe @clientArgs -e $Query
        }
        if ($LASTEXITCODE -ne 0) { throw "mysql 执行失败，退出码 $LASTEXITCODE" }
    } finally {
        [Environment]::SetEnvironmentVariable('MYSQL_PWD', $previous)
    }
}

<#
.SYNOPSIS
    在指定库中查询单值（用于读取迁移记录）。
#>
function Invoke-MySqlScalar {
    param([Parameter(Mandatory)][string]$Password, [Parameter(Mandatory)][string]$Database, [Parameter(Mandatory)][string]$Query)
    $previous = [Environment]::GetEnvironmentVariable('MYSQL_PWD')
    [Environment]::SetEnvironmentVariable('MYSQL_PWD', $Password)
    try {
        $out = & $MySqlExe -h $MySqlHost -P "$MySqlPort" -u $MySqlAdminUser --default-character-set=utf8mb4 --database=$Database -N -B -e $Query
        if ($LASTEXITCODE -ne 0) { throw "mysql 查询失败，退出码 $LASTEXITCODE" }
        return ($out | Out-String).Trim()
    } finally {
        [Environment]::SetEnvironmentVariable('MYSQL_PWD', $previous)
    }
}

# ============================== 数据库迁移 ==============================

<#
.SYNOPSIS
    从脚本文件名解析版本号，用于同一来源目录内的排序。
.DESCRIPTION
    命名约定为 V<数字>__<描述>.sql；非该格式的文件（如 rebuild_preagg.sql）不参与自动迁移，返回 -1 以排除。
#>
function Get-MigrationVersion {
    param([Parameter(Mandatory)][string]$FileName)
    if ($FileName -match '^V(\d+)__') { return [int]$Matches[1] }
    return -1
}

<#
.SYNOPSIS
    建库建号 + 按记录表增量执行各库迁移。
.DESCRIPTION
    每个库先做幂等的"建库 + 建服务账号 + 授权"，再建立迁移记录表，随后按来源目录顺序、目录内按版本号顺序执行未执行过的脚本。
    已记录且校验和一致 → 跳过；校验和不同 → 直接中止（已应用的迁移不可修改，需人工核对后同步记录表）；
    未记录 → 执行并写入记录。失败即抛出，交由调用方决定是否中止。
#>
function Invoke-DatabaseMigrations {
    param([Parameter(Mandatory)]$EnvMap)
    $rootPassword = Get-EnvValue -Map $EnvMap -Key $MySqlAdminPasswordVar
    if ($rootPassword -eq '') { throw "deploy.env 缺少 $MySqlAdminPasswordVar，无法初始化数据库。" }

    Write-Step '数据库：建库建号与迁移'
    foreach ($db in $Databases) {
        $account = $db.Account
        $password = Get-EnvValue -Map $EnvMap -Key $db.PasswordVar
        if ($password -eq '') { throw "deploy.env 缺少 $($db.PasswordVar)，无法为 $($db.Name) 建号。" }
        $escaped = $password.Replace("'", "''")

        # 建库 + 建号 + 授权：全部可重复执行。
        # 账号创建后追加 ALTER USER 强制对齐 deploy.env 中的密码：CREATE USER IF NOT EXISTS 对已存在
        # 账号静默跳过、不更新密码，若不强制对齐，历史环境或旧脚本建出的账号会保留旧密码，
        # 服务连接将一直报 1045，而安装过程看上去「成功」。
        # 授权范围按库配置（$db.Privileges），缺省 ALL PRIVILEGES；audit_db 只给 INSERT/SELECT，
        # 保证写审计的账号删不掉审计记录。
        $privileges = if ($db.Privileges) { $db.Privileges } else { 'ALL PRIVILEGES' }
        $bootstrap = @"
CREATE DATABASE IF NOT EXISTS ``$($db.Name)`` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS '$account'@'%' IDENTIFIED BY '$escaped';
ALTER USER '$account'@'%' IDENTIFIED BY '$escaped';
GRANT $privileges ON ``$($db.Name)``.* TO '$account'@'%';
FLUSH PRIVILEGES;
"@
        Invoke-MySql -Password $rootPassword -Query $bootstrap

        # 迁移记录表：同一脚本重复执行会因非幂等迁移报错，故以记录表为准跳过已执行项。
        $createTable = @"
CREATE TABLE IF NOT EXISTS ``$MigrationTable`` (
  version VARCHAR(32) NOT NULL,
  name VARCHAR(255) NOT NULL,
  applied_at DATETIME NOT NULL,
  checksum CHAR(64) NOT NULL,
  PRIMARY KEY (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
"@
        Invoke-MySql -Password $rootPassword -Database $db.Name -Query $createTable

        # 按来源目录顺序收集脚本（order_db 的历史 V1~V4 在根目录，需先于 order_db 子目录执行）。
        $files = @()
        foreach ($dir in (Get-MigrationSourceDirs -Database $db)) {
            if (-not (Test-Path -LiteralPath $dir)) { continue }
            $dirFiles = Get-ChildItem -LiteralPath $dir -File -Filter '*.sql' |
                Where-Object { (Get-MigrationVersion -FileName $_.Name) -ge 0 } |
                Sort-Object { Get-MigrationVersion -FileName $_.Name }
            $files += $dirFiles
        }

        foreach ($file in $files) {
            $relative = $file.FullName.Substring($MigrationsRoot.Length + 1).Replace('\', '/')
            $checksum = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLower()
            $version = 'V' + (Get-MigrationVersion -FileName $file.Name)

            $existing = Invoke-MySqlScalar -Password $rootPassword -Database $db.Name `
                -Query "SELECT checksum FROM ``$MigrationTable`` WHERE name='$relative' LIMIT 1;"
            if ($existing -ne '') {
                if ($existing -ne $checksum) {
                    # 已应用的迁移不可修改：文件被改过意味着「库里的结构」与「脚本描述的结构」已不一致，
                    # 继续执行只会让差异扩大。这里直接中止，交由人工核对后同步记录表（相当于 Flyway repair）。
                    throw "$($db.Name)/$relative 已执行但文件内容已变更（记录 checksum=$existing，当前=$checksum）。已应用的迁移不可修改；如确认为人工修复，请先核对库内结构并同步 $MigrationTable 中该行 checksum 后再执行。"
                }
                continue
            }

            Invoke-MySql -Password $rootPassword -Database $db.Name -InputFile $file.FullName
            $insert = "INSERT INTO ``$MigrationTable`` (version, name, applied_at, checksum) VALUES ('$version','$relative',NOW(),'$checksum');"
            Invoke-MySql -Password $rootPassword -Database $db.Name -Query $insert
            Write-Ok "$($db.Name) 已执行 $relative"
        }
    }
}

# ============================== Nacos 路由发布 ==============================

<#
.SYNOPSIS
    把网关路由配置发布到 Nacos（Nacos v3 接口）。
.DESCRIPTION
    本项目 Nacos 只做服务注册发现，唯一必须发布的是网关路由 gateway-service.yaml，
    否则网关无法把 /api/** 转发到各服务。失败不中断安装，改为提示手工发布，避免因 Nacos 控制台未初始化而卡死安装流程。
#>
function Publish-NacosRoute {
    param([Parameter(Mandatory)]$EnvMap)
    if (-not (Test-Path -LiteralPath $GatewayRouteYaml)) {
        Write-Warn "包内缺少 assets\gateway-service.yaml，跳过路由发布。"
        return
    }
    $addr = Get-EnvValue -Map $EnvMap -Key 'NACOS_SERVER_ADDR' -Default '127.0.0.1:9097'
    $user = Get-EnvValue -Map $EnvMap -Key 'NACOS_USERNAME' -Default 'nacos'
    $pass = Get-EnvValue -Map $EnvMap -Key 'NACOS_PASSWORD'
    $base = "http://$addr/nacos"
    Write-Step 'Nacos：发布网关路由'
    try {
        $login = Invoke-RestMethod -Method Post -Uri "$base/v3/auth/user/login" -Body @{ username = $user; password = $pass } -TimeoutSec 10
        $token = $login.accessToken
        if (-not $token) { throw '未获取到 accessToken' }
        $content = Get-Content -LiteralPath $GatewayRouteYaml -Raw -Encoding UTF8
        Invoke-RestMethod -Method Post -Uri "$base/v3/admin/cs/config" -TimeoutSec 15 -Body @{
            accessToken = $token
            dataId      = 'gateway-service.yaml'
            groupName   = 'DEFAULT_GROUP'
            type        = 'yaml'
            content     = $content
        } | Out-Null
        Write-Ok 'gateway-service.yaml 已发布到 Nacos'
    } catch {
        Write-Warn "自动发布失败：$($_.Exception.Message)"
        Write-Warn "请在 Nacos 控制台手工发布：dataId=gateway-service.yaml，group=DEFAULT_GROUP，内容取 assets\gateway-service.yaml。"
    }
}

# ============================== 服务安装与更新 ==============================

<#
.SYNOPSIS
    安装（或重装）单个服务的服务定义，不负责启动。
.DESCRIPTION
    就地安装：jar 已随包落在 services\<服务名>\<服务名>.jar，安装时不再搬移（与 TB 把 jar 放 lib\ 同理），
    本步骤只校验 jar 存在并据此生成/刷新 WinSW 服务定义。真正替换 jar 的动作在 update/rollback 里。
#>
function Install-OneService {
    param([Parameter(Mandatory)]$EnvMap, [Parameter(Mandatory)]$Service)
    $jar = Get-ServiceJarPath -Service $Service.Name
    if (-not (Test-Path -LiteralPath $jar)) { throw "包内缺少 $($Service.Name) 的 jar：$jar" }

    $serviceEnv = Build-ServiceEnv -EnvMap $EnvMap -Service $Service
    $xml = New-WinSwServiceXml -Service $Service -EnvTable $serviceEnv `
        -JarPath $jar -LogDir (Join-Path $LogRoot $Service.Name)
    Install-WinSwService -Id $Service.Name -Xml $xml -InstallDir (Get-ServiceDir -Service $Service.Name)
    Write-Ok "已安装服务 $($Service.Name)（端口 $($Service.Port)）"
}

<#
.SYNOPSIS
    备份当前服务 jar 到 releases\<时间戳>\，返回该备份目录；无 jar 时返回 $null。
#>
function Backup-ServiceJar {
    param([Parameter(Mandatory)][string]$Service, [Parameter(Mandatory)][string]$Timestamp)
    $current = Get-ServiceJarPath -Service $Service
    if (-not (Test-Path -LiteralPath $current)) { return $null }
    $releaseDir = Join-Path (Join-Path (Get-ServiceDir -Service $Service) 'releases') $Timestamp
    New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null
    Copy-Item -LiteralPath $current -Destination (Join-Path $releaseDir "$Service.jar") -Force
    return $releaseDir
}

# ============================== 各子命令 ==============================

function Invoke-Install {
    Assert-Administrator
    Assert-JavaVersion
    Initialize-DeployLayout
    $envMap = Get-DeployEnv
    if (-not $SkipDb) { Invoke-DatabaseMigrations -EnvMap $envMap }
    if (-not $SkipNacos) { Publish-NacosRoute -EnvMap $envMap }

    Write-Step '安装业务服务'
    $targets = Resolve-TargetServices -Names $Only
    foreach ($svc in $targets) { Install-OneService -EnvMap $envMap -Service $svc }

    Write-Step '启动业务服务'
    foreach ($svc in $targets) {
        if (Start-AppService -Service $svc -TimeoutSeconds $HealthTimeout) {
            Write-Ok "$($svc.Name) 健康 UP"
        } else {
            Write-Warn "$($svc.Name) 未在 $HealthTimeout 秒内变为健康，日志见 $LogRoot\$($svc.Name)"
        }
    }
}

function Invoke-Update {
    Assert-Administrator
    Assert-JavaVersion
    Initialize-DeployLayout
    $envMap = Get-DeployEnv
    $timestamp = Get-Date -Format 'yyyyMMdd-HHmmss'

    if (-not $SkipDb) { Invoke-DatabaseMigrations -EnvMap $envMap }

    Write-Step "更新业务服务（备份标记 $timestamp）"
    $targets = Resolve-TargetServices -Names $Only
    foreach ($svc in $targets) {
        # 单机停机更新：先停服务，再备份并替换 jar，随后按新变量重装服务定义并启动。
        Stop-AppService -Service $svc
        $backupDir = Backup-ServiceJar -Service $svc.Name -Timestamp $timestamp
        Install-OneService -EnvMap $envMap -Service $svc

        if (Start-AppService -Service $svc -TimeoutSeconds $HealthTimeout) {
            Write-Ok "$($svc.Name) 更新后健康 UP"
        } else {
            Write-Warn "$($svc.Name) 更新后未健康，自动回滚"
            if ($backupDir) {
                Copy-Item -LiteralPath (Join-Path $backupDir "$($svc.Name).jar") -Destination (Get-ServiceJarPath -Service $svc.Name) -Force
                if (Start-AppService -Service $svc -TimeoutSeconds $HealthTimeout) {
                    Write-Ok "$($svc.Name) 已回滚到上一版并健康 UP"
                } else {
                    Write-Err "$($svc.Name) 回滚后仍不健康，请人工介入（备份：$backupDir）"
                }
            } else {
                Write-Err "$($svc.Name) 无可回滚备份，请人工介入"
            }
        }
    }
}

function Invoke-Rollback {
    Assert-Administrator
    Assert-JavaVersion
    $targets = Resolve-TargetServices -Names $Only
    Write-Step '回滚业务服务'
    foreach ($svc in $targets) {
        $releasesDir = Join-Path (Get-ServiceDir -Service $svc.Name) 'releases'
        if (-not (Test-Path -LiteralPath $releasesDir)) { Write-Warn "$($svc.Name) 无历史版本，跳过"; continue }
        $latest = Get-ChildItem -LiteralPath $releasesDir -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if (-not $latest) { Write-Warn "$($svc.Name) 无历史版本，跳过"; continue }
        $jar = Join-Path $latest.FullName "$($svc.Name).jar"
        if (-not (Test-Path -LiteralPath $jar)) { Write-Warn "$($svc.Name) 最新备份缺少 jar，跳过"; continue }

        Stop-AppService -Service $svc
        Copy-Item -LiteralPath $jar -Destination (Get-ServiceJarPath -Service $svc.Name) -Force
        if (Start-AppService -Service $svc -TimeoutSeconds $HealthTimeout) {
            Write-Ok "$($svc.Name) 已回滚（来源 $($latest.Name)）并健康 UP"
        } else {
            Write-Err "$($svc.Name) 回滚后仍未健康，请人工介入"
        }
    }
}

function Invoke-Migrate {
    Initialize-DeployLayout
    $envMap = Get-DeployEnv
    Invoke-DatabaseMigrations -EnvMap $envMap
}

function Show-Status {
    $envMap = Get-DeployEnv
    Write-Step '部署信息'
    Write-Info "包根目录：$PackageRoot"
    Write-Info "部署根目录：$DeployRoot"
    Write-Info "变量文件：$DeployEnvFile"

    Write-Step '服务状态'
    $rows = foreach ($svc in (Resolve-TargetServices -Names $Only)) {
        $s = Get-Service -Name $svc.Name -ErrorAction SilentlyContinue
        $installed = if ($s) { '已安装' } else { '未安装' }
        $running = if ($s -and $s.Status -eq 'Running') { 'Running' } elseif ($s) { "$($s.Status)" } else { '-' }
        $port = if (Test-PortOpen -Port $svc.Port) { '监听' } else { '-' }
        $health = if (Test-ServiceHealth -Port $svc.Port) { 'UP' } else { '-' }
        [pscustomobject]@{ 服务 = $svc.Name; 端口 = $svc.Port; 安装 = $installed; 进程 = $running; 端口探测 = $port; 健康 = $health }
    }
    $rows | Format-Table -AutoSize | Out-String | Write-Host

    Write-Step '中间件端口探测'
    $middleware = @(
        @{ Name = 'MySQL'; Port = $MySqlPort }
        @{ Name = 'Redis'; Port = 9096 }
        @{ Name = 'Nacos'; Port = 9097 }
        @{ Name = 'Seata'; Port = 9109 }
        @{ Name = 'RocketMQ'; Port = 9876 }
        @{ Name = 'Elasticsearch'; Port = 9200 }
        @{ Name = 'MongoDB'; Port = 27017 }
        @{ Name = 'Milvus'; Port = 19530 }
        @{ Name = 'Nginx'; Port = 8088 }
    )
    foreach ($mw in $middleware) {
        $state = if (Test-PortOpen -Port $mw.Port) { '监听' } else { '未监听' }
        Write-Info "$($mw.Name)：$state（端口 $($mw.Port)）"
    }
    Write-Info "Nacos 地址：$(Get-EnvValue -Map $envMap -Key 'NACOS_SERVER_ADDR' -Default '127.0.0.1:9097')"
}

function Invoke-Start {
    Assert-Administrator
    Assert-JavaVersion
    foreach ($svc in (Resolve-TargetServices -Names $Only)) {
        if (Start-AppService -Service $svc -TimeoutSeconds $HealthTimeout) { Write-Ok "$($svc.Name) UP" }
        else { Write-Warn "$($svc.Name) 未就绪" }
    }
}

function Invoke-Stop {
    Assert-Administrator
    # 反向顺序停止：网关先停，再按启动顺序倒序停业务服务，减少下游还在发起的调用。
    $targets = @(Resolve-TargetServices -Names $Only)
    [array]::Reverse($targets)
    foreach ($svc in $targets) { Stop-AppService -Service $svc; Write-Ok "已停止 $($svc.Name)" }
}

function Invoke-Restart {
    Assert-Administrator
    Assert-JavaVersion
    foreach ($svc in (Resolve-TargetServices -Names $Only)) {
        Stop-AppService -Service $svc
        if (Start-AppService -Service $svc -TimeoutSeconds $HealthTimeout) { Write-Ok "$($svc.Name) 已重启并健康 UP" }
        else { Write-Warn "$($svc.Name) 重启后未就绪" }
    }
}

function Invoke-Uninstall {
    Assert-Administrator
    Write-Step '卸载业务服务（保留 jar、日志与数据库）'
    $targets = @(Resolve-TargetServices -Names $Only)
    [array]::Reverse($targets)
    foreach ($svc in $targets) {
        Uninstall-WinSwService -Id $svc.Name -InstallDir (Get-ServiceDir -Service $svc.Name)
        Write-Ok "已移除服务 $($svc.Name)"
    }
}

function Show-Help {
    Get-Help $PSCommandPath -Full
}

switch ($Action) {
    'install'   { Invoke-Install }
    'update'    { Invoke-Update }
    'rollback'  { Invoke-Rollback }
    'migrate'   { Invoke-Migrate }
    'status'    { Show-Status }
    'start'     { Invoke-Start }
    'stop'      { Invoke-Stop }
    'restart'   { Invoke-Restart }
    'uninstall' { Invoke-Uninstall }
    'help'      { Show-Help }
}
