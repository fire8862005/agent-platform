param(
    [Parameter(Mandatory = $true)]
    [string]$RuoyiRoot
)

$ErrorActionPreference = 'Stop'
$ruoyiJar = Join-Path (Resolve-Path -LiteralPath $RuoyiRoot).Path 'ruoyi-admin/target/ruoyi-admin.jar'
if (-not (Test-Path -LiteralPath $ruoyiJar)) {
    throw 'Build ruoyi-admin with JDK 21+ first: mvn -pl ruoyi-admin -am package -DskipTests'
}

# 仅覆盖本次 sample 实例的运行配置，不修改 RuoYi 配置或业务代码。
$runDirectory = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../target/ruoyi-live'))
[IO.Directory]::CreateDirectory($runDirectory) | Out-Null
Push-Location -LiteralPath $runDirectory
try {
    & java -jar $ruoyiJar `
        '--server.address=127.0.0.1' `
        '--server.port=18080' `
        '--spring.profiles.active=dev' `
        '--spring.datasource.dynamic.datasource.master.url=jdbc:mysql://127.0.0.1:13306/ry-vue?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai' `
        '--spring.datasource.dynamic.datasource.master.password=ruoyi_sample' `
        '--spring.data.redis.host=127.0.0.1' `
        '--spring.data.redis.port=16379' `
        '--spring.data.redis.password=ruoyi_sample' `
        '--spring.ai.mcp.server.enabled=false' `
        '--spring.ai.mcp.client.enabled=false' `
        '--snail-ai.enabled=false' `
        '--snail-ai.open-api.enabled=false' `
        '--snail-job.enabled=false' `
        '--warm-flow.timer-enabled=false' `
        '--captcha.enable=false' `
        '--api-decrypt.enabled=false'
    $ruoyiExitCode = $LASTEXITCODE
}
finally {
    Pop-Location
}
exit $ruoyiExitCode
