# Run against a small isolated Git checkout. Never edit project documents for a negative test.
$ErrorActionPreference = 'Stop'
$root = Join-Path ([IO.Path]::GetTempPath()) ("markdown-links-" + [guid]::NewGuid())
try {
    git init --quiet $root
    if ($LASTEXITCODE) { throw 'Cannot prepare link checker fixture' }
    $null = New-Item -ItemType Directory -Path "$root/scripts", "$root/.takt/facets/knowledge", "$root/docs"
    $check = Join-Path $root 'scripts/verify-markdown-links.ps1'
    Copy-Item "$PSScriptRoot/verify-markdown-links.ps1" $check
    $guide = Join-Path $root '.takt/facets/knowledge/java-spring.md'
    @'
<a id="service-structure" name="service-structure"></a>

## 2. Структура сервиса: по функции, с привычными слоями
## Проверка
## Проверка

```markdown
## Example
[example](missing.md)
```
'@ | Set-Content "$root/docs/standards.md"
    @'
# Java
[стандарты](../../../docs/standards.md)
[структура](https://github.com/returnaction/fitness-platform/blob/branch/docs/standards.md#service-structure)
[якорь](#java)
`[пример](missing.md)`
'@ | Set-Content $guide
    @'
[метка](standards.md#service-structure)
[заголовок](standards.md#2-структура-сервиса-по-функции-с-привычными-слоями)
[повтор](standards.md#проверка-1)
[строка](standards.md#L3)
'@ | Set-Content "$root/docs/examples.md"
    $encoded = [Uri]::EscapeDataString('проверка')
    Add-Content "$root/docs/examples.md" "[кириллица](standards.md#$encoded)"
    & $check

    $invalid = @(
        '[старый переход](../../../docs/standards.md#service-structure)',
        '[GitHub](https://github.com/returnaction/fitness-platform/blob/branch/docs/standards.md#bad-shortcut)',
        '[путь](../../../docs/missing.md)',
        '[раздел](../../../docs/standards.md#wrong-section)',
        '[локальный](#wrong-local)',
        '[пример](../../../docs/standards.md#example)',
        '[строка](../../../docs/standards.md#L500)',
        '[IDE](http://localhost:63342/docs/standards.md)',
        '[reference]: ../../../docs/standards.md#missing-reference'
    )
    Add-Content $guide $invalid
    $messages = & pwsh -NoProfile -File $check 2>&1 | Out-String
    if (!$LASTEXITCODE) { throw 'Invalid links were accepted' }
    $diagnostics = @(
        'standards.md#service-structure (IntelliJ preview'
        '#bad-shortcut (missing heading or anchor)'
        'missing.md (missing path)'
        'wrong-section (missing heading'
        'wrong-local (missing heading'
        '#example (missing heading'
        '#L500 (invalid line number)'
        '63342'
        'missing-reference (missing heading'
    )
    foreach ($expected in $diagnostics) {
        if (!$messages.Contains($expected)) { throw "Missing diagnostic for $expected. $messages" }
    }
    Write-Host 'Markdown link checker regression cases passed.'
} finally {
    if (Test-Path $root) { Remove-Item -LiteralPath $root -Force -Recurse }
}

# GitHub Actions otherwise inherits the expected failure of the negative fixture.
exit 0
