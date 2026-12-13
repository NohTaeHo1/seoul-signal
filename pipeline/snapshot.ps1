<#
Seoul Signal data pipeline.
Builds data/latest.json (Korea premium for Korea-listed Solana tokens), data/watchlist.json
(long-tail Solana tokens with no Upbit/Bithumb KRW market), data/listings.json (Upbit KRW
listings on the Solana network and the price/volume around them) and data/history.json.
Caches: data/mints.json, data/tokeninfo.json (holders, authorities), data/platforms.json (home chain),
data/cex.json (global exchange listings), data/krmarkets.json (Upbit/Bithumb market lists).

Runs on PowerShell 5.1 (Windows) and PowerShell 7 (GitHub Actions ubuntu runner).
Environment:
  COINGECKO_API_KEY   optional. Analyst/Pro or Demo key. Never written to output.
  COINGECKO_API_PLAN  optional: pro | demo | auto (default auto).
Without a key it uses the keyless public CoinGecko API, and the GeckoTerminal public API
(CoinGecko's onchain DEX data) for onchain endpoints.
#>
param(
  [string]$OutDir = (Join-Path (Split-Path -Parent $PSScriptRoot) 'data'),
  [ValidateSet('light', 'deep', 'full')][string]$Mode = 'full',
  [int]$MaxCandidates = 150,
  [int]$MaxInfo = 60,
  [int]$MaxListedInfo = 200,
  [int]$MaxInfoRefresh = 80,
  [string]$ListingsSince = '2026-04-01',
  [int]$MaxPlatformFetch = 200,  # /coins/{id} calls per run for primary platforms (cached for good)
  [int]$TimeBudgetMin = 28,      # slow optional steps stop after this; the Actions job times out at 40
  [switch]$Scheduled
)
$script:Started = [DateTime]::UtcNow
function Test-TimeLeft { return (([DateTime]::UtcNow - $script:Started).TotalMinutes -lt $TimeBudgetMin) }
$ErrorActionPreference = 'Stop'
if (-not (Test-Path $OutDir)) { New-Item -ItemType Directory -Path $OutDir | Out-Null }
$script:Calls = 0

# ---------- API access ----------
$key = $env:COINGECKO_API_KEY
$plan = $env:COINGECKO_API_PLAN; if (-not $plan) { $plan = 'auto' }
$script:ApiRoot = 'https://api.coingecko.com/api/v3'
$script:Headers = @{ 'accept' = 'application/json' }
$script:OnchainBase = 'https://api.geckoterminal.com/api/v2'
$script:Delay = 9000
$script:PlanUsed = 'keyless'

function Invoke-Get([string]$Url, [hashtable]$Hdr) {
  for ($try = 1; $try -le 5; $try++) {
    try {
      $script:Calls++
      $r = Invoke-RestMethod -Uri $Url -Headers $Hdr -TimeoutSec 60
      Start-Sleep -Milliseconds $script:Delay
      if ($r -and $r.PSObject.Properties['status'] -and $r.status.PSObject.Properties['error_code']) { throw ('api error_code ' + $r.status.error_code) }
      return $r
    } catch {
      $code = 0
      if ($_.Exception.Response) { try { $code = [int]$_.Exception.Response.StatusCode } catch { $code = 0 } }
      if ($code -eq 404) { return $null }
      if ($code -eq 401 -or $code -eq 403) { throw ("auth error " + $code + " for " + ($Url -replace '\?.*$', '')) }
      Write-Host ("  retry " + $try + " (" + $code + ") " + ($Url -replace '\?.*$', ''))
      Start-Sleep -Seconds ([Math]::Min(90, 12 * $try))
    }
  }
  throw ("failed after retries: " + ($Url -replace '\?.*$', ''))
}

function Test-Plan([string]$Root, [string]$HeaderName) {
  try { $null = Invoke-RestMethod -Uri ($Root + '/ping') -Headers @{ $HeaderName = $key } -TimeoutSec 30; return $true } catch { return $false }
}

if ($key) {
  if (($plan -eq 'pro' -or $plan -eq 'auto') -and (Test-Plan 'https://pro-api.coingecko.com/api/v3' 'x-cg-pro-api-key')) {
    $script:ApiRoot = 'https://pro-api.coingecko.com/api/v3'; $script:Headers = @{ 'accept' = 'application/json'; 'x-cg-pro-api-key' = $key }
    $script:OnchainBase = $script:ApiRoot + '/onchain'; $script:Delay = 200; $script:PlanUsed = 'pro'
  } elseif (($plan -eq 'demo' -or $plan -eq 'auto') -and (Test-Plan 'https://api.coingecko.com/api/v3' 'x-cg-demo-api-key')) {
    $script:Headers = @{ 'accept' = 'application/json'; 'x-cg-demo-api-key' = $key }
    $script:OnchainBase = $script:ApiRoot + '/onchain'; $script:Delay = 2300; $script:PlanUsed = 'demo'
  } else {
    Write-Host 'API key was rejected; falling back to keyless endpoints.'
  }
}
# holders and authorities for every candidate on a paid plan (the 60 cap only protects keyless and Demo budgets)
if ($script:PlanUsed -eq 'pro' -and -not $PSBoundParameters.ContainsKey('MaxInfo')) { $MaxInfo = $MaxCandidates }
Write-Host ('plan: ' + $script:PlanUsed)

function Get-Cg([string]$Path) { return Invoke-Get ($script:ApiRoot + $Path) $script:Headers }
function Get-Onchain([string]$Path) {
  if ($script:PlanUsed -eq 'keyless') { return Invoke-Get ($script:OnchainBase + $Path) @{ 'accept' = 'application/json' } }
  return Invoke-Get ($script:OnchainBase + $Path) $script:Headers
}

# ---------- helpers ----------
function ConvertTo-Num($v) { if ($null -eq $v -or $v -eq '') { return $null }; try { return [double]::Parse([string]$v, [Globalization.CultureInfo]::InvariantCulture) } catch { return $null } }
function Get-Round($v, [int]$d) { if ($null -eq $v) { return $null }; return [Math]::Round([double]$v, $d) }
# pwsh 7 turns ISO strings into DateTime on ConvertFrom-Json; PS 5.1 keeps strings. Normalize both.
function ConvertTo-Utc($v) {
  if ($null -eq $v -or $v -eq '') { return $null }
  if ($v -is [DateTime]) { return $v.ToUniversalTime() }
  if ($v -is [DateTimeOffset]) { return $v.UtcDateTime }
  return [DateTime]::Parse([string]$v, [Globalization.CultureInfo]::InvariantCulture, ([Globalization.DateTimeStyles]::AdjustToUniversal -bor [Globalization.DateTimeStyles]::AssumeUniversal))
}
function ConvertTo-IsoText($v) { $d = ConvertTo-Utc $v; if ($null -eq $d) { return $null }; return $d.ToString('yyyy-MM-ddTHH:mm:ssZ', [Globalization.CultureInfo]::InvariantCulture) }
function Get-Median([double[]]$a) { if (-not $a -or $a.Count -eq 0) { return $null }; $s = $a | Sort-Object; $n = $s.Count; if ($n % 2) { return $s[($n - 1) / 2] } else { return ($s[$n / 2 - 1] + $s[$n / 2]) / 2 } }
function Get-Quantile([double[]]$a, [double]$q) { if (-not $a -or $a.Count -eq 0) { return $null }; $s = @($a | Sort-Object); $pos = ($s.Count - 1) * $q; $lo = [Math]::Floor($pos); $hi = [Math]::Ceiling($pos); if ($lo -eq $hi) { return $s[$lo] }; return $s[$lo] + ($s[$hi] - $s[$lo]) * ($pos - $lo) }
function Save-Json($obj, [string]$Name) {
  $json = $obj | ConvertTo-Json -Depth 8 -Compress
  [IO.File]::WriteAllText((Join-Path $OutDir $Name), $json, (New-Object Text.UTF8Encoding($false)))
}
function Read-Json([string]$Name) {
  $p = Join-Path $OutDir $Name
  if (-not (Test-Path $p)) { return $null }
  return ([IO.File]::ReadAllText($p, [Text.Encoding]::UTF8) | ConvertFrom-Json)
}

$Stable = @('usdt', 'usdc', 'usds', 'pyusd', 'usde', 'usd1', 'usdg', 'eurc', 'fdusd', 'dai', 'tusd', 'usdy', 'susd', 'usdh', 'ausd', 'usdtb', 'rlusd', 'usdx', 'eurcv', 'usdp', 'usdd')
function Test-Excluded($c) {
  $sym = ([string]$c.symbol).ToLower(); $id = ([string]$c.id).ToLower(); $nm = ([string]$c.name).ToLower()
  if ($Stable -contains $sym) { return $true }
  if ($id -match 'bridged|wrapped|staked|wormhole-bridged|-wormhole$|liquid-staking|jito-staked|msol|jitosol|bsol|binance-peg') { return $true }
  if ($nm -match 'bridged|wrapped|staked sol|liquid staking') { return $true }
  return $false
}
# Watchlist only: tokenized stocks/ETFs/funds, fiat-pegged coins, LP and yield receipts. Korean exchanges do not list
# these as tokens, so they would crowd real tokens out of the candidate list. Returns the reason, or $null.
function Get-NonTokenReason($c) {
  $sym = ([string]$c.symbol).ToLower(); $nm = ([string]$c.name).ToLower()
  if ($nm -match 'xstock|tokeni[sz]ed|\bondo\b|pre-?ipo|pre-?stocks?\b|securities|securitize|\betf\b|\bfund\b|treasury|liquidity provider|\blp token|stable ?coin|reinsurance|trade finance|\byield\b|strategy token|\bgold\b|portfolio|\bclo\b|class a|\binc\.|corporation|holdings') { return 'name' }
  if ($sym -match 'usd' -or $sym -match '^[a-z]?(eur|gbp|sgd|cad|jpy|chf)') { return 'fiat_symbol' }
  $p = ConvertTo-Num $c.current_price; $c24 = ConvertTo-Num $c.price_change_percentage_24h_in_currency; $c7 = ConvertTo-Num $c.price_change_percentage_7d_in_currency
  if ($null -ne $p -and $p -ge 0.97 -and $p -le 1.03 -and $null -ne $c7 -and [Math]::Abs($c7) -lt 2) { return 'usd_peg' }
  # barely moves: pegged, yield-bearing or inactive
  if ($null -ne $c7 -and $null -ne $c24 -and [Math]::Abs($c7) -lt 1 -and [Math]::Abs($c24) -lt 0.5) { return 'low_volatility' }
  return $null
}

$now = [DateTime]::UtcNow
$stamp = $now.ToString('yyyy-MM-ddTHH:mm:ssZ', [Globalization.CultureInfo]::InvariantCulture)

# Demo keys have a monthly call budget: scheduled runs go every 3 hours, full runs twice a day.
if ($Scheduled -and $script:PlanUsed -ne 'pro') {
  if ($Mode -eq 'full' -and ($now.Hour % 12) -ne 0) { $Mode = 'light' }
  if ($Mode -ne 'full' -and ($now.Hour % 3) -ne 0) { Write-Host ('call budget (' + $script:PlanUsed + '): skipping this hourly run'); exit 0 }
  $MaxInfoRefresh = [Math]::Min($MaxInfoRefresh, 40)
}

# ---------- 1. FX and markets ----------
Write-Host '1/6 fx + solana ecosystem markets'
$rates = Get-Cg '/exchange_rates'
$usdKrw = [double]$rates.rates.krw.value / [double]$rates.rates.usd.value
$eco = @()
foreach ($p in 1..2) {
  $page = Get-Cg ('/coins/markets?vs_currency=usd&category=solana-ecosystem&order=market_cap_desc&per_page=250&page=' + $p + '&price_change_percentage=24h,7d')
  if ($page) { $eco += $page }
}
$ecoById = @{}; foreach ($c in $eco) { $ecoById[$c.id] = $c }
Write-Host ('  usd/krw ' + [Math]::Round($usdKrw, 2) + ', eco coins ' + $eco.Count)

# ---------- 2. Korean exchange KRW tickers ----------
Write-Host '2/6 upbit + bithumb KRW tickers'
$kr = @{}      # coinId -> exchange -> ticker (fresh tickers only)
$krAny = @{}   # every coinId with any KRW ticker, stale included (never a watchlist candidate)
$upBase = @{}  # Upbit symbol (e.g. META2) -> CoinGecko coin id
$btBase = @{}  # CoinGecko coin id -> Bithumb symbol
$usdtKr = @{}
# Note: CoinGecko marks most KRW tickers as is_anomaly (the Korea premium itself looks anomalous),
# so anomaly tickers are kept; real outliers are flagged later by the price gap check.
foreach ($ex in @('upbit', 'bithumb')) {
  $nPages = 0; $nTick = 0; $nStale = 0
  for ($p = 1; $p -le 12; $p++) {
    $r = Get-Cg ('/exchanges/' + $ex + '/tickers?page=' + $p)
    if (-not $r -or -not $r.tickers -or $r.tickers.Count -eq 0) { break }
    $nPages++
    foreach ($t in $r.tickers) {
      if ($t.target -ne 'KRW') { continue }
      $nTick++
      $krAny[$t.coin_id] = $true
      if ($ex -eq 'upbit') { $upBase[[string]$t.base] = [string]$t.coin_id } else { $btBase[[string]$t.coin_id] = [string]$t.base }
      if ($t.coin_id -eq 'tether') { $usdtKr[$ex] = [double]$t.last }
      if ($t.is_stale) { $nStale++; continue }
      if (-not $kr.ContainsKey($t.coin_id)) { $kr[$t.coin_id] = @{} }
      $kr[$t.coin_id][$ex] = [pscustomobject]@{ krw = [double]$t.last; usd = (ConvertTo-Num $t.converted_last.usd); volUsd = (ConvertTo-Num $t.converted_volume.usd); spread = (ConvertTo-Num $t.bid_ask_spread_percentage); ts = $t.timestamp; anomaly = [bool]$t.is_anomaly }
    }
  }
  Write-Host ('  ' + $ex + ': pages ' + $nPages + ', KRW tickers ' + $nTick + ', stale skipped ' + $nStale)
}
$usdtPrem = @{}
foreach ($ex in @('upbit', 'bithumb')) { if ($usdtKr.ContainsKey($ex)) { $usdtPrem[$ex] = ($usdtKr[$ex] / $usdKrw - 1) * 100 } }
Write-Host ('  KRW-traded coins ' + $kr.Count + ', USDT premium upbit ' + (Get-Round $usdtPrem['upbit'] 2) + '%')

# ---------- 2b. Full KRW market lists from the exchanges ----------
# CoinGecko tracks every Upbit KRW market but only part of Bithumb's. The exchanges' own public market
# lists are used (a) to keep any KRW-listed symbol out of the watchlist and (b) to add Bithumb price and
# volume for Solana tokens CoinGecko does not track there (matched by symbol and name).
Write-Host '2b/6 exchange KRW market lists'
function ConvertTo-NameKey([string]$s) { return ($s.ToLower() -replace '[^a-z0-9]', '') }
$mkCache = Read-Json 'krmarkets.json'
$krMarkets = @{ upbit = @{}; bithumb = @{} }
foreach ($pair in @(@('upbit', 'https://api.upbit.com/v1/market/all?isDetails=false'), @('bithumb', 'https://api.bithumb.com/v1/market/all?isDetails=false'))) {
  $exn = $pair[0]
  try {
    $ml = Invoke-RestMethod -Uri $pair[1] -TimeoutSec 30
    foreach ($m0 in $ml) { if ([string]$m0.market -like 'KRW-*') { $krMarkets[$exn][([string]$m0.market).Substring(4)] = [string]$m0.english_name } }
  } catch { Write-Host ('  ' + $exn + ' market list unavailable: ' + $_.Exception.Message) }
  if ($krMarkets[$exn].Count -eq 0 -and $mkCache -and $mkCache.$exn) { foreach ($pr in $mkCache.$exn.PSObject.Properties) { $krMarkets[$exn][$pr.Name] = [string]$pr.Value } ; Write-Host ('  ' + $exn + ': using cached market list') }
}
# Bithumb deposit networks per coin (public): e.g. LINK -> ETH, BONK -> SOL
$btNet = @{}
try {
  $msr = Invoke-RestMethod -Uri 'https://api.bithumb.com/public/assetsstatus/multichain/ALL' -TimeoutSec 30
  foreach ($a0 in @($msr.data)) { $cur = [string]$a0.currency; if (-not $btNet.ContainsKey($cur)) { $btNet[$cur] = @() }; $btNet[$cur] += [string]$a0.net_type }
} catch { Write-Host ('  bithumb networks unavailable: ' + $_.Exception.Message) }
if ($btNet.Count -eq 0 -and $mkCache -and $mkCache.bithumbNetworks) { foreach ($pr in $mkCache.bithumbNetworks.PSObject.Properties) { $btNet[$pr.Name] = @($pr.Value) }; Write-Host '  bithumb networks: using cache' }
$mkOut = [ordered]@{ t = $stamp }
foreach ($exn in 'upbit', 'bithumb') { $o = [ordered]@{}; foreach ($k in ($krMarkets[$exn].Keys | Sort-Object)) { $o[$k] = $krMarkets[$exn][$k] }; $mkOut[$exn] = $o }
$o = [ordered]@{}; foreach ($k in ($btNet.Keys | Sort-Object)) { $o[$k] = @($btNet[$k] | Select-Object -Unique) }; $mkOut['bithumbNetworks'] = $o
if ($krMarkets.upbit.Count -gt 0 -or $krMarkets.bithumb.Count -gt 0) { Save-Json $mkOut 'krmarkets.json' }
$cgTracked = @{ upbit = 0; bithumb = 0 }; foreach ($cid in $kr.Keys) { foreach ($exn in 'upbit', 'bithumb') { if ($kr[$cid].ContainsKey($exn)) { $cgTracked[$exn]++ } } }

# Bithumb-only Solana tokens that CoinGecko does not track on Bithumb
$bDirect = @{}; $usedSym = @{}
foreach ($c in $eco) {
  if ($Stable -contains ([string]$c.symbol).ToLower()) { continue }
  if ($kr.ContainsKey($c.id) -and $kr[$c.id].ContainsKey('bithumb')) { continue }
  $sym = ([string]$c.symbol).ToUpper()
  if ($usedSym.ContainsKey($sym) -or -not $krMarkets.bithumb.ContainsKey($sym)) { continue }
  $bn = ConvertTo-NameKey $krMarkets.bithumb[$sym]; $cn = ConvertTo-NameKey ([string]$c.name)
  if (-not $bn -or -not $cn) { continue }
  if (-not ($bn -eq $cn -or $bn.StartsWith($cn) -or $cn.StartsWith($bn))) { continue }
  $bDirect[$sym] = [string]$c.id; $usedSym[$sym] = $true   # eco is sorted by market cap, so the larger coin wins a shared symbol
}
if ($bDirect.Count -gt 0) {
  $syms = @($bDirect.Keys)
  for ($i = 0; $i -lt $syms.Count; $i += 50) {
    $chunk = $syms[$i..([Math]::Min($i + 49, $syms.Count - 1))]
    try {
      $bt = Invoke-RestMethod -Uri ('https://api.bithumb.com/v1/ticker?markets=' + (($chunk | ForEach-Object { 'KRW-' + $_ }) -join ',')) -TimeoutSec 30
      foreach ($x in $bt) {
        $sym = ([string]$x.market).Substring(4); $cid = $bDirect[$sym]; if (-not $cid) { continue }
        $px = ConvertTo-Num $x.trade_price; $val = ConvertTo-Num $x.acc_trade_price_24h
        if (-not $px) { continue }
        if (-not $kr.ContainsKey($cid)) { $kr[$cid] = @{} }
        $btBase[$cid] = $sym
        $kr[$cid]['bithumb'] = [pscustomobject]@{ krw = $px; usd = ($px / $usdKrw); volUsd = $(if ($val) { $val / $usdKrw } else { $null }); spread = $null; ts = $x.timestamp; anomaly = $false; src = 'bithumb_api' }
        $krAny[$cid] = $true
      }
    } catch { Write-Host ('  bithumb ticker failed: ' + $_.Exception.Message) }
  }
}
$coverage = [ordered]@{ upbitKrwMarkets = $krMarkets.upbit.Count; upbitTrackedByCoinGecko = $cgTracked.upbit; bithumbKrwMarkets = $krMarkets.bithumb.Count; bithumbTrackedByCoinGecko = $cgTracked.bithumb; bithumbAddedFromExchangeApi = $bDirect.Count }
Write-Host ('  upbit KRW ' + $coverage.upbitKrwMarkets + ' (CoinGecko ' + $coverage.upbitTrackedByCoinGecko + '), bithumb KRW ' + $coverage.bithumbKrwMarkets + ' (CoinGecko ' + $coverage.bithumbTrackedByCoinGecko + '), solana tokens added from bithumb api ' + $bDirect.Count)

# ---------- 2c. Upbit KRW listing notices (network, contract, date) ----------
# Upbit's public announcement API. Runs in every mode: after the first scan it reads one or two pages.
Write-Host '2c/6 upbit KRW listing notices'
function Get-KText([int[]]$Codes) { return (-join ($Codes | ForEach-Object { [char]$_ })) }
$kAdded = Get-KText @(0xB514, 0xC9C0, 0xD138, 0x20, 0xC790, 0xC0B0, 0x20, 0xCD94, 0xAC00)   # 'digital asset added' in Korean
$listings = Read-Json 'listings.json'
$rowsL = @(); $scannedAt = $null
if ($listings -and $listings.notices) { $rowsL = @($listings.notices | ForEach-Object { $_.announcedAt = (ConvertTo-IsoText $_.announcedAt); $_ }); $scannedAt = ConvertTo-Utc $listings.scannedAt }
$known = @{}; foreach ($n in $rowsL) { $known[[string]$n.noticeId + '|' + $n.symbol] = $true }
$sinceDt = [DateTime]::Parse($ListingsSince, [Globalization.CultureInfo]::InvariantCulture)
$floor = $sinceDt; if ($scannedAt) { $floor = $scannedAt.AddDays(-3) }
try {
  for ($p = 1; $p -le 50; $p++) {
    $r = Invoke-RestMethod -Uri ('https://api-manager.upbit.com/api/v1/announcements?os=web&page=' + $p + '&per_page=20&category=trade') -TimeoutSec 30
    $page = @($r.data.notices); if ($page.Count -eq 0) { break }
    foreach ($x in $page) {
      $ti = [string]$x.title
      $isNew = $ti -match '\(KRW[,) ]'
      $isAdd = ($ti -match 'KRW ') -and $ti.Contains($kAdded)
      if (-not ($isNew -or $isAdd)) { continue }
      $syms = @([regex]::Matches($ti, '\(([A-Z0-9]{1,12})\)') | ForEach-Object { $_.Groups[1].Value } | Where-Object { $_ -ne 'KRW' } | Select-Object -Unique)
      if (@($syms | Where-Object { -not $known.ContainsKey([string]$x.id + '|' + $_) }).Count -eq 0) { continue }
      if ((ConvertTo-Utc $x.first_listed_at) -lt $sinceDt) { continue }
      $b = Invoke-RestMethod -Uri ('https://api-manager.upbit.com/api/v1/announcements/' + $x.id) -TimeoutSec 30
      Start-Sleep -Milliseconds 400
      $plain = ([string]$b.data.body -replace '<[^>]+>', ' ' -replace '&nbsp;', ' ' -replace '\s+', ' ')
      foreach ($s in $syms) {
        if ($known.ContainsKey([string]$x.id + '|' + $s)) { continue }
        $m = [regex]::Match($plain, '\(' + [regex]::Escape($s) + '-([A-Za-z0-9 ]+?)\)')
        $net = ''; if ($m.Success) { $net = $m.Groups[1].Value.Trim() }
        $addr = ''; $m2 = [regex]::Match($plain, 'solscan\.io/token/([1-9A-HJ-NP-Za-km-z]{32,44})'); if ($m2.Success -and $syms.Count -eq 1) { $addr = $m2.Groups[1].Value }
        $rowsL += [pscustomobject][ordered]@{ noticeId = [int]$x.id; announcedAt = (ConvertTo-IsoText $x.first_listed_at); symbol = $s; network = $net; contract = $addr; kind = $(if ($isNew) { 'new_listing' } else { 'krw_added' }); url = [string]$b.data.share_url }
        $known[[string]$x.id + '|' + $s] = $true
      }
    }
    $oldest = ConvertTo-Utc $page[-1].listed_at
    if ($oldest -lt $floor) { break }
    Start-Sleep -Milliseconds 400
  }
  $scannedAt = $now
} catch { Write-Host ('  upbit notices unavailable, keeping the cached list: ' + $_.Exception.Message) }
$rowsL = @($rowsL | Sort-Object { [string]$_.announcedAt } -Descending)
$netCount = [ordered]@{}
foreach ($g in @($rowsL | Where-Object { $_.network } | Group-Object network | Sort-Object Count -Descending)) { $netCount[$g.Name] = $g.Count }
# network named in Upbit notices, by CoinGecko coin id (the latest notice wins)
$upNoticeNet = @{}
foreach ($n in @($rowsL | Sort-Object { [string]$_.announcedAt })) { if ($n.network -and $upBase.ContainsKey([string]$n.symbol)) { $upNoticeNet[$upBase[[string]$n.symbol]] = [string]$n.network } }
Write-Host ('  KRW listing notices ' + @($rowsL).Count + ' since ' + $ListingsSince)

# ---------- 3. Solana mint addresses ----------
Write-Host '3/6 solana mint addresses'
$mints = Read-Json 'mints.json'
$mintMap = @{}
if ($mints) { foreach ($pr in $mints.PSObject.Properties) { $mintMap[$pr.Name] = $pr.Value } }
# primary-platform cache (CoinGecko asset_platform_id): tells a Solana-native token from a multichain one
$platCache = @{}; $pc0 = Read-Json 'platforms.json'
if ($pc0) { foreach ($pr in $pc0.PSObject.Properties) { $platCache[$pr.Name] = $pr.Value } }
if ($Mode -ne 'light' -or $mintMap.Count -eq 0) {
  $list = Get-Cg '/coins/list?include_platform=true'
  $mintMap = @{}
  foreach ($c in $list) {
    if (-not ($ecoById.ContainsKey($c.id) -and $c.platforms)) { continue }
    if ($c.platforms.solana) { $mintMap[$c.id] = [string]$c.platforms.solana }
    # a token whose only platform is Solana is Solana-native without another API call
    $pl = @($c.platforms.PSObject.Properties | Where-Object { $_.Value } | ForEach-Object { $_.Name })
    if ($pl.Count -eq 1 -and $pl[0] -eq 'solana' -and -not $platCache.ContainsKey($c.id)) { $platCache[$c.id] = [pscustomobject][ordered]@{ p = 'solana'; src = 'single_platform'; t = $stamp } }
  }
  $mo = [ordered]@{}; foreach ($k in ($mintMap.Keys | Sort-Object)) { $mo[$k] = $mintMap[$k] }
  Save-Json $mo 'mints.json'
}
# SOL itself trades onchain as wrapped SOL
$mintMap['solana'] = 'So11111111111111111111111111111111111111112'
Write-Host ('  mints ' + $mintMap.Count)

$script:PlatFetched = 0
function Get-PrimaryPlatform([string]$Cid) {
  if ($Cid -eq 'solana') { return 'solana' }
  if ($platCache.ContainsKey($Cid)) { return [string]$platCache[$Cid].p }
  if ($script:PlatFetched -ge $MaxPlatformFetch -or -not (Test-TimeLeft)) { return $null }
  $script:PlatFetched++
  try { $cj = Get-Cg ('/coins/' + $Cid + '?localization=false&tickers=false&market_data=false&community_data=false&developer_data=false&sparkline=false') } catch { return $null }
  if (-not $cj) { return $null }
  $pp = [string]$cj.asset_platform_id
  $platCache[$Cid] = [pscustomobject][ordered]@{ p = $pp; src = 'coins_id'; t = $stamp }
  return $pp
}
# Which network do Korean exchanges move this token on? Evidence order: Bithumb's network list,
# the network named in an Upbit listing notice, then CoinGecko's primary platform.
function Get-KrNetwork([string]$Cid) {
  if ($Cid -eq 'solana') { return @('solana', 'native') }
  $bs = $null; if ($btBase.ContainsKey($Cid)) { $bs = $btBase[$Cid] }
  if ($bs -and $btNet.ContainsKey($bs) -and ($btNet[$bs] -contains 'SOL')) { return @('solana', 'bithumb_network') }
  if ($upNoticeNet.ContainsKey($Cid)) { if ($upNoticeNet[$Cid] -eq 'Solana') { return @('solana', 'upbit_notice') } else { return @([string]$upNoticeNet[$Cid], 'upbit_notice') } }
  if ($bs -and $btNet.ContainsKey($bs)) { return @((@($btNet[$bs]) -join '/'), 'bithumb_network') }
  $pp = Get-PrimaryPlatform $Cid
  if ($pp -eq 'solana') { return @('solana', 'coingecko_platform') }
  if ($pp) { return @($pp, 'coingecko_platform') }
  return @('unknown', 'none')
}

function Get-OnchainPrices([string[]]$Addrs) {
  $out = @{}
  for ($i = 0; $i -lt $Addrs.Count; $i += 30) {
    $chunk = $Addrs[$i..([Math]::Min($i + 29, $Addrs.Count - 1))]
    $r = Get-Onchain ('/simple/networks/solana/token_price/' + ($chunk -join ',') + '?include_market_cap=true&include_24hr_vol=true&include_total_reserve_in_usd=true')
    if (-not $r) { continue }
    $a = $r.data.attributes
    foreach ($ad in $chunk) {
      $pp = $a.token_prices.$ad
      if ($null -eq $pp) { continue }
      $out[$ad] = [pscustomobject]@{ price = (ConvertTo-Num $pp); liq = (ConvertTo-Num $a.total_reserve_in_usd.$ad); vol = (ConvertTo-Num $a.h24_volume_usd.$ad) }
    }
  }
  return $out
}

# ---------- 4. Korea-listed Solana tokens ----------
Write-Host '4/6 korea-listed solana tokens'
$listedIds = @($kr.Keys | Where-Object { $ecoById.ContainsKey($_) -and -not (Test-Excluded $ecoById[$_]) })
$listedAddrs = @($listedIds | Where-Object { $mintMap.ContainsKey($_) } | ForEach-Object { $mintMap[$_] })
$dex = Get-OnchainPrices $listedAddrs
$listed = @()
foreach ($id in $listedIds) {
  $c = $ecoById[$id]; $g = ConvertTo-Num $c.current_price; $gv = ConvertTo-Num $c.total_volume
  $exObj = [ordered]@{}; $krVol = 0.0; $offCgVol = 0.0; $bestPrem = $null
  foreach ($ex in @('upbit', 'bithumb')) {
    if (-not $kr[$id].ContainsKey($ex)) { continue }
    $t = $kr[$id][$ex]
    $prem = $null; $excess = $null
    if ($g -gt 0 -and $t.usd -gt 0) { $prem = ($t.usd / $g - 1) * 100; if ($usdtPrem.ContainsKey($ex)) { $excess = ((1 + $prem / 100) / (1 + $usdtPrem[$ex] / 100) - 1) * 100 } }
    if ($t.volUsd) { $krVol += $t.volUsd }
    $src = 'coingecko'; if ($t.PSObject.Properties['src'] -and $t.src) { $src = $t.src }
    # a market CoinGecko does not track (read from Bithumb's own API) is not inside CoinGecko's global volume either
    if ($src -ne 'coingecko' -and $t.volUsd) { $offCgVol += $t.volUsd }
    $exObj[$ex] = [ordered]@{ krw = $t.krw; usd = (Get-Round $t.usd 8); volUsd = (Get-Round $t.volUsd 0); premPct = (Get-Round $prem 2); excessPct = (Get-Round $excess 2); src = $src }
    if ($ex -eq 'upbit' -or $null -eq $bestPrem) { $bestPrem = $excess }
  }
  $share = $null; if ($gv -gt 0) { $share = $krVol / ($gv + $offCgVol) * 100 }
  $kn = Get-KrNetwork $id
  $flags = @()
  if ($krVol -lt 20000) { $flags += 'thin_kr_volume' }
  if ($null -ne $share -and $share -gt 100) { $flags += 'volume_mismatch' }
  if ($null -ne $bestPrem -and [Math]::Abs($bestPrem) -gt 25) { $flags += 'price_outlier' }
  if ($kn[0] -ne 'solana') { $flags += 'not_on_solana_in_korea' }
  $d = $null; $dexObj = $null
  if ($mintMap.ContainsKey($id) -and $dex.ContainsKey($mintMap[$id])) {
    $d = $dex[$mintMap[$id]]
    $gap = $null
    if ($d.price -gt 0 -and $exObj.Contains('upbit') -and $exObj['upbit'].usd -gt 0) { $gap = ((($exObj['upbit'].usd / $d.price) / (1 + $usdtPrem['upbit'] / 100)) - 1) * 100 }
    # a gap beyond +-50% almost always means the onchain price is for a different pool or mint, not a real spread
    $rawGap = $gap
    if ($null -ne $gap -and [Math]::Abs($gap) -gt 50) { $flags += 'dex_price_mismatch'; $gap = $null }
    $dexObj = [ordered]@{ priceUsd = (Get-Round $d.price 8); liquidityUsd = (Get-Round $d.liq 0); volUsd = (Get-Round $d.vol 0); upbitExcessVsDexPct = (Get-Round $gap 2); rawGapPct = (Get-Round $rawGap 2) }
  }
  $listed += [pscustomobject][ordered]@{
    id = $id; symbol = ([string]$c.symbol).ToUpper(); name = $c.name; image = $c.image; rank = $c.market_cap_rank
    mcapUsd = (ConvertTo-Num $c.market_cap); globalUsd = $g; globalVolUsd = (Get-Round $gv 0)
    chg24 = (Get-Round (ConvertTo-Num $c.price_change_percentage_24h_in_currency) 2); chg7d = (Get-Round (ConvertTo-Num $c.price_change_percentage_7d_in_currency) 2)
    mint = $mintMap[$id]; kr = $exObj; krVolUsd = (Get-Round $krVol 0); krSharePct = (Get-Round $share 1); excessPct = (Get-Round $bestPrem 2)
    dex = $dexObj; flags = $flags; network = $kn[0]; networkSource = $kn[1]
  }
}
Write-Host ('  listed ' + $listed.Count + ', with dex price ' + @($listed | Where-Object { $_.dex }).Count)

# ---------- 5. Watchlist (deep) ----------
$watch = Read-Json 'watchlist.json'
if ($Mode -ne 'light') {
  Write-Host '5/6 long-tail watchlist'
  # conservative: a symbol that has any KRW market on either exchange never enters the watchlist,
  # even when the name differs (a false 'not in Korea' is worse than a missed candidate)
  $symExcluded = @($eco | Where-Object { -not $krAny.ContainsKey($_.id) -and ($krMarkets.upbit.ContainsKey(([string]$_.symbol).ToUpper()) -or $krMarkets.bithumb.ContainsKey(([string]$_.symbol).ToUpper())) } | ForEach-Object { $_.id })
  $symEx = @{}; foreach ($sid in $symExcluded) { $symEx[$sid] = $true }
  # candidates must be Solana-native (CoinGecko primary platform = solana); multichain tokens are dropped
  $cands = @(); $platDropped = 0; $platChecked = @{}; $nonToken = [ordered]@{}
  foreach ($c in $eco) {
    if ($cands.Count -ge $MaxCandidates) { break }
    if ($krAny.ContainsKey($c.id) -or $symEx.ContainsKey($c.id) -or (Test-Excluded $c) -or -not $mintMap.ContainsKey($c.id) -or -not ((ConvertTo-Num $c.market_cap) -gt 0)) { continue }
    # checked before the platform lookup so no API call is spent on them
    $why = Get-NonTokenReason $c
    if ($why) { if (-not $nonToken.Contains($why)) { $nonToken[$why] = 0 }; $nonToken[$why]++; continue }
    $pp = Get-PrimaryPlatform $c.id
    if ($pp -and $pp -ne 'solana') { $platDropped++; continue }
    $platChecked[$c.id] = [bool]$pp
    $cands += $c
  }
  Write-Host ('  candidates ' + $cands.Count + ', dropped as multichain ' + $platDropped + ', primary platform fetched ' + $script:PlatFetched)
  Write-Host ('  excluded by KRW symbol match: ' + $symExcluded.Count + '; not crypto-native (stocks, funds, pegged, LP): ' + (($nonToken.Keys | ForEach-Object { $_ + '=' + $nonToken[$_] }) -join ', '))
  $majors = [ordered]@{ binance = 'Binance'; okex = 'OKX'; bybit_spot = 'Bybit'; gdax = 'Coinbase' }
  $allIds = @($cands | ForEach-Object { $_.id }) + @($listed | ForEach-Object { $_.id })
  # exchange listings change slowly: each completed (exchange, coin) check is cached in cex.json, and a check
  # that a rate limit or the time budget cut short reuses the last result (up to 7 days old) instead of reading as 'not listed'
  $cexCache = @{}; $cc0 = Read-Json 'cex.json'
  if ($cc0) { foreach ($pr in $cc0.PSObject.Properties) { $m0 = @{}; foreach ($q in $pr.Value.PSObject.Properties) { $m0[$q.Name] = $q.Value }; $cexCache[$pr.Name] = $m0 } }
  $cex = @{}; $cexPartial = $false; $cexReused = 0; $cexMissing = 0
  foreach ($mx in $majors.Keys) {
    $exName = $majors[$mx]
    for ($i = 0; $i -lt $allIds.Count; $i += 40) {
      $chunk = $allIds[$i..([Math]::Min($i + 39, $allIds.Count - 1))]
      $chunkDone = $false
      for ($p = 1; $p -le 5; $p++) {
        if (-not (Test-TimeLeft)) { break }
        try { $r = Get-Cg ('/exchanges/' + $mx + '/tickers?coin_ids=' + ($chunk -join ',') + '&page=' + $p) }
        catch { Write-Host ('  ' + $mx + ' tickers incomplete: ' + $_.Exception.Message); break }
        if (-not $r -or -not $r.tickers -or $r.tickers.Count -eq 0) { $chunkDone = $true; break }
        foreach ($t in $r.tickers) { if ($t.is_stale) { continue }; if (-not $cex.ContainsKey($t.coin_id)) { $cex[$t.coin_id] = @{} }; $cex[$t.coin_id][$exName] = $true }
      }
      if ($p -gt 5) { $chunkDone = $true }
      foreach ($cid in $chunk) {
        if ($chunkDone) {
          if (-not $cexCache.ContainsKey($cid)) { $cexCache[$cid] = @{} }
          $cexCache[$cid][$exName] = [pscustomobject][ordered]@{ on = [bool]($cex.ContainsKey($cid) -and $cex[$cid].ContainsKey($exName)); t = $stamp }
          continue
        }
        $hit = $null; if ($cexCache.ContainsKey($cid) -and $cexCache[$cid].ContainsKey($exName)) { $hit = $cexCache[$cid][$exName] }
        if ($hit -and ($now - (ConvertTo-Utc $hit.t)).TotalDays -le 7) {
          $cexReused++
          if ($hit.on) { if (-not $cex.ContainsKey($cid)) { $cex[$cid] = @{} }; $cex[$cid][$exName] = $true }
        } else { $cexMissing++; $cexPartial = $true }
      }
    }
  }
  Write-Host ('  global CEX checks: reused from cache ' + $cexReused + ', missing ' + $cexMissing)
  $cxo = [ordered]@{}
  foreach ($k in ($cexCache.Keys | Sort-Object)) { $e0 = [ordered]@{}; foreach ($x in ($cexCache[$k].Keys | Sort-Object)) { $v1 = $cexCache[$k][$x]; $e0[$x] = [ordered]@{ on = [bool]$v1.on; t = (ConvertTo-IsoText $v1.t) } }; $cxo[$k] = $e0 }
  Save-Json $cxo 'cex.json'
  $candAddrs = @($cands | ForEach-Object { $mintMap[$_.id] })
  $cdex = Get-OnchainPrices $candAddrs
  # token info (holders, authorities) for listed tokens and the strongest candidates
  $pre = @($cands | Sort-Object { $l = 0; if ($cdex.ContainsKey($mintMap[$_.id])) { $l = $cdex[$mintMap[$_.id]].liq }; - [double]$l } | Select-Object -First $MaxInfo)
  $info = @{}
  # listed Solana-network tokens first: their holder counts set the holders bar, without it no candidate can earn that trait
  $infoIds = @($listed | Where-Object { $_.network -eq 'solana' } | Sort-Object { - [double]$_.krVolUsd } | ForEach-Object { $_.id } | Where-Object { $mintMap.ContainsKey($_) -and $_ -ne 'solana' } | Select-Object -First $MaxListedInfo) + @($pre | ForEach-Object { $_.id })
  # holders and authorities change slowly: cache them and refresh at most $MaxInfoRefresh per run
  $infoCache = @{}; $ic = Read-Json 'tokeninfo.json'
  if ($ic) { foreach ($pr in $ic.PSObject.Properties) { $infoCache[$pr.Name] = $pr.Value } }
  $ttlH = 24; if ($script:PlanUsed -ne 'pro') { $ttlH = 72 }
  $refreshed = 0
  foreach ($id in ($infoIds | Select-Object -Unique)) {
    $c0 = $null; if ($infoCache.ContainsKey($id)) { $c0 = $infoCache[$id] }
    $fresh = $false
    if ($c0 -and $c0.t -and $c0.mint -eq $mintMap[$id]) { $fresh = ((ConvertTo-Utc $c0.t) -gt $now.AddHours(-$ttlH)) }
    if (-not $fresh -and $refreshed -lt $MaxInfoRefresh -and (Test-TimeLeft)) {
      $r = Get-Onchain ('/networks/solana/tokens/' + $mintMap[$id] + '/info')
      $refreshed++
      if ($r) {
        $a = $r.data.attributes; $h = $a.holders
        $c0 = [pscustomobject][ordered]@{
          t = $stamp; mint = $mintMap[$id]
          holders = (ConvertTo-Num $h.count); top10 = (ConvertTo-Num $h.distribution_percentage.top_10)
          mintAuth = [string]$a.mint_authority; freezeAuth = [string]$a.freeze_authority; honeypot = [string]$a.is_honeypot; gtScore = (ConvertTo-Num $a.gt_score)
        }
        $infoCache[$id] = $c0
      }
    }
    if ($c0) { $c0.t = (ConvertTo-IsoText $c0.t); $info[$id] = $c0 }
  }
  $io = [ordered]@{}; foreach ($k in ($infoCache.Keys | Sort-Object)) { $infoCache[$k].t = (ConvertTo-IsoText $infoCache[$k].t); $io[$k] = $infoCache[$k] }
  Save-Json $io 'tokeninfo.json'
  Write-Host ('  token info: ' + $info.Count + ' used, ' + $refreshed + ' refreshed (ttl ' + $ttlH + 'h)')
  # profile of Korea-listed group
  $lf = @{ cex = @(); liq = @(); holders = @(); mcap = @(); vol = @() }
  foreach ($l in $listed) {
    if ($l.id -eq 'solana' -or $l.network -ne 'solana') { continue }   # the bar is set by tokens Korea moves on Solana
    $n = 0; if ($cex.ContainsKey($l.id)) { $n = $cex[$l.id].Count }; $lf.cex += [double]$n
    if ($l.dex -and $l.dex.liquidityUsd) { $lf.liq += [double]$l.dex.liquidityUsd }
    if ($info.ContainsKey($l.id) -and $info[$l.id].holders) { $lf.holders += [double]$info[$l.id].holders }
    if ($l.mcapUsd) { $lf.mcap += [double]$l.mcapUsd }
    if ($l.globalVolUsd) { $lf.vol += [double]$l.globalVolUsd }
  }
  $q = 0.25
  $prof = [ordered]@{
    sample = @($listed | Where-Object { $_.id -ne 'solana' -and $_.network -eq 'solana' }).Count
    cexMedian = (Get-Median $lf.cex); cexShareTwoPlus = (Get-Round ((@($lf.cex | Where-Object { $_ -ge 2 }).Count) / [Math]::Max(1, $lf.cex.Count) * 100) 0)
    liqP25 = (Get-Round (Get-Quantile $lf.liq $q) 0); liqMedian = (Get-Round (Get-Median $lf.liq) 0)
    holdersP25 = (Get-Round (Get-Quantile $lf.holders $q) 0); holdersMedian = (Get-Round (Get-Median $lf.holders) 0)
    mcapP25 = (Get-Round (Get-Quantile $lf.mcap $q) 0); mcapMedian = (Get-Round (Get-Median $lf.mcap) 0)
    volP25 = (Get-Round (Get-Quantile $lf.vol $q) 0); volMedian = (Get-Round (Get-Median $lf.vol) 0)
  }
  # Solana mainnet RPC: read every candidate's mint account directly (getMultipleAccounts, 100 per call, no key).
  # Mint and freeze authority come from the chain itself at run time; CoinGecko's cached token info is the fallback.
  function Get-SolanaMints([string[]]$Mints) {
    $out = @{}
    $rpcUrl = 'https://api.mainnet-beta.solana.com'; if ($env:SOLANA_RPC_URL) { $rpcUrl = $env:SOLANA_RPC_URL }
    $all = @($Mints | Where-Object { $_ } | Select-Object -Unique)
    for ($i = 0; $i -lt $all.Count; $i += 100) {
      $chunk = [object[]]@($all[$i..([Math]::Min($i + 99, $all.Count - 1))])
      $params = New-Object System.Collections.ArrayList
      [void]$params.Add($chunk); [void]$params.Add(@{ encoding = 'jsonParsed'; commitment = 'confirmed' })
      $body = @{ jsonrpc = '2.0'; id = 1; method = 'getMultipleAccounts'; params = $params } | ConvertTo-Json -Depth 6 -Compress
      try {
        $r = Invoke-RestMethod -Method Post -Uri $rpcUrl -Body $body -ContentType 'application/json' -TimeoutSec 30
        $vals = @($r.result.value)
        for ($k = 0; $k -lt $chunk.Count -and $k -lt $vals.Count; $k++) {
          $v = $vals[$k]
          if ($v -and $v.data -and $v.data.parsed -and $v.data.parsed.type -eq 'mint') {
            $pi = $v.data.parsed.info
            $out[[string]$chunk[$k]] = [pscustomobject]@{ program = [string]$v.data.program; mintAuth = [string]$pi.mintAuthority; freezeAuth = [string]$pi.freezeAuthority }
          }
        }
      } catch { Write-Host ('  solana rpc failed: ' + $_.Exception.Message) }
    }
    return $out
  }
  $chainMints = Get-SolanaMints @($cands | ForEach-Object { $mintMap[$_.id] })
  Write-Host ('  solana rpc: ' + $chainMints.Count + ' of ' + @($cands).Count + ' candidate mint accounts read')
  $rows = @()
  foreach ($c in $cands) {
    $ad = $mintMap[$c.id]; $d = $null; if ($cdex.ContainsKey($ad)) { $d = $cdex[$ad] }
    $chain = $null; if ($chainMints.ContainsKey([string]$ad)) { $chain = $chainMints[[string]$ad] }
    $cx = @(); if ($cex.ContainsKey($c.id)) { $cx = @($cex[$c.id].Keys | Sort-Object) }
    $inf = $null; if ($info.ContainsKey($c.id)) { $inf = $info[$c.id] }
    $mc = ConvertTo-Num $c.market_cap; $vv = ConvertTo-Num $c.total_volume
    $traits = [ordered]@{
      majorCex = ($cx.Count -ge 2)
      liquidity = ($d -and $prof.liqP25 -and $d.liq -ge $prof.liqP25)
      holders = ($inf -and $prof.holdersP25 -and $inf.holders -ge $prof.holdersP25)
      marketCap = ($mc -and $prof.mcapP25 -and $mc -ge $prof.mcapP25)
      volume = ($vv -and $prof.volP25 -and $vv -ge $prof.volP25)
    }
    $match = @($traits.Values | Where-Object { $_ }).Count
    $risk = @()
    if (-not $platChecked[$c.id]) { $risk += 'home_chain_unchecked' }
    if ($chain) {
      # straight from the mint account on Solana: an authority is either set (a public key) or null
      if ($chain.mintAuth) { $risk += 'mint_authority' }
      if ($chain.freezeAuth) { $risk += 'freeze_authority' }
    } elseif ($inf) {
      if ($inf.mintAuth -and $inf.mintAuth -ne 'no' -and $inf.mintAuth -ne '') { $risk += 'mint_authority' }
      if ($inf.freezeAuth -and $inf.freezeAuth -ne 'no' -and $inf.freezeAuth -ne '') { $risk += 'freeze_authority' }
    }
    if ($inf) {
      if ($inf.honeypot -eq 'yes') { $risk += 'honeypot' }
      if ($inf.top10 -and $inf.top10 -gt 80) { $risk += 'concentrated' }
    }
    $rows += [pscustomobject][ordered]@{
      id = $c.id; symbol = ([string]$c.symbol).ToUpper(); name = $c.name; image = $c.image; rank = $c.market_cap_rank; mint = $ad
      mcapUsd = $mc; volUsd = (Get-Round $vv 0); priceUsd = (ConvertTo-Num $c.current_price)
      chg24 = (Get-Round (ConvertTo-Num $c.price_change_percentage_24h_in_currency) 2); chg7d = (Get-Round (ConvertTo-Num $c.price_change_percentage_7d_in_currency) 2)
      majorCex = $cx; dexLiquidityUsd = $(if ($d) { Get-Round $d.liq 0 } else { $null }); dexVolUsd = $(if ($d) { Get-Round $d.vol 0 } else { $null })
      holders = $(if ($inf) { $inf.holders } else { $null }); top10Pct = $(if ($inf) { Get-Round $inf.top10 1 } else { $null })
      traits = $traits; match = $match; risks = $risk; infoChecked = [bool]$inf
      chainChecked = [bool]$chain; tokenProgram = $(if ($chain) { $chain.program } else { $null })
    }
  }
  $rows = @($rows | Sort-Object @{ Expression = { $_.match }; Descending = $true }, @{ Expression = { $(if ($_.dexLiquidityUsd) { [double]$_.dexLiquidityUsd } else { 0 }) }; Descending = $true })
  $listedCex = [ordered]@{}; foreach ($l in $listed) { $n = @(); if ($cex.ContainsKey($l.id)) { $n = @($cex[$l.id].Keys | Sort-Object) }; $listedCex[$l.id] = $n }
  $listedInfo = [ordered]@{}; foreach ($l in $listed) { if ($info.ContainsKey($l.id)) { $listedInfo[$l.id] = [ordered]@{ holders = $info[$l.id].holders; top10Pct = (Get-Round $info[$l.id].top10 1) } } }
  $watch = [ordered]@{ generatedAt = $stamp; plan = $script:PlanUsed; cexPartial = $cexPartial; excludedBySymbol = $symExcluded.Count; profile = $prof; candidates = $rows; listedMajorCex = $listedCex; listedHolders = $listedInfo }
  $watch['droppedMultichain'] = $platDropped
  $nt = 0; foreach ($k in $nonToken.Keys) { $nt += $nonToken[$k] }
  $watch['droppedNonToken'] = $nt
  Save-Json $watch 'watchlist.json'
  Write-Host ('  candidates ' + $rows.Count + ', 5/5 matches ' + @($rows | Where-Object { $_.match -eq 5 }).Count)
} else { Write-Host '5/6 watchlist skipped (light mode)' }

$po = [ordered]@{}; foreach ($k in ($platCache.Keys | Sort-Object)) { $v0 = $platCache[$k]; $v0.t = (ConvertTo-IsoText $v0.t); $po[$k] = $v0 }
Save-Json $po 'platforms.json'
$netCheck = [ordered]@{}
foreach ($g in @($listed | Group-Object { if ($_.network -eq 'solana') { 'solana:' + $_.networkSource } elseif ($_.network -eq 'unknown') { 'unknown' } else { 'other' } })) { $netCheck[$g.Name] = $g.Count }
$coverage['networkCheck'] = $netCheck
Write-Host ('  network check: ' + (($netCheck.Keys | ForEach-Object { $_ + '=' + $netCheck[$_] }) -join ', '))

# ---------- 5b. Upbit KRW listings on the Solana network (event study) ----------
# Source of truth: Upbit's own public announcement API (network and contract come from the notice body).
# Price and volume around each listing: CoinGecko /coins/{id}/market_chart (daily points, 00:00 UTC).
function Get-PointAt($Series, [double]$Ms) { $best = $null; foreach ($pt in $Series) { if ([double]$pt[0] -le $Ms) { $best = $pt } else { break } }; return $best }
function Get-Ret($A, $B) { if ($null -eq $A -or $null -eq $B -or [double]$A[1] -le 0) { return $null }; return ([double]$B[1] / [double]$A[1] - 1) * 100 }
function Get-Excess($R, $S) { if ($null -eq $R -or $null -eq $S) { return $null }; return ((1 + $R / 100) / (1 + $S / 100) - 1) * 100 }

$lightReuse = ($Mode -eq 'light')   # light runs reuse cached events and only chart brand-new listings
if ($true) {
  Write-Host '5b/6 seoul effect (event study)'
  # map Solana listings to CoinGecko ids: contract first, then the Upbit symbol seen in CoinGecko tickers
  $addrToId = @{}; foreach ($k2 in $mintMap.Keys) { $addrToId[[string]$mintMap[$k2]] = $k2 }
  if ($list) { foreach ($c in $list) { if ($c.platforms -and $c.platforms.solana) { $addrToId[[string]$c.platforms.solana] = [string]$c.id } } }
  $ListingsSchema = 3   # bump when event fields change, so cached settled events are recomputed
  $oldEv = @{}; if ($listings -and $listings.events -and [int]$listings.schema -eq $ListingsSchema) { foreach ($e in $listings.events) { $oldEv[[string]$e.noticeId + '|' + $e.symbol] = $e } }
  $solRows = @($rowsL | Where-Object { $_.network -eq 'Solana' -and $Stable -notcontains ([string]$_.symbol).ToLower() })
  $events = @(); $solChart = $null; $chartCalls = 0
  foreach ($e in $solRows) {
    $cid = $null
    if ($e.contract -and $addrToId.ContainsKey([string]$e.contract)) { $cid = $addrToId[[string]$e.contract] }
    if (-not $cid -and $upBase.ContainsKey([string]$e.symbol)) { $cid = $upBase[[string]$e.symbol] }
    if (-not $cid) { Write-Host ('  no coingecko id for ' + $e.symbol); continue }
    $t0 = ConvertTo-Utc $e.announcedAt
    $ageD = ($now - $t0).TotalDays
    $prev = $null; $pk = [string]$e.noticeId + '|' + $e.symbol; if ($oldEv.ContainsKey($pk)) { $prev = $oldEv[$pk] }
    # windows close after 30 days; reuse settled results, refresh open ones once per run
    if ($prev -and $prev.coinId -eq $cid -and ($prev.settled -or $lightReuse)) { $events += $prev; continue }
    if (-not (Test-TimeLeft)) { if ($prev) { $events += $prev }; continue }
    try {
      $mc = Get-Cg ('/coins/' + $cid + '/market_chart?vs_currency=usd&days=365&interval=daily'); $chartCalls++
      if (-not $solChart) { $solChart = Get-Cg '/coins/solana/market_chart?vs_currency=usd&days=365&interval=daily'; $chartCalls++ }
    } catch { Write-Host ('  chart failed for ' + $cid + ': ' + $_.Exception.Message); if ($prev) { $events += $prev }; continue }
    if (-not $mc -or -not $mc.prices -or -not $solChart) { if ($prev) { $events += $prev }; continue }
    $ms0 = ($t0 - [DateTime]'1970-01-01').TotalMilliseconds; $day = 86400000.0
    $P = $mc.prices; $V = $mc.total_volumes; $M = $mc.market_caps; $S = $solChart.prices
    $p0 = Get-PointAt $P $ms0; $s0 = Get-PointAt $S $ms0
    $res = [ordered]@{}
    foreach ($k in @(1, 7, 30)) {
      $r = $null; $sr = $null
      if ($ageD -ge $k) { $r = Get-Ret $p0 (Get-PointAt $P ($ms0 + $k * $day)); $sr = Get-Ret $s0 (Get-PointAt $S ($ms0 + $k * $day)) }
      $res['r' + $k] = (Get-Round $r 1); $res['sol' + $k] = (Get-Round $sr 1); $res['x' + $k] = (Get-Round (Get-Excess $r $sr) 1)
    }
    $rNow = Get-Ret $p0 $P[-1]; $sNow = Get-Ret $s0 $S[-1]
    # run-up into the notice: 7 days before -> notice day
    $rPre = Get-Ret (Get-PointAt $P ($ms0 - 7 * $day)) $p0; $sPre = Get-Ret (Get-PointAt $S ($ms0 - 7 * $day)) $s0
    if ($P[0] -and [double]$P[0][0] -gt ($ms0 - 7 * $day)) { $rPre = $null }
    # tokens that launched shortly before the notice mix launch dynamics into the listing move: flag them
    $tokenAge = ($ms0 - [double]$P[0][0]) / $day
    # the chart covers 365 days: when it starts at the window's edge, the token is older than the window and its age is unknown
    $windowStart = [double]$P[-1][0] - 365 * $day
    $ageDays = $null; if ($tokenAge -lt 300 -and ([double]$P[0][0] - $windowStart) -gt 3 * $day) { $ageDays = [Math]::Max(0, [Math]::Round($tokenAge, 0)) }
    # pump and fade: highest daily close in the 7 days after the notice, and where day 30 sits against it
    $peak = $null
    foreach ($pt in $P) { $tt = [double]$pt[0]; if ($tt -gt $ms0 -and $tt -le ($ms0 + 7 * $day) -and $tt -le ($ms0 + $ageD * $day)) { if ($null -eq $peak -or [double]$pt[1] -gt [double]$peak[1]) { $peak = $pt } } }
    $rPeak7 = $null; $fade30 = $null
    if ($peak -and $ageD -ge 2) { $rPeak7 = Get-Ret $p0 $peak }
    if ($peak -and $ageD -ge 30) { $fade30 = Get-Ret $peak (Get-PointAt $P ($ms0 + 30 * $day)) }
    $preVol = @($V | Where-Object { [double]$_[0] -lt $ms0 -and [double]$_[0] -ge ($ms0 - 7 * $day) } | ForEach-Object { [double]$_[1] })
    $vDay = Get-PointAt $V ($ms0 + $day)
    $volMult = $null; if ($preVol.Count -gt 0 -and $vDay -and $ageD -ge 1 -and ($preVol | Measure-Object -Average).Average -gt 0) { $volMult = [double]$vDay[1] / ($preVol | Measure-Object -Average).Average }
    $mPre = Get-PointAt $M ($ms0 - 30 * $day)
    $cur = $listed | Where-Object { $_.id -eq $cid } | Select-Object -First 1
    $coin = $null; if ($ecoById.ContainsKey($cid)) { $coin = $ecoById[$cid] }
    $events += [pscustomobject][ordered]@{
      noticeId = $e.noticeId; symbol = $e.symbol; coinId = $cid; name = $(if ($coin) { $coin.name } else { $e.symbol }); image = $(if ($coin) { $coin.image } else { $null })
      announcedAt = $e.announcedAt; kind = $e.kind; url = $e.url; contract = $e.contract
      tokenAgeDays = $ageDays; newToken = ($null -ne $ageDays -and $ageDays -lt 30)
      priceAtNotice = (Get-Round $p0[1] 8); rPre7 = (Get-Round $rPre 1); xPre7 = (Get-Round (Get-Excess $rPre $sPre) 1); r1 = $res.r1; r7 = $res.r7; r30 = $res.r30; rNow = (Get-Round $rNow 1)
      sol1 = $res.sol1; sol7 = $res.sol7; sol30 = $res.sol30; x1 = $res.x1; x7 = $res.x7; x30 = $res.x30; xNow = (Get-Round (Get-Excess $rNow $sNow) 1)
      rPeak7 = (Get-Round $rPeak7 1); fade30 = (Get-Round $fade30 1)
      volMult = (Get-Round $volMult 1); mcapBefore30d = $(if ($mPre) { Get-Round $mPre[1] 0 } else { $null })
      krSharePct = $(if ($cur) { $cur.krSharePct } else { $null }); excessPctNow = $(if ($cur) { $cur.excessPct } else { $null })
      settled = ($ageD -ge 31)
    }
  }
  # refresh the live columns of settled events from today's snapshot
  foreach ($ev in $events) { $cur = $listed | Where-Object { $_.id -eq $ev.coinId } | Select-Object -First 1; if ($cur) { $ev.krSharePct = $cur.krSharePct; $ev.excessPctNow = $cur.excessPct } }
  $events = @($events | Sort-Object { [string]$_.announcedAt } -Descending)
  function Get-Vals($Name) { return @($events | Where-Object { $null -ne $_.$Name } | ForEach-Object { [double]$_.$Name }) }
  function Get-Med($Name) { $v = Get-Vals $Name; if ($v.Count -eq 0) { return $null }; return (Get-Round (Get-Median $v) 1) }
  $x30v = @($events | Where-Object { $null -ne $_.x30 })
  $summary = [ordered]@{
    since = $ListingsSince; krwListings = @($rowsL).Count; solanaListings = $solRows.Count; events = $events.Count
    medXPre7 = (Get-Med 'xPre7'); medX1 = (Get-Med 'x1'); medX7 = (Get-Med 'x7'); medX30 = (Get-Med 'x30')
    medRPre7 = (Get-Med 'rPre7'); medR1 = (Get-Med 'r1'); medR7 = (Get-Med 'r7'); medR30 = (Get-Med 'r30')
    medVolMult = (Get-Med 'volMult'); medPeak7 = (Get-Med 'rPeak7'); medFade30 = (Get-Med 'fade30')
    beatSol30 = @($x30v | Where-Object { $_.x30 -gt 0 }).Count; withX30 = $x30v.Count
    newTokens = @($events | Where-Object { $_.newToken }).Count
  }
  # robustness: the same medians without tokens that launched within 30 days of the notice
  $mature = @($events | Where-Object { -not $_.newToken })
  function Get-MedOf($Set, $Name) { $v = @($Set | Where-Object { $null -ne $_.$Name } | ForEach-Object { [double]$_.$Name }); if ($v.Count -eq 0) { return $null }; return (Get-Round (Get-Median $v) 1) }
  $summary['mature'] = [ordered]@{ n = $mature.Count; medXPre7 = (Get-MedOf $mature 'xPre7'); medX1 = (Get-MedOf $mature 'x1'); medX7 = (Get-MedOf $mature 'x7'); medX30 = (Get-MedOf $mature 'x30') }
  # sample size and interquartile range per window (windows close at different times, so n differs)
  $spread = [ordered]@{}
  foreach ($k in @('xPre7', 'x1', 'x7', 'x30', 'rPre7', 'r1', 'r7', 'r30', 'rPeak7', 'fade30', 'volMult')) {
    $v = Get-Vals $k
    $spread[$k] = [ordered]@{ n = $v.Count; p25 = (Get-Round (Get-Quantile $v 0.25) 1); p75 = (Get-Round (Get-Quantile $v 0.75) 1) }
  }
  $summary['spread'] = $spread
  $listings = [ordered]@{ schema = $ListingsSchema; generatedAt = $stamp; scannedAt = (ConvertTo-IsoText $scannedAt); since = $ListingsSince; networkCounts = $netCount; summary = $summary; events = $events; notices = $rowsL }
  Save-Json $listings 'listings.json'
  Write-Host ('  KRW listings ' + @($rowsL).Count + ', on Solana ' + $solRows.Count + ', events ' + $events.Count + ', chart calls ' + $chartCalls)
}

# ---------- 6. Story, latest, history ----------
Write-Host '6/6 story + history'
$clean = @($listed | Where-Object { $_.flags.Count -eq 0 -and $_.id -ne 'solana' })
$topShare = @($clean | Sort-Object { - [double]$_.krSharePct } | Select-Object -First 5)
$topExcess = @($clean | Where-Object { $null -ne $_.excessPct } | Sort-Object { - [double]$_.excessPct } | Select-Object -First 5)
$topDiscount = @($clean | Where-Object { $null -ne $_.excessPct } | Sort-Object { [double]$_.excessPct } | Select-Object -First 3)
$sol = $null; foreach ($l in $listed) { if ($l.id -eq 'solana') { $sol = $l; break } }   # empty pipeline output would serialize as {}
$story = @()
if ($usdtPrem.ContainsKey('upbit')) { $story += ('Korea pays ' + ('{0:N2}' -f $usdtPrem['upbit']) + '% over the dollar rate for USDT on Upbit. That gap is the baseline kimchi premium, so a token only shows extra Korean demand when it trades above it.') }
if ($topShare.Count -gt 0) { $story += ('Most Korea-driven Solana token: ' + $topShare[0].symbol + '. Upbit and Bithumb handle ' + ('{0:N0}' -f $topShare[0].krSharePct) + '% of its reported global volume.') }
if ($topExcess.Count -gt 0) {
  # put the top value next to the normal spread, so a small gap is not read as a signal
  $exVals = @($clean | Where-Object { $null -ne $_.excessPct } | ForEach-Object { [double]$_.excessPct } | Sort-Object)
  $rangeTxt = ''
  if ($exVals.Count -ge 10) {
    $p10 = $exVals[[int][Math]::Floor(0.1 * ($exVals.Count - 1))]; $p90 = $exVals[[int][Math]::Ceiling(0.9 * ($exVals.Count - 1))]
    $rangeTxt = ' For scale, the middle 80% of these tokens sit between ' + ('{0:+0.0;-0.0}' -f $p10) + '% and ' + ('{0:+0.0;-0.0}' -f $p90) + '%.'
  }
  $story += ('Biggest extra premium: ' + $topExcess[0].symbol + ' at ' + ('{0:+0.00;-0.00}' -f $topExcess[0].excessPct) + '% above the USDT baseline.' + $rangeTxt)
}
if ($listings -and $listings.summary -and [int]$listings.summary.withX30 -gt 0) {
  $sinceTxt = ([DateTime]::Parse([string]$listings.summary.since, [Globalization.CultureInfo]::InvariantCulture)).ToString('MMMM', [Globalization.CultureInfo]::InvariantCulture)
  $story += ('The Seoul effect: Upbit opened KRW markets for ' + $listings.summary.solanaListings + ' Solana-network tokens since ' + $sinceTxt + '. Thirty days after the notice, the median one stood ' + ('{0:+0.0;-0.0}' -f [double]$listings.summary.medX30) + '% against SOL, and ' + $listings.summary.beatSol30 + ' of ' + $listings.summary.withX30 + ' beat SOL.')
}
# what is new: the most recent Solana listing on Upbit and how it has done since its notice
if ($listings -and $listings.events -and @($listings.events).Count -gt 0) {
  $latestEv = @($listings.events | Sort-Object { ConvertTo-Utc $_.announcedAt } -Descending)[0]
  $evDays = [int][Math]::Floor(($now - (ConvertTo-Utc $latestEv.announcedAt)).TotalDays)
  $evDate = (ConvertTo-Utc $latestEv.announcedAt).ToString('d MMM', [Globalization.CultureInfo]::InvariantCulture)
  $evMove = ''; if ($null -ne $latestEv.xNow) { $evMove = ' Since the notice it is ' + ('{0:+0.0;-0.0}' -f [double]$latestEv.xNow) + '% against SOL.' }
  if ($evDays -le 30) { $story += ('Latest Solana listing on Upbit: ' + $latestEv.symbol + ', ' + $evDays + ' days ago (' + $evDate + ').' + $evMove) }
  else { $story += ('No new Solana listing on Upbit in the last 30 days. The latest was ' + $latestEv.symbol + ' on ' + $evDate + '.' + $evMove) }
}
# the leader is the top candidate the page shows by default, i.e. one without onchain risk flags
$wClean = @(); if ($watch -and $watch.candidates) { $wClean = @($watch.candidates | Where-Object { @($_.risks).Count -eq 0 }) }
if ($wClean.Count -gt 0) { $w = $wClean[0]; $story += ('Watchlist leader: ' + $w.symbol + ' shares ' + $w.match + ' of 5 traits with Korea-listed Solana tokens and has no KRW market on Upbit or Bithumb. A resemblance, not a forecast.') }

$latest = [ordered]@{
  generatedAt = $stamp; plan = $script:PlanUsed; apiCalls = $script:Calls; coverage = $coverage
  fx =[ordered]@{ usdKrw = (Get-Round $usdKrw 2); usdtKrw = $usdtKr; usdtPremiumPct = [ordered]@{ upbit = (Get-Round $usdtPrem['upbit'] 2); bithumb = (Get-Round $usdtPrem['bithumb'] 2) } }
  sol = $sol
  listed = @($listed | Sort-Object { - [double]$_.krVolUsd })
  highlights = [ordered]@{ topKrShare = @($topShare | ForEach-Object { $_.id }); topExcess = @($topExcess | ForEach-Object { $_.id }); topDiscount = @($topDiscount | ForEach-Object { $_.id }) }
  story = $story
  sources = @('CoinGecko API: /exchange_rates, /coins/markets (category solana-ecosystem), /exchanges/{upbit,bithumb,binance,okex,bybit_spot,gdax}/tickers, /coins/list, /coins/{id}/market_chart', 'CoinGecko onchain DEX API (Solana): simple token_price with total reserve, token info (holders, authorities)', 'Upbit public announcements (listing notices: date, network, contract address)', 'Upbit and Bithumb public market lists (all KRW markets); Bithumb public ticker for Solana tokens CoinGecko does not track on Bithumb')
}
Save-Json $latest 'latest.json'

$hist = Read-Json 'history.json'
$pts = @(); if ($hist -and $hist.points) { $pts = @($hist.points | ForEach-Object { $_.t = (ConvertTo-IsoText $_.t); $_ }) }
$pt = [ordered]@{ t = $stamp; usdKrw = (Get-Round $usdKrw 2); usdtUpbit = (Get-Round $usdtPrem['upbit'] 3); usdtBithumb = (Get-Round $usdtPrem['bithumb'] 3); solExcess = $(if ($sol) { $sol.excessPct } else { $null }); krVolUsd = (Get-Round ((@($clean | ForEach-Object { [double]$_.krVolUsd }) | Measure-Object -Sum).Sum) 0); top = @($topShare | Select-Object -First 3 | ForEach-Object { [ordered]@{ s = $_.symbol; share = $_.krSharePct; x = $_.excessPct } }) }
$pts = @($pts | Where-Object { $_.t -ne $stamp }) + @([pscustomobject]$pt)
$cut = $now.AddDays(-30).ToString('yyyy-MM-ddTHH:mm:ssZ')
$pts = @($pts | Where-Object { [string]$_.t -ge $cut } | Select-Object -Last 800)
Save-Json ([ordered]@{ points = $pts }) 'history.json'
Write-Host ('done. api calls ' + $script:Calls + ', plan ' + $script:PlanUsed)
