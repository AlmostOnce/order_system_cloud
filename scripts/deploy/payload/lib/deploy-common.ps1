<#
.SYNOPSIS
    Windows 部署包的公共函数库：日志、权限校验、变量文件解析、端口与健康检查、WinSW 服务封装。

.DESCRIPTION
    被包内 order-system.ps1 dot-source。所有函数只做通用动作，不包含具体子命令的业务流程，
    以保证 install / update / rollback / migrate / status 复用同一套"探测端口、读变量、装服务"的实现。

.NOTES
    依赖 config.ps1 已先被 dot-source（使用其中的 $HealthPath、$WinSwExe、$ServiceDependencies 等常量）。
#>

# 统一日志前缀，便于运维在长输出中定位阶段。不使用 Write-Host 的颜色做唯一区分，避免日志重定向后丢失语义。
function Write-Step { param([string]$Message) Write-Host "==> $Message" -ForegroundColor Cyan }
function Write-Ok   { param([string]$Message) Write-Host "[ok]    $Message" -ForegroundColor Green }
function Write-Info { param([string]$Message) Write-Host "[info]  $Message" }
function Write-Warn { param([string]$Message) Write-Host "[warn]  $Message" -ForegroundColor Yellow }
function Write-Err  { param([string]$Message) Write-Host "[error] $Message" -ForegroundColor Red }

<#
.SYNOPSIS
    校验当前会话是否具备管理员权限。
.DESCRIPTION
    安装/卸载 Windows 服务、读写 HKLM 与系统目录都需要管理员权限；
    提前失败并给出明确提示，优于执行到一半才因权限被拒。
#>
function Assert-Administrator {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw '需要管理员权限：请以“管理员身份”打开 PowerShell 后重新运行本脚本。'
    }
}

<#
.SYNOPSIS
    校验 $JavaExe 真实存在，且其大版本等于 $RequiredJavaMajor。
.DESCRIPTION
    服务由 WinSW 以 java.exe 为 <executable> 直接拉起，JDK 路径在安装期就被写进服务定义：
    路径不存在或版本不符时，安装与注册全部成功，失败要等到服务启动才暴露，
    运维在服务列表只看到"已停止"，定位成本高。因此在会拉起服务的子命令里先校验一次。

    校验失败一律抛异常终止，不做降级：用错版本的 JDK 跑起来必然出问题，
    与其让它起一个可疑的进程，不如在动手前就停下并告知怎么修（ORDER_JAVA_HOME）。

    版本号只取 -version 输出中第一处引号内的串，并兼容两种编号形式：
    9 及以后为 "25.0.5.1"（大版本取第一段），8 及以前为 "1.8.0_292"（大版本取第二段）。
#>
function Assert-JavaVersion {
    if (-not (Test-Path -LiteralPath $JavaExe)) {
        throw "找不到 java.exe：$JavaExe。请安装 JDK $RequiredJavaMajor，或用环境变量 ORDER_JAVA_HOME 指向 JDK 根目录。"
    }

    # java -version 把版本信息写到 stderr，需合并后再匹配，否则拿到空串。
    $output = (& $JavaExe -version 2>&1 | Out-String)
    $match = [regex]::Match($output, 'version "([^"]+)"')
    if (-not $match.Success) {
        throw "无法解析 java 版本；$JavaExe -version 的输出为：$output"
    }

    $version = $match.Groups[1].Value
    $major = if ($version.StartsWith('1.')) { [int]$version.Split('.')[1] } else { [int]$version.Split('.')[0] }
    if ($major -ne $RequiredJavaMajor) {
        throw "JDK 版本不符：需要大版本 $RequiredJavaMajor，实际为 $version（$JavaExe）。请安装匹配的 JDK，或用 ORDER_JAVA_HOME 指定。"
    }

    Write-Ok "JDK $version（$JavaHome）"
}

<#
.SYNOPSIS
    把 .env 文本解析为有序哈希表。
