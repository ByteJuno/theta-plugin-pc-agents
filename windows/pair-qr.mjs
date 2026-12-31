// Render locally. The URI contains a credential, so read stdin, never command-line arguments.
import qrcode from 'qrcode-generator';
import { readFileSync } from 'node:fs';

try {
  const uri = readFileSync(0, 'utf8').trim();
  if (!uri.startsWith('theta-pc://pair?v=1&data=') || uri.length > 2048) throw Error();
  const qr = qrcode(0, 'M');
  qr.addData(uri);
  qr.make();
  const width = qr.getModuleCount() + 8;
  if (process.stdout.isTTY && process.stdout.columns < width) throw Error();
  // createASCII draws the light areas with solid blocks. Give them a fixed
  // white foreground on black where supported. The phone also reads inverted QR.
  const rows = qr.createASCII(1, 4).split('\n');
  const color = process.stdout.isTTY && process.stdout.hasColors();
  for (const row of rows) {
    process.stdout.write((color ? '\x1b[97;40m' + row + '\x1b[0m' : row) + '\n');
  }
} catch {
  process.stderr.write('QR unavailable. Use the pairing link instead.\n');
  process.exitCode = 1;
}
