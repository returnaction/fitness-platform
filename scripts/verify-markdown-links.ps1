[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$issues = [System.Collections.Generic.List[string]]::new()
$sections = @{}
$lineCounts = @{}
$links = [System.Collections.Generic.List[object]]::new()

# Git includes hidden sources such as .takt/facets and omits ignored logs and build output.
$names = git -C $root -c core.quotepath=false ls-files --cached --others --exclude-standard -- '*.md'
if ($LASTEXITCODE -ne 0) { throw 'Cannot list Markdown files in the repository.' }

function Get-HeadingSlug([string]$text) {
    # GitHub keeps Unicode letters, hyphens and repeated spaces (one hyphen per space).
    $text = $text -replace '\s+#+\s*$', '' -replace '\[([^\]]+)\]\([^)]+\)', '$1'
    $text = [Net.WebUtility]::HtmlDecode(($text -replace '<[^>]+>', ''))
    return ($text.Trim().ToLowerInvariant() -creplace '[^\p{L}\p{M}\p{N}\p{Pc} -]', '').Replace(' ', '-')
}

foreach ($name in $names) {
    $file = [IO.Path]::GetFullPath((Join-Path $root $name))
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { continue }
    $ids = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $headings = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $sections[$file] = $ids
    $taktGuide = $name -like '.takt/facets/*' -or $name -eq 'docs/takt.md'
    $fence = $null
    $number = 0
    foreach ($line in [IO.File]::ReadLines($file)) {
        $number++
        if ($fence) {
            if ($line -match $fence) { $fence = $null }
            continue
        }
        if ($line -match '^\s*(?<mark>`{3,}|~{3,})') {
            $mark = $Matches.mark
            $fence = '^\s*' + $mark[0] + '{' + $mark.Length + ',}\s*$'
            continue
        }
        if ($line -match '^ {0,3}#{1,6}\s+(.+)$') {
            $slug = Get-HeadingSlug $Matches[1]
            $id = $slug
            $suffix = 0
            while (-not $headings.Add($id)) {
                $suffix++
                $id = "$slug-$suffix"
            }
            [void]$ids.Add($id)
        }
        $visible = $line -replace '(`+)(.+?)\1', ''
        foreach ($anchor in [regex]::Matches($visible, '(?i)<a\s+[^>]*?\b(?:id|name)\s*=\s*["'']([^"'']+)["'']')) {
            [void]$ids.Add($anchor.Groups[1].Value)
        }
        $pattern = '(?<!\\)\[[^\]]*\]\((?<target><[^>]+>|(?:[^()\s]|\([^()]*\))+)(?:\s+["''][^)]*["''])?\)' +
                   '|^ {0,3}\[[^\]]+\]:\s*(?<target><[^>]+>|\S+)'
        foreach ($match in [regex]::Matches($visible, $pattern)) {
            $url = $match.Groups['target'].Value.Trim('<', '>')
            if ($url -match '^https?://(?:localhost|127\.0\.0\.1):63342/') {
                $issues.Add("$($name):$number -> $url (local IntelliJ preview)")
                continue
            }
            # IntelliJ Preview cannot reliably follow file.md#section across files.
            # Check GitHub shortcuts against the corresponding section in this checkout.
            if ($taktGuide -and $url -match '^https://github\.com/returnaction/fitness-platform/blob/[^/]+/(?<doc>[^#]+\.md#.+)$') {
                $url = '/' + $Matches.doc
            } elseif ($url -match '^(?:https?://|mailto:|tel:|//)') {
                continue
            } elseif ($taktGuide -and $url -match '^[^#]+\.md(?:\?[^#]*)?#.+$') {
                $issues.Add("$($name):$number -> $url (IntelliJ preview: link to the file locally and the section on GitHub)")
            }
            $links.Add([pscustomobject]@{ File = $file; At = "$($name):$number"; Url = $url })
        }
    }
}

foreach ($link in $links) {
    $path, $fragment = $link.Url -split '#', 2
    $path = [Uri]::UnescapeDataString(($path -split '\?', 2)[0])
    $fragment = [Uri]::UnescapeDataString([string]$fragment)
    $target = if (!$path) { $link.File }
              elseif ($path.StartsWith('/')) { Join-Path $root $path.Substring(1) }
              else { Join-Path (Split-Path -Parent $link.File) $path }
    $target = [IO.Path]::GetFullPath($target)
    $where = "$($link.At) -> $($link.Url)"
    $relative = [IO.Path]::GetRelativePath($root, $target)
    if ($relative -match '^\.\.([\\/]|$)' -or [IO.Path]::IsPathRooted($relative) -or $path -match '^/?[a-z]:[\\/]') {
        $issues.Add("$where (outside repository)")
    } elseif (-not (Test-Path -LiteralPath $target)) {
        $issues.Add("$where (missing path)")
    } elseif ($fragment -cmatch '^L(\d+)(?:-L?(\d+))?$' -and [IO.File]::Exists($target)) {
        $start = [int]$Matches[1]
        $end = if ($Matches[2]) { [int]$Matches[2] } else { $start }
        if (!$lineCounts.ContainsKey($target)) {
            $lineCounts[$target] = [Linq.Enumerable]::Count([IO.File]::ReadLines($target))
        }
        if ($start -lt 1 -or $start -gt $end -or $end -gt $lineCounts[$target]) {
            $issues.Add("$where (invalid line number)")
        }
    } elseif ($fragment -and $target.EndsWith('.md', [StringComparison]::OrdinalIgnoreCase)) {
        if (!$sections.ContainsKey($target) -or !$sections[$target].Contains($fragment)) {
            $issues.Add("$where (missing heading or anchor)")
        }
    }
}

if ($issues.Count) {
    foreach ($issue in $issues) { Write-Host $issue }
    throw "Broken local Markdown links: $($issues.Count)"
}
Write-Host "Validated $($links.Count) local links in $($sections.Count) Markdown files."
