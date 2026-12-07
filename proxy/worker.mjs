// Small read-only proxy between the Android app and the CoinGecko API.
// The app never holds an API key: the key lives only in this proxy's environment (COINGECKO_API_KEY).
// Only a fixed set of Solana onchain endpoints is exposed, inputs are validated, and responses are cached briefly.
//
// Runs as a Cloudflare Worker / Deno Deploy (export default { fetch }) and under Node 22 via server.mjs.

const B58 = /^[1-9A-HJ-NP-Za-km-z]{32,44}$/;
const MAX_ADDRS = 30;
const cache = new Map(); // url -> { t, body }

function cgBase(env) {
  const plan = (env.COINGECKO_PLAN || 'pro').toLowerCase();
  return plan === 'demo'
    ? { url: 'https://api.coingecko.com/api/v3', header: 'x-cg-demo-api-key' }
    : { url: 'https://pro-api.coingecko.com/api/v3', header: 'x-cg-pro-api-key' };
}

function json(status, obj, maxAge) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'cache-control': maxAge ? `public, max-age=${maxAge}` : 'no-store',
      'access-control-allow-origin': '*',
    },
  });
}

async function cg(env, path, ttlSec) {
  const base = cgBase(env);
  const url = base.url + path;
  const hit = cache.get(url);
  const now = Date.now();
  if (hit && now - hit.t < ttlSec * 1000) return hit.body;
  const res = await fetch(url, { headers: { accept: 'application/json', [base.header]: env.COINGECKO_API_KEY } });
  if (!res.ok) {
    if (hit) return hit.body; // serve stale on upstream errors
    throw new Error('upstream ' + res.status);
  }
  const body = await res.json();
  cache.set(url, { t: now, body });
  if (cache.size > 500) cache.delete(cache.keys().next().value);
  return body;
}

function addrList(q) {
  const list = (q || '').split(',').map((s) => s.trim()).filter(Boolean);
  if (list.length === 0 || list.length > MAX_ADDRS || !list.every((a) => B58.test(a))) return null;
  return [...new Set(list)];
}

// Free public endpoints, tried in order. Shared hosting IPs (e.g. Workers) can be rate limited by one of them.
const PUBLIC_RPCS = ['https://api.mainnet-beta.solana.com', 'https://solana-rpc.publicnode.com'];

async function rpc(env, method, params) {
  const urls = env.SOLANA_RPC_URL ? [env.SOLANA_RPC_URL] : PUBLIC_RPCS;
  let last = null;
  for (const url of urls) {
    try {
      const res = await fetch(url, {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }),
      });
      if (!res.ok) throw new Error('rpc ' + res.status);
      const body = await res.json();
      if (body.error) throw new Error('rpc ' + (body.error.message || 'error'));
      return body.result;
    } catch (e) {
      last = e;
    }
  }
  throw last;
}

const TOKEN_PROGRAM = 'TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA';
const TOKEN_2022_PROGRAM = 'TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb';
const TOKEN_PROGRAMS = [TOKEN_PROGRAM, TOKEN_2022_PROGRAM];
// Seeker Genesis Token: a Token-2022 mint whose TokenGroupMember extension points at this group (docs.solanamobile.com)
const SGT_GROUP = 'GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te';

async function balances(env, owner, programId) {
  const r = await rpc(env, 'getTokenAccountsByOwner', [owner, { programId }, { encoding: 'jsonParsed', commitment: 'confirmed' }]);
  const out = [];
  for (const acc of r.value || []) {
    const info = acc.account?.data?.parsed?.info;
    const amt = info?.tokenAmount;
    if (!info || !amt || Number(amt.uiAmount || 0) <= 0) continue;
    out.push({ mint: info.mint, amount: Number(amt.uiAmount), decimals: amt.decimals });
  }
  return out;
}

export async function handle(request, env) {
  const u = new URL(request.url);
  if (request.method !== 'GET') return json(405, { error: 'GET only' });
  if (!env.COINGECKO_API_KEY && u.pathname !== '/health') return json(500, { error: 'proxy has no API key configured' });
  try {
    switch (u.pathname) {
      case '/health':
        return json(200, { ok: true });
      // price, liquidity and top pools for up to 30 tokens in one call
      case '/v1/tokens': {
        const a = addrList(u.searchParams.get('addresses'));
        if (!a) return json(400, { error: 'addresses: 1-30 base58 mints, comma separated' });
        return json(200, await cg(env, `/onchain/networks/solana/tokens/multi/${a.join(',')}?include=top_pools`, 60), 60);
      }
      // pool reserves, price change and buy/sell counts for up to 30 pools
      case '/v1/pools': {
        const a = addrList(u.searchParams.get('addresses'));
        if (!a) return json(400, { error: 'addresses: 1-30 base58 pool addresses, comma separated' });
        return json(200, await cg(env, `/onchain/networks/solana/pools/multi/${a.join(',')}`, 60), 60);
      }
      // holders, top 10 share, mint and freeze authority
      case '/v1/info': {
        const a = addrList(u.searchParams.get('address'));
        if (!a || a.length !== 1) return json(400, { error: 'address: one base58 mint' });
        return json(200, await cg(env, `/onchain/networks/solana/tokens/${a[0]}/info`, 3600), 3600);
      }
      // recent trades of one pool (sell pressure, large sells)
      case '/v1/trades': {
        const a = addrList(u.searchParams.get('pool'));
        if (!a || a.length !== 1) return json(400, { error: 'pool: one base58 pool address' });
        return json(200, await cg(env, `/onchain/networks/solana/pools/${a[0]}/trades`, 60), 60);
      }
      // SPL token balances of a wallet (Solana RPC), so the app needs no RPC endpoint of its own
      case '/v1/holdings': {
        const a = addrList(u.searchParams.get('owner'));
        if (!a || a.length !== 1) return json(400, { error: 'owner: one base58 wallet address' });
        const out = [];
        for (const programId of TOKEN_PROGRAMS) out.push(...(await balances(env, a[0], programId)));
        return json(200, { owner: a[0], tokens: out }, 30);
      }
      // today's trending Solana pools on CoinGecko (a starting list for a wallet with nothing to watch yet)
      case '/v1/trending':
        return json(200, await cg(env, '/onchain/networks/solana/trending_pools', 300), 300);
      // Seeker Genesis Tokens held by a wallet, checked onchain: Token-2022 mints that are members of the SGT group
      case '/v1/seeker': {
        const a = addrList(u.searchParams.get('owner'));
        if (!a || a.length !== 1) return json(400, { error: 'owner: one base58 wallet address' });
        const mints = (await balances(env, a[0], TOKEN_2022_PROGRAM)).map((b) => b.mint).slice(0, 100);
        const sgt = [];
        if (mints.length > 0) {
          const r = await rpc(env, 'getMultipleAccounts', [mints, { encoding: 'jsonParsed', commitment: 'confirmed' }]);
          (r.value || []).forEach((acc, i) => {
            const ext = acc?.data?.parsed?.info?.extensions || [];
            if (acc?.owner === TOKEN_2022_PROGRAM && ext.some((e) => e.extension === 'tokenGroupMember' && e.state?.group === SGT_GROUP)) sgt.push(mints[i]);
          });
        }
        return json(200, { owner: a[0], sgt }, 300);
      }
      default:
        return json(404, { error: 'not found' });
    }
  } catch (e) {
    return json(502, { error: String(e.message || e) });
  }
}

export default { fetch: (request, env) => handle(request, env) };
