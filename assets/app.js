/* Seoul Signal front end. Reads data/*.json produced by pipeline/snapshot.ps1. */
(function () {
  'use strict';
  var S = { latest: null, watch: null, hist: null, listings: null, effBasis: 'x', sortKey: 'krSharePct', showFlagged: false, minMatch: 0, hideRisky: true };
  var CG = 'https://api.coingecko.com/api/v3';

  function $(id) { return document.getElementById(id); }
  function esc(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); }
  function num(v) { return (v === null || v === undefined || isNaN(v)) ? null : Number(v); }
  function usd(v) {
    v = num(v); if (v === null) return '–';
    var a = Math.abs(v);
    if (a >= 1e9) return '$' + (v / 1e9).toFixed(2) + 'B';
    if (a >= 1e6) return '$' + (v / 1e6).toFixed(1) + 'M';
    if (a >= 1e3) return '$' + (v / 1e3).toFixed(0) + 'k';
    return '$' + v.toFixed(0);
  }
  function price(v) { v = num(v); if (v === null) return '–'; if (v >= 10) return '$' + v.toFixed(2); if (v >= 1) return '$' + v.toFixed(3); if (v >= 0.01) return '$' + v.toFixed(4); return '$' + v.toPrecision(3); }
  function pct(v, d) { v = num(v); if (v === null) return '–'; d = d === undefined ? 2 : d; return (v > 0 ? '+' : '') + v.toFixed(d) + '%'; }
  function cls(v) { v = num(v); return v === null ? '' : (v > 0 ? 'pos' : (v < 0 ? 'neg' : '')); }
  function count(v) { v = num(v); if (v === null) return '–'; if (v >= 1e6) return (v / 1e6).toFixed(2) + 'M'; if (v >= 1e3) return (v / 1e3).toFixed(1) + 'k'; return String(Math.round(v)); }
  function ago(iso) { var t = Date.parse(iso); if (!t) return ''; var m = Math.round((Date.now() - t) / 60000); if (m < 60) return m + ' min ago'; var h = Math.round(m / 60); if (h < 48) return h + ' h ago'; return Math.round(h / 24) + ' days ago'; }

  function getJson(path) {
    return fetch(path + '?v=' + Math.floor(Date.now() / 60000), { cache: 'no-store' }).then(function (r) { if (!r.ok) throw new Error(path + ' ' + r.status); return r.json(); });
  }

  /* ---------- KPIs and story ---------- */
  function setKpi(id, value, sub, cssClass, live) {
    var el = $(id); if (!el) return;
    el.querySelector('.v').innerHTML = value;
    if (sub) el.querySelector('.s').textContent = sub;
    el.querySelector('.v').className = 'v ' + (cssClass || '');
    if (live) el.classList.add('is-live');
  }
  function renderKpis() {
    var L = S.latest; if (!L) return;
    setKpi('kpiFx', '₩' + Number(L.fx.usdKrw).toLocaleString('en-US', { maximumFractionDigits: 1 }));
    var b = L.fx.usdtPremiumPct.upbit;
    setKpi('kpiBase', pct(b), 'USDT on Upbit vs the dollar rate · Bithumb ' + pct(L.fx.usdtPremiumPct.bithumb), cls(b));
    if (L.sol && L.sol.kr) setKpi('kpiSol', pct(L.sol.excessPct), 'SOL ₩' + Number(L.sol.kr.upbit ? L.sol.kr.upbit.krw : 0).toLocaleString() + ' on Upbit · global ' + price(L.sol.globalUsd), cls(L.sol.excessPct));
    var tot = 0; (L.listed || []).forEach(function (r) { if (!isHidden(r)) tot += Number(r.krVolUsd || 0); });
    var nSol = (L.listed || []).filter(function (r) { return r.id !== 'solana' && (!r.network || r.network === 'solana'); }).length;
    var nApi = (L.listed || []).filter(function (r) { return !isHidden(r) && r.kr && r.kr.bithumb && r.kr.bithumb.src === 'bithumb_api'; }).length;
    setKpi('kpiVol', usd(tot), nSol + ' Solana tokens with a KRW market, moved on the Solana network' + (nApi ? ' · ' + nApi + ' Bithumb markets read from Bithumb\'s own API' : ''));
    $('stamp').innerHTML = 'data ' + esc(ago(L.generatedAt)) + '<span class="stampTs"> · ' + esc(L.generatedAt.replace('T', ' ').replace('Z', ' UTC')) + '</span>';
    $('stamp').title = L.generatedAt;
    $('planInfo').textContent = 'Last pipeline run: ' + L.generatedAt + ' (' + L.apiCalls + ' API calls).';
    var cv = L.coverage;
    if (cv && cv.bithumbKrwMarkets) $('coverageInfo').textContent = 'Coverage in this run: Upbit ' + cv.upbitKrwMarkets + ' KRW markets (all tracked by CoinGecko); Bithumb ' + cv.bithumbKrwMarkets + ' KRW markets, of which CoinGecko tracks ' + cv.bithumbTrackedByCoinGecko + '. ' + cv.bithumbAddedFromExchangeApi + ' Solana tokens get their Bithumb price and volume from Bithumb\'s public API instead, matched by symbol and name. Any symbol with a KRW market on either exchange is kept out of the watchlist.';
    // keyless runs read onchain data from GeckoTerminal's public API; attribute the source actually used
    if (L.plan === 'keyless') Array.prototype.forEach.call(document.querySelectorAll('.onchainAttr'), function (s) { s.innerHTML = 'On-chain data provided by <a href="https://www.geckoterminal.com" target="_blank" rel="noopener">GeckoTerminal</a>'; });
  }
  function renderStory() {
    var L = S.latest; var ol = $('story');
    if (!L || !L.story || !L.story.length) { ol.innerHTML = '<li class="empty">No story yet.</li>'; return; }
    ol.innerHTML = L.story.map(function (s) { return '<li>' + esc(s) + '</li>'; }).join('');
    var text = 'Seoul Signal: ' + (L.story[1] || L.story[0]) + ' Data: @coingecko';
    $('btnX').href = 'https://twitter.com/intent/tweet?text=' + encodeURIComponent(text) + '&url=' + encodeURIComponent(location.href.split('#')[0]);
  }

  /* ---------- Korea-driven table ---------- */
  function byId(id) { var a = S.latest.listed; for (var i = 0; i < a.length; i++) if (a[i].id === id) return a[i]; return null; }
  function dexGap(r) { return r.dex ? num(r.dex.upbitExcessVsDexPct) : null; }
  // a DEX price mismatch only blanks the DEX gap; it does not make the Korean numbers wrong, so the row stays visible
  function isHidden(r) { return r.flags.filter(function (f) { return f !== 'dex_price_mismatch'; }).length > 0; }
  function dbar(v, scale) {
    v = num(v); if (v === null) return '<span class="dbar"></span>';
    var w = Math.min(50, Math.abs(v) / scale * 50);
    var left = v >= 0 ? 50 : 50 - w;
    return '<span class="dbar"><i style="left:' + left + '%;width:' + w + '%;background:' + (v >= 0 ? 'var(--teal)' : 'var(--red)') + '"></i></span>';
  }
  function renderDriven() {
    var L = S.latest; var t = $('tblDriven'); if (!L) return;
    var rows = (L.listed || []).filter(function (r) { return r.id !== 'solana' && (S.showFlagged || !isHidden(r)); });
    var k = S.sortKey;
    rows.sort(function (a, b) {
      var x = k === 'dexGap' ? dexGap(a) : num(a[k]); var y = k === 'dexGap' ? dexGap(b) : num(b[k]);
      if (x === null) return 1; if (y === null) return -1; return y - x;
    });
    var maxShare = 0; rows.forEach(function (r) { if (r.krSharePct && r.krSharePct <= 100) maxShare = Math.max(maxShare, r.krSharePct); });
    // show the top rows first so the Seoul effect and the watchlist are a short scroll away
    var total = rows.length, LIMIT = 15;
    if (!S.showAllDriven && total > LIMIT + 3) rows = rows.slice(0, LIMIT);
    var h = '<thead><tr><th>Token</th><th>Korean share of volume</th><th>Korean 24h volume</th><th title="Upbit when the token trades there, otherwise Bithumb">Extra premium</th><th>vs Solana DEX</th><th>DEX liquidity</th><th>7d</th><th></th></tr></thead><tbody>';
    rows.forEach(function (r) {
      var share = num(r.krSharePct); var w = share === null ? 0 : Math.min(100, share / Math.max(1, maxShare) * 100);
      var viaApi = r.kr.bithumb && r.kr.bithumb.src === 'bithumb_api';
      var apiTip = 'CoinGecko does not track this Bithumb market; Bithumb price and volume come from Bithumb\'s public API';
      var up = '';
      if (!r.kr.upbit) up = '<span class="kindtag" title="No Upbit KRW market; the premium shown is Bithumb\'s' + (viaApi ? '. ' + apiTip : '') + '">Bithumb only' + (viaApi ? ' · API' : '') + '</span>';
      else if (viaApi) up = '<span class="kindtag" title="' + apiTip + '">Bithumb API</span>';
      var symHtml = r.mint ? '<a class="mint" href="https://solscan.io/token/' + esc(r.mint) + '" target="_blank" rel="noopener" title="Solana mint on Solscan">' + esc(r.symbol) + '</a>' : esc(r.symbol);
      h += '<tr><td><div class="tok"><img src="' + esc(r.image) + '" alt="" loading="lazy"><div><b>' + symHtml + '</b><span>' + esc(r.name) + '</span></div></div></td>' +
        '<td class="num"><span class="bar"><i style="width:' + w + '%"></i></span>' + (share === null ? '–' : share.toFixed(1) + '%') + '</td>' +
        '<td class="num">' + usd(r.krVolUsd) + '</td>' +
        '<td class="num">' + dbar(r.excessPct, 3) + '<span class="' + cls(r.excessPct) + '">' + pct(r.excessPct) + '</span></td>' +
        '<td class="num">' + dbar(dexGap(r), 3) + '<span class="' + cls(dexGap(r)) + '">' + pct(dexGap(r)) + '</span></td>' +
        '<td class="num">' + usd(r.dex ? r.dex.liquidityUsd : null) + '</td>' +
        '<td class="num ' + cls(r.chg7d) + '">' + pct(r.chg7d, 1) + '</td>' +
        '<td class="tags">' + up + r.flags.map(function (f) {
          var tip = f === 'dex_price_mismatch' && r.dex && r.dex.rawGapPct != null ? ' title="Raw gap ' + pct(r.dex.rawGapPct) + ': the onchain price is probably for another pool or mint, so the gap is hidden"' : '';
          return '<span class="flag"' + tip + '>' + esc(f === 'not_on_solana_in_korea' ? 'Korea uses ' + r.network : f.replace(/_/g, ' ')) + '</span>';
        }).join('') + '</td></tr>';
    });
    if (!rows.length) h += '<tr><td colspan="8" class="empty">No rows</td></tr>';
    if (rows.length < total) h += '<tr class="more"><td colspan="8"><button class="btn" id="btnMoreDriven">Show all ' + total + ' tokens</button></td></tr>';
    else if (S.showAllDriven && total > LIMIT + 3) h += '<tr class="more"><td colspan="8"><button class="btn" id="btnMoreDriven">Show top ' + LIMIT + ' only</button></td></tr>';
    t.innerHTML = h + '</tbody>';
    var more = $('btnMoreDriven');
    if (more) more.addEventListener('click', function () { S.showAllDriven = !S.showAllDriven; renderDriven(); });
  }

  /* ---------- Watchlist ---------- */
  var TRAITS = [
    ['majorCex', 'Global CEX', function (p) { return 'On 2+ of Binance, OKX, Bybit, Coinbase (true for ' + (p.cexShareTwoPlus == null ? '–' : p.cexShareTwoPlus) + '% of listed)'; }],
    ['liquidity', 'DEX liquidity', function (p) { return '≥ ' + usd(p.liqP25) + ' onchain (listed median ' + usd(p.liqMedian) + ')'; }],
    ['holders', 'Holders', function (p) { return '≥ ' + count(p.holdersP25) + ' wallets (listed median ' + count(p.holdersMedian) + ')'; }],
    ['marketCap', 'Market cap', function (p) { return '≥ ' + usd(p.mcapP25) + ' (listed median ' + usd(p.mcapMedian) + ')'; }],
    ['volume', '24h volume', function (p) { return '≥ ' + usd(p.volP25) + ' (listed median ' + usd(p.volMedian) + ')'; }]
  ];
  function renderTraits() {
    var W = S.watch; if (!W) { $('traits').innerHTML = ''; return; }
    var p = W.profile;
    var left = [];
    if (W.droppedNonToken) left.push(W.droppedNonToken + ' tokenized stocks, funds, stablecoins and LP or yield tokens');
    if (W.droppedMultichain) left.push(W.droppedMultichain + ' multichain tokens whose home chain is not Solana');
    if (W.excludedBySymbol) left.push(W.excludedBySymbol + ' that share a symbol with a KRW market');
    $('traits').innerHTML = TRAITS.map(function (t) { return '<div class="trait"><b>' + t[1] + '</b><span>' + esc(t[2](p)) + (t[0] === 'majorCex' && W.cexPartial ? ' · incomplete in this run (API limit)' : '') + '</span></div>'; }).join('') +
      (left.length ? '<p class="note">Left out before scoring: ' + esc(left.join('; ')) + '.</p>' : '');
  }
  function renderWatch() {
    var W = S.watch; var t = $('tblWatch');
    if (!W) { t.innerHTML = '<tr><td class="empty">Watchlist not built yet.</td></tr>'; return; }
    var inBand = W.candidates.filter(function (r) { return r.match >= S.minMatch; });
    var risky = inBand.filter(function (r) { return r.risks && r.risks.length > 0; }).length;
    var rc = $('riskCount'); if (rc) rc.textContent = risky ? '(' + risky + (S.hideRisky ? ' hidden' : '') + ')' : '';
    var rows = inBand.filter(function (r) { return !S.hideRisky || !r.risks || r.risks.length === 0; });
    function th2(a, b, tip) { return '<th' + (tip ? ' title="' + esc(tip) + '"' : '') + '>' + a + '<small>' + b + '</small></th>'; }
    // columns follow the five trait cards in order, then context
    var h = '<thead><tr><th>Token</th><th>Traits shared</th><th>Global CEX</th><th>DEX liquidity</th>' +
      th2('Holders', 'top 10 share', 'Top 10 wallets can include exchange and DEX pool wallets. Flagged as concentrated above 80%.') +
      '<th>Market cap</th><th>24h volume</th><th>7d</th><th></th></tr></thead><tbody>';
    var total = rows.length, LIMIT = 20;
    if (!S.showAllWatch && total > LIMIT + 3) rows = rows.slice(0, LIMIT);
    rows.forEach(function (r) {
      // holders come from the onchain info lookup; until it has run, that trait is unknown, not missed
      var unk = !r.infoChecked;
      var dots = TRAITS.map(function (tr) {
        if (tr[0] === 'holders' && unk) return '<i class="unk" title="Holders: not checked yet"></i>';
        return '<i class="' + (r.traits[tr[0]] ? 'on' : '') + '" title="' + tr[1] + (r.traits[tr[0]] ? ': yes' : ': no') + '"></i>';
      }).join('');
      var wsym = r.mint ? '<a class="mint" href="https://solscan.io/token/' + esc(r.mint) + '" target="_blank" rel="noopener" title="Solana mint on Solscan">' + esc(r.symbol) + '</a>' : esc(r.symbol);
      h += '<tr><td><div class="tok"><img src="' + esc(r.image) + '" alt="" loading="lazy"><div><b>' + wsym + '</b>' + (r.tokenProgram === 'spl-token-2022' ? ' <span class="kindtag" title="Token-2022 mint, read from the chain">Token-2022</span>' : '') + '<span>' + esc(r.name) + '</span></div></div></td>' +
        '<td class="nw"><span class="dots">' + dots + '</span> <span class="num">' + r.match + '/5</span>' + (unk ? '<span class="q" title="Holders not checked yet, so this could be one higher">?</span>' : '') + '</td>' +
        '<td>' + (r.majorCex && r.majorCex.length ? r.majorCex.map(function (c) { return '<span class="cex">' + esc(c) + '</span>'; }).join('') : '<span style="color:var(--dim)">none</span>') + '</td>' +
        '<td class="num">' + usd(r.dexLiquidityUsd) + '</td>' +
        '<td class="num">' + (unk ? '<span style="color:var(--dim)">not checked</span>' : count(r.holders) + (r.top10Pct == null ? '' : '<small class="sub2">top 10: ' + r.top10Pct.toFixed(0) + '%</small>')) + '</td>' +
        '<td class="num">' + usd(r.mcapUsd) + '</td>' +
        '<td class="num">' + usd(r.volUsd) + '</td>' +
        '<td class="num ' + cls(r.chg7d) + '">' + pct(r.chg7d, 1) + '</td>' +
        '<td>' + (r.risks || []).map(function (f) { return '<span class="flag risk">' + esc(f.replace(/_/g, ' ')) + '</span>'; }).join('') +
        (unk ? (r.chainChecked ? '<span class="flag dim" title="Holder concentration has not been looked up for this token yet. Mint and freeze authority were read from its mint account on Solana.">holders unchecked</span>' : '<span class="flag dim" title="Mint and freeze authority and holder concentration have not been read for this token yet">unchecked</span>') : '') + '</td></tr>';
    });
    if (!rows.length) h += '<tr><td colspan="9" class="empty">No tokens match this filter</td></tr>';
    if (rows.length < total) h += '<tr class="more"><td colspan="9"><button class="btn" id="btnMoreWatch">Show all ' + total + ' tokens</button></td></tr>';
    else if (S.showAllWatch && total > LIMIT + 3) h += '<tr class="more"><td colspan="9"><button class="btn" id="btnMoreWatch">Show top ' + LIMIT + ' only</button></td></tr>';
    t.innerHTML = h + '</tbody>';
    var more = $('btnMoreWatch');
    if (more) more.addEventListener('click', function () { S.showAllWatch = !S.showAllWatch; renderWatch(); });
  }

  /* ---------- Seoul effect (Upbit KRW listings on Solana) ---------- */
  function median(a) { a = a.filter(function (v) { return v !== null; }).sort(function (x, y) { return x - y; }); if (!a.length) return null; var m = Math.floor(a.length / 2); return a.length % 2 ? a[m] : (a[m - 1] + a[m]) / 2; }
  function kpiCard(k, v, s, c) { return '<div class="kpi"><div class="k">' + esc(k) + '</div><div class="v ' + (c || '') + '">' + v + '</div><div class="s">' + esc(s) + '</div></div>'; }
  function renderEffect() {
    var E = S.listings; var sec = $('effect');
    if (!E || !E.summary) { if (sec) sec.style.display = 'none'; return; }
    var m = E.summary, nets = E.networkCounts || {}, evs = E.events || [];
    var since = new Date(m.since + 'T00:00:00Z');
    var sinceTxt = since.toLocaleString('en-US', { month: 'long', year: 'numeric', timeZone: 'UTC' });
    $('effSince').textContent = sinceTxt;
    var names = Object.keys(nets); var solRank = names.indexOf('Solana') + 1;
    var lead = names[0] && names[0] !== 'Solana' ? names[0] + ' ' + nets[names[0]] : '';
    var B = S.effBasis, bTxt = B === 'x' ? ' vs SOL' : ' in USD';
    $('effTitle').textContent = B === 'x' ? 'Price against SOL around the notice' : 'Price in USD around the notice';
    function K(n) { return B + n; }
    function medOf(n) { return m[(B === 'x' ? 'medX' : 'medR') + n]; }
    var sp = m.spread || {};
    function iqr(k) { var s = sp[k]; if (!s || !s.n) return 'no closed windows yet'; return 'middle half ' + pct(s.p25, 0) + ' to ' + pct(s.p75, 0) + ' · n=' + s.n; }
    $('effKpis').innerHTML =
      kpiCard('Upbit KRW listings on the Solana network', String(m.solanaListings), 'of ' + m.krwListings + ' KRW listings since ' + since.toLocaleString('en-US', { month: 'short', timeZone: 'UTC' }) +
        (nets.Solana && nets.Solana > m.solanaListings ? ' (' + nets.Solana + ' with stablecoins, which are left out)' : '') + (solRank ? ' · #' + solRank + ' network' : '') + (lead ? ' after ' + lead : '')) +
      kpiCard('Run-up, 7 days before the notice' + bTxt, pct(medOf('Pre7'), 1), 'median · ' + iqr(K('Pre7')), cls(medOf('Pre7'))) +
      kpiCard('Day 1 after the notice' + bTxt, pct(medOf('1'), 1), 'median · ' + iqr(K('1')) + ' · median 7-day peak ' + pct(m.medPeak7, 0) + ' in USD', cls(medOf('1'))) +
      kpiCard('Day 30 after the notice' + bTxt, pct(medOf('30'), 1), 'median · ' + iqr(K('30')) + ' · ' + m.beatSol30 + ' of ' + m.withX30 + ' beat SOL · median ' + pct(m.medFade30, 0) + ' from the 7-day peak', cls(medOf('30')));

    // network bars
    var top = names.slice(0, 7), other = 0; names.slice(7).forEach(function (n) { other += nets[n]; });
    var maxN = 0; top.forEach(function (n) { maxN = Math.max(maxN, nets[n]); });
    var rows = top.map(function (n) { return [n, nets[n]]; }); if (other) rows.push(['Other', other]);
    $('netBars').innerHTML = rows.map(function (r) {
      return '<div class="netrow' + (r[0] === 'Solana' ? ' sol' : '') + '"><b>' + esc(r[0]) + '</b><span class="nb"><i style="width:' + (r[1] / Math.max(1, maxN) * 100).toFixed(1) + '%"></i></span><span class="n">' + r[1] + '</span></div>';
    }).join('');
    $('netNote').textContent = 'One count per token, using the network named in its notice (' + m.krwListings + ' KRW listings since ' + sinceTxt + '). Stablecoins are counted here but left out of the price study.';

    // event chart: steps -7d, notice, day 1, day 7, day 30 (evenly spaced steps, not a time scale).
    // Every line is rebased to 0 at the notice, so the -7d point shows the run-up into the notice.
    var stepKeys = ['Pre7', null, '1', '7', '30'];
    var labels = ['7d before', 'Notice', 'Day 1', 'Day 7', 'Day 30'].map(function (l, i) { var k = stepKeys[i]; var s = k && sp[K(k)]; return s ? l + ' (n=' + s.n + ')' : l; });
    function stepVal(e, i) {
      if (i === 1) return 0;
      if (i === 0) { var p = num(e[K('Pre7')]); return p === null ? null : (1 / (1 + p / 100) - 1) * 100; }
      return num(e[K(stepKeys[i])]);
    }
    var vals = []; evs.forEach(function (e) { for (var i = 0; i < 5; i++) { var v = stepVal(e, i); if (v !== null) vals.push(v); } });
    var lo = Math.min.apply(null, vals.concat([0])), hi = Math.max.apply(null, vals.concat([0]));
    var clipHi = Math.min(hi, 200), clipLo = Math.max(lo, -95); var pad = (clipHi - clipLo) * 0.08 || 5; var y0 = clipLo - pad, y1 = clipHi + pad;
    function X(i) { return 70 + i * 116; } // leaves room on the right for the median label
    function Y(v) { v = Math.max(clipLo, Math.min(clipHi, v)); return 236 - (v - y0) / (y1 - y0) * 216; }
    var g = '';
    // round tick values (multiples of 10/20/25/50/100) inside the clipped range
    var span = clipHi - clipLo, step = [10, 20, 25, 50, 100].filter(function (s) { return span / s <= 5; })[0] || 100;
    var ticks = []; for (var tv = Math.ceil(clipLo / step) * step; tv <= clipHi; tv += step) ticks.push(tv);
    if (ticks.indexOf(0) < 0) ticks.push(0);
    ticks.forEach(function (v) { g += '<line x1="60" x2="545"y1="' + Y(v).toFixed(1) + '" y2="' + Y(v).toFixed(1) + '" stroke="' + (v === 0 ? '#5d6a80' : '#263044') + '" stroke-width="1" vector-effect="non-scaling-stroke"/><text x="54" y="' + (Y(v) + 4).toFixed(1) + '" fill="#5d6a80" font-size="11" text-anchor="end">' + (v > 0 ? '+' : '') + v.toFixed(0) + '%</text>'; });
    g += '<line x1="' + X(1) + '" x2="' + X(1) + '" y1="16" y2="240" stroke="#263044" stroke-dasharray="3 4" vector-effect="non-scaling-stroke"/>';
    labels.forEach(function (l, i) { g += '<text x="' + X(i) + '" y="254" fill="#8d99ad" font-size="11" text-anchor="middle">' + l + '</text>'; });
    g += '<text x="64" y="11" fill="#5d6a80" font-size="10.5">0% = price on the notice day. A point below 0% a week before means the token ran up into the notice.</text>';
    function linePath(get) {
      var d = '', last = null;
      for (var i = 0; i < 5; i++) { var v = get(i); if (v === null) { if (i > 1) break; continue; } d += (d ? 'L' : 'M') + X(i) + ',' + Y(v).toFixed(1); if (i > 1) last = [i, v]; }
      return { d: d, last: last };
    }
    // Upbit sometimes lists a token under another ticker (MetaDAO is META2 because META was taken); show the CoinGecko symbol used in section 01
    function cgSym(e) { var r = S.latest && e.coinId ? byId(e.coinId) : null; return r && r.symbol ? r.symbol : e.symbol; }
    evs.forEach(function (e, idx) {
      var lp = linePath(function (i) { return stepVal(e, i); });
      var tip = esc(cgSym(e)) + ' · notice ' + esc(String(e.announcedAt).slice(0, 10)) + (num(e[K('Pre7')]) !== null ? ' · run-up ' + pct(e[K('Pre7')], 1) : '') + (lp.last ? ' · ' + esc(labels[lp.last[0]].replace(/ \(n=\d+\)/, '')) + ' ' + pct(lp.last[1], 1) + bTxt : ' · too recent');
      g += '<path class="ev" data-i="' + idx + '" d="' + lp.d + '" vector-effect="non-scaling-stroke"><title>' + tip + '</title></path>';
    });
    var med = linePath(function (i) { return median(evs.map(function (e) { return stepVal(e, i); })); });
    var md = med.d, mlast = med.last;
    g += '<path class="med" d="' + md + '" vector-effect="non-scaling-stroke"/>';
    // value labels on the median at 7d before, day 1 and day 7 (day 30 / last point gets the larger label below)
    [0, 2, 3].forEach(function (i) {
      var v = median(evs.map(function (e) { return stepVal(e, i); }));
      if (v === null || (mlast && mlast[0] === i)) return;
      // the first label sits right of its point so it does not collide with the axis ticks.
      // The -7d point is drawn rebased to the notice, but its label gives the run-up itself (same number as the table and summary).
      var txt = pct(v, 1);
      if (i === 0) { var ru = median(evs.map(function (e) { return num(e[K('Pre7')]); })); if (ru !== null) txt = pct(ru, 1) + ' run-up'; }
      g += '<circle cx="' + X(i) + '" cy="' + Y(v).toFixed(1) + '" r="3" fill="#e8edf5"/><text x="' + (i === 0 ? X(i) + 6 : X(i)) + '" y="' + (Y(v) - 8).toFixed(1) + '" fill="#e8edf5" font-size="11" font-weight="700" text-anchor="' + (i === 0 ? 'start' : 'middle') + '">' + txt + '</text>';
    });
    if (mlast) g += '<text x="' + (X(mlast[0]) + 8) + '" y="' + (Y(mlast[1]) + 4).toFixed(1) + '" fill="#e8edf5" font-size="12" font-weight="700">median ' + pct(mlast[1], 1) + '</text>';
    $('effChart').innerHTML = g;
    var mt = m.mature;
    $('effRobust').textContent = (mt && m.newTokens) ? ('Check: ' + m.newTokens + ' of these tokens launched less than 30 days before the notice, so launch hype is mixed in. Without them (n=' + mt.n + '), the medians against SOL are ' + pct(mt.medXPre7, 1) + ' in the week before, ' + pct(mt.medX1, 1) + ' on day 1, ' + pct(mt.medX7, 1) + ' on day 7 and ' + pct(mt.medX30, 1) + ' on day 30.') : '';
    $('effInfo').textContent = evs.length + ' Solana listings' + ((hi > 200 || lo < -95) ? ' · axis clipped at ' + clipLo.toFixed(0) + '% / +' + clipHi.toFixed(0) + '%' : '');

    // table
    function th2(a, b) { return '<th>' + a + '<small>' + b + '</small></th>'; }
    var h = '<thead><tr><th>Token</th><th>Upbit notice</th>' + th2('Run-up', '7d before' + bTxt) + th2('Day 1', bTxt) + th2('Day 7', bTxt) + th2('Day 30', bTxt) + th2('Since notice', bTxt) +
      th2('7-day peak', 'in USD') + th2('Volume ×', 'listing day') + th2('Mcap', '30d before') + th2('Korean share', 'today') + '</tr></thead><tbody>';
    var other2 = B === 'x' ? 'r' : 'x', otherTxt = B === 'x' ? ' in USD' : ' vs SOL';
    function cell(e, n) { var v = num(e[B + n]); var alt = num(e[other2 + n]); return '<td class="num" title="' + (alt === null ? '' : pct(alt, 1) + otherTxt) + '"><span class="' + cls(v) + '">' + (v === null ? '<span style="color:var(--dim)">open</span>' : pct(v, 1)) + '</span></td>'; }
    // 7-day peak; the day-30 fade from that peak goes in the tooltip
    function plainPeak(e) { var v = num(e.rPeak7), f = num(e.fade30); return '<td class="num ' + cls(v) + '"' + (f === null ? '' : ' title="Day 30 stood ' + pct(f, 0) + ' from this peak"') + '>' + (v === null ? '<span style="color:var(--dim)">–</span>' : pct(v, 0)) + '</td>'; }
    evs.forEach(function (e, idx) {
      h += '<tr data-i="' + idx + '"><td><div class="tok">' + (e.image ? '<img src="' + esc(e.image) + '" alt="" loading="lazy">' : '') + '<div><b>' + esc(cgSym(e)) + '</b><span>' + esc(e.name) + (cgSym(e) !== e.symbol ? ' · Upbit ticker ' + esc(e.symbol) : '') + '</span></div></div></td>' +
        '<td>' + (e.url ? '<a href="' + esc(e.url) + '" target="_blank" rel="noopener">' : '') + esc(String(e.announcedAt).slice(0, 10)) + (e.url ? '</a>' : '') + ' <span class="kindtag">' + (e.kind === 'krw_added' ? 'KRW added' : 'new listing') + '</span>' + (e.newToken ? ' <span class="flag" title="CoinGecko price history starts ' + e.tokenAgeDays + ' days before the notice">launched ' + e.tokenAgeDays + 'd before</span>' : '') + '</td>' +
        cell(e, 'Pre7') + cell(e, '1') + cell(e, '7') + cell(e, '30') + cell(e, 'Now') +
        plainPeak(e) +
        '<td class="num">' + (num(e.volMult) === null ? '–' : num(e.volMult).toFixed(1) + '×') + '</td>' +
        '<td class="num">' + usd(e.mcapBefore30d) + '</td>' +
        '<td class="num">' + (num(e.krSharePct) === null ? '–' : num(e.krSharePct) > 100 ? '<span style="color:var(--dim)" title="Korean volume is above CoinGecko\'s global volume for this token (volume mismatch)">&gt;100%</span>' : num(e.krSharePct).toFixed(1) + '%') + '</td></tr>';
    });
    if (!evs.length) h += '<tr><td colspan="11" class="empty">No Solana listings in this window</td></tr>';
    $('tblEffect').innerHTML = h + '</tbody>';
    // hovering a row highlights its line
    Array.prototype.forEach.call(document.querySelectorAll('#tblEffect tbody tr[data-i]'), function (tr) {
      var p = document.querySelector('#effChart .ev[data-i="' + tr.getAttribute('data-i') + '"]'); if (!p) return;
      tr.addEventListener('mouseenter', function () { p.classList.add('hot'); p.parentNode.appendChild(p); });
      tr.addEventListener('mouseleave', function () { p.classList.remove('hot'); });
    });
  }

  /* ---------- History chart ---------- */
  function renderChart() {
    var svg = $('chart'); var pts = (S.hist && S.hist.points) || [];
    // with too few runs a big empty box only breaks the page, so show one line instead
    if (pts.length < 3) { svg.style.display = 'none'; svg.innerHTML = ''; $('histInfo').textContent = 'The chart appears after a few hourly runs (' + pts.length + ' snapshot' + (pts.length === 1 ? '' : 's') + ' so far).'; return; }
    svg.style.display = '';
    var xs = pts.map(function (p) { return Date.parse(p.t); });
    var a = pts.map(function (p) { return num(p.usdtUpbit); }); var b = pts.map(function (p) { return num(p.solExcess); });
    var all = a.concat(b).filter(function (v) { return v !== null; });
    var lo = Math.min.apply(null, all.concat([0])), hi = Math.max.apply(null, all.concat([0]));
    var pad = (hi - lo) * 0.15 || 1; lo -= pad; hi += pad;
    var x0 = xs[0], x1 = xs[xs.length - 1];
    function X(t) { return 40 + (t - x0) / Math.max(1, x1 - x0) * 940; }
    function Y(v) { return 220 - (v - lo) / (hi - lo) * 200; }
    function path(arr) { var d = ''; arr.forEach(function (v, i) { if (v === null) return; d += (d ? 'L' : 'M') + X(xs[i]).toFixed(1) + ',' + Y(v).toFixed(1); }); return d; }
    var g = '';
    // min, 0 and max; when the data never goes below 0 the min is 0 itself, so drop labels that would print the same value
    var seen = {};
    [lo + pad, 0, hi - pad].filter(function (v) { var k = (Math.abs(v) < 0.05 ? 0 : v).toFixed(1); if (seen[k]) return false; seen[k] = true; return true; }).forEach(function (v) { g += '<line x1="40" x2="980" y1="' + Y(v) + '" y2="' + Y(v) + '" stroke="#263044" stroke-width="1"/><text x="34" y="' + (Y(v) + 4) + '" fill="#5d6a80" font-size="11" text-anchor="end">' + (Math.abs(v) < 0.05 ? 0 : v).toFixed(1) + '%</text>'; });
    // series colors are identities, not directions: baseline neutral (as on the share card), SOL violet; red/teal stay reserved for down/up
    g += '<path d="' + path(a) + '" fill="none" stroke="#e8edf5" stroke-width="2.2" vector-effect="non-scaling-stroke"/>';
    g += '<path d="' + path(b) + '" fill="none" stroke="#9d8cff" stroke-width="2.2" vector-effect="non-scaling-stroke"/>';
    svg.innerHTML = g;
    $('histInfo').textContent = pts.length + ' snapshots · ' + new Date(x0).toISOString().slice(0, 16).replace('T', ' ') + ' → ' + new Date(x1).toISOString().slice(0, 16).replace('T', ' ') + ' UTC';
  }

  /* ---------- Share card ---------- */
  function drawCard() {
    if (S.cardKind === 'effect' && S.listings && S.listings.summary) return drawEffectCard();
    var L = S.latest; var c = $('shareCanvas'); var x = c.getContext('2d'); if (!L) return;
    x.fillStyle = '#0d1017'; x.fillRect(0, 0, 1200, 675);
    x.fillStyle = '#ff5a6e'; x.beginPath(); x.arc(70, 72, 9, 0, Math.PI * 2); x.fill();
    x.fillStyle = '#e8edf5'; x.font = '800 26px Inter, sans-serif'; x.fillText('SEOUL SIGNAL', 92, 82);
    x.fillStyle = '#8d99ad'; x.font = '500 20px "JetBrains Mono", monospace'; x.fillText(L.generatedAt.slice(0, 16).replace('T', ' ') + ' UTC', 860, 82);
    x.fillStyle = '#8d99ad'; x.font = '600 22px Inter, sans-serif'; x.fillText('Baseline kimchi premium (USDT on Upbit)', 60, 160);
    x.fillStyle = '#e8edf5'; x.font = '700 92px "JetBrains Mono", monospace'; x.fillText(pct(L.fx.usdtPremiumPct.upbit), 60, 255);
    if (L.sol && L.sol.kr) { x.fillStyle = '#8d99ad'; x.font = '600 22px Inter, sans-serif'; x.fillText('SOL above that baseline', 640, 160); x.fillStyle = num(L.sol.excessPct) >= 0 ? '#3dd6c0' : '#ff5a6e'; x.font = '700 92px "JetBrains Mono", monospace'; x.fillText(pct(L.sol.excessPct), 640, 255); }
    x.fillStyle = '#e8edf5'; x.font = '700 26px Inter, sans-serif'; x.fillText('Most Korea-driven Solana tokens (share of global volume)', 60, 335);
    var top = (L.highlights.topKrShare || []).map(byId).filter(Boolean).slice(0, 4);
    var max = 0; top.forEach(function (r) { max = Math.max(max, r.krSharePct || 0); });
    top.forEach(function (r, i) {
      var y = 385 + i * 52;
      x.fillStyle = '#e8edf5'; x.font = '700 24px Inter, sans-serif'; x.fillText(r.symbol, 60, y + 8);
      x.fillStyle = '#1a2230'; x.fillRect(220, y - 12, 700, 22);
      x.fillStyle = '#ff5a6e'; x.fillRect(220, y - 12, 700 * (r.krSharePct || 0) / Math.max(1, max), 22);
      x.fillStyle = '#e8edf5'; x.font = '700 22px "JetBrains Mono", monospace'; x.fillText((r.krSharePct || 0).toFixed(1) + '%', 940, y + 7);
    });
    if (S.watch && S.watch.candidates && S.watch.candidates.length) {
      var w = S.watch.candidates.filter(function (r) { return !r.risks || !r.risks.length; })[0] || S.watch.candidates[0];
      x.fillStyle = '#9d8cff'; x.font = '600 22px Inter, sans-serif'; x.fillText('Outside Seoul: ' + w.symbol + ' shares ' + w.match + '/5 traits with Korea-listed Solana tokens', 60, 615);
    }
    x.fillStyle = '#5d6a80'; x.font = '500 18px Inter, sans-serif'; x.fillText('Data provided by CoinGecko · not financial advice', 60, 650);
  }

  // the Seoul effect on one card: the same medians as section 02's KPI cards
  function drawEffectCard() {
    var m = S.listings.summary; var c = $('shareCanvas'); var x = c.getContext('2d');
    var since = new Date(m.since + 'T00:00:00Z').toLocaleString('en-US', { month: 'long', year: 'numeric', timeZone: 'UTC' });
    x.fillStyle = '#0d1017'; x.fillRect(0, 0, 1200, 675);
    x.fillStyle = '#ff5a6e'; x.beginPath(); x.arc(70, 72, 9, 0, Math.PI * 2); x.fill();
    x.fillStyle = '#e8edf5'; x.font = '800 26px Inter, sans-serif'; x.fillText('SEOUL SIGNAL', 92, 82);
    if (S.latest) { x.fillStyle = '#8d99ad'; x.font = '500 20px "JetBrains Mono", monospace'; x.fillText(S.latest.generatedAt.slice(0, 16).replace('T', ' ') + ' UTC', 860, 82); }
    x.fillStyle = '#8d99ad'; x.font = '600 22px Inter, sans-serif'; x.fillText('The Seoul effect: what an Upbit KRW listing did to Solana tokens', 60, 160);
    x.fillStyle = '#e8edf5'; x.font = '700 28px Inter, sans-serif';
    x.fillText(m.solanaListings + ' of ' + m.krwListings + ' Upbit KRW listings since ' + since + ' were on the Solana network', 60, 215);
    var boxes = [
      ['7 days before the notice', m.medXPre7, 'median, vs SOL'],
      ['Day 1', m.medX1, 'median, vs SOL'],
      ['Day 30', m.medX30, m.beatSol30 + ' of ' + m.withX30 + ' beat SOL'],
      ['Day 30 vs 7-day peak', m.medFade30, 'median']
    ];
    boxes.forEach(function (b, i) {
      var bx = 60 + i * 275;
      x.fillStyle = '#141a24'; x.fillRect(bx, 270, 255, 230);
      x.fillStyle = '#8d99ad'; x.font = '600 20px Inter, sans-serif'; x.fillText(b[0], bx + 18, 312);
      var v = num(b[1]);
      x.fillStyle = v === null ? '#8d99ad' : v >= 0 ? '#3dd6c0' : '#ff5a6e'; x.font = '700 54px "JetBrains Mono", monospace'; x.fillText(pct(v, 1), bx + 14, 405);
      x.fillStyle = '#8d99ad'; x.font = '500 19px Inter, sans-serif'; x.fillText(b[2], bx + 18, 470);
    });
    x.fillStyle = '#8d99ad'; x.font = '500 20px Inter, sans-serif';
    x.fillText('Returns from the CoinGecko daily price on the notice day. Only notices naming the Solana network count.', 60, 560);
    x.fillText('Listing dates and networks: Upbit announcements.', 60, 592);
    x.fillStyle = '#5d6a80'; x.font = '500 18px Inter, sans-serif'; x.fillText('Data provided by CoinGecko · not financial advice', 60, 650);
  }

  /* ---------- CSV export: the same rows the page reads, nothing recomputed ---------- */
  function csvCell(v) {
    if (v === null || v === undefined) return '';
    var s = Array.isArray(v) ? v.join('; ') : String(v);
    return /[",\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
  }
  function downloadCsv(name, rows) {
    if (!rows || !rows.length) return;
    var flat = rows.map(function (r) {
      var o = {};
      Object.keys(r).forEach(function (k) {
        var v = r[k];
        if (v && typeof v === 'object' && !Array.isArray(v)) Object.keys(v).forEach(function (k2) { o[k + '.' + k2] = v[k2]; });
        else o[k] = v;
      });
      return o;
    });
    var keys = []; flat.forEach(function (o) { Object.keys(o).forEach(function (k) { if (keys.indexOf(k) < 0) keys.push(k); }); });
    var lines = [keys.join(',')].concat(flat.map(function (o) { return keys.map(function (k) { return csvCell(o[k]); }).join(','); }));
    var a = document.createElement('a'); a.download = name;
    a.href = URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'text/csv' }));
    a.click(); setTimeout(function () { URL.revokeObjectURL(a.href); }, 5000);
  }

  /* ---------- Live refresh (keyless public API) ---------- */
  function refreshLive() {
    var btn = $('btnLive'); btn.disabled = true; btn.textContent = 'Fetching…';
    Promise.all([
      fetch(CG + '/exchange_rates').then(function (r) { return r.json(); }),
      fetch(CG + '/exchanges/upbit/tickers?coin_ids=tether,solana').then(function (r) { return r.json(); }),
      fetch(CG + '/simple/price?ids=solana&vs_currencies=usd').then(function (r) { return r.json(); })
    ]).then(function (res) {
      var fx = res[0].rates.krw.value / res[0].rates.usd.value;
      var usdt = null, solKrw = null;
      (res[1].tickers || []).forEach(function (t) { if (t.target === 'KRW' && t.coin_id === 'tether') usdt = t.last; if (t.target === 'KRW' && t.coin_id === 'solana') solKrw = t.last; });
      var base = usdt ? (usdt / fx - 1) * 100 : null;
      var solG = res[2].solana.usd;
      var solPrem = solKrw ? (solKrw / fx / solG - 1) * 100 : null;
      var ex = (base !== null && solPrem !== null) ? ((1 + solPrem / 100) / (1 + base / 100) - 1) * 100 : null;
      setKpi('kpiFx', '₩' + fx.toLocaleString('en-US', { maximumFractionDigits: 1 }), 'live from CoinGecko, ' + new Date().toLocaleTimeString(), '', true);
      if (base !== null) setKpi('kpiBase', pct(base), 'USDT ₩' + usdt.toLocaleString() + ' on Upbit · live', cls(base), true);
      if (ex !== null) setKpi('kpiSol', pct(ex), 'SOL ₩' + solKrw.toLocaleString() + ' on Upbit · global ' + price(solG), cls(ex), true);
      btn.textContent = 'Live prices updated';
    }).catch(function () { btn.textContent = 'Live refresh failed (rate limit), try again'; }).then(function () { setTimeout(function () { btn.disabled = false; btn.textContent = 'Refresh live prices'; }, 15000); });
  }

  /* ---------- wiring ---------- */
  function wire() {
    Array.prototype.forEach.call(document.querySelectorAll('#sortDriven .chip'), function (b) {
      b.addEventListener('click', function () { S.sortKey = b.getAttribute('data-k'); Array.prototype.forEach.call(document.querySelectorAll('#sortDriven .chip'), function (o) { o.classList.toggle('on', o === b); }); renderDriven(); });
    });
    $('showFlagged').addEventListener('change', function (e) { S.showFlagged = e.target.checked; renderDriven(); });
    Array.prototype.forEach.call(document.querySelectorAll('#filterWatch .chip'), function (b) {
      b.addEventListener('click', function () { S.minMatch = Number(b.getAttribute('data-m')); Array.prototype.forEach.call(document.querySelectorAll('#filterWatch .chip'), function (o) { o.classList.toggle('on', o === b); }); renderWatch(); });
    });
    $('hideRisky').addEventListener('change', function (e) { S.hideRisky = e.target.checked; renderWatch(); });
    Array.prototype.forEach.call(document.querySelectorAll('#effBasis .chip'), function (b) {
      b.addEventListener('click', function () { S.effBasis = b.getAttribute('data-b'); Array.prototype.forEach.call(document.querySelectorAll('#effBasis .chip'), function (o) { o.classList.toggle('on', o === b); }); renderEffect(); });
    });
    $('btnLive').addEventListener('click', refreshLive);
    $('btnPng').addEventListener('click', function () { var a = document.createElement('a'); a.download = S.cardKind === 'effect' ? 'seoul-signal-seoul-effect.png' : 'seoul-signal.png'; a.href = $('shareCanvas').toDataURL('image/png'); a.click(); });
    Array.prototype.forEach.call(document.querySelectorAll('#cardKind .chip'), function (b) {
      b.addEventListener('click', function () { S.cardKind = b.getAttribute('data-c'); Array.prototype.forEach.call(document.querySelectorAll('#cardKind .chip'), function (o) { o.classList.toggle('on', o === b); }); drawCard(); });
    });
    $('csvEffect').addEventListener('click', function () { downloadCsv('seoul-signal-upbit-solana-listings.csv', S.listings && S.listings.events); });
    $('csvWatch').addEventListener('click', function () { downloadCsv('seoul-signal-lookalikes.csv', S.watch && S.watch.candidates); });
    var repo = document.querySelector('meta[name="repo"]'); if (repo) $('repoLink').href = repo.content;
  }

  wire();
  Promise.all([getJson('data/latest.json'), getJson('data/watchlist.json').catch(function () { return null; }), getJson('data/history.json').catch(function () { return null; }), getJson('data/listings.json').catch(function () { return null; })])
    .then(function (r) {
      S.latest = r[0]; S.watch = r[1]; S.hist = r[2]; S.listings = r[3];
      // one broken section must not blank the rest of the page
      [renderKpis, renderStory, renderDriven, renderEffect, renderTraits, renderWatch, renderChart].forEach(function (fn) {
        try { fn(); } catch (err) { if (window.console) console.error(fn.name, err); }
      });
      if (document.fonts && document.fonts.ready) document.fonts.ready.then(drawCard); else drawCard();
    })
    .catch(function (e) { $('stamp').textContent = 'data unavailable'; $('story').innerHTML = '<li class="empty">Could not load data: ' + esc(e.message) + '</li>'; });
})();