.DESCRIPTION
    规则与常见 dotenv 一致：
      - 忽略空行与以 # 开头的注释行；
      - 按第一个 = 切分键值，值中允许再出现 =（如 Base64 的 NACOS_AUTH_TOKEN）；
      - 去掉值两端成对的单/双引号。
    不在此处展开变量引用，避免引入与各服务 Spring 配置不同的语义。
#>
function ConvertFrom-EnvFile {
    param([Parameter(Mandatory)][string]$Path)
    $map = [ordered]@{}
    if (-not (Test-Path -LiteralPath $Path)) {
        return $map
    }
    foreach ($line in (Get-Content -LiteralPath $Path -Encoding UTF8)) {
        $trimmed = $line.Trim()
        if ($trimmed -eq '' -or $trimmed.StartsWith('#')) { continue }
        $idx = $trimmed.IndexOf('=')
        if ($idx -lt 1) { continue }
        $key = $trimmed.Substring(0, $idx).Trim()
        $value = $trimmed.Substring($idx + 1).Trim()
        if ($value.Length -ge 2) {
            $first = $value.Substring(0, 1)
            $last = $value.Substring($value.Length - 1, 1)
            if (($first -eq '"' -and $last -eq '"') -or ($first -eq "'" -and $last -eq "'")) {
                $value = $value.Substring(1, $value.Length - 2)
            }
        }
        $map[$key] = $value
    }
    return $map
}

<#
.SYNOPSIS
    读取部署变量文件（$DeployEnvFile），不存在时返回空哈希表。
#>
function Get-DeployEnv {
    return (ConvertFrom-EnvFile -Path $DeployEnvFile)
}

<#
.SYNOPSIS
    从部署变量表中取值，缺失时用默认值兜底。
#>
function Get-EnvValue {
    param(
        [Parameter(Mandatory)]$Map,
        [Parameter(Mandatory)][string]$Key,
        [string]$Default = ''
    )
    if ($Map.Contains($Key) -and $Map[$Key] -ne '') { return $Map[$Key] }
    return $Default
}

<#
.SYNOPSIS
    生成经 XML 转义的属性文本，避免密码中的 & < > " 破坏服务定义。
#>
function ConvertTo-XmlAttribute {
    param([AllowEmptyString()][string]$Value)
    if ($null -eq $Value) { return '' }
    return $Value.Replace('&', '&amp;').Replace('<', '&lt;').Replace('>', '&gt;').Replace('"', '&quot;')
}

<#
.SYNOPSIS
    探测本机端口是否已被监听。
#>
function Test-PortOpen {
    param([Parameter(Mandatory)][int]$Port)
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $client.Connect('127.0.0.1', $Port)
        return $true
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

<#
.SYNOPSIS
    在超时时间内轮询端口，直到监听或超时。
#>
function Wait-PortOpen {
    param([Parameter(Mandatory)][int]$Port, [int]$TimeoutSeconds = 120)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-PortOpen -Port $Port) { return $true }
        Start-Sleep -Seconds 2
    }
    return $false
}

<#
.SYNOPSIS
    调用服务的 Spring Boot 健康端点，判断是否 UP。
.DESCRIPTION
    端口通了不等于就绪（还在初始化）或健康（依赖不可达可能返回 DOWN），
    因此按 /actuator/health 的 status 字段判定；任何网络/解析异常都视为未就绪。
#>
function Test-ServiceHealth {
    param([Parameter(Mandatory)][int]$Port)
    try {
        $resp = Invoke-RestMethod -Uri "http://127.0.0.1:$Port$HealthPath" -TimeoutSec 5 -ErrorAction Stop
        return ($resp.status -eq 'UP')
    } catch {
        return $false
    }
}

<#
.SYNOPSIS
    轮询服务健康端点，直到 UP 或超时；返回是否成功。
#>
function Wait-ServiceHealth {
    param([Parameter(Mandatory)][int]$Port, [int]$TimeoutSeconds = 180)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-ServiceHealth -Port $Port) { return $true }
        Start-Sleep -Seconds 3
    }
    return $false
}

<#
.SYNOPSIS
    依据服务清单、变量表与 jar 路径生成 WinSW 服务定义 XML 文本。
