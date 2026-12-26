param(
    [string]$RuntimeJar = (Join-Path $PSScriptRoot '../../lwjgl3/build/libs/javedi-1.0.0.jar')
)
$ErrorActionPreference = 'Stop'

if ($args.Count -gt 0 -or -not (Test-Path -LiteralPath $RuntimeJar -PathType Leaf)) {
    throw '请将包含 Mixin 和运行时 API 的 runtime.jar 路径作为第一个参数传入。'
}

$javacCommand = 'javac'
$jarCommand = 'jar'
if ($env:JAVA_HOME) {
    $javacCommand = Join-Path $env:JAVA_HOME 'bin/javac.exe'
    $jarCommand = Join-Path $env:JAVA_HOME 'bin/jar.exe'
}

$buildDir = Join-Path $PSScriptRoot 'build'
$classesDir = Join-Path $buildDir 'classes'
$modsDir = Join-Path $buildDir 'mods'
$null = New-Item -ItemType Directory -Force -Path $classesDir, $modsDir

& $javacCommand --release 25 -proc:none -encoding UTF-8 -cp $RuntimeJar -d $classesDir `
    (Join-Path $PSScriptRoot 'src/main/java/example/gamemod/mixin/NudgeMixin.java')
if ($LASTEXITCODE -ne 0) {
    throw '外置 Mod 示例编译失败。'
}

$outputJar = Join-Path $modsDir 'example-nudge.jar'
$resourcesDir = Join-Path $PSScriptRoot 'src/main/resources'
& $jarCommand --create --file $outputJar `
    -C $classesDir example/gamemod/mixin/NudgeMixin.class `
    -C $resourcesDir javedi.mod.json `
    -C $resourcesDir example-nudge.mixins.json
if ($LASTEXITCODE -ne 0) {
    throw '外置 Mod 示例打包失败。'
}
Write-Output "已构建 $outputJar"
