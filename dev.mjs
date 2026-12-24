// Local server: `npm run dev` talks to the real system, `npm run demo` to made-up data.
import { createServer } from 'node:http'
import { readFile } from 'node:fs/promises'
import { extname, normalize } from 'node:path'

const port = Number(process.env.PORT) || 4173
if (process.argv.includes('--demo')) {
  const { server } = (await import('./demo.mjs')).demoSystem()
  await new Promise(ok => server.listen(0, '127.0.0.1', ok))
  process.env.SITE_URL = process.env.SUPABASE_URL = `http://127.0.0.1:${server.address().port}`
}
const gateway = (await import('./api/gateway.js')).default
const { headers } = JSON.parse(await readFile(new URL('vercel.json', import.meta.url))).headers[0]
const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.png': 'image/png' }
const root = new URL('public/', import.meta.url)

createServer(async (req, res) => {
  const url = new URL(req.url, `http://${req.headers.host}`)
  for (const h of headers) res.setHeader(h.key, h.value)
  if (url.pathname === '/api/gateway') {
    const chunks = []
    for await (const c of req) chunks.push(c)
    const r = await gateway.fetch(new Request(url, { method: req.method, headers: req.headers, body: chunks.length ? Buffer.concat(chunks) : undefined }))
    r.headers.forEach((v, k) => res.setHeader(k, v))
    res.writeHead(r.status)
    return res.end(Buffer.from(await r.arrayBuffer()))
  }
  const file = url.pathname === '/' ? 'index.html' : normalize(url.pathname).replace(/^[\\/]+/, '')
  try {
    if (file.includes('..')) throw 0
    const data = await readFile(new URL(file.replaceAll('\\', '/'), root))
    res.writeHead(200, { 'Content-Type': TYPES[extname(file)] ?? 'application/octet-stream' })
    res.end(data)
  } catch { res.writeHead(404); res.end('Not found') }
}).listen(port, '127.0.0.1', () => console.log(`http://localhost:${port}`))
