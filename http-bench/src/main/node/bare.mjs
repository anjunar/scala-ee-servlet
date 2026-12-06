// B-S3's baseline (copied from S0's experiment 3): a bare node:http handler, answering as the wire server of http-tests does.
//   node bare.mjs hello   GET /hello -> "Hello, World!" (text/plain, Content-Length)
//   node bare.mjs echo    any request -> "len=<bytes of the body>"
// Prints "READY <port>" once listening; exits when stdin ends.
import http from 'node:http';

const kind = process.argv[2] ?? 'hello';
const server = http.createServer((req, res) => {
  if (kind === 'echo') {
    let n = 0;
    req.on('data', (c) => { n += c.length; });
    req.on('end', () => {
      const body = 'len=' + n;
      res.writeHead(200, { 'Content-Length': Buffer.byteLength(body) });
      res.end(body);
    });
    return;
  }
  if (req.url !== '/hello') {
    res.writeHead(404, { 'Content-Length': 0 });
    res.end();
    return;
  }
  res.writeHead(200, { 'Content-Type': 'text/plain', 'Content-Length': 13 });
  res.end('Hello, World!');
});
server.listen(0, '127.0.0.1', () => {
  console.log('READY ' + server.address().port);
  process.stdin.on('end', () => process.exit(0));
  process.stdin.resume();
});