.DESCRIPTION
    设计要点：
      - 由本函数在安装时把变量"烘焙"进 <env>，而不是让服务去读 deploy.env：
        WinSW 不支持 EnvironmentFile，且服务以无会话方式运行，读不到用户级环境；
        变量统一落在包内生成的 XML 里，秘密文件本身不入 Git。
      - java 直接作为 <executable>，WinSW 能准确跟踪进程，停止时无需进程树级联。
      - SkyWalking 的 -javaagent 与 SW_AGENT_* 仅在该服务配置了 agent 时注入。
#>
function New-WinSwServiceXml {
    param(
        [Parameter(Mandatory)]$Service,
        [Parameter(Mandatory)]$EnvTable,
        [Parameter(Mandatory)][string]$JarPath,
        [Parameter(Mandatory)][string]$LogDir
    )

    # 变量行：键值都做 XML 转义，避免密码中的特殊字符破坏服务定义。
    $envLines = New-Object System.Collections.Generic.List[string]
    foreach ($key in $EnvTable.Keys) {
        $envLines.Add(('  <env name="{0}" value="{1}"/>' -f (ConvertTo-XmlAttribute $key), (ConvertTo-XmlAttribute $EnvTable[$key])))
    }

    # JVM 参数：基础堆参数 + 可选 javaagent。路径含空格时用引号包裹。
    $jvmOpts = @(Get-ServiceJvmOpts -Service $Service.Name)
    if ($SkyWalkingAgent -ne '') {
        $jvmOpts += ('-javaagent:"{0}"' -f $SkyWalkingAgent)
    }
    $argLine = ($jvmOpts -join ' ') + (' -jar "{0}"' -f $JarPath)

    # 依赖：中间件 Windows 服务名，未配置时省略 depend 段，避免在非服务化中间件环境安装失败。
    $dependBlock = ''
    if ($ServiceDependencies.Count -gt 0) {
        $dependBlock = ($ServiceDependencies | ForEach-Object { "  <depend>$_</depend>" }) -join "`r`n"
    }

    $xml = @"
<service>
  <id>$($Service.Name)</id>
  <name>$($Service.Name)</name>
  <description>order-system-cloud $($Service.Name) on port $($Service.Port)</description>
  <executable>$JavaExe</executable>
  <arguments>$argLine</arguments>
  <workingdirectory>$(Split-Path $JarPath -Parent)</workingdirectory>
  <env name="JAVA_HOME" value="$(ConvertTo-XmlAttribute $JavaHome)"/>
$($envLines -join "`r`n")
$dependBlock
  <startmode>Automatic</startmode>
  <logpath>$LogDir</logpath>
  <log mode="roll-by-size"><sizeThreshold>10240</sizeThreshold><keepFiles>5</keepFiles></log>
  <onfailure action="restart" delay="10 sec"/>
  <resetfailure>1 hour</resetfailure>
</service>
"@
    return $xml
}

<#
.SYNOPSIS
    安装或重装一个 WinSW 服务。
.DESCRIPTION
    与开发机 install-services.ps1 同一思路：每个服务用独立的 <服务名>.exe 复制自包内的 WinSW.exe，
    避免通用 exe 无法确定配置文件名。已存在时先停再卸，等待 SCM 释放句柄后再覆盖。
