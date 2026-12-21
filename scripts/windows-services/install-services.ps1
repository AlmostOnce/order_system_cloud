#Requires -RunAsAdministrator
<#
.SYNOPSIS
    将 E:\dev-services 下的本机开发中间件注册为 Windows 服务。

.DESCRIPTION
    - Nacos、Seata、RocketMQ NameServer/Broker、Nginx 使用 WinSW 包装为服务；
    - Elasticsearch 使用官方 elasticsearch-service.bat；
    - MongoDB 使用 mongod --install；
    - MySQL80 已经是系统服务，只作为 Nacos 的启动依赖。
    本脚本只注册和启动服务，不修改各组件配置与数据目录；RocketMQ 通过
    -Duser.home=C:\Users\DELL 继续使用原有 store 与日志目录。
    重复执行会先卸载再重装 WinSW 服务，ES 与 MongoDB 已存在时跳过安装。

.PARAMETER Uninstall
    停止并移除本脚本注册的服务，保留数据目录。

.NOTES
    必须在管理员 PowerShell 中运行。脚本会把过程写入
    E:\dev-services\_service-wrapper\install.log。
#>
param(
    [switch]$Uninstall,
    [string[]]$Only = @()
)

$ErrorActionPreference = 'Stop'

$root = 'E:\dev-services'
$wrapperDir = Join-Path $root '_service-wrapper'
$logRoot = Join-Path $wrapperDir 'logs'
$winsw = Join-Path $wrapperDir 'WinSW.exe'
$javaHome = 'F:\Eclipse Temurin JDK_25.0.5.1'
$javaExe = Join-Path $javaHome 'bin\java.exe'

$nacosHome = Join-Path $root 'nacos'
$seataHome = Join-Path $root 'apache-seata-2.5.0-incubating-bin\seata-server'
$rocketHome = Join-Path $root 'rocketmq-all-5.3.2-bin-release'
$esHome = Join-Path $root 'elasticsearch-9.5.7'
$mongoHome = Join-Path $root 'mongodb-win32-x86_64-windows-7.0.50'
$nginxHome = Join-Path $root 'nginx-1.27.5'

