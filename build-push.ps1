param(
    [string]$Repo = 'jitongyu0607/recharge',
    [string]$Tag = (Get-Date -Format 'yyyyMMddHHmmss')
)

$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    docker build -t "${Repo}:$Tag" .
    if ($LASTEXITCODE -ne 0) { throw 'Image build failed. Nothing was pushed.' }

    docker push "${Repo}:$Tag"
    if ($LASTEXITCODE -ne 0) { throw 'Version push failed. Latest was not changed.' }

    docker tag "${Repo}:$Tag" "${Repo}:latest"
    if ($LASTEXITCODE -ne 0) { throw 'Latest tagging failed.' }

    docker push "${Repo}:latest"
    if ($LASTEXITCODE -ne 0) { throw "Latest push failed. Version ${Repo}:$Tag was pushed successfully; rerun docker push ${Repo}:latest to retry." }

    Write-Host "Pushed ${Repo}:$Tag and ${Repo}:latest"
}
finally {
    Pop-Location
}
