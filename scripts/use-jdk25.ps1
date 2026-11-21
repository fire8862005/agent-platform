if ($env:JDK25_HOME) {
    $jdk25Home = $env:JDK25_HOME
}
else {
    $jdkRoot = Join-Path $env:USERPROFILE '.jdks'
    $jdk25Home = Get-ChildItem $jdkRoot -Directory |
        Where-Object { $_.Name -match '^(temurin|corretto)-25(\.|$)' } |
        Sort-Object Name -Descending |
        Select-Object -First 1 -ExpandProperty FullName
}

if (-not $jdk25Home) {
    throw 'JDK 25 not found. Install it under ~/.jdks or set JDK25_HOME.'
}

$java = Join-Path $jdk25Home 'bin\java.exe'

if (-not (Test-Path -LiteralPath $java -PathType Leaf)) {
    throw "JDK 25 not found at $jdk25Home"
}

$version = (& $java -version 2>&1 | Out-String)
if ($version -notmatch 'version "25\.') {
    throw "Expected JDK 25 at $jdk25Home"
}

$javaBin = Join-Path $jdk25Home 'bin'
$pathEntries = $env:Path -split ';' | Where-Object { $_ -and $_.TrimEnd('\') -ine $javaBin.TrimEnd('\') }
$env:JAVA_HOME = $jdk25Home
$env:Path = (@($javaBin) + $pathEntries) -join ';'

Write-Output "JAVA_HOME=$env:JAVA_HOME"
& mvn -version
