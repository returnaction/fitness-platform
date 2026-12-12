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
[структура](../../../docs/standards.md#service-structure)
[заголовок](../../../docs/standards.md#2-структура-сервиса-по-функции-с-привычными-слоями)
[повтор](../../../docs/standards.md#проверка-1)
[якорь](#java)
[строка](../../../docs/standards.md#L3)
`[пример](missing.md)`
'@ | Set-Content $guide
    $encoded = [Uri]::EscapeDataString('проверка')
    Add-Content $guide "[кириллица](../../../docs/standards.md#$encoded)"
    & $check

    $invalid = @(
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
    foreach ($expected in 'missing.md', 'wrong-section', 'wrong-local', '#example', '#L500', '63342', 'missing-reference') {
        if (!$messages.Contains($expected)) { throw "Missing diagnostic for $expected. $messages" }
    }
    Write-Host 'Markdown link checker regression cases passed.'
} finally {
    if (Test-Path $root) { Remove-Item -LiteralPath $root -Force -Recurse }
}

# GitHub Actions otherwise inherits the expected failure of the negative fixture.
exit 0
