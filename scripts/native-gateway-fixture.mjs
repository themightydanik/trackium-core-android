import { createServer, request } from 'node:http';
import { pathToFileURL } from 'node:url';
import { resolve, join } from 'node:path';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { generateKeyPairSync } from 'node:crypto';

const [gatewayPath, portString] = process.argv.slice(2);
const port = Number(portString);
if (!gatewayPath || !Number.isInteger(port) || port < 1024 || port > 65535)
  throw new Error('Pass a checkout of Gateway and a local fixture port.');

const cleanup = [];
const { coreCompanyFixture } = await import(pathToFileURL(resolve(gatewayPath,
  'services/gateway/test/helpers/core-company-fixture.js')));
const origin = 'https://trackium-gateway-production.up.railway.app';
const graph = '1'.repeat(64);
const summary = {length:0.11,time:20};
const router = createServer((req,res) => {
  req.resume();
  const trip = {status:0,units:'kilometers',summary,legs:[{shape:'???o}@',summary,maneuvers:[
    {type:1,travel_mode:'drive',travel_type:'car',instruction:'Continue',length:0.11,time:20,
      begin_shape_index:0,end_shape_index:1}]}]};
  res.writeHead(200,{'content-type':'application/json','x-trackium-graph-id':graph,
    'x-trackium-engine-version':'3.6.3','x-trackium-osm-snapshot':'2026-01-01'})
    .end(JSON.stringify(req.url === '/status' ? {version:'3.6.3',has_tiles:true} : {trip}));
});
await new Promise(resolve => router.listen(0,'127.0.0.1',resolve));
cleanup.push(() => new Promise(resolve => router.close(resolve)));
const privateProofs = process.env.TRACKIUM_PRIVATE_PROOFS === '1';
const proofEnv = {};
if (privateProofs) {
  const database = new URL(process.env.TEST_DATABASE_URL);
  if (database.hostname !== '127.0.0.1' || database.pathname !== '/trackium')
    throw new Error('Private publication requires the disposable loopback database');
  const directory = await mkdtemp(join(tmpdir(),'trackium-private-proofs-'));
  cleanup.push(() => rm(directory,{recursive:true,force:true}));
  const signing = join(directory,'signing.pem');
  const reader = join(directory,'reader.json');
  await writeFile(signing,generateKeyPairSync('ec',{namedCurve:'prime256v1'}).privateKey
    .export({type:'pkcs8',format:'pem'}),{mode:0o600});
  await writeFile(reader,JSON.stringify({username:'fixture',password:'disposable-reader'}),{mode:0o600});
  Object.assign(proofEnv,{
    PROOF_MODE:'live',PROOF_PUBLISHER:'local',PROOF_ALLOW_LIVE:'true',
    // The bundled solo node uses header 0x00. Its isolated wallet, genesis and
    // disconnected emulator are checked before any Android wallet command.
    PROOF_ALLOW_MAINNET:'true',PROOF_JOB_SIGNING_KEY_FILE:signing,
    PROOF_CONFIRMATION_DEPTH:'1',MINIMA_READER_RPC_URL:'http://127.0.0.1:40114',
    MINIMA_READER_CREDENTIAL_FILE:reader
  });
}
const fixture = await coreCompanyFixture({after: handler => cleanup.push(handler)}, origin,{
  ...proofEnv,ROUTING_VALHALLA_ORIGIN:'http://127.0.0.1:'+router.address().port,ROUTING_GRAPH_RELEASE_ID:graph
});
const tenant = await fixture.company('Android integration fixture');
const owner = await fixture.customer(tenant,'owner');
const publicationAdmin = privateProofs ?
  await (await import(pathToFileURL(resolve(gatewayPath,'services/gateway/src/telemetry/service.js'))))
    .issueKey(fixture.pool,tenant,['admin','read','publish']) : null;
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
    if (privateProofs && req.url === '/fixture/publication-tracker' && req.method === 'POST') {
      const tracker = await fixture.telemetry.register(tenant,{label:'Fixture tracker',mode:'real'},'physical');
      return res.writeHead(201,{'content-type':'application/json'}).end(JSON.stringify(tracker));
    }
    if (privateProofs && req.url === '/fixture/publication-approval' && req.method === 'POST') {
      let input = '';
      for await (const chunk of req) {
        input += chunk;
        if (input.length > 1024) throw new Error('Fixture publication approval too large');
      }
      const { address, event } = JSON.parse(input);
      if (!/^0x[0-9a-f]{64}$/i.test(address) || !/^[0-9a-f-]{36}$/i.test(event))
        throw new Error('Invalid fixture publication identity');
      // Approval runs as the existing Gateway company administrator, separately
      // from Android pairing and the subsequent private wallet authorization.
      const headers = {authorization:'Bearer '+publicationAdmin.token};
      const policy = await fixture.post('/v1/proof-publisher/policy',{
        publisher_kind:'local',publisher_transport:'android_minimaapi',publisher_address:address,
        max_publications:1,max_input:'0.01'
      },headers);
      if (![200,201].includes(policy.httpStatus)) return res.writeHead(policy.httpStatus).end(JSON.stringify(policy));
      const proof = await fixture.post('/v1/proof-publisher/events/'+event+'/approve',
        {confirmation:'PUBLISH MAINNET '+event},headers);
      return res.writeHead(proof.httpStatus,{'content-type':'application/json'}).end(JSON.stringify(proof));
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