#>
function Install-WinSwService {
    param([Parameter(Mandatory)][string]$Id, [Parameter(Mandatory)][string]$Xml, [Parameter(Mandatory)][string]$InstallDir)
    if (-not (Test-Path -LiteralPath $WinSwExe)) {
        throw "缺少 WinSW.exe：$WinSwExe。请确认发布包 assets 内含 WinSW，或用 ORDER_WINSW_EXE 指定。"
    }
    try { [xml]$Xml | Out-Null } catch { throw "服务 $Id 的 XML 配置无效：$($_.Exception.Message)" }

    New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
    $exe = Join-Path $InstallDir "$Id.exe"
    $path = Join-Path $InstallDir "$Id.xml"

    if (Get-Service -Name $Id -ErrorAction SilentlyContinue) {
        Stop-Service -Name $Id -Force -ErrorAction SilentlyContinue
        for ($i = 0; $i -lt 30; $i++) {
            # 服务可能在等待期间被外部卸载；Get-Service 失败时视为已停止，避免在 ErrorActionPreference=Stop 下抛出中断。
            $current = Get-Service -Name $Id -ErrorAction SilentlyContinue
            if (-not $current -or $current.Status -eq 'Stopped') { break }
            Start-Sleep -Seconds 1
        }
        if (Test-Path -LiteralPath $exe) { & $exe uninstall 2>&1 | Out-Null } else { sc.exe delete $Id | Out-Null }
        for ($i = 0; $i -lt 20; $i++) {
            if (-not (Get-Service -Name $Id -ErrorAction SilentlyContinue)) { break }
            Start-Sleep -Seconds 1
        }
    }

    # 卸载后 SCM 可能短暂持有 exe 句柄，重试覆盖，避免偶发占用导致安装中断。
    $copied = $false
    for ($i = 0; $i -lt 20; $i++) {
        try { Copy-Item -LiteralPath $WinSwExe -Destination $exe -Force -ErrorAction Stop; $copied = $true; break }
        catch { Start-Sleep -Seconds 1 }
    }
    if (-not $copied) { throw "无法覆盖 $exe，请确认服务已停止后重试" }

    Set-Content -LiteralPath $path -Value $Xml -Encoding UTF8
    $output = & $exe install 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "WinSW 安装服务 $Id 失败，退出码 $LASTEXITCODE；输出：$output"
    }
}

<#
.SYNOPSIS
    停止并移除一个 WinSW 服务；服务不存在时静默返回。
#>
function Uninstall-WinSwService {
    param([Parameter(Mandatory)][string]$Id, [Parameter(Mandatory)][string]$InstallDir)
    if (-not (Get-Service -Name $Id -ErrorAction SilentlyContinue)) { return }
    $exe = Join-Path $InstallDir "$Id.exe"
    if (Test-Path -LiteralPath $exe) { & $exe stop 2>&1 | Out-Null } else { Stop-Service -Name $Id -Force -ErrorAction SilentlyContinue }
    Start-Sleep -Seconds 2
    if (Test-Path -LiteralPath $exe) { & $exe uninstall 2>&1 | Out-Null } else { sc.exe delete $Id | Out-Null }
    Start-Sleep -Seconds 2
}

<#
.SYNOPSIS
    启动服务并等待其健康端点就绪。
.DESCRIPTION
    update/install 都要求"起来了且健康"，仅 Start-Service 成功不足以判定；
    返回 $true 表示健康检查通过，调用方可据此决定是否回滚。
#>
function Start-AppService {
    param([Parameter(Mandatory)]$Service, [int]$TimeoutSeconds = 180)
    $svc = Get-Service -Name $Service.Name -ErrorAction SilentlyContinue
    if (-not $svc) { Write-Warn "服务 $($Service.Name) 未安装，跳过启动"; return $false }
    if ($svc.Status -ne 'Running') {
        Start-Service -Name $Service.Name
    }
    return (Wait-ServiceHealth -Port $Service.Port -TimeoutSeconds $TimeoutSeconds)
}

<#
.SYNOPSIS
    停止服务并等待进入 Stopped 状态。
#>
function Stop-AppService {
    param([Parameter(Mandatory)]$Service)
    $svc = Get-Service -Name $Service.Name -ErrorAction SilentlyContinue
    if (-not $svc) { return }
    if ($svc.Status -ne 'Stopped') {
        Stop-Service -Name $Service.Name -Force -ErrorAction SilentlyContinue
        for ($i = 0; $i -lt 30; $i++) {
            # 服务可能在等待期间被外部卸载；Get-Service 失败时视为已停止，避免在 ErrorActionPreference=Stop 下抛出中断。
            $current = Get-Service -Name $Service.Name -ErrorAction SilentlyContinue
            if (-not $current -or $current.Status -eq 'Stopped') { return }
            Start-Sleep -Seconds 1
        }
        Write-Warn "服务 $($Service.Name) 停止超时"
    }
}
