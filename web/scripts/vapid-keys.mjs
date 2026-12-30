// Prints a new VAPID key pair for the repository's .env: the alerts program signs pushes with it, and the web app
// subscribes with its public half. Run from web/: `npm run vapid-keys >> ../.env`. Never commit the output.
import { generateKeyPairSync } from 'node:crypto'

const { publicKey, privateKey } = generateKeyPairSync('ec', { namedCurve: 'P-256' })
const { x, y } = publicKey.export({ format: 'jwk' })
// The form browsers take as applicationServerKey: the uncompressed point, 0x04 then x and y.
const point = Buffer.concat([Buffer.from([4]), Buffer.from(x, 'base64url'), Buffer.from(y, 'base64url')])
console.log(`VAPID_PUBLIC_KEY=${point.toString('base64url')}`)
console.log(`VAPID_PRIVATE_KEY=${privateKey.export({ type: 'pkcs8', format: 'der' }).toString('base64url')}`)
