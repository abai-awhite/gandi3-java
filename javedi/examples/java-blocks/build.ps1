param(
    [string]$RuntimeJar = (Join-Path $PSScriptRoot '../../lwjgl3/build/libs/javedi-1.0.0.jar')
)
$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $RuntimeJar -PathType Leaf)) {
    throw '请将包含 BlockExtension API 的 runtime.jar 路径作为第一个参数传入。'
}

$javacCommand = 'javac'
$jarCommand = 'jar'
if ($env:JAVA_HOME) {
    $javacCommand = Join-Path $env:JAVA_HOME 'bin/javac.exe'
    $jarCommand = Join-Path $env:JAVA_HOME 'bin/jar.exe'
}

$buildDir = Join-Path $PSScriptRoot 'build'
$classesDir = Join-Path $buildDir 'classes'
$extensionsDir = Join-Path $buildDir 'extensions'
$null = New-Item -ItemType Directory -Force -Path $classesDir, $extensionsDir

& $javacCommand --release 25 -encoding UTF-8 -cp $RuntimeJar -d $classesDir `
    (Join-Path $PSScriptRoot 'src/main/java/example/ExampleExtension.java')
if ($LASTEXITCODE -ne 0) {
    throw 'Java 积木示例编译失败。'
}

$outputJar = Join-Path $extensionsDir 'example-blocks.jar'
& $jarCommand --create --file $outputJar -C $classesDir example `
    -C (Join-Path $PSScriptRoot 'src/main/resources') META-INF/services
if ($LASTEXITCODE -ne 0) {
    throw 'Java 积木示例打包失败。'
}
Write-Output "已构建 $outputJar"
