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
      adopt      接入存量库：为已有业务表且无迁移记录的库登记当前迁移脚本基线（不执行历史脚本）
      migrate    只执行数据库迁移
      status     查看服务状态、端口与健康检查结果
      start/stop/restart   批量启动/停止/重启目标服务
      uninstall  停止并移除服务（保留数据与 jar）
      help       帮助

    常用参数：
      -Only <服务名...>   只对指定服务执行（默认全部 18 个）
      -SkipDb            跳过数据库建库与迁移
      -SkipNacos         跳过 Nacos 路由自动发布
      -AdoptExisting     允许 install/update/migrate 将存量库按当前包全部脚本登记为已执行（仅确认结构一致时使用）
      -HealthTimeout <秒> 单服务健康检查等待上限（默认 180）

.NOTES
    需要管理员 PowerShell。数据库迁移读取 config\deploy.env 中的管理员密码（MYSQL_ROOT_PASSWORD）。
#>
param(
    [Parameter(Position = 0)]
    [ValidateSet('install', 'update', 'rollback', 'adopt', 'migrate', 'status', 'start', 'stop', 'restart', 'uninstall', 'help')]
    [string]$Action = 'help',
    [string[]]$Only = @(),
    [switch]$SkipDb,
    [switch]$SkipNacos,
    [switch]$AdoptExisting,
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
    收集指定数据库的全部版本迁移脚本，校验版本唯一后按版本号升序返回。
.DESCRIPTION
    每个来源目录只接收 V<数字>__<描述>.sql；其他 SQL（例如运维用的 rebuild_preagg.sql）不参与自动迁移。
    同一库内版本号必须唯一：重复版本会让执行顺序不确定，因此发现重复直接抛错，避免带着歧义跑迁移。
    返回对象字段：File（FileInfo）、RelativePath（相对迁移根目录、统一用 /）、Version（V<数字>）、
    Checksum（脚本原始字节的 SHA-256 小写值）。记录表以相对路径作为 name 主键，因此路径也是迁移身份的一部分。
.NOTES
    校验和按文件原始内容计算；脚本登记进 schema_migration 后不可再修改，否则后续执行会因校验和不一致中止。
#>
function Get-DatabaseMigrationRecords {
    param([Parameter(Mandatory)]$Database)
    $entries = @()
    $seenVersions = @{}
    foreach ($dir in (Get-MigrationSourceDirs -Database $Database)) {
        if (-not (Test-Path -LiteralPath $dir)) {
            throw "数据库 $($Database.Name) 的迁移目录不存在：$dir"
        }
        foreach ($file in (Get-ChildItem -LiteralPath $dir -File -Filter '*.sql')) {
            $versionNumber = Get-MigrationVersion -FileName $file.Name
            if ($versionNumber -lt 0) { continue }
            if ($seenVersions.ContainsKey($versionNumber)) {
                throw "数据库 $($Database.Name) 存在重复迁移版本 V${versionNumber}：$($seenVersions[$versionNumber]) 与 $($file.Name)。同一库内版本号必须唯一。"
            }
            $seenVersions[$versionNumber] = $file.Name
            $entries += [pscustomobject]@{
                VersionNumber = $versionNumber
                File = $file
            }
        }
    }

    $records = @()
    # 按数字版本号排序，避免字符串排序出现 V10 跑到 V2 前面的问题。
    foreach ($entry in ($entries | Sort-Object VersionNumber)) {
        $relative = $entry.File.FullName.Substring($MigrationsRoot.Length + 1).Replace('\', '/')
        $records += [pscustomobject]@{
            File = $entry.File
            RelativePath = $relative
            Version = "V$($entry.VersionNumber)"
            Checksum = (Get-FileHash -LiteralPath $entry.File.FullName -Algorithm SHA256).Hash.ToLower()
        }
    }
    return $records
}

<#
.SYNOPSIS
    读取数据库的迁移接入状态：业务表数量与已登记迁移记录数。
.DESCRIPTION
    必须在 schema_migration 记录表创建后调用。业务表数量排除 schema_migration 本身，用于区分全新空库与存量库；
    已登记记录数用于判断库里是否已经有迁移历史。该函数只执行只读查询，失败时抛出异常，
    避免在状态不明时继续执行或登记迁移。
#>
function Get-DatabaseMigrationState {
    param([Parameter(Mandatory)][string]$Password, [Parameter(Mandatory)]$Database)
    $schemaLiteral = $Database.Name.Replace("'", "''")
    $tableCount = [int](Invoke-MySqlScalar -Password $Password -Database $Database.Name `
        -Query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$schemaLiteral' AND table_name <> '$MigrationTable';")
    $recordCount = [int](Invoke-MySqlScalar -Password $Password -Database $Database.Name `
        -Query "SELECT COUNT(*) FROM ``$MigrationTable``;")
    return [pscustomobject]@{
        ExistingTables = $tableCount
        AppliedRecords = $recordCount
    }
}

<#
.SYNOPSIS
    建库建号 + 按记录表增量执行各库迁移，并支持存量库一次性接入基线。
.DESCRIPTION
    分两阶段执行，避免处理到中途才发现某个存量库无法接入而留下半迁移状态：
      1. 预检与初始化：先完整收集并校验各库迁移脚本（目录存在、版本号唯一），再幂等建库、建服务账号、授权、
         创建 schema_migration 记录表，并读取每个库的业务表数量与已有记录数。
      2. 迁移/接入：全新库（无业务表）按版本号执行全部脚本并逐条登记；已接入库按记录表跳过已执行项，
         仅执行新增脚本；存量库（已有业务表但记录数为 0）默认直接抛错，必须由运维显式使用 adopt 命令
         或 -AdoptExisting 确认库结构已与当前发布包一致后，才把当前全部脚本的路径、版本与 SHA-256
         写入记录表作为基线（不重复执行历史脚本）。

    校验和规则：已登记且 checksum 一致 → 跳过；checksum 不一致 → 直接中止。已应用的迁移不可修改，
    需人工核对库结构后同步记录表（相当于 Flyway repair）。脚本执行失败立即抛出，后续数据库不再处理；
    数据库迁移不做自动回滚，执行前应按部署流程备份。

    幂等与并发边界：建库、建号、授权、建记录表可重复执行；基线写入前通过状态检查确保只在记录为空时发生，
    主键 name 也会阻止重复基线。数据库迁移整体不是并发安全的，同一目标库不应同时运行两个 migrate/adopt
    进程，否则可能在脚本执行后写记录时触发主键冲突，需要人工核对已执行内容后再重试。
#>
function Invoke-DatabaseMigrations {
    param(
        [Parameter(Mandatory)]$EnvMap,
        [switch]$AdoptExisting
    )
    $rootPassword = Get-EnvValue -Map $EnvMap -Key $MySqlAdminPasswordVar
    if ($rootPassword -eq '') { throw "deploy.env 缺少 $MySqlAdminPasswordVar，无法初始化数据库。" }

    Write-Step '数据库：建库建号与迁移'

    # 预检阶段：先完整收集脚本并校验版本唯一，避免已经改过部分库之后才因脚本命名问题失败。
    $plans = @()
    foreach ($db in $Databases) {
        $records = @(Get-DatabaseMigrationRecords -Database $db)
        if ($records.Count -eq 0) {
            throw "数据库 $($db.Name) 未找到任何 V<n>__*.sql 迁移脚本，请检查发布包 sql\migrations\$($db.Name) 是否完整。"
        }
        $plans += [pscustomobject]@{
            Database = $db
            Records = $records
            ExistingTables = 0
            AppliedRecords = 0
            NeedsAdoption = $false
        }
    }

    # 第一阶段：建库建号、创建记录表并探测每个库的状态；本阶段只做幂等初始化，不执行任何业务迁移。
    foreach ($plan in $plans) {
        $db = $plan.Database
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

        $state = Get-DatabaseMigrationState -Password $rootPassword -Database $db
        $plan.ExistingTables = $state.ExistingTables
        $plan.AppliedRecords = $state.AppliedRecords
        # 存量库判定：已有业务表但一条迁移记录都没有，说明库不是由部署工具迁移出来的。
        # 若已有部分记录，则视为已接入，后续按正常增量规则补齐未登记脚本。
        $plan.NeedsAdoption = ($state.ExistingTables -gt 0 -and $state.AppliedRecords -eq 0)
    }

    # 存量库接入闸门：未显式确认时在真正执行任何迁移前统一中止，避免部分库已执行、部分库报错。
    $unadopted = @($plans | Where-Object { $_.NeedsAdoption })
    if ($unadopted.Count -gt 0 -and -not $AdoptExisting) {
        $names = ($unadopted | ForEach-Object { "$($_.Database.Name)（$($_.ExistingTables) 张业务表）" }) -join '、'
        throw "检测到存量库但迁移记录为空：$names。请先确认库内结构已与当前发布包一致，再执行 order-system.ps1 adopt 登记基线（或在 install/update/migrate 上附加 -AdoptExisting）；结构未核对时不要直接登记，否则未执行的迁移会被跳过。"
    }

    # 第二阶段：执行增量迁移；存量库仅在显式选择接入时登记基线，不重复执行历史脚本。
    foreach ($plan in $plans) {
        $db = $plan.Database
        if ($plan.NeedsAdoption) {
            # 接入基线：把当前包内该库的全部版本脚本登记为已应用，applied_at 统一记为接入时间。
            # 这里不执行 SQL，只写记录；用一条多值 INSERT 让全量基线登记在单条语句内原子完成，
            # 若主键 name 冲突（并发接入或重复登记）整条语句失败回滚，不会留下部分基线记录，
            # 也不会覆盖已有 checksum。接入后下一次 migrate 会按 checksum 校验并继续执行未来新增脚本。
            $values = @()
            foreach ($record in $plan.Records) {
                $escapedName = $record.RelativePath.Replace("'", "''")
                $values += "('$($record.Version)','$escapedName',NOW(),'$($record.Checksum)')"
            }
            $insert = "INSERT INTO ``$MigrationTable`` (version, name, applied_at, checksum) VALUES $($values -join ',');"
            Invoke-MySql -Password $rootPassword -Database $db.Name -Query $insert
            Write-Ok "$($db.Name) 存量库已接入迁移基线（登记 $($plan.Records.Count) 个脚本，未重复执行）"
            continue
        }

        foreach ($record in $plan.Records) {
            $escapedName = $record.RelativePath.Replace("'", "''")
            $existing = Invoke-MySqlScalar -Password $rootPassword -Database $db.Name `
                -Query "SELECT checksum FROM ``$MigrationTable`` WHERE name='$escapedName' LIMIT 1;"
            if ($existing -ne '') {
                if ($existing -ne $record.Checksum) {
                    # 已应用的迁移不可修改：文件被改过意味着「库里的结构」与「脚本描述的结构」已不一致，
                    # 继续执行只会让差异扩大。这里直接中止，交由人工核对后同步记录表（相当于 Flyway repair）。
                    throw "$($db.Name)/$($record.RelativePath) 已执行但文件内容已变更（记录 checksum=$existing，当前=$($record.Checksum)）。已应用的迁移不可修改；如确认为人工修复，请先核对库内结构并同步 $MigrationTable 中该行 checksum 后再执行。"
                }
                continue
            }

            Invoke-MySql -Password $rootPassword -Database $db.Name -InputFile $record.File.FullName
            $insert = "INSERT INTO ``$MigrationTable`` (version, name, applied_at, checksum) VALUES ('$($record.Version)','$escapedName',NOW(),'$($record.Checksum)');"
            Invoke-MySql -Password $rootPassword -Database $db.Name -Query $insert
            Write-Ok "$($db.Name) 已执行 $($record.RelativePath)"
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
    if (-not $SkipDb) { Invoke-DatabaseMigrations -EnvMap $envMap -AdoptExisting:$AdoptExisting }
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

    if (-not $SkipDb) { Invoke-DatabaseMigrations -EnvMap $envMap -AdoptExisting:$AdoptExisting }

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
    Invoke-DatabaseMigrations -EnvMap $envMap -AdoptExisting:$AdoptExisting
}

<#
.SYNOPSIS
    接入存量库：为已有业务表但迁移记录为空的库登记当前迁移基线。
.DESCRIPTION
    adopt 只允许显式调用，等价于 migrate -AdoptExisting；它仍会执行幂等建库/建号/授权与记录表创建，
    但不会执行存量库的历史迁移脚本，只按当前发布包内脚本写入 schema_migration 基线记录。
    调用前必须确认这些库的结构已与当前发布包一致，否则未执行的脚本会被误标为已应用。
    全新空库在这个命令下仍按正常流程执行全部迁移。
#>
function Invoke-Adopt {
    Initialize-DeployLayout
    $envMap = Get-DeployEnv
    Invoke-DatabaseMigrations -EnvMap $envMap -AdoptExisting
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
    'adopt'     { Invoke-Adopt }
    'migrate'   { Invoke-Migrate }
    'status'    { Show-Status }
    'start'     { Invoke-Start }
    'stop'      { Invoke-Stop }
    'restart'   { Invoke-Restart }
    'uninstall' { Invoke-Uninstall }
    'help'      { Show-Help }
}
