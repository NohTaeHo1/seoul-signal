// Local runner for the proxy (Node 22+): used in CI for the emulator demo and for development.
// Usage: COINGECKO_API_KEY=... node proxy/server.mjs  (listens on PORT, default 8787)
import http from 'node:http';
import { handle } from './worker.mjs';

const port = Number(process.env.PORT || 8787);
http.createServer(async (req, res) => {
  try {
    const request = new Request(`http://localhost:${port}${req.url}`, { method: req.method });
    const response = await handle(request, process.env);
    res.writeHead(response.status, Object.fromEntries(response.headers));
    res.end(Buffer.from(await response.arrayBuffer()));
  } catch (e) {
    res.writeHead(500, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ error: String(e) }));
  }
}).listen(port, () => console.log(`proxy on :${port}`));
