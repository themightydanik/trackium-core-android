import { createServer, request } from 'node:http';
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';

const [gatewayPath, portString] = process.argv.slice(2);
const port = Number(portString);
if (!gatewayPath || !Number.isInteger(port) || port < 1024 || port > 65535)
  throw new Error('Pass a checkout of Gateway and a local fixture port.');

const cleanup = [];
const { coreCompanyFixture } = await import(pathToFileURL(resolve(gatewayPath,
  'services/gateway/test/helpers/core-company-fixture.js')));
const origin = 'https://trackium-gateway-production.up.railway.app';
const fixture = await coreCompanyFixture({after: handler => cleanup.push(handler)}, origin);
const tenant = await fixture.company('Android integration fixture');
const owner = await fixture.customer(tenant,'owner');
const server = createServer(async (req,res) => {
  try {
    // The local test process retains the disposable browser session.
    if (req.url === '/fixture/invite' && req.method === 'POST') {
      const result = await fixture.owner(owner,'create');
      res.writeHead(result.httpStatus ?? result.status, {'content-type':'application/json'});
      return res.end(JSON.stringify(result.qr_payload));
    }
    if (req.url === '/fixture/approve' && req.method === 'POST') {
      let input = '';
      for await (const chunk of req) {
        input += chunk;
        if (input.length > 1024) throw new Error('Fixture approval too large');
      }
      const body = JSON.parse(input);
      const result = await fixture.owner(owner,'approve',{id:body.id, fingerprint:body.fingerprint});
      res.writeHead(result.httpStatus ?? result.status, {'content-type':'application/json'});
      return res.end(JSON.stringify({state:result.state}));
    }
    if (req.url === '/readyz') return res.writeHead(200).end();
    const upstream = request({host:'127.0.0.1',port:fixture.port,path:req.url,method:req.method,
      headers:{...req.headers,host:new URL(origin).host}}, response => {
      res.writeHead(response.statusCode,response.headers);
      response.pipe(res);
    });
    upstream.on('error', () => res.destroy());
    req.pipe(upstream);
  } catch {
    res.writeHead(503).end();
  }
}).listen(port,'127.0.0.1');

process.once('SIGTERM', () => server.close(async () => {
  for (const handler of cleanup.reverse()) await handler();
}));