# Nacos 与 RocketMQ 的启动参数使用正斜杠，避免 XML 中反斜杠转义歧义。
$nacosUnix = $nacosHome.Replace('\', '/')
$rocketUnix = $rocketHome.Replace('\', '/')

# 服务需要独立于当前登录会话找到 java；把机器 PATH 与 JDK bin 一起写进服务环境。
$machinePath = [Environment]::GetEnvironmentVariable('Path', 'Machine')
$servicePath = (Join-Path $javaHome 'bin') + ';' + $machinePath
$servicePathXml = $servicePath.Replace('&', '&amp;').Replace('<', '&lt;').Replace('>', '&gt;')

New-Item -ItemType Directory -Force -Path $logRoot | Out-Null

Start-Transcript -Path (Join-Path $wrapperDir 'install.log') -Force | Out-Null

function Install-WinSwService {
    param(
        [string]$Id,
        [string]$Content
    )
    # WinSW 2.x 的约定是 <服务名>.exe 与同名 .xml 放在同一目录，直接运行该 exe 完成安装；
    # 使用独立 exe 可以避免通用 WinSW.exe 无法确定配置文件名的问题。
    $exe = Join-Path $wrapperDir "$Id.exe"
    $path = Join-Path $wrapperDir "$Id.xml"
    try {
        [xml]$Content | Out-Null
    } catch {
        throw "服务 $Id 的 XML 配置无效: $($_.Exception.Message)"
    }

    # 已存在时先停再卸；用 WaitForStatus 等待服务真正停止，避免包装器仍占用 exe。
    if (Get-Service -Name $Id -ErrorAction SilentlyContinue) {
        try {
            Stop-Service -Name $Id -Force -ErrorAction Stop
            (Get-Service -Name $Id).WaitForStatus('Stopped', [TimeSpan]::FromSeconds(30))
        } catch {
            Write-Host "[warn] $Id 停止超时，继续尝试卸载"
        }
        if (Test-Path $exe) {
            & $exe uninstall 2>&1 | Out-Null
        } else {
            sc.exe delete $Id | Out-Null
        }
        for ($i = 0; $i -lt 20; $i++) {
            if (-not (Get-Service -Name $Id -ErrorAction SilentlyContinue)) {
                break
            }
            Start-Sleep -Seconds 1
        }
    }

    # 服务卸载后 SCM 可能短暂持有 exe 句柄，重试覆盖，避免偶发占用导致安装中断。
    $copied = $false
    for ($i = 0; $i -lt 20; $i++) {
        try {
            Copy-Item -Path $winsw -Destination $exe -Force -ErrorAction Stop
            $copied = $true
            break
        } catch {
            Start-Sleep -Seconds 1
        }
    }
    if (-not $copied) {
        throw "无法覆盖 $exe，请确认服务已停止后重试"
    }
    Set-Content -Path $path -Value $Content -Encoding UTF8
    New-Item -ItemType Directory -Force -Path (Join-Path $logRoot $Id) | Out-Null

    $output = & $exe install 2>&1
    $output | Out-File -FilePath (Join-Path $logRoot "$Id-install.log") -Encoding UTF8 -Append
    if ($LASTEXITCODE -ne 0) {
        throw "WinSW 安装服务 $Id 失败，退出码 $LASTEXITCODE，详情见 $logRoot\$Id-install.log"
    }
    Write-Host "[install] $Id"
}

function Uninstall-WinSwService {
    param([string]$Id)
    $exe = Join-Path $wrapperDir "$Id.exe"
    if (-not (Get-Service -Name $Id -ErrorAction SilentlyContinue)) {
        return
    }
    & $exe stop 2>&1 | Out-Null
    Start-Sleep -Seconds 2
    & $exe uninstall 2>&1 | Out-Null
    Start-Sleep -Seconds 2
    Write-Host "[remove] $Id"
}

function Test-LocalPort {
    param([int]$Port)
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

function Wait-LocalPort {
    param(
        [int]$Port,
        [int]$TimeoutSeconds
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-LocalPort -Port $Port) {
            return $true
        }
        Start-Sleep -Seconds 2
    }
    return $false
}

try {
    if (-not (Test-Path $winsw)) {
        throw "缺少 WinSW：$winsw。请先下载 WinSW 2.12.0 x64 到该路径。"
    }

    if ($Uninstall) {
        foreach ($id in @('NginxServer', 'RocketMQBroker', 'RocketMQNamesrv', 'SeataServer', 'NacosServer')) {
            Uninstall-WinSwService -Id $id
        }
        if (Get-Service -Name 'elasticsearch-service-x64' -ErrorAction SilentlyContinue) {
            Push-Location (Join-Path $esHome 'bin')
            try { & .\elasticsearch-service.bat remove 2>&1 | Out-Null } finally { Pop-Location }
            Write-Host '[remove] elasticsearch-service-x64'
        }
        if (Get-Service -Name 'MongoDB' -ErrorAction SilentlyContinue) {
            & (Join-Path $mongoHome 'bin\mongod.exe') --remove --serviceName MongoDB 2>&1 | Out-Null
            Write-Host '[remove] MongoDB'
        }
        return
    }

    # 手动启动的 nginx 会占用 8088，注册服务前必须先退出。
    if (($Only.Count -eq 0 -or $Only -contains 'NginxServer') -and (Get-Process -Name nginx -ErrorAction SilentlyContinue)) {
        Push-Location $nginxHome
        try { & .\nginx.exe -s quit 2>&1 | Out-Null } finally { Pop-Location }
        Start-Sleep -Seconds 3
        Get-Process -Name nginx -ErrorAction SilentlyContinue | Stop-Process -Force
    }

    # Nacos：直接启动 java，绕过 startup.cmd 末尾的 pause，避免 JVM 退出后服务仍显示运行。
    # NACOS_DB_PORT=9095 对应本机 MySQL80；配置库为 nacos_config。
    $nacosXml = @"
<service>
  <id>NacosServer</id>
  <name>Nacos Server (dev)</name>
  <description>Nacos 3.0.3 standalone, config database on local MySQL port 9095.</description>
  <executable>$javaExe</executable>
  <arguments>-Xms512m -Xmx512m -Xmn256m -Dnacos.standalone=true -Dnacos.deployment.mode=merged -Dloader.path=$nacosUnix/plugins,$nacosUnix/plugins/health,$nacosUnix/plugins/cmdb,$nacosUnix/plugins/selector -Dnacos.home=$nacosUnix -jar $nacosUnix/target/nacos-server.jar --spring.config.additional-location=file:$nacosUnix/conf/ --logging.config=$nacosUnix/conf/nacos-logback.xml nacos.nacos</arguments>
  <workingdirectory>$nacosHome</workingdirectory>
  <env name="JAVA_HOME" value="$javaHome"/>
  <env name="NACOS_DB_PORT" value="9095"/>
  <stopexecutable>cmd.exe</stopexecutable>
  <stoparguments>/c "$nacosHome\bin\shutdown.cmd"</stoparguments>
  <stopparentprocessfirst>true</stopparentprocessfirst>
  <depend>MySQL80</depend>
  <startmode>Automatic</startmode>
  <logpath>$logRoot\NacosServer</logpath>
  <log mode="roll-by-size"><sizeThreshold>10240</sizeThreshold><keepFiles>5</keepFiles></log>
  <onfailure action="restart" delay="10 sec"/>
  <resetfailure>1 hour</resetfailure>
</service>
"@

    # Seata：官方 bat 会前台运行 java，没有 pause；停止时由 WinSW 结束进程树。
    $seataXml = @"
<service>
  <id>SeataServer</id>
  <name>Seata Server (dev)</name>
  <description>Seata 2.5.0 TC on 127.0.0.1:9109, registry in local Nacos.</description>
  <executable>cmd.exe</executable>
  <arguments>/c "$seataHome\bin\seata-server.bat"</arguments>
  <workingdirectory>$seataHome\bin</workingdirectory>
  <env name="JAVA_HOME" value="$javaHome"/>
  <env name="PATH" value="$servicePathXml"/>
  <stopparentprocessfirst>true</stopparentprocessfirst>
  <depend>NacosServer</depend>
  <startmode>Automatic</startmode>
  <delayedAutoStart>true</delayedAutoStart>
  <logpath>$logRoot\SeataServer</logpath>
  <log mode="roll-by-size"><sizeThreshold>10240</sizeThreshold><keepFiles>5</keepFiles></log>
  <onfailure action="restart" delay="10 sec"/>
  <resetfailure>1 hour</resetfailure>
</service>
"@

    # RocketMQ 使用 -Duser.home 指回原用户目录，继续使用 C:\Users\DELL\store 中的消息数据与日志。
    $namesrvXml = @"
<service>
  <id>RocketMQNamesrv</id>
  <name>RocketMQ NameServer (dev)</name>
  <description>RocketMQ 5.3.2 NameServer on 127.0.0.1:9876.</description>
  <executable>cmd.exe</executable>
  <arguments>/c "$rocketHome\bin\mqnamesrv.cmd"</arguments>
  <workingdirectory>$rocketHome\bin</workingdirectory>
  <env name="JAVA_HOME" value="$javaHome"/>
  <env name="ROCKETMQ_HOME" value="$rocketHome"/>
  <env name="PATH" value="$servicePathXml"/>
  <env name="JAVA_OPT_EXT" value="-Duser.home=C:\Users\DELL"/>
  <stopexecutable>cmd.exe</stopexecutable>
  <stoparguments>/c "$rocketHome\bin\mqshutdown.cmd" namesrv</stoparguments>
  <stopparentprocessfirst>true</stopparentprocessfirst>
  <startmode>Automatic</startmode>
  <logpath>$logRoot\RocketMQNamesrv</logpath>
  <log mode="roll-by-size"><sizeThreshold>10240</sizeThreshold><keepFiles>5</keepFiles></log>
  <onfailure action="restart" delay="10 sec"/>
  <resetfailure>1 hour</resetfailure>
</service>
"@

    # cmd /c 同时出现多个带引号路径时会截断引号，Broker 的 -c 配置路径单独放进包装脚本。
    $brokerRun = Join-Path $wrapperDir 'RocketMQBroker.run.cmd'
    Set-Content -Path $brokerRun -Encoding ASCII -Value "@echo off`r`ncall `"$rocketHome\bin\mqbroker.cmd`" -n 127.0.0.1:9876 -c `"$rocketHome\conf\broker.conf`""

    $brokerXml = @"
<service>
  <id>RocketMQBroker</id>
  <name>RocketMQ Broker (dev)</name>
  <description>RocketMQ 5.3.2 broker-a, listens on 127.0.0.1:10911.</description>
  <executable>cmd.exe</executable>
  <arguments>/c "$brokerRun"</arguments>
  <workingdirectory>$rocketHome\bin</workingdirectory>
  <env name="JAVA_HOME" value="$javaHome"/>
  <env name="ROCKETMQ_HOME" value="$rocketHome"/>
  <env name="PATH" value="$servicePathXml"/>
  <env name="JAVA_OPT_EXT" value="-Duser.home=C:\Users\DELL"/>
  <stopexecutable>cmd.exe</stopexecutable>
  <stoparguments>/c "$rocketHome\bin\mqshutdown.cmd" broker</stoparguments>
  <stopparentprocessfirst>true</stopparentprocessfirst>
  <depend>RocketMQNamesrv</depend>
  <startmode>Automatic</startmode>
  <logpath>$logRoot\RocketMQBroker</logpath>
  <log mode="roll-by-size"><sizeThreshold>10240</sizeThreshold><keepFiles>5</keepFiles></log>
  <onfailure action="restart" delay="10 sec"/>
  <resetfailure>1 hour</resetfailure>
</service>
"@

    # Nginx 前台运行 master 进程；停止时用 -s quit 让 worker 处理完当前请求再退出。
    $nginxXml = @"
<service>
  <id>NginxServer</id>
  <name>Nginx (dev)</name>
  <description>Nginx 1.27.5 edge gateway on 127.0.0.1:8088.</description>
  <executable>$nginxHome\nginx.exe</executable>
  <workingdirectory>$nginxHome</workingdirectory>
  <stopexecutable>$nginxHome\nginx.exe</stopexecutable>
  <stoparguments>-s quit</stoparguments>
  <stopparentprocessfirst>true</stopparentprocessfirst>
  <startmode>Automatic</startmode>
  <logpath>$logRoot\NginxServer</logpath>
  <log mode="roll-by-size"><sizeThreshold>10240</sizeThreshold><keepFiles>5</keepFiles></log>
  <onfailure action="restart" delay="10 sec"/>
  <resetfailure>1 hour</resetfailure>
</service>
"@

    $winSwServices = @(
        @{ Id = 'NacosServer'; Xml = $nacosXml },
        @{ Id = 'SeataServer'; Xml = $seataXml },
        @{ Id = 'RocketMQNamesrv'; Xml = $namesrvXml },
        @{ Id = 'RocketMQBroker'; Xml = $brokerXml },
        @{ Id = 'NginxServer'; Xml = $nginxXml }
    )
    foreach ($item in $winSwServices) {
        if ($Only.Count -eq 0 -or $Only -contains $item.Id) {
            Install-WinSwService -Id $item.Id -Content $item.Xml
        }
    }

    # Elasticsearch 使用发行包自带的服务管理器，数据与日志目录由 elasticsearch.yml 固定。
    if ($Only.Count -eq 0 -or $Only -contains 'elasticsearch-service-x64') {
        if (-not (Get-Service -Name 'elasticsearch-service-x64' -ErrorAction SilentlyContinue)) {
            Push-Location (Join-Path $esHome 'bin')
            try { & .\elasticsearch-service.bat install 2>&1 | Out-Null } finally { Pop-Location }
            Start-Sleep -Seconds 2
        }
        if (-not (Get-Service -Name 'elasticsearch-service-x64' -ErrorAction SilentlyContinue)) {
            throw 'Elasticsearch 服务安装失败'
        }
        Set-Service -Name 'elasticsearch-service-x64' -StartupType Automatic
        Write-Host '[install] elasticsearch-service-x64'
    }

    # MongoDB 使用 mongod --install，配置中的 dbPath 与日志路径保持不变。
    if ($Only.Count -eq 0 -or $Only -contains 'MongoDB') {
        if (-not (Get-Service -Name 'MongoDB' -ErrorAction SilentlyContinue)) {
            & (Join-Path $mongoHome 'bin\mongod.exe') --config (Join-Path $root 'mongodb\mongod.cfg') --install --serviceName MongoDB --serviceDisplayName MongoDB 2>&1 | Out-Null
            Start-Sleep -Seconds 2
        }
        if (-not (Get-Service -Name 'MongoDB' -ErrorAction SilentlyContinue)) {
            throw 'MongoDB 服务安装失败'
        }
        Set-Service -Name 'MongoDB' -StartupType Automatic
        Write-Host '[install] MongoDB'
    }

    # 按依赖顺序启动并等待端口，避免 Seata/Broker 在依赖尚未可用时启动失败。
    $startOrder = @(
        @{ Name = 'NacosServer'; Port = 9097; Timeout = 180 },
        @{ Name = 'SeataServer'; Port = 9109; Timeout = 120 },
        @{ Name = 'elasticsearch-service-x64'; Port = 9200; Timeout = 150 },
        @{ Name = 'MongoDB'; Port = 27017; Timeout = 90 },
        @{ Name = 'RocketMQNamesrv'; Port = 9876; Timeout = 90 },
        @{ Name = 'RocketMQBroker'; Port = 10911; Timeout = 120 },
        @{ Name = 'NginxServer'; Port = 8088; Timeout = 60 }
    )

    foreach ($item in $startOrder) {
        if ($Only.Count -gt 0 -and $Only -notcontains $item.Name) {
            continue
        }
        $service = Get-Service -Name $item.Name -ErrorAction SilentlyContinue
        if (-not $service) {
            Write-Host "[skip] $($item.Name) 未安装"
            continue
        }
        if ($service.Status -ne 'Running') {
            try {
                Start-Service -Name $item.Name
                Write-Host "[start] $($item.Name)"
            } catch {
                Write-Host "[error] $($item.Name) 启动失败: $($_.Exception.Message)"
                continue
            }
        }
        if (Wait-LocalPort -Port $item.Port -TimeoutSeconds $item.Timeout) {
            Write-Host "[ready] $($item.Name) port $($item.Port)"
        } else {
            Write-Host "[warn] $($item.Name) 在 $($item.Timeout) 秒内未监听 $($item.Port)，请查看日志"
        }
    }

    Write-Host ''
    Get-Service -Name 'MySQL80', 'NacosServer', 'SeataServer', 'elasticsearch-service-x64', 'MongoDB',
        'RocketMQNamesrv', 'RocketMQBroker', 'NginxServer' -ErrorAction SilentlyContinue |
        Select-Object Name, Status, StartType | Format-Table -AutoSize | Out-String | Write-Host
} finally {
    Stop-Transcript | Out-Null
}
