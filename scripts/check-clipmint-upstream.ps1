# Upstream watch for bennettc1213/clipmint-app (GitHub REST only, no browser).
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File scripts/check-clipmint-upstream.ps1 [-UpdateBaseline]
param(
    [switch]$UpdateBaseline
)
$ErrorActionPreference = 'Stop'
$repo = 'bennettc1213/clipmint-app'
$baselineSha = '5960cf903717b32a4771d1bc0f795efb155c4994'
$headers = @{ 'User-Agent' = 'ovc-upstream-watch'; 'Accept' = 'application/vnd.github+json' }

$repoInfo = Invoke-RestMethod -Uri "https://api.github.com/repos/$repo" -Headers $headers -TimeoutSec 30
$latestCommit = Invoke-RestMethod -Uri "https://api.github.com/repos/$repo/commits/main" -Headers $headers -TimeoutSec 30
$commits = Invoke-RestMethod -Uri "https://api.github.com/repos/$repo/commits?sha=main&per_page=30" -Headers $headers -TimeoutSec 30
$releases = Invoke-RestMethod -Uri "https://api.github.com/repos/$repo/releases?per_page=5" -Headers $headers -TimeoutSec 30
$issues = Invoke-RestMethod -Uri "https://api.github.com/repos/$repo/issues?state=open&per_page=50" -Headers $headers -TimeoutSec 30

$sha = $latestCommit.sha
$latestRelease = if ($releases.Count -gt 0) { "$($releases[0].tag_name) ($($releases[0].published_at))" } else { 'none' }
$openIssues = @($issues | Where-Object { -not $_.pull_request })
$openPrs = @($issues | Where-Object { $_.pull_request })

Write-Output "Repo: $repo (license: $($repoInfo.license.spdx_id), default branch: $($repoInfo.default_branch))"
Write-Output "Latest commit: $sha ($($latestCommit.commit.committer.date)) - $($latestCommit.commit.message.Split("`n")[0])"
Write-Output "Baseline:      $baselineSha"
Write-Output "Commits since baseline (by SHA in last 30):"
$found = $false
foreach ($c in $commits) {
    if ($c.sha -eq $baselineSha) { $found = $true; break }
    Write-Output "  - $($c.sha.Substring(0,7)) $($c.commit.committer.date) $($c.commit.message.Split("`n")[0])"
}
if (-not $found) { Write-Output "  (baseline not in last 30 commits - many upstream changes)" }
Write-Output "Latest release: $latestRelease"
Write-Output "Open issues: $($openIssues.Count)"
foreach ($i in $openIssues) { Write-Output "  #$($i.number) $($i.title)" }
Write-Output "Open PRs: $($openPrs.Count)"
foreach ($p in $openPrs) { Write-Output "  #$($p.number) $($p.title)" }
Write-Output "Stars: $($repoInfo.stargazers_count)  Forks: $($repoInfo.forks_count)"

if ($UpdateBaseline) {
    $out = @(
        "Clipmint upstream baseline - checked $(Get-Date -Format 'yyyy-MM-ddTHH:mm:ssZ')"
        "repo: $repo"
        "sha: $sha"
        "latest_commit_date: $($latestCommit.commit.committer.date)"
        "latest_release: $latestRelease"
        "open_issues: $(($openIssues | ForEach-Object { '#' + $_.number }) -join ', ')"
        "open_prs: $(($openPrs | ForEach-Object { '#' + $_.number }) -join ', ')"
        "note: parity baseline of this repository is $baselineSha (v1.9.2)"
    )
    Set-Content -Path 'docs/clipmint-upstream.txt' -Value $out -Encoding UTF8
    Write-Output "Updated docs/clipmint-upstream.txt"
}
